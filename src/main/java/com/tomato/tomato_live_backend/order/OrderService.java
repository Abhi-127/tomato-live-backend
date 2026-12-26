package com.tomato.tomato_live_backend.order;

import com.tomato.tomato_live_backend.actor.ActorEntity;
import com.tomato.tomato_live_backend.actor.ActorRepository;
import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final StringRedisTemplate redis;

    public OrderService(OrderRepository orderRepository,
                        ActorRepository actorRepository,
                        IdempotencyKeyRepository idempotencyKeyRepository,
                        StringRedisTemplate redis) {
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.redis = redis;
    }

    @Transactional
    public OrderResponse createOrder(AuthPrincipal principal, String idemKey,
                                     UUID restaurantId, BigDecimal total,
                                     Double pickupLat, Double pickupLng,
                                     Double dropLat, Double dropLng) {
        if (principal.role() != ActorRole.CUSTOMER && principal.role() != ActorRole.ADMIN) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers can place orders");
        }

        BigDecimal finalTotal = total != null ? total : new BigDecimal("250.00");
        if (finalTotal.compareTo(BigDecimal.ZERO) < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TOTAL", "Order total must be >= 0");
        }

        ActorEntity customer = actorRepository.findById(principal.actorId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ACTOR_NOT_FOUND", "Customer not found"));
        ActorEntity restaurant = actorRepository.findById(restaurantId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND", "Restaurant not found"));
        if (restaurant.getRole() != ActorRole.RESTAURANT) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RESTAURANT", "Target actor is not a restaurant");
        }

        double pLat = pickupLat != null ? pickupLat : (restaurant.getLat() != null ? restaurant.getLat() : 26.9124);
        double pLng = pickupLng != null ? pickupLng : (restaurant.getLng() != null ? restaurant.getLng() : 75.7873);
        double dLat = dropLat != null ? dropLat : (customer.getLat() != null ? customer.getLat() : pLat + 0.01);
        double dLng = dropLng != null ? dropLng : (customer.getLng() != null ? customer.getLng() : pLng + 0.01);

        String requestHash = sha256(restaurantId + "|" + finalTotal.stripTrailingZeros().toPlainString()
                + "|" + pLat + "|" + pLng + "|" + dLat + "|" + dLng);

        if (idemKey != null && !idemKey.isBlank()) {
            var existing = idempotencyKeyRepository.findByIdemKeyAndActorId(idemKey, principal.actorId());
            if (existing.isPresent()) {
                IdempotencyKeyEntity record = existing.get();
                if (!record.getRequestHash().equals(requestHash)) {
                    throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                            "Idempotency-Key already used with a different request payload");
                }
                UUID existingOrderId = UUID.fromString(record.getResponseBody());
                OrderEntity existingOrder = orderRepository.findById(existingOrderId)
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
                return OrderResponse.from(existingOrder);
            }
        }

        OrderEntity order = new OrderEntity(
                UUID.randomUUID(), principal.actorId(), restaurantId, finalTotal, pLat, pLng, dLat, dLng
        );
        orderRepository.save(order);

        if (idemKey != null && !idemKey.isBlank()) {
            try {
                idempotencyKeyRepository.saveAndFlush(new IdempotencyKeyEntity(
                        idemKey, principal.actorId(), requestHash, 201, order.getId().toString()
                ));
            } catch (DataIntegrityViolationException ex) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_RACE",
                        "Duplicate request with same Idempotency-Key in flight");
            }
        }

        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(AuthPrincipal principal, UUID orderId) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        boolean allowed = principal.role() == ActorRole.ADMIN
                || order.getCustomerId().equals(principal.actorId())
                || order.getRestaurantId().equals(principal.actorId())
                || principal.actorId().equals(order.getAssignedRiderId());
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not allowed to view this order");
        }
        return OrderResponse.from(order);
    }

    @Transactional
    public OrderResponse transitionStatus(AuthPrincipal principal, UUID orderId, OrderStatus target) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        OrderStatus current = order.getStatus();
        Instant now = Instant.now();

        if (target == OrderStatus.ACCEPTED) {
            requireRole(principal, ActorRole.RESTAURANT, ActorRole.ADMIN);
            if (principal.role() == ActorRole.RESTAURANT && !order.getRestaurantId().equals(principal.actorId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not your restaurant order");
            }
            if (current != OrderStatus.PLACED) {
                throw illegal(current, target);
            }
            if (order.getPaymentStatus() != PaymentStatus.PAID) {
                throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REQUIRED",
                        "Order cannot be accepted before payment succeeds");
            }
            order.setStatus(OrderStatus.ACCEPTED);
            order.setAcceptedAt(now);

        } else if (target == OrderStatus.READY) {
            requireRole(principal, ActorRole.RESTAURANT, ActorRole.ADMIN);
            if (principal.role() == ActorRole.RESTAURANT && !order.getRestaurantId().equals(principal.actorId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not your restaurant order");
            }
            if (current != OrderStatus.ACCEPTED) {
                throw illegal(current, target);
            }
            order.setStatus(OrderStatus.READY);
            order.setReadyAt(now);
            enqueueDispatchAfterCommit(order.getId());

        } else if (target == OrderStatus.PICKED_UP) {
            requireRole(principal, ActorRole.RIDER, ActorRole.ADMIN);
            if (current != OrderStatus.READY) {
                throw illegal(current, target);
            }
            if (order.getAssignedRiderId() == null) {
                throw new ApiException(HttpStatus.CONFLICT, "RIDER_NOT_ASSIGNED", "No rider assigned yet");
            }
            if (principal.role() == ActorRole.RIDER && !order.getAssignedRiderId().equals(principal.actorId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Order is assigned to another rider");
            }
            order.setStatus(OrderStatus.PICKED_UP);
            order.setPickedUpAt(now);

        } else if (target == OrderStatus.DELIVERED) {
            requireRole(principal, ActorRole.RIDER, ActorRole.ADMIN);
            if (current != OrderStatus.PICKED_UP) {
                throw illegal(current, target);
            }
            if (principal.role() == ActorRole.RIDER && !principal.actorId().equals(order.getAssignedRiderId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Order is assigned to another rider");
            }
            order.setStatus(OrderStatus.DELIVERED);
            order.setDeliveredAt(now);
            releaseRiderCapacity(order.getAssignedRiderId());

        } else if (target == OrderStatus.CANCELLED) {
            if (current == OrderStatus.PICKED_UP || current == OrderStatus.DELIVERED || current == OrderStatus.CANCELLED) {
                throw illegal(current, target);
            }
            boolean canCancel = principal.role() == ActorRole.ADMIN
                    || (principal.role() == ActorRole.CUSTOMER && order.getCustomerId().equals(principal.actorId())
                    && (current == OrderStatus.PLACED || current == OrderStatus.ACCEPTED))
                    || (principal.role() == ActorRole.RESTAURANT && order.getRestaurantId().equals(principal.actorId()));
            if (!canCancel) {
                throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You cannot cancel this order in its current state");
            }
            order.setStatus(OrderStatus.CANCELLED);
            order.setCancelledAt(now);
            if (order.getAssignedRiderId() != null) {
                releaseRiderCapacity(order.getAssignedRiderId());
            }
        } else {
            throw illegal(current, target);
        }

        order.setUpdatedAt(now);
        orderRepository.save(order);
        publishStatusEventAfterCommit(order.getId(), order.getStatus());
        return OrderResponse.from(order);
    }

    private void releaseRiderCapacity(UUID riderId) {
        if (riderId == null) return;
        actorRepository.findByIdForUpdate(riderId).ifPresent(rider -> {
            if (rider.getActiveOrders() > 0) {
                rider.setActiveOrders(rider.getActiveOrders() - 1);
                actorRepository.save(rider);
            }
        });
    }

    private void enqueueDispatchAfterCommit(UUID orderId) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                redis.opsForList().rightPush("dispatch:queue", orderId.toString());
            }
        });
    }

    private void publishStatusEventAfterCommit(UUID orderId, OrderStatus status) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                String payload = "{\"type\":\"status\",\"order_id\":\"" + orderId
                        + "\",\"status\":\"" + status.name()
                        + "\",\"ts\":" + Instant.now().toEpochMilli() + "}";
                redis.convertAndSend("order:track:" + orderId, payload);
            }
        });
    }

    private void requireRole(AuthPrincipal p, ActorRole... allowed) {
        for (ActorRole r : allowed) {
            if (p.role() == r) return;
        }
        throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Role not permitted for this transition");
    }

    private ApiException illegal(OrderStatus from, OrderStatus to) {
        return new ApiException(HttpStatus.CONFLICT, "ILLEGAL_TRANSITION",
                "Cannot transition order from " + from + " to " + to);
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
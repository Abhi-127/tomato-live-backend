package com.tomato.tomato_live_backend.dispatch;

import com.tomato.tomato_live_backend.actor.ActorEntity;
import com.tomato.tomato_live_backend.actor.ActorRepository;
import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import com.tomato.tomato_live_backend.location.LocationService;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderRepository;
import com.tomato.tomato_live_backend.order.OrderStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.*;

@Service
public class DispatchService {

    public static final String DISPATCH_QUEUE = "dispatch:queue";
    public static final String DISPATCH_RETRY = "dispatch:retry";

    private final OrderRepository orderRepository;
    private final ActorRepository actorRepository;
    private final OfferRepository offerRepository;
    private final LocationService locationService;
    private final StringRedisTemplate redis;
    private final double radiusKm;
    private final long offerTimeoutSec;

    public DispatchService(OrderRepository orderRepository,
                           ActorRepository actorRepository,
                           OfferRepository offerRepository,
                           LocationService locationService,
                           StringRedisTemplate redis,
                           @Value("${tomato.dispatch-radius-km:5.0}") double radiusKm,
                           @Value("${tomato.offer-timeout-seconds:30}") long offerTimeoutSec) {
        this.orderRepository = orderRepository;
        this.actorRepository = actorRepository;
        this.offerRepository = offerRepository;
        this.locationService = locationService;
        this.redis = redis;
        this.radiusKm = radiusKm;
        this.offerTimeoutSec = offerTimeoutSec;
    }

    @Transactional
    public void dispatchOrder(UUID orderId) {
        var optOrder = orderRepository.findByIdForUpdate(orderId);
        if (optOrder.isEmpty()) return;

        OrderEntity order = optOrder.get();
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            return;
        }

        Instant now = Instant.now();
        List<OfferEntity> existingOffers = offerRepository.findByOrderId(orderId);
        Set<UUID> alreadyOffered = new HashSet<>();
        for (OfferEntity o : existingOffers) {
            if (o.getStatus() == OfferStatus.PENDING && o.getExpiresAt().isAfter(now)) {
                return; // Active offer already waiting for rider response
            }
            alreadyOffered.add(o.getRiderId());
        }

        List<UUID> candidates = locationService.findNearestOnlineRiders(
                order.getPickupLat(), order.getPickupLng(), radiusKm, 50
        );
        if (candidates.isEmpty()) {
            candidates = locationService.findNearestOnlineRiders(
                    order.getPickupLat(), order.getPickupLng(), 25.0, 50
            );
        }

        for (UUID riderId : candidates) {
            if (alreadyOffered.contains(riderId)) continue;
            var optRider = actorRepository.findById(riderId);
            if (optRider.isEmpty()) continue;

            ActorEntity rider = optRider.get();
            if (rider.getRole() == ActorRole.RIDER && rider.getActiveOrders() < rider.getCapacity()) {
                try {
                    OfferEntity offer = new OfferEntity(
                            UUID.randomUUID(), orderId, riderId, now.plusSeconds(offerTimeoutSec)
                    );
                    offerRepository.saveAndFlush(offer);
                    return;
                } catch (DataIntegrityViolationException ignored) {
                    // Rider already offered concurrently; try next nearest rider
                }
            }
        }

        // No eligible rider right now -> retry in 2 seconds
        double retryAt = (Instant.now().toEpochMilli() / 1000.0) + 2.0;
        redis.opsForZSet().add(DISPATCH_RETRY, orderId.toString(), retryAt);
    }

    @Transactional
    public Map<String, Object> acceptOffer(AuthPrincipal principal, UUID riderId, UUID offerId) {
        if (principal.role() != ActorRole.ADMIN
                && !(principal.role() == ActorRole.RIDER && principal.actorId().equals(riderId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Rider can only accept own offers");
        }

        // Peek orderId first so we always lock in canonical order: Order -> Rider -> Offer (deadlock-free)
        OfferEntity peek = offerRepository.findById(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found"));
        if (!peek.getRiderId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Offer does not belong to this rider");
        }

        OrderEntity order = orderRepository.findByIdForUpdate(peek.getOrderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        ActorEntity rider = actorRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND", "Rider not found"));
        OfferEntity offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found"));

        Instant now = Instant.now();
        if (offer.getStatus() != OfferStatus.PENDING || !offer.getExpiresAt().isAfter(now)) {
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED",
                    "Offer has expired or is no longer pending");
        }
        if (order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED",
                    "Order is already assigned or not ready");
        }
        if (rider.getActiveOrders() >= rider.getCapacity()) {
            throw new ApiException(HttpStatus.CONFLICT, "CAPACITY_EXCEEDED",
                    "Rider has reached maximum order capacity");
        }

        // Atomic assignment
        order.setAssignedRiderId(riderId);
        order.setUpdatedAt(now);
        orderRepository.save(order);

        rider.setActiveOrders(rider.getActiveOrders() + 1);
        actorRepository.save(rider);

        offer.setStatus(OfferStatus.ACCEPTED);
        offer.setRespondedAt(now);
        offerRepository.save(offer);

        // Cancel any other pending offers for this order
        for (OfferEntity other : offerRepository.findByOrderId(order.getId())) {
            if (!other.getId().equals(offerId) && other.getStatus() == OfferStatus.PENDING) {
                other.setStatus(OfferStatus.CANCELLED);
                offerRepository.save(other);
            }
        }

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                String payload = "{\"type\":\"assigned\",\"order_id\":\"" + order.getId()
                        + "\",\"rider_id\":\"" + riderId
                        + "\",\"status\":\"" + order.getStatus().name()
                        + "\",\"ts\":" + Instant.now().toEpochMilli() + "}";
                redis.convertAndSend("order:track:" + order.getId(), payload);
            }
        });

        return Map.of(
                "offer_id", offerId.toString(),
                "order_id", order.getId().toString(),
                "rider_id", riderId.toString(),
                "status", "ACCEPTED"
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getPendingOffers(AuthPrincipal principal, UUID riderId) {
        if (principal.role() != ActorRole.ADMIN
                && !(principal.role() == ActorRole.RIDER && principal.actorId().equals(riderId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Rider can only view own offers");
        }
        List<OfferEntity> active = offerRepository.findByRiderIdAndStatusAndExpiresAtAfter(
                riderId, OfferStatus.PENDING, Instant.now()
        );
        var list = new ArrayList<>();
        for (OfferEntity o : active) {
            list.add(Map.of(
                    "offer_id", o.getId().toString(),
                    "order_id", o.getOrderId().toString()
            ));
        }
        return Map.of("offers", list);
    }

    @Transactional
    public void expireTimedOutOffers() {
        Instant now = Instant.now();
        List<OfferEntity> expired = offerRepository.findByStatusAndExpiresAtBefore(OfferStatus.PENDING, now);
        List<UUID> toRequeue = new ArrayList<>();
        for (OfferEntity offer : expired) {
            offer.setStatus(OfferStatus.EXPIRED);
            offerRepository.save(offer);
            toRequeue.add(offer.getOrderId());
        }
        if (!toRequeue.isEmpty()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    for (UUID oid : toRequeue) {
                        redis.opsForList().rightPush(DISPATCH_QUEUE, oid.toString());
                    }
                }
            });
        }
    }
}
package com.tomato.tomato_live_backend.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    public record CreateOrderRequest(
            @NotNull @JsonProperty("restaurant_id") UUID restaurantId,
            BigDecimal total,
            @JsonProperty("pickup_lat") Double pickupLat,
            @JsonProperty("pickup_lng") Double pickupLng,
            @JsonProperty("drop_lat") Double dropLat,
            @JsonProperty("drop_lng") Double dropLng
    ) {}

    public record UpdateStatusRequest(@NotNull OrderStatus status) {}

    @PostMapping
    public ResponseEntity<?> createOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey,
            @Valid @RequestBody CreateOrderRequest req) {
        OrderResponse created = orderService.createOrder(
                principal, idemKey, req.restaurantId(), req.total(),
                req.pickupLat(), req.pickupLng(), req.dropLat(), req.dropLng()
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping("/{id}")
    public OrderResponse getOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id) {
        return orderService.getOrder(principal, id);
    }

    @PostMapping("/{id}/status")
    public OrderResponse updateStatus(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody UpdateStatusRequest req) {
        return orderService.transitionStatus(principal, id, req.status());
    }
}
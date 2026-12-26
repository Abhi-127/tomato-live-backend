package com.tomato.tomato_live_backend.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        OrderStatus status,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        BigDecimal total,
        @JsonProperty("customer_id") UUID customerId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("assigned_rider_id") UUID assignedRiderId,
        @JsonProperty("pickup_lat") double pickupLat,
        @JsonProperty("pickup_lng") double pickupLng,
        @JsonProperty("drop_lat") double dropLat,
        @JsonProperty("drop_lng") double dropLng,
        @JsonProperty("placed_at") Instant placedAt,
        @JsonProperty("accepted_at") Instant acceptedAt,
        @JsonProperty("ready_at") Instant readyAt,
        @JsonProperty("picked_up_at") Instant pickedUpAt,
        @JsonProperty("delivered_at") Instant deliveredAt,
        @JsonProperty("cancelled_at") Instant cancelledAt
) {
    public static OrderResponse from(OrderEntity o) {
        return new OrderResponse(
                o.getId(), o.getStatus(), o.getPaymentStatus(), o.getTotal(),
                o.getCustomerId(), o.getRestaurantId(), o.getAssignedRiderId(),
                o.getPickupLat(), o.getPickupLng(), o.getDropLat(), o.getDropLng(),
                o.getPlacedAt(), o.getAcceptedAt(), o.getReadyAt(),
                o.getPickedUpAt(), o.getDeliveredAt(), o.getCancelledAt()
        );
    }
}
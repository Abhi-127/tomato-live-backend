package com.tomato.tomato_live_backend.support;

import com.tomato.tomato_live_backend.dispatch.OfferEntity;
import com.tomato.tomato_live_backend.dispatch.OfferStatus;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderStatus;
import com.tomato.tomato_live_backend.order.PaymentStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class DelayClassifier {

    public String classify(OrderEntity order, List<OfferEntity> offers) {
        Instant now = Instant.now();
        OrderStatus st = order.getStatus();

        if (st == OrderStatus.DELIVERED) return "DELIVERED";
        if (st == OrderStatus.CANCELLED) return "CANCELLED";

        if (st == OrderStatus.PLACED) {
            if (order.getPaymentStatus() != PaymentStatus.PAID) {
                return "PAYMENT_PENDING";
            }
            if (Duration.between(order.getPlacedAt(), now).toMinutes() >= 5) {
                return "RESTAURANT_ACCEPT_DELAY";
            }
            return "ON_TIME";
        }

        if (st == OrderStatus.ACCEPTED) {
            Instant ref = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getPlacedAt();
            if (Duration.between(ref, now).toMinutes() >= 15) {
                return "RESTAURANT_PREP_DELAY";
            }
            return "ON_TIME";
        }

        if (st == OrderStatus.READY) {
            if (order.getAssignedRiderId() == null) {
                long expiredCount = offers.stream().filter(o -> o.getStatus() == OfferStatus.EXPIRED).count();
                return expiredCount > 0 ? "RIDER_OFFER_TIMEOUT" : "NO_RIDER_AVAILABLE";
            }
            Instant ref = order.getReadyAt() != null ? order.getReadyAt() : order.getUpdatedAt();
            if (Duration.between(ref, now).toMinutes() >= 10) {
                return "RIDER_PICKUP_DELAY";
            }
            return "ON_TIME";
        }

        if (st == OrderStatus.PICKED_UP) {
            Instant ref = order.getPickedUpAt() != null ? order.getPickedUpAt() : order.getUpdatedAt();
            if (Duration.between(ref, now).toMinutes() >= 25) {
                return "IN_TRANSIT_DELAY";
            }
            return "ON_TIME";
        }

        return "ON_TIME";
    }
}
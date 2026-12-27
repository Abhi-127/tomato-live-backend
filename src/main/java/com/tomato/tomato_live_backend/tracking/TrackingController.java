package com.tomato.tomato_live_backend.tracking;

import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import com.tomato.tomato_live_backend.common.GeoUtil;
import com.tomato.tomato_live_backend.location.LocationService;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderRepository;
import com.tomato.tomato_live_backend.order.OrderStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
public class TrackingController {

    private final OrderRepository orderRepository;
    private final LocationService locationService;
    private final SseHub sseHub;
    private final ObjectMapper objectMapper;

    public TrackingController(OrderRepository orderRepository,
                              LocationService locationService,
                              SseHub sseHub,
                              ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.locationService = locationService;
        this.sseHub = sseHub;
        this.objectMapper = objectMapper;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter trackOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id) {

        OrderEntity order = orderRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        boolean allowed = principal.role() == ActorRole.ADMIN
                || order.getCustomerId().equals(principal.actorId())
                || order.getRestaurantId().equals(principal.actorId())
                || principal.actorId().equals(order.getAssignedRiderId());
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not allowed to track this order");
        }

        SseEmitter emitter = sseHub.register(id.toString());

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("type", "snapshot");
        snapshot.put("order_id", order.getId().toString());
        snapshot.put("status", order.getStatus().name());
        snapshot.put("assigned_rider_id", order.getAssignedRiderId() == null ? null : order.getAssignedRiderId().toString());
        snapshot.put("ts", Instant.now().toEpochMilli());

        if (order.getAssignedRiderId() != null) {
            Map<String, Object> loc = locationService.getRiderLocation(order.getAssignedRiderId());
            if (loc.containsKey("lat") && loc.containsKey("lng")) {
                double lat = ((Number) loc.get("lat")).doubleValue();
                double lng = ((Number) loc.get("lng")).doubleValue();
                boolean beforePickup = order.getStatus() == OrderStatus.READY;
                double distKm = beforePickup
                        ? GeoUtil.haversineKm(lat, lng, order.getPickupLat(), order.getPickupLng())
                        + GeoUtil.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropLat(), order.getDropLng())
                        : GeoUtil.haversineKm(lat, lng, order.getDropLat(), order.getDropLng());
                snapshot.put("lat", lat);
                snapshot.put("lng", lng);
                snapshot.put("eta_minutes", GeoUtil.estimateEtaMinutes(distKm, beforePickup));
            }
        } else if (order.getStatus() != OrderStatus.DELIVERED && order.getStatus() != OrderStatus.CANCELLED) {
            double routeKm = GeoUtil.haversineKm(
                    order.getPickupLat(), order.getPickupLng(), order.getDropLat(), order.getDropLng()
            );
            snapshot.put("eta_minutes", GeoUtil.estimateEtaMinutes(routeKm, true) + 5);
        }

        try {
            emitter.send(SseEmitter.event().name("snapshot").data(objectMapper.writeValueAsString(snapshot)));
        } catch (Exception ignored) {
            emitter.complete();
        }
        return emitter;
    }
}
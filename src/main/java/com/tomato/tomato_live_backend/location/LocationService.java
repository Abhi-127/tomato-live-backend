package com.tomato.tomato_live_backend.location;

import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import com.tomato.tomato_live_backend.common.GeoUtil;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderRepository;
import com.tomato.tomato_live_backend.order.OrderStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class LocationService {

    public static final String GEO_KEY = "riders:geo";
    public static final String LAST_SEEN_KEY = "riders:last_seen";

    private final StringRedisTemplate redis;
    private final OrderRepository orderRepository;
    private final long offlineSeconds;

    public LocationService(StringRedisTemplate redis,
                           OrderRepository orderRepository,
                           @Value("${tomato.rider-offline-seconds:60}") long offlineSeconds) {
        this.redis = redis;
        this.orderRepository = orderRepository;
        this.offlineSeconds = offlineSeconds;
    }

    public Map<String, Object> recordPing(AuthPrincipal principal, UUID riderId, double lat, double lng) {
        if (principal.role() != ActorRole.ADMIN
                && !(principal.role() == ActorRole.RIDER && principal.actorId().equals(riderId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Rider can only update own location");
        }
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_COORDS", "Latitude/longitude out of range");
        }

        String id = riderId.toString();
        double nowSec = Instant.now().toEpochMilli() / 1000.0;

        // High-frequency pings go ONLY to Redis (never Postgres)
        redis.opsForGeo().add(GEO_KEY, new Point(lng, lat), id);
        redis.opsForZSet().add(LAST_SEEN_KEY, id, nowSec);
        redis.opsForHash().putAll("rider:loc:" + id, Map.of(
                "lat", String.valueOf(lat),
                "lng", String.valueOf(lng),
                "ts", String.valueOf(nowSec)
        ));

        // Fan out live location + ETA to any active assigned orders
        List<OrderEntity> activeOrders = orderRepository.findByAssignedRiderIdAndStatusIn(
                riderId, List.of(OrderStatus.READY, OrderStatus.PICKED_UP)
        );
        for (OrderEntity order : activeOrders) {
            boolean beforePickup = order.getStatus() == OrderStatus.READY;
            double distKm = beforePickup
                    ? GeoUtil.haversineKm(lat, lng, order.getPickupLat(), order.getPickupLng())
                    + GeoUtil.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropLat(), order.getDropLng())
                    : GeoUtil.haversineKm(lat, lng, order.getDropLat(), order.getDropLng());
            int etaMinutes = GeoUtil.estimateEtaMinutes(distKm, beforePickup);

            String payload = "{\"type\":\"location\",\"order_id\":\"" + order.getId()
                    + "\",\"status\":\"" + order.getStatus().name()
                    + "\",\"rider_id\":\"" + id
                    + "\",\"lat\":" + lat
                    + ",\"lng\":" + lng
                    + ",\"eta_minutes\":" + etaMinutes
                    + ",\"ts\":" + Instant.now().toEpochMilli() + "}";
            redis.convertAndSend("order:track:" + order.getId(), payload);
        }

        return Map.of("rider_id", id, "lat", lat, "lng", lng, "online", true);
    }

    public List<UUID> findNearestOnlineRiders(double lat, double lng, double radiusKm, int limit) {
        var args = RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs()
                .sortAscending()
                .limit(limit);
        var results = redis.opsForGeo().search(
                GEO_KEY,
                GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusKm, Metrics.KILOMETERS),
                args
        );
        if (results == null) {
            return List.of();
        }

        double cutoffSec = (Instant.now().toEpochMilli() / 1000.0) - offlineSeconds;
        List<UUID> online = new ArrayList<>();
        for (var entry : results.getContent()) {
            String member = entry.getContent().getName();
            if (member == null) continue;
            Double lastSeen = redis.opsForZSet().score(LAST_SEEN_KEY, member);
            if (lastSeen != null && lastSeen >= cutoffSec) {
                online.add(UUID.fromString(member));
            }
        }
        return online;
    }

    public Map<String, Object> getRiderLocation(UUID riderId) {
        var entries = redis.opsForHash().entries("rider:loc:" + riderId);
        if (entries.isEmpty()) {
            return Map.of();
        }
        return Map.of(
                "lat", Double.parseDouble(String.valueOf(entries.get("lat"))),
                "lng", Double.parseDouble(String.valueOf(entries.get("lng")))
        );
    }

    @Scheduled(fixedDelay = 10_000)
    public void evictOfflineRiders() {
        double cutoffSec = (Instant.now().toEpochMilli() / 1000.0) - offlineSeconds;
        Set<String> stale = redis.opsForZSet().rangeByScore(LAST_SEEN_KEY, 0, cutoffSec);
        if (stale != null && !stale.isEmpty()) {
            Object[] members = stale.toArray();
            redis.opsForZSet().remove(GEO_KEY, members);
            redis.opsForZSet().remove(LAST_SEEN_KEY, members);
        }
    }
}
package com.tomato.tomato_live_backend.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_live_backend.actor.ActorEntity;
import com.tomato.tomato_live_backend.actor.ActorRepository;
import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.JwtService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.*;

@RestController
@RequestMapping("/api/eval")
@ConditionalOnProperty(name = "tomato.eval-hooks-enabled", havingValue = "true")
public class EvalController {

    private final ActorRepository actorRepository;
    private final JwtService jwtService;
    private final StringRedisTemplate redis;

    public EvalController(ActorRepository actorRepository, JwtService jwtService, StringRedisTemplate redis) {
        this.actorRepository = actorRepository;
        this.jwtService = jwtService;
        this.redis = redis;
    }

    public record NearLocation(double lat, double lng) {}

    public record CreateActorsRequest(
            @Min(0) int riders,
            @Min(0) int restaurants,
            @Min(0) int customers,
            @NotNull NearLocation near,
            @JsonProperty("rider_capacity") Integer riderCapacity
    ) {}

    @PostMapping("/actors")
    public Map<String, Object> createActors(@Valid @RequestBody CreateActorsRequest req) {
        int capacity = req.riderCapacity() != null && req.riderCapacity() > 0 ? req.riderCapacity() : 2;
        double nowSec = Instant.now().toEpochMilli() / 1000.0;

        var ridersOut = new ArrayList<>();
        for (int i = 0; i < req.riders(); i++) {
            double lat = req.near().lat() + (i % 5) * 0.001;
            double lng = req.near().lng() + (i / 5) * 0.001;
            ActorEntity rider = actorRepository.save(
                    new ActorEntity(UUID.randomUUID(), "Rider-" + (i + 1), ActorRole.RIDER, capacity, lat, lng)
            );
            String id = rider.getId().toString();
            redis.opsForGeo().add("riders:geo", new Point(lng, lat), id);
            redis.opsForZSet().add("riders:last_seen", id, nowSec);
            redis.opsForHash().putAll("rider:loc:" + id, Map.of(
                    "lat", String.valueOf(lat),
                    "lng", String.valueOf(lng),
                    "ts", String.valueOf(nowSec)
            ));
            ridersOut.add(Map.of(
                    "id", id,
                    "token", jwtService.generateToken(rider.getId(), ActorRole.RIDER),
                    "capacity", capacity
            ));
        }

        var restaurantsOut = new ArrayList<>();
        for (int i = 0; i < req.restaurants(); i++) {
            ActorEntity rest = actorRepository.save(
                    new ActorEntity(UUID.randomUUID(), "Restaurant-" + (i + 1), ActorRole.RESTAURANT, 0,
                            req.near().lat(), req.near().lng())
            );
            restaurantsOut.add(Map.of(
                    "id", rest.getId().toString(),
                    "token", jwtService.generateToken(rest.getId(), ActorRole.RESTAURANT)
            ));
        }

        var customersOut = new ArrayList<>();
        for (int i = 0; i < req.customers(); i++) {
            ActorEntity cust = actorRepository.save(
                    new ActorEntity(UUID.randomUUID(), "Customer-" + (i + 1), ActorRole.CUSTOMER, 0,
                            req.near().lat() + 0.01, req.near().lng() + 0.01)
            );
            customersOut.add(Map.of(
                    "id", cust.getId().toString(),
                    "token", jwtService.generateToken(cust.getId(), ActorRole.CUSTOMER)
            ));
        }

        return Map.of(
                "riders", ridersOut,
                "restaurants", restaurantsOut,
                "customers", customersOut
        );
    }
}
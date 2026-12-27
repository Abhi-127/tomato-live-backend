package com.tomato.tomato_live_backend.location;

import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
public class RiderLocationController {

    private final LocationService locationService;

    public RiderLocationController(LocationService locationService) {
        this.locationService = locationService;
    }

    public record LocationPingRequest(@NotNull Double lat, @NotNull Double lng) {}

    @PostMapping("/{id}/location")
    public Map<String, Object> updateLocation(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody LocationPingRequest req) {
        return locationService.recordPing(principal, id, req.lat(), req.lng());
    }
}
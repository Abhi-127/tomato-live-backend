package com.tomato.tomato_live_backend.dispatch;

import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
public class RiderOfferController {

    private final DispatchService dispatchService;

    public RiderOfferController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/{id}/offers")
    public Map<String, Object> listOffers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id) {
        return dispatchService.getPendingOffers(principal, id);
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    public Map<String, Object> acceptOffer(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            @PathVariable UUID offerId) {
        return dispatchService.acceptOffer(principal, id, offerId);
    }
}
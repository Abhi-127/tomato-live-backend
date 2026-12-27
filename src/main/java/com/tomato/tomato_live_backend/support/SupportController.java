package com.tomato.tomato_live_backend.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    public record SupportAskRequest(
            @NotNull @JsonProperty("order_id") UUID orderId,
            String question,
            String message
    ) {}

    @PostMapping("/ask")
    public Map<String, Object> ask(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody SupportAskRequest req) {
        String q = (req.question() != null && !req.question().isBlank()) ? req.question() : req.message();
        if (q == null || q.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_QUESTION", "Provide a question or message");
        }
        return supportService.ask(principal, req.orderId(), q);
    }
}
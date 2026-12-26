package com.tomato.tomato_live_backend.payment;

import com.tomato.tomato_live_backend.common.ApiException;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderRepository;
import com.tomato.tomato_live_backend.order.PaymentStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

    private final HmacVerifier hmacVerifier;
    private final WebhookEventRepository webhookEventRepository;
    private final OrderRepository orderRepository;
    private final ObjectMapper objectMapper;

    public PaymentWebhookController(HmacVerifier hmacVerifier,
                                    WebhookEventRepository webhookEventRepository,
                                    OrderRepository orderRepository,
                                    ObjectMapper objectMapper) {
        this.hmacVerifier = hmacVerifier;
        this.webhookEventRepository = webhookEventRepository;
        this.orderRepository = orderRepository;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/webhook")
    @Transactional
    public ResponseEntity<?> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) {

        // 1. Verify HMAC-SHA256 on exact raw body bytes + timestamp window
        hmacVerifier.verify(signature, rawBody);

        // 2. Parse JSON after signature check
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_JSON", "Malformed webhook JSON");
        }

        String eventId = root.path("id").asString("");
        String eventType = root.path("type").asString("");
        String orderIdStr = root.path("data").path("order_id").asString("");

        if (eventId.isBlank() || eventType.isBlank() || orderIdStr.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAYLOAD",
                    "Webhook requires id, type, and data.order_id");
        }

        // 3. Idempotency: ignore already-processed event IDs safely
        if (webhookEventRepository.existsById(eventId)) {
            return ResponseEntity.ok(Map.of("status", "already_processed", "event_id", eventId));
        }

        try {
            webhookEventRepository.saveAndFlush(new WebhookEventEntity(eventId, eventType));
        } catch (DataIntegrityViolationException ex) {
            return ResponseEntity.ok(Map.of("status", "already_processed", "event_id", eventId));
        }

        // 4. Update order payment status under row lock
        UUID orderId;
        try {
            orderId = UUID.fromString(orderIdStr);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_ORDER_ID", "Invalid order_id UUID");
        }

        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        if ("payment.succeeded".equals(eventType)) {
            order.setPaymentStatus(PaymentStatus.PAID);
        } else if ("payment.failed".equals(eventType)) {
            order.setPaymentStatus(PaymentStatus.FAILED);
        }
        order.setUpdatedAt(Instant.now());
        orderRepository.save(order);

        return ResponseEntity.ok(Map.of(
                "status", "processed",
                "event_id", eventId,
                "order_id", orderId.toString(),
                "payment_status", order.getPaymentStatus().name()
        ));
    }
}
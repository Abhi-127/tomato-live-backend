package com.tomato.tomato_live_backend.support;

import com.tomato.tomato_live_backend.actor.ActorRole;
import com.tomato.tomato_live_backend.auth.AuthPrincipal;
import com.tomato.tomato_live_backend.common.ApiException;
import com.tomato.tomato_live_backend.common.GeoUtil;
import com.tomato.tomato_live_backend.dispatch.OfferEntity;
import com.tomato.tomato_live_backend.dispatch.OfferRepository;
import com.tomato.tomato_live_backend.location.LocationService;
import com.tomato.tomato_live_backend.order.OrderEntity;
import com.tomato.tomato_live_backend.order.OrderRepository;
import com.tomato.tomato_live_backend.order.OrderStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.*;

@Service
public class SupportService {

    private final OrderRepository orderRepository;
    private final OfferRepository offerRepository;
    private final LocationService locationService;
    private final DelayClassifier delayClassifier;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final String geminiApiKey;

    public SupportService(OrderRepository orderRepository,
                          OfferRepository offerRepository,
                          LocationService locationService,
                          DelayClassifier delayClassifier,
                          ObjectMapper objectMapper,
                          @Value("${tomato.gemini-api-key:}") String geminiApiKey) {
        this.orderRepository = orderRepository;
        this.offerRepository = offerRepository;
        this.locationService = locationService;
        this.delayClassifier = delayClassifier;
        this.objectMapper = objectMapper;
        this.restClient = RestClient.create();
        this.geminiApiKey = geminiApiKey == null ? "" : geminiApiKey.trim();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> ask(AuthPrincipal principal, UUID orderId, String question) {
        // Tool 1: Fetch authoritative order state from PostgreSQL
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));

        boolean allowed = principal.role() == ActorRole.ADMIN
                || order.getCustomerId().equals(principal.actorId())
                || order.getRestaurantId().equals(principal.actorId())
                || principal.actorId().equals(order.getAssignedRiderId());
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Not allowed to query support for this order");
        }

        // Tool 2: Fetch dispatch offer history from PostgreSQL
        List<OfferEntity> offers = offerRepository.findByOrderId(orderId);

        // Tool 3: Fetch live rider location & compute ETA from Redis
        Integer etaMinutes = null;
        Map<String, Object> riderLoc = Map.of();
        if (order.getAssignedRiderId() != null) {
            riderLoc = locationService.getRiderLocation(order.getAssignedRiderId());
            if (riderLoc.containsKey("lat") && riderLoc.containsKey("lng")) {
                double lat = ((Number) riderLoc.get("lat")).doubleValue();
                double lng = ((Number) riderLoc.get("lng")).doubleValue();
                boolean beforePickup = order.getStatus() == OrderStatus.READY;
                double distKm = beforePickup
                        ? GeoUtil.haversineKm(lat, lng, order.getPickupLat(), order.getPickupLng())
                        + GeoUtil.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropLat(), order.getDropLng())
                        : GeoUtil.haversineKm(lat, lng, order.getDropLat(), order.getDropLng());
                etaMinutes = GeoUtil.estimateEtaMinutes(distKm, beforePickup);
            }
        }

        // Tool 4: Classify delay reason for ops
        String delayReason = delayClassifier.classify(order, offers);

        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("order_id", order.getId().toString());
        facts.put("status", order.getStatus().name());
        facts.put("payment_status", order.getPaymentStatus().name());
        facts.put("total", order.getTotal());
        facts.put("assigned_rider_id", order.getAssignedRiderId() == null ? null : order.getAssignedRiderId().toString());
        facts.put("rider_location", riderLoc.isEmpty() ? null : riderLoc);
        facts.put("eta_minutes", etaMinutes);
        facts.put("dispatch_attempts", offers.size());
        facts.put("delay_reason", delayReason);

        String answer = tryGeminiGroundedAnswer(question, facts);
        if (answer == null || answer.isBlank()) {
            answer = buildDeterministicGroundedAnswer(order, etaMinutes, delayReason, offers.size());
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("order_id", order.getId().toString());
        out.put("status", order.getStatus().name());
        out.put("delay_reason", delayReason);
        out.put("eta_minutes", etaMinutes);
        out.put("answer", answer);
        out.put("tools_called", List.of("get_order_details", "get_dispatch_offers", "get_rider_location_and_eta", "classify_delay_reason"));
        out.put("grounded_data", facts);
        return out;
    }

    private String tryGeminiGroundedAnswer(String question, Map<String, Object> facts) {
        if (geminiApiKey.isEmpty()) return null;
        try {
            String factsJson = objectMapper.writeValueAsString(facts);
            String prompt = "You are Tomato Live support. Answer the customer's question concisely in 1-3 sentences "
                    + "using ONLY the verified tool data below. NEVER invent a status, rider, or ETA not present in the data.\n"
                    + "Verified Tool Data: " + factsJson + "\n"
                    + "Customer Question: " + question;

            Map<String, Object> body = Map.of(
                    "contents", List.of(Map.of(
                            "parts", List.of(Map.of("text", prompt))
                    ))
            );

            String url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" + geminiApiKey;
            String raw = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode root = objectMapper.readTree(raw);
            return root.path("candidates").path(0).path("content").path("parts").path(0).path("text").asString("");
        } catch (Exception ignored) {
            return null;
        }
    }

    private String buildDeterministicGroundedAnswer(OrderEntity order, Integer etaMinutes,
                                                    String delayReason, int offerAttempts) {
        StringBuilder sb = new StringBuilder();
        sb.append("Your order ").append(order.getId())
                .append(" is currently in ").append(order.getStatus().name())
                .append(" status (payment: ").append(order.getPaymentStatus().name()).append("). ");

        if (order.getAssignedRiderId() != null) {
            sb.append("A rider has been assigned");
            if (etaMinutes != null) {
                sb.append(" with an estimated arrival of ").append(etaMinutes).append(" minutes");
            }
            sb.append(". ");
        } else if (order.getStatus() == OrderStatus.READY) {
            sb.append("We are currently assigning a nearby rider (dispatch attempts so far: ")
                    .append(offerAttempts).append("). ");
        }

        if (!"ON_TIME".equals(delayReason) && !"DELIVERED".equals(delayReason)) {
            sb.append("Detected status/delay reason: ").append(delayReason).append(".");
        }
        return sb.toString().trim();
    }
}
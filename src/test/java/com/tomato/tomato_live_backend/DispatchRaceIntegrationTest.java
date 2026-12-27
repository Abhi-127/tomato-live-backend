package com.tomato.tomato_live_backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class DispatchRaceIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    @Test
    void concurrentAcceptOnSameOffer_allowsExactlyOneWinner() throws Exception {
        String evalBody = """
                {"riders":1,"restaurants":1,"customers":1,"near":{"lat":26.9124,"lng":75.7873},"rider_capacity":1}
                """;
        HttpResponse<String> evalRes = post("/api/eval/actors", evalBody, null, null, null);
        assertEquals(200, evalRes.statusCode());
        JsonNode evalJson = objectMapper.readTree(evalRes.body());

        String riderId = evalJson.get("riders").get(0).get("id").asText();
        String riderToken = evalJson.get("riders").get(0).get("token").asText();
        String restId = evalJson.get("restaurants").get(0).get("id").asText();
        String restToken = evalJson.get("restaurants").get(0).get("token").asText();
        String custToken = evalJson.get("customers").get(0).get("token").asText();

        String orderBody = String.format(
                "{\"restaurant_id\":\"%s\",\"total\":350.00,\"pickup_lat\":26.9124,\"pickup_lng\":75.7873,\"drop_lat\":26.9200,\"drop_lng\":75.7950}",
                restId
        );
        HttpResponse<String> orderRes = post("/api/orders", orderBody, custToken, "race-" + UUID.randomUUID(), null);
        assertEquals(201, orderRes.statusCode());
        String orderId = objectMapper.readTree(orderRes.body()).get("id").asText();

        String whBody = String.format(
                "{\"id\":\"evt_%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":350.00}}",
                UUID.randomUUID(), orderId
        );
        HttpResponse<String> whRes = post("/api/payments/webhook", whBody, null, null, signWebhook(whBody));
        assertEquals(200, whRes.statusCode());

        assertEquals(200, post("/api/orders/" + orderId + "/status", "{\"status\":\"ACCEPTED\"}", restToken, null, null).statusCode());
        assertEquals(200, post("/api/orders/" + orderId + "/status", "{\"status\":\"READY\"}", restToken, null, null).statusCode());

        String offerId = null;
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline && offerId == null) {
            HttpResponse<String> offersRes = get("/api/riders/" + riderId + "/offers", riderToken);
            JsonNode offers = objectMapper.readTree(offersRes.body()).get("offers");
            if (offers != null && offers.isArray()) {
                for (JsonNode o : offers) {
                    if (orderId.equals(o.get("order_id").asText())) {
                        offerId = o.get("offer_id").asText();
                        break;
                    }
                }
            }
            if (offerId == null) {
                Thread.sleep(150);
            }
        }
        assertNotNull(offerId, "Expected dispatch worker to create an offer for READY order");

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger winners = new AtomicInteger(0);
        AtomicInteger rejected = new AtomicInteger(0);
        String targetOfferId = offerId;

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    HttpResponse<String> res = post(
                            "/api/riders/" + riderId + "/offers/" + targetOfferId + "/accept",
                            "{}", riderToken, null, null
                    );
                    if (res.statusCode() == 200) {
                        winners.incrementAndGet();
                    } else {
                        rejected.incrementAndGet();
                    }
                } catch (Exception ignored) {
                    rejected.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        assertTrue(done.await(15, TimeUnit.SECONDS));
        pool.shutdownNow();

        assertEquals(1, winners.get(), "Exactly one thread must win offer acceptance");
        assertEquals(threads - 1, rejected.get(), "All competing threads must be rejected");
    }

    @Test
    void idempotencyAndUnpaidAcceptAndForgedWebhook_enforced() throws Exception {
        String evalBody = """
                {"riders":1,"restaurants":1,"customers":1,"near":{"lat":26.9124,"lng":75.7873},"rider_capacity":2}
                """;
        JsonNode evalJson = objectMapper.readTree(post("/api/eval/actors", evalBody, null, null, null).body());
        String restId = evalJson.get("restaurants").get(0).get("id").asText();
        String restToken = evalJson.get("restaurants").get(0).get("token").asText();
        String custToken = evalJson.get("customers").get(0).get("token").asText();

        String idemKey = "idem-" + UUID.randomUUID();
        String orderBody = String.format(
                "{\"restaurant_id\":\"%s\",\"total\":199.00,\"pickup_lat\":26.9124,\"pickup_lng\":75.7873,\"drop_lat\":26.9200,\"drop_lng\":75.7950}",
                restId
        );
        HttpResponse<String> first = post("/api/orders", orderBody, custToken, idemKey, null);
        HttpResponse<String> second = post("/api/orders", orderBody, custToken, idemKey, null);
        assertEquals(201, first.statusCode());
        String firstId = objectMapper.readTree(first.body()).get("id").asText();
        String secondId = objectMapper.readTree(second.body()).get("id").asText();
        assertEquals(firstId, secondId, "Same Idempotency-Key must return the same order");

        HttpResponse<String> unpaidAccept = post("/api/orders/" + firstId + "/status", "{\"status\":\"ACCEPTED\"}", restToken, null, null);
        assertEquals(409, unpaidAccept.statusCode(), "Unpaid order ACCEPT must be rejected with 409");

        String whBody = String.format(
                "{\"id\":\"evt_%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"%s\",\"amount\":199.00}}",
                UUID.randomUUID(), firstId
        );
        HttpResponse<String> forged = post("/api/payments/webhook", whBody, null, null, "t=1700000000,v1=deadbeef");
        assertEquals(401, forged.statusCode(), "Forged webhook signature must be rejected with 401");
    }

    private HttpResponse<String> post(String path, String body, String token, String idemKey, String signature) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (idemKey != null) {
            builder.header("Idempotency-Key", idemKey);
        }
        if (signature != null) {
            builder.header("X-Signature", signature);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String signWebhook(String rawBody) throws Exception {
        long ts = Instant.now().getEpochSecond();
        String payload = ts + "." + rawBody;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String hex = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        return "t=" + ts + ",v1=" + hex;
    }
}
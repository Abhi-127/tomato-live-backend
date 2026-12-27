import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Simulator {

    private static final String WEBHOOK_SECRET = "whsec_aiopen_r2_test";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public static void main(String[] args) throws Exception {
        String baseUrl = args.length > 0 ? args[0] : "http://localhost:8081";
        int numRiders = args.length > 1 ? Integer.parseInt(args[1]) : 100;
        int numOrders = args.length > 2 ? Integer.parseInt(args[2]) : 300;

        System.out.println("=== Tomato Live Concurrency Simulator ===");
        System.out.println("Target: " + baseUrl + " | Riders: " + numRiders + " | Orders: " + numOrders);

        // 1. Seed actors via eval hook
        String actorBody = "{\"riders\":" + numRiders + ",\"restaurants\":10,\"customers\":20,"
                + "\"near\":{\"lat\":26.9124,\"lng\":75.7873},\"rider_capacity\":2}";
        var actorRes = post(baseUrl + "/api/eval/actors", actorBody, null, null);
        assertStatus(actorRes, 200, "POST /api/eval/actors");

        List<String[]> riders = extractIdTokens(extractArray(actorRes.body(), "riders"));
        List<String[]> restaurants = extractIdTokens(extractArray(actorRes.body(), "restaurants"));
        List<String[]> customers = extractIdTokens(extractArray(actorRes.body(), "customers"));
        System.out.println("[PASS] Created actors: riders=" + riders.size()
                + ", restaurants=" + restaurants.size() + ", customers=" + customers.size());

        // 2. Verify Idempotency + Illegal Transition + Webhook Security on 1 order
        String cToken = customers.get(0)[1];
        String rId = restaurants.get(0)[0];
        String rToken = restaurants.get(0)[1];
        String idemKey = "sim-idem-" + UUID.randomUUID();
        String orderPayload = "{\"restaurant_id\":\"" + rId + "\",\"total\":350.00}";

        var o1 = post(baseUrl + "/api/orders", orderPayload, cToken, Map.of("Idempotency-Key", idemKey));
        var o2 = post(baseUrl + "/api/orders", orderPayload, cToken, Map.of("Idempotency-Key", idemKey));
        String oid1 = extractField(o1.body(), "id");
        String oid2 = extractField(o2.body(), "id");
        if (!oid1.equals(oid2)) throw new RuntimeException("Idempotency FAILED: " + oid1 + " vs " + oid2);
        System.out.println("[PASS] Idempotent order creation verified: " + oid1);

        // Accepting before payment must fail (409)
        var unpaidAccept = post(baseUrl + "/api/orders/" + oid1 + "/status", "{\"status\":\"ACCEPTED\"}", rToken, null);
        if (unpaidAccept.statusCode() != 409) throw new RuntimeException("Expected 409 unpaid accept, got " + unpaidAccept.statusCode());
        System.out.println("[PASS] Unpaid order ACCEPT rejected (409)");

        // Forged webhook must fail (401)
        String whBody = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + oid1 + "\",\"amount\":350}}";
        var forged = post(baseUrl + "/api/payments/webhook", whBody, null, Map.of("X-Signature", "t=" + Instant.now().getEpochSecond() + ",v1=bad"));
        if (forged.statusCode() != 401) throw new RuntimeException("Expected 401 forged webhook, got " + forged.statusCode());
        System.out.println("[PASS] Forged webhook rejected (401)");

        // Valid signed webhook + replay idempotency
        String sig = signWebhook(whBody);
        var validWh = post(baseUrl + "/api/payments/webhook", whBody, null, Map.of("X-Signature", sig));
        var replayWh = post(baseUrl + "/api/payments/webhook", whBody, null, Map.of("X-Signature", sig));
        assertStatus(validWh, 200, "Valid webhook");
        assertStatus(replayWh, 200, "Replay webhook idempotency");
        System.out.println("[PASS] Signed webhook & idempotent replay verified");

        // Illegal state jump (PLACED -> DELIVERED) must fail (409)
        var illegal = post(baseUrl + "/api/orders/" + oid1 + "/status", "{\"status\":\"DELIVERED\"}", rToken, null);
        if (illegal.statusCode() != 409 && illegal.statusCode() != 403) {
            throw new RuntimeException("Illegal transition not rejected: " + illegal.statusCode());
        }
        System.out.println("[PASS] Illegal state transition rejected (" + illegal.statusCode() + ")");

        // AI Support grounded check
        var supportRes = post(baseUrl + "/api/support/ask",
                "{\"order_id\":\"" + oid1 + "\",\"question\":\"Where is my order?\"}", cToken, null);
        assertStatus(supportRes, 200, "POST /api/support/ask");
        if (!supportRes.body().contains("PLACED")) {
            throw new RuntimeException("AI Support did not return real status PLACED: " + supportRes.body());
        }
        System.out.println("[PASS] AI Support grounded answer verified");

        // 3. Concurrency Stress Test: numOrders + numRiders moving & racing to accept
        long startMs = System.currentTimeMillis();
        var executor = Executors.newVirtualThreadPerTaskExecutor();

        List<String> readyOrderIds = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch createLatch = new CountDownLatch(numOrders);
        for (int i = 0; i < numOrders; i++) {
            final int idx = i;
            executor.submit(() -> {
                try {
                    String[] cust = customers.get(idx % customers.size());
                    String[] rest = restaurants.get(idx % restaurants.size());
                    var cr = post(baseUrl + "/api/orders",
                            "{\"restaurant_id\":\"" + rest[0] + "\",\"total\":299.00}",
                            cust[1], Map.of("Idempotency-Key", "batch-" + idx + "-" + startMs));
                    String oid = extractField(cr.body(), "id");
                    String body = "{\"id\":\"evt_b_" + idx + "_" + startMs + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + oid + "\",\"amount\":299}}";
                    post(baseUrl + "/api/payments/webhook", body, null, Map.of("X-Signature", signWebhook(body)));
                    post(baseUrl + "/api/orders/" + oid + "/status", "{\"status\":\"ACCEPTED\"}", rest[1], null);
                    post(baseUrl + "/api/orders/" + oid + "/status", "{\"status\":\"READY\"}", rest[1], null);
                    readyOrderIds.add(oid);
                } catch (Exception e) {
                    System.err.println("Order setup error: " + e.getMessage());
                } finally {
                    createLatch.countDown();
                }
            });
        }
        createLatch.await();
        System.out.println("Created & marked READY: " + readyOrderIds.size() + " orders in "
                + (System.currentTimeMillis() - startMs) + " ms");

        // Track assignments & capacity across all 100 riders
        ConcurrentHashMap<String, String> orderToRider = new ConcurrentHashMap<>();
        AtomicInteger doubleAssignments = new AtomicInteger(0);
        AtomicInteger deliveredCount = new AtomicInteger(0);
        AtomicInteger riderLoopsDone = new AtomicInteger(0);

        CountDownLatch riderLatch = new CountDownLatch(riders.size());
        long deadlineMs = System.currentTimeMillis() + 120_000; // run up to 120s

        for (int i = 0; i < riders.size(); i++) {
            final int rIdx = i;
            final String riderId = riders.get(i)[0];
            final String riderTok = riders.get(i)[1];
            executor.submit(() -> {
                try {
                    double lat = 26.9124 + (rIdx % 5) * 0.001;
                    double lng = 75.7873 + (rIdx / 5) * 0.001;
                    while (System.currentTimeMillis() < deadlineMs && deliveredCount.get() < readyOrderIds.size()) {
                        lat += 0.0001;
                        post(baseUrl + "/api/riders/" + riderId + "/location",
                                "{\"lat\":" + lat + ",\"lng\":" + lng + "}", riderTok, null);

                        var offersRes = get(baseUrl + "/api/riders/" + riderId + "/offers", riderTok);
                        List<String[]> offers = extractOfferPairs(offersRes.body());
                        for (String[] pair : offers) {
                            String offerId = pair[0];
                            String orderId = pair[1];
                            // Fire 2 parallel accept calls on same offer to test race safety!
                            var f1 = executor.submit(() -> post(baseUrl + "/api/riders/" + riderId + "/offers/" + offerId + "/accept", "{}", riderTok, null));
                            var f2 = executor.submit(() -> post(baseUrl + "/api/riders/" + riderId + "/offers/" + offerId + "/accept", "{}", riderTok, null));
                            var a1 = f1.get();
                            var a2 = f2.get();
                            int okCount = (a1.statusCode() == 200 ? 1 : 0) + (a2.statusCode() == 200 ? 1 : 0);
                            if (okCount > 1) doubleAssignments.incrementAndGet();
                            if (okCount == 1) {
                                String prev = orderToRider.putIfAbsent(orderId, riderId);
                                if (prev != null && !prev.equals(riderId)) {
                                    doubleAssignments.incrementAndGet();
                                }
                                post(baseUrl + "/api/orders/" + orderId + "/status", "{\"status\":\"PICKED_UP\"}", riderTok, null);
                                post(baseUrl + "/api/orders/" + orderId + "/status", "{\"status\":\"DELIVERED\"}", riderTok, null);
                                deliveredCount.incrementAndGet();
                            }
                        }
                        Thread.sleep(150);
                    }
                    riderLoopsDone.incrementAndGet();
                } catch (Exception ignored) {
                } finally {
                    riderLatch.countDown();
                }
            });
        }
        riderLatch.await();
        executor.close();

        long elapsedSec = (System.currentTimeMillis() - startMs) / 1000;
        System.out.println("\n=== SIMULATION SUMMARY ===");
        System.out.println("Elapsed: " + elapsedSec + "s");
        System.out.println("Orders READY: " + readyOrderIds.size());
        System.out.println("Orders Assigned (unique): " + orderToRider.size());
        System.out.println("Orders Delivered: " + deliveredCount.get());
        System.out.println("Double Assignments: " + doubleAssignments.get());

        if (doubleAssignments.get() > 0) {
            throw new RuntimeException("FAILED: Double assignments detected = " + doubleAssignments.get());
        }
        System.out.println("[ALL CHECKS PASSED]");
    }

    private static HttpResponse<String> post(String url, String json, String token, Map<String, String> extra) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (extra != null) extra.forEach(b::header);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String url, String token) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(15))
                .GET();
        if (token != null) b.header("Authorization", "Bearer " + token);
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertStatus(HttpResponse<String> res, int expected, String label) {
        if (res.statusCode() != expected) {
            throw new RuntimeException(label + " failed: expected " + expected + ", got " + res.statusCode() + " -> " + res.body());
        }
    }

    private static String signWebhook(String rawBody) throws Exception {
        long t = Instant.now().getEpochSecond();
        String payload = t + "." + rawBody;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String hex = HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        return "t=" + t + ",v1=" + hex;
    }

    private static String extractArray(String json, String key) {
        int idx = json.indexOf("\"" + key + "\"");
        int start = json.indexOf('[', idx);
        int end = json.indexOf(']', start);
        return json.substring(start, end + 1);
    }

    private static String extractField(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (!m.find()) throw new RuntimeException("Missing field " + key + " in " + json);
        return m.group(1);
    }

    private static List<String[]> extractIdTokens(String arrayJson) {
        List<String[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\{[^}]+\\}").matcher(arrayJson);
        while (m.find()) {
            String obj = m.group();
            out.add(new String[]{extractField(obj, "id"), extractField(obj, "token")});
        }
        return out;
    }

    private static List<String[]> extractOfferPairs(String json) {
        List<String[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("\\{[^}]+\\}").matcher(json);
        while (m.find()) {
            String obj = m.group();
            if (obj.contains("offer_id") && obj.contains("order_id")) {
                out.add(new String[]{extractField(obj, "offer_id"), extractField(obj, "order_id")});
            }
        }
        return out;
    }
}
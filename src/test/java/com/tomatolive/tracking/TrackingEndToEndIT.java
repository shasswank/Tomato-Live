package com.tomatolive.tracking;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.payment.config.PaymentProperties;
import com.tomatolive.payment.service.PaymentWebhookService;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationStore;
import com.tomatolive.rider.service.RiderOfferService;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Live HTTP/SSE end-to-end test verifying Jackson 3 snake_case serialization,
 * authorization, AFTER_COMMIT rider location pushes, ETA nullability after PICKED_UP,
 * and automatic stream completion on terminal states (DELIVERED / CANCELLED).
 *
 * Run explicitly with: mvn -o test "-Dtest=TrackingEndToEndIT"
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.dispatch.outbox-poll-interval-ms=60000",
                "app.dispatch.offer-expiry-poll-interval-ms=60000"
        }
)
class TrackingEndToEndIT {

    private static final double REST_LAT = 12.9716;
    private static final double REST_LNG = 77.5946;

    @LocalServerPort private int port;

    @Autowired private AuthService authService;
    @Autowired private RestaurantLocationService restaurantLocationService;
    @Autowired private RiderRepository riderRepository;
    @Autowired private RiderService riderService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentWebhookService paymentWebhookService;
    @Autowired private PaymentProperties paymentProperties;
    @Autowired private DispatchService dispatchService;
    @Autowired private DispatchOfferRepository dispatchOfferRepository;
    @Autowired private RiderOfferService riderOfferService;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdRiderIds = new ArrayList<>();
    private final List<Long> createdOrderIds = new ArrayList<>();
    private final List<String> createdPaymentEventIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (Long orderId : createdOrderIds) {
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE order_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'ORDER' AND aggregate_id = ?", orderId);
        }
        for (String eventId : createdPaymentEventIds) {
            jdbcTemplate.update("DELETE FROM payment_events WHERE event_id = ?", eventId);
        }
        for (Long orderId : createdOrderIds) {
            jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        }
        for (Long riderId : createdRiderIds) {
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE rider_id = ?", riderId);
            jdbcTemplate.update("DELETE FROM riders WHERE id = ?", riderId);
            redisTemplate.opsForGeo().remove(RiderLocationStore.GEO_KEY, String.valueOf(riderId));
            redisTemplate.delete("rider:heartbeat:" + riderId);
        }
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM restaurant_locations WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdOrderIds.clear();
        createdPaymentEventIds.clear();
        createdRiderIds.clear();
        createdUserIds.clear();
    }

    @Test
    void sseTracking_streamsSnakeCaseLiveUpdatesAndClosesOnDelivered() throws Exception {
        AuthResponse customer = registerUser("SSE Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("SSE Restaurant", Role.RESTAURANT);
        AuthResponse riderAuth = registerUser("SSE Rider", Role.RIDER);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), REST_LAT, REST_LNG);

        Rider rider = riderRepository.saveAndFlush(new Rider(riderAuth.userId(), "SSE Rider", 2));
        createdRiderIds.add(rider.getId());
        riderService.updateLocation(rider.getId(), REST_LAT + 0.02, REST_LNG + 0.02, riderAuth.userId(), false);

        Order order = orderService.createOrder(
                new BigDecimal("450.00"), customer.userId(), restaurant.userId(), "sse-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), new BigDecimal("450.00"));
        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT);
        orderService.updateOrderStatus(order.getId(), OrderStatus.READY, restaurant.userId(), Role.RESTAURANT);

        dispatchService.createNextOffer(order.getId());
        DispatchOffer offer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow();
        riderOfferService.acceptOffer(rider.getId(), offer.getId(), riderAuth.userId(), false);

        HttpResponse<InputStream> response = openSse(order.getId(), customer.token());
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").contains("text/event-stream"));

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {

            // 1. Initial READY snapshot with snake_case keys and computed ETA
            JsonNode initial = readNextTrackingEvent(reader);
            assertEquals(order.getId(), initial.get("order_id").asLong());
            assertEquals("READY", initial.get("status").asText());
            assertEquals(rider.getId(), initial.get("rider_id").asLong());
            assertEquals(REST_LAT + 0.02, initial.get("rider_lat").asDouble(), 0.0001);
            assertEquals(REST_LNG + 0.02, initial.get("rider_lng").asDouble(), 0.0001);
            assertTrue(initial.get("rider_online").asBoolean());
            assertTrue(initial.get("distance_km").asDouble() > 0.0);
            assertTrue(initial.get("eta_minutes").asInt() >= 1);
            assertFalse(initial.get("updated_at").isNull());

            // 2. Live rider GPS update triggers AFTER_COMMIT SSE push with closer distance
            riderService.updateLocation(rider.getId(), REST_LAT + 0.005, REST_LNG + 0.005, riderAuth.userId(), false);
            JsonNode moved = readNextTrackingEvent(reader);
            assertEquals("READY", moved.get("status").asText());
            assertEquals(REST_LAT + 0.005, moved.get("rider_lat").asDouble(), 0.0001);
            assertEquals(REST_LNG + 0.005, moved.get("rider_lng").asDouble(), 0.0001);
            assertTrue(moved.get("distance_km").asDouble() < initial.get("distance_km").asDouble());

            // 3. PICKED_UP transition clears ETA (no delivery coordinates stored yet)
            orderService.updateOrderStatus(order.getId(), OrderStatus.PICKED_UP, riderAuth.userId(), Role.RIDER);
            JsonNode pickedUp = readNextTrackingEvent(reader);
            assertEquals("PICKED_UP", pickedUp.get("status").asText());
            assertTrue(pickedUp.path("distance_km").isNull() || pickedUp.path("distance_km").isMissingNode());
            assertTrue(pickedUp.path("eta_minutes").isNull() || pickedUp.path("eta_minutes").isMissingNode());

            // 4. DELIVERED transition pushes final event and closes SSE stream (EOF)
            orderService.updateOrderStatus(order.getId(), OrderStatus.DELIVERED, riderAuth.userId(), Role.RIDER);
            JsonNode delivered = readNextTrackingEvent(reader);
            assertEquals("DELIVERED", delivered.get("status").asText());
            assertStreamClosed(reader);
        }
    }

    @Test
    void sseTracking_forbidsOtherCustomerAndClosesImmediatelyForCancelledOrder() throws Exception {
        AuthResponse owner = registerUser("SSE Owner", Role.CUSTOMER);
        AuthResponse stranger = registerUser("SSE Stranger", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("SSE Rest 2", Role.RESTAURANT);

        Order order = orderService.createOrder(
                new BigDecimal("199.00"), owner.userId(), restaurant.userId(), "sse-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());

        HttpResponse<InputStream> forbidden = openSse(order.getId(), stranger.token());
        assertEquals(403, forbidden.statusCode());
        assertTrue(forbidden.headers().firstValue("Content-Type").orElse("").contains("application/json"));
        String forbiddenBody = new String(forbidden.body().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(403, objectMapper.readTree(forbiddenBody).get("status").asInt());
        forbidden.body().close();

        orderService.updateOrderStatus(order.getId(), OrderStatus.CANCELLED, owner.userId(), Role.CUSTOMER);

        HttpResponse<InputStream> cancelledResp = openSse(order.getId(), owner.token());
        assertEquals(200, cancelledResp.statusCode());

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(cancelledResp.body(), StandardCharsets.UTF_8))) {
            JsonNode cancelled = readNextTrackingEvent(reader);
            assertEquals(order.getId(), cancelled.get("order_id").asLong());
            assertEquals("CANCELLED", cancelled.get("status").asText());
            assertStreamClosed(reader);
        }
    }

    private HttpResponse<InputStream> openSse(Long orderId, String bearerToken) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/orders/" + orderId + "/track"))
                .header("Authorization", "Bearer " + bearerToken)
                .header("Accept", "text/event-stream")
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
    }

    private JsonNode readNextTrackingEvent(BufferedReader reader) throws Exception {
        String eventName = null;
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (data.length() > 0) {
                    assertEquals("tracking", eventName, "Expected SSE event name 'tracking'");
                    return objectMapper.readTree(data.toString());
                }
                eventName = null;
                continue;
            }
            if (line.startsWith("event:")) {
                eventName = line.substring("event:".length()).trim();
            } else if (line.startsWith("data:")) {
                if (data.length() > 0) {
                    data.append('\n');
                }
                data.append(line.substring("data:".length()).trim());
            }
        }
        fail("SSE stream ended before receiving next 'tracking' event");
        return null;
    }

    private void assertStreamClosed(BufferedReader reader) throws Exception {
        String line;
        while ((line = reader.readLine()) != null) {
            assertTrue(line.isBlank(), "Expected stream EOF after terminal event, got: " + line);
        }
    }

    private AuthResponse registerUser(String name, Role role) {
        String email = "sse-it-" + UUID.randomUUID() + "@tomato-live.invalid";
        AuthResponse response = authService.register(new RegisterRequest(name, email, "SsePass123!", role));
        createdUserIds.add(response.userId());
        return response;
    }

    private void markPaidViaWebhook(Long orderId, BigDecimal amount) {
        String eventId = "evt-sse-" + UUID.randomUUID();
        createdPaymentEventIds.add(eventId);
        String body = String.format(
                "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":%d,\"amount\":%s}}",
                eventId, orderId, amount.toPlainString()
        );
        long ts = Instant.now().getEpochSecond();
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(paymentProperties.webhookSecret(), ts + "." + body);
        paymentWebhookService.processWebhook("t=" + ts + ",v1=" + sig, body);
    }
}

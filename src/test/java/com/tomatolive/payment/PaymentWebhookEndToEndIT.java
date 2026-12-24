package com.tomatolive.payment;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.common.exception.InvalidSignatureException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.payment.config.PaymentProperties;
import com.tomatolive.payment.service.PaymentWebhookService;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Isolated PostgreSQL integration test for payment webhook idempotency under concurrency,
 * rollback on CANCELLED orders, signature verification, and NUMERIC(10,2) validation.
 *
 * Run explicitly with: mvn -o test "-Dtest=PaymentWebhookEndToEndIT"
 */
@SpringBootTest(properties = {
        "app.dispatch.outbox-poll-interval-ms=60000",
        "app.dispatch.offer-expiry-poll-interval-ms=60000"
})
class PaymentWebhookEndToEndIT {

    @Autowired private AuthService authService;
    @Autowired private OrderService orderService;
    @Autowired private PaymentWebhookService paymentWebhookService;
    @Autowired private PaymentProperties paymentProperties;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> createdUserIds = new ArrayList<>();
    private final List<Long> createdOrderIds = new ArrayList<>();
    private final List<String> createdEventIds = new ArrayList<>();

    @AfterEach
    void cleanup() {
        for (String eventId : createdEventIds) {
            jdbcTemplate.update("DELETE FROM payment_events WHERE event_id = ?", eventId);
        }
        for (Long orderId : createdOrderIds) {
            jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        }
        for (Long userId : createdUserIds) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
        createdEventIds.clear();
        createdOrderIds.clear();
        createdUserIds.clear();
    }

    @Test
    void concurrentDuplicatePaymentWebhook_processesExactlyOnce() throws Exception {
        AuthResponse customer = registerUser("Pay Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("Pay Restaurant", Role.RESTAURANT);
        Order order = orderService.createOrder(
                new BigDecimal("450.00"), customer.userId(), restaurant.userId(), "pay-it-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());

        String eventId = "evt-race-" + UUID.randomUUID();
        createdEventIds.add(eventId);
        String body = String.format(
                "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":%d,\"amount\":450.00}}",
                eventId, order.getId()
        );
        String signature = sign(body);

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger processed = new AtomicInteger();
        AtomicInteger duplicates = new AtomicInteger();
        List<Throwable> unexpected = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        Map<String, String> res = paymentWebhookService.processWebhook(signature, body);
                        if ("processed".equals(res.get("status"))) {
                            processed.incrementAndGet();
                        } else if ("duplicate".equals(res.get("status"))) {
                            duplicates.incrementAndGet();
                        } else {
                            synchronized (unexpected) {
                                unexpected.add(new AssertionError("Unexpected status: " + res));
                            }
                        }
                    } catch (Throwable ex) {
                        synchronized (unexpected) {
                            unexpected.add(ex);
                        }
                    }
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            for (Future<?> f : futures) {
                f.get(15, TimeUnit.SECONDS);
            }
        }

        assertTrue(unexpected.isEmpty(), "Unexpected errors: " + unexpected);
        assertEquals(1, processed.get(), "Exactly one delivery should be processed");
        assertEquals(threads - 1, duplicates.get(), "All other deliveries must be reported as duplicate");

        Integer eventRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_events WHERE event_id = ?", Integer.class, eventId
        );
        assertEquals(1, eventRows);

        Order updated = orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER);
        assertEquals(PaymentStatus.PAID, updated.getPaymentStatus());
        assertNotNull(updated.getPaidAt());
    }

    @Test
    void paymentSucceededOnCancelledOrder_rollsBackPaymentEventAndKeepsPending() {
        AuthResponse customer = registerUser("Pay Cancel Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("Pay Cancel Restaurant", Role.RESTAURANT);
        Order order = orderService.createOrder(
                new BigDecimal("300.00"), customer.userId(), restaurant.userId(), "pay-it-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        orderService.updateOrderStatus(order.getId(), OrderStatus.CANCELLED, customer.userId(), Role.CUSTOMER);

        String eventId = "evt-cancel-" + UUID.randomUUID();
        createdEventIds.add(eventId);
        String body = String.format(
                "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":%d,\"amount\":300.00}}",
                eventId, order.getId()
        );

        assertThrows(
                IllegalStateException.class,
                () -> paymentWebhookService.processWebhook(sign(body), body)
        );

        Integer eventRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_events WHERE event_id = ?", Integer.class, eventId
        );
        assertEquals(0, eventRows, "payment_events insert must roll back when order update fails");

        Order reloaded = orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER);
        assertEquals(OrderStatus.CANCELLED, reloaded.getStatus());
        assertEquals(PaymentStatus.PENDING, reloaded.getPaymentStatus());
    }

    @Test
    void forgedSignatureAndExcessPrecision_areRejectedWithoutPersistingEvent() {
        String eventId = "evt-bad-" + UUID.randomUUID();
        createdEventIds.add(eventId);
        String body = String.format(
                "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":999999,\"amount\":100.123}}",
                eventId
        );

        assertThrows(
                InvalidSignatureException.class,
                () -> paymentWebhookService.processWebhook("t=" + Instant.now().getEpochSecond() + ",v1=bad", body)
        );
        assertThrows(
                IllegalArgumentException.class,
                () -> paymentWebhookService.processWebhook(sign(body), body)
        );

        Integer eventRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM payment_events WHERE event_id = ?", Integer.class, eventId
        );
        assertEquals(0, eventRows);
    }

    private AuthResponse registerUser(String name, Role role) {
        String email = "pay-it-" + UUID.randomUUID() + "@tomato-live.invalid";
        AuthResponse response = authService.register(new RegisterRequest(name, email, "PayPass123!", role));
        createdUserIds.add(response.userId());
        return response;
    }

    private String sign(String body) {
        long ts = Instant.now().getEpochSecond();
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(paymentProperties.webhookSecret(), ts + "." + body);
        return "t=" + ts + ",v1=" + sig;
    }
}

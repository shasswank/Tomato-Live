package com.tomatolive.dispatch;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.entity.OutboxEvent;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.dispatch.repository.OutboxEventRepository;
import com.tomatolive.dispatch.service.DispatchOfferExpiryService;
import com.tomatolive.dispatch.service.DispatchService;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.payment.config.PaymentProperties;
import com.tomatolive.payment.service.PaymentWebhookService;
import com.tomatolive.payment.service.WebhookSignatureVerifier;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.dto.RiderOffersResponse;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationStore;
import com.tomatolive.rider.service.RiderOfferService;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Isolated end-to-end test exercising real PostgreSQL, Redis GEO + heartbeat TTL,
 * transactional outbox, RabbitMQ consumer, 30s offer expiry, offer acceptance,
 * and rider capacity release on delivery.
 *
 * Uses isolated Bengaluru coordinates so tests never collide with local Kanpur/Lucknow data.
 * Run explicitly with: mvn test "-Dtest=DispatchEndToEndIT"
 */
@SpringBootTest(properties = {
        "app.dispatch.outbox-poll-interval-ms=250",
        "app.dispatch.offer-expiry-poll-interval-ms=60000"
})
class DispatchEndToEndIT {

    // Isolated coordinates far from existing local Kanpur/Lucknow rows
    private static final double BASE_LAT = 12.9716;
    private static final double BASE_LNG = 77.5946;
    private static final double FAR_LAT = 13.5000;
    private static final double FAR_LNG = 78.5000;

    @Autowired private AuthService authService;
    @Autowired private RestaurantLocationService restaurantLocationService;
    @Autowired private RiderRepository riderRepository;
    @Autowired private RiderService riderService;
    @Autowired private RiderLocationStore riderLocationStore;
    @Autowired private OrderService orderService;
    @Autowired private PaymentWebhookService paymentWebhookService;
    @Autowired private PaymentProperties paymentProperties;
    @Autowired private DispatchOfferRepository dispatchOfferRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private DispatchOfferExpiryService expiryService;
    @Autowired private DispatchService dispatchService;
    @Autowired private RiderOfferService riderOfferService;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;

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
    void fullDispatchLifecycle_assignsNearestRiderAcceptsAndReleasesCapacityOnDelivery() throws Exception {
        AuthResponse customer = registerUser("E2E Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), BASE_LAT, BASE_LNG);

        Rider nearRider = createOnlineRider("E2E Near Rider", 2, BASE_LAT, BASE_LNG);
        createOnlineRider("E2E Far Rider", 2, BASE_LAT + 0.01, BASE_LNG + 0.01);

        assertTrue(riderLocationStore.isOnline(nearRider.getId()));
        Long ttl = redisTemplate.getExpire("rider:heartbeat:" + nearRider.getId());
        assertNotNull(ttl);
        assertTrue(ttl > 0 && ttl <= 60, "Expected heartbeat TTL in (0, 60], got " + ttl);

        Order order = placePayAcceptAndMarkReady(customer.userId(), restaurant.userId(), new BigDecimal("450.00"));

        DispatchOffer offer = awaitPendingOffer(order.getId(), Duration.ofSeconds(8));
        assertEquals(nearRider.getId(), offer.getRiderId());

        long timeoutSeconds = Duration.between(offer.getCreatedAt(), offer.getExpiresAt()).getSeconds();
        assertTrue(timeoutSeconds >= 28 && timeoutSeconds <= 32,
                "Expected ~30s offer timeout, got " + timeoutSeconds + "s");

        riderOfferService.acceptOffer(nearRider.getId(), offer.getId(), nearRider.getUserId(), false);

        Order assignedOrder = orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER);
        assertEquals(nearRider.getId(), assignedOrder.getAssignedRiderId());
        assertEquals(1, riderRepository.findById(nearRider.getId()).orElseThrow().getActiveOrders());

        // Progress to DELIVERED and verify capacity is released back to 0
        orderService.updateOrderStatus(order.getId(), OrderStatus.PICKED_UP, nearRider.getUserId(), Role.RIDER);
        orderService.updateOrderStatus(order.getId(), OrderStatus.DELIVERED, nearRider.getUserId(), Role.RIDER);
        assertEquals(0, riderRepository.findById(nearRider.getId()).orElseThrow().getActiveOrders());
    }

    @Test
    void refreshingRiderLocationDoesNotRemovePendingOfferAndThreeRidersReceiveSequentialOffers() throws Exception {
        AuthResponse customer = registerUser("E2E Location Refresh Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Location Refresh Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), BASE_LAT, BASE_LNG);

        Rider rider1 = createOnlineRider("E2E Refresh Rider 1", 2, BASE_LAT, BASE_LNG);
        Rider rider2 = createOnlineRider("E2E Refresh Rider 2", 2, BASE_LAT + 0.005, BASE_LNG + 0.005);
        Rider rider3 = createOnlineRider("E2E Refresh Rider 3", 2, BASE_LAT + 0.01, BASE_LNG + 0.01);

        Order order = placePayAcceptAndMarkReady(
                customer.userId(), restaurant.userId(), new BigDecimal("325.00")
        );

        DispatchOffer firstOffer = awaitPendingOffer(order.getId(), Duration.ofSeconds(8));
        assertEquals(rider1.getId(), firstOffer.getRiderId());

        RiderOffersResponse firstBeforeRefresh = riderOfferService.getActiveOffers(
                rider1.getId(), rider1.getUserId(), false
        );
        assertTrue(firstBeforeRefresh.offers().stream()
                .anyMatch(offer -> offer.offerId().equals(firstOffer.getId())
                        && offer.orderId().equals(order.getId())));

        // Reproduce the reported Postman sequence: refresh GPS after READY while
        // the 30-second offer is still pending, then immediately fetch offers.
        riderService.updateLocation(
                rider1.getId(), BASE_LAT + 0.0001, BASE_LNG + 0.0001,
                rider1.getUserId(), false
        );
        riderService.heartbeat(rider1.getId(), rider1.getUserId(), false);

        RiderOffersResponse firstAfterRefresh = riderOfferService.getActiveOffers(
                rider1.getId(), rider1.getUserId(), false
        );
        assertTrue(firstAfterRefresh.offers().stream()
                        .anyMatch(offer -> offer.offerId().equals(firstOffer.getId())
                                && offer.orderId().equals(order.getId())),
                "Refreshing GPS must not remove a pending, unexpired offer");

        // Expire deterministically rather than sleeping for the production 30s TTL.
        expireNow(firstOffer);
        expiryService.processExpiredOffers();

        DispatchOffer secondOffer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow(() -> new AssertionError("Expected second rider offer"));
        assertEquals(rider2.getId(), secondOffer.getRiderId());

        riderService.updateLocation(
                rider2.getId(), BASE_LAT + 0.0051, BASE_LNG + 0.0051,
                rider2.getUserId(), false
        );
        riderService.heartbeat(rider2.getId(), rider2.getUserId(), false);
        RiderOffersResponse secondAfterRefresh = riderOfferService.getActiveOffers(
                rider2.getId(), rider2.getUserId(), false
        );
        assertTrue(secondAfterRefresh.offers().stream()
                        .anyMatch(offer -> offer.offerId().equals(secondOffer.getId())),
                "Refreshing the second rider's GPS must preserve its pending offer");

        expireNow(secondOffer);
        expiryService.processExpiredOffers();

        DispatchOffer thirdOffer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow(() -> new AssertionError("Expected third rider offer"));
        assertEquals(rider3.getId(), thirdOffer.getRiderId());
        assertTrue(riderOfferService.getActiveOffers(
                rider3.getId(), rider3.getUserId(), false
        ).offers().stream().anyMatch(offer -> offer.offerId().equals(thirdOffer.getId())));
    }

    private void expireNow(DispatchOffer offer) {
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5);
        jdbcTemplate.update(
                "UPDATE dispatch_offers SET expires_at = ? WHERE id = ?",
                past, offer.getId()
        );
    }

    @Test
    void offerExpiry_movesToNextEligibleRider() throws Exception {
        AuthResponse customer = registerUser("E2E Exp Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Exp Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), BASE_LAT, BASE_LNG);

        Rider rider1 = createOnlineRider("E2E Rider 1", 2, BASE_LAT, BASE_LNG);
        Rider rider2 = createOnlineRider("E2E Rider 2", 2, BASE_LAT + 0.005, BASE_LNG + 0.005);

        Order order = placePayAcceptAndMarkReady(customer.userId(), restaurant.userId(), new BigDecimal("300.00"));

        DispatchOffer firstOffer = awaitPendingOffer(order.getId(), Duration.ofSeconds(8));
        assertEquals(rider1.getId(), firstOffer.getRiderId());

        // Simulate 30s timeout deterministically without sleeping 30 real seconds
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5);
        jdbcTemplate.update("UPDATE dispatch_offers SET expires_at = ? WHERE id = ?", past, firstOffer.getId());

        expiryService.processExpiredOffers();

        DispatchOffer reloadedFirst = dispatchOfferRepository.findById(firstOffer.getId()).orElseThrow();
        assertEquals(DispatchOffer.Status.EXPIRED, reloadedFirst.getStatus());

        DispatchOffer secondOffer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow(() -> new AssertionError("Expected replacement PENDING offer for next rider"));
        assertEquals(rider2.getId(), secondOffer.getRiderId());
    }

    @Test
    void outOfRadiusMismatch_createsNoOffer() {
        AuthResponse customer = registerUser("E2E Far Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Far Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), FAR_LAT, FAR_LNG);

        createOnlineRider("E2E Distant Rider", 2, BASE_LAT, BASE_LNG);

        Order order = orderService.createOrder(
                new BigDecimal("250.00"), customer.userId(), restaurant.userId(), "e2e-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), new BigDecimal("250.00"));
        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT);
        jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", order.getId());

        dispatchService.createNextOffer(order.getId());

        assertTrue(dispatchOfferRepository.findByOrderId(order.getId()).isEmpty());
    }

    @Test
    void simultaneousAcceptOffer_allowsExactlyOneWinnerAndIncrementsActiveOrdersOnce() throws Exception {
        AuthResponse customer = registerUser("E2E Race Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Race Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), BASE_LAT, BASE_LNG);
        Rider rider = createOnlineRider("E2E Race Rider", 2, BASE_LAT, BASE_LNG);

        Order order = orderService.createOrder(
                new BigDecimal("350.00"), customer.userId(), restaurant.userId(), "e2e-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), new BigDecimal("350.00"));
        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT);
        jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", order.getId());

        dispatchService.createNextOffer(order.getId());
        DispatchOffer offer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow();

        int threads = 4;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Throwable> unexpected = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        riderOfferService.acceptOffer(rider.getId(), offer.getId(), rider.getUserId(), false);
                        successes.incrementAndGet();
                    } catch (IllegalStateException ex) {
                        conflicts.incrementAndGet();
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
        assertEquals(1, successes.get(), "Exactly one accept should succeed");
        assertEquals(threads - 1, conflicts.get(), "All other accepts must fail with IllegalStateException");
        assertEquals(1, riderRepository.findById(rider.getId()).orElseThrow().getActiveOrders());
        assertEquals(rider.getId(), orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER).getAssignedRiderId());
    }

    @Test
    void concurrentAcceptAndExpiry_neverDoubleAssignsOrDoubleIncrements() throws Exception {
        AuthResponse customer = registerUser("E2E ExpRace Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E ExpRace Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), BASE_LAT, BASE_LNG);
        Rider rider1 = createOnlineRider("E2E ExpRace Rider 1", 2, BASE_LAT, BASE_LNG);
        Rider rider2 = createOnlineRider("E2E ExpRace Rider 2", 2, BASE_LAT + 0.005, BASE_LNG + 0.005);

        Order order = orderService.createOrder(
                new BigDecimal("300.00"), customer.userId(), restaurant.userId(), "e2e-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), new BigDecimal("300.00"));
        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT);
        jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", order.getId());

        dispatchService.createNextOffer(order.getId());
        DispatchOffer firstOffer = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow();
        assertEquals(rider1.getId(), firstOffer.getRiderId());

        // Set expires_at just in the past so expiry and accept race on the Order lock
        OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(2);
        jdbcTemplate.update("UPDATE dispatch_offers SET expires_at = ? WHERE id = ?", past, firstOffer.getId());

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acceptSucceeded = new AtomicInteger();

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> acceptFuture = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    riderOfferService.acceptOffer(rider1.getId(), firstOffer.getId(), rider1.getUserId(), false);
                    acceptSucceeded.incrementAndGet();
                } catch (IllegalStateException expected) {
                    // Expected when offer is already expired
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            Future<?> expiryFuture = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    expiryService.processExpiredOffers();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            acceptFuture.get(15, TimeUnit.SECONDS);
            expiryFuture.get(15, TimeUnit.SECONDS);
        }

        // Regardless of which lock ran first, accept must fail (expired), rider1 must stay unassigned,
        // and offer1 must be EXPIRED with a replacement PENDING offer for rider2.
        assertEquals(0, acceptSucceeded.get());
        assertNull(orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER).getAssignedRiderId());
        assertEquals(0, riderRepository.findById(rider1.getId()).orElseThrow().getActiveOrders());
        assertEquals(DispatchOffer.Status.EXPIRED, dispatchOfferRepository.findById(firstOffer.getId()).orElseThrow().getStatus());
        DispatchOffer replacement = dispatchOfferRepository
                .findByOrderIdAndStatus(order.getId(), DispatchOffer.Status.PENDING)
                .orElseThrow();
        assertEquals(rider2.getId(), replacement.getRiderId());
    }

    @Test
    void concurrentOrderStatusUpdates_allowsExactlyOneConflictingTransition() throws Exception {
        AuthResponse customer = registerUser("E2E StatusRace Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E StatusRace Restaurant", Role.RESTAURANT);
        Order order = orderService.createOrder(
                new BigDecimal("400.00"), customer.userId(), restaurant.userId(), "e2e-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), new BigDecimal("400.00"));
        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        List<Throwable> unexpected = new ArrayList<>();

        // ACCEPTED -> CANCELLED and ACCEPTED -> READY are mutually exclusive in both lock orders
        // (READY -> CANCELLED and CANCELLED -> READY are both invalid).
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> cancelFuture = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    orderService.updateOrderStatus(order.getId(), OrderStatus.CANCELLED, customer.userId(), Role.ADMIN);
                    successes.incrementAndGet();
                } catch (IllegalStateException ex) {
                    conflicts.incrementAndGet();
                } catch (Throwable ex) {
                    synchronized (unexpected) {
                        unexpected.add(ex);
                    }
                }
            });
            Future<?> readyFuture = pool.submit(() -> {
                ready.countDown();
                try {
                    start.await(5, TimeUnit.SECONDS);
                    orderService.updateOrderStatus(order.getId(), OrderStatus.READY, restaurant.userId(), Role.ADMIN);
                    successes.incrementAndGet();
                } catch (IllegalStateException ex) {
                    conflicts.incrementAndGet();
                } catch (Throwable ex) {
                    synchronized (unexpected) {
                        unexpected.add(ex);
                    }
                }
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            cancelFuture.get(15, TimeUnit.SECONDS);
            readyFuture.get(15, TimeUnit.SECONDS);
        }

        assertTrue(unexpected.isEmpty(), "Unexpected errors: " + unexpected);
        assertEquals(1, successes.get(), "Exactly one transition must win");
        assertEquals(1, conflicts.get(), "Conflicting transition must fail with IllegalStateException");
        OrderStatus finalStatus = orderService.getOrderById(order.getId(), customer.userId(), Role.CUSTOMER).getStatus();
        assertTrue(finalStatus == OrderStatus.CANCELLED || finalStatus == OrderStatus.READY);
    }

    @Test
    void outboxSkipLocked_skipsRowsLockedByAnotherInstance() throws Exception {
        AuthResponse customer = registerUser("E2E Outbox Customer", Role.CUSTOMER);
        AuthResponse restaurant = registerUser("E2E Outbox Restaurant", Role.RESTAURANT);
        Order order = orderService.createOrder(
                new BigDecimal("199.00"), customer.userId(), restaurant.userId(), "e2e-" + UUID.randomUUID()
        );
        createdOrderIds.add(order.getId());

        OutboxEvent inserted = outboxEventRepository.saveAndFlush(new OutboxEvent(
                "ORDER",
                order.getId(),
                "ORDER_READY",
                java.util.Map.of("orderId", order.getId(), "restaurantUserId", restaurant.userId())
        ));

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<List<Long>> holder = pool.submit(() -> tx.execute(status -> {
                List<Long> ids = outboxEventRepository.findTop50PendingForUpdateSkipLocked()
                        .stream()
                        .map(OutboxEvent::getId)
                        .toList();
                locked.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return ids;
            }));

            assertTrue(locked.await(5, TimeUnit.SECONDS));
            List<Long> concurrentClaim = tx.execute(status ->
                    outboxEventRepository.findTop50PendingForUpdateSkipLocked()
                            .stream()
                            .map(OutboxEvent::getId)
                            .toList()
            );
            assertNotNull(concurrentClaim);
            assertFalse(concurrentClaim.contains(inserted.getId()),
                    "Second transaction must skip outbox row locked by first transaction");

            release.countDown();
            List<Long> holderIds = holder.get(10, TimeUnit.SECONDS);
            assertNotNull(holderIds);
            assertTrue(holderIds.contains(inserted.getId()));
        }
    }

    private AuthResponse registerUser(String name, Role role) {
        String email = "e2e-" + UUID.randomUUID() + "@tomato-live.invalid";
        AuthResponse response = authService.register(new RegisterRequest(name, email, "E2ePass123!", role));
        createdUserIds.add(response.userId());
        return response;
    }

    private Rider createOnlineRider(String name, int capacity, double lat, double lng) {
        AuthResponse auth = registerUser(name, Role.RIDER);
        Rider rider = riderRepository.saveAndFlush(new Rider(auth.userId(), name, capacity));
        createdRiderIds.add(rider.getId());
        riderService.updateLocation(rider.getId(), lat, lng, auth.userId(), false);
        riderService.heartbeat(rider.getId(), auth.userId(), false);
        return rider;
    }

    private Order placePayAcceptAndMarkReady(Long customerUserId, Long restaurantUserId, BigDecimal total) {
        Order order = orderService.createOrder(total, customerUserId, restaurantUserId, "e2e-" + UUID.randomUUID());
        createdOrderIds.add(order.getId());
        markPaidViaWebhook(order.getId(), total);
        Order afterPay = orderService.getOrderById(order.getId(), customerUserId, Role.CUSTOMER);
        assertEquals(PaymentStatus.PAID, afterPay.getPaymentStatus());

        orderService.updateOrderStatus(order.getId(), OrderStatus.ACCEPTED, restaurantUserId, Role.RESTAURANT);
        return orderService.updateOrderStatus(order.getId(), OrderStatus.READY, restaurantUserId, Role.RESTAURANT);
    }

    private void markPaidViaWebhook(Long orderId, BigDecimal amount) {
        String eventId = "evt-e2e-" + UUID.randomUUID();
        createdPaymentEventIds.add(eventId);
        String body = String.format(
                "{\"id\":\"%s\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":%d,\"amount\":%s}}",
                eventId, orderId, amount.toPlainString()
        );
        long ts = Instant.now().getEpochSecond();
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(paymentProperties.webhookSecret(), ts + "." + body);
        paymentWebhookService.processWebhook("t=" + ts + ",v1=" + sig, body);
    }

    private DispatchOffer awaitPendingOffer(Long orderId, Duration timeout) throws InterruptedException {
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline)) {
            Optional<DispatchOffer> found = dispatchOfferRepository
                    .findByOrderIdAndStatus(orderId, DispatchOffer.Status.PENDING);
            if (found.isPresent()) {
                return found.get();
            }
            Thread.sleep(150);
        }
        fail("Timed out waiting for PENDING dispatch offer for order " + orderId);
        return null;
    }
}

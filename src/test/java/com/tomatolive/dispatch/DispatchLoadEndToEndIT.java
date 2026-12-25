package com.tomatolive.dispatch;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderOfferService;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "app.dispatch.outbox-poll-interval-ms=100",
        "app.dispatch.offer-expiry-poll-interval-ms=500"
})
class DispatchLoadEndToEndIT {

    private static final int RIDER_COUNT = 100;
    private static final int ORDER_COUNT = 300;
    private static final int RIDER_CAPACITY = 2;
    private static final int MAX_ASSIGNMENTS = RIDER_COUNT * RIDER_CAPACITY;
    private static final double LAT = 12.9716;
    private static final double LNG = 77.5946;
    private static final BigDecimal ORDER_TOTAL = new BigDecimal("25.00");

    @Autowired private AuthService authService;
    @Autowired private RestaurantLocationService restaurantLocationService;
    @Autowired private RiderRepository riderRepository;
    @Autowired private RiderService riderService;
    @Autowired private OrderService orderService;
    @Autowired private RiderOfferService riderOfferService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private StringRedisTemplate redisTemplate;
    @Autowired private NamedParameterJdbcTemplate namedJdbc;
    @Autowired private RabbitTemplate rabbitTemplate;

    private final List<Long> userIds = new CopyOnWriteArrayList<>();
    private final List<Long> riderIds = new CopyOnWriteArrayList<>();
    private final java.util.Set<Long> orderIds = ConcurrentHashMap.newKeySet();
    private final Map<Long, Long> riderUserIds = new ConcurrentHashMap<>();
    private Long restaurantUserId;

    @AfterEach
    void cleanup() {
        if (!orderIds.isEmpty()) {
            jdbcTemplate.update(
                    "DELETE FROM dispatch_offers WHERE order_id IN (" + placeholders(orderIds.size()) + ")",
                    orderIds.toArray()
            );
            jdbcTemplate.update(
                    "DELETE FROM outbox_events WHERE aggregate_type = 'ORDER' AND aggregate_id IN (" + placeholders(orderIds.size()) + ")",
                    orderIds.toArray()
            );
            jdbcTemplate.update(
                    "DELETE FROM orders WHERE id IN (" + placeholders(orderIds.size()) + ")",
                    orderIds.toArray()
            );
        }

        for (Long riderId : riderIds) {
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE rider_id = ?", riderId);
            redisTemplate.opsForGeo().remove("riders:geo", riderId.toString());
            redisTemplate.delete("rider:heartbeat:" + riderId);
            jdbcTemplate.update("DELETE FROM riders WHERE id = ?", riderId);
        }

        if (restaurantUserId != null) {
            jdbcTemplate.update("DELETE FROM restaurant_locations WHERE user_id = ?", restaurantUserId);
        }
        for (Long userId : userIds) {
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    void dispatches300OrdersWith100RidersWithoutDoubleAssignmentOrCapacityViolation() throws Exception {
        AuthResponse customer = register("Load Customer", Role.CUSTOMER);
        AuthResponse restaurant = register("Load Restaurant", Role.RESTAURANT);
        restaurantUserId = restaurant.userId();
        restaurantLocationService.saveOrUpdateLocation(restaurantUserId, LAT, LNG);

        for (int i = 0; i < RIDER_COUNT; i++) {
            AuthResponse auth = register("Load Rider " + i, Role.RIDER);
            Rider rider = riderRepository.saveAndFlush(
                    new Rider(auth.userId(), "Load Rider " + i, RIDER_CAPACITY)
            );
            riderIds.add(rider.getId());
            riderUserIds.put(rider.getId(), auth.userId());
            riderService.updateLocation(rider.getId(), LAT, LNG, auth.userId(), false);
        }

        long startedAt = System.nanoTime();
        long deadline = startedAt + Duration.ofSeconds(120).toNanos();
        AtomicInteger acceptedCount = new AtomicInteger();
        java.util.Set<Long> scheduledOfferIds = ConcurrentHashMap.newKeySet();
        List<Throwable> unexpectedAcceptFailures = new CopyOnWriteArrayList<>();
        List<Future<?>> acceptTasks = new CopyOnWriteArrayList<>();

        try (ExecutorService orderPool = Executors.newFixedThreadPool(12);
             ExecutorService acceptPool = Executors.newFixedThreadPool(16)) {

            List<Future<?>> creationTasks = new ArrayList<>(ORDER_COUNT);
            for (int i = 0; i < ORDER_COUNT; i++) {
                final int orderNumber = i;
                creationTasks.add(orderPool.submit(() -> {
                    Order order = orderService.createOrder(
                            ORDER_TOTAL,
                            customer.userId(),
                            restaurantUserId,
                            "dispatch-load-" + UUID.randomUUID() + "-" + orderNumber
                    );
                    orderIds.add(order.getId());
                    orderService.markPaymentSucceeded(order.getId(), ORDER_TOTAL);
                    orderService.updateOrderStatus(
                            order.getId(), OrderStatus.ACCEPTED, restaurantUserId, Role.RESTAURANT
                    );
                    orderService.updateOrderStatus(
                            order.getId(), OrderStatus.READY, restaurantUserId, Role.RESTAURANT
                    );
                }));
            }

            boolean allOrdersReady = false;
            int quietQueuePolls = 0;
            while (System.nanoTime() < deadline) {
                List<OfferRow> pendingOffers = jdbcTemplate.query(
                        "SELECT id, order_id, rider_id FROM dispatch_offers " +
                                "WHERE status = 'PENDING' AND expires_at > CURRENT_TIMESTAMP",
                        (rs, rowNum) -> new OfferRow(
                                rs.getLong("id"),
                                rs.getLong("order_id"),
                                rs.getLong("rider_id")
                        )
                );

                for (OfferRow offer : pendingOffers) {
                    if (!orderIds.contains(offer.orderId()) || !scheduledOfferIds.add(offer.id())) {
                        continue;
                    }
                    Long riderUserId = riderUserIds.get(offer.riderId());
                    if (riderUserId == null) {
                        unexpectedAcceptFailures.add(
                                new IllegalStateException("No rider user mapping for " + offer.riderId())
                        );
                        continue;
                    }
                    acceptTasks.add(acceptPool.submit(() -> {
                        try {
                            riderOfferService.acceptOffer(
                                    offer.riderId(), offer.id(), riderUserId, false
                            );
                            acceptedCount.incrementAndGet();
                        } catch (IllegalStateException expectedIfOfferExpired) {
                            String message = expectedIfOfferExpired.getMessage();
                            if (message == null
                                    || (!message.toLowerCase().contains("expired")
                                    && !message.toLowerCase().contains("no longer pending"))) {
                                unexpectedAcceptFailures.add(expectedIfOfferExpired);
                            }
                        } catch (Throwable failure) {
                            unexpectedAcceptFailures.add(failure);
                        }
                    }));
                }

                allOrdersReady = creationTasks.stream().allMatch(Future::isDone);
                if (allOrdersReady && acceptedCount.get() >= MAX_ASSIGNMENTS) {
                    Integer publishedEvents = namedJdbc.queryForObject(
                            "SELECT COUNT(*) FROM outbox_events " +
                                    "WHERE aggregate_type = 'ORDER' AND status = 'PUBLISHED' " +
                                    "AND aggregate_id IN (:orderIds)",
                            new MapSqlParameterSource().addValue("orderIds", List.copyOf(orderIds)),
                            Integer.class
                    );
                    Integer queueDepth = rabbitTemplate.execute(
                            channel -> channel.queueDeclarePassive(RabbitMQConfig.DISPATCH_QUEUE).getMessageCount()
                    );
                    if (publishedEvents != null && publishedEvents == ORDER_COUNT
                            && queueDepth != null && queueDepth == 0) {
                        quietQueuePolls++;
                    } else {
                        quietQueuePolls = 0;
                    }
                    // Queue depth excludes a message currently being handled. Require a
                    // stable empty queue before cleanup so no consumer is left processing
                    // an order whose test data is about to be deleted.
                    if (quietQueuePolls >= 20) {
                        break;
                    }
                } else {
                    quietQueuePolls = 0;
                }
                Thread.sleep(100);
            }

            for (Future<?> task : creationTasks) {
                task.get(1, TimeUnit.SECONDS);
            }
            assertTrue(allOrdersReady, "All 300 orders must reach READY within the two-minute load window");
            assertTrue(quietQueuePolls >= 20,
                    "All 300 outbox events must publish and the RabbitMQ dispatch queue must drain before cleanup");

            for (Future<?> task : List.copyOf(acceptTasks)) {
                task.get(10, TimeUnit.SECONDS);
            }
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        assertTrue(elapsedMs < Duration.ofMinutes(2).toMillis(),
                "300-order dispatch load exceeded two minutes: " + elapsedMs + "ms");
        assertTrue(unexpectedAcceptFailures.isEmpty(),
                "Unexpected offer acceptance failures: " + unexpectedAcceptFailures);

        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("orderIds", List.copyOf(orderIds))
                .addValue("riderIds", List.copyOf(riderIds));

        Integer readyOrders = namedJdbc.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE id IN (:orderIds) AND status = 'READY'",
                params,
                Integer.class
        );
        Integer assignedOrders = namedJdbc.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE id IN (:orderIds) AND assigned_rider_id IS NOT NULL",
                params,
                Integer.class
        );
        Integer acceptedOffers = namedJdbc.queryForObject(
                "SELECT COUNT(*) FROM dispatch_offers WHERE order_id IN (:orderIds) AND status = 'ACCEPTED'",
                params,
                Integer.class
        );
        Integer duplicateAcceptedOrders = namedJdbc.queryForObject(
                "SELECT COUNT(*) FROM (" +
                        "SELECT order_id FROM dispatch_offers " +
                        "WHERE order_id IN (:orderIds) AND status = 'ACCEPTED' " +
                        "GROUP BY order_id HAVING COUNT(*) > 1" +
                        ") duplicates",
                params,
                Integer.class
        );
        Integer overCapacityRiders = namedJdbc.queryForObject(
                "SELECT COUNT(*) FROM riders WHERE id IN (:riderIds) AND active_orders > capacity",
                params,
                Integer.class
        );
        Integer activeAssignments = namedJdbc.queryForObject(
                "SELECT COALESCE(SUM(active_orders), 0) FROM riders WHERE id IN (:riderIds)",
                params,
                Integer.class
        );

        assertEquals(ORDER_COUNT, readyOrders);
        assertEquals(MAX_ASSIGNMENTS, assignedOrders,
                "100 riders with capacity 2 must accept exactly 200 of the 300 orders");
        assertEquals(MAX_ASSIGNMENTS, acceptedOffers);
        assertEquals(0, duplicateAcceptedOrders,
                "An order must never have more than one accepted offer");
        assertEquals(0, overCapacityRiders,
                "No rider may exceed configured capacity");
        assertEquals(MAX_ASSIGNMENTS, activeAssignments);

        double throughput = ORDER_COUNT / (elapsedMs / 1000.0);
        System.out.printf(
                "DISPATCH_LOAD_RESULT riders=%d riderCapacity=%d orders=%d assigned=%d elapsedMs=%d ordersPerSecond=%.2f%n",
                RIDER_COUNT, RIDER_CAPACITY, ORDER_COUNT, assignedOrders, elapsedMs, throughput
        );
    }

    private AuthResponse register(String name, Role role) {
        AuthResponse auth = authService.register(new RegisterRequest(
                name,
                "dispatch-load-" + UUID.randomUUID() + "@tomato-live.invalid",
                "DispatchLoadPass123!",
                role
        ));
        userIds.add(auth.userId());
        return auth;
    }

    private String placeholders(int count) {
        return String.join(",", java.util.Collections.nCopies(count, "?"));
    }

    private record OfferRow(Long id, Long orderId, Long riderId) {
    }
}

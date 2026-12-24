package com.tomatolive.dispatch;

import com.tomatolive.auth.dto.AuthResponse;
import com.tomatolive.auth.dto.RegisterRequest;
import com.tomatolive.auth.service.AuthService;
import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.dispatch.service.DispatchService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class DispatchCapacityReservationEndToEndIT {

    private static final double LAT = 12.9716;
    private static final double LNG = 77.5946;

    @Autowired private AuthService authService;
    @Autowired private RestaurantLocationService restaurantLocationService;
    @Autowired private RiderRepository riderRepository;
    @Autowired private RiderService riderService;
    @Autowired private OrderService orderService;
    @Autowired private DispatchService dispatchService;
    @Autowired private DispatchOfferRepository offerRepository;
    @Autowired private JdbcTemplate jdbcTemplate;

    private final List<Long> userIds = new ArrayList<>();
    private final List<Long> orderIds = new ArrayList<>();
    private Long riderId;

    @AfterEach
    void cleanup() {
        for (Long orderId : orderIds) {
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE order_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'ORDER' AND aggregate_id = ?", orderId);
            jdbcTemplate.update("DELETE FROM orders WHERE id = ?", orderId);
        }
        if (riderId != null) {
            jdbcTemplate.update("DELETE FROM dispatch_offers WHERE rider_id = ?", riderId);
            jdbcTemplate.update("DELETE FROM riders WHERE id = ?", riderId);
            jdbcTemplate.update("DELETE FROM users WHERE id = (SELECT user_id FROM riders WHERE id = ?)", riderId);
        }
        for (Long userId : userIds) {
            jdbcTemplate.update("DELETE FROM restaurant_locations WHERE user_id = ?", userId);
            jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        }
    }

    @Test
    void pendingOffersReserveCapacityAndPreventOverbooking() {
        AuthResponse customer = register("Reservation Customer", Role.CUSTOMER);
        AuthResponse restaurant = register("Reservation Restaurant", Role.RESTAURANT);
        restaurantLocationService.saveOrUpdateLocation(restaurant.userId(), LAT, LNG);

        AuthResponse riderAuth = register("Reservation Rider", Role.RIDER);
        Rider rider = riderRepository.saveAndFlush(
                new Rider(riderAuth.userId(), "Reservation Rider", 2)
        );
        riderId = rider.getId();
        riderService.updateLocation(riderId, LAT, LNG, riderAuth.userId(), false);

        List<Long> readyOrderIds = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Order order = orderService.createOrder(
                    new BigDecimal("25.00"),
                    customer.userId(),
                    restaurant.userId(),
                    "capacity-reservation-" + UUID.randomUUID()
            );
            orderIds.add(order.getId());
            orderService.markPaymentSucceeded(order.getId(), new BigDecimal("25.00"));
            orderService.updateOrderStatus(
                    order.getId(), OrderStatus.ACCEPTED, restaurant.userId(), Role.RESTAURANT
            );
            jdbcTemplate.update("UPDATE orders SET status = 'READY' WHERE id = ?", order.getId());
            readyOrderIds.add(order.getId());
        }

        readyOrderIds.forEach(dispatchService::createNextOffer);

        long pendingOffers = offerRepository.countByRiderIdAndStatusAndExpiresAtAfter(
                riderId,
                DispatchOffer.Status.PENDING,
                java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
        );
        assertEquals(2, pendingOffers,
                "A rider with capacity 2 must never receive more than two live pending reservations");
        assertEquals(2, offerRepository.findByOrderId(readyOrderIds.get(0)).size()
                + offerRepository.findByOrderId(readyOrderIds.get(1)).size()
                + offerRepository.findByOrderId(readyOrderIds.get(2)).size(),
                "Only two of the three orders can reserve this rider's capacity");
    }

    private AuthResponse register(String name, Role role) {
        AuthResponse auth = authService.register(new RegisterRequest(
                name,
                "capacity-" + UUID.randomUUID() + "@tomato-live.invalid",
                "CapacityPass123!",
                role
        ));
        userIds.add(auth.userId());
        return auth;
    }
}

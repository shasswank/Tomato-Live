package com.tomatolive.tracking.service;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.repository.RestaurantLocationRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderLocationStore;
import com.tomatolive.tracking.dto.OrderTrackingEvent;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TrackingServiceTest {

    @Mock private OrderService orderService;
    @Mock private OrderRepository orderRepository;
    @Mock private RiderRepository riderRepository;
    @Mock private RiderLocationStore riderLocationStore;
    @Mock private RestaurantLocationRepository restaurantLocationRepository;

    private TrackingService trackingService;

    @BeforeEach
    void setUp() {
        trackingService = new TrackingService(
                orderService,
                orderRepository,
                riderRepository,
                riderLocationStore,
                restaurantLocationRepository,
                new EtaCalculator()
        );
    }

    @Test
    void getSnapshot_computesRealEtaToRestaurantWhenReadyAndRiderAssigned() {
        Order order = order(21L, OrderStatus.READY, 23L, 9L);
        Rider rider = rider(9L, 26.4499, 80.3319, Instant.parse("2026-12-24T08:00:00Z"));
        RestaurantLocation restaurant = new RestaurantLocation(23L, 26.4700, 80.3500);

        when(orderService.getOrderById(21L, 24L, Role.CUSTOMER)).thenReturn(order);
        when(riderLocationStore.isOnline(9L)).thenReturn(true);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));
        when(restaurantLocationRepository.findById(23L)).thenReturn(Optional.of(restaurant));

        OrderTrackingEvent snapshot = trackingService.getSnapshot(21L, 24L, Role.CUSTOMER);

        assertEquals(21L, snapshot.orderId());
        assertEquals(OrderStatus.READY, snapshot.status());
        assertEquals(9L, snapshot.riderId());
        assertEquals(26.4499, snapshot.riderLat());
        assertEquals(80.3319, snapshot.riderLng());
        assertTrue(snapshot.riderOnline());
        assertNotNull(snapshot.distanceKm());
        assertTrue(snapshot.distanceKm() > 0);
        assertNotNull(snapshot.etaMinutes());
        assertTrue(snapshot.etaMinutes() >= 1);
    }

    @Test
    void getSnapshot_returnsNullEtaWhenPickedUpWithoutDeliveryCoords() {
        Order order = order(21L, OrderStatus.PICKED_UP, 23L, 9L);
        Rider rider = rider(9L, 26.4500, 80.3320, Instant.parse("2026-12-24T08:05:00Z"));

        when(orderService.getOrderById(21L, 24L, Role.CUSTOMER)).thenReturn(order);
        when(riderLocationStore.isOnline(9L)).thenReturn(true);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));

        OrderTrackingEvent snapshot = trackingService.getSnapshot(21L, 24L, Role.CUSTOMER);

        assertEquals(OrderStatus.PICKED_UP, snapshot.status());
        assertEquals(9L, snapshot.riderId());
        assertNull(snapshot.distanceKm());
        assertNull(snapshot.etaMinutes());
        verifyNoInteractions(restaurantLocationRepository);
    }

    @Test
    void subscribe_rejectsUnauthorizedUserBeforeCreatingEmitter() {
        when(orderService.getOrderById(21L, 99L, Role.CUSTOMER))
                .thenThrow(new AccessDeniedException("Access denied"));

        assertThrows(AccessDeniedException.class, () -> trackingService.subscribe(21L, 99L, Role.CUSTOMER));
        assertEquals(0, trackingService.getSubscriberCount(21L));
    }

    @Test
    void subscribe_registersEmitterForActiveOrderAndCleansUpOnTerminalStatus() {
        Order active = order(21L, OrderStatus.PLACED, 23L, null);
        when(orderService.getOrderById(21L, 24L, Role.CUSTOMER)).thenReturn(active);

        SseEmitter emitter = trackingService.subscribe(21L, 24L, Role.CUSTOMER);
        assertNotNull(emitter);
        assertEquals(1, trackingService.getSubscriberCount(21L));

        Order delivered = order(21L, OrderStatus.DELIVERED, 23L, 9L);
        when(orderRepository.findById(21L)).thenReturn(Optional.of(delivered));
        when(riderLocationStore.isOnline(9L)).thenReturn(false);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider(9L, 26.45, 80.33, Instant.now())));

        trackingService.publishOrderUpdate(21L);
        assertEquals(0, trackingService.getSubscriberCount(21L));
    }

    @Test
    void publishRiderLocationUpdate_pushesOnlyToSubscribedActiveOrders() {
        Order active = order(21L, OrderStatus.READY, 23L, 9L);
        when(orderService.getOrderById(21L, 24L, Role.CUSTOMER)).thenReturn(active);
        when(riderLocationStore.isOnline(9L)).thenReturn(true);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider(9L, 26.4499, 80.3319, Instant.now())));
        when(restaurantLocationRepository.findById(23L))
                .thenReturn(Optional.of(new RestaurantLocation(23L, 26.4550, 80.3400)));

        trackingService.subscribe(21L, 24L, Role.CUSTOMER);
        assertEquals(1, trackingService.getSubscriberCount(21L));

        when(orderRepository.findByAssignedRiderIdAndStatusIn(9L, Set.of(OrderStatus.READY, OrderStatus.PICKED_UP)))
                .thenReturn(List.of(active));

        trackingService.publishRiderLocationUpdate(9L, 26.4520, 80.3350, Instant.now());
        assertEquals(1, trackingService.getSubscriberCount(21L));
        verify(restaurantLocationRepository, times(2)).findById(23L);
    }

    private Order order(Long id, OrderStatus status, Long restaurantUserId, Long assignedRiderId) {
        Order o = new Order();
        ReflectionTestUtils.setField(o, "id", id);
        ReflectionTestUtils.setField(o, "updatedAt", Instant.parse("2026-12-24T08:00:00Z"));
        o.setStatus(status);
        o.setRestaurantUserId(restaurantUserId);
        o.setAssignedRiderId(assignedRiderId);
        return o;
    }

    private Rider rider(Long id, double lat, double lng, Instant lastAt) {
        Rider r = new Rider(21L, "Rider " + id, 2);
        ReflectionTestUtils.setField(r, "id", id);
        r.recordLocation(lat, lng, lastAt);
        return r;
    }
}

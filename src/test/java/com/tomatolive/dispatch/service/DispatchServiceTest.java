package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.entity.RestaurantLocation;
import com.tomatolive.restaurant.service.RestaurantLocationService;
import com.tomatolive.rider.dto.NearbyRider;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DispatchServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private DispatchOfferRepository dispatchOfferRepository;

    @Mock
    private RiderService riderService;

    @Mock
    private RiderRepository riderRepository;

    @Mock
    private RestaurantLocationService restaurantLocationService;

    private DispatchService dispatchService;

    @BeforeEach
    void setUp() {
        dispatchService = new DispatchService(
                orderRepository,
                dispatchOfferRepository,
                riderService,
                riderRepository,
                restaurantLocationService
        );
    }

    @Test
    void createNextOffer_createsPendingOfferWith30SecondExpiry() {
        Order order = readyUnassignedOrder(23L);
        when(orderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        when(dispatchOfferRepository.findByOrderIdAndStatus(21L, DispatchOffer.Status.PENDING))
                .thenReturn(Optional.empty());
        when(restaurantLocationService.getLocation(23L))
                .thenReturn(new RestaurantLocation(23L, 26.4499, 80.3319));
        when(riderService.getDefaultSearchRadiusKm()).thenReturn(5.0);
        when(riderService.findNearestEligibleRiders(26.4499, 80.3319, 5.0, 200))
                .thenReturn(List.of(
                        new NearbyRider(9L, 0.0, 26.4499, 80.3319),
                        new NearbyRider(10L, 0.09, 26.4505, 80.3325)
                ));
        when(dispatchOfferRepository.findByOrderId(21L)).thenReturn(List.of());
        Rider candidateRider = availableRider(9L);
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(candidateRider));

        OffsetDateTime before = OffsetDateTime.now(ZoneOffset.UTC);
        dispatchService.createNextOffer(21L);
        OffsetDateTime after = OffsetDateTime.now(ZoneOffset.UTC);

        ArgumentCaptor<DispatchOffer> captor = ArgumentCaptor.forClass(DispatchOffer.class);
        verify(dispatchOfferRepository).saveAndFlush(captor.capture());

        DispatchOffer saved = captor.getValue();
        assertEquals(21L, saved.getOrderId());
        assertEquals(9L, saved.getRiderId());
        assertEquals(DispatchOffer.Status.PENDING, saved.getStatus());

        long minSeconds = Duration.between(before, saved.getExpiresAt()).getSeconds();
        long maxSeconds = Duration.between(after, saved.getExpiresAt()).getSeconds();
        assertTrue(minSeconds >= 29 && maxSeconds <= 31,
                "Expected ~30s expiry window, got [" + minSeconds + ", " + maxSeconds + "]s");
    }

    @Test
    void createNextOffer_skipsPreviouslyOfferedRiderAndSelectsNext() {
        Order order = readyUnassignedOrder(23L);
        when(orderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        when(dispatchOfferRepository.findByOrderIdAndStatus(21L, DispatchOffer.Status.PENDING))
                .thenReturn(Optional.empty());
        when(restaurantLocationService.getLocation(23L))
                .thenReturn(new RestaurantLocation(23L, 26.4499, 80.3319));
        when(riderService.getDefaultSearchRadiusKm()).thenReturn(5.0);
        when(riderService.findNearestEligibleRiders(26.4499, 80.3319, 5.0, 200))
                .thenReturn(List.of(
                        new NearbyRider(9L, 0.0, 26.4499, 80.3319),
                        new NearbyRider(10L, 0.09, 26.4505, 80.3325)
                ));
        DispatchOffer expiredFor9 = new DispatchOffer(21L, 9L, OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5));
        expiredFor9.expire();
        when(dispatchOfferRepository.findByOrderId(21L)).thenReturn(List.of(expiredFor9));
        Rider candidateRider = availableRider(10L);
        when(riderRepository.findByIdForUpdate(10L)).thenReturn(Optional.of(candidateRider));

        dispatchService.createNextOffer(21L);

        ArgumentCaptor<DispatchOffer> captor = ArgumentCaptor.forClass(DispatchOffer.class);
        verify(dispatchOfferRepository).saveAndFlush(captor.capture());
        assertEquals(10L, captor.getValue().getRiderId());
    }

    @Test
    void createNextOffer_doesNotCreateOfferWhenNoEligibleRiderWithinRadius() {
        // Reproduces the Lucknow (26.8467, 80.9462) vs Kanpur riders mismatch
        Order order = readyUnassignedOrder(23L);
        when(orderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        when(dispatchOfferRepository.findByOrderIdAndStatus(21L, DispatchOffer.Status.PENDING))
                .thenReturn(Optional.empty());
        when(restaurantLocationService.getLocation(23L))
                .thenReturn(new RestaurantLocation(23L, 26.8467, 80.9462));
        when(riderService.getDefaultSearchRadiusKm()).thenReturn(5.0);
        when(riderService.findNearestEligibleRiders(26.8467, 80.9462, 5.0, 200))
                .thenReturn(List.of());
        when(dispatchOfferRepository.findByOrderId(21L)).thenReturn(List.of());

        dispatchService.createNextOffer(21L);

        verify(dispatchOfferRepository, never()).saveAndFlush(any());
    }

    @Test
    void createNextOffer_doesNotCreateOfferWhenAllNearbyRidersAlreadyOffered() {
        Order order = readyUnassignedOrder(23L);
        when(orderRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(order));
        when(dispatchOfferRepository.findByOrderIdAndStatus(21L, DispatchOffer.Status.PENDING))
                .thenReturn(Optional.empty());
        when(restaurantLocationService.getLocation(23L))
                .thenReturn(new RestaurantLocation(23L, 26.4499, 80.3319));
        when(riderService.getDefaultSearchRadiusKm()).thenReturn(5.0);
        when(riderService.findNearestEligibleRiders(26.4499, 80.3319, 5.0, 200))
                .thenReturn(List.of(new NearbyRider(9L, 0.0, 26.4499, 80.3319)));
        DispatchOffer priorOffer = new DispatchOffer(21L, 9L, OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1));
        priorOffer.expire();
        when(dispatchOfferRepository.findByOrderId(21L)).thenReturn(List.of(priorOffer));

        dispatchService.createNextOffer(21L);

        verify(dispatchOfferRepository, never()).saveAndFlush(any());
    }

    @Test
    void createNextOffer_skipsWhenOrderNotReadyOrAlreadyAssignedOrHasPendingOffer() {
        Order accepted = new Order();
        accepted.setStatus(OrderStatus.ACCEPTED);
        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(accepted));
        dispatchService.createNextOffer(1L);

        Order assigned = readyUnassignedOrder(23L);
        assigned.setAssignedRiderId(9L);
        when(orderRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(assigned));
        dispatchService.createNextOffer(2L);

        Order pendingOrder = readyUnassignedOrder(23L);
        when(orderRepository.findByIdForUpdate(3L)).thenReturn(Optional.of(pendingOrder));
        when(dispatchOfferRepository.findByOrderIdAndStatus(3L, DispatchOffer.Status.PENDING))
                .thenReturn(Optional.of(new DispatchOffer(3L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(20))));
        dispatchService.createNextOffer(3L);

        verifyNoInteractions(restaurantLocationService, riderService);
        verify(dispatchOfferRepository, never()).saveAndFlush(any());
    }

    private Rider availableRider(Long riderId) {
        Rider rider = mock(Rider.class);
        when(rider.getId()).thenReturn(riderId);
        when(rider.isAvailable()).thenReturn(true);
        when(rider.getActiveOrders()).thenReturn(0);
        when(rider.getCapacity()).thenReturn(2);
        return rider;
    }

    private Order readyUnassignedOrder(Long restaurantUserId) {
        Order order = new Order();
        order.setStatus(OrderStatus.READY);
        order.setRestaurantUserId(restaurantUserId);
        return order;
    }
}

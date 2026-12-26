package com.tomatolive.rider.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.dto.RiderOffersResponse;
import com.tomatolive.rider.dto.RiderAcceptedOffersResponse;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.event.OrderTrackingChangedEvent;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RiderOfferServiceTest {

    @Mock
    private RiderRepository riderRepository;

    @Mock
    private DispatchOfferRepository dispatchOfferRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private EntityManager entityManager;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    private RiderOfferService riderOfferService;

    @BeforeEach
    void setUp() {
        riderOfferService = new RiderOfferService(
                riderRepository,
                dispatchOfferRepository,
                orderRepository,
                entityManager,
                eventPublisher
        );
    }

    @Test
    void getActiveOffers_returnsPendingOffersForOwner() {
        Rider rider = rider(9L, 21L, 2, 0, true);
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));
        when(dispatchOfferRepository.findByRiderIdAndStatusAndExpiresAtAfter(
                eq(9L), eq(DispatchOffer.Status.PENDING), any(OffsetDateTime.class)))
                .thenReturn(List.of(offer));

        RiderOffersResponse response = riderOfferService.getActiveOffers(9L, 21L, false);

        assertEquals(1, response.offers().size());
        assertEquals(101L, response.offers().get(0).offerId());
        assertEquals(55L, response.offers().get(0).orderId());
    }

    @Test
    void getActiveOffers_forbidsOtherRider() {
        Rider rider = rider(9L, 21L, 2, 0, true);
        when(riderRepository.findById(9L)).thenReturn(Optional.of(rider));

        assertThrows(AccessDeniedException.class, () -> riderOfferService.getActiveOffers(9L, 99L, false));
        verifyNoInteractions(dispatchOfferRepository);
    }

    @Test
    void acceptOffer_assignsOrderIncrementsActiveOrdersAndAcceptsOffer() {
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        Order order = readyOrder();
        Rider rider = rider(9L, 21L, 2, 1, true);

        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(order));
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider));

        DispatchOffer previouslyAccepted = offer(102L, 56L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        Order deliveredOrder = new Order();
        ReflectionTestUtils.setField(deliveredOrder, "id", 56L);
        deliveredOrder.setStatus(OrderStatus.DELIVERED);

        when(dispatchOfferRepository.findByRiderIdAndStatus(9L, DispatchOffer.Status.ACCEPTED))
                .thenReturn(List.of(offer, previouslyAccepted));
        when(orderRepository.findAllById(List.of(55L, 56L))).thenReturn(List.of(order, deliveredOrder));

        RiderAcceptedOffersResponse response = riderOfferService.acceptOffer(9L, 101L, 21L, false);

        assertEquals(1, response.acceptedOffers().size());
        assertEquals(101L, response.acceptedOffers().get(0).offerId());
        assertEquals(55L, response.acceptedOffers().get(0).orderId());
        assertEquals("READY", response.acceptedOffers().get(0).orderStatus());
        assertEquals(9L, order.getAssignedRiderId());
        assertEquals(OrderStatus.READY, order.getStatus());
        assertEquals(2, rider.getActiveOrders());
        assertEquals(DispatchOffer.Status.ACCEPTED, offer.getStatus());
        assertNotNull(offer.getAcceptedAt());

        verify(entityManager).refresh(offer);
        verify(orderRepository).save(order);
        verify(riderRepository).save(rider);
        verify(dispatchOfferRepository).save(offer);
        verify(eventPublisher).publishEvent(new OrderTrackingChangedEvent(55L));
    }

    @Test
    void acceptOffer_rejectsStaleOfferThatExpiredWhileWaitingForOrderLock() {
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        Order order = readyOrder();
        Rider rider = rider(9L, 21L, 2, 0, true);

        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(order));
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider));
        // Simulate concurrent expiry committing before refresh runs
        doAnswer(invocation -> {
            offer.expire();
            return null;
        }).when(entityManager).refresh(offer);

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> riderOfferService.acceptOffer(9L, 101L, 21L, false)
        );
        assertEquals("This offer is no longer pending", ex.getMessage());
        assertNull(order.getAssignedRiderId());
        assertEquals(0, rider.getActiveOrders());
        verify(entityManager).refresh(offer);
        verify(orderRepository, never()).save(any());
        verify(riderRepository, never()).save(any());
        verify(dispatchOfferRepository, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void acceptOffer_rejectsExpiredOffer() {
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1));
        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(readyOrder()));
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider(9L, 21L, 2, 0, true)));

        assertThrows(IllegalStateException.class, () -> riderOfferService.acceptOffer(9L, 101L, 21L, false));
        verify(orderRepository, never()).save(any());
    }

    @Test
    void acceptOffer_rejectsWhenOrderAlreadyAssigned() {
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        Order order = readyOrder();
        order.setAssignedRiderId(10L);
        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(order));
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider(9L, 21L, 2, 0, true)));

        assertThrows(IllegalStateException.class, () -> riderOfferService.acceptOffer(9L, 101L, 21L, false));
        verify(orderRepository, never()).save(any());
    }

    @Test
    void acceptOffer_rejectsWhenRiderAtCapacityOrUnavailable() {
        DispatchOffer offer = offer(101L, 55L, 9L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(readyOrder()));
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider(9L, 21L, 2, 2, true)));

        assertThrows(IllegalStateException.class, () -> riderOfferService.acceptOffer(9L, 101L, 21L, false));

        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider(9L, 21L, 2, 0, false)));
        assertThrows(IllegalStateException.class, () -> riderOfferService.acceptOffer(9L, 101L, 21L, false));
    }

    @Test
    void acceptOffer_rejectsWrongRiderAndMissingOffer() {
        when(dispatchOfferRepository.findById(999L)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class, () -> riderOfferService.acceptOffer(9L, 999L, 21L, false));

        DispatchOffer offer = offer(101L, 55L, 10L, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(25));
        when(dispatchOfferRepository.findById(101L)).thenReturn(Optional.of(offer));
        assertThrows(AccessDeniedException.class, () -> riderOfferService.acceptOffer(9L, 101L, 21L, false));
    }

    private Order readyOrder() {
        Order order = new Order();
        ReflectionTestUtils.setField(order, "id", 55L);
        order.setStatus(OrderStatus.READY);
        return order;
    }

    private Rider rider(Long id, Long userId, int capacity, int activeOrders, boolean available) {
        Rider r = new Rider(userId, "Rider " + id, capacity);
        ReflectionTestUtils.setField(r, "id", id);
        r.setActiveOrders(activeOrders);
        r.setAvailable(available);
        return r;
    }

    private DispatchOffer offer(Long id, Long orderId, Long riderId, OffsetDateTime expiresAt) {
        DispatchOffer offer = new DispatchOffer(orderId, riderId, expiresAt);
        ReflectionTestUtils.setField(offer, "id", id);
        return offer;
    }
}

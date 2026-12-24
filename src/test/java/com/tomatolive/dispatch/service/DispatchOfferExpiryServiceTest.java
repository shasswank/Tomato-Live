
package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.entity.DispatchOffer;
import com.tomatolive.dispatch.repository.DispatchOfferRepository;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.repository.OrderRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DispatchOfferExpiryServiceTest {

    @Mock
    private DispatchOfferRepository dispatchOfferRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private DispatchService dispatchService;

    @Mock
    private EntityManager entityManager;

    @Mock
    private PlatformTransactionManager transactionManager;

    @Mock
    private TransactionStatus transactionStatus;

    private DispatchOfferExpiryService expiryService;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(
                any(TransactionDefinition.class)
        )).thenReturn(transactionStatus);

        expiryService = new DispatchOfferExpiryService(
                dispatchOfferRepository,
                orderRepository,
                dispatchService,
                entityManager,
                transactionManager
        );
    }

    @Test
    void processExpiredOffers_expiresOfferAndCreatesNextOffer() {
        Long offerId = 10L;
        Long orderId = 55L;

        DispatchOffer offer = mock(DispatchOffer.class);
        Order order = mock(Order.class);

        when(offer.getId()).thenReturn(offerId);
        when(offer.getOrderId()).thenReturn(orderId);
        when(offer.getRiderId()).thenReturn(20L);
        when(offer.getStatus()).thenReturn(DispatchOffer.Status.PENDING);
        when(offer.getExpiresAt()).thenReturn(
                OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1)
        );

        when(dispatchOfferRepository.findByStatusAndExpiresAtBefore(
                eq(DispatchOffer.Status.PENDING),
                any(OffsetDateTime.class)
        )).thenReturn(List.of(offer));

        when(dispatchOfferRepository.findById(offerId))
                .thenReturn(Optional.of(offer));

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        when(dispatchOfferRepository.saveAndFlush(offer))
                .thenReturn(offer);

        expiryService.processExpiredOffers();

        verify(offer).expire();
        verify(dispatchOfferRepository).saveAndFlush(offer);
        verify(dispatchService).createNextOffer(orderId);
        verify(entityManager).refresh(offer);
    }

    @Test
    void processExpiredOffers_doesNotRedispatchWhenOfferWasAccepted() {
        Long offerId = 11L;
        Long orderId = 56L;

        DispatchOffer offer = mock(DispatchOffer.class);
        Order order = mock(Order.class);

        when(offer.getId()).thenReturn(offerId);
        when(offer.getOrderId()).thenReturn(orderId);

        // The initial query found it pending.
        // After acquiring the order lock, refresh sees ACCEPTED.
        when(offer.getStatus()).thenReturn(DispatchOffer.Status.ACCEPTED);

        when(dispatchOfferRepository.findByStatusAndExpiresAtBefore(
                eq(DispatchOffer.Status.PENDING),
                any(OffsetDateTime.class)
        )).thenReturn(List.of(offer));

        when(dispatchOfferRepository.findById(offerId))
                .thenReturn(Optional.of(offer));

        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));

        expiryService.processExpiredOffers();

        verify(entityManager).refresh(offer);
        verify(offer, never()).expire();
        verify(dispatchOfferRepository, never()).saveAndFlush(offer);
        verify(dispatchService, never()).createNextOffer(orderId);
    }

    @Test
    void processExpiredOffers_commitsExpiryEvenWhenRedispatchThrows() {
        Long offerId = 12L;
        Long orderId = 57L;

        DispatchOffer offer = mock(DispatchOffer.class);
        Order order = mock(Order.class);

        when(offer.getId()).thenReturn(offerId);
        when(offer.getOrderId()).thenReturn(orderId);
        when(offer.getRiderId()).thenReturn(20L);
        when(offer.getStatus()).thenReturn(DispatchOffer.Status.PENDING);
        when(offer.getExpiresAt()).thenReturn(
                OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(1)
        );
        when(dispatchOfferRepository.findByStatusAndExpiresAtBefore(
                eq(DispatchOffer.Status.PENDING),
                any(OffsetDateTime.class)
        )).thenReturn(List.of(offer));
        when(dispatchOfferRepository.findById(offerId))
                .thenReturn(Optional.of(offer));
        when(orderRepository.findByIdForUpdate(orderId))
                .thenReturn(Optional.of(order));
        when(dispatchOfferRepository.saveAndFlush(offer))
                .thenReturn(offer);
        doThrow(new RuntimeException("restaurant location missing"))
                .when(dispatchService).createNextOffer(orderId);

        expiryService.processExpiredOffers();

        verify(offer).expire();
        verify(dispatchOfferRepository).saveAndFlush(offer);
        // Expiry transaction must commit independently before createNextOffer throws
        verify(transactionManager).commit(transactionStatus);
        verify(transactionManager, never()).rollback(any());
    }
}

package com.tomatolive.support.service;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.support.dto.SupportAskResponse;
import com.tomatolive.tracking.dto.OrderTrackingEvent;
import com.tomatolive.tracking.service.TrackingService;
import com.tomatolive.user.entity.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SupportAiServiceTest {

    private OrderService orderService;
    private TrackingService trackingService;
    private SupportAiClient aiClient;
    private SupportAiService supportAiService;

    @BeforeEach
    void setUp() {
        orderService = mock(OrderService.class);
        trackingService = mock(TrackingService.class);
        aiClient = mock(SupportAiClient.class);
        supportAiService = new SupportAiService(
                orderService,
                trackingService,
                new SupportDelayClassifier(),
                aiClient
        );
    }

    @Test
    void retrievesVerifiedOrderAndTrackingFactsBeforeCallingAi() {
        Instant now = Instant.parse("2026-12-25T10:00:00Z");
        Order order = mock(Order.class);
        when(order.getId()).thenReturn(77L);
        when(order.getStatus()).thenReturn(OrderStatus.READY);
        when(order.getPaymentStatus()).thenReturn(PaymentStatus.PAID);
        when(order.getTotal()).thenReturn(new BigDecimal("125.50"));
        when(order.getCreatedAt()).thenReturn(now.minusSeconds(300));
        when(order.getUpdatedAt()).thenReturn(now);
        when(order.getAssignedRiderId()).thenReturn(null);

        OrderTrackingEvent tracking = new OrderTrackingEvent(
                77L, OrderStatus.READY, null, null, null, null, null, null, now
        );
        when(orderService.getOrderById(77L, 123L, Role.CUSTOMER)).thenReturn(order);
        when(trackingService.getSnapshot(77L, 123L, Role.CUSTOMER)).thenReturn(tracking);
        when(aiClient.generateAnswer(eq("Where is my rider?"), any(SupportOrderContext.class)))
                .thenReturn("Your order is ready and is waiting for rider assignment.");

        SupportAskResponse response = supportAiService.ask(
                77L, "Where is my rider?", 123L, Role.CUSTOMER
        );

        assertEquals(77L, response.orderId());
        assertEquals(OrderStatus.READY, response.orderStatus());
        assertEquals(PaymentStatus.PAID, response.paymentStatus());
        assertEquals(SupportDelayReason.RIDER_ASSIGNMENT_PENDING, response.delayReason());
        assertNull(response.etaMinutes());
        assertEquals("Your order is ready and is waiting for rider assignment.", response.answer());

        verify(orderService).getOrderById(77L, 123L, Role.CUSTOMER);
        verify(trackingService).getSnapshot(77L, 123L, Role.CUSTOMER);
        verify(aiClient).generateAnswer(eq("Where is my rider?"), any(SupportOrderContext.class));
    }

    @Test
    void rejectsUnauthorizedOrderBeforeCallingTrackingOrAiTools() {
        when(orderService.getOrderById(77L, 999L, Role.CUSTOMER))
                .thenThrow(new AccessDeniedException("Access denied"));

        assertThrows(
                AccessDeniedException.class,
                () -> supportAiService.ask(77L, "Where is my order?", 999L, Role.CUSTOMER)
        );

        verifyNoInteractions(trackingService, aiClient);
    }

    @Test
    void classifiesPaymentAndDeliveryStagesFromPersistedState() {
        SupportDelayClassifier classifier = new SupportDelayClassifier();
        Order order = mock(Order.class);
        OrderTrackingEvent tracking = new OrderTrackingEvent(
                77L, OrderStatus.PLACED, null, null, null, null, null, null, Instant.now()
        );

        when(order.getStatus()).thenReturn(OrderStatus.PLACED);
        when(order.getPaymentStatus()).thenReturn(PaymentStatus.PENDING);
        assertEquals(SupportDelayReason.PAYMENT_PENDING, classifier.classify(order, tracking));

        when(order.getPaymentStatus()).thenReturn(PaymentStatus.PAID);
        assertEquals(SupportDelayReason.RESTAURANT_ACCEPTANCE_PENDING, classifier.classify(order, tracking));

        when(order.getStatus()).thenReturn(OrderStatus.PICKED_UP);
        assertEquals(SupportDelayReason.DELIVERY_IN_PROGRESS, classifier.classify(order, tracking));

        when(order.getStatus()).thenReturn(OrderStatus.DELIVERED);
        assertEquals(SupportDelayReason.NO_DELAY, classifier.classify(order, tracking));

        when(order.getStatus()).thenReturn(OrderStatus.CANCELLED);
        assertEquals(SupportDelayReason.ORDER_CANCELLED, classifier.classify(order, tracking));
    }
}

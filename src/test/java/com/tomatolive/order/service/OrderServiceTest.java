package com.tomatolive.order.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.tomatolive.user.entity.Role;


@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @InjectMocks
    private OrderService orderService;

    @Test
    void createOrder_setsPlacedStatusAndTotal() {
        BigDecimal total = new BigDecimal("450.00");
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Order created = orderService.createOrder(total);

        assertEquals(OrderStatus.PLACED, created.getStatus());
        assertEquals(total, created.getTotal());
        assertNull(created.getIdempotencyKey());
        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void createOrder_treatsBlankIdempotencyKeyAsNull() {
        BigDecimal total = new BigDecimal("200.00");
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Order created = orderService.createOrder(total, "   ");

        assertNull(created.getIdempotencyKey());
        verify(orderRepository, never()).findByIdempotencyKey(anyString());
        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void createOrder_withNewIdempotencyKeySavesTrimmedKey() {
        BigDecimal total = new BigDecimal("450.00");
        when(orderRepository.findByIdempotencyKey("key-123")).thenReturn(Optional.empty());
        when(orderRepository.saveAndFlush(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        Order created = orderService.createOrder(total, "  key-123  ");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).saveAndFlush(captor.capture());
        assertEquals("key-123", captor.getValue().getIdempotencyKey());
        assertEquals(OrderStatus.PLACED, created.getStatus());
    }

    @Test
    void createOrder_withDuplicateIdempotencyKeyAndSameTotalReturnsExisting() {
        Order existing = orderWithStatus(OrderStatus.PLACED, "450.00");
        existing.setIdempotencyKey("key-123");
        when(orderRepository.findByIdempotencyKey("key-123")).thenReturn(Optional.of(existing));

        // 450.0 vs 450.00 tests numeric compareTo equality instead of BigDecimal.equals
        Order result = orderService.createOrder(new BigDecimal("450.0"), "key-123");

        assertSame(existing, result);
        verify(orderRepository, never()).save(any(Order.class));
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrder_withDuplicateIdempotencyKeyAndDifferentTotalThrowsConflict() {
        Order existing = orderWithStatus(OrderStatus.PLACED, "450.00");
        existing.setIdempotencyKey("key-123");
        when(orderRepository.findByIdempotencyKey("key-123")).thenReturn(Optional.of(existing));

        assertThrows(
                IllegalStateException.class,
                () -> orderService.createOrder(new BigDecimal("500.00"), "key-123")
        );
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrder_handlesConcurrentRaceOnIdempotencyKey() {
        Order winner = orderWithStatus(OrderStatus.PLACED, "450.00");
        winner.setIdempotencyKey("race-key");
        when(orderRepository.findByIdempotencyKey("race-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));
        when(orderRepository.saveAndFlush(any(Order.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        Order result = orderService.createOrder(new BigDecimal("450.00"), "race-key");

        assertSame(winner, result);
        verify(orderRepository, times(2)).findByIdempotencyKey("race-key");
    }

    @Test
    void createOrder_rejectsTooLongIdempotencyKey() {
        String tooLongKey = "a".repeat(129);

        assertThrows(
                IllegalArgumentException.class,
                () -> orderService.createOrder(new BigDecimal("100.00"), tooLongKey)
        );
        verify(orderRepository, never()).findByIdempotencyKey(anyString());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void getOrderById_returnsOrderWhenFound() {
        Order order = orderWithStatus(OrderStatus.PLACED, "250.00");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        Order found = orderService.getOrderById(1L);

        assertSame(order, found);
    }

    @Test
    void getOrderById_throwsNotFoundWhenMissing() {
        when(orderRepository.findById(99L)).thenReturn(Optional.empty());

        ResourceNotFoundException ex = assertThrows(
                ResourceNotFoundException.class,
                () -> orderService.getOrderById(99L)
        );
        assertTrue(ex.getMessage().contains("99"));
    }

    @ParameterizedTest
    @CsvSource({
            "PLACED, ACCEPTED",
            "PLACED, CANCELLED",
            "ACCEPTED, READY",
            "ACCEPTED, CANCELLED",
            "READY, PICKED_UP",
            "PICKED_UP, DELIVERED"
    })
    void updateOrderStatus_allowsValidTransitions(OrderStatus from, OrderStatus to) {
        Order order = orderWithStatus(from, "300.00");
        if (to == OrderStatus.ACCEPTED) {
            order.setPaymentStatus(PaymentStatus.PAID);
        }
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.updateOrderStatus(1L, to,Role.ADMIN);

        assertEquals(to, updated.getStatus());
        verify(orderRepository).save(order);
    }

    @Test
    void updateOrderStatus_rejectsAcceptWhenPaymentPending() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.PENDING);
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(1L, OrderStatus.ACCEPTED,Role.ADMIN)
        );
        assertTrue(ex.getMessage().contains("Payment must succeed"));
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_rejectsAcceptWhenPaymentFailed() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.FAILED);
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(1L, OrderStatus.ACCEPTED,Role.ADMIN)
        );
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void markPaymentSucceeded_setsPaidAndPaidAt() {
        Order order = orderWithStatus(OrderStatus.PLACED, "450.00");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.markPaymentSucceeded(1L, new BigDecimal("450.0"));

        assertEquals(PaymentStatus.PAID, updated.getPaymentStatus());
        assertNotNull(updated.getPaidAt());
        verify(orderRepository).save(order);
    }

    @Test
    void markPaymentSucceeded_rejectsAmountMismatch() {
        Order order = orderWithStatus(OrderStatus.PLACED, "450.00");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                IllegalStateException.class,
                () -> orderService.markPaymentSucceeded(1L, new BigDecimal("400.00"))
        );
        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void markPaymentFailed_doesNotDowngradePaidOrder() {
        Order order = orderWithStatus(OrderStatus.ACCEPTED, "450.00");
        order.setPaymentStatus(PaymentStatus.PAID);
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        Order result = orderService.markPaymentFailed(1L);

        assertEquals(PaymentStatus.PAID, result.getPaymentStatus());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @ParameterizedTest
    @CsvSource({
            "PLACED, READY",
            "PLACED, PICKED_UP",
            "PLACED, DELIVERED",
            "PLACED, PLACED",
            "ACCEPTED, PLACED",
            "ACCEPTED, DELIVERED",
            "READY, CANCELLED",
            "READY, DELIVERED",
            "PICKED_UP, CANCELLED",
            "DELIVERED, CANCELLED",
            "DELIVERED, PLACED",
            "CANCELLED, ACCEPTED"
    })
    void updateOrderStatus_rejectsInvalidTransitions(OrderStatus from, OrderStatus to) {
        Order order = orderWithStatus(from, "300.00");
        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(1L, to,Role.ADMIN)
        );
        assertTrue(ex.getMessage().contains(from + " -> " + to));
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_throwsNotFoundWhenOrderMissing() {
        when(orderRepository.findById(42L)).thenReturn(Optional.empty());

        assertThrows(
                ResourceNotFoundException.class,
                () -> orderService.updateOrderStatus(42L, OrderStatus.ACCEPTED,Role.ADMIN)
        );
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_customerCannotMarkOrderAsDelivered() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                org.springframework.security.access.AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.DELIVERED, Role.CUSTOMER
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_riderCannotAcceptOrder() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                org.springframework.security.access.AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.ACCEPTED, Role.RIDER
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_restaurantCannotMarkOrderAsDelivered() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                org.springframework.security.access.AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.DELIVERED, Role.RESTAURANT
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_customerCanCancelPlacedOrder() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.updateOrderStatus(
                1L, OrderStatus.CANCELLED, Role.CUSTOMER
        );

        assertEquals(OrderStatus.CANCELLED, updated.getStatus());
        verify(orderRepository).save(order);
    }

    private Order orderWithStatus(OrderStatus status, String total) {
        Order order = new Order();
        order.setStatus(status);
        order.setTotal(new BigDecimal(total));
        return order;
    }
}

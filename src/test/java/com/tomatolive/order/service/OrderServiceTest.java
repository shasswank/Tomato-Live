
package com.tomatolive.order.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.user.entity.Role;
import org.springframework.test.util.ReflectionTestUtils;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.tomatolive.dispatch.service.OutboxEventService;
import com.tomatolive.tracking.event.OrderTrackingChangedEvent;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private RiderRepository riderRepository;

    @Mock
    private OutboxEventService outboxEventService;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @InjectMocks
    private OrderService orderService;

    private static final Long CUSTOMER_ID = 1L;
    private static final Long RESTAURANT_ID = 2L;
    private static final Long ADMIN_ID = 99L;

    // ---------- CREATE ORDER ----------

    @Test
    void createOrder_setsPlacedStatusAndTotal() {
        BigDecimal total = new BigDecimal("450.00");

        when(orderRepository.save(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Order created = createOrderForTest(total, null);

        assertEquals(OrderStatus.PLACED, created.getStatus());
        assertEquals(total, created.getTotal());
        assertNull(created.getIdempotencyKey());
        assertEquals(CUSTOMER_ID, created.getCustomerUserId());
        assertEquals(RESTAURANT_ID, created.getRestaurantUserId());

        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void createOrder_treatsBlankIdempotencyKeyAsNull() {
        BigDecimal total = new BigDecimal("200.00");

        when(orderRepository.save(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Order created = createOrderForTest(total, "   ");

        assertNull(created.getIdempotencyKey());
        verify(orderRepository, never()).findByIdempotencyKey(anyString());
        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void createOrder_withNewIdempotencyKeySavesTrimmedKey() {
        BigDecimal total = new BigDecimal("450.00");

        when(orderRepository.findByIdempotencyKey("key-123"))
                .thenReturn(Optional.empty());

        when(orderRepository.saveAndFlush(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Order created = createOrderForTest(total, "  key-123  ");

        ArgumentCaptor<Order> captor = ArgumentCaptor.forClass(Order.class);

        verify(orderRepository).saveAndFlush(captor.capture());
        assertEquals("key-123", captor.getValue().getIdempotencyKey());
        assertEquals(OrderStatus.PLACED, created.getStatus());
    }

    @Test
    void createOrder_withDuplicateIdempotencyKeyAndSameTotalReturnsExisting() {
        Order existing = orderWithStatus(OrderStatus.PLACED, "450.00");
        existing.setIdempotencyKey("key-123");
        existing.setCustomerUserId(CUSTOMER_ID);
        existing.setRestaurantUserId(RESTAURANT_ID);

        when(orderRepository.findByIdempotencyKey("key-123"))
                .thenReturn(Optional.of(existing));

        Order result = createOrderForTest(new BigDecimal("450.0"), "key-123");

        assertSame(existing, result);
        verify(orderRepository, never()).save(any(Order.class));
        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrder_withDuplicateIdempotencyKeyAndDifferentTotalThrowsConflict() {
        Order existing = orderWithStatus(OrderStatus.PLACED, "450.00");
        existing.setIdempotencyKey("key-123");
        existing.setCustomerUserId(CUSTOMER_ID);
        existing.setRestaurantUserId(RESTAURANT_ID);

        when(orderRepository.findByIdempotencyKey("key-123"))
                .thenReturn(Optional.of(existing));

        assertThrows(
                IllegalStateException.class,
                () -> createOrderForTest(new BigDecimal("500.00"), "key-123")
        );

        verify(orderRepository, never()).saveAndFlush(any(Order.class));
    }

    @Test
    void createOrder_handlesConcurrentRaceOnIdempotencyKey() {
        Order winner = orderWithStatus(OrderStatus.PLACED, "450.00");
        winner.setIdempotencyKey("race-key");
        winner.setCustomerUserId(CUSTOMER_ID);
        winner.setRestaurantUserId(RESTAURANT_ID);

        when(orderRepository.findByIdempotencyKey("race-key"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(winner));

        when(orderRepository.saveAndFlush(any(Order.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        Order result = createOrderForTest(new BigDecimal("450.00"), "race-key");

        assertSame(winner, result);
        verify(orderRepository, times(2)).findByIdempotencyKey("race-key");
    }

    @Test
    void createOrder_rejectsTooLongIdempotencyKey() {
        String tooLongKey = "a".repeat(129);

        assertThrows(
                IllegalArgumentException.class,
                () -> createOrderForTest(new BigDecimal("100.00"), tooLongKey)
        );

        verify(orderRepository, never()).findByIdempotencyKey(anyString());
        verify(orderRepository, never()).save(any(Order.class));
    }

    // ---------- GET ORDER ----------

    @Test
    void getOrderById_returnsOrderWhenFound() {
        Order order = orderWithStatus(OrderStatus.PLACED, "250.00");

        when(orderRepository.findById(1L))
                .thenReturn(Optional.of(order));

        Order found = orderService.getOrderById(1L, ADMIN_ID, Role.ADMIN);

        assertSame(order, found);
    }

    @Test
    void getOrderById_throwsNotFoundWhenMissing() {
        when(orderRepository.findById(99L))
                .thenReturn(Optional.empty());

        ResourceNotFoundException ex = assertThrows(
                ResourceNotFoundException.class,
                () -> orderService.getOrderById(99L, ADMIN_ID, Role.ADMIN)
        );

        assertTrue(ex.getMessage().contains("99"));
    }

    // ---------- VALID STATUS TRANSITIONS ----------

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

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.updateOrderStatus(
                1L, to, ADMIN_ID, Role.ADMIN
        );

        assertEquals(to, updated.getStatus());
        verify(orderRepository).save(order);
    }

    @Test
    void updateOrderStatus_rejectsAcceptWhenPaymentPending() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.PENDING);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.ACCEPTED, ADMIN_ID, Role.ADMIN
                )
        );

        assertTrue(ex.getMessage().contains("Payment must succeed"));
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_rejectsAcceptWhenPaymentFailed() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.FAILED);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.ACCEPTED, ADMIN_ID, Role.ADMIN
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    // ---------- PAYMENT ----------

    @Test
    void markPaymentSucceeded_setsPaidAndPaidAt() {
        Order order = orderWithStatus(OrderStatus.PLACED, "450.00");

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.markPaymentSucceeded(
                1L, new BigDecimal("450.0")
        );

        assertEquals(PaymentStatus.PAID, updated.getPaymentStatus());
        assertNotNull(updated.getPaidAt());
        verify(orderRepository).save(order);
    }

    @Test
    void markPaymentSucceeded_rejectsAmountMismatch() {
        Order order = orderWithStatus(OrderStatus.PLACED, "450.00");

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        assertThrows(
                IllegalStateException.class,
                () -> orderService.markPaymentSucceeded(
                        1L, new BigDecimal("400.00")
                )
        );

        assertEquals(PaymentStatus.PENDING, order.getPaymentStatus());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void markPaymentSucceeded_rejectsCancelledOrder() {
        Order order = orderWithStatus(OrderStatus.CANCELLED, "450.00");

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> orderService.markPaymentSucceeded(1L, new BigDecimal("450.00"))
        );

        assertTrue(ex.getMessage().contains("cancelled"));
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

    // ---------- INVALID STATUS TRANSITIONS ----------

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

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> orderService.updateOrderStatus(
                        1L, to, ADMIN_ID, Role.ADMIN
                )
        );

        assertTrue(ex.getMessage().contains(from + " -> " + to));
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_throwsNotFoundWhenOrderMissing() {
        when(orderRepository.findByIdForUpdate(42L)).thenReturn(Optional.empty());

        assertThrows(
                ResourceNotFoundException.class,
                () -> orderService.updateOrderStatus(
                        42L, OrderStatus.ACCEPTED, ADMIN_ID, Role.ADMIN
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    // ---------- ROLE AND OWNERSHIP ----------

    @Test
    void updateOrderStatus_customerCannotMarkOrderAsDelivered() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");
        order.setCustomerUserId(CUSTOMER_ID);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.DELIVERED, CUSTOMER_ID, Role.CUSTOMER
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_riderCannotAcceptOrder() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setPaymentStatus(PaymentStatus.PAID);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.ACCEPTED, 10L, Role.RIDER
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_restaurantCannotMarkOrderAsDelivered() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");
        order.setRestaurantUserId(10L);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));

        assertThrows(
                AccessDeniedException.class,
                () -> orderService.updateOrderStatus(
                        1L, OrderStatus.DELIVERED, 10L, Role.RESTAURANT
                )
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void updateOrderStatus_customerCanCancelPlacedOrder() {
        Order order = orderWithStatus(OrderStatus.PLACED, "300.00");
        order.setCustomerUserId(CUSTOMER_ID);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);

        Order updated = orderService.updateOrderStatus(
                1L, OrderStatus.CANCELLED, CUSTOMER_ID, Role.CUSTOMER
        );

        assertEquals(OrderStatus.CANCELLED, updated.getStatus());
        verify(orderRepository).save(order);
    }

    @Test
    void updateOrderStatus_deliveredDecrementsAssignedRiderActiveOrders() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");
        order.setAssignedRiderId(9L);
        Rider rider = new Rider(21L, "Rider 9", 2);
        ReflectionTestUtils.setField(rider, "id", 9L);
        rider.setActiveOrders(2);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider));

        Order updated = orderService.updateOrderStatus(
                1L, OrderStatus.DELIVERED, ADMIN_ID, Role.ADMIN
        );

        assertEquals(OrderStatus.DELIVERED, updated.getStatus());
        assertEquals(1, rider.getActiveOrders());
        verify(riderRepository).save(rider);
        verify(eventPublisher).publishEvent(any(OrderTrackingChangedEvent.class));
    }

    @Test
    void updateOrderStatus_deliveredDoesNotDecrementBelowZero() {
        Order order = orderWithStatus(OrderStatus.PICKED_UP, "300.00");
        order.setAssignedRiderId(9L);
        Rider rider = new Rider(21L, "Rider 9", 2);
        ReflectionTestUtils.setField(rider, "id", 9L);
        rider.setActiveOrders(0);

        when(orderRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(order)).thenReturn(order);
        when(riderRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(rider));

        orderService.updateOrderStatus(1L, OrderStatus.DELIVERED, ADMIN_ID, Role.ADMIN);

        assertEquals(0, rider.getActiveOrders());
        verify(riderRepository, never()).save(any(Rider.class));
    }

    // ---------- TEST HELPERS ----------

    private Order createOrderForTest(BigDecimal total, String key) {
        User customer = new User(
                "Test Customer",
                "customer@test.com",
                "password",
                Role.CUSTOMER
        );

        User restaurant = new User(
                "Test Restaurant",
                "restaurant@test.com",
                "password",
                Role.RESTAURANT
        );

        when(userRepository.findById(CUSTOMER_ID))
                .thenReturn(Optional.of(customer));

        when(userRepository.findById(RESTAURANT_ID))
                .thenReturn(Optional.of(restaurant));

        return orderService.createOrder(
                total, CUSTOMER_ID, RESTAURANT_ID, key
        );
    }

    private Order orderWithStatus(OrderStatus status, String total) {
        Order order = new Order();
        order.setStatus(status);
        order.setTotal(new BigDecimal(total));
        return order;
    }
}


package com.tomatolive.order.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import com.tomatolive.user.entity.Role;

@Service
public class OrderService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final OrderRepository orderRepository;

    public OrderService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public Order createOrder(BigDecimal total) {
        return createOrder(total, null);
    }

    public Order createOrder(BigDecimal total, String rawIdempotencyKey) {
        String idempotencyKey = normalizeIdempotencyKey(rawIdempotencyKey);

        if (idempotencyKey != null) {
            Optional<Order> existing = orderRepository.findByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                return validateAndReturnExisting(existing.get(), total);
            }
        }

        Order order = new Order();
        order.setStatus(OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PENDING);
        order.setTotal(total);
        order.setIdempotencyKey(idempotencyKey);

        if (idempotencyKey == null) {
            return orderRepository.save(order);
        }

        // Intentionally outside an outer @Transactional so that if two concurrent requests
        // race on the same Idempotency-Key, the loser catches DataIntegrityViolationException
        // and reads the winner's committed row in a fresh transaction.
        try {
            return orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException ex) {
            Order winner = orderRepository.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> ex);
            return validateAndReturnExisting(winner, total);
        }
    }

    private String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }
        return trimmed;
    }

    private Order validateAndReturnExisting(Order existing, BigDecimal requestedTotal) {
        if (existing.getTotal().compareTo(requestedTotal) != 0) {
            throw new IllegalStateException(
                    "Idempotency-Key already used with a different order total"
            );
        }
        return existing;
    }

    @Transactional(readOnly = true)
    public Order getOrderById(Long orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));
    }

    @Transactional
    public Order updateOrderStatus(Long orderId, OrderStatus newStatus, Role requesterRole) {

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));

        OrderStatus currentStatus = order.getStatus();
        // Check whether the caller's role is allowed to perform this transition.
        boolean roleAllowsTransition = switch (requesterRole) {

            case CUSTOMER ->
                    currentStatus == OrderStatus.PLACED
                            && newStatus == OrderStatus.CANCELLED;

            case RESTAURANT ->
                    (currentStatus == OrderStatus.PLACED
                            && newStatus == OrderStatus.ACCEPTED)
                            || (currentStatus == OrderStatus.ACCEPTED
                            && newStatus == OrderStatus.READY);

            case RIDER ->
                    (currentStatus == OrderStatus.READY
                            && newStatus == OrderStatus.PICKED_UP)
                            || (currentStatus == OrderStatus.PICKED_UP
                            && newStatus == OrderStatus.DELIVERED);

            case ADMIN -> true;
        };

        if (!roleAllowsTransition) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Your role is not allowed to perform this order status transition"
            );
        }

        boolean validTransition = switch (currentStatus) {

            case PLACED -> newStatus == OrderStatus.ACCEPTED
                    || newStatus == OrderStatus.CANCELLED;

            case ACCEPTED -> newStatus == OrderStatus.READY
                    || newStatus == OrderStatus.CANCELLED;

            case READY -> newStatus == OrderStatus.PICKED_UP;

            case PICKED_UP -> newStatus == OrderStatus.DELIVERED;

            case DELIVERED, CANCELLED -> false;
        };

        if (!validTransition) {
            throw new IllegalStateException(
                    "Invalid order status transition: "
                            + currentStatus + " -> " + newStatus
            );
        }

        if (currentStatus == OrderStatus.PLACED
                && newStatus == OrderStatus.ACCEPTED
                && order.getPaymentStatus() != PaymentStatus.PAID) {
            throw new IllegalStateException(
                    "Payment must succeed before accepting order " + orderId
            );
        }

        order.setStatus(newStatus);

        return orderRepository.save(order);
    }

    @Transactional
    public Order markPaymentSucceeded(Long orderId, BigDecimal amount) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Order not found with ID: " + orderId));

        if (amount == null || order.getTotal().compareTo(amount) != 0) {
            throw new IllegalStateException(
                    "Payment amount does not match order total for order " + orderId
            );
        }

        if (order.getPaymentStatus() != PaymentStatus.PAID) {
            order.setPaymentStatus(PaymentStatus.PAID);
            order.setPaidAt(Instant.now());
            return orderRepository.save(order);
        }
        return order;
    }

    @Transactional
    public Order markPaymentFailed(Long orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException("Order not found with ID: " + orderId));

        // Never downgrade a paid order due to out-of-order webhook delivery
        if (order.getPaymentStatus() == PaymentStatus.PENDING) {
            order.setPaymentStatus(PaymentStatus.FAILED);
            return orderRepository.save(order);
        }
        return order;
    }
}

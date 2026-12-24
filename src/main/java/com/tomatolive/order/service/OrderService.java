package com.tomatolive.order.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.dispatch.service.OutboxEventService;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.entity.Rider;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.event.OrderTrackingChangedEvent;
import com.tomatolive.user.entity.Role;
import com.tomatolive.user.entity.User;
import com.tomatolive.user.repository.UserRepository;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

@Service
public class OrderService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final OrderRepository orderRepository;
    private final UserRepository userRepository;
    private final RiderRepository riderRepository;
    private final OutboxEventService outboxEventService;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(
            OrderRepository orderRepository,
            UserRepository userRepository,
            RiderRepository riderRepository,
            OutboxEventService outboxEventService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.userRepository = userRepository;
        this.riderRepository = riderRepository;
        this.outboxEventService = outboxEventService;
        this.eventPublisher = eventPublisher;
    }

    // CREATE ORDER

    public Order createOrder(
            BigDecimal total,
            Long customerUserId,
            Long restaurantUserId,
            String rawIdempotencyKey
    ) {
        // Verify that the customer exists and has the CUSTOMER role.
        User customer = userRepository.findById(customerUserId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Customer user not found with ID: " + customerUserId
                        ));

        if (customer.getRole() != Role.CUSTOMER) {
            throw new AccessDeniedException(
                    "Only customers can create orders"
            );
        }

        // Verify that the selected restaurant actually exists.
        User restaurant = userRepository.findById(restaurantUserId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Restaurant user not found with ID: " + restaurantUserId
                        ));

        if (restaurant.getRole() != Role.RESTAURANT) {
            throw new IllegalArgumentException(
                    "Selected user is not registered as a restaurant"
            );
        }

        String idempotencyKey = normalizeIdempotencyKey(rawIdempotencyKey);

        if (idempotencyKey != null) {
            Optional<Order> existing =
                    orderRepository.findByIdempotencyKey(idempotencyKey);

            if (existing.isPresent()) {
                return validateAndReturnExisting(
                        existing.get(),
                        total,
                        customerUserId,
                        restaurantUserId
                );
            }
        }

        Order order = new Order();
        order.setStatus(OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PENDING);
        order.setTotal(total);
        order.setIdempotencyKey(idempotencyKey);

        order.setCustomerUserId(customerUserId);
        order.setRestaurantUserId(restaurantUserId);

        if (idempotencyKey == null) {
            return orderRepository.save(order);
        }

        // Keep this operation outside an outer transaction.
        // This preserves the existing concurrent idempotency handling.
        try {
            return orderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException ex) {

            Order winner = orderRepository.findByIdempotencyKey(idempotencyKey)
                    .orElseThrow(() -> ex);

            return validateAndReturnExisting(
                    winner,
                    total,
                    customerUserId,
                    restaurantUserId
            );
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
                    "Idempotency-Key must not exceed "
                            + MAX_IDEMPOTENCY_KEY_LENGTH + " characters"
            );
        }

        return trimmed;
    }

    private Order validateAndReturnExisting(
            Order existing,
            BigDecimal requestedTotal,
            Long customerUserId,
            Long restaurantUserId
    ) {
        boolean sameTotal =
                existing.getTotal().compareTo(requestedTotal) == 0;

        boolean sameCustomer =
                Objects.equals(existing.getCustomerUserId(), customerUserId);

        boolean sameRestaurant =
                Objects.equals(existing.getRestaurantUserId(), restaurantUserId);

        if (!sameTotal || !sameCustomer || !sameRestaurant) {
            throw new IllegalStateException(
                    "Idempotency-Key already used with different order details"
            );
        }

        return existing;
    }

    // GET ORDER WITH OWNERSHIP VERIFICATION

    @Transactional(readOnly = true)
    public Order getOrderById(
            Long orderId,
            Long requesterUserId,
            Role requesterRole
    ) {
        Order order = findOrder(orderId);

        verifyOrderAccess(order, requesterUserId, requesterRole);

        return order;
    }

    // UPDATE ORDER STATUS

    @Transactional
    public Order updateOrderStatus(
            Long orderId,
            OrderStatus newStatus,
            Long requesterUserId,
            Role requesterRole
    ) {
        // Lock the order row so concurrent status updates and offer acceptance serialize cleanly.
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));

        // First verify ownership or assignment.
        verifyOrderAccess(order, requesterUserId, requesterRole);

        OrderStatus currentStatus = order.getStatus();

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
            throw new AccessDeniedException(
                    "Your role is not allowed to perform this order status transition"
            );
        }

        boolean validTransition = switch (currentStatus) {

            case PLACED ->
                    newStatus == OrderStatus.ACCEPTED
                            || newStatus == OrderStatus.CANCELLED;

            case ACCEPTED ->
                    newStatus == OrderStatus.READY
                            || newStatus == OrderStatus.CANCELLED;

            case READY ->
                    newStatus == OrderStatus.PICKED_UP;

            case PICKED_UP ->
                    newStatus == OrderStatus.DELIVERED;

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

        Order savedOrder = orderRepository.save(order);

        // Release rider capacity once an assigned order is delivered.
        if (currentStatus == OrderStatus.PICKED_UP
                && newStatus == OrderStatus.DELIVERED
                && savedOrder.getAssignedRiderId() != null) {
            riderRepository.findByIdForUpdate(savedOrder.getAssignedRiderId())
                    .ifPresent(rider -> {
                        if (rider.getActiveOrders() > 0) {
                            rider.setActiveOrders(rider.getActiveOrders() - 1);
                            riderRepository.save(rider);
                        }
                    });
        }

        // Create an outbox event when the order becomes READY.
        // The order update and outbox insert participate in the same transaction.
        if (newStatus == OrderStatus.READY) {
            outboxEventService.createOrderReadyEvent(savedOrder);
        }

        eventPublisher.publishEvent(new OrderTrackingChangedEvent(savedOrder.getId()));

        return savedOrder;
    }

    // OWNERSHIP CHECK

    private void verifyOrderAccess(
            Order order,
            Long requesterUserId,
            Role requesterRole
    ) {
        if (requesterRole == Role.ADMIN) {
            return;
        }

        boolean allowed = switch (requesterRole) {

            case CUSTOMER ->
                    Objects.equals(
                            order.getCustomerUserId(),
                            requesterUserId
                    );

            case RESTAURANT ->
                    Objects.equals(
                            order.getRestaurantUserId(),
                            requesterUserId
                    );

            case RIDER -> {
                Optional<Rider> rider =
                        riderRepository.findByUserId(requesterUserId);

                yield rider.isPresent()
                        && Objects.equals(
                        order.getAssignedRiderId(),
                        rider.get().getId()
                );
            }

            case ADMIN -> true;
        };

        if (!allowed) {
            throw new AccessDeniedException("Access denied");
        }
    }

    private Order findOrder(Long orderId) {
        return orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));
    }

    // PAYMENT SUCCESS

    @Transactional
    public Order markPaymentSucceeded(Long orderId, BigDecimal amount) {

        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));

        if (amount == null || order.getTotal().compareTo(amount) != 0) {
            throw new IllegalStateException(
                    "Payment amount does not match order total for order "
                            + orderId
            );
        }

        if (order.getStatus() == OrderStatus.CANCELLED) {
            throw new IllegalStateException(
                    "Cannot mark payment succeeded for cancelled order " + orderId
            );
        }

        if (order.getPaymentStatus() != PaymentStatus.PAID) {
            order.setPaymentStatus(PaymentStatus.PAID);
            order.setPaidAt(Instant.now());

            return orderRepository.save(order);
        }

        return order;
    }

    // PAYMENT FAILURE

    @Transactional
    public Order markPaymentFailed(Long orderId) {

        Order order = findOrder(orderId);

        // Never downgrade a paid order because of out-of-order webhook delivery.
        if (order.getPaymentStatus() == PaymentStatus.PENDING) {
            order.setPaymentStatus(PaymentStatus.FAILED);

            return orderRepository.save(order);
        }

        return order;
    }
}
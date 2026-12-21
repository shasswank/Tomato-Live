
package com.tomatolive.order.service;

import com.tomatolive.common.exception.ResourceNotFoundException;
import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
public class OrderService {

    private final OrderRepository orderRepository;

    public OrderService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional
    public Order createOrder(BigDecimal total) {

        Order order = new Order();

        order.setStatus(OrderStatus.PLACED);
        order.setTotal(total);

        return orderRepository.save(order);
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
    public Order updateOrderStatus(Long orderId, OrderStatus newStatus) {

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Order not found with ID: " + orderId
                        ));

        OrderStatus currentStatus = order.getStatus();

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

        order.setStatus(newStatus);

        return orderRepository.save(order);
    }
}

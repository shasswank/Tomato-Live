package com.tomatolive.order.dto;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.entity.OrderStatus;

import java.math.BigDecimal;

public record OrderResponse(Long id, OrderStatus status, BigDecimal total) {

    public static OrderResponse from(Order order) {
        return new OrderResponse(order.getId(), order.getStatus(), order.getTotal());
    }
}

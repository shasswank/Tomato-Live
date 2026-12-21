package com.tomatolive.order.dto;

import com.tomatolive.order.entity.OrderStatus;

public record UpdateOrderStatusRequest(OrderStatus status) {
}

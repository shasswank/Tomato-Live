package com.tomatolive.order.dto;

import java.math.BigDecimal;

public record CreateOrderRequest(BigDecimal total) {
}

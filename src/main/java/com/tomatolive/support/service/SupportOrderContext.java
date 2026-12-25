package com.tomatolive.support.service;

import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;

public record SupportOrderContext(
        Long orderId,
        OrderStatus orderStatus,
        PaymentStatus paymentStatus,
        BigDecimal total,
        Instant createdAt,
        Instant updatedAt,
        Long riderId,
        Double riderLat,
        Double riderLng,
        Boolean riderOnline,
        Double distanceKm,
        Integer etaMinutes,
        SupportDelayReason delayReason
) {
}

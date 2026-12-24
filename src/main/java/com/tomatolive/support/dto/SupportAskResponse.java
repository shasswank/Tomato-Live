package com.tomatolive.support.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.support.service.SupportDelayReason;

import java.time.Instant;

public record SupportAskResponse(
        @JsonProperty("order_id") Long orderId,
        String answer,
        @JsonProperty("delay_reason") SupportDelayReason delayReason,
        @JsonProperty("order_status") OrderStatus orderStatus,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        @JsonProperty("rider_online") Boolean riderOnline,
        @JsonProperty("updated_at") Instant updatedAt
) {
}

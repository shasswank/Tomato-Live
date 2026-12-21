package com.tomatolive.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

public record PaymentWebhookEvent(
        String id,
        String type,
        EventData data
) {

    public record EventData(
            @JsonProperty("order_id") Long orderId,
            BigDecimal amount
    ) {
    }
}

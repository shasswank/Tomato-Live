package com.tomatolive.support.service;

import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.support.exception.AiProviderUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiSupportAiClientTest {

    @Test
    void refusesToCallProviderWhenApiKeyIsNotConfigured() {
        OpenAiSupportAiClient client = new OpenAiSupportAiClient(
                RestClient.builder(),
                "https://api.openai.com/v1",
                "",
                "gpt-4o-mini"
        );
        SupportOrderContext context = new SupportOrderContext(
                1L,
                OrderStatus.PLACED,
                PaymentStatus.PENDING,
                new BigDecimal("10.00"),
                Instant.now(),
                Instant.now(),
                null,
                null,
                null,
                null,
                null,
                null,
                SupportDelayReason.PAYMENT_PENDING
        );

        assertThrows(
                AiProviderUnavailableException.class,
                () -> client.generateAnswer("Where is my order?", context)
        );
    }
}

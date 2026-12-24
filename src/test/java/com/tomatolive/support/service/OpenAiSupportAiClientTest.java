package com.tomatolive.support.service;

import com.tomatolive.order.entity.OrderStatus;
import com.tomatolive.order.entity.PaymentStatus;
import com.tomatolive.support.exception.AiProviderUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenAiSupportAiClientTest {

    @Test
    void sendsVerifiedFactsToProviderAndParsesItsAnswer() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        OpenAiSupportAiClient client = new OpenAiSupportAiClient(
                builder,
                "https://api.openai.com/v1",
                "test-api-key",
                "gpt-4o-mini"
        );
        SupportOrderContext context = new SupportOrderContext(
                42L,
                OrderStatus.READY,
                PaymentStatus.PAID,
                new BigDecimal("125.50"),
                Instant.parse("2026-12-25T09:00:00Z"),
                Instant.parse("2026-12-25T09:05:00Z"),
                null,
                null,
                null,
                null,
                null,
                null,
                SupportDelayReason.RIDER_ASSIGNMENT_PENDING
        );

        server.expect(requestTo("https://api.openai.com/v1/chat/completions"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-api-key"))
                .andExpect(jsonPath("$.model").value("gpt-4o-mini"))
                .andExpect(jsonPath("$.messages[1].content", containsString("Customer question:")))
                .andExpect(jsonPath("$.messages[1].content", containsString("Where is my rider?")))
                .andExpect(jsonPath("$.messages[1].content", containsString("Order ID: 42")))
                .andExpect(jsonPath("$.messages[1].content", containsString("Classified delay reason: RIDER_ASSIGNMENT_PENDING")))
                .andRespond(withSuccess(
                        """
                        {"choices":[{"message":{"content":"Your order is ready and waiting for rider assignment."}}]}
                        """,
                        MediaType.APPLICATION_JSON
                ));

        String answer = client.generateAnswer("Where is my rider?", context);

        assertEquals("Your order is ready and waiting for rider assignment.", answer);
        server.verify();
    }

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

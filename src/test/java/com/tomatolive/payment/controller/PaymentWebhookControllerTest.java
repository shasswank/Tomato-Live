package com.tomatolive.payment.controller;

import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.common.exception.InvalidSignatureException;
import com.tomatolive.payment.service.PaymentWebhookService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PaymentWebhookController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class PaymentWebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentWebhookService paymentWebhookService;

    @Test
    void webhook_isPublicWithoutJwtAndReturnsProcessed() throws Exception {
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":450.00}}";
        when(paymentWebhookService.processWebhook("t=1700000000,v1=sig", body))
                .thenReturn(Map.of("status", "processed", "event_id", "evt_1"));

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=1700000000,v1=sig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("processed"))
                .andExpect(jsonPath("$.event_id").value("evt_1"));
    }

    @Test
    void webhook_returnsUnauthorizedOnForgedSignature() throws Exception {
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":450.00}}";
        when(paymentWebhookService.processWebhook("t=1700000000,v1=bad", body))
                .thenThrow(new InvalidSignatureException("Invalid webhook signature"));

        mockMvc.perform(post("/api/payments/webhook")
                        .header("X-Signature", "t=1700000000,v1=bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.message").value("Invalid webhook signature"))
                .andExpect(jsonPath("$.path").value("/api/payments/webhook"));
    }
}

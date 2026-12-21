package com.tomatolive.payment.controller;

import com.tomatolive.payment.service.PaymentWebhookService;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/payments")
public class PaymentWebhookController {

    private final PaymentWebhookService paymentWebhookService;

    public PaymentWebhookController(PaymentWebhookService paymentWebhookService) {
        this.paymentWebhookService = paymentWebhookService;
    }

    @PostMapping("/webhook")
    public Map<String, String> handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            @RequestBody String rawBody
    ) {
        return paymentWebhookService.processWebhook(signatureHeader, rawBody);
    }
}

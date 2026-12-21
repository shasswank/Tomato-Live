package com.tomatolive.payment.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.payment")
public record PaymentProperties(
        String webhookSecret,
        long webhookToleranceSeconds
) {

    public PaymentProperties {
        if (webhookToleranceSeconds <= 0) {
            webhookToleranceSeconds = 300;
        }
    }
}

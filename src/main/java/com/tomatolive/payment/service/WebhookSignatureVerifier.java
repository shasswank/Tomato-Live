package com.tomatolive.payment.service;

import com.tomatolive.common.exception.InvalidSignatureException;
import com.tomatolive.payment.config.PaymentProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;

@Component
public class WebhookSignatureVerifier {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private final PaymentProperties paymentProperties;
    private final Clock clock;

    @Autowired
    public WebhookSignatureVerifier(PaymentProperties paymentProperties) {
        this(paymentProperties, Clock.systemUTC());
    }

    WebhookSignatureVerifier(PaymentProperties paymentProperties, Clock clock) {
        this.paymentProperties = paymentProperties;
        this.clock = clock;
    }

    public void verify(String signatureHeader, String rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new InvalidSignatureException("Missing X-Signature header");
        }
        String secret = paymentProperties.webhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("app.payment.webhook-secret (TOMATO_PAYMENT_WEBHOOK_SECRET) is not configured");
        }

        String timestampPart = null;
        String signaturePart = null;

        for (String part : signatureHeader.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length != 2) {
                continue;
            }
            if ("t".equals(kv[0].trim())) {
                timestampPart = kv[1].trim();
            } else if ("v1".equals(kv[0].trim())) {
                signaturePart = kv[1].trim().toLowerCase(Locale.ROOT);
            }
        }

        if (timestampPart == null || signaturePart == null || signaturePart.isEmpty()) {
            throw new InvalidSignatureException("Invalid X-Signature header format");
        }

        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(timestampPart);
        } catch (NumberFormatException ex) {
            throw new InvalidSignatureException("Invalid webhook timestamp");
        }

        long nowSeconds = clock.instant().getEpochSecond();
        if (Math.abs(nowSeconds - timestampSeconds) > paymentProperties.webhookToleranceSeconds()) {
            throw new InvalidSignatureException("Webhook timestamp is outside the allowed replay window");
        }

        String signedPayload = timestampPart + "." + (rawBody == null ? "" : rawBody);
        String expectedHex = computeHmacSha256Hex(secret, signedPayload);

        boolean valid = MessageDigest.isEqual(
                expectedHex.getBytes(StandardCharsets.UTF_8),
                signaturePart.getBytes(StandardCharsets.UTF_8)
        );
        if (!valid) {
            throw new InvalidSignatureException("Invalid webhook signature");
        }
    }

    public static String computeHmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(keySpec);
            byte[] digest = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }
}

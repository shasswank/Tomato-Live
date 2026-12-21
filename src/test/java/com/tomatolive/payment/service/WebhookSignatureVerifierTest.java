package com.tomatolive.payment.service;

import com.tomatolive.common.exception.InvalidSignatureException;
import com.tomatolive.payment.config.PaymentProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class WebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_test_secret";
    private static final long FIXED_NOW = 1_700_000_000L;

    private final Clock fixedClock = Clock.fixed(Instant.ofEpochSecond(FIXED_NOW), ZoneOffset.UTC);
    private final WebhookSignatureVerifier verifier =
            new WebhookSignatureVerifier(new PaymentProperties(SECRET, 300), fixedClock);

    @Test
    void verify_acceptsValidSignatureWithinWindow() {
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":450.00}}";
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(SECRET, FIXED_NOW + "." + body);
        String header = "t=" + FIXED_NOW + ",v1=" + sig;

        assertDoesNotThrow(() -> verifier.verify(header, body));
    }

    @Test
    void verify_acceptsUppercaseHexSignature() {
        String body = "{\"id\":\"evt_1\"}";
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(SECRET, FIXED_NOW + "." + body)
                .toUpperCase(Locale.ROOT);
        String header = "t=" + FIXED_NOW + ",v1=" + sig;

        assertDoesNotThrow(() -> verifier.verify(header, body));
    }

    @Test
    void verify_rejectsForgedSignature() {
        String body = "{\"id\":\"evt_1\"}";
        String header = "t=" + FIXED_NOW + ",v1=deadbeef";

        assertThrows(InvalidSignatureException.class, () -> verifier.verify(header, body));
    }

    @Test
    void verify_rejectsTamperedRawBody() {
        String original = "{\"id\":\"evt_1\",\"amount\":450.00}";
        String tampered = "{\"id\":\"evt_1\", \"amount\":450.00}";
        String sig = WebhookSignatureVerifier.computeHmacSha256Hex(SECRET, FIXED_NOW + "." + original);

        assertThrows(InvalidSignatureException.class, () -> verifier.verify("t=" + FIXED_NOW + ",v1=" + sig, tampered));
    }

    @Test
    void verify_rejectsMissingAndMalformedHeaders() {
        assertThrows(InvalidSignatureException.class, () -> verifier.verify(null, "{}"));
        assertThrows(InvalidSignatureException.class, () -> verifier.verify("   ", "{}"));
        assertThrows(InvalidSignatureException.class, () -> verifier.verify("v1=abc", "{}"));
        assertThrows(InvalidSignatureException.class, () -> verifier.verify("t=notanumber,v1=abc", "{}"));
    }

    @Test
    void verify_rejectsStaleAndFutureTimestamps() {
        String body = "{\"id\":\"evt_1\"}";
        long oldTs = FIXED_NOW - 301;
        String oldSig = WebhookSignatureVerifier.computeHmacSha256Hex(SECRET, oldTs + "." + body);
        assertThrows(InvalidSignatureException.class, () -> verifier.verify("t=" + oldTs + ",v1=" + oldSig, body));

        long futureTs = FIXED_NOW + 301;
        String futureSig = WebhookSignatureVerifier.computeHmacSha256Hex(SECRET, futureTs + "." + body);
        assertThrows(InvalidSignatureException.class, () -> verifier.verify("t=" + futureTs + ",v1=" + futureSig, body));
    }
}

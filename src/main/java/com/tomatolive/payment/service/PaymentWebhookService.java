package com.tomatolive.payment.service;

import com.tomatolive.order.service.OrderService;
import com.tomatolive.payment.dto.PaymentWebhookEvent;
import com.tomatolive.payment.entity.PaymentEvent;
import com.tomatolive.payment.repository.PaymentEventRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Map;

@Service
public class PaymentWebhookService {

    private static final String EVENT_PAYMENT_SUCCEEDED = "payment.succeeded";
    private static final String EVENT_PAYMENT_FAILED = "payment.failed";

    private final WebhookSignatureVerifier signatureVerifier;
    private final PaymentEventRepository paymentEventRepository;
    private final OrderService orderService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            PaymentEventRepository paymentEventRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.signatureVerifier = signatureVerifier;
        this.paymentEventRepository = paymentEventRepository;
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public Map<String, String> processWebhook(String signatureHeader, String rawBody) {
        // 1. Verify HMAC signature and replay timestamp BEFORE parsing untrusted JSON
        signatureVerifier.verify(signatureHeader, rawBody);

        // 2. Parse and validate the exact raw body payload
        PaymentWebhookEvent event = parseAndValidate(rawBody);

        // 3. Fast-path idempotency check
        if (paymentEventRepository.existsByEventId(event.id())) {
            return Map.of("status", "duplicate", "event_id", event.id());
        }

        // 4. Atomically record event + update order state; catch concurrent duplicate deliveries
        try {
            String outcome = transactionTemplate.execute(status -> applyEvent(event));
            return Map.of("status", outcome, "event_id", event.id());
        } catch (DataIntegrityViolationException ex) {
            if (paymentEventRepository.existsByEventId(event.id())) {
                return Map.of("status", "duplicate", "event_id", event.id());
            }
            throw ex;
        }
    }

    private String applyEvent(PaymentWebhookEvent event) {
        PaymentEvent entity = new PaymentEvent(
                event.id(),
                event.type(),
                event.data().orderId(),
                event.data().amount()
        );
        // Save first so duplicate event_id fails fast before locking/updating Order.
        // If updating Order fails (e.g. 404 or amount mismatch), the transaction rolls back this insert.
        paymentEventRepository.saveAndFlush(entity);

        return switch (event.type()) {
            case EVENT_PAYMENT_SUCCEEDED -> {
                orderService.markPaymentSucceeded(event.data().orderId(), event.data().amount());
                yield "processed";
            }
            case EVENT_PAYMENT_FAILED -> {
                orderService.markPaymentFailed(event.data().orderId());
                yield "processed";
            }
            default -> "ignored";
        };
    }

    private PaymentWebhookEvent parseAndValidate(String rawBody) {
        if (rawBody == null || rawBody.isBlank()) {
            throw new IllegalArgumentException("Webhook body must not be empty");
        }

        PaymentWebhookEvent event;
        try {
            event = objectMapper.readValue(rawBody, PaymentWebhookEvent.class);
        } catch (JacksonException ex) {
            throw new IllegalArgumentException("Malformed payment webhook payload");
        }

        if (event == null || event.id() == null || event.id().isBlank()) {
            throw new IllegalArgumentException("Webhook event id is required");
        }
        if (event.id().length() > 128) {
            throw new IllegalArgumentException("Webhook event id must not exceed 128 characters");
        }
        if (event.type() == null || event.type().isBlank()) {
            throw new IllegalArgumentException("Webhook event type is required");
        }
        if (event.data() == null || event.data().orderId() == null) {
            throw new IllegalArgumentException("Webhook data.order_id is required");
        }
        BigDecimal amount = event.data().amount();
        if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Webhook data.amount must be greater than 0");
        }
        BigDecimal normalizedAmount = amount.stripTrailingZeros();
        int fractionDigits = Math.max(normalizedAmount.scale(), 0);
        int integerDigits = normalizedAmount.precision() - normalizedAmount.scale();
        if (integerDigits > 8 || fractionDigits > 2) {
            throw new IllegalArgumentException(
                    "Webhook data.amount must have at most 8 integer digits and 2 decimal places"
            );
        }
        return event;
    }
}

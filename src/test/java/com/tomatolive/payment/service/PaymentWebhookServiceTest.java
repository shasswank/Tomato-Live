package com.tomatolive.payment.service;

import com.tomatolive.common.exception.InvalidSignatureException;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.payment.entity.PaymentEvent;
import com.tomatolive.payment.repository.PaymentEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentWebhookServiceTest {

    private static final String SUCCEEDED_JSON = """
            {"id":"evt_1","type":"payment.succeeded","data":{"order_id":1,"amount":450.00}}
            """;

    @Mock
    private WebhookSignatureVerifier signatureVerifier;

    @Mock
    private PaymentEventRepository paymentEventRepository;

    @Mock
    private OrderService orderService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private PaymentWebhookService service;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service = new PaymentWebhookService(
                signatureVerifier,
                paymentEventRepository,
                orderService,
                new ObjectMapper(),
                transactionManager
        );
    }

    @Test
    void processWebhook_paymentSucceededSavesEventAndMarksOrderPaid() {
        when(paymentEventRepository.existsByEventId("evt_1")).thenReturn(false);

        Map<String, String> result = service.processWebhook("t=1,v1=ok", SUCCEEDED_JSON);

        assertEquals("processed", result.get("status"));
        assertEquals("evt_1", result.get("event_id"));
        verify(paymentEventRepository).saveAndFlush(any(PaymentEvent.class));
        verify(orderService).markPaymentSucceeded(1L, new BigDecimal("450.00"));
        verify(transactionManager).commit(any(TransactionStatus.class));
    }

    @Test
    void processWebhook_paymentFailedMarksOrderPaymentFailed() {
        String json = """
                {"id":"evt_2","type":"payment.failed","data":{"order_id":5,"amount":200.00}}
                """;
        when(paymentEventRepository.existsByEventId("evt_2")).thenReturn(false);

        Map<String, String> result = service.processWebhook("t=1,v1=ok", json);

        assertEquals("processed", result.get("status"));
        verify(orderService).markPaymentFailed(5L);
    }

    @Test
    void processWebhook_unknownEventTypeReturnsIgnored() {
        String json = """
                {"id":"evt_3","type":"payment.refunded","data":{"order_id":5,"amount":200.00}}
                """;
        when(paymentEventRepository.existsByEventId("evt_3")).thenReturn(false);

        Map<String, String> result = service.processWebhook("t=1,v1=ok", json);

        assertEquals("ignored", result.get("status"));
        verify(paymentEventRepository).saveAndFlush(any(PaymentEvent.class));
        verifyNoInteractions(orderService);
    }

    @Test
    void processWebhook_duplicateEventReturnsDuplicateWithoutUpdatingOrder() {
        when(paymentEventRepository.existsByEventId("evt_1")).thenReturn(true);

        Map<String, String> result = service.processWebhook("t=1,v1=ok", SUCCEEDED_JSON);

        assertEquals("duplicate", result.get("status"));
        verify(paymentEventRepository, never()).saveAndFlush(any());
        verifyNoInteractions(orderService);
    }

    @Test
    void processWebhook_concurrentDuplicateRaceReturnsDuplicate() {
        when(paymentEventRepository.existsByEventId("evt_1"))
                .thenReturn(false)
                .thenReturn(true);
        when(paymentEventRepository.saveAndFlush(any(PaymentEvent.class)))
                .thenThrow(new DataIntegrityViolationException("unique event_id"));

        Map<String, String> result = service.processWebhook("t=1,v1=ok", SUCCEEDED_JSON);

        assertEquals("duplicate", result.get("status"));
        verifyNoInteractions(orderService);
    }

    @Test
    void processWebhook_rethrowsUnrelatedDataIntegrityViolation() {
        when(paymentEventRepository.existsByEventId("evt_1")).thenReturn(false);
        when(paymentEventRepository.saveAndFlush(any(PaymentEvent.class)))
                .thenThrow(new DataIntegrityViolationException("other error"));

        assertThrows(
                DataIntegrityViolationException.class,
                () -> service.processWebhook("t=1,v1=ok", SUCCEEDED_JSON)
        );
    }

    @Test
    void processWebhook_forgedSignatureFailsBeforeParsingOrDbAccess() {
        doThrow(new InvalidSignatureException("Invalid webhook signature"))
                .when(signatureVerifier).verify("t=1,v1=bad", "not-json");

        assertThrows(
                InvalidSignatureException.class,
                () -> service.processWebhook("t=1,v1=bad", "not-json")
        );
        verifyNoInteractions(paymentEventRepository, orderService);
    }

    @Test
    void processWebhook_rejectsMalformedPayloadAndMissingFields() {
        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", "{bad"));
        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", "{\"id\":\"\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":10}}"));
        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", "{\"id\":\"e1\",\"type\":\"payment.succeeded\",\"data\":{\"amount\":10}}"));
        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", "{\"id\":\"e1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":0}}"));
    }

    @Test
    void processWebhook_rejectsAmountExceedingNumeric10Scale2() {
        String tooManyDecimals = "{\"id\":\"e2\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":100.123}}";
        String tooManyIntegerDigits = "{\"id\":\"e3\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":1,\"amount\":100000000.00}}";

        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", tooManyDecimals));
        assertThrows(IllegalArgumentException.class, () -> service.processWebhook("t=1,v1=ok", tooManyIntegerDigits));
        verifyNoInteractions(paymentEventRepository, orderService);
    }
}

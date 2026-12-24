package com.tomatolive.dispatch.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import com.tomatolive.dispatch.entity.OutboxEvent;
import com.tomatolive.dispatch.repository.OutboxEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherServiceTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private RabbitTemplate rabbitTemplate;

    @Mock
    private PlatformTransactionManager transactionManager;

    private OutboxPublisherService publisherService;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        publisherService = new OutboxPublisherService(
                outboxEventRepository,
                rabbitTemplate,
                new ObjectMapper(),
                transactionManager
        );
    }

    @Test
    void publishPendingEvents_marksEventPublishedOnSuccess() {
        OutboxEvent event = new OutboxEvent("ORDER", 21L, "ORDER_READY", Map.of("orderId", 21L));
        when(outboxEventRepository.findTop50PendingForUpdateSkipLocked())
                .thenReturn(List.of(event));

        publisherService.publishPendingEvents();

        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMQConfig.DISPATCH_EXCHANGE),
                eq(RabbitMQConfig.DISPATCH_ROUTING_KEY),
                eq("{\"orderId\":21}"),
                any(MessagePostProcessor.class)
        );
        assertEquals("PUBLISHED", event.getStatus());
        verify(outboxEventRepository).save(event);
        verify(transactionManager).commit(any());
    }

    @Test
    void publishPendingEvents_recordsRetryAndMarksFailedAtMaxRetries() {
        OutboxEvent event = new OutboxEvent("ORDER", 22L, "ORDER_READY", Map.of("orderId", 22L));
        when(outboxEventRepository.findTop50PendingForUpdateSkipLocked())
                .thenReturn(List.of(event));
        doThrow(new RuntimeException("broker down"))
                .when(rabbitTemplate)
                .convertAndSend(anyString(), anyString(), anyString(), any(MessagePostProcessor.class));

        for (int i = 1; i < OutboxPublisherService.MAX_RETRIES; i++) {
            publisherService.publishPendingEvents();
            assertEquals("PENDING", event.getStatus());
            assertEquals(i, event.getRetryCount());
        }

        publisherService.publishPendingEvents();
        assertEquals("FAILED", event.getStatus());
        assertEquals(OutboxPublisherService.MAX_RETRIES, event.getRetryCount());
    }
}

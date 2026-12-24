package com.tomatolive.dispatch.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderReadyConsumerTest {

    @Mock
    private DispatchService dispatchService;

    @Mock
    private RabbitTemplate rabbitTemplate;

    private OrderReadyConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new OrderReadyConsumer(dispatchService, new ObjectMapper(), rabbitTemplate);
    }

    @Test
    void handleOrderReadyEvent_dispatchesValidOrderId() {
        Message message = jsonMessage("{\"orderId\":21,\"restaurantUserId\":23}");

        consumer.handleOrderReadyEvent(message);

        verify(dispatchService).createNextOffer(21L);
        verifyNoInteractions(rabbitTemplate);
    }

    @Test
    void handleOrderReadyEvent_deadLettersAndRejectsMalformedJson() {
        Message bad = jsonMessage("{invalid");

        assertThrows(
                AmqpRejectAndDontRequeueException.class,
                () -> consumer.handleOrderReadyEvent(bad)
        );
        verify(rabbitTemplate).send(
                RabbitMQConfig.DISPATCH_DLX,
                RabbitMQConfig.DISPATCH_DLQ_ROUTING_KEY,
                bad
        );
        verifyNoInteractions(dispatchService);
    }

    @Test
    void handleOrderReadyEvent_deadLettersAndRejectsMissingOrNonNumericOrderId() {
        Message missing = jsonMessage("{\"restaurantUserId\":23}");
        Message nonNumeric = jsonMessage("{\"orderId\":\"abc\"}");
        Message array = jsonMessage("[1,2,3]");

        assertThrows(AmqpRejectAndDontRequeueException.class, () -> consumer.handleOrderReadyEvent(missing));
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> consumer.handleOrderReadyEvent(nonNumeric));
        assertThrows(AmqpRejectAndDontRequeueException.class, () -> consumer.handleOrderReadyEvent(array));

        verify(rabbitTemplate, times(3)).send(
                eq(RabbitMQConfig.DISPATCH_DLX),
                eq(RabbitMQConfig.DISPATCH_DLQ_ROUTING_KEY),
                any(Message.class)
        );
        verifyNoInteractions(dispatchService);
    }

    private Message jsonMessage(String body) {
        return new Message(body.getBytes(StandardCharsets.UTF_8));
    }
}

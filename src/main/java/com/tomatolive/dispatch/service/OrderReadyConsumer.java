
package com.tomatolive.dispatch.service;

import java.io.IOException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
public class OrderReadyConsumer {

    private static final Logger log =
            LoggerFactory.getLogger(OrderReadyConsumer.class);

    private final DispatchService dispatchService;
    private final ObjectMapper objectMapper;
    private final RabbitTemplate rabbitTemplate;

    public OrderReadyConsumer(
            DispatchService dispatchService,
            ObjectMapper objectMapper,
            RabbitTemplate rabbitTemplate
    ) {
        this.dispatchService = dispatchService;
        this.objectMapper = objectMapper;
        this.rabbitTemplate = rabbitTemplate;
    }

    @RabbitListener(queues = RabbitMQConfig.DISPATCH_QUEUE)
    public void handleOrderReadyEvent(Message message) {

        JsonNode event;

        try {
            event = objectMapper.readTree(message.getBody());
        } catch (IOException exception) {
            deadLetterAndReject(message, "Invalid ORDER_READY event: malformed JSON", exception);
            return;
        }

        if (event == null || !event.isObject()) {
            deadLetterAndReject(message, "Invalid ORDER_READY event: payload must be a JSON object", null);
            return;
        }

        JsonNode orderIdNode = event.get("orderId");

        if (orderIdNode == null || !orderIdNode.isIntegralNumber()
                || !orderIdNode.canConvertToLong()) {
            deadLetterAndReject(message, "Invalid ORDER_READY event: orderId is missing or invalid", null);
            return;
        }

        Long orderId = orderIdNode.longValue();

        log.info("Received ORDER_READY event for order {}", orderId);

        dispatchService.createNextOffer(orderId);

        log.info("Dispatch processing completed for order {}", orderId);
    }

    private void deadLetterAndReject(Message message, String reason, Exception cause) {
        log.error("Routing poison message to DLQ '{}': {}", RabbitMQConfig.DISPATCH_DLQ, reason);
        try {
            if (message.getMessageProperties() != null) {
                message.getMessageProperties().setHeader("x-dead-letter-reason", reason);
            }
            rabbitTemplate.send(
                    RabbitMQConfig.DISPATCH_DLX,
                    RabbitMQConfig.DISPATCH_DLQ_ROUTING_KEY,
                    message
            );
        } catch (Exception dlqException) {
            log.error("Failed to publish poison message to DLQ '{}'", RabbitMQConfig.DISPATCH_DLQ, dlqException);
        }
        throw cause != null
                ? new AmqpRejectAndDontRequeueException(reason, cause)
                : new AmqpRejectAndDontRequeueException(reason);
    }
}


package com.tomatolive.dispatch.service;

import java.io.IOException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

@Component
public class OrderReadyConsumer {

    private static final Logger log =
            LoggerFactory.getLogger(OrderReadyConsumer.class);

    private final DispatchService dispatchService;
    private final ObjectMapper objectMapper;

    public OrderReadyConsumer(
            DispatchService dispatchService,
            ObjectMapper objectMapper
    ) {
        this.dispatchService = dispatchService;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = RabbitMQConfig.DISPATCH_QUEUE)
    public void handleOrderReadyEvent(Message message) {

        JsonNode event;

        try {
            event = objectMapper.readTree(message.getBody());
        } catch (IOException exception) {
            throw new IllegalArgumentException(
                    "Invalid ORDER_READY event: malformed JSON",
                    exception
            );
        }

        JsonNode orderIdNode = event.get("orderId");

        if (orderIdNode == null || !orderIdNode.isIntegralNumber()
                || !orderIdNode.canConvertToLong()) {
            throw new IllegalArgumentException(
                    "Invalid ORDER_READY event: orderId is missing or invalid"
            );
        }

        Long orderId = orderIdNode.longValue();

        log.info("Received ORDER_READY event for order {}", orderId);

        dispatchService.createNextOffer(orderId);

        log.info("Dispatch processing completed for order {}", orderId);
    }
}

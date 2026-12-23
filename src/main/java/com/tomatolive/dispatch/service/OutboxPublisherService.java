
package com.tomatolive.dispatch.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.dispatch.config.RabbitMQConfig;
import com.tomatolive.dispatch.entity.OutboxEvent;
import com.tomatolive.dispatch.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class OutboxPublisherService {

    private static final Logger log =
            LoggerFactory.getLogger(OutboxPublisherService.class);

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;

    public OutboxPublisherService(
            OutboxEventRepository outboxEventRepository,
            RabbitTemplate rabbitTemplate,
            ObjectMapper objectMapper
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.outbox-poll-interval-ms:1000}")
    public void publishPendingEvents() {

        List<OutboxEvent> events =
                outboxEventRepository
                        .findTop50ByStatusOrderByCreatedAtAsc("PENDING");

        for (OutboxEvent event : events) {

            try {
                String jsonPayload =
                        objectMapper.writeValueAsString(event.getPayload());

                rabbitTemplate.convertAndSend(
                        RabbitMQConfig.DISPATCH_EXCHANGE,
                        RabbitMQConfig.DISPATCH_ROUTING_KEY,
                        jsonPayload,
                        message -> {
                            message.getMessageProperties().setContentType(
                                    MessageProperties.CONTENT_TYPE_JSON
                            );
                            return message;
                        }
                );

                event.markPublished();
                outboxEventRepository.save(event);

                log.info(
                        "Published outbox event. Event ID: {}, Aggregate ID: {}",
                        event.getId(),
                        event.getPayload().get("orderId")
                );

            } catch (Exception exception) {

                event.recordFailure(exception.getMessage());
                outboxEventRepository.save(event);

                log.error(
                        "Failed to publish outbox event. Event ID: {}",
                        event.getId(),
                        exception
                );
            }
        }
    }
}

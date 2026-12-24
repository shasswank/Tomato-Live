
package com.tomatolive.dispatch.service;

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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

@Service
public class OutboxPublisherService {

    private static final Logger log =
            LoggerFactory.getLogger(OutboxPublisherService.class);

    static final int MAX_RETRIES = 5;

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public OutboxPublisherService(
            OutboxEventRepository outboxEventRepository,
            RabbitTemplate rabbitTemplate,
            ObjectMapper objectMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${app.dispatch.outbox-poll-interval-ms:1000}")
    public void publishPendingEvents() {
        transactionTemplate.executeWithoutResult(status -> claimAndPublishBatch());
    }

    private void claimAndPublishBatch() {
        List<OutboxEvent> events =
                outboxEventRepository.findTop50PendingForUpdateSkipLocked();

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

                event.recordFailure(exception.getMessage(), MAX_RETRIES);
                outboxEventRepository.save(event);

                log.error(
                        "Failed to publish outbox event. Event ID: {}, retryCount={}, status={}",
                        event.getId(),
                        event.getRetryCount(),
                        event.getStatus(),
                        exception
                );
            }
        }
    }
}

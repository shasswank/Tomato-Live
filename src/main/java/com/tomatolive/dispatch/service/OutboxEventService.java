
package com.tomatolive.dispatch.service;

import com.tomatolive.dispatch.entity.OutboxEvent;
import com.tomatolive.dispatch.repository.OutboxEventRepository;
import com.tomatolive.order.entity.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

@Service
public class OutboxEventService {

    private final OutboxEventRepository outboxEventRepository;

    public OutboxEventService(
            OutboxEventRepository outboxEventRepository
    ) {
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public void createOrderReadyEvent(Order order) {

        Map<String, Object> payload = Map.of(
                "orderId", order.getId(),
                "restaurantUserId", order.getRestaurantUserId()
        );

        OutboxEvent event = new OutboxEvent(
                "ORDER",
                order.getId(),
                "ORDER_READY",
                payload
        );

        outboxEventRepository.save(event);
    }
}

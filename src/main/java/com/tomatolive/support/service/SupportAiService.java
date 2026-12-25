package com.tomatolive.support.service;

import com.tomatolive.order.entity.Order;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.support.dto.SupportAskResponse;
import com.tomatolive.tracking.dto.OrderTrackingEvent;
import com.tomatolive.tracking.service.TrackingService;
import com.tomatolive.user.entity.Role;
import org.springframework.stereotype.Service;

@Service
public class SupportAiService {

    private final OrderService orderService;
    private final TrackingService trackingService;
    private final SupportDelayClassifier delayClassifier;
    private final SupportAiClient aiClient;

    public SupportAiService(
            OrderService orderService,
            TrackingService trackingService,
            SupportDelayClassifier delayClassifier,
            SupportAiClient aiClient
    ) {
        this.orderService = orderService;
        this.trackingService = trackingService;
        this.delayClassifier = delayClassifier;
        this.aiClient = aiClient;
    }

    public SupportAskResponse ask(
            Long orderId,
            String question,
            Long requesterUserId,
            Role requesterRole
    ) {
        // These are the support assistant's data tools. Both services enforce
        // order ownership before any order or tracking facts reach the model.
        Order order = orderService.getOrderById(orderId, requesterUserId, requesterRole);
        OrderTrackingEvent tracking =
                trackingService.getSnapshot(orderId, requesterUserId, requesterRole);

        SupportDelayReason delayReason = delayClassifier.classify(order, tracking);
        SupportOrderContext context = new SupportOrderContext(
                order.getId(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getTotal(),
                order.getCreatedAt(),
                order.getUpdatedAt(),
                tracking.riderId(),
                tracking.riderLat(),
                tracking.riderLng(),
                tracking.riderOnline(),
                tracking.distanceKm(),
                tracking.etaMinutes(),
                delayReason
        );

        String answer = aiClient.generateAnswer(question, context);
        return new SupportAskResponse(
                order.getId(),
                answer,
                delayReason,
                order.getStatus(),
                order.getPaymentStatus(),
                tracking.etaMinutes(),
                tracking.riderOnline(),
                tracking.updatedAt()
        );
    }
}

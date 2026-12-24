package com.tomatolive.tracking.service;

import com.tomatolive.tracking.event.OrderTrackingChangedEvent;
import com.tomatolive.tracking.event.RiderLocationUpdatedEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class TrackingEventListener {

    private final TrackingService trackingService;

    public TrackingEventListener(TrackingService trackingService) {
        this.trackingService = trackingService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderTrackingChanged(OrderTrackingChangedEvent event) {
        trackingService.publishOrderUpdate(event.orderId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        trackingService.publishRiderLocationUpdate(
                event.riderId(),
                event.lat(),
                event.lng(),
                event.updatedAt()
        );
    }
}


package com.tomatolive.rider.service;

import com.tomatolive.tracking.event.RiderLocationUpdatedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class RiderLocationCacheListener {

    private static final Logger log =
            LoggerFactory.getLogger(RiderLocationCacheListener.class);

    private final RiderLocationStore locationStore;

    public RiderLocationCacheListener(RiderLocationStore locationStore) {
        this.locationStore = locationStore;
    }

    @TransactionalEventListener(
            phase = TransactionPhase.AFTER_COMMIT
    )
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        try {
            locationStore.saveLocation(
                    event.riderId(),
                    event.lat(),
                    event.lng(),
                    event.updatedAt()
            );
        } catch (RuntimeException exception) {
            // PostgreSQL is already committed. Do not make the client
            // believe the database transaction was rolled back.
            log.error(
                    "Failed to update Redis location cache for rider {}",
                    event.riderId(),
                    exception
            );
        }
    }
}

package com.tomatolive.tracking.event;

import java.time.Instant;

public record RiderLocationUpdatedEvent(
        Long riderId,
        double lat,
        double lng,
        Instant updatedAt
) {
}

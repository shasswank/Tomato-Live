package com.tomatolive.tracking.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.order.entity.OrderStatus;

import java.time.Instant;

public record OrderTrackingEvent(
        @JsonProperty("order_id") Long orderId,
        OrderStatus status,
        @JsonProperty("rider_id") Long riderId,
        @JsonProperty("rider_lat") Double riderLat,
        @JsonProperty("rider_lng") Double riderLng,
        @JsonProperty("rider_online") Boolean riderOnline,
        @JsonProperty("distance_km") Double distanceKm,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        @JsonProperty("updated_at") Instant updatedAt
) {
}

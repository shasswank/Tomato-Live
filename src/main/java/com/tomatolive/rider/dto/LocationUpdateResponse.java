package com.tomatolive.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

public record LocationUpdateResponse(
        @JsonProperty("rider_id") Long riderId,
        double lat,
        double lng,
        boolean online,
        @JsonProperty("updated_at") Instant updatedAt
) {
}

package com.tomatolive.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

public record RiderHeartbeatResponse(
        @JsonProperty("rider_id") Long riderId,
        boolean online,
        @JsonProperty("heartbeat_at") Instant heartbeatAt
) {
}

package com.tomatolive.restaurant.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.restaurant.entity.RestaurantLocation;

import java.time.Instant;

public record RestaurantLocationResponse(
        @JsonProperty("restaurant_user_id") Long restaurantUserId,
        double lat,
        double lng,
        @JsonProperty("updated_at") Instant updatedAt
) {

    public static RestaurantLocationResponse from(RestaurantLocation location) {
        return new RestaurantLocationResponse(
                location.getUserId(),
                location.getLatitude(),
                location.getLongitude(),
                location.getUpdatedAt()
        );
    }
}

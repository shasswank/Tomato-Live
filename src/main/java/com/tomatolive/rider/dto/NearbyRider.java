package com.tomatolive.rider.dto;

public record NearbyRider(
        Long riderId,
        double distanceKm,
        double lat,
        double lng
) {
}

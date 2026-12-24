package com.tomatolive.tracking.service;

import org.springframework.stereotype.Component;

@Component
public class EtaCalculator {

    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final double AVERAGE_CITY_SPEED_KMH = 25.0;

    public double distanceKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);

        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        double km = EARTH_RADIUS_KM * c;
        return Math.round(km * 100.0) / 100.0;
    }

    public int estimateMinutes(double distanceKm) {
        if (distanceKm < 0 || !Double.isFinite(distanceKm)) {
            throw new IllegalArgumentException("distanceKm must be a non-negative finite number");
        }
        double minutes = (distanceKm / AVERAGE_CITY_SPEED_KMH) * 60.0;
        return Math.max(1, (int) Math.ceil(minutes));
    }
}

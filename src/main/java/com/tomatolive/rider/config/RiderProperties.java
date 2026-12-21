package com.tomatolive.rider.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.rider")
public record RiderProperties(
        long offlineTimeoutSeconds,
        double defaultSearchRadiusKm
) {

    public RiderProperties {
        if (offlineTimeoutSeconds <= 0) {
            offlineTimeoutSeconds = 60;
        }
        if (defaultSearchRadiusKm <= 0) {
            defaultSearchRadiusKm = 5.0;
        }
    }
}

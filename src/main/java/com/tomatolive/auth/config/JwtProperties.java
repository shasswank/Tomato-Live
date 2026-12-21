package com.tomatolive.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.jwt")
public record JwtProperties(
        String secret,
        long expirationSeconds
) {

    public JwtProperties {
        if (expirationSeconds <= 0) {
            expirationSeconds = 86400;
        }
    }
}

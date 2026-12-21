package com.tomatolive.auth.service;

import com.tomatolive.auth.config.JwtProperties;
import com.tomatolive.auth.config.SecurityConfig;
import com.tomatolive.user.entity.Role;
import com.tomatolive.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;

import static org.junit.jupiter.api.Assertions.*;

class JwtServiceTest {

    @Test
    void generateToken_producesVerifiableHs256JwtWithExpectedClaims() {
        SecurityConfig config = new SecurityConfig();
        JwtProperties properties = new JwtProperties("test-secret-key-at-least-32-bytes-long-1234", 3600);
        SecretKey secretKey = config.jwtSecretKey(properties);
        JwtEncoder encoder = config.jwtEncoder(secretKey);
        JwtDecoder decoder = config.jwtDecoder(secretKey);
        JwtService jwtService = new JwtService(encoder, properties);

        User user = new User("Anshul", "anshul@example.com", "hashed", Role.RIDER);
        ReflectionTestUtils.setField(user, "id", 42L);

        String token = jwtService.generateToken(user);
        Jwt decoded = decoder.decode(token);

        assertEquals("42", decoded.getSubject());
        assertEquals("anshul@example.com", decoded.getClaimAsString("email"));
        assertEquals("RIDER", decoded.getClaimAsString("role"));
        assertEquals("tomato-live", decoded.getClaimAsString("iss"));
        assertNotNull(decoded.getExpiresAt());
        assertTrue(decoded.getExpiresAt().isAfter(decoded.getIssuedAt()));
    }

    @Test
    void jwtSecretKey_rejectsShortSecret() {
        SecurityConfig config = new SecurityConfig();
        JwtProperties properties = new JwtProperties("too-short", 3600);

        assertThrows(IllegalStateException.class, () -> config.jwtSecretKey(properties));
    }
}

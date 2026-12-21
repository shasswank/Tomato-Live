package com.tomatolive.auth.dto;

import com.tomatolive.user.entity.Role;

public record AuthResponse(
        String token,
        String tokenType,
        Long userId,
        String email,
        Role role,
        long expiresInSeconds
) {

    public static AuthResponse bearer(String token, Long userId, String email, Role role, long expiresInSeconds) {
        return new AuthResponse(token, "Bearer", userId, email, role, expiresInSeconds);
    }
}

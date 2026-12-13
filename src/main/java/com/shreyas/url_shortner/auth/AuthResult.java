package com.shreyas.url_shortner.auth;

import java.time.Instant;

import com.shreyas.url_shortner.auth.web.dto.AuthResponse;

public record AuthResult(
        AuthResponse response,
        String refreshToken,
        Instant refreshTokenExpiresAt) {
}

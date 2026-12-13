package com.shreyas.url_shortner.auth.token;

import java.time.Instant;

import com.shreyas.url_shortner.auth.user.Role;

public record AccessTokenClaims(
        Long userId,
        Role role,
        String tokenId,
        Instant issuedAt,
        Instant expiresAt) {
}

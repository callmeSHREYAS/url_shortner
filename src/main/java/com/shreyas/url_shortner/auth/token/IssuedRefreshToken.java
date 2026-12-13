package com.shreyas.url_shortner.auth.token;

import java.time.Instant;

import com.shreyas.url_shortner.auth.user.User;

public record IssuedRefreshToken(
        String token,
        User user,
        String familyId,
        Instant expiresAt) {
}

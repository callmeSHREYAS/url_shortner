package com.shreyas.url_shortner.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.user.User;

class JwtServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");
    private static final String SECRET = "a-secret-that-is-at-least-32-bytes-long";

    @Test
    void createsAndValidatesAccessTokenWithRequiredClaims() {
        JwtService jwtService = jwtService(SECRET, "url-shortener", "url-shortener-api", NOW);

        AccessTokenClaims claims = jwtService.validateAccessToken(jwtService.createAccessToken(user()));

        assertEquals(42L, claims.userId());
        assertEquals(Role.USER, claims.role());
        assertTrue(claims.tokenId() != null && !claims.tokenId().isBlank());
        assertEquals(NOW, claims.issuedAt());
        assertEquals(NOW.plus(Duration.ofMinutes(15)), claims.expiresAt());
    }

    @Test
    void rejectsExpiredAccessToken() {
        String token = jwtService(SECRET, "url-shortener", "url-shortener-api", NOW)
                .createAccessToken(user());
        JwtService afterExpiry = jwtService(
                SECRET,
                "url-shortener",
                "url-shortener-api",
                NOW.plus(Duration.ofMinutes(15)));

        assertThrows(ExpiredAccessTokenException.class, () -> afterExpiry.validateAccessToken(token));
    }

    @Test
    void rejectsTamperedPayload() {
        JwtService jwtService = jwtService(SECRET, "url-shortener", "url-shortener-api", NOW);
        String[] parts = jwtService.createAccessToken(user()).split("\\.");
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        String tamperedPayload = payload.replace("\"role\":\"USER\"", "\"role\":\"ADMIN\"");
        String tamperedPart = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(tamperedPayload.getBytes(StandardCharsets.UTF_8));

        assertThrows(
                InvalidAccessTokenException.class,
                () -> jwtService.validateAccessToken(parts[0] + "." + tamperedPart + "." + parts[2]));
    }

    @Test
    void rejectsTokenSignedWithAnotherSecret() {
        String token = jwtService(SECRET, "url-shortener", "url-shortener-api", NOW)
                .createAccessToken(user());

        assertThrows(
                InvalidAccessTokenException.class,
                () -> jwtService("another-secret-that-is-long-enough-for-hs256", "url-shortener",
                        "url-shortener-api", NOW).validateAccessToken(token));
    }

    @Test
    void rejectsWrongIssuer() {
        String token = jwtService(SECRET, "unexpected-issuer", "url-shortener-api", NOW)
                .createAccessToken(user());

        assertThrows(
                InvalidAccessTokenException.class,
                () -> jwtService(SECRET, "url-shortener", "url-shortener-api", NOW)
                        .validateAccessToken(token));
    }

    @Test
    void rejectsWrongAudience() {
        String token = jwtService(SECRET, "url-shortener", "unexpected-audience", NOW)
                .createAccessToken(user());

        assertThrows(
                InvalidAccessTokenException.class,
                () -> jwtService(SECRET, "url-shortener", "url-shortener-api", NOW)
                        .validateAccessToken(token));
    }

    @Test
    void rejectsUnsecuredAlgNoneToken() throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer("url-shortener")
                .audience("url-shortener-api")
                .subject("42")
                .claim("role", "USER")
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(NOW))
                .expirationTime(Date.from(NOW.plus(Duration.ofMinutes(15))))
                .build();
        String unsecuredToken = new PlainJWT(claims).serialize();

        assertThrows(
                InvalidAccessTokenException.class,
                () -> jwtService(SECRET, "url-shortener", "url-shortener-api", NOW)
                        .validateAccessToken(unsecuredToken));
    }

    private JwtService jwtService(String secret, String issuer, String audience, Instant now) {
        JwtProperties properties = new JwtProperties();
        properties.setSecret(secret);
        properties.setIssuer(issuer);
        properties.setAudience(audience);
        properties.setAccessTokenTtl(Duration.ofMinutes(15));
        return new JwtService(properties, Clock.fixed(now, ZoneOffset.UTC));
    }

    private User user() {
        User user = new User();
        user.setId(42L);
        user.setRole(Role.USER);
        return user;
    }
}

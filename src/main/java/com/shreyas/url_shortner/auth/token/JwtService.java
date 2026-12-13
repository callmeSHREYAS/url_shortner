package com.shreyas.url_shortner.auth.token;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.shreyas.url_shortner.auth.user.Role;
import com.shreyas.url_shortner.auth.user.User;

@Service
public class JwtService {
    private final JwtProperties properties;
    private final Clock clock;

    public JwtService(JwtProperties properties, Clock tokenClock) {
        this.properties = properties;
        this.clock = tokenClock;
    }

    public String createAccessToken(User user) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(properties.getAccessTokenTtl());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(properties.getIssuer())
                .audience(properties.getAudience())
                .subject(user.getId().toString())
                .claim("role", user.getRole().name())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .build();

        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256).build(),
                claims);
        try {
            JWSSigner signer = new MACSigner(secretBytes());
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException exception) {
            throw new IllegalStateException("Could not sign access token", exception);
        }
    }

    public AccessTokenClaims validateAccessToken(String token) {
        if (token == null || token.isBlank()) {
            throw new InvalidAccessTokenException("Invalid access token");
        }

        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())) {
                throw new InvalidAccessTokenException("Invalid access token");
            }
            if (!jwt.verify(new MACVerifier(secretBytes()))) {
                throw new InvalidAccessTokenException("Invalid access token");
            }

            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (!properties.getIssuer().equals(claims.getIssuer())) {
                throw new InvalidAccessTokenException("Invalid access token");
            }
            List<String> audiences = claims.getAudience();
            if (audiences == null || !audiences.contains(properties.getAudience())) {
                throw new InvalidAccessTokenException("Invalid access token");
            }

            Date expiration = claims.getExpirationTime();
            if (expiration == null) {
                throw new InvalidAccessTokenException("Invalid access token");
            }
            Instant expiresAt = expiration.toInstant();
            if (!expiresAt.isAfter(clock.instant())) {
                throw new ExpiredAccessTokenException("Access token has expired");
            }

            String subject = claims.getSubject();
            String roleClaim = claims.getStringClaim("role");
            String tokenId = claims.getJWTID();
            Date issuedAt = claims.getIssueTime();
            if (subject == null || roleClaim == null || tokenId == null || issuedAt == null) {
                throw new InvalidAccessTokenException("Invalid access token");
            }

            return new AccessTokenClaims(
                    Long.valueOf(subject),
                    Role.valueOf(roleClaim),
                    tokenId,
                    issuedAt.toInstant(),
                    expiresAt);
        } catch (ExpiredAccessTokenException | InvalidAccessTokenException exception) {
            throw exception;
        } catch (ParseException | JOSEException | IllegalArgumentException exception) {
            throw new InvalidAccessTokenException("Invalid access token", exception);
        }
    }

    private byte[] secretBytes() {
        return properties.getSecret().getBytes(StandardCharsets.UTF_8);
    }
}

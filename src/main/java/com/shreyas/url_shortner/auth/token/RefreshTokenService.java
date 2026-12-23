package com.shreyas.url_shortner.auth.token;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.shreyas.url_shortner.ha.SqlReadinessService;
import com.shreyas.url_shortner.auth.user.User;

@Service
public class RefreshTokenService {
    private final RefreshTokenRepository refreshTokenRepository;
    private final OpaqueTokenGenerator opaqueTokenGenerator;
    private final TokenHasher tokenHasher;
    private final RefreshTokenProperties properties;
    private final Clock clock;
    private final SqlReadinessService sqlReadinessService;

    public RefreshTokenService(
            RefreshTokenRepository refreshTokenRepository,
            OpaqueTokenGenerator opaqueTokenGenerator,
            TokenHasher tokenHasher,
            RefreshTokenProperties properties,
            Clock tokenClock,
            SqlReadinessService sqlReadinessService) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.opaqueTokenGenerator = opaqueTokenGenerator;
        this.tokenHasher = tokenHasher;
        this.properties = properties;
        this.clock = tokenClock;
        this.sqlReadinessService = sqlReadinessService;
    }

    @Transactional
    public IssuedRefreshToken issue(User user, String userAgent, String ipAddress) {
        sqlReadinessService.requireReadyForRequest();
        return issueForFamily(user, UUID.randomUUID().toString(), userAgent, ipAddress);
    }

    @Transactional(noRollbackFor = ReusedRefreshTokenException.class)
    public IssuedRefreshToken rotate(String presentedToken, String userAgent, String ipAddress) {
        if (presentedToken == null || presentedToken.isBlank()) {
            throw new InvalidRefreshTokenException("Invalid refresh token");
        }
        sqlReadinessService.requireReadyForRequest();
        RefreshToken current = refreshTokenRepository
                .findByTokenHashForUpdate(tokenHasher.hash(presentedToken))
                .orElseThrow(() -> new InvalidRefreshTokenException("Invalid refresh token"));
        Instant now = clock.instant();

        if (current.getRevokedAt() != null) {
            revokeFamilyAt(current.getFamilyId(), now);
            throw new ReusedRefreshTokenException("Refresh token reuse detected");
        }
        if (!current.getExpiresAt().isAfter(now)) {
            throw new ExpiredRefreshTokenException("Refresh token has expired");
        }

        current.setRevokedAt(now);
        refreshTokenRepository.save(current);
        return issueForFamily(current.getUser(), current.getFamilyId(), userAgent, ipAddress);
    }

    @Transactional
    public void revoke(String presentedToken) {
        if (presentedToken == null || presentedToken.isBlank()) {
            return;
        }
        sqlReadinessService.requireReadyForRequest();
        refreshTokenRepository.findByTokenHashForUpdate(tokenHasher.hash(presentedToken))
                .ifPresent(token -> revokeFamilyAt(token.getFamilyId(), clock.instant()));
    }

    @Transactional
    public int revokeFamily(String familyId) {
        sqlReadinessService.requireReadyForRequest();
        return revokeFamilyAt(familyId, clock.instant());
    }

    @Transactional
    public int revokeAllForUser(Long userId) {
        sqlReadinessService.requireReadyForRequest();
        return refreshTokenRepository.revokeActiveByUserId(userId, clock.instant());
    }

    @Transactional
    public int purgeExpired() {
        sqlReadinessService.requireReadyForRequest();
        Instant cutoff = clock.instant().minus(properties.getExpiredRetention());
        return refreshTokenRepository.deleteExpiredBefore(cutoff);
    }

    private IssuedRefreshToken issueForFamily(
            User user,
            String familyId,
            String userAgent,
            String ipAddress) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.getTtl());
        String plainToken = opaqueTokenGenerator.generate();
        RefreshToken refreshToken = new RefreshToken(
                user,
                tokenHasher.hash(plainToken),
                familyId,
                now,
                expiresAt,
                userAgent,
                ipAddress);
        refreshTokenRepository.save(refreshToken);
        return new IssuedRefreshToken(plainToken, user, familyId, expiresAt);
    }

    private int revokeFamilyAt(String familyId, Instant revokedAt) {
        return refreshTokenRepository.revokeActiveByFamilyId(familyId, revokedAt);
    }
}

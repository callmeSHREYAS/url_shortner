package com.shreyas.url_shortner.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.shreyas.url_shortner.auth.user.User;
import com.shreyas.url_shortner.ha.SqlReadinessService;

@ExtendWith(MockitoExtension.class)
class RefreshTokenServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-13T12:00:00Z");

    @Mock
    private RefreshTokenRepository refreshTokenRepository;
    @Mock
    private SqlReadinessService sqlReadinessService;

    private TokenHasher tokenHasher;
    private RefreshTokenService refreshTokenService;

    @BeforeEach
    void setUp() {
        tokenHasher = new TokenHasher();
        RefreshTokenProperties properties = new RefreshTokenProperties();
        properties.setTtl(Duration.ofDays(7));
        properties.setExpiredRetention(Duration.ofDays(7));
        refreshTokenService = new RefreshTokenService(
                refreshTokenRepository,
                new OpaqueTokenGenerator(),
                tokenHasher,
                properties,
                Clock.fixed(NOW, ZoneOffset.UTC),
                sqlReadinessService);
        lenient().doNothing().when(sqlReadinessService).requireReadyForRequest();
    }

    @Test
    void issueStoresOnlyTheSha256Hash() {
        User user = user(11L);
        when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        IssuedRefreshToken issued = refreshTokenService.issue(user, "test-agent", "192.0.2.1");

        ArgumentCaptor<RefreshToken> storedToken = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(storedToken.capture());
        assertEquals(43, issued.token().length());
        assertNotEquals(issued.token(), storedToken.getValue().getTokenHash());
        assertEquals(tokenHasher.hash(issued.token()), storedToken.getValue().getTokenHash());
        assertEquals(user, storedToken.getValue().getUser());
        assertEquals(issued.familyId(), storedToken.getValue().getFamilyId());
        assertEquals(NOW.plus(Duration.ofDays(7)), issued.expiresAt());
    }

    @Test
    void rotateRevokesOldTokenAndKeepsNewTokenInSameFamily() {
        User user = user(12L);
        RefreshToken oldToken = storedToken(user, "old-secret", "family-1", NOW.plus(Duration.ofDays(1)), null);
        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHasher.hash("old-secret")))
                .thenReturn(Optional.of(oldToken));
        when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        IssuedRefreshToken rotated = refreshTokenService.rotate("old-secret", "new-agent", "192.0.2.2");

        assertEquals(NOW, oldToken.getRevokedAt());
        assertEquals("family-1", rotated.familyId());
        assertNotEquals("old-secret", rotated.token());
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository, times(2)).save(saved.capture());
        assertEquals("family-1", saved.getAllValues().get(1).getFamilyId());
        assertEquals(tokenHasher.hash(rotated.token()), saved.getAllValues().get(1).getTokenHash());
    }

    @Test
    void reuseOfRevokedTokenRevokesItsActiveFamilyAndFails() {
        RefreshToken oldToken = storedToken(user(13L), "replayed-secret", "family-reuse",
                NOW.plus(Duration.ofDays(1)), NOW.minusSeconds(1));
        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHasher.hash("replayed-secret")))
                .thenReturn(Optional.of(oldToken));

        assertThrows(
                ReusedRefreshTokenException.class,
                () -> refreshTokenService.rotate("replayed-secret", "test-agent", "192.0.2.3"));

        verify(refreshTokenRepository).revokeActiveByFamilyId("family-reuse", NOW);
    }

    @Test
    void expiredRefreshTokenIsRejected() {
        RefreshToken expired = storedToken(user(14L), "expired-secret", "family-expired", NOW, null);
        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHasher.hash("expired-secret")))
                .thenReturn(Optional.of(expired));

        assertThrows(
                ExpiredRefreshTokenException.class,
                () -> refreshTokenService.rotate("expired-secret", "test-agent", "192.0.2.4"));
    }

    @Test
    void logoutAllRevokesEveryActiveTokenForUser() {
        when(refreshTokenRepository.revokeActiveByUserId(15L, NOW)).thenReturn(3);

        int revoked = refreshTokenService.revokeAllForUser(15L);

        assertEquals(3, revoked);
        verify(refreshTokenRepository).revokeActiveByUserId(15L, NOW);
    }

    @Test
    void purgeExpiredKeepsSevenDayRetentionWindow() {
        when(refreshTokenRepository.deleteExpiredBefore(NOW.minus(Duration.ofDays(7)))).thenReturn(2);

        int purged = refreshTokenService.purgeExpired();

        assertEquals(2, purged);
        verify(refreshTokenRepository).deleteExpiredBefore(NOW.minus(Duration.ofDays(7)));
    }

    @Test
    void missingRefreshTokenIsRejectedDuringRotation() {
        when(refreshTokenRepository.findByTokenHashForUpdate(any()))
                .thenReturn(Optional.empty());

        assertThrows(
                InvalidRefreshTokenException.class,
                () -> refreshTokenService.rotate("unknown-secret", "test-agent", "192.0.2.5"));
    }

    @Test
    void revokeDelegatesToWholeFamily() {
        RefreshToken active = storedToken(user(16L), "logout-secret", "family-logout",
                NOW.plus(Duration.ofDays(1)), null);
        when(refreshTokenRepository.findByTokenHashForUpdate(tokenHasher.hash("logout-secret")))
                .thenReturn(Optional.of(active));
        when(refreshTokenRepository.revokeActiveByFamilyId("family-logout", NOW)).thenReturn(1);

        refreshTokenService.revoke("logout-secret");

        verify(refreshTokenRepository).revokeActiveByFamilyId(eq("family-logout"), eq(NOW));
    }

    private User user(Long id) {
        User user = new User();
        user.setId(id);
        return user;
    }

    private RefreshToken storedToken(
            User user,
            String plainToken,
            String familyId,
            Instant expiresAt,
            Instant revokedAt) {
        RefreshToken token = new RefreshToken(
                user,
                tokenHasher.hash(plainToken),
                familyId,
                NOW.minusSeconds(30),
                expiresAt,
                "test-agent",
                "192.0.2.10");
        token.setRevokedAt(revokedAt);
        return token;
    }
}

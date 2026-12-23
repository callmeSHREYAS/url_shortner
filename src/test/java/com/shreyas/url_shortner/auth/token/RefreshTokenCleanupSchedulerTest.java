package com.shreyas.url_shortner.auth.token;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.shreyas.url_shortner.ha.SqlReadinessService;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupSchedulerTest {
    @Mock
    private RefreshTokenService refreshTokenService;
    @Mock
    private SqlReadinessService sqlReadinessService;

    @Test
    void purgesExpiredRefreshTokens() {
        when(refreshTokenService.purgeExpired()).thenReturn(3);

        when(sqlReadinessService.isReady()).thenReturn(true);
        new RefreshTokenCleanupScheduler(refreshTokenService, sqlReadinessService).purgeExpiredRefreshTokens();

        verify(refreshTokenService).purgeExpired();
    }

    @Test
    void waitsForPrimarySqlReadiness() {
        when(sqlReadinessService.isReady()).thenReturn(false);

        new RefreshTokenCleanupScheduler(refreshTokenService, sqlReadinessService).purgeExpiredRefreshTokens();

        org.mockito.Mockito.verifyNoInteractions(refreshTokenService);
    }
}

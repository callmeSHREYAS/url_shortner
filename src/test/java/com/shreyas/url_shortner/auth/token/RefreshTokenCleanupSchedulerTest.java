package com.shreyas.url_shortner.auth.token;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupSchedulerTest {
    @Mock
    private RefreshTokenService refreshTokenService;

    @Test
    void purgesExpiredRefreshTokens() {
        when(refreshTokenService.purgeExpired()).thenReturn(3);

        new RefreshTokenCleanupScheduler(refreshTokenService).purgeExpiredRefreshTokens();

        verify(refreshTokenService).purgeExpired();
    }
}

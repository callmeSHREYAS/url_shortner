package com.shreyas.url_shortner.auth.token;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class RefreshTokenCleanupScheduler {
    private static final Logger logger = LoggerFactory.getLogger(RefreshTokenCleanupScheduler.class);

    private final RefreshTokenService refreshTokenService;

    public RefreshTokenCleanupScheduler(RefreshTokenService refreshTokenService) {
        this.refreshTokenService = refreshTokenService;
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "UTC")
    public void purgeExpiredRefreshTokens() {
        int deletedCount = refreshTokenService.purgeExpired();
        logger.info("Purged {} expired refresh tokens.", deletedCount);
    }
}

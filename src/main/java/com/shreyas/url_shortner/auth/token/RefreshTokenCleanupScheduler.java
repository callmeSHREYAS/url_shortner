package com.shreyas.url_shortner.auth.token;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.shreyas.url_shortner.ha.SqlReadinessService;

@Component
public class RefreshTokenCleanupScheduler {
    private static final Logger logger = LoggerFactory.getLogger(RefreshTokenCleanupScheduler.class);

    private final RefreshTokenService refreshTokenService;
    private final SqlReadinessService sqlReadinessService;

    public RefreshTokenCleanupScheduler(
            RefreshTokenService refreshTokenService,
            SqlReadinessService sqlReadinessService) {
        this.refreshTokenService = refreshTokenService;
        this.sqlReadinessService = sqlReadinessService;
    }

    @Scheduled(cron = "0 0 2 * * *", zone = "UTC")
    public void purgeExpiredRefreshTokens() {
        if (!sqlReadinessService.isReady()) {
            return;
        }
        int deletedCount = refreshTokenService.purgeExpired();
        logger.info("Purged {} expired refresh tokens.", deletedCount);
    }
}

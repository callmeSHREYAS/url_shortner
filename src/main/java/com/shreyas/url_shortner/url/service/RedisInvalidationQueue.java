package com.shreyas.url_shortner.url.service;

import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Retains successful database deletions until Redis acknowledges invalidation.
 * URL creation never uses this queue because Redis is only a rebuildable cache.
 */
@Component
public class RedisInvalidationQueue {
    private static final Logger logger = LoggerFactory.getLogger(RedisInvalidationQueue.class);
    private final ConcurrentHashMap<String, Integer> pending = new ConcurrentHashMap<>();
    private final RedisService redisService;

    public RedisInvalidationQueue(RedisService redisService) {
        this.redisService = redisService;
    }

    public void queue(String shortCode) {
        pending.put(shortCode, 1);
        retry(shortCode);
    }

    @Scheduled(fixedDelay = 5_000)
    public void retryPending() {
        pending.forEach((shortCode, attempts) -> {
            if (attempts < 20) {
                retry(shortCode);
            }
        });
    }

    private void retry(String shortCode) {
        if (Boolean.TRUE.equals(redisService.delete(shortCode))) {
            pending.remove(shortCode);
            logger.info("Redis cache invalidation completed for short code {}", shortCode);
            return;
        }

        pending.merge(shortCode, 1, Integer::sum);
        if (pending.get(shortCode) > 20) {
            logger.warn("Redis cache invalidation for short code {} has exceeded 20 attempts.", shortCode);
        }
    }

    public int pendingCount() {
        return pending.size();
    }
}

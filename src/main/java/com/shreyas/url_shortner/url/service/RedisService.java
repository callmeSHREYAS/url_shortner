package com.shreyas.url_shortner.url.service;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RedisService {
    private static final Logger logger = LoggerFactory.getLogger(RedisService.class);

    /** Sentinel value cached when a key is known not to exist upstream. */
    public static final String NOT_FOUND = "__NOT_FOUND__";

    private static final Duration NOT_FOUND_TTL = Duration.ofSeconds(30);
    private static final Duration MAX_URL_TTL = Duration.ofHours(1);
    private static final long MAX_TTL_JITTER_SECONDS = 360;

    private final RedisTemplate<String, String> redisTemplate;

    public RedisService(RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void save(String key, String value, Duration ttl) {
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Cache TTL must be positive");
        }
        try {
            redisTemplate.opsForValue().set(key, value, ttl);
        } catch (DataAccessException exception) {
            logger.warn("Redis cache write failed for key {}.", key, exception);
        }
    }

    public void save(String key, String value) {
        save(key, value, MAX_URL_TTL);
    }

    public void saveUrl(String key, String value, Instant expiresAt) {
        Duration ttl = cacheTtl(expiresAt);
        if (!ttl.isZero() && !ttl.isNegative()) {
            save(key, value, ttl);
        }
    }

    private Duration cacheTtl(Instant expiresAt) {
        long jitterSeconds = ThreadLocalRandom.current().nextLong(0, MAX_TTL_JITTER_SECONDS);
        Duration ttl = MAX_URL_TTL.plusSeconds(jitterSeconds);

        if (expiresAt != null) {
            Duration untilExpiry = Duration.between(Instant.now(), expiresAt);
            if (untilExpiry.isNegative() || untilExpiry.isZero()) {
                return Duration.ZERO;
            }
            if (untilExpiry.compareTo(ttl) < 0) {
                ttl = untilExpiry;
            }
        }

        return ttl;
    }

    public void cacheNotFound(String key) {
        try {
            redisTemplate.opsForValue().set(key, NOT_FOUND, NOT_FOUND_TTL);
        } catch (DataAccessException exception) {
            logger.warn("Redis negative-cache write failed for key {}.", key, exception);
        }
    }

    public boolean isNotFound(String value) {
        return NOT_FOUND.equals(value);
    }

    public String get(String key) {
        try {
            return redisTemplate.opsForValue().get(key);
        } catch (DataAccessException exception) {
            logger.warn("Redis cache read failed for key {}; treating it as a cache miss.", key, exception);
            return null;
        }
    }

    public void delete(String key) {
        try {
            redisTemplate.delete(key);
        } catch (DataAccessException exception) {
            logger.warn("Redis cache delete failed for key {}.", key, exception);
        }
    }
}
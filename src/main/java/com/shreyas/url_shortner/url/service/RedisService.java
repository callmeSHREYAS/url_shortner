package com.shreyas.url_shortner.url.service;

import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;

import com.shreyas.url_shortner.ha.RequestDeadline;

@Service
public class RedisService {
    private static final Logger logger = LoggerFactory.getLogger(RedisService.class);

    /** A negative-cache marker is only used after Redis confirms a cache miss and MySQL confirms absence. */
    public static final String NOT_FOUND = "__NOT_FOUND__";

    private static final Duration NOT_FOUND_TTL = Duration.ofSeconds(30);
    private static final Duration MAX_URL_TTL = Duration.ofHours(1);
    private static final int MAX_ATTEMPTS = 2;
    private static final long REDIS_OPERATION_TIMEOUT_MILLIS = 500;
    private static final long RETRY_WINDOW_MILLIS = 600;

    private final RedisTemplate<String, String> redisTemplate;

    public RedisService(RedisTemplate<String, String> redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public void save(String key, String value, Duration ttl) {
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Cache TTL must be positive");
        }
        try {
            executeWithRetry(() -> {
                redisTemplate.opsForValue().set(key, value, ttl);
                return true;
            }, "cache write", key);
        } catch (RedisUnavailableException exception) {
            logger.warn("Redis cache write remained unavailable for key {}; database write remains authoritative.", key);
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

    /** Applies the fixed one-hour cache TTL and caps it at the database mapping's expiry time. */
    private Duration cacheTtl(Instant expiresAt) {
        Duration ttl = MAX_URL_TTL;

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
            executeWithRetry(() -> {
                redisTemplate.opsForValue().set(key, NOT_FOUND, NOT_FOUND_TTL);
                return true;
            }, "negative-cache write", key);
        } catch (RedisUnavailableException exception) {
            logger.warn("Redis negative-cache write remained unavailable for key {}.", key);
        }
    }

    public boolean isNotFound(String value) {
        return NOT_FOUND.equals(value);
    }

    public String get(String key) {
        RedisReadResult result = getResult(key);
        return result.status() == RedisReadStatus.HIT ? result.value() : null;
    }

    /** Explicit Redis read state prevents connection failures from being reported as cache misses. */
    public RedisReadResult getResult(String key) {
        try {
            String value = executeWithRetry(() -> redisTemplate.opsForValue().get(key),
                    "cache read", key);
            if (value == null) {
                return RedisReadResult.miss();
            }
            return RedisReadResult.hit(value);
        } catch (RedisUnavailableException exception) {
            return RedisReadResult.unavailable();
        }
    }

    public boolean delete(String key) {
        try {
            executeWithRetry(() -> redisTemplate.delete(key), "cache delete", key);
            return true;
        } catch (RedisUnavailableException exception) {
            logger.warn("Redis cache invalidation remained unavailable for key {}; retry queue required.", key);
            return false;
        }
    }

    /** Runs at most two Redis attempts, each bounded by client timeouts and the remaining request budget. */
    private <T> T executeWithRetry(java.util.function.Supplier<T> operation,
                                   String operationName,
                                   String key) {
        long startedAt = System.nanoTime();
        DataAccessException lastException = null;

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long remainingMillis = RequestDeadline.remainingMillis();
            if (remainingMillis <= REDIS_OPERATION_TIMEOUT_MILLIS) {
                break;
            }
            try {
                T result = operation.get();
                if (attempt > 1) {
                    logger.info("Redis {} recovered for key {} on attempt {}.", operationName, key, attempt);
                }
                return result;
            } catch (DataAccessException exception) {
                lastException = exception;
                logger.warn("Redis {} failed for key {} (attempt {}).",
                        operationName, key, attempt);
            }

            long elapsedMillis = (System.nanoTime() - startedAt) / 1_000_000;
            if (attempt == MAX_ATTEMPTS
                    || elapsedMillis >= RETRY_WINDOW_MILLIS
                    || RequestDeadline.remainingMillis() <= REDIS_OPERATION_TIMEOUT_MILLIS + 25) {
                break;
            }

            long delayMillis = Math.min(25L * attempt, RETRY_WINDOW_MILLIS - elapsedMillis);
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException interruptedException) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        throw new RedisUnavailableException("Redis " + operationName + " unavailable for key " + key,
                lastException);
    }

    public enum RedisReadStatus {
        HIT,
        MISS,
        UNAVAILABLE
    }

    public record RedisReadResult(RedisReadStatus status, String value) {
        public static RedisReadResult hit(String value) {
            return new RedisReadResult(RedisReadStatus.HIT, value);
        }

        public static RedisReadResult miss() {
            return new RedisReadResult(RedisReadStatus.MISS, null);
        }

        public static RedisReadResult unavailable() {
            return new RedisReadResult(RedisReadStatus.UNAVAILABLE, null);
        }
    }

    public static class RedisUnavailableException extends RuntimeException {
        public RedisUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
package com.shreyas.url_shortner.url.service;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

/** Protects MySQL when Redis outages would otherwise turn cache misses into a request spike. */
@Component
public class RedisFallbackGuard {
    private static final int DATABASE_FALLBACK_CONCURRENT_LIMIT = 10;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 5;

    private final Semaphore databaseFallbackPermits =
            new Semaphore(DATABASE_FALLBACK_CONCURRENT_LIMIT, true);
    private final AtomicInteger redisFailureCount = new AtomicInteger();
    private volatile long failureWindowStartedAt = System.nanoTime();

    public boolean tryAcquireDatabasePermit() {
        return databaseFallbackPermits.tryAcquire();
    }

    public void releaseDatabasePermit() {
        databaseFallbackPermits.release();
    }

    public void recordRedisFailure() {
        long now = System.nanoTime();
        long elapsedMillis = (now - failureWindowStartedAt) / 1_000_000;
        if (elapsedMillis >= 10_000) {
            failureWindowStartedAt = now;
            redisFailureCount.set(0);
        }
        redisFailureCount.incrementAndGet();
    }

    public void recordRedisSuccess() {
        redisFailureCount.set(0);
    }

    /** A true circuit state is visible for logs and future health reporting. */
    public boolean isCircuitOpen() {
        long elapsedMillis = (System.nanoTime() - failureWindowStartedAt) / 1_000_000;
        if (elapsedMillis >= 10_000) {
            redisFailureCount.set(0);
            failureWindowStartedAt = System.nanoTime();
            return false;
        }
        return redisFailureCount.get() >= CIRCUIT_FAILURE_THRESHOLD;
    }
}

package com.shreyas.url_shortner.ha;

import java.time.Duration;

public final class RequestDeadline {
    public static final Duration REQUEST_BUDGET = Duration.ofSeconds(3);
    private static final ThreadLocal<Long> DEADLINE_NANOS = new ThreadLocal<>();

    private RequestDeadline() {
    }

    public static Scope start(long startedAtNanos) {
        Long previous = DEADLINE_NANOS.get();
        DEADLINE_NANOS.set(startedAtNanos + REQUEST_BUDGET.toNanos());
        return () -> {
            if (previous == null) {
                DEADLINE_NANOS.remove();
            } else {
                DEADLINE_NANOS.set(previous);
            }
        };
    }

    public static Duration remaining() {
        Long deadline = DEADLINE_NANOS.get();
        if (deadline == null) {
            return REQUEST_BUDGET;
        }
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    public static long remainingMillis() {
        return remaining().toMillis();
    }

    public static boolean isExpired() {
        return !remaining().isPositive();
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}

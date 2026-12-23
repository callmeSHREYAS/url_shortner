package com.shreyas.url_shortner.url.service;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import com.shreyas.url_shortner.ha.RequestDeadline;

@ExtendWith(MockitoExtension.class)
class RedisServiceTest {
    @Mock
    private RedisTemplate<String, String> redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    private RedisService redisService;

    @BeforeEach
    void setUp() {
        redisService = new RedisService(redisTemplate);
    }

    @Test
    void usesFixedOneHourTtlWhenLinkDoesNotExpire() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        redisService.saveUrl("code", "https://example.com", null);

        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(valueOperations).set(org.mockito.ArgumentMatchers.eq("code"),
                org.mockito.ArgumentMatchers.eq("https://example.com"),
                ttl.capture());
        assertTrue(ttl.getValue().equals(Duration.ofHours(1)));
    }

    @Test
    void capsCacheTtlAtTheTimeUntilExpiryWhenItIsLessThanOneHour() {
        Instant expiresAt = Instant.now().plus(Duration.ofMinutes(5));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        redisService.saveUrl("code", "https://example.com", expiresAt);

        ArgumentCaptor<Duration> ttl = ArgumentCaptor.forClass(Duration.class);
        verify(valueOperations).set(org.mockito.ArgumentMatchers.eq("code"),
                org.mockito.ArgumentMatchers.eq("https://example.com"),
                ttl.capture());
        assertTrue(ttl.getValue().compareTo(Duration.ofMinutes(5)) <= 0);
        assertTrue(ttl.getValue().compareTo(Duration.ofMinutes(4)) > 0);
    }

    @Test
    void doesNotCacheAnAlreadyExpiredLink() {
        redisService.saveUrl("code", "https://example.com", Instant.now().minusSeconds(1));

        verifyNoInteractions(valueOperations);
    }

    @Test
    void distinguishesRedisReadFailureFromCacheMiss() {
        when(redisTemplate.opsForValue()).thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        assertNull(redisService.get("code"));
        assertTrue(redisService.getResult("code").status()
                == RedisService.RedisReadStatus.UNAVAILABLE);
    }

    @Test
    void doesNotStartRedisWorkAfterTheRequestDeadline() {
        try (RequestDeadline.Scope ignored = RequestDeadline.start(
                System.nanoTime() - RequestDeadline.REQUEST_BUDGET.toNanos() - 1)) {
            assertTrue(redisService.getResult("code").status()
                    == RedisService.RedisReadStatus.UNAVAILABLE);
        }

        verifyNoInteractions(redisTemplate);
    }

    @Test
    void ignoresRedisWriteFailure() {
        when(redisTemplate.opsForValue()).thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        redisService.save("code", "https://example.com", Duration.ofMinutes(1));

        verifyNoInteractions(valueOperations);
    }

    @Test
    void ignoresRedisDeleteFailure() {
        when(redisTemplate.delete("code")).thenThrow(new DataAccessResourceFailureException("Redis unavailable"));

        redisService.delete("code");
    }
}

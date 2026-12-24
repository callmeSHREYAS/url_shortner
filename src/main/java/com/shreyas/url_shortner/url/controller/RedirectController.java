package com.shreyas.url_shortner.url.controller;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

import com.shreyas.url_shortner.url.Url;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.service.RedisFallbackGuard;
import com.shreyas.url_shortner.url.service.RedisService;
import com.shreyas.url_shortner.url.service.UrlResolutionCache;

@RestController
public class RedirectController {
    private static final Logger logger = LoggerFactory.getLogger(RedirectController.class);

    private final UrlRepository urlRepository;
    private final RedisService redisService;
    private final UrlResolutionCache urlResolutionCache;
    private final RedisFallbackGuard redisFallbackGuard;

    public RedirectController(
            UrlRepository urlRepository,
            RedisService redisService,
            UrlResolutionCache urlResolutionCache,
            RedisFallbackGuard redisFallbackGuard) {
        this.urlRepository = urlRepository;
        this.redisService = redisService;
        this.urlResolutionCache = urlResolutionCache;
        this.redisFallbackGuard = redisFallbackGuard;
    }

    // GET: Redirect short code to original target URL
    @GetMapping("/{shortCode:[A-Za-z0-9]+}")
    public RedirectView redirect(@PathVariable String shortCode) {
        // The local cache is only a short-lived successful-value optimization.
        String localUrl = urlResolutionCache.getIfPresent(shortCode);
        if (localUrl != null) {
            return new RedirectView(localUrl);
        }

        RedisService.RedisReadResult redisResult = redisService.getResult(shortCode);
        if (redisResult.status() == RedisService.RedisReadStatus.HIT) {
            String url = redisResult.value();
            if (redisService.isNotFound(url)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found");
            }
            urlResolutionCache.putSuccessful(shortCode, url);
            redisFallbackGuard.recordRedisSuccess();
            return new RedirectView(url);
        }

        if (redisResult.status() == RedisService.RedisReadStatus.UNAVAILABLE) {
            redisFallbackGuard.recordRedisFailure();
        }

        // Redis miss or unavailable both require a database check for authoritative redirect data.
        Url url = loadFromDatabase(shortCode);
        if (url == null) {
            if (redisResult.status() == RedisService.RedisReadStatus.MISS) {
                redisService.cacheNotFound(shortCode);
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found error 1");
        }

        urlResolutionCache.putSuccessful(shortCode, url.getUrl());
        if (redisResult.status() != RedisService.RedisReadStatus.HIT) {
            redisService.saveUrl(shortCode, url.getUrl(), url.getExpiresAt());
        }
        return new RedirectView(url.getUrl());
    }

    /**
     * Uses one permit from a fixed database-fallback pool and two bounded attempts.
     * This prevents a Redis outage from creating an uncontrolled MySQL request spike.
     */
    private Url loadFromDatabase(String shortCode) {
        if (!redisFallbackGuard.tryAcquireDatabasePermit()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Database fallback capacity is temporarily unavailable");
        }

        try {
            for (int attempt = 1; attempt <= 2; attempt++) {
                try {
                    CompletableFuture<Url> lookup = CompletableFuture.supplyAsync(() ->
                            urlRepository.findByShortCodeAndDeletedAtIsNull(shortCode).orElse(null));
                    Url url = lookup.get(2, TimeUnit.SECONDS);
                    Instant now = Instant.now();
                    if (url == null || (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(now))) {
                        return null;
                    }
                    return url;
                } catch (TimeoutException exception) {
                    logger.warn("Database fallback lookup timed out for short code {} (attempt {})",
                            shortCode, attempt);
                } catch (ExecutionException exception) {
                    if (exception.getCause() instanceof DataAccessException dataAccessException) {
                        logger.warn("Database fallback lookup failed for short code {} (attempt {})",
                                shortCode, attempt, dataAccessException);
                    } else {
                        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                                "Database lookup failed");
                    }
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                            "Database lookup interrupted");
                }

                if (attempt == 1) {
                    try {
                        Thread.sleep(1_000);
                    } catch (InterruptedException interruptedException) {
                        Thread.currentThread().interrupt();
                        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                                "Database lookup interrupted");
                    }
                }
            }
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Database lookup unavailable");
        } finally {
            redisFallbackGuard.releaseDatabasePermit();
        }
    }
}
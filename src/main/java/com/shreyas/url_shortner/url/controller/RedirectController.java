package com.shreyas.url_shortner.url.controller;

import java.time.Instant;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.shreyas.url_shortner.ha.RequestDeadline;
import com.shreyas.url_shortner.ha.SqlReadinessService;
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
    private final SqlReadinessService sqlReadinessService;

    public RedirectController(
            UrlRepository urlRepository,
            RedisService redisService,
            UrlResolutionCache urlResolutionCache,
            RedisFallbackGuard redisFallbackGuard,
            SqlReadinessService sqlReadinessService) {
        this.urlRepository = urlRepository;
        this.redisService = redisService;
        this.urlResolutionCache = urlResolutionCache;
        this.redisFallbackGuard = redisFallbackGuard;
        this.sqlReadinessService = sqlReadinessService;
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
        if (RequestDeadline.isExpired()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Request deadline exceeded during database lookup");
        }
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

    /** Keeps fallback work synchronous so its permit is held until the bounded query finishes. */
    private Url loadFromDatabase(String shortCode) {
        sqlReadinessService.requireReadyForRequest();
        if (!redisFallbackGuard.tryAcquireDatabasePermit()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Database fallback capacity is temporarily unavailable");
        }

        try {
            Url url = urlRepository.findByShortCodeAndDeletedAtIsNull(shortCode).orElse(null);
            Instant now = Instant.now();
            if (url == null || (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(now))) {
                return null;
            }
            return url;
        } catch (DataAccessException exception) {
            logger.warn("Database fallback lookup failed for short code {}", shortCode, exception);
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Database lookup unavailable", exception);
        } finally {
            redisFallbackGuard.releaseDatabasePermit();
        }
    }
}
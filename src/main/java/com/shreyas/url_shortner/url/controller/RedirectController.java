package com.shreyas.url_shortner.url.controller;

import java.time.Instant;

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
import com.shreyas.url_shortner.url.service.RedisService;
import com.shreyas.url_shortner.url.service.UrlResolutionCache;

@RestController
public class RedirectController {
    private static final Logger logger = LoggerFactory.getLogger(RedirectController.class);

    private final UrlRepository urlRepository;
    private final RedisService redisService;
    private final UrlResolutionCache urlResolutionCache;

    public RedirectController(
            UrlRepository urlRepository,
            RedisService redisService,
            UrlResolutionCache urlResolutionCache) {
        this.urlRepository = urlRepository;
        this.redisService = redisService;
        this.urlResolutionCache = urlResolutionCache;
    }

    // GET: Redirect short code to original target URL
    @GetMapping("/{shortCode:[A-Za-z0-9]+}")
    @Transactional(readOnly = true)
    public RedirectView redirect(@PathVariable String shortCode) {
        String cachedUrl = urlResolutionCache.getOrLoad(shortCode, this::loadFromRedisOrDatabase);
        if (redisService.isNotFound(cachedUrl)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found error 1");
        }

        return new RedirectView(cachedUrl);
    }

    private String loadFromRedisOrDatabase(String shortCode) {
        String cachedUrl = redisService.get(shortCode);
        if (cachedUrl != null) {
            logger.debug("Redis cache hit for short code {}", shortCode);
            return cachedUrl;
        }

        logger.debug("Cache miss for short code {}", shortCode);

        Url url = urlRepository.findByShortCodeAndDeletedAtIsNull(shortCode).orElse(null);
        Instant now = Instant.now();
        if (url == null || (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(now))) {
            redisService.cacheNotFound(shortCode);
            return RedisService.NOT_FOUND;
        }

        redisService.saveUrl(shortCode, url.getUrl(), url.getExpiresAt());
        logger.debug("Cached URL for short code {}", shortCode);
        return url.getUrl();
    }
}
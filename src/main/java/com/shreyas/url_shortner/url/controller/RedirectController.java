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

@RestController
public class RedirectController {
    private static final Logger logger = LoggerFactory.getLogger(RedirectController.class);

    private final UrlRepository urlRepository;
    private final RedisService redisService;

    public RedirectController(UrlRepository urlRepository, RedisService redisService) {
        this.urlRepository = urlRepository;
        this.redisService = redisService;
    }

    // GET: Redirect short code to original target URL
    @GetMapping("/{shortCode:[A-Za-z0-9]+}")
    @Transactional(readOnly = true)
    public RedirectView redirect(@PathVariable String shortCode) {

        // 1. Check Redis
        String cachedUrl = redisService.get(shortCode);

        if (cachedUrl != null) {
            // Cached miss -> short code is known to not exist; skip the DB query.
            if (redisService.isNotFound(cachedUrl)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found error 1");
            }

            logger.debug("Cache hit for short code {}", shortCode);
            return new RedirectView(cachedUrl);
        }

        logger.debug("Cache miss for short code {}", shortCode);

        // 2. Cache miss -> Query MySQL; inactive or expired links behave like missing links.
        Url url = urlRepository.findByShortCodeAndActiveTrue(shortCode).orElse(null);
        Instant now = Instant.now();
        if (url == null || (url.getExpiresAt() != null && !url.getExpiresAt().isAfter(now))) {
            redisService.cacheNotFound(shortCode);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found error 2");
        }

        // Cache no longer than the URL's expiry time.
        redisService.saveUrl(shortCode, url.getUrl(), url.getExpiresAt());

        logger.debug("Cached URL for short code {}", shortCode);

        // 4. Redirect
        return new RedirectView(url.getUrl());
    }
}
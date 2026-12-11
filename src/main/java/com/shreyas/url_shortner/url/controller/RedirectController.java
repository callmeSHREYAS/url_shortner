package com.shreyas.url_shortner.url.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.view.RedirectView;
import org.springframework.transaction.annotation.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.shreyas.url_shortner.url.Url;
import com.shreyas.url_shortner.url.UrlRepository;
import com.shreyas.url_shortner.url.service.RedisService;

@RestController
public class RedirectController {
    private static final Logger logger = LoggerFactory.getLogger(RedirectController.class);

    @Autowired
    private RedisService redisService;

    private final UrlRepository urlRepository;

    public RedirectController(UrlRepository urlRepository) {
        this.urlRepository = urlRepository;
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

        // 2. Cache miss -> Query MySQL; on a miss, cache the sentinel for a short TTL.
        Url url = urlRepository.findByShortCode(shortCode).orElse(null);
        if (url == null) {
            redisService.cacheNotFound(shortCode);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Short URL not found error 2");
        }

        // 3. Save into Redis
        redisService.save(shortCode, url.getUrl());

        logger.debug("Cached URL for short code {}", shortCode);

        // 4. Redirect
        return new RedirectView(url.getUrl());
    }
}
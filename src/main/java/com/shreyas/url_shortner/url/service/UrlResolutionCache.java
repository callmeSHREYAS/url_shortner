package com.shreyas.url_shortner.url.service;

import java.time.Duration;
import java.util.function.Function;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

@Service
public class UrlResolutionCache {
    private static final long MAXIMUM_SIZE = 10_000;
    private final Cache<String, String> cache;
    private final boolean enabled;

    /** Short-lived local cache that is never used as the authority for URL data. */
    public UrlResolutionCache(@Value("${cache.local.enabled:true}") boolean enabled) {
        this.enabled = enabled;
        this.cache = Caffeine.newBuilder()
                .maximumSize(MAXIMUM_SIZE)
                .expireAfterWrite(Duration.ofSeconds(15))
                .build();
    }

    /** Test-friendly constructor keeps the local cache enabled. */
    public UrlResolutionCache() {
        this(true);
    }

    public String getIfPresent(String shortCode) {
        return enabled ? cache.getIfPresent(shortCode) : null;
    }

    public void putSuccessful(String shortCode, String url) {
        if (enabled) {
            cache.put(shortCode, url);
        }
    }

    public String getOrLoad(String shortCode, Function<? super String, ? extends String> loader) {
        return cache.get(shortCode, loader);
    }

    public void invalidate(String shortCode) {
        cache.invalidate(shortCode);
    }
}

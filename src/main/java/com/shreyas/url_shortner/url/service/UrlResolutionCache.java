package com.shreyas.url_shortner.url.service;

import java.time.Duration;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

@Service
public class UrlResolutionCache {
    private static final long MAXIMUM_SIZE = 10_000;
    private static final Duration TTL = Duration.ofSeconds(15);

    private final Cache<String, String> cache = Caffeine.newBuilder()
            .maximumSize(MAXIMUM_SIZE)
            .expireAfterWrite(TTL)
            .build();

    public String getOrLoad(String shortCode, Function<? super String, ? extends String> loader) {
        return cache.get(shortCode, loader);
    }

    public void invalidate(String shortCode) {
        cache.invalidate(shortCode);
    }
}

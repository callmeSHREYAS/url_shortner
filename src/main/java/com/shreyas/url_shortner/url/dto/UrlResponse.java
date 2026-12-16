package com.shreyas.url_shortner.url.dto;

import java.time.Instant;

/** Public URL representation. Persistence-only fields stay inside the entity. */
public record UrlResponse(
        Long id,
        String name,
        String url,
        String shortCode,
        Instant createdAt,
        Instant expiresAt,
        Instant deletedAt) {
}

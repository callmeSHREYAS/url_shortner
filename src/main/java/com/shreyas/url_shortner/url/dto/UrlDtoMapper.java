package com.shreyas.url_shortner.url.dto;

import org.springframework.stereotype.Component;

import com.shreyas.url_shortner.url.Url;

/** Converts internal JPA entities into stable API DTOs. */
@Component
public class UrlDtoMapper {

    public UrlResponse toResponse(Url url) {
        return new UrlResponse(
                url.getId(),
                url.getName(),
                url.getUrl(),
                url.getShortCode(),
                url.getCreatedAt(),
                url.getExpiresAt(),
                url.getDeletedAt());
    }
}

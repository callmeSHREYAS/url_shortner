package com.shreyas.url_shortner.url.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// Request DTO: clients can provide only the fields needed to create a URL.
public class CreateUrlRequest {
    @NotBlank(message = "Name is required")
    private String name;

    @NotBlank(message = "URL is required")
    @Size(max = 2048, message = "URL must be 2048 characters or fewer")
    @Pattern(
        regexp = "(?i)^https?://[^\\s]+$",
        message = "URL must be a valid http or https URL"
    )
    private String url;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }
}
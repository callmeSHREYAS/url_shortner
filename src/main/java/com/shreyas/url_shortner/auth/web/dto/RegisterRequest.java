package com.shreyas.url_shortner.auth.web.dto;

import com.shreyas.url_shortner.auth.web.validation.PasswordByteLength;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @NotBlank
        @Email
        @Size(max = 254)
        String email,

        @NotBlank
        @Size(max = 80)
        String displayName,

        @NotBlank
        @PasswordByteLength
        String password) {
}

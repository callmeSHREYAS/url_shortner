package com.shreyas.url_shortner.auth.web.dto;

import com.shreyas.url_shortner.auth.user.Role;

public record UserResponse(
        Long id,
        String email,
        String displayName,
        Role role) {
}

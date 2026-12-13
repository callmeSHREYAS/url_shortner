package com.shreyas.url_shortner.auth.security;

import com.shreyas.url_shortner.auth.user.Role;

// Keep only the identity and authorization data needed by request handlers.
public record AuthenticatedUser(Long userId, Role role) {
}

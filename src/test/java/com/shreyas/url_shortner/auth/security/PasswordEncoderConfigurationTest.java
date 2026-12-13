package com.shreyas.url_shortner.auth.security;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordEncoderConfigurationTest {
    @Test
    void configuredEncoderUsesBcryptAndConfiguredStrength() {
        PasswordEncoderConfiguration configuration = new PasswordEncoderConfiguration(4);
        PasswordEncoder encoder = configuration.passwordEncoder();

        String encoded = encoder.encode("a-strong-password");

        assertTrue(encoded.startsWith("$2"));
        assertTrue(encoded.startsWith("$2a$04$"));
        assertTrue(encoder.matches("a-strong-password", encoded));
    }
}

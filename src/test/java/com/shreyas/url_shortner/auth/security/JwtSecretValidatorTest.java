package com.shreyas.url_shortner.auth.security;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class JwtSecretValidatorTest {
    @Test
    void rejectsMissingSecretWithConfigurationGuidance() {
        JwtSecretValidator validator = new JwtSecretValidator("");

        IllegalStateException exception = assertThrows(
                IllegalStateException.class,
                validator::afterPropertiesSet);

        assertTrue(exception.getMessage().contains("JWT_SECRET"));
    }

    @Test
    void rejectsSecretShorterThan32Utf8Bytes() {
        JwtSecretValidator validator = new JwtSecretValidator("0123456789012345678901234567890");

        assertThrows(IllegalStateException.class, validator::afterPropertiesSet);
    }

    @Test
    void acceptsSecretWithAtLeast32Utf8Bytes() {
        JwtSecretValidator validator = new JwtSecretValidator("01234567890123456789012345678901");

        assertDoesNotThrow(validator::afterPropertiesSet);
    }
}

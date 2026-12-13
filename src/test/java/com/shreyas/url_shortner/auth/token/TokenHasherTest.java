package com.shreyas.url_shortner.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class TokenHasherTest {
    private final TokenHasher tokenHasher = new TokenHasher();

    @Test
    void hashesOpaqueTokenAsSha256Hex() {
        assertEquals(
                "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
                tokenHasher.hash("hello"));
    }

    @Test
    void rejectsMissingToken() {
        assertThrows(IllegalArgumentException.class, () -> tokenHasher.hash(" "));
    }
}

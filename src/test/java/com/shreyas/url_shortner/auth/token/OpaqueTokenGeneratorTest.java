package com.shreyas.url_shortner.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Base64;

import org.junit.jupiter.api.Test;

class OpaqueTokenGeneratorTest {
    @Test
    void generates32RandomBytesAsUnpaddedBase64Url() {
        OpaqueTokenGenerator generator = new OpaqueTokenGenerator();

        String token = generator.generate();

        assertEquals(43, token.length());
        assertFalse(token.contains("="));
        assertEquals(32, Base64.getUrlDecoder().decode(token).length);
    }
}

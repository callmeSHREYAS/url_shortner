package com.shreyas.url_shortner.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ShortCodeCodecTest {
    private static final String SECRET = "a-test-secret-that-is-at-least-32-bytes";

    @Test
    void producesDeterministicSevenCharacterCodesWithoutLeadingZeros() {
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);
        ShortCodeCodec sameKeyCodec = new ShortCodeCodec(SECRET);

        for (long id = 1; id <= 1_000; id++) {
            String code = codec.encodeId(id);
            assertEquals(7, code.length());
            assertTrue(code.matches("[1-9A-Za-z][0-9A-Za-z]{6}"));
            assertEquals(code, sameKeyCodec.encodeId(id));
        }
    }

    @Test
    void mapsDifferentIdsToDifferentCodes() {
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);
        Set<String> codes = new HashSet<>();

        for (long id = 1; id <= 10_000; id++) {
            codes.add(codec.encodeId(id));
        }

        assertEquals(10_000, codes.size());
    }

    @Test
    void doesNotExposeTheCounterAsItsDirectBase62Encoding() {
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);

        assertNotEquals(Base62.encode(1), codec.encodeId(1));
        assertNotEquals(Base62.encode(2), codec.encodeId(2));
    }

    @Test
    void differentKeysProduceDifferentCodes() {
        ShortCodeCodec first = new ShortCodeCodec(SECRET);
        ShortCodeCodec second = new ShortCodeCodec("a-different-secret-that-is-32-bytes");

        assertNotEquals(first.encodeId(1), second.encodeId(1));
    }

    @Test
    void rejectsIdsOutsideSevenCharacterCapacity() {
        long capacity = power(62, 7) - power(62, 6);
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);

        assertEquals(7, codec.encodeId(capacity - 1).length());
        assertThrows(IllegalArgumentException.class, () -> codec.encodeId(capacity));
        assertThrows(IllegalArgumentException.class, () -> codec.encodeId(-1));
    }

    @Test
    void decodesGeneratedCodesToTheirOriginalIds() {
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);
        long[] ids = { 0, 1, 9_999, 10_000, codec.capacity() - 1 };

        for (long id : ids) {
            assertEquals(id, codec.decodeId(codec.encodeId(id)));
        }
    }

    @Test
    void rejectsCodesOutsideTheGeneratedCodeRange() {
        ShortCodeCodec codec = new ShortCodeCodec(SECRET);

        assertThrows(IllegalArgumentException.class, () -> codec.decodeId("short"));
        assertThrows(IllegalArgumentException.class, () -> codec.decodeId("!!!!!!!"));
    }

    @Test
    void rejectsSecretsShorterThan32Bytes() {
        assertThrows(IllegalArgumentException.class, () -> new ShortCodeCodec("too-short"));
    }

    private long power(long base, int exponent) {
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= base;
        }
        return result;
    }
}

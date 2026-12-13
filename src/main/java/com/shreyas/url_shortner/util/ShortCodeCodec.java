package com.shreyas.url_shortner.util;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class ShortCodeCodec {
    private static final int ROUNDS = 6;
    private static final int HALF_BITS = 21;
    private static final long HALF_MASK = (1L << HALF_BITS) - 1;
    private static final long MIN_CODE_VALUE = power(62, 6);
    private static final long MAX_CODE_VALUE_EXCLUSIVE = power(62, 7);
    private static final long COUNTER_CAPACITY = MAX_CODE_VALUE_EXCLUSIVE - MIN_CODE_VALUE;

    private final SecretKeySpec secretKey;

    public ShortCodeCodec(@Value("${short-code.secret}") String secret) {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("SHORT_CODE_SECRET must be at least 32 bytes");
        }
        this.secretKey = new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    public String encodeId(long id) {
        if (id < 0 || id >= COUNTER_CAPACITY) {
            throw new IllegalArgumentException("ID is outside the 7-character short-code capacity");
        }

        long value = MIN_CODE_VALUE + id;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secretKey);

            do {
                value = permute(value, mac);
            } while (value < MIN_CODE_VALUE || value >= MAX_CODE_VALUE_EXCLUSIVE);

            return Base62.encode(value);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to generate a short code", e);
        }
    }

    private long permute(long value, Mac mac) {
        long left = (value >>> HALF_BITS) & HALF_MASK;
        long right = value & HALF_MASK;

        for (int round = 0; round < ROUNDS; round++) {
            byte[] input = ByteBuffer.allocate(Integer.BYTES + Long.BYTES)
                    .putInt(round)
                    .putLong(right)
                    .array();
            long nextRight = left ^ (ByteBuffer.wrap(mac.doFinal(input)).getInt() & HALF_MASK);
            left = right;
            right = nextRight;
        }

        return (left << HALF_BITS) | right;
    }

    private static long power(long base, int exponent) {
        long result = 1;
        for (int i = 0; i < exponent; i++) {
            result *= base;
        }
        return result;
    }
}
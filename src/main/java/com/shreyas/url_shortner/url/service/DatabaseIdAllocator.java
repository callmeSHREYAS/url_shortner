package com.shreyas.url_shortner.url.service;

import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.shreyas.url_shortner.util.ShortCodeCodec;

import jakarta.annotation.PostConstruct;

@Service
public class DatabaseIdAllocator {
    private static final String ALLOCATOR_NAME = "short_code";
    private static final int BLOCK_SIZE = 10_000;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ShortCodeCodec shortCodeCodec;
    private long nextId;
    private long rangeEndExclusive;

    public DatabaseIdAllocator(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ShortCodeCodec shortCodeCodec) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.shortCodeCodec = shortCodeCodec;
    }

    @PostConstruct
    public void initialize() {
        transactionTemplate.executeWithoutResult(status -> {
            Map<String, Object> allocator = jdbcTemplate.queryForMap(
                    "SELECT next_id, initialized FROM id_allocator WHERE name = ? FOR UPDATE",
                    ALLOCATOR_NAME);
            if (isInitialized(allocator.get("initialized"))) {
                return;
            }

            long firstUnusedId = 1;
            for (String code : jdbcTemplate.queryForList("SELECT short_code FROM urls", String.class)) {
                if (code.length() == 7) {
                    try {
                        // Legacy rows do not distinguish generated codes from seven-character Base62 aliases.
                        firstUnusedId = Math.max(firstUnusedId, shortCodeCodec.decodeId(code) + 1);
                    } catch (IllegalArgumentException ignored) {
                        // Ignore aliases that are not valid generated-code values.
                    }
                }
            }

            int updated = jdbcTemplate.update(
                    "UPDATE id_allocator SET next_id = ?, initialized = TRUE WHERE name = ?",
                    firstUnusedId,
                    ALLOCATOR_NAME);
            if (updated != 1) {
                throw new IllegalStateException("Could not initialize the short-code ID allocator");
            }
        });
    }

    public synchronized long nextId() {
        if (nextId >= rangeEndExclusive) {
            allocateBlock();
        }
        return nextId++;
    }

    private void allocateBlock() {
        Long firstId = transactionTemplate.execute(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE id_allocator
                       SET next_id = LAST_INSERT_ID(next_id) + LEAST(?, ? - next_id)
                     WHERE name = ? AND next_id < ?
                    """,
                    BLOCK_SIZE,
                    shortCodeCodec.capacity(),
                    ALLOCATOR_NAME,
                    shortCodeCodec.capacity());
            if (updated != 1) {
                throw new IllegalStateException("Short-code ID capacity exhausted or allocator row is missing");
            }
            return jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        });
        if (firstId == null) {
            throw new IllegalStateException("Database returned no short-code ID block");
        }

        nextId = firstId;
        rangeEndExclusive = firstId + Math.min(BLOCK_SIZE, shortCodeCodec.capacity() - firstId);
    }

    private static boolean isInitialized(Object value) {
        return Boolean.TRUE.equals(value)
                || value instanceof Number number && number.longValue() == 1
                || "1".equals(value);
    }
}

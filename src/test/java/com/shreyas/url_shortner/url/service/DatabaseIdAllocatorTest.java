package com.shreyas.url_shortner.url.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.shreyas.url_shortner.util.ShortCodeCodec;

@ExtendWith(MockitoExtension.class)
class DatabaseIdAllocatorTest {
    private static final String ALLOCATOR_ROW_QUERY =
            "SELECT next_id, initialized FROM id_allocator WHERE name = ? FOR UPDATE";

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private PlatformTransactionManager transactionManager;

    private ShortCodeCodec shortCodeCodec;

    @BeforeEach
    void setUp() {
        shortCodeCodec = new ShortCodeCodec("a-test-secret-that-is-at-least-32-bytes");
        when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenAnswer(invocation -> new SimpleTransactionStatus());
    }

    @Test
    void initializationAdvancesPastExistingGeneratedCodes() {
        when(jdbcTemplate.queryForMap(ALLOCATOR_ROW_QUERY, "short_code"))
                .thenReturn(Map.of("next_id", 1L, "initialized", false));
        when(jdbcTemplate.queryForList("SELECT short_code FROM urls", String.class))
                .thenReturn(List.of(shortCodeCodec.encodeId(12), shortCodeCodec.encodeId(82), "custom"));
        when(jdbcTemplate.update(
                "UPDATE id_allocator SET next_id = ?, initialized = TRUE WHERE name = ?",
                83L,
                "short_code"))
                .thenReturn(1);

        new DatabaseIdAllocator(jdbcTemplate, transactionManager, shortCodeCodec).initialize();

        verify(jdbcTemplate).update(
                "UPDATE id_allocator SET next_id = ?, initialized = TRUE WHERE name = ?",
                83L,
                "short_code");
    }

    @Test
    void claimsAnotherDatabaseBlockAfterUsingTheCurrentBlock() {
        when(jdbcTemplate.queryForMap(ALLOCATOR_ROW_QUERY, "short_code"))
                .thenReturn(Map.of("next_id", 1L, "initialized", true));
        when(jdbcTemplate.update(contains("LAST_INSERT_ID(next_id)"), any(Object[].class)))
                .thenReturn(1);
        when(jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class))
                .thenReturn(1L, 10_001L);

        DatabaseIdAllocator allocator =
                new DatabaseIdAllocator(jdbcTemplate, transactionManager, shortCodeCodec);
        allocator.initialize();

        assertEquals(1L, allocator.nextId());
        for (long expected = 2; expected <= 10_000; expected++) {
            assertEquals(expected, allocator.nextId());
        }
        assertEquals(10_001L, allocator.nextId());

        verify(jdbcTemplate, times(2))
                .update(contains("LAST_INSERT_ID(next_id)"), any(Object[].class));
        verify(jdbcTemplate, times(2)).queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
}

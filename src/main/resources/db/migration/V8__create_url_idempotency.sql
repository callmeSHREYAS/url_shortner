-- DC-01: the composite key serializes concurrent creation attempts across
-- all apps. Hash the exact key bytes separately from the effective payload.
CREATE TABLE url_idempotency (
    user_id BIGINT NOT NULL,
    key_hash BINARY(32) NOT NULL,
    request_hash BINARY(32) NOT NULL,
    response_status SMALLINT UNSIGNED NULL,
    response_body TEXT NULL,
    completed_at DATETIME(6) NULL,
    expires_at DATETIME(6) NULL,
    PRIMARY KEY (user_id, key_hash),
    KEY idx_url_idempotency_expiry (expires_at),
    CONSTRAINT fk_url_idempotency_user FOREIGN KEY (user_id) REFERENCES users(id),
    -- DC-02: a pending claim never expires during cleanup. A completed result
    -- survives URL purge because it stores the response without a URL FK.
    CONSTRAINT chk_url_idempotency_result CHECK (
        (completed_at IS NULL AND expires_at IS NULL
            AND response_status IS NULL AND response_body IS NULL)
        OR (completed_at IS NOT NULL AND expires_at IS NOT NULL
            AND expires_at = completed_at + INTERVAL 24 HOUR
            AND response_status IS NOT NULL AND response_body IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;

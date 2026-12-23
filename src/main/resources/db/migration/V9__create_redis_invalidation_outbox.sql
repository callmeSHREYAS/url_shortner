-- DC-06: commit the exact case-sensitive cache key with the URL mutation.
-- Multiple events per key are intentional. A later change must remain visible
-- even when an earlier invalidation is already being delivered.
CREATE TABLE redis_invalidation_outbox (
    id BIGINT NOT NULL AUTO_INCREMENT,
    short_code VARCHAR(255) COLLATE utf8mb4_0900_as_cs NOT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    -- DC-08: available_at is the retry deadline for free rows and the lease
    -- expiry for claimed rows. Workers replace the token on each new claim.
    available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    claimed_by VARCHAR(128) NULL,
    claim_token BINARY(16) NULL,
    attempts INT UNSIGNED NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    KEY idx_outbox_eligible (available_at, id),
    KEY idx_outbox_age (created_at),
    CONSTRAINT chk_outbox_claim CHECK ((claimed_by IS NULL) = (claim_token IS NULL))
) ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4;

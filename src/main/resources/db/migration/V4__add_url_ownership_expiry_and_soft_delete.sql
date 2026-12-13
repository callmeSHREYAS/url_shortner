ALTER TABLE urls
    CHANGE COLUMN url long_url VARCHAR(2048) NULL,
    ADD COLUMN owner_id BIGINT NULL,
    ADD COLUMN created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ADD COLUMN expires_at DATETIME(6) NULL,
    ADD COLUMN is_active BOOLEAN NOT NULL DEFAULT TRUE,
    ADD INDEX idx_urls_owner_active_created (owner_id, is_active, created_at),
    ADD CONSTRAINT fk_urls_owner
        FOREIGN KEY (owner_id) REFERENCES app_users(id);

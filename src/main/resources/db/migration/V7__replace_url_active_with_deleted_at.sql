ALTER TABLE urls
    ADD COLUMN deleted_at DATETIME(6) DEFAULT NULL;

UPDATE urls
SET deleted_at = NOW(6)
WHERE is_active = FALSE;

ALTER TABLE urls
    DROP INDEX idx_urls_owner_active_created,
    DROP COLUMN is_active,
    ADD INDEX idx_urls_owner_deleted_created (owner_id, deleted_at, created_at);

CREATE INDEX idx_urls_deleted_at ON urls(deleted_at);

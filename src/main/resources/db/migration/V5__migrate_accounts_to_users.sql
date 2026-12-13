ALTER TABLE urls
    DROP FOREIGN KEY fk_urls_owner;

RENAME TABLE app_users TO users;

ALTER TABLE users
    RENAME INDEX uk_app_users_email TO uk_users_email,
    ADD COLUMN role VARCHAR(16) NOT NULL DEFAULT 'USER',
    ADD COLUMN enabled BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    ADD COLUMN last_login_at DATETIME(6) NULL;

ALTER TABLE urls
    ADD CONSTRAINT fk_urls_owner
        FOREIGN KEY (owner_id) REFERENCES users(id);

CREATE TABLE id_allocator (
    name VARCHAR(32) PRIMARY KEY,
    next_id BIGINT NOT NULL,
    initialized BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE=InnoDB;

INSERT INTO id_allocator (name, next_id, initialized)
VALUES ('short_code', 1, FALSE);

ALTER TABLE urls
    MODIFY COLUMN short_code VARCHAR(255)
        CHARACTER SET utf8mb4
        COLLATE utf8mb4_0900_as_cs
        NOT NULL;

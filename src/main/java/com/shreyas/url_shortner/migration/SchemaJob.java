package com.shreyas.url_shortner.migration;

import org.flywaydb.core.Flyway;

/** One administrative run before starting the five limited application accounts. */
public final class SchemaJob {
    public static void main(String[] args) {
        Flyway.configure()
                .dataSource(System.getenv("MIGRATION_URL"), "root", System.getenv("MYSQL_ROOT_PASSWORD"))
                .load().migrate();
    }
}

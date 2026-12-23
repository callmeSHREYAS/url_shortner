package com.shreyas.url_shortner.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

// OP-01: the dedicated container runs this entry point from the application
// artifact. It shares the exact migrations and entity classes without starting
// HTTP, Redis, ZooKeeper, scheduled tasks or the admin account initializer.
public final class SchemaJob {
    private SchemaJob() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || !(args[0].equals("migrate") || args[0].equals("validate"))) {
            throw new IllegalArgumentException("Expected migrate or validate");
        }

        String url = System.getenv("MIGRATION_JDBC_URL");
        String user = System.getenv("MIGRATION_USER");
        String password = Files.readString(Path.of("/migration/password")).strip();
        var source = new DriverManagerDataSource(url, user, password);
        try (var connection = source.getConnection();
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT @@hostname, @@read_only, @@super_read_only, DATABASE()")) {
            if (!result.next() || result.getBoolean(2) || result.getBoolean(3)) {
                throw new IllegalStateException("Migration requires the writable primary");
            }
            System.out.printf("Migration target %s on %s%n", result.getString(4), result.getString(1));
        }

        // Never adopt an unknown nonempty schema. Validate history before
        // applying pending versions, then check that no migrations remain.
        var flyway = Flyway.configure().dataSource(source)
                .locations("classpath:db/migration")
                .baselineOnMigrate(false).cleanDisabled(true).createSchemas(false)
                .validateOnMigrate(true).ignoreMigrationPatterns(new String[0]).load();
        if (args[0].equals("migrate")) {
            System.out.println("Applied migrations: " + flyway.migrate().migrationsExecuted);
        }
        flyway.validate();

        // HA-11: checksums cannot detect a manually removed column. Exercise
        // the application's mapped entities before declaring the job successful.
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan("com.shreyas.url_shortner");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "validate"));
        try {
            factory.afterPropertiesSet();
            int count = factory.getObject().getMetamodel().getEntities().size();
            if (count == 0) {
                throw new IllegalStateException("No application entities found");
            }
            System.out.println("Validated application entities: " + count);
        } finally {
            factory.destroy();
        }
    }
}

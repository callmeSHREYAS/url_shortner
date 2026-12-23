package com.shreyas.url_shortner.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import tools.jackson.databind.ObjectMapper;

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
        validateMappings(source);
        writeValidationEvidence(source);
    }

    public static void validateMappings(DataSource source) throws Exception {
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

    private static void writeValidationEvidence(DataSource source) throws Exception {
        String deploymentId = System.getenv("DEPLOYMENT_ID");
        if (deploymentId == null || deploymentId.isBlank()) {
            throw new IllegalStateException("DEPLOYMENT_ID is required to record schema validation");
        }

        String clusterId;
        String schemaVersion;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        StringBuilder history = new StringBuilder();
        try (var connection = source.getConnection();
                var statement = connection.createStatement();
                var identity = statement.executeQuery("""
                        SELECT @@global.group_replication_group_name, @@read_only, @@super_read_only
                        """)) {
            if (!identity.next() || identity.getBoolean(2) || identity.getBoolean(3)) {
                throw new IllegalStateException("Schema validation requires the writable primary");
            }
            clusterId = identity.getString(1);
            try (var historyStatement = connection.createStatement();
                    var rows = historyStatement.executeQuery("""
                            SELECT version, checksum, success
                            FROM url_db.flyway_schema_history ORDER BY installed_rank
                            """)) {
                boolean found = false;
                schemaVersion = null;
                while (rows.next()) {
                    if (!rows.getBoolean(3)) {
                        throw new IllegalStateException("Flyway history contains an unsuccessful migration");
                    }
                    if (found) {
                        history.append('\n');
                    }
                    found = true;
                    schemaVersion = rows.getString(1);
                    history.append(schemaVersion).append('|')
                            .append(rows.getObject(2) == null ? "" : rows.getString(2))
                            .append('|').append('1');
                }
                if (!found || schemaVersion == null) {
                    throw new IllegalStateException("Flyway history is empty or has no versioned migration");
                }
            }
        }
        String historyHash = HexFormat.of().formatHex(
                digest.digest(history.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        Map<String, Object> evidence = Map.of(
                "deploymentId", deploymentId,
                "clusterId", clusterId,
                "schemaVersion", schemaVersion,
                "schemaHistoryHash", historyHash,
                "validatedAtEpochMillis", System.currentTimeMillis());
        byte[] content = new ObjectMapper().writeValueAsBytes(evidence);

        Path marker = Path.of("/commissioning/schema-validation.json");
        Files.createDirectories(marker.getParent());
        Path temporary = marker.resolveSibling(marker.getFileName() + ".tmp");
        try (FileChannel file = FileChannel.open(
                temporary,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            file.write(ByteBuffer.wrap(content));
            file.force(true);
        }
        Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel directory = FileChannel.open(marker.getParent(), StandardOpenOption.READ)) {
            directory.force(true);
        }
    }
}

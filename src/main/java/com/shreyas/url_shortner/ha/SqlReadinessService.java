package com.shreyas.url_shortner.ha;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HexFormat;

import javax.sql.DataSource;

import com.shreyas.url_shortner.migration.SchemaJob;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component("sqlPrimaryHealthIndicator")
public class SqlReadinessService implements HealthIndicator {
    private static final Logger logger = LoggerFactory.getLogger(SqlReadinessService.class);

    private final DataSource dataSource;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final Path commissioningFile;
    private final String deploymentId;

    private volatile boolean ready;
    private volatile String status = "Commissioning record is missing";

    public SqlReadinessService(
            DataSource dataSource,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher,
            @Value("${ha.commissioning.file:/commissioning/record.json}") String commissioningFile,
            @Value("${ha.deployment-id:urlsqlha-lab}") String deploymentId) {
        this.dataSource = dataSource;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
        this.commissioningFile = Path.of(commissioningFile);
        this.deploymentId = deploymentId;
    }

    public boolean isReady() {
        return ready;
    }

    public void requireReadyForRequest() {
        if (!ready) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Primary SQL is not ready");
        }
        if (RequestDeadline.isExpired()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Request deadline exceeded");
        }
    }

    @Scheduled(
            fixedDelayString = "${ha.sql.probe-interval:5s}",
            initialDelayString = "${ha.sql.probe-initial-delay:1s}")
    public synchronized void refreshReadiness() {
        boolean wasReady = ready;
        try {
            CommissioningRecord record = readCommissioningRecord();
            DatabaseIdentity identity = readDatabaseIdentity();
            if (!record.clusterId().equals(identity.clusterId())) {
                throw new IllegalStateException("Connected to a different replication group");
            }
            if (identity.readOnly() || identity.superReadOnly()) {
                throw new IllegalStateException("Primary Router did not reach a writable primary");
            }
            if (!record.schemaVersion().equals(identity.schemaVersion())
                    || !record.schemaHistoryHash().equals(identity.schemaHistoryHash())) {
                throw new IllegalStateException("Database migration history differs from commissioning");
            }
            if (!wasReady) {
                Flyway.configure()
                        .dataSource(dataSource)
                        .locations("classpath:db/migration")
                        .baselineOnMigrate(false)
                        .cleanDisabled(true)
                        .createSchemas(false)
                        .validateOnMigrate(true)
                        .ignoreMigrationPatterns(new String[0])
                        .load()
                        .validate();
                SchemaJob.validateMappings(dataSource);
            }
            ready = true;
            updateStatus("READY");
            if (!wasReady) {
                logger.info("Primary SQL readiness restored for deployment {}", deploymentId);
                try {
                    eventPublisher.publishEvent(new SqlReadyEvent());
                } catch (RuntimeException exception) {
                    logger.error("Primary SQL is ready but a gated startup action failed", exception);
                }
            }
        } catch (Exception exception) {
            ready = false;
            String nextStatus = exception instanceof IOException
                    ? "Invalid commissioning record"
                    : exception.getClass().getSimpleName() + ": " + safeMessage(exception);
            String previousStatus = status;
            updateStatus(nextStatus);
            if (wasReady || !nextStatus.equals(previousStatus)) {
                logger.warn("Primary SQL readiness is unavailable: {}", nextStatus);
            }
        }
    }

    @Override
    public Health health() {
        return ready
                ? Health.up().withDetail("deployment", deploymentId).build()
                : Health.down().withDetail("reason", status).build();
    }

    private CommissioningRecord readCommissioningRecord() throws IOException {
        if (!Files.isRegularFile(commissioningFile)) {
            throw new IllegalStateException("Durable commissioning record is missing");
        }
        JsonNode record = objectMapper.readTree(Files.readString(commissioningFile));
        String recordedDeployment = requiredText(record, "deploymentId");
        if (!deploymentId.equals(recordedDeployment)) {
            throw new IllegalStateException("Commissioning record belongs to a different deployment");
        }
        return new CommissioningRecord(
                requiredText(record, "clusterId"),
                requiredText(record, "schemaVersion"),
                requiredText(record, "schemaHistoryHash"));
    }

    private DatabaseIdentity readDatabaseIdentity() throws Exception {
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("""
                        SELECT @@global.group_replication_group_name, @@read_only,
                               @@super_read_only,
                               (SELECT version FROM url_db.flyway_schema_history
                                WHERE success = 1 ORDER BY installed_rank DESC LIMIT 1)
                        """)) {
            if (!result.next()) {
                throw new IllegalStateException("Primary identity query returned no result");
            }
            String clusterId = result.getString(1);
            boolean readOnly = result.getBoolean(2);
            boolean superReadOnly = result.getBoolean(3);
            String schemaVersion = result.getString(4);
            String historyHash = schemaHistoryHash(connection);
            return new DatabaseIdentity(clusterId, readOnly, superReadOnly, schemaVersion, historyHash);
        }
    }

    private String schemaHistoryHash(Connection connection) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        StringBuilder history = new StringBuilder();
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("""
                        SELECT version, checksum, success
                        FROM url_db.flyway_schema_history ORDER BY installed_rank
                        """)) {
            boolean found = false;
            while (result.next()) {
                if (found) {
                    history.append('\n');
                }
                found = true;
                history.append(result.getString(1)).append('|')
                        .append(result.getObject(2) == null ? "" : result.getString(2))
                        .append('|')
                        .append(result.getBoolean(3) ? "1" : "0");
            }
            if (!found) {
                throw new IllegalStateException("Flyway history is empty");
            }
        }
        digest.update(history.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private String requiredText(JsonNode record, String field) {
        JsonNode value = record.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException("Commissioning record has no " + field);
        }
        return value.asText();
    }

    private String safeMessage(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private void updateStatus(String nextStatus) {
        if (!nextStatus.equals(status)) {
            status = nextStatus;
        }
    }

    public record SqlReadyEvent() {
    }

    private record CommissioningRecord(String clusterId, String schemaVersion, String schemaHistoryHash) {
    }

    private record DatabaseIdentity(
            String clusterId,
            boolean readOnly,
            boolean superReadOnly,
            String schemaVersion,
            String schemaHistoryHash) {
    }
}

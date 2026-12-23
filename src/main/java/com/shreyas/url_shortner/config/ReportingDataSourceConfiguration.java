package com.shreyas.url_shortner.config;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.env.Environment;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

@Configuration
public class ReportingDataSourceConfiguration {

    @Bean(name = "reportingPool")
    @Lazy
    public ReportingPool reportingPool(Environment environment) {
        return new ReportingPool(
                environment.getProperty(
                        "spring.datasource.reporting.url",
                        "jdbc:mysql://router1:6447,router2:6447,router3:6447,router4:6447,router5:6447/url_db?readOnlyProp=true&connectTimeout=200&socketTimeout=1100&serverTimezone=UTC"),
                environment.getProperty("spring.datasource.reporting.username", "ha_report"),
                reportingPassword(environment),
                environment.getProperty(
                        "spring.datasource.reporting.password-file",
                        "/reporting/password"));
    }

    private String reportingPassword(Environment environment) {
        String passwordFile = environment.getProperty(
                "spring.datasource.reporting.password-file",
                "/reporting/password");
        Path path = Path.of(passwordFile);
        if (Files.isRegularFile(path)) {
            try {
                return Files.readString(path, StandardCharsets.UTF_8).strip();
            } catch (Exception exception) {
                throw new IllegalStateException("Unable to read reporting database password", exception);
            }
        }
        return environment.getProperty(
                "spring.datasource.reporting.password",
                environment.getProperty("REPORTING_DATABASE_PASSWORD", ""));
    }

    public static final class ReportingPool implements AutoCloseable {
        private final String jdbcUrl;
        private final String username;
        private final String password;
        private final String passwordFile;
        private HikariDataSource dataSource;

        private ReportingPool(
                String jdbcUrl,
                String username,
                String password,
                String passwordFile) {
            this.jdbcUrl = jdbcUrl;
            this.username = username;
            this.password = password;
            this.passwordFile = passwordFile;
        }

        public synchronized HikariDataSource dataSource() throws Exception {
            if (dataSource == null) {
                if ((password == null || password.isBlank())
                        && Files.isRegularFile(Path.of(passwordFile))) {
                    throw new IllegalStateException("Reporting database password is required");
                }
                HikariConfig configuration = new HikariConfig();
                configuration.setPoolName("reporting");
                configuration.setJdbcUrl(jdbcUrl);
                configuration.setUsername(username);
                configuration.setPassword(password);
                configuration.setDriverClassName("com.mysql.cj.jdbc.Driver");
                configuration.setMaximumPoolSize(3);
                configuration.setMinimumIdle(0);
                configuration.setConnectionTimeout(650);
                configuration.setValidationTimeout(500);
                dataSource = new HikariDataSource(configuration);
            }
            return dataSource;
        }

        @Override
        public synchronized void close() {
            if (dataSource != null) {
                dataSource.close();
            }
        }
    }
}

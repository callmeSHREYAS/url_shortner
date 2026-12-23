package com.shreyas.url_shortner.ha;

import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.shreyas.url_shortner.config.ReportingDataSourceConfiguration.ReportingPool;

@Component("reportingHealthIndicator")
public class ReportingHealthIndicator implements HealthIndicator {
    private final ObjectProvider<ReportingPool> reportingPool;

    public ReportingHealthIndicator(ObjectProvider<ReportingPool> reportingPool) {
        this.reportingPool = reportingPool;
    }

    @Override
    public Health health() {
        try (var connection = reportingPool.getObject().dataSource().getConnection();
                var statement = connection.createStatement();
                var result = statement.executeQuery("SELECT 1")) {
            if (!result.next() || result.getInt(1) != 1) {
                return Health.down().withDetail("reason", "Reporting query returned no result").build();
            }
            return Health.up().build();
        } catch (Exception exception) {
            return Health.down(exception).build();
        }
    }
}

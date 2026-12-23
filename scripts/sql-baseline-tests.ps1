# Phase 1 — The test properties mask the main datasource settings. Supply only
# the isolated lab endpoints so contextLoads exercises real migrations safely.
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
$lab = @('compose', '-p', 'urlsqlbaseline', '-f', 'docker-compose.yml', '-f', 'compose.sql-baseline.yaml')
$previous = @{}
try {
    $config = docker @lab config --format json | ConvertFrom-Json
    if ($LASTEXITCODE -ne 0) { throw 'Cannot read baseline configuration' }
    $db = docker @lab port mysql 3306
    $zk = docker @lab port zookeeper1 2181
    if ($db -notmatch '^127\.0\.0\.1:\d+$' -or $zk -notmatch '^127\.0\.0\.1:\d+$') {
        throw 'Expected two lab-only loopback ports'
    }
    $settings = @{
        SPRING_DATASOURCE_URL = "jdbc:mysql://$db/url_db?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
        SPRING_DATASOURCE_USERNAME = 'root'
        SPRING_DATASOURCE_PASSWORD = $config.services.mysql.environment.MYSQL_ROOT_PASSWORD
        ZOOKEEPER_CONNECT_STRING = $zk
        SHORT_CODE_SECRET = $config.services.app1.environment.SHORT_CODE_SECRET
        # Keep the default instance identity expected by the security MVC slice.
        INSTANCE_NAME = 'UNKNOWN'
        SPRING_JPA_HIBERNATE_DDL_AUTO = 'validate'
        ADMIN_EMAIL = ''
        ADMIN_PASSWORD = ''
    }
    foreach ($name in $settings.Keys) {
        $previous[$name] = [Environment]::GetEnvironmentVariable($name)
        [Environment]::SetEnvironmentVariable($name, $settings[$name])
    }
    & .\mvnw.cmd test dependency:tree '-Dincludes=com.mysql:mysql-connector-j,com.zaxxer:HikariCP,org.flywaydb:flyway-core'
    if ($LASTEXITCODE -ne 0) { throw 'Check target/surefire-reports for the failing test' }
} finally {
    foreach ($name in $previous.Keys) {
        [Environment]::SetEnvironmentVariable($name, $previous[$name])
    }
    Pop-Location
}

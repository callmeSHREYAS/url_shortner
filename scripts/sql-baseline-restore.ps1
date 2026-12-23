# OP-06 / T22 — Dump only the disposable project's schema and rows. Import
# into a newly named database on another volume, never into the source.
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
function Invoke-LabCompose {
    docker compose -p urlsqlbaseline -f docker-compose.yml -f compose.sql-baseline.yaml @args
    if ($LASTEXITCODE -ne 0) { throw "Lab Compose failed during $($args[0])" }
}
function Invoke-LabSql($service, $database, $query) {
    $query | docker compose -p urlsqlbaseline -f docker-compose.yml -f compose.sql-baseline.yaml exec -T $service sh -ec "MYSQL_PWD=`$MYSQL_ROOT_PASSWORD mysql -uroot -BN $database"
    if ($LASTEXITCODE -ne 0) { throw "SQL verification failed on $service" }
}
try {
    $id = [guid]::NewGuid().ToString('N')
    $target = "snapshot_$id"
    $reference = "reference_$id"
    $folder = New-Item -ItemType Directory -Path "target/sql-baseline/$id" -Force
    $file = Join-Path $folder.FullName 'url_db.sql'
    $dump = 'export MYSQL_PWD=$MYSQL_ROOT_PASSWORD && mysqldump -uroot --single-transaction --quick --skip-comments --order-by-primary --no-tablespaces --set-gtid-purged=OFF --hex-blob --skip-add-drop-table'
    Invoke-LabCompose exec -T mysql sh -ec "umask 077 && $dump url_db > /tmp/$id.sql"
    Invoke-LabCompose cp "mysql:/tmp/$id.sql" $file
    Invoke-LabCompose cp $file "restore:/tmp/$id.sql"
    $watch = [Diagnostics.Stopwatch]::StartNew()
    Invoke-LabSql restore url_db "CREATE DATABASE $target"
    Invoke-LabCompose exec -T restore sh -ec "MYSQL_PWD=`$MYSQL_ROOT_PASSWORD mysql -uroot $target < /tmp/$id.sql"
    $watch.Stop()
    # Compare deterministic logical exports, including schema and every row.
    # A checksum mismatch also catches writes concurrent with restore verification.
    Invoke-LabCompose exec -T restore sh -ec "umask 077 && $dump $target > /tmp/$id.check"
    $hash = Invoke-LabCompose exec -T restore sha256sum "/tmp/$id.check"
    if (($hash -split ' ')[0] -ne (Get-FileHash $file).Hash) { throw 'Restored export differs from snapshot' }
    "Verified snapshot $file in $($watch.ElapsedMilliseconds) ms"
    Invoke-LabSql restore $target @'
SELECT table_name,engine,table_collation FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name;
SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT 'users', COUNT(*) FROM users UNION ALL SELECT 'urls', COUNT(*) FROM urls UNION ALL SELECT 'tokens', COUNT(*) FROM refresh_tokens;
SELECT short_code, expires_at IS NOT NULL, deleted_at IS NOT NULL FROM urls ORDER BY id LIMIT 4;
'@
    # DB-01 — A clean migration-only schema exposes changes made by Hibernate
    # update. Compare columns, indexes and relationships without exporting PII.
    Invoke-LabSql restore url_db "CREATE DATABASE $reference"
    Invoke-LabCompose exec -T restore sh -ec "export MYSQL_PWD=`$MYSQL_ROOT_PASSWORD && for f in /baseline/V[1-7]__*.sql; do mysql -uroot $reference < `$f; done"
    $metadata = @'
SELECT table_name,column_name,column_type,is_nullable,column_default,extra,collation_name
FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name <> 'flyway_schema_history' ORDER BY table_name,ordinal_position;
SELECT table_name,index_name,non_unique,seq_in_index,column_name FROM information_schema.statistics
WHERE table_schema=DATABASE() AND table_name <> 'flyway_schema_history' ORDER BY table_name,index_name,seq_in_index;
SELECT table_name,column_name,referenced_table_name,referenced_column_name FROM information_schema.key_column_usage
WHERE table_schema=DATABASE() AND referenced_table_name IS NOT NULL ORDER BY table_name,column_name;
'@
    $expected = Invoke-LabSql restore $reference $metadata
    $actual = Invoke-LabSql restore $target $metadata
    $actual
    $drift = Compare-Object $expected $actual
    if ($drift) { $drift | Format-Table -AutoSize } else { 'No V1-V7 schema drift detected' }
    Invoke-LabCompose logs --no-log-prefix app1 app2 app3 app4 app5 | Select-String 'Assigned counter range'
} finally {
    Pop-Location
}

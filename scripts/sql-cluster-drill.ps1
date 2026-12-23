# Phase 2 — Run only against disposable urlsqlha members, before app traffic.
# These checks exercise database safety. HTTP recovery thresholds are tested later.
param([ValidateSet('Election','Restart','Partition','NoQuorum')] [string] $Drill = 'Election')
$ErrorActionPreference = 'Stop'
$nodes = @('db1','db2','db3')
$compose = @('compose','-p','urlsqlha','-f', (Join-Path $PSScriptRoot '../compose.mysql-ha.yaml'))
function Invoke-ClusterCommand {
    docker @compose @args
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed: $($args[0])" }
}
function Read-ClusterSql($node,$query) {
    $query | docker @compose exec -T $node sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD timeout 15 mysql -uroot -BN'
    if ($LASTEXITCODE -ne 0) { throw "SQL failed on $node" }
}
function Wait-ClusterWriter($observer,$count,$seconds) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        # HA-08 — A just-reconnected member may still see itself as primary.
        # Confirm the same writer on every member expected in this view before
        # judging failback or reading the outcome of an uncertain transaction.
        $observers = if ($count -eq 3) { $nodes } else { $others }
        $query = "SELECT MEMBER_HOST FROM performance_schema.replication_group_members WHERE MEMBER_ROLE='PRIMARY' AND MEMBER_STATE='ONLINE' AND (SELECT COUNT(*) FROM performance_schema.replication_group_members WHERE MEMBER_STATE='ONLINE')=$count"
        $writer = Read-ClusterSql $observer $query
        if ($writer -in $observers) {
            $agreed = $true
            foreach ($peer in $observers) {
                if ($peer -ne $observer -and (Read-ClusterSql $peer $query) -ne $writer) {
                    $agreed = $false
                    break
                }
            }
            if ($agreed) { return $writer }
        }
        Start-Sleep -Seconds 1
    } while ($timer.Elapsed.TotalSeconds -lt $seconds)
    throw "Timed out waiting for $count ONLINE members"
}
$writer = Wait-ClusterWriter db1 3 30
$others = @($nodes | Where-Object { $_ -ne $writer })
$marker = [guid]::NewGuid().ToString('N')
Read-ClusterSql $writer 'CREATE DATABASE IF NOT EXISTS ha_drill'
Read-ClusterSql $writer 'CREATE TABLE IF NOT EXISTS ha_drill.probes (id VARCHAR(50) PRIMARY KEY) ENGINE=InnoDB'
Read-ClusterSql $writer "INSERT INTO ha_drill.probes VALUES ('$marker')"
foreach ($node in $nodes) {
    $sync = Read-ClusterSql $node "SET SESSION group_replication_consistency='BEFORE'; SELECT COUNT(*) FROM ha_drill.probes WHERE id='$marker'"
    if ($sync -ne '1') { throw "Marker missing from $node" }
}
"Before $Drill writer=$writer marker=$marker"
$expected = $null
$uncertain = @()
if ($Drill -eq 'Restart') {
    # HA-06 — An unreachable third member must inhibit automatic full recovery.
    try {
        Invoke-ClusterCommand stop db1 db2 db3
        Invoke-ClusterCommand up -d --wait db1 db2
        Start-Sleep -Seconds 12
        foreach ($node in 'db1','db2') {
            if ((Read-ClusterSql $node 'SELECT @@super_read_only') -ne '1') { throw 'Incomplete restart writable' }
        }
    } finally {
        Invoke-ClusterCommand up -d --wait db1 db2 db3
    }
} else {
    $isolated = @()
    $timer = [Diagnostics.Stopwatch]::StartNew()
    try {
        if ($Drill -eq 'Election') {
            Invoke-ClusterCommand stop $writer
        } else {
            # HA-05 — Disconnect only this Compose network. Local socket SQL
            # still works, so failed HTTP/DNS alone cannot masquerade as fencing.
            $targets = if ($Drill -eq 'Partition') { @($writer) } else { $nodes }
            foreach ($node in $targets) {
                docker network disconnect urlsqlha_database "urlsqlha-$node-1"
                if ($LASTEXITCODE -ne 0) { throw "Failed to disconnect $node" }
                $isolated += $node
            }
        }
        if ($Drill -ne 'NoQuorum') {
            $expected = Wait-ClusterWriter $others[0] 2 30
            Read-ClusterSql $expected "INSERT INTO ha_drill.probes VALUES ('majority$marker')"
            "New primary $expected wrote after $($timer.ElapsedMilliseconds) ms"
            if ($timer.Elapsed.TotalSeconds -gt 30) { throw 'Late majority write' }
        }
        foreach ($node in $isolated) {
            # Limit the local client wait if a minority stalls during COMMIT.
            $answer = "INSERT INTO ha_drill.probes VALUES ('$node$marker')" | docker @compose exec -T $node sh -ec 'MYSQL_PWD=$MYSQL_ROOT_PASSWORD timeout 3 mysql -uroot -BN 2>&1'
            if ($LASTEXITCODE -eq 0) { throw "Minority write succeeded on $node" }
            if ($LASTEXITCODE -ne 124 -and "$answer" -notmatch 'ERROR (1290|3100|3101) ') {
                throw "Unexpected probe failure on ${node}: $answer"
            }
            if ($LASTEXITCODE -eq 124) { $uncertain += "$node$marker" }
            "No acknowledgement from $node (exit $LASTEXITCODE). Checking durable rows after recovery."
        }
        foreach ($node in $isolated) {
            # DB-02 — A fresh local read sees committed rows without waiting
            # for quorum. Require the pre-fault marker as a positive control.
            $visible = Read-ClusterSql $node "SET SESSION group_replication_consistency='EVENTUAL'; SELECT GROUP_CONCAT(id ORDER BY id) FROM ha_drill.probes WHERE id LIKE '%$marker'"
            if ($visible -ne $marker) { throw "Unexpected committed rows during isolation on $node" }
            "Isolated $node saw only the pre-fault marker."
        }
    } finally {
        foreach ($node in $isolated) {
            docker network connect --alias $node urlsqlha_database "urlsqlha-$node-1"
            if ($LASTEXITCODE -ne 0) { throw "Failed to reconnect $node" }
        }
        if ($Drill -eq 'Election') { Invoke-ClusterCommand up -d --wait $writer }
    }
}
if ($Drill -eq 'NoQuorum') {
    # T7b — Docker can restore DNS while the old group connections remain
    # stalled. Only in this disposable drill, restart after checking that
    # no view has a majority. The watcher still has to prove a safe GTID seed.
    Start-Sleep -Seconds 10
    $views = foreach ($node in $nodes) {
        Read-ClusterSql $node "SELECT COUNT(*) FROM performance_schema.replication_group_members WHERE member_state='ONLINE'"
    }
    if (-not ($views | Where-Object { [int]$_ -ge 2 })) {
        'All members remain isolated. Restarting the disposable group for guarded recovery.'
        Invoke-ClusterCommand restart db1 db2 db3
        Invoke-ClusterCommand up -d --wait db1 db2 db3
    }
}
$after = Wait-ClusterWriter db1 3 240
if ($expected -and $expected -ne $after) { throw 'Unexpected primary change during rejoin' }
$wanted = @($marker)
if ($expected) { $wanted += "majority$marker" }
# APP-01 — A timeout leaves the outcome unknown. Resolve the durable IDs on
# the primary after quorum returns. Never allow a rejected write to appear.
foreach ($id in $uncertain) {
    $count = Read-ClusterSql $after "SET SESSION group_replication_consistency='BEFORE'; SELECT COUNT(*) FROM ha_drill.probes WHERE id='$id'"
    if ($count -eq '1') {
        $wanted += $id
        "Delayed completion for $id. Do not replay."
    } elseif ($count -eq '0') {
        "No committed row for $id at reconciliation."
    } else { throw "Invalid reconciliation result for $id" }
}
foreach ($node in $nodes) {
    $result = Read-ClusterSql $node "SET SESSION group_replication_consistency='BEFORE'; SELECT GROUP_CONCAT(id ORDER BY id) FROM ha_drill.probes WHERE id LIKE '%$marker'"
    if ((($result -split ',' | Sort-Object) -join ',') -ne (($wanted | Sort-Object) -join ',')) { throw "Unexpected rows on $node" }
    $readOnly = Read-ClusterSql $node 'SELECT @@super_read_only'
    if ([int]$readOnly -ne [int]($node -ne $after)) { throw "Unexpected access on $node" }
}
"PASS $Drill after=$after, three members agree"

# Phase 4 / T8 — Rehearse a V7 upgrade without importing data into url_db.
# Pass a trusted Phase 1 dump on first use. Omit it to recheck the upgraded copy.
param([string]$Snapshot)
$ErrorActionPreference = 'Stop'
$lab = @('compose', '-p', 'urlsqlha', '-f', (Join-Path $PSScriptRoot '../compose.mysql-ha.yaml'),
         '-f', (Join-Path $PSScriptRoot '../compose.sql-upgrade.yaml'))

function Invoke-UpgradeJob {
    docker @lab run --rm --no-deps @args
    if ($LASTEXITCODE -ne 0) { throw "Rehearsal failed during $($args[0]) $($args[1])" }
}
function Get-FixtureFingerprint {
    $rows = @(Invoke-UpgradeJob schema-admin fingerprint | Where-Object { $_ -like 'Fixture *' })
    if ($rows.Count -ne 3) { throw 'Missing fixture evidence' }
    return $rows
}

Invoke-UpgradeJob schema-admin prepare
if ($Snapshot) {
    $file = Get-Item -LiteralPath $Snapshot
    if ($file.PSIsContainer -or $file.Extension -ne '.sql') { throw 'Expected a trusted SQL dump' }
    Invoke-UpgradeJob -v "$($file.FullName):/snapshot.sql:ro" restore-v7
}
$before = Get-FixtureFingerprint
Invoke-UpgradeJob flyway migrate
Invoke-UpgradeJob schema-admin runtime
$repeat = Invoke-UpgradeJob flyway migrate
if ($repeat -notcontains 'Applied migrations: 0') { throw 'Repeated migration did not report zero changes' }
$after = Get-FixtureFingerprint
if (Compare-Object $before $after) { throw 'Restored rows changed during migration' }
$after
'PASS: no duplicate migration, matching schemas and unchanged fixture data'

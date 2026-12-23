# RT-02 / T5 — Restart every Router with the original writer unavailable.
# Only the isolated urlsqlha stack is touched. Always return the stopped
# member to the group, even if an endpoint or registration check fails.
$ErrorActionPreference = 'Stop'
$compose = @('compose','-p','urlsqlha','-f',(Join-Path $PSScriptRoot '../compose.mysql-ha.yaml'))
$routers = 1..5 | ForEach-Object { "router$_" }

function Invoke-RouterLab {
    docker @compose @args
    if ($LASTEXITCODE -ne 0) { throw "Router lab command failed: $($args[0])" }
}

function Test-RouterMatrix([string] $Absent) {
    $verify = @('run','--rm','--no-deps','router-admin','verify')
    if ($Absent) { $verify += $Absent }
    $rows = @(Invoke-RouterLab @verify)
    $rows | ForEach-Object { Write-Host $_ }
    # Discovery diagnostics may precede the route rows when a host is down.
    $writers = @()
    $ids = foreach ($row in $rows) {
        if ($row -match '^(router[1-5] id=\d+) 6446=(db[123]) ') {
            $writers += $Matches[2]
            $Matches[1]
        }
    }
    if ($ids.Count -ne 5) { throw 'Missing Router evidence' }
    if (@($writers | Sort-Object -Unique).Count -ne 1) { throw 'Inconsistent write routing' }
    return @{ Primary = $writers[0]; Registrations = $ids -join ',' }
}

function Wait-RouterSql($Router) {
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        docker @compose exec -T $Router bash /ops/router.sh primary
        if ($LASTEXITCODE -eq 0) {
            # HA-09 — Test the independent reporting check explicitly. Its
            # result is deliberately excluded from Docker primary health.
            docker @compose exec -T $Router bash /ops/router.sh reporting
            if ($LASTEXITCODE -eq 0) { return }
        }
        Start-Sleep -Seconds 1
    } while ($timer.Elapsed.TotalSeconds -lt 45)
    throw "SQL routes did not recover on $Router"
}

$before = Test-RouterMatrix
try {
    Invoke-RouterLab stop $before.Primary
    foreach ($router in $routers) {
        Invoke-RouterLab restart $router
        Wait-RouterSql $router
        # Retain concise log evidence without the serialized metadata options.
        $evidence = Invoke-RouterLab exec -T $router grep -E 'Connected with metadata server|mode=RW' /router/instance/log/mysqlrouter.log
        $evidence | Select-Object -Last 2 | ForEach-Object { Write-Host "$router $_" }
    }
    $during = Test-RouterMatrix $before.Primary
    if ($during.Registrations -ne $before.Registrations) { throw 'Router registration changed' }
} finally {
    Invoke-RouterLab up -d --wait $before.Primary
}

# A local SQL health check can pass before replication catch-up finishes.
$timer = [Diagnostics.Stopwatch]::StartNew()
do {
    $verification = docker @compose run --rm --no-deps mysqlsh verify
    if ($LASTEXITCODE -eq 0) { break }
    Start-Sleep -Seconds 2
} while ($timer.Elapsed.TotalSeconds -lt 120)
if ($LASTEXITCODE -ne 0) { throw 'The old writer has not rejoined safely' }
$after = Test-RouterMatrix
if ($after.Registrations -ne $before.Registrations -or $after.Primary -ne $during.Primary) {
    throw 'Unexpected registration change or failback'
}
"PASS all ten routes, persistent registrations and no failback. Primary $($after.Primary)"

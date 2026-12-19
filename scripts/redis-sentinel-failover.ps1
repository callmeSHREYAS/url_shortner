param(
    [int]$FailoverTimeoutSeconds = 10,
    [string]$RedisPassword = ""
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$projectDir = Split-Path -Parent $scriptDir

Set-Location $projectDir

# Resolve the local password without printing it in logs or output.
if (-not $RedisPassword) {
    $RedisPassword = [Environment]::GetEnvironmentVariable("REDIS_PASSWORD")
}
if (-not $RedisPassword -and (Test-Path ".env")) {
    $passwordLine = Get-Content ".env" | Where-Object { $_ -match '^REDIS_PASSWORD=' } | Select-Object -First 1
    if ($passwordLine) {
        $RedisPassword = ($passwordLine -split '=', 2)[1].Trim()
    }
}
if (-not $RedisPassword) {
    throw "REDIS_PASSWORD is required. Set it in .env or pass -RedisPassword."
}

function Assert-RedisRole {
    param([string]$Service, [string]$ExpectedRole)

    $role = docker compose exec -T $Service redis-cli -a $RedisPassword --no-auth-warning ROLE 2>$null
    if ($role -notmatch "(?i)^$ExpectedRole") {
        throw "$Service role was not $ExpectedRole"
    }
}

function Get-SentinelMaster {
    return docker compose exec -T sentinel-1 redis-cli -p 26379 -a $RedisPassword --no-auth-warning `
        SENTINEL get-master-addr-by-name mymaster 2>$null
}

function Get-MasterService {
    param([string[]]$MasterOutput)
    $masterAddress = $MasterOutput -join "`n"
    if ($masterAddress -match "172\.30\.250\.10") { return "redis-primary" }
    if ($masterAddress -match "172\.30\.250\.11") { return "redis-replica-1" }
    if ($masterAddress -match "172\.30\.250\.12") { return "redis-replica-2" }
    throw "Unable to map Sentinel master address to a Redis Compose service"
}

Write-Host "Starting Redis Sentinel topology..."
docker compose up -d redis-primary redis-replica-1 redis-replica-2 `
    sentinel-1 sentinel-2 sentinel-3 app1 app2 app3 app4 app5

Write-Host "Primary failure scenario..."
$masterOutput = Get-SentinelMaster
$masterService = Get-MasterService -MasterOutput $masterOutput
Write-Host "Stopping current Redis primary: $masterService"
docker compose stop $masterService

$deadline = (Get-Date).AddSeconds($FailoverTimeoutSeconds)
$promoted = $false
while ((Get-Date) -lt $deadline) {
    $master = Get-SentinelMaster
    if ($master -match "172\.30\.250\.(10|11|12)" ) {
        $promoted = $true
        break
    }
    Start-Sleep -Seconds 1
}

if (-not $promoted) {
    throw "Sentinel did not promote a replica within $FailoverTimeoutSeconds seconds"
}

$applicationHealth = docker compose exec -T app1 sh -c "exec 3<>/dev/tcp/127.0.0.1/8081" 2>$null
if ($LASTEXITCODE -ne 0) {
    throw "Application did not remain reachable during failover"
}

docker compose start $masterService
Start-Sleep -Seconds 5
Assert-RedisRole -Service $masterService -ExpectedRole "slave"

Write-Host "Replica failure scenario..."
docker compose stop redis-replica-1
Assert-RedisRole -Service redis-replica-2 -ExpectedRole "slave"
docker compose start redis-replica-1
Start-Sleep -Seconds 3

Write-Host "Sentinel failure scenario..."
docker compose stop sentinel-3
$sentinelScenarioMasterOutput = Get-SentinelMaster
$sentinelScenarioMasterService = Get-MasterService -MasterOutput $sentinelScenarioMasterOutput
docker compose stop $sentinelScenarioMasterService
Start-Sleep -Seconds $FailoverTimeoutSeconds

$remainingMaster = Get-SentinelMaster
if (-not $remainingMaster) {
    throw "Remaining Sentinels lost the master after one Sentinel failure"
}

Write-Host "Restart and recovery scenario..."
docker compose start $sentinelScenarioMasterService sentinel-3
Start-Sleep -Seconds 5

Write-Host "Redis Sentinel failover scenarios completed."

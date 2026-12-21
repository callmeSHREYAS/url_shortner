# Run only against a disposable local stack. This stops Redis/Sentinel
# containers and leaves a synthetic account and URL in the test database.
param(
    [ValidateRange(1, 300)]
    [int]$FailoverTimeoutSeconds = 10,
    [string]$RedisPassword = "",
    [uri]$BaseUrl = 'http://127.0.0.1:8081',
    [ValidateRange(1, 300)]
    [int]$RecoveryTimeoutSeconds = 30
)

$ErrorActionPreference = 'Stop'
if (-not $BaseUrl.IsAbsoluteUri -or -not $BaseUrl.IsLoopback -or
    $BaseUrl.Scheme -notin @('http', 'https')) {
    throw 'BaseUrl must point to the local Nginx instance (loopback HTTP or HTTPS).'
}

$redisServices = @{
    '172.30.250.10' = 'redis-primary'
    '172.30.250.11' = 'redis-replica-1'
    '172.30.250.12' = 'redis-replica-2'
}
$sentinels = @('sentinel-1', 'sentinel-2', 'sentinel-3')
$stoppedServices = New-Object 'System.Collections.Generic.List[string]'
$http = $null
$origin = $BaseUrl.GetLeftPart([UriPartial]::Authority)

function Invoke-Compose {
    param([string[]]$Arguments)
    & docker compose @Arguments
    if ($LASTEXITCODE -ne 0) {
        throw "docker compose $($Arguments -join ' ') failed (exit $LASTEXITCODE)."
    }
}

function Read-Redis {
    param([string]$Service, [int]$Port, [string[]]$Command)
    # Disconnected nodes are expected while polling.
    $ErrorActionPreference = 'Continue'
    $reply = @(& docker compose exec -T $Service redis-cli --raw -p $Port -a $RedisPassword --no-auth-warning @Command 2>$null)
    if ($LASTEXITCODE -eq 0) {
        $reply
    }
}

function Get-AgreedPrimary {
    param([string[]]$ActiveSentinels, [string]$PreviousAddress = '')
    $candidate = $null
    foreach ($sentinel in $ActiveSentinels) {
        $reply = @(Read-Redis $sentinel 26379 @('SENTINEL', 'get-master-addr-by-name', 'mymaster'))
        if ($reply.Count -ne 2 -or -not $redisServices.ContainsKey($reply[0]) -or
            $reply[1] -ne '6379' -or $reply[0] -eq $PreviousAddress -or
            ($candidate -and $candidate -ne $reply[0])) {
            return
        }
        $candidate = $reply[0]
    }

    if ($candidate) {
        $role = @(Read-Redis $redisServices[$candidate] 6379 @('ROLE'))
        if ($role.Count -gt 0 -and $role[0] -eq 'master') {
            $candidate
        }
    }
}

function Wait-ForResult {
    param([string]$Description, [int]$TimeoutSeconds, [scriptblock]$Probe,
        [System.Diagnostics.Stopwatch]$Clock = [System.Diagnostics.Stopwatch]::StartNew())

    while ($Clock.Elapsed.TotalSeconds -lt $TimeoutSeconds) {
        $result = & $Probe
        if ($Clock.Elapsed.TotalSeconds -ge $TimeoutSeconds) { break }
        if ($result) { return $result }
        Start-Sleep -Milliseconds 250
    }
    throw "$Description was not verified within $TimeoutSeconds seconds."
}

function Stop-TestService {
    param([string]$Service)
    # Track it before issuing stop, so a partial failure is cleaned up too.
    $stoppedServices.Add($Service)
    Invoke-Compose -Arguments @('stop', '-t', '1', $Service)
}

function Start-TestService {
    param([string]$Service)
    Invoke-Compose -Arguments @('start', $Service)
    [void]$stoppedServices.Remove($Service)
}

function Wait-Replicated {
    param([string]$Service, [string]$PrimaryAddress)
    [void](Wait-ForResult "$Service replicating from $PrimaryAddress" $RecoveryTimeoutSeconds {
        $role = @(Read-Redis $Service 6379 @('ROLE'))
        $role.Count -ge 4 -and $role[0] -eq 'slave' -and
            $role[1] -eq $PrimaryAddress -and $role[2] -eq '6379' -and $role[3] -eq 'connected'
    })
}

function Invoke-AppRequest {
    param([string]$Method, [string]$Path, [hashtable]$Body, [string]$Token)
    $request = [System.Net.Http.HttpRequestMessage]::new(
        [System.Net.Http.HttpMethod]::new($Method), "$origin$Path")
    try {
        if ($Body) {
            $json = $Body | ConvertTo-Json -Compress
            $request.Content = [System.Net.Http.StringContent]::new(
                $json, [System.Text.Encoding]::UTF8, 'application/json')
        }
        if ($Token) {
            $request.Headers.Authorization = [System.Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer', $Token)
        }
        $response = $http.SendAsync($request).GetAwaiter().GetResult()
        try {
            [pscustomobject]@{
                Status = [int]$response.StatusCode
                Location = [string]$response.Headers.Location
                Body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
            }
        } finally {
            $response.Dispose()
        }
    } finally {
        $request.Dispose()
    }
}

function Test-AppFlow {
    param([string]$Token, [string]$Email, [string]$ShortCode, [string]$Target)
    try {
        $me = Invoke-AppRequest GET '/api/v1/auth/me' -Token $Token
        if ($me.Status -ne 200 -or ($me.Body | ConvertFrom-Json).email -ne $Email) {
            return $false
        }
        $redirect = Invoke-AppRequest GET "/$ShortCode"
        return ($redirect.Status -eq 302 -and $redirect.Location -ceq $Target)
    } catch {
        # Temporary HTTP/connection errors are expected during failover.
        return $false
    }
}

function Invoke-FailoverScenario {
    param([string]$Name, [string[]]$ActiveSentinels, [string]$Token,
        [string]$Email, [string]$ShortCode, [string]$Target)

    $oldAddress = Wait-ForResult 'Agreement on the current primary' $RecoveryTimeoutSeconds {
        Get-AgreedPrimary $ActiveSentinels
    }
    $oldService = $redisServices[$oldAddress]
    $clock = [System.Diagnostics.Stopwatch]::StartNew()
    Stop-TestService $oldService

    $newAddress = Wait-ForResult "$Name promotion away from $oldAddress" $FailoverTimeoutSeconds {
        Get-AgreedPrimary $ActiveSentinels $oldAddress
    } -Clock $clock
    $promotionSeconds = $clock.Elapsed.TotalSeconds

    [void](Wait-ForResult "$Name signed-in request and short-link redirect through Nginx" $RecoveryTimeoutSeconds {
        Test-AppFlow $Token $Email $ShortCode $Target
    })
    Write-Host ('{0}: {1} -> {2}; promotion verified at {3:N1}s, app checks passed at {4:N1}s.' -f
        $Name, $oldAddress, $newAddress, $promotionSeconds, $clock.Elapsed.TotalSeconds)

    Start-TestService $oldService
    Wait-Replicated $oldService $newAddress
    $newAddress
}

Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    if (-not $RedisPassword) { $RedisPassword = $env:REDIS_PASSWORD }
    if (-not $RedisPassword -and (Test-Path '.env')) {
        $line = Get-Content '.env' | Where-Object { $_ -match '^REDIS_PASSWORD=' } | Select-Object -First 1
        if ($line) { $RedisPassword = ($line -split '=', 2)[1].Trim() }
    }
    if (-not $RedisPassword) {
        throw 'REDIS_PASSWORD is required. Set it in .env or pass -RedisPassword.'
    }

    Invoke-Compose -Arguments @('up', '-d', 'zookeeper1', 'sentinel-1', 'sentinel-2', 'sentinel-3', 'nginx')
    [void](Wait-ForResult 'Sentinel and Redis readiness' $RecoveryTimeoutSeconds { Get-AgreedPrimary $sentinels })

    Add-Type -AssemblyName System.Net.Http
    $handler = [System.Net.Http.HttpClientHandler]::new()
    $handler.AllowAutoRedirect = $false
    $handler.UseProxy = $false
    $http = [System.Net.Http.HttpClient]::new($handler)
    $http.Timeout = [TimeSpan]::FromSeconds(3)

    [void](Wait-ForResult 'Nginx routing to the application' $RecoveryTimeoutSeconds {
        try { (Invoke-AppRequest GET '/api/v1/auth/me').Status -in @(401, 403) }
        catch { $false }
    })

    $email = "sentinel-$([guid]::NewGuid().ToString('N'))@example.com"
    $password = [guid]::NewGuid().ToString('N')
    $target = 'https://example.com/sentinel-test'
    $register = Invoke-AppRequest POST '/api/v1/auth/register' -Body @{
        email = $email; password = $password; displayName = 'Sentinel Test'
    }
    if ($register.Status -ne 201) { throw "Test signup returned HTTP $($register.Status)." }

    $login = Invoke-AppRequest POST '/api/v1/auth/login' -Body @{ email = $email; password = $password }
    if ($login.Status -ne 200) { throw "Test login returned HTTP $($login.Status)." }
    $token = ($login.Body | ConvertFrom-Json).accessToken
    if (-not $token) { throw 'Test login did not return an access token.' }

    $created = Invoke-AppRequest POST '/api/v1/url' -Token $token -Body @{
        name = 'Sentinel failover test'; url = $target
    }
    if ($created.Status -ne 200) { throw "Test link creation returned HTTP $($created.Status)." }
    $shortCode = ($created.Body | ConvertFrom-Json).shortCode
    if ($shortCode -cnotmatch '\A[A-Za-z0-9]+\z') { throw 'Test link creation did not return a valid short code.' }

    if (-not (Test-AppFlow $token $email $shortCode $target)) {
        throw 'The signed-in request and expected redirect must pass before injecting faults.'
    }

    $primary = Invoke-FailoverScenario 'Primary stopped' $sentinels $token $email $shortCode $target

    # Either replica could have won the election; never stop the elected primary here.
    $replicaAddresses = @($redisServices.Keys | Where-Object { $_ -ne $primary } | Sort-Object)
    $stoppedReplica = $redisServices[$replicaAddresses[0]]
    $remainingReplica = $redisServices[$replicaAddresses[1]]
    Wait-Replicated $stoppedReplica $primary
    Wait-Replicated $remainingReplica $primary
    Stop-TestService $stoppedReplica
    Wait-Replicated $remainingReplica $primary
    if ((Get-AgreedPrimary $sentinels) -ne $primary -or -not (Test-AppFlow $token $email $shortCode $target)) {
        throw 'Stopping a replica changed the primary or broke the application checks.'
    }
    Start-TestService $stoppedReplica
    Wait-Replicated $stoppedReplica $primary

    Stop-TestService 'sentinel-3'
    [void](Invoke-FailoverScenario 'Primary stopped with Sentinel 3 down' @('sentinel-1', 'sentinel-2') $token $email $shortCode $target)
    Start-TestService 'sentinel-3'
    [void](Wait-ForResult 'Agreement after restoring all Sentinels' $RecoveryTimeoutSeconds { Get-AgreedPrimary $sentinels })

    Write-Host 'Redis Sentinel failover scenarios passed.'
} finally {
    try {
        foreach ($service in $stoppedServices.ToArray()) {
            try { Start-TestService $service }
            catch { Write-Warning "Could not restart $service; run docker compose start $service." }
        }
    } finally {
        if ($http) { $http.Dispose() }
        Pop-Location
    }
}
[CmdletBinding()]
param(
    [string]$Since = '30m',
    [string]$OutputPath,
    [int]$MaxErrorLines = 50
)

$ErrorActionPreference = 'Stop'
$containers = @(
    'url-shortner-1',
    'url-shortner-2',
    'url-shortner-3',
    'url-shortner-4',
    'url-shortner-5'
)
$logDirectory = Join-Path $PSScriptRoot 'logs'

if ([string]::IsNullOrWhiteSpace($OutputPath)) {
    $fileName = 'app-logs-{0}.log' -f (Get-Date -Format 'yyyyMMdd-HHmmss')
    $OutputPath = Join-Path $logDirectory $fileName
}
elseif (-not [System.IO.Path]::IsPathRooted($OutputPath)) {
    $repositoryRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
    $OutputPath = Join-Path $repositoryRoot $OutputPath
}

$outputDirectory = Split-Path -Parent $OutputPath
New-Item -ItemType Directory -Path $outputDirectory -Force | Out-Null
$collectedLogs = New-Object 'System.Collections.Generic.List[string]'

foreach ($container in $containers) {
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $status = & docker inspect --format '{{.State.Status}}' $container 2>&1
        $inspectExitCode = $LASTEXITCODE
        $containerLogs = & docker logs --since $Since --timestamps $container 2>&1
        $logsExitCode = $LASTEXITCODE
    }
    finally {
        $ErrorActionPreference = $previousErrorActionPreference
    }

    if ($inspectExitCode -ne 0) {
        throw "Cannot inspect container '$container'. Make sure the Compose stack is running."
    }

    $collectedLogs.Add("===== $container ($status), last $Since =====")
    if ($logsExitCode -ne 0) {
        throw "Failed to collect logs from container '$container'."
    }

    foreach ($line in $containerLogs) {
        $collectedLogs.Add([string]$line)
    }
}

$collectedLogs.ToArray() | Set-Content -LiteralPath $OutputPath -Encoding UTF8
Write-Output "Collected app1-app5 logs: $OutputPath"

$errorLines = @(Select-String -LiteralPath $OutputPath -Pattern 'Duplicate entry|ErrorCode:\s*1062|SQLState:\s*23000|DataIntegrityViolationException|SQLIntegrityConstraintViolationException')
if ($errorLines) {
    Write-Output ("Matching database constraint errors ({0} total; showing up to {1}):" -f $errorLines.Count, $MaxErrorLines)
    $errorLines | Select-Object -First $MaxErrorLines | ForEach-Object { Write-Output $_.Line }
}
else {
    Write-Output "No matching database/application errors found in the last $Since."
}

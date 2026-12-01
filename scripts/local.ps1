#Requires -Version 5.1
param(
    [ValidateSet('Start', 'Stop')]
    [string] $Action = 'Start',
    [ValidateRange(1024, 65529)]
    [int] $PortBase = 18080,
    [string] $RunDir = ''
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
if (-not $RunDir) { $RunDir = Join-Path $root 'var/cluster' }
$RunDir = [IO.Path]::GetFullPath($RunDir)
$processFile = Join-Path $RunDir 'processes.json'

function Find-OwnedProcess($entry) {
    $process = Get-Process -Id $entry.Id -ErrorAction SilentlyContinue
    if ($process -and $process.ProcessName -eq 'java' -and
        [string]$process.StartTime.ToUniversalTime().Ticks -eq $entry.StartTicks) {
        return $process
    }
}

function Stop-OwnedProcesses($entries) {
    foreach ($entry in $entries) {
        $process = Find-OwnedProcess $entry
        if ($process) {
            Stop-Process -InputObject $process -ErrorAction SilentlyContinue
            $process.WaitForExit(3000) | Out-Null
        }
    }
}

$previous = @()
if (Test-Path -LiteralPath $processFile) {
    $previous = Get-Content -Raw -LiteralPath $processFile | ConvertFrom-Json
}
if ($Action -eq 'Stop') {
    Stop-OwnedProcesses $previous
    if (Test-Path -LiteralPath $processFile) {
        Set-Content -LiteralPath $processFile -Value '[]'
    }
    Write-Host "Local cluster stopped. Logs and data are in $RunDir."
    return
}

foreach ($entry in $previous) {
    if (Find-OwnedProcess $entry) { throw "A cluster is already running in $RunDir." }
}

$services = [ordered]@{
    'broker-mock' = 6
    'catalog-service' = 1
    'inventory-service' = 2
    'pickup-service' = 4
    'notification-service' = 5
    'booking-service' = 3
    'gateway' = 0
}

$java = (Get-Command java -CommandType Application | Select-Object -First 1).Source
$jars = @{}
foreach ($service in $services.Keys) {
    $jar = Join-Path $root "services/$service/target/$service-1.0.0.jar"
    if (-not (Test-Path -LiteralPath $jar)) { throw "Missing $jar. Run 'mvn verify' first." }
    $jars[$service] = $jar
}
$logDir = Join-Path $RunDir 'logs'
[IO.Directory]::CreateDirectory($logDir) | Out-Null

$environment = @{
    RENTAL_PORT_BASE = [string]$PortBase
    RENTAL_DATA_DIR = Join-Path $RunDir 'data'
    RENTAL_GATEWAY_TOKEN = [guid]::NewGuid().ToString('N')
    RENTAL_SERVICE_TOKEN = [guid]::NewGuid().ToString('N')
}
$oldEnvironment = @{}
$started = [System.Collections.Generic.List[object]]::new()

try {
    foreach ($name in $environment.Keys) {
        $oldEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process')
        [Environment]::SetEnvironmentVariable($name, $environment[$name], 'Process')
    }

    foreach ($service in $services.Keys) {
        $jarArgument = '"' + $jars[$service] + '"'
        $process = Start-Process -FilePath $java -ArgumentList @('-Xms24m', '-Xmx128m', '-jar', $jarArgument) `
            -WorkingDirectory $root -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $logDir "$service.log") `
            -RedirectStandardError (Join-Path $logDir "$service.err.log")
        $started.Add([pscustomobject]@{
            Name = $service
            Id = $process.Id
            StartTicks = [string]$process.StartTime.ToUniversalTime().Ticks
        })
        ConvertTo-Json -InputObject @($started.ToArray()) | Set-Content -LiteralPath $processFile
    }

    $pending = @($services.Keys)
    $deadline = (Get-Date).AddSeconds(50)
    while ($pending.Count -and (Get-Date) -lt $deadline) {
        $pending = @(foreach ($service in $pending) {
            $entry = $started | Where-Object Name -eq $service
            if (-not (Find-OwnedProcess $entry)) { throw "$service stopped. Check $logDir." }
            $port = $PortBase + $services[$service]
            try {
                Invoke-WebRequest "http://127.0.0.1:$port/health" -UseBasicParsing -TimeoutSec 1 | Out-Null
            } catch {
                $service
            }
        })
        if ($pending.Count) { Start-Sleep -Milliseconds 250 }
    }
    if ($pending.Count) { throw "Startup timed out for $($pending -join ', '). Check $logDir." }
    Write-Host "Gateway is ready at http://127.0.0.1:$PortBase. Logs: $logDir"
} catch {
    Stop-OwnedProcesses $started
    throw
} finally {
    foreach ($name in $oldEnvironment.Keys) {
        [Environment]::SetEnvironmentVariable($name, $oldEnvironment[$name], 'Process')
    }
}

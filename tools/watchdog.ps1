# Keep the local workspace alive: Docker Desktop -> containers -> CMS service -> health probe.
#
# Installed as a logon scheduled task by tools\install-autostart.ps1, but also safe to run by hand:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\watchdog.ps1 -Once
#
# The loop is intentionally simple: check health, restart the dependencies or the JVM when needed,
# and log every state transition. It does not touch data and does not need database credentials.

param(
    [int]$IntervalSeconds = 60,
    [switch]$Once,
    [string]$Launcher = "Start-LocalCms-MySql.vbs"
)

$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root "log"
if (-not (Test-Path $logDir)) { New-Item -ItemType Directory -Force -Path $logDir | Out-Null }
$logFile = Join-Path $logDir "watchdog.log"
if ((Test-Path $logFile) -and ((Get-Item $logFile).Length -gt 5MB)) {
    Move-Item $logFile ($logFile + ".old") -Force
}

function Write-Watchdog([string]$message) {
    $line = "{0}  {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $message
    Add-Content -Path $logFile -Value $line -Encoding UTF8
    Write-Host $line
}

function Test-Docker {
    docker info --format "{{.ServerVersion}}" 2>$null | Out-Null
    return ($LASTEXITCODE -eq 0)
}

function Ensure-Docker {
    if (Test-Docker) { return $true }
    $desktop = Join-Path $env:LOCALAPPDATA "Programs\DockerDesktop\frontend\Docker Desktop.exe"
    if (-not (Test-Path $desktop)) {
        $desktop = Join-Path $env:ProgramFiles "Docker\Docker\Docker Desktop.exe"
    }
    if (-not (Test-Path $desktop)) {
        Write-Watchdog "docker engine unavailable and Docker Desktop not found"
        return $false
    }
    Write-Watchdog "docker engine stopped; starting Docker Desktop"
    Start-Process -FilePath $desktop -WindowStyle Minimized
    for ($i = 0; $i -lt 90; $i++) {
        Start-Sleep -Seconds 2
        if (Test-Docker) { Write-Watchdog "docker engine ready"; return $true }
    }
    Write-Watchdog "docker engine still unavailable after 180s"
    return $false
}

function Test-ContainerReady([string]$name, [string]$readyCommand) {
    $running = docker ps --format "{{.Names}}" 2>$null | Where-Object { $_ -eq $name }
    if (-not $running) { return $false }
    docker exec $name sh -lc $readyCommand 2>$null | Out-Null
    return ($LASTEXITCODE -eq 0)
}

function Ensure-Container([string]$name, [string]$readyCommand, [int]$seconds = 120) {
    if (Test-ContainerReady $name $readyCommand) { return $true }
    Write-Watchdog "container $name is not ready; starting it"
    docker start $name 2>$null | Out-Null
    for ($i = 0; $i -lt $seconds; $i++) {
        Start-Sleep -Seconds 2
        if (Test-ContainerReady $name $readyCommand) {
            Write-Watchdog "container $name ready"
            return $true
        }
    }
    Write-Watchdog "container $name not ready after ${seconds}s"
    return $false
}

function Test-App {
    try {
        $response = Invoke-WebRequest -Uri "http://127.0.0.1:9901/health" -UseBasicParsing -TimeoutSec 5
        return ($response.StatusCode -eq 200)
    } catch {
        return $false
    }
}

function Stop-StaleApp {
    $stale = Get-CimInstance Win32_Process -Filter "Name='javaw.exe'" -ErrorAction SilentlyContinue |
        Where-Object { $_.CommandLine -like "*afs-cms*.jar*" }
    foreach ($process in $stale) {
        Write-Watchdog "stopping stale CMS process pid=$($process.ProcessId)"
        try { Stop-Process -Id $process.ProcessId -Force -ErrorAction SilentlyContinue } catch { }
    }
}

function Ensure-App {
    if (Test-App) { return $true }
    Write-Watchdog "CMS health check failed; restarting"
    Stop-StaleApp
    Start-Sleep -Seconds 2
    $launcherPath = Join-Path $root $Launcher
    if (-not (Test-Path $launcherPath)) {
        Write-Watchdog "launcher not found: $launcherPath"
        return $false
    }
    Start-Process -FilePath "wscript.exe" -ArgumentList ('"' + $launcherPath + '"') -WorkingDirectory $root
    for ($i = 0; $i -lt 60; $i++) {
        Start-Sleep -Seconds 2
        if (Test-App) {
            Write-Watchdog "CMS restarted and healthy"
            return $true
        }
    }
    Write-Watchdog "CMS did not become healthy after 120s"
    return $false
}

# Single instance: a second watchdog exits immediately.
$mutex = New-Object System.Threading.Mutex($false, "Global\AFS-CMS-Watchdog")
$acquired = $false
try {
    try { $acquired = $mutex.WaitOne(0) } catch [System.Threading.AbandonedMutexException] { $acquired = $true }
    if (-not $acquired) { exit 0 }

    Write-Watchdog "watchdog started (pid=$PID, interval=${IntervalSeconds}s)"
    do {
        $dockerOk = Ensure-Docker
        if ($dockerOk) {
            $mysqlOk = Ensure-Container "afs-mysql" "mysqladmin ping --silent"
            $pgOk = Ensure-Container "afs-pgvector" "pg_isready -U postgres -d afs_vectors"
            if ($mysqlOk -and $pgOk) { Ensure-App | Out-Null }
            else { Write-Watchdog "dependencies not ready; skipping app check" }
        }
        if ($Once) { break }
        Start-Sleep -Seconds $IntervalSeconds
    } while ($true)
} finally {
    if ($acquired) { try { $mutex.ReleaseMutex() } catch { } }
    $mutex.Dispose()
}

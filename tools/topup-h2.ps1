# Daily H2 fallback sync.
#
# MySQL is the primary database and its daemon top-up runs every 30 minutes. This task keeps the
# H2 fallback in step with it:
#   1. Preferred: mirror MySQL -> H2 (tools\sync-mysql-to-h2.ps1), so both engines hold exactly
#      the same campaigns, articles, feedback, report rows and observations.
#   2. Fallback when MySQL is down: open H2 in a one-shot Spring Boot run and apply the same daily
#      top-up, random 3-30 day history growth and campaign/article/feedback additions itself.
#
# Scheduled task: AFS-CMS-H2-TopUp (daily 00:45, see tools\install-autostart.ps1).
# Skip if the H2 app itself is already serving on 9901 (it runs the same top-up in-process).

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root "log"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$runLog = Join-Path $logDir "h2-topup-run.log"
function Write-Log([string]$Message) {
    $line = "{0}  {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Message
    Write-Host $line
    Add-Content -Path (Join-Path $logDir "h2-topup.log") -Value $line -Encoding UTF8
}

# H2 app already running? Its built-in top-up covers H2; do not open the file concurrently.
$h2App = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" |
    Where-Object {
        $_.CommandLine -like "*afs-cms*.jar*" -and $_.CommandLine -like "*profiles.active=local-cms*" -and
        $_.CommandLine -notlike "*mysql*"
    } | Select-Object -First 1
if ($h2App) {
    Write-Log "H2 app is running (pid $($h2App.ProcessId)); its in-process top-up covers the fallback database"
    exit 0
}

$mutex = New-Object System.Threading.Mutex($false, "Global\AFS-CMS-H2-TopUp")
if (-not $mutex.WaitOne(0)) {
    Write-Log "Another H2 top-up is already running; skipping"
    exit 0
}
try {
    # Preferred path: mirror the live MySQL workspace into the H2 fallback file.
    $mirror = Join-Path $PSScriptRoot "sync-mysql-to-h2.ps1"
    if (Test-Path $mirror) {
        Write-Log "Trying MySQL -> H2 mirror first"
        & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $mirror
        $mirrorExit = $LASTEXITCODE
        if ($mirrorExit -eq 0) {
            Write-Log "H2 fallback mirrored from MySQL; done"
            return
        }
        if ($mirrorExit -eq 3) {
            Write-Log "H2 mirror skipped (H2 in use or copy failed); trying one-shot self top-up"
        } else {
            Write-Log "MySQL unavailable (exit $mirrorExit); running H2 self top-up"
        }
    }

    $jar = Get-ChildItem -Path $root -Filter "afs-cms*.jar" -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $jar) {
        foreach ($candidate in @((Join-Path $root "target\afs-cms.jar"), (Join-Path $root "dist\afs-cms-20261203.jar"))) {
            if (Test-Path $candidate) { $jar = Get-Item $candidate; break }
        }
    }
    if (-not $jar) { throw "afs-cms jar not found under $root" }

    $javaHome = $env:JAVA_HOME
    if (-not $javaHome) {
        $javaHome = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -like "*17*" } | Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $javaHome) { throw "JDK 17 not found; set JAVA_HOME" }
    $java = Join-Path $javaHome "bin\java.exe"

    $h2LogDir = Join-Path $root "log-h2topup"
    New-Item -ItemType Directory -Force -Path $h2LogDir | Out-Null
    $args = @(
        "-Xmx900m", "-jar", $jar.FullName,
        "--spring.profiles.active=local-cms",
        "--server.port=0",
        "--log.dir=$h2LogDir",
        "--afs.rag.vector-store=memory",
        "--afs.workspace.topup-only=true"
    )
    Write-Log "Starting H2 one-shot top-up: $($jar.Name)"
    Push-Location $root
    try {
        & $java @args *> $runLog
        $exitCode = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($exitCode -ne 0) {
        throw "H2 top-up exited with code $exitCode; see log\h2-topup-run.log and log-h2topup"
    }
    $growth = @()
    if (Test-Path $runLog) {
        $growth = Select-String -Path $runLog -Pattern "Daily data growth|Data top-up:" -ErrorAction SilentlyContinue |
            Select-Object -Last 3 | ForEach-Object { $_.Line }
    }
    Write-Log "H2 top-up finished"
    foreach ($line in $growth) { Write-Log "  $line" }
} finally {
    $mutex.ReleaseMutex()
    $mutex.Dispose()
}

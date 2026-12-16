# Daily H2 fallback sync.
#
# MySQL is the primary database and its daemon top-up runs every 30 minutes. H2 is the fallback
# workspace; this script opens it in a one-shot Spring Boot run, applies the same daily top-up and
# the same random 3-30 days of historical growth, then exits. The two engines use the same
# deterministic growth rule, so they stay aligned.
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

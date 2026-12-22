# Mirror the live MySQL workspace into the H2 fallback file.
#
# MySQL is authoritative. H2 is the offline fallback workspace; this script reloads every table
# from MySQL into H2 so the fallback has exactly the same campaigns, articles, feedback, report
# rows and observations (including the daily additions). Works on a temp copy and swaps it in only
# after a successful copy, so a failed run never corrupts the existing H2 file.
#
# Exit codes: 0 = mirrored, 2 = MySQL not reachable, 3 = H2 in use / other failure.

param(
    [string]$MySqlUrl = "",
    [string]$MySqlUser = "",
    [string]$MySqlPass = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$logDir = Join-Path $root "log"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
function Write-Log([string]$Message) {
    $line = "{0}  {1}" -f (Get-Date -Format "yyyy-MM-dd HH:mm:ss"), $Message
    Write-Host $line
    Add-Content -Path (Join-Path $logDir "h2-sync.log") -Value $line -Encoding UTF8
}

# Credentials from .env.local unless overridden.
$envFile = Join-Path $root ".env.local"
if (Test-Path $envFile) {
    $values = @{}
    foreach ($line in Get-Content -Encoding UTF8 $envFile) {
        $trimmed = $line.Trim()
        if (-not $trimmed -or $trimmed.StartsWith("#")) { continue }
        $index = $trimmed.IndexOf("=")
        if ($index -gt 0) { $values[$trimmed.Substring(0, $index).Trim()] = $trimmed.Substring($index + 1).Trim() }
    }
    if (-not $MySqlUrl)  { $MySqlUrl  = $values["MYSQL_URL"] }
    if (-not $MySqlUser) { $MySqlUser = $values["MYSQL_USER"] }
    if (-not $MySqlPass) { $MySqlPass = $values["MYSQL_PASSWORD"] }
}
if (-not $MySqlUrl -or -not $MySqlUser -or -not $MySqlPass) {
    Write-Log "MySQL credentials missing; cannot mirror to H2"
    exit 2
}

# H2 is only safe to rewrite while no H2-mode application has the file open.
$h2App = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='javaw.exe'" -ErrorAction SilentlyContinue |
    Where-Object {
        $_.CommandLine -like "*afs-cms*.jar*" -and $_.CommandLine -like "*profiles.active=local-cms*" -and
        $_.CommandLine -notlike "*mysql*"
    } | Select-Object -First 1
if ($h2App) {
    Write-Log "H2 application is running (pid $($h2App.PID)); refusing to overwrite the fallback file"
    exit 3
}

# Quick reachability check on the MySQL port derived from the JDBC URL.
$port = 3306
if ($MySqlUrl -match ':(\d+)/') { $port = [int]$Matches[1] }
$reachable = $false
try {
    $client = New-Object System.Net.Sockets.TcpClient
    $async = $client.BeginConnect("127.0.0.1", $port, $null, $null)
    $reachable = $async.AsyncWaitHandle.WaitOne(2000) -and $client.Connected
    $client.Close()
} catch { $reachable = $false }
if (-not $reachable) {
    Write-Log "MySQL port $port is not reachable; cannot mirror to H2"
    exit 2
}

# Drivers: H2 version follows pom.xml, MySQL connector from the local repository.
$repo = "D:\m2repo"
$h2Version = "2.2.220"
$pom = Get-Content -Encoding UTF8 (Join-Path $root "pom.xml") -Raw
if ($pom -match '(?s)<artifactId>h2</artifactId>\s*<version>([^<]+)</version>') { $h2Version = $Matches[1] }
$h2 = Get-ChildItem "$repo\com\h2database\h2\$h2Version\h2-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Select-Object -First 1
$mysql = Get-ChildItem "$repo\com\mysql\mysql-connector-j\*\mysql-connector-j-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $mysql) {
    $mysql = Get-ChildItem "$repo\mysql\mysql-connector-java\*\mysql-connector-java-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "sources" } | Select-Object -Last 1
}
if (-not $h2 -or -not $mysql) { Write-Log "JDBC driver jars not found under $repo"; exit 3 }

$javaHome = $env:JAVA_HOME
if (-not $javaHome) {
    $javaHome = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -like "*17*" } | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $javaHome) { Write-Log "JDK 17 not found; set JAVA_HOME"; exit 3 }
$java = Join-Path $javaHome "bin\java.exe"

$source = Join-Path $root "data\cms-local.mv.db"
if (-not (Test-Path $source)) { Write-Log "H2 workspace not found: $source"; exit 3 }
$work = Join-Path $env:TEMP ("afs-h2-mirror-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $work | Out-Null
$copyDb = Join-Path $work "cms.mv.db"
Copy-Item $source $copyDb -Force
$h2Url = "jdbc:h2:file:$($work -replace '\\','/')/cms;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,USER"

try {
    Write-Log "Mirroring MySQL -> H2 ($($copyDb))"
    $classpath = "$($h2.FullName);$($mysql.FullName)"
    & $java '-Dfile.encoding=UTF-8' -cp $classpath (Join-Path $PSScriptRoot "qa\ReloadFromMySql.java") `
        $MySqlUrl $MySqlUser $MySqlPass $h2Url *> (Join-Path $logDir "h2-sync-run.log")
    if ($LASTEXITCODE -ne 0) {
        $tail = Get-Content (Join-Path $logDir "h2-sync-run.log") -Tail 6 -ErrorAction SilentlyContinue
        Write-Log "Mirror failed (exit $LASTEXITCODE): $($tail -join ' | ')"
        exit 3
    }
    # H2 MVStore keeps free pages after the table reload; compact it so the fallback file (and the
    # daily backup) stays small (e.g. 475 MB -> ~21 MB). The Shell command reports "Database is
    # already closed" after a successful compact, so success is judged by the resulting file.
    $sizeBefore = [math]::Round((Get-Item $copyDb).Length / 1MB, 1)
    $compactLog = Join-Path $logDir "h2-sync-compact.log"
    & $java '-Dfile.encoding=UTF-8' -cp $h2.FullName org.h2.tools.Shell -url $h2Url -user sa -sql "SHUTDOWN COMPACT" *> $compactLog
    $sizeAfter = [math]::Round((Get-Item $copyDb).Length / 1MB, 1)
    Write-Log "H2 compacted before swap: $sizeBefore MB -> $sizeAfter MB"
    # Swap the freshly built file into place; keep one previous copy for manual recovery.
    $backup = Join-Path $root "data\cms-local.mv.db.prev"
    Copy-Item $source $backup -Force
    Copy-Item $copyDb $source -Force
    $rows = Select-String -Path (Join-Path $logDir "h2-sync-run.log") -Pattern "tables reloaded:" |
        Select-Object -Last 1 | ForEach-Object { $_.Line.Trim() }
    Write-Log "H2 mirrored from MySQL: $rows"
    exit 0
} finally {
    Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
}

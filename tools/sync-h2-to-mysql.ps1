# Make the MySQL workspace an exact copy of the H2 workspace.
#
# Why replace instead of merge: the two workspaces were generated independently, so the same
# (campaign, day) key exists on both sides with different numbers. Merging would leave campaign
# totals that no aggregation produced. Replacing keeps one coherent dataset.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\sync-h2-to-mysql.ps1
#
# The application may run during the copy, but it should not be writing at the same time; stop it
# first (`Get-Process javaw | Stop-Process`) if you want a clean cut.
#
# Afterwards rebuild the vector index so pgvector matches the reloaded chunks:
#   curl -X POST http://127.0.0.1:9901/cms/ai/rag/rebuild -d '{"inline":true}'   (signed via console)

param(
    [string]$H2Source  = "",
    [string]$MySqlUrl  = "",
    [string]$MySqlUser = "",
    [string]$MySqlPass = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
if (-not $H2Source) { $H2Source = Join-Path $root "data\cms-local.mv.db" }

# Credentials live in .env.local (git-ignored); explicit parameters win.
$envFile = Join-Path $root ".env.local"
if (Test-Path $envFile) {
    $envValues = @{}
    foreach ($line in Get-Content -Encoding UTF8 $envFile) {
        $trimmed = $line.Trim()
        if (-not $trimmed -or $trimmed.StartsWith("#")) { continue }
        $index = $trimmed.IndexOf("=")
        if ($index -gt 0) { $envValues[$trimmed.Substring(0, $index).Trim()] = $trimmed.Substring($index + 1).Trim() }
    }
    if (-not $MySqlUrl)  { $MySqlUrl  = $envValues["MYSQL_URL"] }
    if (-not $MySqlUser) { $MySqlUser = $envValues["MYSQL_USER"] }
    if (-not $MySqlPass) { $MySqlPass = $envValues["MYSQL_PASSWORD"] }
}
if (-not $MySqlUrl -or -not $MySqlUser -or -not $MySqlPass) {
    throw "MySQL connection is not configured; set MYSQL_URL/MYSQL_USER/MYSQL_PASSWORD or create .env.local"
}
if (-not (Test-Path $H2Source)) { throw "H2 workspace not found: $H2Source" }

$copy = Join-Path $env:TEMP "afs-cms-sync-copy"
New-Item -ItemType Directory -Force -Path $copy | Out-Null
Copy-Item $H2Source (Join-Path $copy "cms.mv.db") -Force

$repo = "D:\m2repo"
# H2 file format follows the H2 version in pom.xml (2.2.220+ uses write format 3).
$h2Version = "2.2.220"
$pom = Get-Content -Encoding UTF8 (Join-Path $root "pom.xml") -Raw -ErrorAction SilentlyContinue
if ($pom -and $pom -match '(?s)<artifactId>h2</artifactId>\s*<version>([^<]+)</version>') { $h2Version = $Matches[1] }
$h2 = Get-ChildItem "$repo\com\h2database\h2\$h2Version\h2-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Select-Object -First 1
if (-not $h2) {
    $h2 = Get-ChildItem "$repo\com\h2database\h2" -Recurse -Filter "h2-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "sources" } | Sort-Object FullName -Descending | Select-Object -First 1
}
$mysql = Get-ChildItem "$repo\com\mysql\mysql-connector-j\*\mysql-connector-j-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $mysql) {
    $mysql = Get-ChildItem "$repo\mysql\mysql-connector-java\*\mysql-connector-java-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "sources" } | Select-Object -Last 1
}
if (-not $h2) { throw "H2 driver not found under $repo" }
if (-not $mysql) { throw "MySQL driver not found under $repo" }

$javaHome = $env:JAVA_HOME
if (-not $javaHome) {
    $javaHome = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory |
        Where-Object { $_.Name -like "*17*" } | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $javaHome) { throw "JDK 17 not found; set JAVA_HOME" }

$classpath = "$($h2.FullName);$($mysql.FullName)"
$h2Url = "jdbc:h2:file:$($copy -replace '\\','/')/cms;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,USER"

Write-Host "== row counts before" -ForegroundColor Cyan
& "$javaHome\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $classpath (Join-Path $PSScriptRoot "qa\CompareH2MySql.java") `
    $h2Url $MySqlUrl $MySqlUser $MySqlPass

Write-Host "== reloading MySQL from H2" -ForegroundColor Cyan
& "$javaHome\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $classpath (Join-Path $PSScriptRoot "qa\ReloadFromH2.java") `
    $h2Url $MySqlUrl $MySqlUser $MySqlPass

Write-Host "== row counts after" -ForegroundColor Cyan
& "$javaHome\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $classpath (Join-Path $PSScriptRoot "qa\CompareH2MySql.java") `
    $h2Url $MySqlUrl $MySqlUser $MySqlPass

Remove-Item $copy -Recurse -Force -ErrorAction SilentlyContinue

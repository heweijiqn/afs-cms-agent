# Cross-engine parity check: H2 snapshot vs MySQL live database.
#
# Verifies:
#   1. The generated MySQL DDL matches the H2 schema files (tools/generate-mysql-ddl.py --check).
#   2. Table sets and column sets match.
#   3. Seeded/core table row counts match (runtime tables such as traces/eval runs are informational).
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\check-db-parity.ps1
#
# The H2 file is copied to a temp directory before opening, so it works while the MySQL app is
# running. Stop the H2-mode app first if you want to parity-check a live H2 write.

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$h2Source = Join-Path $root "data\cms-local.mv.db"
if (-not (Test-Path $h2Source)) { throw "H2 workspace not found: $h2Source" }

# 1) DDL freshness
python (Join-Path $root "tools\generate-mysql-ddl.py") --check
if ($LASTEXITCODE -ne 0) { throw "MySQL DDL is stale; run: python tools\generate-mysql-ddl.py" }

# 2) credentials
$envFile = Join-Path $root ".env.local"
$values = @{}
if (Test-Path $envFile) {
    foreach ($line in Get-Content -Encoding UTF8 $envFile) {
        $trimmed = $line.Trim()
        if (-not $trimmed -or $trimmed.StartsWith("#")) { continue }
        $index = $trimmed.IndexOf("=")
        if ($index -gt 0) { $values[$trimmed.Substring(0, $index).Trim()] = $trimmed.Substring($index + 1).Trim() }
    }
}
$url = if ($env:MYSQL_URL) { $env:MYSQL_URL } else { $values["MYSQL_URL"] }
$user = if ($env:MYSQL_USER) { $env:MYSQL_USER } else { $values["MYSQL_USER"] }
$pass = if ($env:MYSQL_PASSWORD) { $env:MYSQL_PASSWORD } else { $values["MYSQL_PASSWORD"] }
if (-not $url -or -not $user -or -not $pass) { throw "MySQL credentials missing; create .env.local from .env.example" }

$snap = Join-Path $env:TEMP ("afs-parity-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Force -Path $snap | Out-Null
Copy-Item $h2Source (Join-Path $snap "cms.mv.db") -Force

$repo = "D:\m2repo"
# H2 file format follows the H2 version in pom.xml; pick the matching driver so the copy opens.
$h2Version = "2.2.220"
$pom = Get-Content -Encoding UTF8 (Join-Path $root "pom.xml") -Raw
if ($pom -match '(?s)<artifactId>h2</artifactId>\s*<version>([^<]+)</version>') { $h2Version = $Matches[1] }
$h2 = Get-ChildItem "$repo\com\h2database\h2\$h2Version\h2-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Select-Object -First 1
if (-not $h2) {
    $h2 = Get-ChildItem "$repo\com\h2database\h2" -Recurse -Filter "h2-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "sources" } | Sort-Object FullName -Descending | Select-Object -First 1
}
if (-not $h2) { throw "H2 driver jar not found under $repo" }
$mysql = Get-ChildItem "$repo\com\mysql\mysql-connector-j\*\mysql-connector-j-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Sort-Object FullName -Descending | Select-Object -First 1
if (-not $mysql) {
    $mysql = Get-ChildItem "$repo\mysql\mysql-connector-java\*\mysql-connector-java-*.jar" -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch "sources" } | Select-Object -Last 1
}
$javaHome = $env:JAVA_HOME
if (-not $javaHome) {
    $javaHome = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory |
        Where-Object { $_.Name -like "*17*" } | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $javaHome) { throw "JDK 17 not found; set JAVA_HOME" }

$classpath = "$($h2.FullName);$($mysql.FullName)"
$h2Url = "jdbc:h2:file:$($snap -replace '\\','/')/cms;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,USER"
try {
    & "$javaHome\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $classpath (Join-Path $PSScriptRoot "qa\CompareH2MySql.java") `
        $h2Url $url $user $pass
    $parityExit = $LASTEXITCODE
} finally {
    Remove-Item $snap -Recurse -Force -ErrorAction SilentlyContinue
}
if ($parityExit -ne 0) {
    Write-Host "DB parity FAILED"
    exit $parityExit
}
Write-Host "DB parity OK"

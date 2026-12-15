# Copy operator-authored configuration from the H2 workspace into the MySQL workspace.
#
# The seeded fixture never contains operator data: API base URL / model names, channel
# credentials and per-site settings live only in the database you typed them into. Switching
# the storage profile therefore starts from an empty config unless you carry these rows over.
#
# Usage (app may be running; both databases allow concurrent reads):
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\copy-user-config.ps1
#
# Reads:  data\cms-local.mv.db  (H2 workspace)
# Writes: MySQL afs_cms (only rows that are missing there; safe to re-run)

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

# Work on a copy so the live H2 file is never opened directly.
$copy = Join-Path $env:TEMP "afs-cms-config-copy"
New-Item -ItemType Directory -Force -Path $copy | Out-Null
Copy-Item $H2Source (Join-Path $copy "cms.mv.db") -Force

$repo = "D:\m2repo"
# The workspace file must be opened by the same H2 version that created it (2.1.212 shipped
# with the app); a newer driver refuses the file header.
$h2 = Get-ChildItem "$repo\com\h2database\h2\2.1.212\h2-*.jar" -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch "sources" } | Select-Object -First 1
if (-not $h2) {
    $h2 = Get-ChildItem "$repo\com\h2database\h2\*\h2-*.jar" | Where-Object { $_.Name -notmatch "sources" } |
        Sort-Object Name | Select-Object -First 1
}
$mysql = Get-ChildItem "$repo\mysql\mysql-connector-java\*\mysql-connector-java-*.jar" |
    Where-Object { $_.Name -notmatch "sources" } | Select-Object -Last 1
if (-not $h2 -or -not $mysql) { throw "H2 or MySQL driver jar missing under $repo" }

$javaHome = $env:JAVA_HOME
if (-not $javaHome) {
    $javaHome = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory |
        Where-Object { $_.Name -like "*17*" } | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $javaHome) { throw "JDK 17 not found; set JAVA_HOME" }

$classpath = "$($h2.FullName);$($mysql.FullName)"
& "$javaHome\bin\java.exe" '-Dfile.encoding=UTF-8' -cp $classpath `
    (Join-Path $PSScriptRoot "qa\CopyUserConfig.java") `
    "jdbc:h2:file:$($copy -replace '\\','/')/cms;MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=VALUE,USER" `
    $MySqlUrl $MySqlUser $MySqlPass

Remove-Item $copy -Recurse -Force -ErrorAction SilentlyContinue

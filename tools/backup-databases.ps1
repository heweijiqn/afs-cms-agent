# Back up the MySQL business database, the pgvector database and the H2 workspace snapshot.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\backup-databases.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\backup-databases.ps1 -Keep 7
#
# Output: D:\backups\afs-cms\<yyyyMMdd-HHmmss>\ with
#   mysql-afs_cms.sql.gz     (mysqldump, consistent snapshot)
#   pgvector-afs_vectors.dump (pg_dump -Fc, restorable with pg_restore)
#   cms-local.mv.db          (H2 fallback workspace, when present)
#   manifest.json            (sizes + SHA256)
#
# Credentials come from .env.local (or environment variables); nothing is embedded here.

param(
    [string]$BackupRoot = "D:\backups\afs-cms",
    [int]$Keep = 14,
    [switch]$SkipH2
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot

# ---------------------------------------------------------------- credentials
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
$mysqlPass = if ($env:MYSQL_PASSWORD) { $env:MYSQL_PASSWORD } else { $values["MYSQL_PASSWORD"] }
$pgPass = if ($env:AFS_PG_PASSWORD) { $env:AFS_PG_PASSWORD } else { $values["AFS_PG_PASSWORD"] }
$mysqlUser = if ($env:MYSQL_USER) { $env:MYSQL_USER } else { if ($values["MYSQL_USER"]) { $values["MYSQL_USER"] } else { "root" } }
if (-not $mysqlPass -or -not $pgPass) {
    throw "MYSQL_PASSWORD / AFS_PG_PASSWORD missing; create .env.local from .env.example"
}

# ---------------------------------------------------------------- ensure running
function Wait-Container([string]$name, [string]$readyCommand, [int]$seconds = 90) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        $running = docker ps --format "{{.Names}}" 2>$null | Where-Object { $_ -eq $name }
        if (-not $running) {
            docker start $name 2>$null | Out-Null
        } else {
            docker exec $name sh -lc $readyCommand 2>$null | Out-Null
            if ($LASTEXITCODE -eq 0) { return $true }
        }
        Start-Sleep -Seconds 2
    }
    return $false
}

if (-not (Wait-Container "afs-mysql" "mysqladmin ping --silent")) { throw "MySQL container is not ready" }
if (-not (Wait-Container "afs-pgvector" "pg_isready -U postgres -d afs_vectors")) { throw "pgvector container is not ready" }

# ---------------------------------------------------------------- run
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$target = Join-Path $BackupRoot $stamp
New-Item -ItemType Directory -Force -Path $target | Out-Null
$manifest = [ordered]@{ createdAt = (Get-Date).ToString("o"); files = @() }

function Add-Manifest([string]$path, [string]$label) {
    if (-not (Test-Path $path)) { throw "backup file missing: $path" }
    $item = Get-Item $path
    if ($item.Length -le 0) { throw "backup file is empty: $path" }
    $hash = (Get-FileHash $path -Algorithm SHA256).Hash
    $script:manifest.files += [ordered]@{ file = $label; bytes = $item.Length; sha256 = $hash }
    Write-Host ("  {0,-28} {1,10:N0} bytes  sha256 {2}" -f $label, $item.Length, $hash.Substring(0, 16))
}

Write-Host "Backing up to $target"

# MySQL: dump inside the container, compress there, then copy the archive out.
# --databases is intentionally omitted so the dump restores into any target schema.
$mysqlRemote = "/tmp/afs-mysql-$stamp.sql.gz"
$mysqlDump = 'mysqldump -u' + $mysqlUser + ' --single-transaction --routines --triggers afs_cms | gzip -c > ' + $mysqlRemote
docker exec -e MYSQL_PWD=$mysqlPass afs-mysql sh -lc $mysqlDump
if ($LASTEXITCODE -ne 0) { throw "mysqldump failed" }
$mysqlLocal = Join-Path $target "mysql-afs_cms.sql.gz"
docker cp "afs-mysql:$mysqlRemote" $mysqlLocal | Out-Null
docker exec afs-mysql rm -f $mysqlRemote | Out-Null
Add-Manifest $mysqlLocal "mysql-afs_cms.sql.gz"

# pgvector: custom-format dump so pg_restore can restore selectively.
$pgRemote = "/tmp/afs-vectors-$stamp.dump"
docker exec -e PGPASSWORD=$pgPass afs-pgvector sh -lc "pg_dump -U postgres -d afs_vectors -Fc -f $pgRemote"
if ($LASTEXITCODE -ne 0) { throw "pg_dump failed" }
$pgLocal = Join-Path $target "pgvector-afs_vectors.dump"
docker cp "afs-pgvector:$pgRemote" $pgLocal | Out-Null
docker exec afs-pgvector rm -f $pgRemote | Out-Null
Add-Manifest $pgLocal "pgvector-afs_vectors.dump"

# H2 fallback snapshot (if the workspace file exists).
if (-not $SkipH2) {
    $h2 = Join-Path $root "data\cms-local.mv.db"
    if (Test-Path $h2) {
        $h2Local = Join-Path $target "cms-local.mv.db"
        Copy-Item $h2 $h2Local -Force
        Add-Manifest $h2Local "cms-local.mv.db"
    }
}

$manifest | ConvertTo-Json -Depth 5 | Set-Content -Path (Join-Path $target "manifest.json") -Encoding UTF8
Write-Host "Manifest written: $(Join-Path $target 'manifest.json')"

# ---------------------------------------------------------------- retention
if ($Keep -gt 0 -and (Test-Path $BackupRoot)) {
    $old = Get-ChildItem $BackupRoot -Directory | Sort-Object Name -Descending | Select-Object -Skip $Keep
    foreach ($dir in $old) {
        Remove-Item $dir.FullName -Recurse -Force
        Write-Host "Pruned old backup: $($dir.Name)"
    }
}
Write-Host "Backup complete."

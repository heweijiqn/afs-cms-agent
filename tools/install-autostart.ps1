# Register the Windows scheduled tasks that keep the local workspace unattended:
#
#   AFS-CMS-Watchdog    at logon        -> tools\watchdog.ps1 (Docker Desktop/containers + app health)
#   AFS-CMS-Backup      daily at 03:30  -> tools\backup-databases.ps1 (MySQL + pgvector + H2 snapshot)
#   AFS-CMS-H2-TopUp    daily at 00:45  -> tools\topup-h2.ps1 (mirror MySQL into H2; self top-up fallback)
#
# All tasks go through tools\run-hidden.vbs so no PowerShell/Windows Terminal window appears.
#
# Run from an elevated PowerShell if Task Scheduler refuses to create per-user tasks:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\install-autostart.ps1
#
# Uninstall:
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\install-autostart.ps1 -Uninstall

param(
    [switch]$Uninstall,
    [switch]$SkipWatchdog,
    [switch]$SkipBackup,
    [string]$BackupAt = "03:30",
    [switch]$SkipH2TopUp,
    [string]$H2TopUpAt = "00:45"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$user = if ($env:USERDOMAIN) { "$env:USERDOMAIN\$env:USERNAME" } else { $env:USERNAME }
$watchdogTask = "AFS-CMS-Watchdog"
$backupTask = "AFS-CMS-Backup"
$h2Task = "AFS-CMS-H2-TopUp"

if ($Uninstall) {
    foreach ($name in @($watchdogTask, $backupTask, $h2Task)) {
        $task = Get-ScheduledTask -TaskName $name -ErrorAction SilentlyContinue
        if ($task) {
            Unregister-ScheduledTask -TaskName $name -Confirm:$false
            Write-Host "Removed scheduled task: $name"
        } else {
            Write-Host "Not installed: $name"
        }
    }
    exit 0
}

function New-TaskPrincipal {
    New-ScheduledTaskPrincipal -UserId $user -LogonType Interactive -RunLevel Limited
}

# Windows Terminal can show a console even for `powershell.exe -WindowStyle Hidden`; launch every
# scheduled script through WScript.Shell.Run(..., 0) so no window appears.
$hiddenRunner = Join-Path $root "tools\run-hidden.vbs"
if (-not (Test-Path $hiddenRunner)) { throw "missing $hiddenRunner" }
function New-HiddenTaskAction([string]$Script) {
    New-ScheduledTaskAction -Execute "wscript.exe" -Argument "//B //Nologo `"$hiddenRunner`" `"$Script`""
}

# ---------------------------------------------------------------- watchdog
if (-not $SkipWatchdog) {
    $watchdogScript = Join-Path $root "tools\watchdog.ps1"
    if (-not (Test-Path $watchdogScript)) { throw "missing $watchdogScript" }
    $action = New-HiddenTaskAction $watchdogScript
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $user
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -StartWhenAvailable -ExecutionTimeLimit ([TimeSpan]::Zero) `
        -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
    Register-ScheduledTask -TaskName $watchdogTask -Action $action -Trigger $trigger -Settings $settings `
        -Principal (New-TaskPrincipal) -Description "Keep AFS CMS (Docker deps + JVM) healthy; restarts on failure" -Force | Out-Null
    Write-Host "Registered $watchdogTask (at logon, user $user)"
    Start-ScheduledTask -TaskName $watchdogTask
    Start-Sleep -Seconds 3
    $state = (Get-ScheduledTask -TaskName $watchdogTask).State
    Write-Host "  state: $state"
}

# ---------------------------------------------------------------- backup
if (-not $SkipBackup) {
    $backupScript = Join-Path $root "tools\backup-databases.ps1"
    if (-not (Test-Path $backupScript)) { throw "missing $backupScript" }
    $action = New-HiddenTaskAction $backupScript
    $trigger = New-ScheduledTaskTrigger -Daily -At $BackupAt
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Hours 1) -MultipleInstances IgnoreNew
    Register-ScheduledTask -TaskName $backupTask -Action $action -Trigger $trigger -Settings $settings `
        -Principal (New-TaskPrincipal) -Description "Daily local backup of MySQL, pgvector and H2 snapshot" -Force | Out-Null
    Write-Host "Registered $backupTask (daily at $BackupAt, user $user)"
}


# ---------------------------------------------------------------- H2 daily top-up
if (-not $SkipH2TopUp) {
    $h2Script = Join-Path $root "tools\topup-h2.ps1"
    if (-not (Test-Path $h2Script)) { throw "missing $h2Script" }
    $action = New-HiddenTaskAction $h2Script
    $trigger = New-ScheduledTaskTrigger -Daily -At $H2TopUpAt
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries `
        -StartWhenAvailable -ExecutionTimeLimit (New-TimeSpan -Minutes 30) -MultipleInstances IgnoreNew
    Register-ScheduledTask -TaskName $h2Task -Action $action -Trigger $trigger -Settings $settings `
        -Principal (New-TaskPrincipal) -Description "Keep the H2 fallback in sync with MySQL (mirror; self top-up if MySQL is down)" -Force | Out-Null
    Write-Host "Registered $h2Task (daily at $H2TopUpAt, user $user)"
}

Write-Host "`nScheduled tasks:"
Get-ScheduledTask -TaskName $watchdogTask,$backupTask,$h2Task -ErrorAction SilentlyContinue |
    Select-Object TaskName, State, @{n = "NextRun"; e = { (Get-ScheduledTaskInfo -TaskName $_.TaskName).NextRunTime } } |
    Format-Table -AutoSize

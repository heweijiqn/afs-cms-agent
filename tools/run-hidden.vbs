' Run a PowerShell script without showing a console window.
'
' Usage: wscript.exe //B //Nologo run-hidden.vbs "C:\path\script.ps1" [args...]
'
' Windows Terminal ignores powershell.exe -WindowStyle Hidden when it is the default console
' host, so scheduled tasks launch their scripts through this wrapper (WshShell.Run with 0).

Option Explicit
Dim shell, fso, i, script, arg, cmd
Set shell = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")
If WScript.Arguments.Count = 0 Then WScript.Quit 2
script = WScript.Arguments(0)
If Not fso.FileExists(script) Then WScript.Quit 3
cmd = "powershell.exe -NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -WindowStyle Hidden -File """ & script & """"
For i = 1 To WScript.Arguments.Count - 1
    arg = WScript.Arguments(i)
    cmd = cmd & " """ & Replace(arg, """", "\""") & """"
Next
Dim exitCode
exitCode = shell.Run(cmd, 0, True)
WScript.Quit exitCode

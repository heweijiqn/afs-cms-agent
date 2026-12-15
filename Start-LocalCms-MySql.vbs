' Start the local AFS CMS (MySQL business database + pgvector) without any visible window.
'
' Uses javaw.exe (no console subsystem) and a hidden window mode, so nothing pops up and the
' process detaches from whatever launched it. Status is written to .\log\start.log, and the
' service logs stay in .\log\service-mysql.out.log / service-mysql.err.log.
'
' Usage: double-click this file, or run: wscript.exe Start-LocalCms-MySql.vbs
Option Explicit

' Process-level environment for the child JVM.
Sub SetEnv(name, value)
    shell.Environment("PROCESS")(name) = value
End Sub

Dim fso, shell, root, jar, javaHome, javaExe, args, logDir, startLog, outLog, errLog, note
Set fso = CreateObject("Scripting.FileSystemObject")
Set shell = CreateObject("WScript.Shell")

root = fso.GetParentFolderName(WScript.ScriptFullName)
jar = FindJar(root)
logDir = fso.BuildPath(root, "log")
If Not fso.FolderExists(logDir) Then fso.CreateFolder(logDir) End If
startLog = fso.BuildPath(logDir, "start.log")
outLog = fso.BuildPath(logDir, "service-mysql.out.log")
errLog = fso.BuildPath(logDir, "service-mysql.err.log")

If Not fso.FileExists(jar) Then
    LogLine startLog, "SKIP: jar not found -> " & jar
    WScript.Quit 1
End If

If AlreadyListening() Then
    LogLine startLog, "SKIP: already listening on 9901"
    WScript.Quit 0
End If

javaHome = FindJdk17()
If javaHome = "" Then
    LogLine startLog, "FAIL: no JDK 17 found in %JAVA_HOME% or %USERPROFILE%\.jdks"
    WScript.Quit 1
End If

javaExe = fso.BuildPath(javaHome, "bin\javaw.exe")

' Secrets live in .env.local (git-ignored); environment variables already set win.
LoadEnvFile fso.BuildPath(root, ".env.local")
If Not fso.FileExists(fso.BuildPath(root, ".env.local")) Then
    LoadEnvFile fso.BuildPath(fso.GetParentFolderName(root), ".env.local")
End If
If shell.Environment("PROCESS")("MYSQL_URL") = "" Then
    SetEnv "MYSQL_URL", "jdbc:mysql://127.0.0.1:3307/afs_cms?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false&rewriteBatchedStatements=true"
End If
If shell.Environment("PROCESS")("MYSQL_USER") = "" Then SetEnv "MYSQL_USER", "root"
If shell.Environment("PROCESS")("MYSQL_PASSWORD") = "" Then
    LogLine startLog, "FAIL: MYSQL_PASSWORD not set; copy .env.example to .env.local and fill in the local database password"
    WScript.Quit 1
End If
If shell.Environment("PROCESS")("AFS_PG_PASSWORD") = "" Then
    LogLine startLog, "WARN: AFS_PG_PASSWORD not set; pgvector will fail and retrieval will fall back to the workspace scan"
End If
If shell.Environment("PROCESS")("AFS_RAG_VECTOR_STORE") = "" Then SetEnv "AFS_RAG_VECTOR_STORE", "pgvector"

' Dependencies are Docker containers with restart=unless-stopped, but Docker Desktop itself is
' not started automatically on this machine; bring them up before the JVM tries to connect.
EnsureDependency "afs-mysql", 3307, 90, "mysqladmin ping --silent"
EnsureDependency "afs-pgvector", 5433, 60, "pg_isready -U postgres -d afs_vectors"
args = "-Xmx1200m -jar """ & jar & """ --spring.profiles.active=local-cms,mysql"

On Error Resume Next
shell.CurrentDirectory = root
' 0 = hidden window, False = return immediately without waiting.
shell.Run """" & javaExe & """ " & args, 0, False
If Err.Number <> 0 Then
    LogLine startLog, "FAIL: launch error " & Err.Number & " " & Err.Description
    WScript.Quit 1
End If
Err.Clear
On Error GoTo 0

LogLine startLog, "STARTED: " & javaExe & " (console) http://127.0.0.1:9901/console"
WScript.Quit 0

' ---------------------------------------------------------------------------- helpers

Sub LoadEnvFile(path)
    Dim stream, line, sep, key, value
    If Not fso.FileExists(path) Then Exit Sub
    On Error Resume Next
    Set stream = fso.OpenTextFile(path, 1)
    If Err.Number <> 0 Then
        Err.Clear
        Exit Sub
    End If
    Do While Not stream.AtEndOfStream
        line = Trim(stream.ReadLine)
        If line <> "" And Left(line, 1) <> "#" Then
            sep = InStr(line, "=")
            If sep > 1 Then
                key = Trim(Left(line, sep - 1))
                value = Trim(Mid(line, sep + 1))
                If shell.Environment("PROCESS")(key) = "" Then
                    shell.Environment("PROCESS")(key) = value
                End If
            End If
        End If
    Loop
    stream.Close
    On Error GoTo 0
End Sub

' Resolves target\afs-cms.jar in the repo or the packaged afs-cms-*.jar next to the script.
Function FindJar(base)
    Dim candidate, folder, file, newest, newestTime
    FindJar = ""
    candidate = fso.BuildPath(base, "target\afs-cms.jar")
    If fso.FileExists(candidate) Then
        FindJar = candidate
        Exit Function
    End If
    If fso.FolderExists(base) Then
        Set folder = fso.GetFolder(base)
        newestTime = 0
        For Each file In folder.Files
            If LCase(Left(file.Name, 8)) = "afs-cms-" And LCase(Right(file.Name, 4)) = ".jar" Then
                If file.DateLastModified > newestTime Then
                    newestTime = file.DateLastModified
                    newest = file.Path
                End If
            End If
        Next
        If newest <> "" Then
            FindJar = newest
            Exit Function
        End If
    End If
    candidate = fso.BuildPath(fso.GetParentFolderName(base), "target\afs-cms.jar")
    If fso.FileExists(candidate) Then FindJar = candidate
End Function

Sub EnsureDependency(name, port, waitSeconds, readyArgs)
    Dim waited, ready
    ready = False
    If Not PortListening(port) Then
        LogLine startLog, "WAIT: starting container " & name
        On Error Resume Next
        shell.Run "docker start " & name, 0, True
        Err.Clear
        On Error GoTo 0
    End If
    waited = 0
    Do While waited < waitSeconds
        If PortListening(port) Then
            If readyArgs = "" Then
                ready = True
            Else
                On Error Resume Next
                ready = (shell.Run("docker exec " & name & " " & readyArgs, 0, True) = 0)
                Err.Clear
                On Error GoTo 0
            End If
            If ready Then Exit Do
        End If
        WScript.Sleep 1000
        waited = waited + 1
    Loop
    If ready Then
        LogLine startLog, "READY: " & name & " on port " & port
    Else
        LogLine startLog, "WARN: " & name & " not ready on " & port & " after " & waitSeconds & "s"
    End If
End Sub

' netstat exit code through findstr: 0 when the port appears.
Function PortListening(port)
    Dim rc
    On Error Resume Next
    ' Restrict to LISTENING sockets: a TIME_WAIT connection to the old port otherwise looks
    ' like a healthy dependency and the JVM starts before the database is back.
    rc = shell.Run("cmd /c netstat -an | findstr LISTENING | findstr :" & port, 0, True)
    If Err.Number <> 0 Then
        PortListening = False
        Err.Clear
    Else
        PortListening = (rc = 0)
    End If
    On Error GoTo 0
End Function

Sub LogLine(path, message)
    Dim stream
    On Error Resume Next
    Set stream = fso.OpenTextFile(path, 8, True)
    If Err.Number = 0 Then
        stream.WriteLine Now & "  " & message
        stream.Close
    End If
    Err.Clear
    On Error GoTo 0
End Sub

Function AlreadyListening()
    Dim probe
    AlreadyListening = False
    On Error Resume Next
    Set probe = CreateObject("MSXML2.ServerXMLHTTP.6.0")
    If Err.Number = 0 Then
        probe.setTimeouts 500, 500, 800, 800
        probe.open "GET", "http://127.0.0.1:9901/health", False
        probe.send
        If Err.Number = 0 Then
            If probe.status = 200 Then AlreadyListening = True
        End If
    End If
    Err.Clear
    On Error GoTo 0
End Function

' Returns the newest directory under %USERPROFILE%\.jdks whose release file declares Java 17.
Function FindJdk17()
    Dim envHome, baseDir, release, text, folder, best, bestName
    FindJdk17 = ""

    envHome = shell.ExpandEnvironmentStrings("%JAVA_HOME%")
    If envHome <> "%JAVA_HOME%" And envHome <> "" Then
        If IsJava17(envHome) Then
            FindJdk17 = envHome
            Exit Function
        End If
    End If

    baseDir = fso.BuildPath(shell.ExpandEnvironmentStrings("%USERPROFILE%"), ".jdks")
    If Not fso.FolderExists(baseDir) Then Exit Function

    best = ""
    bestName = ""
    For Each folder In fso.GetFolder(baseDir).SubFolders
        If IsJava17(folder.Path) Then
            If folder.Name > bestName Then
                bestName = folder.Name
                best = folder.Path
            End If
        End If
    Next
    FindJdk17 = best
End Function

Function IsJava17(home)
    Dim releasePath, stream, text
    IsJava17 = False
    releasePath = fso.BuildPath(home, "release")
    If Not fso.FileExists(releasePath) Then Exit Function
    If Not fso.FileExists(fso.BuildPath(home, "bin\javaw.exe")) Then Exit Function
    On Error Resume Next
    Set stream = fso.OpenTextFile(releasePath, 1)
    If Err.Number <> 0 Then
        Err.Clear
        Exit Function
    End If
    text = stream.ReadAll
    stream.Close
    On Error GoTo 0
    If InStr(text, "JAVA_VERSION=""17") > 0 Then IsJava17 = True
End Function

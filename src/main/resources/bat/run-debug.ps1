$ErrorActionPreference = "Stop"

$scriptDirectory = Split-Path -Parent $MyInvocation.MyCommand.Path
$javaPath = "C:\Program Files\Java\jdk-25.0.4\bin\java.exe"
$jarName = "hs-script_v4.16.3-GA.jar"
$jarPath = Join-Path $scriptDirectory $jarName
$logDirectory = Join-Path $scriptDirectory "log"
$scriptLog = Join-Path $logDirectory "hs_script.log"
$consoleLog = Join-Path $logDirectory "java-console-debug.log"
$powerLogRoot = "D:\Hearthstone\Logs"
$e2ePlayerName = if ($env:HS_E2E_PLAYER) { $env:HS_E2E_PLAYER } else { "laz#12793" }
$maxRestarts = 50
$runId = "{0}_{1}" -f (Get-Random -Minimum 10000 -Maximum 99999), (Get-Random -Minimum 1000 -Maximum 9999)

New-Item -ItemType Directory -Force -Path $logDirectory | Out-Null
## The ProcessStartInfo below supplies the working directory. Keeping the
## launcher in the caller's directory avoids permission failures from a
## secondary PowerShell session.
Set-Content -Path $consoleLog -Value @(
    "==== debug launcher start $(Get-Date -Format o) ====",
    "JAVA=$javaPath",
    "JAR=$jarName",
    "E2E watchdog max restarts=$maxRestarts",
    "E2E run id=$runId",
    "E2E win required=true",
    "E2E surrender-after-out-card=false"
)

function Write-Trace([string]$message) {
    # The monitor and the redirected Java output can finish at the same time.
    # Add-Content opens a new handle for every line and can lose the entire
    # watchdog on Windows when another reader briefly holds the file.  Retry
    # with an explicit append and keep the watchdog alive even if diagnostics
    # are temporarily unavailable.
    $line = $message + [Environment]::NewLine
    for ($retry = 0; $retry -lt 20; $retry++) {
        try {
            [System.IO.File]::AppendAllText($consoleLog, $line, [System.Text.Encoding]::UTF8)
            return
        } catch {
            Start-Sleep -Milliseconds 100
        }
    }
    Write-Host ("E2E_TRACE_WRITE_FAILED: " + $message)
}

function Append-ScriptLog([string]$message) {
    # hs_script.log is also held by Logback.  Never let a short-lived sharing
    # violation terminate the watchdog while it is recording a win marker.
    $line = $message + [Environment]::NewLine
    for ($retry = 0; $retry -lt 30; $retry++) {
        try {
            [System.IO.File]::AppendAllText($scriptLog, $line, [System.Text.Encoding]::UTF8)
            return $true
        } catch {
            Start-Sleep -Milliseconds 100
        }
    }
    Write-Trace ("E2E_SCRIPT_LOG_WRITE_FAILED: " + $message)
    return $false
}

function Test-ScriptWinMarker {
    # Logback can hold hs_script.log exclusively while it flushes an event.
    # A diagnostic read must never terminate the watchdog in that interval.
    for ($retry = 0; $retry -lt 20; $retry++) {
        try {
            if (Test-Path -LiteralPath $scriptLog) {
                return [bool](Select-String -LiteralPath $scriptLog -SimpleMatch -Quiet "E2E_WIN_RESULT $runId" -ErrorAction Stop)
            }
            return $false
        } catch {
            Start-Sleep -Milliseconds 100
        }
    }
    Write-Trace "E2E_SCRIPT_MARKER_READ_RETRY_EXHAUSTED path=$scriptLog"
    return $false
}

function Get-PowerLogWinLine {
    if (-not (Test-Path -LiteralPath $powerLogRoot)) { return $null }
    $powerLog = Get-ChildItem -LiteralPath $powerLogRoot -Recurse -Filter "Power.log" -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $powerLog) { return $null }
    $winToken = "Entity=$e2ePlayerName tag=PLAYSTATE value=WON"
    return Get-Content -LiteralPath $powerLog.FullName -Tail 400 -ErrorAction SilentlyContinue |
        Where-Object { $_.Contains($winToken) } | Select-Object -Last 1
}

function Get-LatestPowerLog {
    if (-not (Test-Path -LiteralPath $powerLogRoot)) { return $null }
    return Get-ChildItem -LiteralPath $powerLogRoot -Recurse -Filter "Power.log" -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
}

function Get-PowerLogWinLineAfter([string]$path, [long]$offset) {
    if (-not $path -or -not (Test-Path -LiteralPath $path)) { return $null }
    $winToken = "Entity=$e2ePlayerName tag=PLAYSTATE value=WON"
    try {
        $length = (Get-Item -LiteralPath $path).Length
        if ($length -le $offset) { return $null }
        $stream = [System.IO.File]::Open($path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        try {
            $stream.Seek($offset, [System.IO.SeekOrigin]::Begin) | Out-Null
            $reader = [System.IO.StreamReader]::new($stream, [System.Text.Encoding]::UTF8, $true, 4096, $true)
            try {
                while ($null -ne ($line = $reader.ReadLine())) {
                    if ($line.Contains($winToken)) { return $line }
                }
            } finally { $reader.Dispose() }
        } finally { $stream.Dispose() }
    } catch { }
    return $null
}

if (-not (Test-Path -LiteralPath $javaPath)) { throw "java.exe was not found: $javaPath" }
if (-not (Test-Path -LiteralPath $jarPath)) { throw "The script JAR was not found: $jarPath" }

$attempt = 0
$powerLogWinRecorded = $false
$powerLogPath = $null
$powerLogBaselineOffset = 0L
while ($true) {
    $attempt++
    Write-Trace "==== Java attempt $attempt start $(Get-Date -Format o) ===="
    $currentPowerLog = Get-LatestPowerLog
    if ($currentPowerLog) {
        if ($currentPowerLog.FullName -ne $powerLogPath) {
            $powerLogPath = $currentPowerLog.FullName
            $powerLogBaselineOffset = $currentPowerLog.Length
            Write-Trace "E2E_POWERLOG_BASELINE path=$powerLogPath offset=$powerLogBaselineOffset"
        } else {
            $powerLogBaselineOffset = $currentPowerLog.Length
            Write-Trace "E2E_POWERLOG_BASELINE_REFRESH path=$powerLogPath offset=$powerLogBaselineOffset"
        }
    }
    $arguments = @(
        "-XX:+HeapDumpOnOutOfMemoryError",
        "-XX:HeapDumpPath=log",
        "-XX:ErrorFile=log\hs_err_pid%p.log",
        "-Dhs.script.autostart=true",
        "-Dhs.script.e2e=true",
        "-Dhs.script.e2e.win-required=true",
        "-Dhs.script.e2e.skip-inject=true",
        "-Dhs.script.e2e.real-input=true",
        "-Dhs.script.e2e.run-id=$runId",
        "-Djna.library.path=$scriptDirectory",
        "-jar",
        $jarPath,
        "--pause=false"
    )

    $startInfo = [System.Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $javaPath
    $startInfo.WorkingDirectory = $scriptDirectory
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $startInfo.Arguments = ($arguments | ForEach-Object {
        if ($_ -match '[\s"]') { '"' + $_.Replace('"', '\"') + '"' } else { $_ }
    }) -join ' '

    $process = [System.Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    if (-not $process.Start()) { throw "Failed to start Java" }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $winSeen = $false

    while (-not $process.HasExited) {
        # Do not query MainWindowHandle/MainWindowTitle from the watchdog.
        # Those .NET properties cross the Win32 GUI boundary and can block or
        # destabilize a JavaFX process while it is changing stages. Process
        # liveness and the app log are sufficient for this monitor.
        $title = "not-polled"
        $handle = "not-polled"
        $tail = ""
        if (Test-Path -LiteralPath $scriptLog) {
            $tail = (Get-Content -LiteralPath $scriptLog -Tail 1 -ErrorAction SilentlyContinue) -join " "
            if (Test-ScriptWinMarker) {
                $winSeen = $true
            }
        }
        if (-not $powerLogWinRecorded) {
            $powerWinLine = Get-PowerLogWinLineAfter $powerLogPath $powerLogBaselineOffset
            if ($powerWinLine) {
                $powerLogWinRecorded = $true
                $winRecord = "E2E_WIN_RESULT $runId, authoritative Power.log PLAYSTATE=WON: $powerWinLine"
                Write-Trace $winRecord
                # Write-Trace is the authoritative watchdog record.  The
                # application owns hs_script.log and may hold it exclusively;
                # do not make a successful win depend on appender sharing.
                $winSeen = $true
            }
        }
        Write-Trace ("E2E_MONITOR pid={0} alive={1} mainWindowHandle={2} title={3} winSeen={4} tail={5}" -f $process.Id, (-not $process.HasExited), $handle, $title, $winSeen, $tail)
        if ($winSeen) { break }
        Start-Sleep -Seconds 5
    }

    if (-not $process.HasExited) {
        $process.WaitForExit(120000)
    }
    $stdout = $stdoutTask.GetAwaiter().GetResult()
    $stderr = $stderrTask.GetAwaiter().GetResult()
    if ($stdout) { Write-Trace ("JAVA_STDOUT_BEGIN attempt=$attempt`n$stdout`nJAVA_STDOUT_END attempt=$attempt") }
    if ($stderr) { Write-Trace ("JAVA_STDERR_BEGIN attempt=$attempt`n$stderr`nJAVA_STDERR_END attempt=$attempt") }
    Write-Trace "==== Java attempt $attempt exit $(Get-Date -Format o) code=$($process.ExitCode) winSeen=$winSeen ===="

    if (-not $winSeen -and (Test-Path -LiteralPath $scriptLog)) {
        $winSeen = Test-ScriptWinMarker
    }
    if ($winSeen) {
        Write-Trace "==== E2E win marker found; watchdog complete ===="
        exit 0
    }

    if ($attempt -gt $maxRestarts) {
        Write-Trace "==== watchdog exhausted without E2E win marker ===="
        exit 20
    }
    Write-Trace "==== restarting Java after premature exit or non-win result; retry=$attempt ===="
    Start-Sleep -Seconds 2
}

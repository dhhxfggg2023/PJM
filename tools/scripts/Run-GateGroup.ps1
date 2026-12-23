# Execute a group of Gradle tasks in ONE serial Gradle invocation and emit per-task markers.
# Preserves X_* marker semantics without --parallel.
param([Parameter(Mandatory = $true)][string]$SpecFile)

$ErrorActionPreference = 'Continue'
$scriptsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = (Resolve-Path (Join-Path $scriptsDir '..\..')).Path
. (Join-Path $scriptsDir 'GateMarkers.ps1')

$spec = Get-Content $SpecFile -Raw -Encoding UTF8 | ConvertFrom-Json
$logDir = Join-Path $root 'app\build\gate4'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$logFile = Join-Path $logDir ("group_{0}.log" -f $spec.tag)
if (Test-Path $logFile) { Remove-Item $logFile -Force }

function Quote-WinArg([string]$s) {
    if ($s -match '^[A-Za-z0-9_./:=+\-,]+$') { return $s }
    $sb = New-Object System.Text.StringBuilder
    [void]$sb.Append('"')
    $slashes = 0
    foreach ($ch in $s.ToCharArray()) {
        if ($ch -eq '\') { $slashes++; continue }
        if ($ch -eq '"') {
            for ($i = 0; $i -lt $slashes * 2 + 1; $i++) { [void]$sb.Append('\') }
            [void]$sb.Append('"')
            $slashes = 0
            continue
        }
        for ($i = 0; $i -lt $slashes; $i++) { [void]$sb.Append('\') }
        $slashes = 0
        [void]$sb.Append($ch)
    }
    for ($i = 0; $i -lt $slashes * 2; $i++) { [void]$sb.Append('\') }
    [void]$sb.Append('"')
    return $sb.ToString()
}

$psArgs = New-Object System.Collections.Generic.List[string]
$psArgs.Add('-NoProfile')
$psArgs.Add('-ExecutionPolicy')
$psArgs.Add('Bypass')
$psArgs.Add('-File')
$psArgs.Add((Join-Path $scriptsDir 'Invoke-Gate.ps1'))
foreach ($item in $spec.items) {
    foreach ($t in $item.tasks) { $psArgs.Add([string]$t) }
}
$psArgs.Add('--console=plain')
if ($spec.continue -eq $true) { $psArgs.Add('--continue') }

$psQuoted = ($psArgs | ForEach-Object { Quote-WinArg ([string]$_) }) -join ' '
$psExe = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
if (-not (Test-Path $psExe)) { $psExe = 'powershell.exe' }

# Redirect stdout/stderr straight to a file instead of a pipe: a Gradle daemon spawned during the build
# inherits pipe handles and keeps them open after the client exits, so reading until EOF would hang forever.
# Only WaitForExit() (which tracks the child process itself, not pipe handles) is guaranteed to return.
$cmdLine = '/d /s /c ""' + $psExe + '" ' + $psQuoted + ' > "' + $logFile + '" 2>&1"'
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = $env:ComSpec
if (-not $psi.FileName) { $psi.FileName = 'cmd.exe' }
$psi.Arguments = $cmdLine
$psi.UseShellExecute = $false
$psi.WorkingDirectory = $root

$proc = New-Object System.Diagnostics.Process
$proc.StartInfo = $psi
[void]$proc.Start()
$lastPos = 0L
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
while (-not $proc.WaitForExit(2000)) {
    if (Test-Path $logFile) {
        try {
            $fs = [System.IO.File]::Open($logFile, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
            if ($fs.Length -gt $lastPos) {
                $fs.Seek($lastPos, [System.IO.SeekOrigin]::Begin) | Out-Null
                $buf = New-Object byte[] ($fs.Length - $lastPos)
                $read = $fs.Read($buf, 0, $buf.Length)
                $lastPos = $fs.Position
                $fs.Close()
                if ($read -gt 0) { Write-Host -NoNewline $utf8NoBom.GetString($buf, 0, $read) }
            } else {
                $fs.Close()
            }
        } catch { }
    }
}
Write-Host ''
$gradleExit = $proc.ExitCode

$markerFile = Join-Path $logDir ("group_{0}.markers" -f $spec.tag)
if (Test-Path $markerFile) { Remove-Item $markerFile -Force }
$status = Read-GradleTaskStatus -LogFile $logFile
foreach ($item in $spec.items) {
    $marker = [string]$item.marker
    $allOk = $true
    foreach ($t in $item.tasks) {
        $key = [string]$t
        if (-not $status.Contains($key) -or $status[$key] -ne $true) { $allOk = $false }
    }
    if ($item.requireXml -eq $true) {
        $xml = Join-Path $root 'app\build\reports\jacoco\jacocoTestReport\jacocoTestReport.xml'
        if (-not (Test-Path $xml)) { $allOk = $false }
    }
    $val = if ($allOk) { '0' } else { '1' }
    [System.IO.File]::AppendAllText($markerFile, $marker + '=' + $val + [Environment]::NewLine, [System.Text.Encoding]::ASCII)
}
exit $gradleExit
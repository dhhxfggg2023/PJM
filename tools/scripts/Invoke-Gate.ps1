# Authoritative Gradle runner for PJM (O15).
# - Blocks connected* tasks outside gate-device.bat (prevents deploying to MuMu).
# - Resolves JAVA_HOME from env / PJM_JDK_HOME / local.properties / Android Studio JBR.
# - Runs gradle-wrapper.jar directly with resolved JDK.
# Machine-independent: never hardcodes a drive letter.
# Do NOT use param() here: PowerShell eats one '-' from '--tests' / '--info' arguments.
# Use $args (raw unbound tokens) so Gradle receives every flag verbatim.
# NOTE: 'powershell -File ... %*' from g.bat / verify.bat leaves literal surrounding quotes
# on arguments (e.g. '"com.foo.BarTest"'), which makes Gradle report 'No tests found'.
# Strip only a single matching pair of surrounding double quotes.
$GradleArgs = @($args | ForEach-Object {
    $s = [string]$_
    if ($s.Length -ge 2 -and $s.StartsWith('"') -and $s.EndsWith('"')) { $s = $s.Substring(1, $s.Length - 2) }
    $s
})

$ErrorActionPreference = 'Stop'
$scriptsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = (Resolve-Path (Join-Path $scriptsDir '..\..')).Path

# 1. Hard gate on connected* tasks (unless explicitly launched via gate-device.bat or ANDROID_SERIAL pinned by wrapper)
$joined = ($GradleArgs -join ' ')
if ($joined -match '(?i)connectedDebugAndroidTest|connectedAndroidTest|connectedCheck') {
    if ($env:PJM_DEVICE_GATE -ne '1' -and $env:ANDROID_SERIAL -ne 'emulator-5554') {
        Write-Host '[BLOCKED] Device tests must go through gate-device.bat (pins emulator-5554).'
        Write-Host '[BLOCKED] Direct connected* tasks deploy to every online device, including MuMu.'
        exit 9
    }
}

# 2. Resolve JAVA_HOME
function Test-Jdk([string]$homeDir) {
    return ($homeDir -and (Test-Path (Join-Path $homeDir 'bin\java.exe')))
}
$javaHome = $env:JAVA_HOME
if (-not (Test-Jdk $javaHome)) {
    $localProps = Join-Path $root 'local.properties'
    if (Test-Path $localProps) {
        $line = Get-Content $localProps | Where-Object { $_ -match '^\s*java\.home\s*=' } | Select-Object -First 1
        if ($line) {
            $val = ($line -split '=', 2)[1].Trim() -replace '\\', '\' -replace '\\:', ':'
            if (Test-Jdk $val) { $javaHome = $val }
        }
    }
}
if (-not (Test-Jdk $javaHome) -and $env:PJM_JDK_HOME) {
    if (Test-Jdk $env:PJM_JDK_HOME) { $javaHome = $env:PJM_JDK_HOME }
}
if (-not (Test-Jdk $javaHome)) {
    $candidates = New-Object System.Collections.Generic.List[string]
    if ($env:LOCALAPPDATA) { $candidates.Add((Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr')) }
    if ($env:ProgramFiles) {
        $candidates.Add((Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'))
        $candidates.Add((Join-Path $env:ProgramFiles 'Android\Android Studio Preview\jbr'))
    }
    foreach ($c in $candidates) {
        if ($c -and -not [string]::IsNullOrWhiteSpace($c) -and (Test-Jdk $c)) { $javaHome = $c; break }
    }
    if (-not (Test-Jdk $javaHome)) {
        # Portable fallback: scan local filesystem roots for Android Studio JBR folders (no hardcoded drive letter)
        $roots = Get-PSDrive -PSProvider FileSystem | ForEach-Object { $_.Root }
        foreach ($r in $roots) {
            foreach ($sub in @('Android\Android Studio Preview\jbr', 'Android\Android Studio\jbr')) {
                $cand = Join-Path $r $sub
                if (Test-Jdk $cand) { $javaHome = $cand; break }
            }
            if (Test-Jdk $javaHome) { break }
        }
    }
}
if (-not (Test-Jdk $javaHome)) {
    Write-Error 'JAVA_HOME not found. Set JAVA_HOME or PJM_JDK_HOME to a JDK 17+ home.'
    exit 1
}
$env:JAVA_HOME = $javaHome
$javaExe = Join-Path $javaHome 'bin\java.exe'

$wrapperJar = Join-Path $root 'gradle\wrapper\gradle-wrapper.jar'
if (-not (Test-Path $wrapperJar)) {
    Write-Error "gradle-wrapper.jar not found at $wrapperJar"
    exit 1
}

# Quote a single Windows command-line argument (MSVC rules: escape quotes and trailing backslashes).
function Quote-NativeArg([string]$s) {
    if ($s -match '^[A-Za-z0-9_./:=+\-,]+$') { return $s }
    # Rebuild with explicit backslash doubling before quotes and at the end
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

$allArgs = @('-Dorg.gradle.appname=gradlew', '-classpath', $wrapperJar, 'org.gradle.wrapper.GradleWrapperMain') + $GradleArgs
$argLine = ($allArgs | ForEach-Object { Quote-NativeArg ([string]$_) }) -join ' '

Push-Location $root
try {
    # Use ProcessStartInfo directly instead of '& $javaExe': some hosts block the '&' call operator
    # (CantActivateDocumentInPipeline) or strip backslashes in pipelines. Inheriting stdout/stderr
    # handles streams Gradle output live without pipe-buffer deadlocks.
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $javaExe
    $psi.Arguments = $argLine
    $psi.UseShellExecute = $false
    $psi.WorkingDirectory = $root
    $proc = [System.Diagnostics.Process]::Start($psi)
    $proc.WaitForExit()
    exit $proc.ExitCode
} finally {
    Pop-Location
}

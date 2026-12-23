# Authoritative Gradle runner for PJM (O15).
# - Blocks connected* tasks outside gate-device.bat (prevents deploying to MuMu).
# - Resolves JAVA_HOME from env / PJM_JDK_HOME / local.properties / Android Studio JBR.
# - Runs gradle-wrapper.jar directly with resolved JDK.
# Machine-independent: never hardcodes a drive letter.
param([Parameter(ValueFromRemainingArguments = $true)][string[]]$GradleArgs)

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
    $candidates = @(
        (Join-Path $env:LOCALAPPDATA 'Programs\Android Studio\jbr'),
        (Join-Path $env:ProgramFiles 'Android\Android Studio\jbr'),
        (Join-Path $env:ProgramFiles 'Android\Android Studio Preview\jbr'),
        (Join-Path $env:SystemDrive 'Android\Android Studio Preview\jbr'),
        (Join-Path $env:SystemDrive 'Android\Android Studio\jbr')
    )
    foreach ($c in $candidates) {
        if (Test-Jdk $c) { $javaHome = $c; break }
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
    Write-Error 'JAVA_HOME not found. Set JAVA_HOME or PJM_JDK_HOME to a JDK 21+ home.'
    exit 1
}
$env:JAVA_HOME = $javaHome
$javaExe = Join-Path $javaHome 'bin\java.exe'

$wrapperJar = Join-Path $root 'gradle\wrapper\gradle-wrapper.jar'
if (-not (Test-Path $wrapperJar)) {
    Write-Error "gradle-wrapper.jar not found at $wrapperJar"
    exit 1
}

Push-Location $root
try {
    & $javaExe '-Dorg.gradle.appname=gradlew' -classpath $wrapperJar org.gradle.wrapper.GradleWrapperMain @GradleArgs
    exit $LASTEXITCODE
} finally {
    Pop-Location
}

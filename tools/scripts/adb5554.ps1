# adb wrapper pinned to emulator-5554.
# Refuses any explicit device selector and any tcp device target (MuMu).
# Usage: adb5554.ps1 <adb args...>
param([Parameter(ValueFromRemainingArguments=$true)][string[]]$AdbArgs)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$root = Resolve-Path (Join-Path $scriptDir "..\..")
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk -and (Test-Path (Join-Path $root "local.properties"))) {
  $m = Select-String -Path (Join-Path $root "local.properties") -Pattern '^sdk\.dir=(.+)$' | Select-Object -First 1
  if ($m) { $sdk = $m.Matches[0].Groups[1].Value -replace '\\\\', '\' -replace '\\:', ':' }
}
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$adb = Join-Path $sdk "platform-tools\adb.exe"
if (-not (Test-Path $adb)) { Write-Error "adb.exe not found under SDK: $sdk"; exit 6 }
$TARGET = "emulator-5554"

foreach ($a in $AdbArgs) {
  if ($a -in @("-s", "-d", "-e", "--device", "--emulator") -or $a -match "^tcp:") {
    Write-Error "adb5554: device selector / tcp target is forbidden: $a"
    exit 7
  }
}

$devices = & $adb devices
$devicesText = ($devices | Out-String)
if ($devicesText -match "127\.0\.0\.1:16416") {
  Write-Warning "adb5554: MuMu (127.0.0.1:16416) is online; it will not be touched."
}

if ($devicesText -notmatch [regex]::Escape($TARGET)) {
  Write-Error "adb5554: $TARGET is not connected"
  exit 8
}

& $adb -s $TARGET @AdbArgs
exit $LASTEXITCODE

#Requires -Version 5.1
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$zip = [IO.Path]::GetFullPath((Join-Path (Split-Path $root -Parent) 'PJM-Link.zip'))

# Sync script ToolVersion with app versionName inside the zip without mutating the repo source file.
$appGradle = [IO.Path]::GetFullPath((Join-Path (Split-Path (Split-Path $root -Parent) -Parent) 'app\build.gradle.kts'))
$scriptSrc = Join-Path $root 'PJM-Link.ps1'
$stagedDir = Join-Path $env:TEMP ('pjm-link-build-' + [Guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Path $stagedDir -Force | Out-Null
$stagedScript = Join-Path $stagedDir 'PJM-Link.ps1'
$scriptText = [IO.File]::ReadAllText($scriptSrc, [Text.UTF8Encoding]::new($false)) -replace "`r`n", "`n"
if (Test-Path -LiteralPath $appGradle) {
    $gradleText = [IO.File]::ReadAllText($appGradle, [Text.UTF8Encoding]::new($false))
    $m = [regex]::Match($gradleText, 'versionName\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"')
    if ($m.Success) {
        $vn = $m.Groups[1].Value
        $scriptText = [regex]::Replace($scriptText, "(?m)^\`$script:ToolVersion = '[^']*'", ('$script:ToolVersion = ' + "'" + $vn + "'"), 1)
    }
}
[IO.File]::WriteAllText($stagedScript, $scriptText, [Text.UTF8Encoding]::new($true))

try {
    Copy-Item -LiteralPath (Join-Path $root 'PJM-Link.cmd') -Destination (Join-Path $stagedDir 'PJM-Link.cmd') -Force
    Copy-Item -LiteralPath (Join-Path $root 'README.md') -Destination (Join-Path $stagedDir 'README.md') -Force
    $items = @($stagedScript, (Join-Path $stagedDir 'PJM-Link.cmd'), (Join-Path $stagedDir 'README.md'))
    $adbDir = Join-Path $root 'adb'
    $hasAdb = $false
    if (Test-Path -LiteralPath $adbDir) {
        $adbFiles = @(Get-ChildItem -LiteralPath $adbDir -File -Recurse -ErrorAction SilentlyContinue)
        if ($adbFiles.Count -gt 0) {
            $hasAdb = $true
            Copy-Item -LiteralPath $adbDir -Destination (Join-Path $stagedDir 'adb') -Recurse -Force
            $items += (Join-Path $stagedDir 'adb')
        }
    }
    if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
    Compress-Archive -Path $items -DestinationPath $zip -CompressionLevel Optimal -Force
} finally {
    Remove-Item -LiteralPath $stagedDir -Recurse -Force -ErrorAction SilentlyContinue
}

function Format-BytesOnZip { param([long]$b) if ($b -ge 1MB) { return ('{0:N1} MB' -f ($b/1MB)) } return ($b.ToString() + ' B') }
$size = Format-BytesOnZip ([IO.FileInfo]::new($zip).Length)
if ($hasAdb) { Write-Host ('已生成：' + $zip + '（含 adb，' + $size + '）') }
else { Write-Host ('已生成：' + $zip + '（' + $size + '）。注意：没有找到 adb\ 目录，电脑上需要另外装 adb。') -ForegroundColor Yellow }
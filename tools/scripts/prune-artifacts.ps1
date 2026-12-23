# Remove one-off generated artifacts under app/build, keeping forwarder scripts and build outputs.
$ErrorActionPreference = "Stop"
$keep = @("g.bat","gate.bat","gate4.bat","gate-device.bat","start_p6.bat","adb.bat","adb5554.ps1","shot.bat","launch.bat","build-test-index.ps1","prune-artifacts.ps1","outputs","intermediates","generated","tmp","test-results","reports","cxx","kotlin","transforms","compose-metrics","compose-reports","release")
$root = Join-Path (Get-Location).Path "app\build"
if (-not (Test-Path $root)) { Write-Host "nothing to prune"; exit 0 }
Get-ChildItem $root -Force | Where-Object { $_.Name -notin $keep } | ForEach-Object {
  Write-Host "prune: $($_.Name)"
  Remove-Item -LiteralPath $_.FullName -Recurse -Force
}

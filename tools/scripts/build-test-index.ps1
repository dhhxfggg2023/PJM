# Generate a source-file -> test-class index (best effort, informational only).
$ErrorActionPreference = "Stop"
$root = (Get-Location).Path
$out = Join-Path $root "app\build\test-index.txt"
$lines = @()
$testDir = Join-Path $root "app\src\test\java"
if (Test-Path $testDir) {
  Get-ChildItem $testDir -Recurse -Filter "*Test.kt" | ForEach-Object {
    $name = $_.BaseName
    $lines += "$name -> com.dhhxfggg.pjm.$name"
  }
}
$lines | Set-Content -Path $out -Encoding UTF8
Write-Host "Wrote $out ($($lines.Count) entries)"

# Parse Gradle --console=plain task execution lines and classify per-task results.
function Read-GradleTaskStatus {
    [CmdletBinding()]
    param([string]$LogFile, [string[]]$Lines)

    $all = @()
    if ($LogFile -and (Test-Path $LogFile)) { $all = Get-Content $LogFile }
    if ($Lines) { $all = $all + $Lines }

    $status = @{}
    foreach ($raw in $all) {
        if ($null -eq $raw) { continue }
        $line = [string]$raw
        if ($line -notmatch '^> Task (:\S+)(.*)$') { continue }
        $name = $Matches[1]
        $suffix = $Matches[2].Trim()
        if ($suffix -match '^FAILED' -or $suffix -match '^SKIPPED') {
            $status[$name] = $false
        } else {
            $status[$name] = $true
        }
    }
    $out = [ordered]@{}
    foreach ($k in $status.Keys) { $out[[string]$k] = [bool]$status[$k] }
    return $out
}

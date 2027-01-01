# check-ci.ps1 - verify GitHub Actions CI result for the pushed commit (read-only).
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools/scripts/check-ci.ps1 [-Sha <40-hex>] [-WaitSeconds 1800]
# Exit code 0 = CI success, 1 = CI failed/cancelled, 2 = timeout or error.
param(
    [string]$Sha = '',
    [int]$WaitSeconds = 1800
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path))
if (-not (Test-Path (Join-Path $root '.git'))) { Write-Error 'run this script inside the PJM git worktree'; exit 2 }
Set-Location $root
if ([string]::IsNullOrWhiteSpace($Sha)) {
    $Sha = ((git rev-parse HEAD) -as [string]).Trim()
} else {
    $Sha = (((git rev-parse --verify $Sha) -as [string])).Trim()
}
if ($Sha -notmatch '^[0-9a-f]{40}$') { Write-Error ('invalid sha: ' + $Sha); exit 2 }
$psi = New-Object System.Diagnostics.ProcessStartInfo
$psi.FileName = 'git.exe'
$psi.Arguments = 'credential fill'
$psi.UseShellExecute = $false
$psi.RedirectStandardOutput = $true
$psi.RedirectStandardError = $true
$psi.RedirectStandardInput = $true
$p = [System.Diagnostics.Process]::Start($psi)
$p.StandardInput.WriteLine('protocol=https')
$p.StandardInput.WriteLine('host=github.com')
$p.StandardInput.WriteLine('')
$p.StandardInput.Close()
$so = $p.StandardOutput.ReadToEnd()
$p.WaitForExit(15000) | Out-Null
$pwLine = ($so -split "`n" | Where-Object { $_ -match '^password=' } | Select-Object -First 1).Trim()
if (-not $pwLine) { Write-Error 'no GitHub credential from git credential fill'; exit 2 }
$tok = $pwLine.Substring(9)
$headers = @{ Authorization = 'Bearer ' + $tok; 'User-Agent' = 'PJM-CI-Check'; Accept = 'application/vnd.github+json' }
$repo = 'dhhxfggg2023/PJM'
$deadline = (Get-Date).AddSeconds($WaitSeconds)
$run = $null
while ($true) {
    try {
        # GitHub ignores head_sha/event filters on this endpoint (returns all runs);
        # so fetch recent pages and match the pushed commit client-side.
        $all = @()
        foreach ($page in 1..3) {
            $uri = 'https://api.github.com/repos/' + $repo + '/actions/runs?per_page=50&page=' + $page
            $r = Invoke-WebRequest -Uri $uri -Headers $headers -UseBasicParsing -TimeoutSec 30
            $j = $r.Content | ConvertFrom-Json
            $all += $j.workflow_runs
            if ($j.workflow_runs.Count -lt 50) { break }
        }
        $run = $all | Where-Object { $_.head_sha -eq $Sha } | Sort-Object created_at -Descending | Select-Object -First 1
        if ($null -ne $run) {
            if ($run.status -eq 'completed') { break }
            Write-Output ('CI run ' + $run.id + ' for ' + $Sha.Substring(0, 7) + ' is ' + $run.status + ' ... waiting')
        } else {
            Write-Output ('no workflow run found yet for ' + $Sha.Substring(0, 7) + ' ... waiting')
        }
    } catch {
        Write-Output ('poll error: ' + $_.Exception.Message)
    }
    if ((Get-Date) -ge $deadline) { Write-Output ('TIMEOUT waiting for CI on ' + $Sha); exit 2 }
    Start-Sleep -Seconds 20
}
Write-Output ('RUN ' + $run.id + ' | ' + $run.name + ' | ' + $run.status + ' | ' + $run.conclusion + ' | ' + $run.html_url)
$jobs = $null
try {
    $jr = Invoke-WebRequest -Uri ('https://api.github.com/repos/' + $repo + '/actions/runs/' + $run.id + '/jobs') -Headers $headers -UseBasicParsing -TimeoutSec 30
    $jobs = ($jr.Content | ConvertFrom-Json).jobs
} catch { Write-Output ('jobs fetch error: ' + $_.Exception.Message) }
if ($null -ne $jobs) {
    foreach ($job in $jobs) {
        Write-Output ('JOB ' + $job.name + ' => ' + $job.conclusion)
        foreach ($st in $job.steps) {
            if ($st.conclusion -eq 'failure' -or $st.conclusion -eq 'cancelled') {
                Write-Output ('   FAILED STEP [' + $st.number + '] ' + $st.name + ' => ' + $st.conclusion)
            }
        }
    }
}
if ($run.conclusion -eq 'success') { Write-Output 'CI_RESULT=SUCCESS'; exit 0 }
Write-Output ('CI_RESULT=FAILURE (' + $run.conclusion + ')'); exit 1

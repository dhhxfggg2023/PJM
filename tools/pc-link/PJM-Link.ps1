#Requires -Version 5.1
$ErrorActionPreference = 'Stop'
$script:Path = $PSCommandPath
if ([string]::IsNullOrEmpty($script:Path)) { $script:Path = $MyInvocation.MyCommand.Path }
$script:Dir = Split-Path -Parent $script:Path
$script:Data = Join-Path $script:Dir 'PJM-Transfer'
$script:LogPath = Join-Path $script:Dir 'PJM-Link.log'
$script:Utf8 = [System.Text.UTF8Encoding]::new($false)
$script:Utf8Bom = [System.Text.UTF8Encoding]::new($true)
$script:LogLock = [object]::new()
$script:Categories = @('images','videos','bili_videos','audios','texts','pjm','others')
# 选定的设备序列号；非空时所有 adb 子命令都带 -s
$script:Serial = $null
# 传输服务令牌：手机每次开启服务随机生成并写入外部私有目录，这里通过 adb 读取后随请求带上
$script:AndroidPackage = 'com.dhhxfggg.pjm'
$script:TokenPath = '/sdcard/Android/data/' + $script:AndroidPackage + '/files/pjm_transfer_token'
# 电脑本地端口与手机端口解耦：避开 MuMu / 挂机脚本占用的 8787 以及系统保留端口 8788。
# 手机端仍连 8788 / 8789，经 adb reverse 转到电脑的 18788 / 18789。
$script:LocalForwardPort = 18787
$script:LocalPullPort = 18788
$script:LocalFastPort = 18789

function Write-Log {
    param([string]$Message, [string]$Level = '信息')
    $line = (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + ' [' + $Level + '] ' + $Message
    [System.Threading.Monitor]::Enter($script:LogLock)
    try {
        $info = [IO.FileInfo]::new($script:LogPath)
        # 日志满 5 MB 时轮转为 .prev.log（只保留一份上一段），不再直接删除丢掉全部历史
        if ($info.Exists -and $info.Length -gt 5MB) {
            $prev = [IO.Path]::ChangeExtension($script:LogPath, '.prev.log')
            try { if (Test-Path -LiteralPath $prev) { Remove-Item -LiteralPath $prev -Force } } catch { }
            try { Move-Item -LiteralPath $script:LogPath -Destination $prev -Force } catch { }
        }
        [IO.File]::AppendAllText($script:LogPath, $line + [Environment]::NewLine, $script:Utf8Bom)
    } catch { }
    finally { [System.Threading.Monitor]::Exit($script:LogLock) }
    try {
        $rtVar = Get-Variable -Name Runtime -Scope Script -ErrorAction SilentlyContinue
        if ($null -ne $rtVar -and $null -ne $rtVar.Value) { $rtVar.Value.LogQueue.Enqueue($line) }
    } catch { }
}

function Format-Bytes {
    param([long]$Bytes)
    if ($Bytes -ge 1GB) { return ('{0:N2} GB' -f ($Bytes / 1GB)) }
    if ($Bytes -ge 1MB) { return ('{0:N1} MB' -f ($Bytes / 1MB)) }
    if ($Bytes -ge 1KB) { return ('{0:N0} KB' -f ($Bytes / 1KB)) }
    return ($Bytes.ToString() + ' B')
}

function Find-Adb {
    $local = Join-Path $script:Dir 'adb\adb.exe'
    if (Test-Path -LiteralPath $local -PathType Leaf) { return $local }
    $cmd = Get-Command 'adb.exe' -CommandType Application -ErrorAction SilentlyContinue
    if ($null -ne $cmd) { return $cmd.Source }
    return $null
}

function Invoke-Adb {
    param([string]$AdbPath, [string]$Arguments, [int]$TimeoutMs = 15000, $Runtime = $null)
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = $AdbPath
    # 电脑上同时挂着无线调试/模拟器时，裸 adb 会因为「多于一个设备」直接失败。
    # 选定过一次设备后，所有子命令都显式 -s，避免歧义。
    if (-not [string]::IsNullOrEmpty($script:Serial)) {
        $psi.Arguments = '-s "' + $script:Serial + '" ' + $Arguments
    } else {
        $psi.Arguments = $Arguments
    }
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $p = [System.Diagnostics.Process]::new()
    $p.StartInfo = $psi
    try {
        [void]$p.Start()
        if ($null -ne $Runtime) { $Runtime.CurrentAdb = $p }
        $outTask = $p.StandardOutput.ReadToEndAsync()
        $errTask = $p.StandardError.ReadToEndAsync()
        $finished = $p.WaitForExit($TimeoutMs)
        if (-not $finished) {
            # 超时必须真的杀掉：wait-for-device 这类调用会一直挂着，
            # 若只 Kill 不兜底，进程会残留并锁住本目录的 adb\adb.exe（文件夹就删不掉）。
            try { $p.Kill($true) } catch { try { $p.Kill() } catch { } }
            try { [void]$p.WaitForExit(2000) } catch { }
            if (-not $p.HasExited) { try { Stop-Process -Id $p.Id -Force -ErrorAction SilentlyContinue } catch { } }
        }
        try { [void]$outTask.Wait(3000) } catch { }
        try { [void]$errTask.Wait(3000) } catch { }
        $out = ''
        $err = ''
        try { if ($outTask.IsCompleted) { $out = $outTask.Result } } catch { }
        try { if ($errTask.IsCompleted) { $err = $errTask.Result } } catch { }
        $code = -1
        try { if ($finished) { $code = $p.ExitCode } } catch { }
        return [pscustomobject]@{ ExitCode = $code; TimedOut = (-not $finished); Out = $out; Err = $err }
    } finally {
        if ($null -ne $Runtime) { $Runtime.CurrentAdb = $null }
        try { $p.Dispose() } catch { }
    }
}

# 读取手机端传输令牌（App 每次开启服务都会重新生成）。
# 返回空串表示读不到 —— 此时数据请求会收到 401，提示用户更新 App / 重启传输服务。
function Get-PjmToken {
    param([string]$AdbPath)
    if ([string]::IsNullOrEmpty($AdbPath)) { return '' }
    try {
        # 先走外部私有目录（Android 11+ 上 shell 直接读 /sdcard/Android/data 可能被权限拦截），再兜底 run-as 应用内部目录
        $cmds = @(
            ('shell cat ' + $script:TokenPath),
            ('shell run-as ' + $script:AndroidPackage + ' cat files/pjm_transfer_token')
        )
        foreach ($c in $cmds) {
            $r = Invoke-Adb -AdbPath $AdbPath -Arguments $c -TimeoutMs 5000
            if ($r.ExitCode -eq 0) {
                $t = ([string]$r.Out).Trim()
                if ($t -match '^[0-9a-fA-F]{16,128}$') { return $t }
            }
        }
    } catch { }
    return ''
}

# 只清理指定设备上属于本工具的端口映射（绝不 remove-all，绝不碰其它设备/其它工具的隧道）。
# 即使当前设备已拔掉（offline），也允许传入最后已知的 TargetSerial 尽力清理，失败静默。
function Remove-Tunnels {
    param([string]$AdbPath, [string]$TargetSerial = '', $Runtime = $null)
    if ([string]::IsNullOrEmpty($AdbPath)) { return }
    $serial = if ([string]::IsNullOrEmpty($TargetSerial)) { [string]$script:Serial } else { $TargetSerial }
    if ([string]::IsNullOrEmpty($serial)) { return }
    # Invoke-Adb 对非空 $script:Serial 会自动拼 -s <script:Serial>；为保证清理的是 TargetSerial，
    # 这里直接用 adb.exe 显式带 -s 执行，不受当前全局 Serial 影响。
    function Invoke-TargetAdb([string]$argsText) {
        $psi = [System.Diagnostics.ProcessStartInfo]::new()
        $psi.FileName = $AdbPath
        $psi.Arguments = '-s "' + $serial + '" ' + $argsText
        $psi.UseShellExecute = $false
        $psi.CreateNoWindow = $true
        $psi.RedirectStandardOutput = $true
        $psi.RedirectStandardError = $true
        $p = [System.Diagnostics.Process]::new()
        $p.StartInfo = $psi
        try {
            [void]$p.Start()
            if (-not $p.WaitForExit(2500)) { try { $p.Kill() } catch { } }
        } catch { } finally { try { $p.Dispose() } catch { } }
    }
    Invoke-TargetAdb ('forward --remove tcp:' + $script:LocalForwardPort)
    Invoke-TargetAdb 'reverse --remove tcp:8788'
    Invoke-TargetAdb 'reverse --remove tcp:8789'
    Write-Log ('已清理设备 ' + $serial + ' 的 PJM 隧道映射（不影响其它设备）')
}

function Disconnect-OldSerialTunnels {
    param([string]$AdbPath, $Runtime)
    $old = [string]$script:Serial
    if (-not [string]::IsNullOrEmpty($old)) {
        Remove-Tunnels -AdbPath $AdbPath -TargetSerial $old -Runtime $Runtime
    }
}

# 退出时清掉「本工具目录里」跑起来的 adb.exe 子进程。
# 之所以单独做：wait-for-device 超时残留会让 adb\adb.exe 一直被占用，
# Windows 于是拒绝删除整个 PJM-Link 文件夹（提示"文件正被另一个进程使用"）。
# 只结束本目录 adb\ 下的进程，绝不碰系统/Studio 用的那份 adb。
function Stop-BundledAdb {
    param([string]$Root = $script:Dir)
    try {
        $adbDir = [IO.Path]::GetFullPath((Join-Path $Root 'adb')).TrimEnd('\') + '\'
        $procs = Get-CimInstance Win32_Process -Filter "Name='adb.exe'" -ErrorAction SilentlyContinue
        foreach ($p in $procs) {
            $exe = [string]$p.ExecutablePath
            if ([string]::IsNullOrEmpty($exe)) { continue }
            if ($exe.StartsWith($adbDir, [StringComparison]::OrdinalIgnoreCase)) {
                try {
                    Stop-Process -Id $p.ProcessId -Force -ErrorAction Stop
                    Write-Log ('已结束残留 adb 进程：PID ' + $p.ProcessId)
                } catch { }
            }
        }
    } catch { }
}

function Get-DiskInfo {
    $root = $script:Data
    if (-not (Test-Path -LiteralPath $root)) { New-Item -ItemType Directory -Path $root -Force | Out-Null }
    $full = [IO.Path]::GetFullPath($root)
    $fs = '未知'
    $free = [long]0
    $total = [long]0
    try {
        $drive = [System.IO.DriveInfo]::new([IO.Path]::GetPathRoot($full))
        $format = $drive.DriveFormat
        if ($format -eq 'NTFS') { $fs = 'NTFS' }
        elseif ($format -eq 'exFAT') { $fs = 'exFAT' }
        elseif ($format -eq 'FAT32') { $fs = 'FAT32' }
        $free = [long]$drive.AvailableFreeSpace
        $total = [long]$drive.TotalSize
    } catch { }
    $writable = $false
    try {
        $test = Join-Path $full ('.pjm-write-' + [Guid]::NewGuid().ToString('N') + '.tmp')
        [IO.File]::WriteAllText($test, 'pjm', $script:Utf8)
        [IO.File]::Delete($test)
        $writable = $true
    } catch { }
    return [pscustomobject]@{ Root = $full; Fs = $fs; Free = $free; Total = $total; Writable = $writable }
}

# FAT32 单文件硬上限（4GiB - 1）；文档里承诺「超了会直接报错」，这里落实门禁。
# 上限按 0xFFFFFFFF（4294967295）取，留 1 字节余量给文件系统元数据。
$script:Fat32MaxFileBytes = [long]4294967294
$script:LastDiskCheckMs = [long]0
$script:LastDiskFree = [long]0
$script:LastDiskRoot = ''
$script:CachedFsFormat = ''
$script:CachedFsAt = [long]0
$script:FoldersCache = $null
$script:FoldersCacheAt = [long]0
$script:FoldersCacheLock = [object]::new()

function Get-CachedFsFormat {
    # 文件系统格式不会变，缓存 60 秒；不再每收一个文件都调 Get-DiskInfo 写一次探测文件再删。
    $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if (-not [string]::IsNullOrEmpty($script:CachedFsFormat) -and ($nowMs - $script:CachedFsAt) -lt 60000) {
        return $script:CachedFsFormat
    }
    $fs = 'NTFS'
    try {
        $full = [IO.Path]::GetFullPath($script:Data)
        $drive = [IO.DriveInfo]::new([IO.Path]::GetPathRoot($full))
        $fs = $drive.DriveFormat
    } catch { }
    $script:CachedFsFormat = $fs
    $script:CachedFsAt = $nowMs
    return $fs
}

function Test-Fat32FileLimit {
    param([long]$Bytes)
    if ($Bytes -le 0) { return }  # 未知大小：由写入后的长度校验兜底，不提前误报
    if ((Get-CachedFsFormat) -eq 'FAT32' -and $Bytes -gt $script:Fat32MaxFileBytes) {
        throw ('目标磁盘是 FAT32，单文件不能超过 4GB；该文件 ' + (Format-Bytes $Bytes) + '，已提前停止以免写出损坏的半截文件。请改用 NTFS/exFAT 磁盘。')
    }
}

function Get-FoldersCacheLockObj {
    # 跨 runspace 共享同一把锁（script 作用域不跨 runspace，$Runtime 对象才是共享引用）。
    param($Runtime = $null)
    if ($null -ne $Runtime) { return $Runtime.FoldersLock }
    if ($null -ne $script:Runtime) { return $script:Runtime.FoldersLock }
    return $script:FoldersCacheLock
}

function Invalidate-FoldersCache {
    param($Runtime = $null)
    # 共享对象上的缓存时间戳清零，任何 runspace 的下次查询立即重扫
    $rt = if ($null -ne $Runtime) { $Runtime } else { $script:Runtime }
    if ($null -ne $rt) {
        $rt.State.FoldersCacheAt = [long]0
    } else {
        $script:FoldersCacheAt = [long]0
    }
}

function Get-Folders {
    # 手机每 1.2 秒轮询 /api/pc/state，实测 7 万文件全量枚举要 ~1.28s，会把轮询拖死。
    # 缓存放在跨 runspace 共享的 Runtime.State 上：15 秒内直接返回缓存；
    # 收到新文件落盘时走 Update-FoldersCacheIncremental 增量累加，无需重扫磁盘。
    $rt = if ($null -ne $script:Runtime) { $script:Runtime } else { $null }
    $lockObj = Get-FoldersCacheLockObj -Runtime $rt
    [System.Threading.Monitor]::Enter($lockObj)
    try {
        $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        $cachedAt = if ($null -ne $rt) { [long]$rt.State.FoldersCacheAt } else { [long]$script:FoldersCacheAt }
        $cached = if ($null -ne $rt) { $rt.State.FoldersCache } else { $script:FoldersCache }
        if ($null -ne $cached -and ($nowMs - $cachedAt) -lt 15000) {
            return $cached
        }
        $list = [System.Collections.ArrayList]::new()
        foreach ($cat in $script:Categories) {
            $catDir = Join-Path $script:Data $cat
            if (-not (Test-Path -LiteralPath $catDir)) { continue }
            $dirs = @(Get-ChildItem -LiteralPath $catDir -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending)
            foreach ($d in $dirs) {
                if ($d.Name -notmatch '^\d{4}-\d{2}-\d{2}$') { continue }
                $files = @(Get-ChildItem -LiteralPath $d.FullName -File -ErrorAction SilentlyContinue)
                if ($files.Count -eq 0) { continue }
                $size = [long]0
                foreach ($f in $files) { $size += $f.Length }
                [void]$list.Add([ordered]@{ cat = $cat; date = $d.Name; count = $files.Count; size = $size })
            }
        }
        $arr = @($list.ToArray())
        if ($null -ne $rt) {
            $rt.State.FoldersCache = $arr
            $rt.State.FoldersCacheAt = $nowMs
        } else {
            $script:FoldersCache = $arr
            $script:FoldersCacheAt = $nowMs
        }
        return $arr
    } finally {
        [System.Threading.Monitor]::Exit($lockObj)
    }
}

function Update-FoldersCacheIncremental {
    # 新文件落盘后直接把增量加进内存缓存（避免推一万张图时每 15 秒重扫一次 7 万文件）。
    param($Runtime, [string]$Category, [string]$Date, [long]$AddedBytes)
    $rt = if ($null -ne $Runtime) { $Runtime } else { $script:Runtime }
    if ($null -eq $rt -or $null -eq $rt.State.FoldersCache) { return }
    $lockObj = $rt.FoldersLock
    [System.Threading.Monitor]::Enter($lockObj)
    try {
        $arr = @($rt.State.FoldersCache)
        $found = $false
        foreach ($item in $arr) {
            if ([string]$item.cat -eq $Category -and [string]$item.date -eq $Date) {
                $item.count = [int]$item.count + 1
                $item.size = [long]$item.size + $AddedBytes
                $found = $true
                break
            }
        }
        if (-not $found) {
            # 新日期目录：标记失效走下一次重扫
            $rt.State.FoldersCacheAt = [long]0
        } else {
            $rt.State.FoldersCache = $arr
            $rt.State.FoldersCacheAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        }
    } finally {
        [System.Threading.Monitor]::Exit($lockObj)
    }
}

function Get-SafeName {
    param([string]$Name)
    if ([string]::IsNullOrWhiteSpace($Name)) { return '未命名文件' }
    $safe = [regex]::Replace($Name, '[\\/:*?"<>|\x00-\x1F]', '_')
    $safe = $safe.Trim().TrimEnd([char[]]@('.', ' '))
    if ([string]::IsNullOrWhiteSpace($safe)) { return '未命名文件' }
    # 截断时保留扩展名：且文件名上限收紧到 96 字符，避免叠加中文根目录/分类/日期后超 MAX_PATH(260)
    $ext = [IO.Path]::GetExtension($safe)
    if ($ext.Length -gt 12) { $ext = '' }
    $rawExtLen = [IO.Path]::GetExtension($safe).Length
    $base = if ($rawExtLen -gt 0) { $safe.Substring(0, $safe.Length - $rawExtLen) } else { $safe }
    $maxBase = 96 - $ext.Length
    if ($base.Length -gt $maxBase) { $base = $base.Substring(0, $maxBase).TrimEnd([char[]]@('.', ' ')) }
    if ([string]::IsNullOrWhiteSpace($base)) { $base = '未命名文件' }
    $upperBase = $base.ToUpperInvariant()
    if ($upperBase -match '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$') { $base = '_' + $base }
    return ($base + $ext)
}

# P1-2：.part 命名与清理。
# 旧实现按【目标文件名】命名 .part（pull 用 $target.Name，push 用 $target.Path），
# 两个问题：同名不同内容的文件会互相续传/覆盖；Get-UniqueTarget 与 .part 落盘之间
# 存在 TOCTOU 窗口；中断后 .part 永久残留（孤儿）。
# 现在按「分类/日期/安全名 + 内容身份」派生稳定的短哈希作为 part 名，
# 原子创建（CreateNew）避免 TOCTOU，并清理超过 24h 的陈旧 .part。
function Get-PartPath {
    param([string]$Category, [string]$Date, [string]$Identity, [string]$Extension = '.part')
    $tmpDir = Join-Path $script:Data '.tmp'
    if (-not (Test-Path -LiteralPath $tmpDir)) { New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $raw = $Category + '|' + $Date + '|' + $Identity
        $hex = ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($raw))) -replace '-', '')
        return (Join-Path $tmpDir ($hex.Substring(0, 24) + $Extension))
    } finally { $sha.Dispose() }
}

# push 不可续传：每次发送都重写，用独立后缀 .pushpart；与 pull 可断点续传的 .part 分开清理。
function Get-PushPartPath {
    param([string]$Category, [string]$Date, [string]$Identity)
    return (Get-PartPath -Category $Category -Date $Date -Identity $Identity -Extension '.pushpart')
}

function Test-DiskSpaceEnough {
    # 空间检查做短缓存（2 秒），避免每个文件都写探测文件；盘被拔掉/盘满时提前拒绝，不落半截文件。
    param([long]$NeedBytes)
    $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if (($nowMs - [long]$script:LastDiskCheckMs) -lt 2000 -and [string]::Equals([string]$script:LastDiskRoot, [string]$script:Data, [StringComparison]::OrdinalIgnoreCase)) {
        return ($script:LastDiskFree -ge $NeedBytes)
    }
    try {
        $d = Get-DiskInfo
        if (-not $d.Writable) { throw ('目标目录不可写：' + $script:Data) }
        $script:LastDiskFree = [long]$d.Free
        $script:LastDiskCheckMs = $nowMs
        $script:LastDiskRoot = [string]$script:Data
        return ([long]$d.Free -ge $NeedBytes)
    } catch {
        if ($_.Exception.Message -like '目标目录不可写*') { throw }
        Write-Log ('磁盘可用空间检测失败：' + $_.Exception.Message) '警告'
        return $true
    }
}

function Remove-StalePartFiles {
    $tmpDir = Join-Path $script:Data '.tmp'
    if (-not (Test-Path -LiteralPath $tmpDir)) { return }
    # pull 的 .part 支持断点续传，只清 24h 未动的；push 的 .pushpart 永不复用，启动时全部清理。
    $cutoff = (Get-Date).AddHours(-24)
    try {
        Get-ChildItem -LiteralPath $tmpDir -File -Filter '*.part' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -lt $cutoff } | ForEach-Object {
            try { Remove-Item -LiteralPath $_.FullName -Force; Write-Log ('清理陈旧临时文件：' + $_.Name) } catch { }
        }
        Get-ChildItem -LiteralPath $tmpDir -File -Filter '*.pushpart' -ErrorAction SilentlyContinue | ForEach-Object {
            try { Remove-Item -LiteralPath $_.FullName -Force } catch { }
        }
    } catch { }
}
function Get-UniqueTarget {
    param([string]$Directory, [string]$FileName)
    $candidate = Join-Path $Directory $FileName
    if (-not (Test-Path -LiteralPath $candidate)) { return [pscustomobject]@{ Path = $candidate; Name = $FileName } }
    $base = [IO.Path]::GetFileNameWithoutExtension($FileName)
    $ext = [IO.Path]::GetExtension($FileName)
    if ([string]::IsNullOrEmpty($base)) { $base = $FileName; $ext = '' }
    for ($i = 2; $i -lt 9999; $i++) {
        $suffix = ' (' + $i + ')'
        $maxBase = 120 - $suffix.Length - $ext.Length
        $b = $base
        if ($b.Length -gt $maxBase) { $b = $b.Substring(0, [Math]::Max(1, $maxBase)) }
        $name = $b + $suffix + $ext
        $p = Join-Path $Directory $name
        if (-not (Test-Path -LiteralPath $p)) { return [pscustomobject]@{ Path = $p; Name = $name } }
    }
    throw '同名文件过多，无法生成新文件名'
}

# 两份账本、两种键（P2 文档核对后钉死，勿再写混）：
#   · 拉取账本 .pjm-transfer.json：键 = 源路径|大小|修改时间（p|s|m），由电脑发起拉取时用；
#   · 推送账本 .pjm-push.tsv：键 = 分类|uuid（cat|uuid），手机推送时用，按 uuid 认文件。
# P1-1：账本跨 runspace / 进程互斥。
# 拉取账本（.pjm-transfer.json）由 pull runspace 读写，推送账本（.pjm-push.tsv）由
# server runspace 读写；两者各自「读-改-写」，旧 Save-Ledger 还用固定 .tmp 文件名，
# 并发时互相覆盖 / 丢计数。用与数据目录绑定的命名 Mutex 串行化所有账本操作。
function Get-LedgerMutexName {
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($script:Data.ToUpperInvariant())
        $hex = ([BitConverter]::ToString($sha.ComputeHash($bytes)) -replace '-', '')
        return ('PJM-Link-Ledger-' + $hex.Substring(0, 20))
    } finally { $sha.Dispose() }
}

function Invoke-WithLedgerLock {
    param([scriptblock]$Body)
    $mutex = $null
    $owned = $false
    try {
        $mutex = [System.Threading.Mutex]::new($false, (Get-LedgerMutexName))
        try { $owned = $mutex.WaitOne(15000) }
        catch [System.Threading.AbandonedMutexException] { $owned = $true }
        if (-not $owned) {
            Write-Log '账本互斥锁等待超时：本次操作可能与其他写入竞争' '警告'
            & $Body
            return
        }
        try { & $Body } finally { $mutex.ReleaseMutex() }
    } finally {
        if ($null -ne $mutex) { $mutex.Dispose() }
    }
}

# hashtable 是引用类型：scriptblock 内对其做索引赋值会修改同一个对象，
# 不受 PowerShell 子作用域「变量赋值不外泄」影响，故下面各账本函数都传引用而非靠输出。
function Read-Ledger {
    $map = @{}
    [void](Invoke-WithLedgerLock {
        $path = Join-Path $script:Data '.pjm-transfer.json'
        if (-not (Test-Path -LiteralPath $path)) { return }
        try {
            $raw = [IO.File]::ReadAllText($path, [Text.Encoding]::UTF8)
            if ([string]::IsNullOrWhiteSpace($raw)) { return }
            $obj = $raw | ConvertFrom-Json
            if ($null -ne $obj.entries) {
                foreach ($prop in $obj.entries.PSObject.Properties) { $map[$prop.Name] = $prop.Value }
            }
        } catch {
            Write-Log ('账本损坏，已备份并重建：' + $_.Exception.Message) '警告'
            try {
                $backup = (Join-Path $script:Data ('.pjm-transfer.json.bad-' + (Get-Date -Format 'yyyyMMddHHmmss')))
                Copy-Item -LiteralPath $path -Destination $backup -Force
            } catch { }
        }
    })
    return $map
}

function Save-Ledger {
    param([hashtable]$Map)
    [void](Invoke-WithLedgerLock {
        $path = Join-Path $script:Data '.pjm-transfer.json'
        # 合并：调用方的 $Map 是一轮任务开始时的快照，整文件覆盖会丢掉
        # 这期间其它写入者新增的条目。先重读现有账本再叠加本次结果。
        $merged = @{}
        if (Test-Path -LiteralPath $path) {
            try {
                $raw = [IO.File]::ReadAllText($path, [Text.Encoding]::UTF8)
                if (-not [string]::IsNullOrWhiteSpace($raw)) {
                    $obj = $raw | ConvertFrom-Json
                    if ($null -ne $obj.entries) {
                        foreach ($prop in $obj.entries.PSObject.Properties) { $merged[$prop.Name] = $prop.Value }
                    }
                }
            } catch { Write-Log ('账本重读失败，仅保留本次结果：' + $_.Exception.Message) '警告' }
        }
        foreach ($k in @($Map.Keys)) { $merged[$k] = $Map[$k] }
        # 唯一临时名：旧实现固定用 $path + '.tmp'，两个写入者会互相踩踏。
        $tmp = $path + '.' + [Guid]::NewGuid().ToString('N') + '.tmp'
        try {
            $json = ([ordered]@{ version = 1; entries = $merged }) | ConvertTo-Json -Depth 6
            [IO.File]::WriteAllText($tmp, $json, $script:Utf8)
            if (Test-Path -LiteralPath $path) {
                try { [IO.File]::Replace($tmp, $path, $null) }
                catch { Move-Item -LiteralPath $tmp -Destination $path -Force }
            } else {
                [IO.File]::Move($tmp, $path)
            }
        } catch {
            Write-Log ('拉取账本写入失败：' + $_.Exception.Message) '错误'
        } finally {
            if (Test-Path -LiteralPath $tmp) { try { Remove-Item -LiteralPath $tmp -Force } catch { } }
        }
    })
}

function Convert-ToEpochMs {
    param($Value)
    if ($null -eq $Value) { return [long]0 }
    $text = [string]$Value
    if ([string]::IsNullOrWhiteSpace($text)) { return [long]0 }
    $n = [long]0
    if ([long]::TryParse($text, [ref]$n)) {
        if ($n -gt 0 -and $n -lt 100000000000) { $n = $n * 1000 }
        return $n
    }
    try {
        $dto = [DateTimeOffset]::Parse($text, [Globalization.CultureInfo]::InvariantCulture)
        return $dto.ToUnixTimeMilliseconds()
    } catch { return [long]0 }
}

function Get-HttpErrorText {
    param([System.Exception]$Exception)
    if ($Exception -is [System.OperationCanceledException]) { return '已停止' }
    if ($Exception -is [System.Net.WebException]) {
        $we = $Exception
        if ($null -ne $we.Response) {
            $code = [int]$we.Response.StatusCode
            if ($code -eq 404) { return '手机端没有这个接口（HTTP 404），请确认 App 版本支持 PC Link' }
            if ($code -eq 401) { return '手机端要求令牌：请确认 PJM-Link 与 App 为配套版本；在手机上关掉再打开一次传输服务后重试' }
            return ('HTTP ' + $code + '：' + $we.Message)
        }
        if ($we.Status -eq [System.Net.WebExceptionStatus]::ConnectFailure) { return '连不上手机服务 127.0.0.1:8787，请确认 USB 调试已授权、手机端已打开传输服务' }
        if ($we.Status -eq [System.Net.WebExceptionStatus]::Timeout) { return '连接手机超时' }
        return ('网络错误：' + $we.Message)
    }
    return $Exception.Message
}

# S35：电脑 pull 的日期/键时间戳优先用手机入库时间 importedAt（i 字段），旧 App 没有 i 或为 0 时回退 m（lastModified）。
function Get-PullStampMs {
    param($Item)
    $iVal = [long]0
    try { $iVal = Convert-ToEpochMs $Item.i } catch { }
    if ($iVal -gt 0) { return $iVal }
    $mVal = [long]0
    try { $mVal = Convert-ToEpochMs $Item.m } catch { }
    return $mVal
}

# 还原手机 push 所用的原始上传 uuid：优先清单 u（新版 App 稳定身份），
# 否则按历史规则取 relativePath 末段去扩展名（与 substringAfterLast('/').substringBeforeLast('.') 等价）。
function Get-PullOriginUuid {
    param($Item, [string]$RelativePath)
    try {
        $u = [string]$Item.u
        if (-not [string]::IsNullOrWhiteSpace($u)) { return $u.Trim() }
    } catch { }
    $idx = $RelativePath.LastIndexOf('/')
    $leaf = if ($idx -ge 0) { $RelativePath.Substring($idx + 1) } else { $RelativePath }
    $dot = $leaf.LastIndexOf('.')
    if ($dot -ge 0) { return $leaf.Substring(0, $dot) }
    return $leaf
}

function Invoke-PullJob {
    param($Runtime, [string[]]$Dates = @(), [string[]]$Categories = @())
    $task = $Runtime.Task
    $task.active = $true
    $task.done = 0
    $task.total = 0
    $task.bytes = [long]0
    $task.speedBps = [long]0
    $task.skipped = 0
    $task.failed = 0
    $task.error = $null
    $task.cancel = $false

    try {
        $tmpDir = Join-Path $script:Data '.tmp'
        if (-not (Test-Path -LiteralPath $tmpDir)) { New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null }
        $ledger = Read-Ledger
        Write-Log '正在获取手机文件清单…'
        $script:PjmToken = Get-PjmToken -AdbPath ([string]$Runtime.State.Adb)
        $pjmToken = $script:PjmToken
        $Runtime.State.Token = $pjmToken
        # 分页拉取手机清单：新 App 支持 offset/limit/categories，旧 App 忽略 offset 时靠首键检测去重页避免死循环
        $pageSize = 2000
        $offset = 0
        $seenPaths = [System.Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $items = [System.Collections.ArrayList]::new()
        $catQuery = ''
        if ($Categories.Count -eq 1) { $catQuery = '&category=' + [Uri]::EscapeDataString($Categories[0]) }
        elseif ($Categories.Count -gt 1) { $catQuery = '&categories=' + [Uri]::EscapeDataString(($Categories -join ',')) }
        while ($true) {
            if ($task.cancel -or $Runtime.QuitEvent.WaitOne(0)) { throw [System.OperationCanceledException]::new('用户已停止') }
            $pathAndQuery = '/api/files?from=0&to=0' + $catQuery + '&limit=' + $pageSize + '&offset=' + $offset
            $url = 'http://127.0.0.1:' + $script:LocalForwardPort + $pathAndQuery
            $req = [System.Net.HttpWebRequest]::Create($url)
            $req.Timeout = 20000
            $req.ReadWriteTimeout = 30000
            $manifestAuth = $null
            if (-not [string]::IsNullOrEmpty($pjmToken)) {
                # 同时带 HMAC 与 X-PJM-Token（由 Add-PjmAuthHeaders 写入）：新 App 校验 HMAC，已发布 v2.3.6 旧 App 认 X-PJM-Token
                $manifestAuth = New-PjmClientAuth -Token $pjmToken -Method 'GET' -PathAndQuery $pathAndQuery
                Add-PjmAuthHeaders -Request $req -Auth $manifestAuth -Token $pjmToken
            }
            $Runtime.CurrentWeb = $req
            $resp = $req.GetResponse()
            $manifestServerAuth = [string]$resp.Headers['X-PJM-Server-Auth']
            if ($null -ne $manifestAuth -and -not [string]::IsNullOrEmpty($manifestServerAuth) -and -not (Test-PjmServerAuth -Auth $manifestAuth -Actual $manifestServerAuth)) {
                $resp.Close()
                throw '手机端回证无效：传输认证失败（HMAC 挑战）'
            }
            $reader = [IO.StreamReader]::new($resp.GetResponseStream(), [Text.Encoding]::UTF8)
            $json = $reader.ReadToEnd()
            $reader.Close()
            $resp.Close()
            $resp = $null
            $Runtime.CurrentWeb = $null
            $page = @(ConvertFrom-JsonFast $json)
            if ($page.Count -eq 0) { break }
            $addedThisPage = 0
            foreach ($it in $page) {
                $pp = [string]$it.p
                if ([string]::IsNullOrWhiteSpace($pp)) { continue }
                if ($seenPaths.Add($pp)) { [void]$items.Add($it); $addedThisPage++ }
            }
            if ($addedThisPage -eq 0) {
                if ($offset -eq 0) { Write-Log '当前手机 App 不支持清单分页（单次最多 2000 条），如需拉取更多请升级手机 App' '警告' }
                break
            }
            $offset += $page.Count
            if ($page.Count -lt $pageSize) { break }
        }
        $allItems = @($items.ToArray())
        if ($Categories.Count -gt 0) {
            $allItems = @($allItems | Where-Object { $catName = [string]$_.c; if ([string]::IsNullOrEmpty($catName)) { $catName = ([string]$_.p).Split('/')[0] }; $Categories -contains $catName })
        }
        if ($Dates.Count -gt 0) {
            $picked = @()
            foreach ($it in $allItems) {
                $mm = Get-PullStampMs -Item $it
                $dstr = (Get-Date).ToString('yyyy-MM-dd')
                if ($mm -gt 0) { $dstr = ([DateTimeOffset]::FromUnixTimeMilliseconds($mm)).LocalDateTime.ToString('yyyy-MM-dd') }
                if ($Dates -contains $dstr) { $picked += $it }
            }
            $items = $picked
            Write-Log ('按日期筛选：' + ($Dates -join ', ') + '，共 ' + $items.Count + ' 个文件')
        } else {
            $items = $allItems
        }
        $task.total = $items.Count
        if ($items.Count -eq 0) {
            Write-Log '手机没有可传的文件'
            $task.error = '手机没有可传的文件'
            return
        }
        Write-Log ('开始接收 ' + $items.Count + ' 个文件')
        $samples = [System.Collections.Generic.Queue[object]]::new()
        $window = [long]0
        $ledgerDirty = $false
        $lastLedgerSaveAt = [DateTime]::UtcNow
        foreach ($item in $items) {
            if ($task.cancel -or $Runtime.QuitEvent.WaitOne(0)) { throw [System.OperationCanceledException]::new('用户已停止') }
            $p = [string]$item.p
            if ([string]::IsNullOrWhiteSpace($p)) { $task.failed++; $task.done++; continue }
            $s = [long]0
            try { $s = [long]$item.s } catch { }
            $m = Get-PullStampMs -Item $item
            $key = $p + '|' + $s + '|' + $m
            $originUuid = Get-PullOriginUuid -Item $item -RelativePath $p
            if ($ledger.ContainsKey($key)) {
                $task.skipped++
                $task.done++
                continue
            }
            $cat = [string]$item.c
            if ($script:Categories -notcontains $cat) { $cat = 'others' }
            # 日期目录优先用 importedAt（i 字段），旧 App 没有 i 时才回退 m，保证 pull 与 push 日期口径一致
            $date = (Get-Date).ToString('yyyy-MM-dd')
            if ($m -gt 0) { $date = ([DateTimeOffset]::FromUnixTimeMilliseconds($m)).LocalDateTime.ToString('yyyy-MM-dd') }
            $name = Get-SafeName ([string]$item.n)
            $destDir = Join-Path (Join-Path $script:Data $cat) $date
            if (-not (Test-Path -LiteralPath $destDir)) { New-Item -ItemType Directory -Path $destDir -Force | Out-Null }
            $target = Get-UniqueTarget -Directory $destDir -FileName $name
            Test-Fat32FileLimit -Bytes $s
            $part = Get-PartPath -Category $cat -Date $date -Identity ($p + '|' + $s + '|' + $m)
            $web = $null
            $fs = $null
            try {
                # restartFromZero：遇到 416 或落盘长度不符时删掉坏 .part，本轮内立即从 0 重下一次（最多重试一次）
                $restartFromZero = $false
                $moved = $false
                for ($attempt = 0; $attempt -lt 2; $attempt++) {
                    if ($task.cancel -or $Runtime.QuitEvent.WaitOne(0)) { throw [System.OperationCanceledException]::new('用户已停止') }
                    $partLen = [long]0
                    if (Test-Path -LiteralPath $part) { $partLen = ([IO.FileInfo]::new($part)).Length }
                    if ($s -gt 0 -and $partLen -eq $s -and -not $restartFromZero) {
                        [IO.File]::Move($part, $target.Path)
                        $moved = $true
                        break
                    }
                    if ($s -gt 0 -and $partLen -gt $s) { Remove-Item -LiteralPath $part -Force; $partLen = 0 }
                    if ($restartFromZero) {
                        if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
                        $partLen = 0
                    }
                    if (-not (Test-DiskSpaceEnough -NeedBytes ([Math]::Max(0, $s - $partLen)))) { throw ('电脑可用磁盘空间不足（剩余约 ' + (Format-Bytes $script:LastDiskFree) + '），已中止本批接收，清理空间后重试会自动断点续传') }
                    $escapedPath = [Uri]::EscapeDataString($p)
                    $filePathAndQuery = '/api/file?path=' + $escapedPath
                    $downloadUrl = 'http://127.0.0.1:' + $script:LocalForwardPort + $filePathAndQuery
                    $web = [System.Net.HttpWebRequest]::Create($downloadUrl)
                    $web.Timeout = 20000
                    $web.ReadWriteTimeout = 30000
                    $web.KeepAlive = $false
                    $fileAuth = $null
                    if (-not [string]::IsNullOrEmpty($pjmToken)) {
                        $fileAuth = New-PjmClientAuth -Token $pjmToken -Method 'GET' -PathAndQuery $filePathAndQuery
                        Add-PjmAuthHeaders -Request $web -Auth $fileAuth -Token $pjmToken
                    }
                    if ($partLen -gt 0) { [void]$web.AddRange($partLen) }
                    $Runtime.CurrentWeb = $web
                    $resp = $null
                    try {
                        $resp = $web.GetResponse()
                    } catch [System.Net.WebException] {
                        $errCode = 0
                        if ($null -ne $_.Exception.Response) { try { $errCode = [int]$_.Exception.Response.StatusCode } catch { } }
                        if ($errCode -eq 416 -and $partLen -gt 0 -and -not $restartFromZero) {
                            if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
                            $restartFromZero = $true
                            Write-Log ('分片偏移超出文件长度（HTTP 416），已从零重下：' + $name) '警告'
                            continue
                        }
                        throw
                    }
                    if ($null -ne $fileAuth) {
                        $srvProof = [string]$resp.Headers['X-PJM-Server-Auth']
                        if (-not [string]::IsNullOrEmpty($srvProof) -and -not (Test-PjmServerAuth -Auth $fileAuth -Actual $srvProof)) {
                            $resp.Close()
                            $resp = $null
                            throw '手机端回证无效：传输认证失败（HMAC 挑战）'
                        }
                    }
                    $code = [int]$resp.StatusCode
                    $append = $false
                    if ($code -eq 206) { $append = $true }
                    elseif ($code -eq 200) {
                        if ($partLen -gt 0) { Remove-Item -LiteralPath $part -Force; $partLen = 0 }
                    } else { throw ('HTTP ' + $code) }
                    $mode = [IO.FileMode]::Create
                    if ($append -and -not $restartFromZero) { $mode = [IO.FileMode]::Append }
                    $fs = [IO.File]::Open($part, $mode, [IO.FileAccess]::Write, [IO.FileShare]::Read)
                    $input = $resp.GetResponseStream()
                    $buffer = [byte[]]::new(262144)
                    try {
                        while ($true) {
                            if ($task.cancel -or $Runtime.QuitEvent.WaitOne(0)) { throw [System.OperationCanceledException]::new('用户已停止') }
                            $read = $input.Read($buffer, 0, $buffer.Length)
                            if ($read -le 0) { break }
                            $fs.Write($buffer, 0, $read)
                            $task.bytes = [long]$task.bytes + $read
                            $nowTicks = [DateTime]::UtcNow.Ticks
                            $samples.Enqueue([pscustomobject]@{ Ticks = $nowTicks; Bytes = [long]$read })
                            $window += $read
                            while ($samples.Count -gt 0) {
                                $old = $samples.Peek()
                                if (($nowTicks - $old.Ticks) -gt [TimeSpan]::TicksPerSecond) { [void]$samples.Dequeue(); $window -= $old.Bytes } else { break }
                            }
                            $task.speedBps = [long]$window
                        }
                        $fs.Flush()
                    } finally {
                        if ($null -ne $fs) { $fs.Dispose(); $fs = $null }
                        if ($null -ne $input) { $input.Close() }
                        if ($null -ne $resp) { $resp.Close(); $resp = $null }
                        $Runtime.CurrentWeb = $null
                    }
                    $finalLen = ([IO.FileInfo]::new($part)).Length
                    if ($s -gt 0 -and $finalLen -ne $s) {
                        if (-not $restartFromZero) {
                            Write-Log ('接收长度与清单不一致，已删除坏分片并从零重下一次：' + $name) '警告'
                            Remove-Item -LiteralPath $part -Force
                            $restartFromZero = $true
                            continue
                        }
                        throw ('文件大小不一致：期望 ' + $s + '，实际 ' + $finalLen)
                    }
                    [IO.File]::Move($part, $target.Path)
                    $moved = $true
                    break
                }
                if ($moved) {
                    $ledger[$key] = [ordered]@{ p = $p; s = $s; m = $m; target = $target.Path; at = (Get-Date).ToString('s') }
                    $ledgerDirty = $true
                    if (([DateTime]::UtcNow - $lastLedgerSaveAt).TotalSeconds -ge 3 -or ($ledger.Count % 20 -eq 0)) { Save-Ledger -Map $ledger; $ledgerDirty = $false; $lastLedgerSaveAt = [DateTime]::UtcNow }
                    # 同步登记推送账本（cat|原上传uuid → 电脑落盘相对路径）：下次手机「发到电脑」直接跳过，不再反向重传
                    if (-not [string]::IsNullOrWhiteSpace($originUuid)) {
                        $ledgerKey = $cat + '|' + $originUuid
                        $rel = $cat + '/' + $date + '/' + $target.Name
                        $existingRel = ''
                        $hasExisting = $Runtime.Ledger.map.TryGetValue($ledgerKey, [ref]$existingRel)
                        if (-not $hasExisting -or [string]::IsNullOrEmpty($existingRel) -or -not (Test-Path -LiteralPath (Join-Path $script:Data $existingRel) -PathType Leaf)) {
                            Add-PushLedgerEntry -Runtime $Runtime -Key $ledgerKey -RelativePath $rel
                        }
                    }
                    Update-FoldersCacheIncremental -Runtime $Runtime -Category $cat -Date $date -AddedBytes $s
                    $task.done++
                    Write-Log ('已接收：' + $target.Name + '（' + (Format-Bytes $s) + '）')
                } else {
                    $task.failed++
                    $task.done++
                }
            } catch {
                $ex = $_.Exception
                if ($task.cancel -or $Runtime.QuitEvent.WaitOne(0) -or $ex -is [System.OperationCanceledException]) { throw }
                if ($_.Exception.Message -like '电脑可用磁盘空间不足*' -or $_.Exception.Message -like '目标目录不可写*') { $task.cancel = $true; throw [System.OperationCanceledException]::new($_.Exception.Message) }
                $task.failed++
                $task.done++
                $task.error = Get-HttpErrorText -Exception $ex
                Write-Log ('文件接收失败：' + $name + '，原因：' + $task.error) '错误'
            } finally {
                if ($null -ne $fs) { try { $fs.Dispose() } catch { } }
                if ($null -ne $resp) { try { $resp.Close() } catch { } }
                if ($null -ne $web -and $Runtime.CurrentWeb -eq $web) { $Runtime.CurrentWeb = $null }
            }
        }
        if ($ledgerDirty) { Save-Ledger -Map $ledger; $ledgerDirty = $false }
        if ($task.failed -gt 0) { $task.error = '有 ' + $task.failed + ' 个文件失败' }
        Write-Log ('接收完成：成功 ' + ($task.done - $task.failed - $task.skipped) + '，跳过 ' + $task.skipped + '，失败 ' + $task.failed)
    } catch {
        $ex = $_.Exception
        if ($ex -is [System.OperationCanceledException]) { $task.error = '已停止'; Write-Log '接收已停止' }
        else { $task.error = Get-HttpErrorText -Exception $ex; Write-Log ('接收失败：' + $task.error) '错误' }
    } finally {
        if ($null -ne $ledger -and $null -ne $ledgerDirty -and $ledgerDirty) { try { Save-Ledger -Map $ledger } catch { } }
        $task.active = $false
        $task.speedBps = 0
        $task.cancel = $false
        try { if ($null -ne $Runtime.CurrentWeb) { $Runtime.CurrentWeb.Abort(); $Runtime.CurrentWeb = $null } } catch { }
    }
}

$script:HmacVersion = 'pjm-hmac-v1'
$script:HmacClockSkewMs = 120000
$script:HmacMaxNonces = 65536
$script:PcServerAuthProof = ''

# HMAC-SHA256 hex digest for the transfer challenge protocol (same spec string as Android TransferHmac).
function Get-PjmHmacHex {
    param([string]$Token, [string]$Message)
    $mac = [System.Security.Cryptography.HMACSHA256]::new($script:Utf8.GetBytes($Token))
    try {
        $digest = $mac.ComputeHash($script:Utf8.GetBytes($Message))
        return ([BitConverter]::ToString($digest) -replace '-', '').ToLowerInvariant()
    } finally { $mac.Dispose() }
}

function Get-PjmAuthProof {
    param([string]$Token, [string]$Role, [string]$Method, [string]$PathAndQuery, [string]$Timestamp, [string]$Nonce)
    $message = $script:HmacVersion + [char]10 + $Role + [char]10 + $Method.ToUpperInvariant() + [char]10 + $PathAndQuery + [char]10 + $Timestamp + [char]10 + $Nonce
    return (Get-PjmHmacHex -Token $Token -Message $message)
}

function New-PjmAuthNonce {
    $bytes = [byte[]]::new(16)
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    return ([BitConverter]::ToString($bytes) -replace '-', '').ToLowerInvariant()
}

function New-PjmClientAuth {
    param([string]$Token, [string]$Method, [string]$PathAndQuery)
    $nonce = New-PjmAuthNonce
    $ts = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds().ToString([Globalization.CultureInfo]::InvariantCulture)
    return @{
        Nonce = $nonce
        Timestamp = $ts
        ClientProof = Get-PjmAuthProof -Token $Token -Role 'client' -Method $Method -PathAndQuery $PathAndQuery -Timestamp $ts -Nonce $nonce
        ServerProof = Get-PjmAuthProof -Token $Token -Role 'server' -Method $Method -PathAndQuery $PathAndQuery -Timestamp $ts -Nonce $nonce
    }
}

function Add-PjmAuthHeaders {
    param($Request, [hashtable]$Auth, [string]$Token = '')
    $tok = if (-not [string]::IsNullOrEmpty($Token)) { $Token } else { [string]$script:PjmToken }
    if (-not [string]::IsNullOrEmpty($tok)) { $Request.Headers['X-PJM-Token'] = $tok }
    if ($null -eq $Auth) { return }
    $Request.Headers['X-PJM-Nonce'] = [string]$Auth.Nonce
    $Request.Headers['X-PJM-Timestamp'] = [string]$Auth.Timestamp
    $Request.Headers['X-PJM-Auth'] = [string]$Auth.ClientProof
}

function Test-PjmServerAuth {
    param([hashtable]$Auth, [string]$Actual)
    if ($null -eq $Auth -or [string]::IsNullOrEmpty($Actual)) { return $false }
    return [string]::Equals([string]$Auth.ServerProof, $Actual.Trim().ToLowerInvariant(), [StringComparison]::Ordinal)
}

function Get-PjmHeaderValue {
    param($Headers, [string]$Name)
    if ($null -eq $Headers) { return $null }
    if ($Headers -is [System.Collections.IDictionary]) {
        foreach ($k in @($Headers.Keys)) {
            if ([string]::Equals([string]$k, $Name, [StringComparison]::OrdinalIgnoreCase)) { return [string]$Headers[$k] }
        }
        return $null
    }
    $v = $Headers[$Name]
    if ($null -ne $v) { return [string]$v }
    return $null
}

# Server side HMAC challenge verification (replaces the old plaintext X-PJM-Token bearer check).
# On success stores the server proof in $script:PcServerAuthProof so response writers can attach it.
# The phone writes the shared token to its external files dir; PC reads it via adb into $Runtime.State.Token.
# No token means reject (fail-closed), same as the old bearer check.
function Test-PcRequestToken {
    param($Runtime, $Headers, [string]$Method = 'GET', [string]$PathAndQuery = '/')
    $script:PcServerAuthProof = ''
    $token = ''
    if ($null -ne $Runtime -and $null -ne $Runtime.State) { $token = [string]$Runtime.State.Token }
    if ([string]::IsNullOrEmpty($token)) { $token = $script:PjmToken }
    if ([string]::IsNullOrEmpty($token)) { return $false }
    $nonce = Get-PjmHeaderValue $Headers 'x-pjm-nonce'
    $ts = Get-PjmHeaderValue $Headers 'x-pjm-timestamp'
    $auth = Get-PjmHeaderValue $Headers 'x-pjm-auth'
    if ([string]::IsNullOrEmpty($auth)) {
        # S35 兼容已发布 v2.3.6 正式版 App：它们只发 X-PJM-Token。带匹配令牌即放行，不设置回证头。
        $legacy = Get-PjmHeaderValue $Headers 'x-pjm-token'
        if ([string]::IsNullOrEmpty($legacy)) { return $false }
        $a = $token.ToCharArray(); $b = $legacy.Trim().ToCharArray()
        if ($a.Length -ne $b.Length) { return $false }
        $diff = 0
        for ($i = 0; $i -lt $a.Length; $i++) { $diff = $diff -bor ($a[$i] -bxor $b[$i]) }
        return ($diff -eq 0)
    }
    if ([string]::IsNullOrEmpty($nonce) -or [string]::IsNullOrEmpty($ts)) { return $false }
    if ($nonce -notmatch '^[0-9a-f]{32}$') { return $false }
    if ($auth -notmatch '^[0-9a-f]{64}$') { return $false }
    $tsNum = [long]0
    if (-not [long]::TryParse($ts, [ref]$tsNum)) { return $false }
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if ([Math]::Abs($now - $tsNum) -gt $script:HmacClockSkewMs) { return $false }
    $expected = Get-PjmAuthProof -Token $token -Role 'client' -Method $Method -PathAndQuery $PathAndQuery -Timestamp $ts -Nonce $nonce
    if (-not [string]::Equals($expected, $auth, [StringComparison]::Ordinal)) { return $false }
    $lock = $null
    $nonces = $null
    if ($null -ne $Runtime) {
        $lock = $Runtime.AuthLock
        $nonces = $Runtime.AuthNonces
    }
    $nonceQueue = if ($null -ne $Runtime) { $Runtime.AuthNonceQueue } else { $null }
    if ($null -eq $lock -or $null -eq $nonces -or $null -eq $nonceQueue) {
        if ($null -eq $script:PcAuthLock) { $script:PcAuthLock = [object]::new(); $script:PcAuthNonces = @{}; $script:PcAuthNonceQueue = [System.Collections.Generic.Queue[string]]::new() }
        $lock = $script:PcAuthLock
        $nonces = $script:PcAuthNonces
        $nonceQueue = $script:PcAuthNonceQueue
    }
    [System.Threading.Monitor]::Enter($lock)
    try {
        foreach ($key in @($nonces.Keys)) {
            if ([long]$nonces[$key] -le $now) { $nonces.Remove($key) }
        }
        if ($nonces.ContainsKey($nonce)) { return $false }
        $nonces[$nonce] = $tsNum + $script:HmacClockSkewMs + 1
        [void]$nonceQueue.Enqueue($nonce)
        while ($nonceQueue.Count -gt $script:HmacMaxNonces) {
            $oldest = $nonceQueue.Dequeue()
            if ($nonces.ContainsKey($oldest)) { $nonces.Remove($oldest) }
        }
    } finally { [System.Threading.Monitor]::Exit($lock) }
    $script:PcServerAuthProof = Get-PjmAuthProof -Token $token -Role 'server' -Method $Method -PathAndQuery $PathAndQuery -Timestamp $ts -Nonce $nonce
    return $true
}

function Write-HttpText {
    param($Context, [int]$Code, [string]$Text)
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($Text)
        $Context.Response.StatusCode = $Code
        $Context.Response.ContentType = 'application/json; charset=utf-8'
        if (-not [string]::IsNullOrEmpty($script:PcServerAuthProof)) { $Context.Response.AddHeader('X-PJM-Server-Auth', $script:PcServerAuthProof) }
        $Context.Response.ContentLength64 = $bytes.Length
        $Context.Response.OutputStream.Write($bytes, 0, $bytes.Length)
        $Context.Response.OutputStream.Close()
    } catch { }
}

function Read-RequestBody {
    param($Context)
    try {
        $stream = $Context.Request.InputStream
        if ($null -eq $stream) { return '' }
        $reader = [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8)
        try { return $reader.ReadToEnd() } finally { $reader.Close() }
    } catch { return '' }
}

# PowerShell 5.1 的 ConvertFrom-Json 在顶层是数组时，会被包成「一个元素是数组」，
# 直接 @() 包起来会得到 Count=1，随后把整个数组拼成字符串当成一个文件名（就出过这个错）。
# 这里统一摊平：确实嵌套就展开，普通对象数组原样返回。
function ConvertFrom-JsonList {
    param([string]$Json)
    if ([string]::IsNullOrWhiteSpace($Json)) { return @() }
    $parsed = $null
    try { $parsed = $Json | ConvertFrom-Json } catch { return @() }
    if ($parsed -is [System.Array]) { return $parsed }
    $list = [System.Collections.Generic.List[object]]::new()
    foreach ($x in @($parsed)) {
        if ($null -eq $x) { continue }
        if ($x -is [System.Array]) { foreach ($y in $x) { [void]$list.Add($y) } } else { [void]$list.Add($x) }
    }
    return , $list.ToArray()
}

# ConvertFrom-Json 在几 MB 的数组上要几十秒（PowerShell 5.1 的实现很慢）。
# 手机文件清单动辄几 MB，用 .NET 的序列化器解析，快一到两个数量级。
function ConvertFrom-JsonFast {
    param([string]$Json)
    if ([string]::IsNullOrWhiteSpace($Json)) { return ,@() }
    try {
        Add-Type -AssemblyName System.Web.Extensions -ErrorAction SilentlyContinue
        $ser = [System.Web.Script.Serialization.JavaScriptSerializer]::new()
        $ser.MaxJsonLength = [int]::MaxValue
        $obj = $ser.DeserializeObject($Json)
        if ($null -eq $obj) { return ,@() }
        # 逗号运算符阻止 PowerShell 管道拆包：否则单元素数组退化成单个 Dictionary，
        # $items.Count 变成字典键数（5）而不是文件数 1，进度分母与索引全部错乱。
        if ($obj -is [System.Array]) { return ,$obj }
        return ,@($obj)
    } catch {
        return ,(ConvertFrom-JsonList $Json)
    }
}

# 手动拼 JSON 字符串数组：避免 PowerShell 5.1 ConvertTo-Json 把单元素数组解包成字符串，
# 或在空数组时产生歧义输出。元素一律经 ConvertTo-Json 转义。
function ConvertTo-JsonArray {
    param([string[]]$Items)
    if ($null -eq $Items -or $Items.Count -eq 0) { return '[]' }
    $sb = [Text.StringBuilder]::new()
    [void]$sb.Append('[')
    for ($i = 0; $i -lt $Items.Count; $i++) {
        if ($i -gt 0) { [void]$sb.Append(',') }
        [void]$sb.Append((ConvertTo-Json -InputObject ([string]$Items[$i]) -Compress))
    }
    [void]$sb.Append(']')
    return $sb.ToString()
}

function Get-RequestJson {
    param($Context)
    # 一次查询即可：旧写法对 Get-DiskInfo 调了 4 次（每次都做磁盘 IO + 可写探测）。
    $d = Get-DiskInfo
    return (@{
        root = $script:Data
        disk = @{
            fs = [string]$d.Fs
            free = [long]$d.Free
            total = [long]$d.Total
            writable = [bool]$d.Writable
        }
        folders = @(Get-Folders)
        push = @{
            active = [bool]$script:Runtime.Push.active
            done = [int]$script:Runtime.Push.done
            total = [int]$script:Runtime.Push.total
            bytes = [long]$script:Runtime.Push.bytes
            skipped = [int]$script:Runtime.Push.skipped
            failed = [int]$script:Runtime.Push.failed
            current = [string]$script:Runtime.Push.current
            lastAt = [long]$script:Runtime.Push.lastAt
        }
    } | ConvertTo-Json -Depth 6 -Compress)
}

function Send-FileResponse {
    param($Context, [string]$Category, [string]$Date, [string]$Name)
    try {
        if ($script:Categories -notcontains $Category) { Write-HttpText $Context 400 '{"ok":false,"error":"分类不合法"}'; return }
        if ($Date -notmatch '^\d{4}-\d{2}-\d{2}$') { Write-HttpText $Context 400 '{"ok":false,"error":"日期不合法"}'; return }
        if ([string]::IsNullOrWhiteSpace($Name) -or $Name.Contains('..') -or $Name.IndexOfAny([char[]]@('\','/')) -ge 0) {
            Write-HttpText $Context 400 '{"ok":false,"error":"文件名不合法"}'
            return
        }
        $path = Join-Path (Join-Path (Join-Path $script:Data $Category) $Date) $Name
        if (-not (Test-Path -LiteralPath $path -PathType Leaf)) { Write-HttpText $Context 404 '{"ok":false,"error":"文件不存在"}'; return }
        $file = [IO.FileInfo]::new($path)
        $totalLen = [long]$file.Length
        $startByte = [long]0
        $endByte = if ($totalLen -gt 0) { $totalLen - 1 } else { 0 }
        $partial = $false
        $rangeHeader = [string]$Context.Request.Headers['Range']
        if (-not [string]::IsNullOrWhiteSpace($rangeHeader) -and $totalLen -gt 0) {
            $m = [regex]::Match($rangeHeader, '^bytes=(\d+)-(\d*)$')
            if ($m.Success) {
                $reqStart = [long]$m.Groups[1].Value
                if ($reqStart -ge $totalLen) {
                    try {
                        $Context.Response.StatusCode = 416
                        $Context.Response.Headers.Add('Content-Range', ('bytes */' + $totalLen))
                        $Context.Response.ContentLength64 = 0
                        $Context.Response.OutputStream.Close()
                    } catch { }
                    return
                }
                $startByte = $reqStart
                if ($m.Groups[2].Success -and $m.Groups[2].Value.Length -gt 0) {
                    $reqEnd = [long]$m.Groups[2].Value
                    if ($reqEnd -lt $totalLen) { $endByte = $reqEnd }
                }
                $partial = $true
            }
        }
        $bodyLen = if ($totalLen -gt 0) { $endByte - $startByte + 1 } else { 0 }
        $Context.Response.StatusCode = if ($partial) { 206 } else { 200 }
        $Context.Response.ContentType = 'application/octet-stream'
        $Context.Response.ContentLength64 = $bodyLen
        if ($partial) { $Context.Response.Headers.Add('Content-Range', ('bytes ' + $startByte + '-' + $endByte + '/' + $totalLen)) }
        if (-not [string]::IsNullOrEmpty($script:PcServerAuthProof)) { $Context.Response.AddHeader('X-PJM-Server-Auth', $script:PcServerAuthProof) }
        $Context.Response.AddHeader('Content-Disposition', ('attachment; filename*=UTF-8''' + [Uri]::EscapeDataString($Name)))
        $stream = [IO.File]::Open($path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
        try {
            if ($startByte -gt 0) { $stream.Seek($startByte, [IO.SeekOrigin]::Begin) | Out-Null }
            $buffer = [byte[]]::new(262144)
            $remain = [long]$bodyLen
            while ($remain -gt 0) {
                $want = [int][Math]::Min([long]$buffer.Length, $remain)
                $read = $stream.Read($buffer, 0, $want)
                if ($read -le 0) { break }
                $Context.Response.OutputStream.Write($buffer, 0, $read)
                $remain -= $read
            }
        } finally { $stream.Dispose() }
        $Context.Response.OutputStream.Close()
    } catch { Write-Log ('发送文件失败：' + $_.Exception.Message) '警告' }
}

function Get-PushLedgerPath {
    return (Join-Path $script:Data '.pjm-push.tsv')
}

function Initialize-PushLedger {
    param($Runtime)
    [void](Invoke-WithLedgerLock {
        $ledger = $Runtime.Ledger
        if ([bool]$ledger.loaded) { return }
        $path = Get-PushLedgerPath
        if (Test-Path -LiteralPath $path) {
            try {
                foreach ($line in [IO.File]::ReadAllLines($path, $script:Utf8)) {
                    if ([string]::IsNullOrWhiteSpace($line)) { continue }
                    $tab = $line.IndexOf([char]9)
                    if ($tab -le 0) { continue }
                    $key = $line.Substring(0, $tab)
                    $ledger.map.TryAdd($key, $line.Substring($tab + 1)) | Out-Null
                }
            } catch { Write-Log ('推送记录读取失败：' + $_.Exception.Message) '警告' }
        }
        # 加载完成后再置位：旧实现先置位再读，并发时另一 runspace 会读到空账本
        $ledger.loaded = $true
    })
}

function Add-PushLedgerEntry {
    param($Runtime, [string]$Key, [string]$RelativePath)
    if ([string]::IsNullOrWhiteSpace($Key)) { return }
    [void](Invoke-WithLedgerLock {
        $Runtime.Ledger.map[$Key] = $RelativePath
        # 新增已传记录立即使已传清单缓存失效（下次预筛立刻看到新文件，不受 10 秒 TTL 滞后影响）
        $Runtime.State.PushedCacheAt = [long]0
        if ($Runtime.State.PushedScopeCache -is [hashtable]) {
            $catPart = $Key.Split('|')[0]
            foreach ($ck in @($Runtime.State.PushedScopeCache.Keys)) {
                if ($ck.StartsWith($catPart + '|') -or $ck -eq '*') { $Runtime.State.PushedScopeCache.Remove($ck) }
            }
        }
        try {
            [IO.File]::AppendAllText((Get-PushLedgerPath), $Key + [char]9 + $RelativePath + [Environment]::NewLine, $script:Utf8)
        } catch { Write-Log ('推送记录写入失败：' + $_.Exception.Message) '错误' }
    })
}

# 推送是否还在进行：手机端 10 秒没有任何字节进来就认为已经停了，
# 否则手机断线会把「接收中」永远挂在那里，电脑端再也点不了接收。
function Test-PushLive {
    param($Runtime)
    $p = $Runtime.Push
    if ($null -eq $p -or -not [bool]$p.active) { return $false }
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    return (($now - [long]$p.lastAt) -lt 10000)
}

# ============================================================================
# 快速上传通道（手机「发到电脑」专用，端口 8789）
#
# 背景：原上传走 HttpListener（HTTP.sys 内核驱动），实测每请求约 93ms，
# 大量小文件只有约 10 MB/s；同样的请求用裸 TcpListener 只要 25ms。
# 瓶颈在 HttpListener 本身而非 USB/磁盘/语言（C#/PS/Python 都慢）。
# 这里只用裸 TCP 手写这一个固定协议的请求解析，其余接口仍走 HttpListener：
#   POST / HTTP/1.1
#   Content-Length: <字节数>
#   X-PJM-Cat / X-PJM-Date / X-PJM-Name / X-PJM-Uuid / X-PJM-Index / X-PJM-Total
#   X-PJM-Nonce / X-PJM-Timestamp / X-PJM-Auth (HMAC challenge, path '/', method POST)
#   <body>
# 返回一行 JSON：{"ok":true,...} 或 {"ok":false,"error":"..."}
# 注意：手机端会先经 adb reverse tcp:8789 连到本端口，全程走 USB，不耗手机流量。
# ============================================================================
$script:FastUploadCode = @'
using System;
using System.IO;
using System.Net.Sockets;
using System.Text;

public class PjmFastUpload
{
    public sealed class Req
    {
        public string Cat, Date, Name, Uuid, Nonce, Timestamp, Auth, Token;
        public int Index, Total;
        public long Length;
    }

    public static Req ReadRequest(Stream ns, byte[] buf)
    {
        var head = new MemoryStream();
        while (true)
        {
            int b = ns.ReadByte();
            if (b < 0) return null;
            head.WriteByte((byte)b);
            int n = (int)head.Length;
            if (n >= 4 && head.GetBuffer()[n-4] == 13 && head.GetBuffer()[n-3] == 10
                       && head.GetBuffer()[n-2] == 13 && head.GetBuffer()[n-1] == 10) break;
            if (n > 8192) throw new Exception("request header too large");
        }
        var text = Encoding.UTF8.GetString(head.GetBuffer(), 0, (int)head.Length);
        var req = new Req();
        bool first = true;
        foreach (var raw in text.Split(new char[] { (char)10 }, StringSplitOptions.None))
        {
            if (first) { first = false; continue; }
            int c = raw.IndexOf(':');
            if (c < 0) continue;
            string k = raw.Substring(0, c).Trim().ToLowerInvariant();
            string v = raw.Substring(c + 1).Trim();
            switch (k)
            {
                case "content-length": long.TryParse(v, out req.Length); break;
                case "x-pjm-cat": req.Cat = v; break;
                case "x-pjm-date": req.Date = v; break;
                case "x-pjm-name": req.Name = v; break;
                case "x-pjm-uuid": req.Uuid = v; break;
                case "x-pjm-index": int.TryParse(v, out req.Index); break;
                case "x-pjm-total": int.TryParse(v, out req.Total); break;
                case "x-pjm-nonce": req.Nonce = v; break;
                case "x-pjm-timestamp": req.Timestamp = v; break;
                case "x-pjm-auth": req.Auth = v; break;
                case "x-pjm-token": req.Token = v; break;
            }
        }
        return req;
    }

    public static long CopyBody(Stream ns, Stream fs, long len, byte[] buf)
    {
        long remain = len;
        while (remain > 0)
        {
            int want = (int)Math.Min(buf.Length, remain);
            int n = ns.Read(buf, 0, want);
            if (n <= 0) break;
            fs.Write(buf, 0, n);
            remain -= n;
        }
        return len - remain;
    }

    public static void WriteOk(Stream ns, bool ok, string json)
    {
        WriteOk(ns, ok, json, null);
    }

    public static void WriteOk(Stream ns, bool ok, string json, string serverAuth)
    {
        byte[] body = Encoding.UTF8.GetBytes(json);
        string CRLF = "" + (char)13 + (char)10;
        string proof = string.IsNullOrEmpty(serverAuth) ? "" : ("X-PJM-Server-Auth: " + serverAuth + CRLF);
        byte[] head = Encoding.ASCII.GetBytes("HTTP/1.1 " + (ok ? "200 OK" : "400 Bad Request") + CRLF +
            "Content-Type: application/json; charset=utf-8" + CRLF +
            "Content-Length: " + body.Length + CRLF + proof +
            "Connection: keep-alive" + CRLF + CRLF);
        ns.Write(head, 0, head.Length);
        ns.Write(body, 0, body.Length);
        ns.Flush();
    }

    public static void WriteOkWithTime(Stream ns, string json, string serverTimeMs)
    {
        byte[] body = Encoding.UTF8.GetBytes(json);
        string CRLF = "" + (char)13 + (char)10;
        string tsLine = string.IsNullOrEmpty(serverTimeMs) ? "" : ("X-PJM-Server-Time: " + serverTimeMs + CRLF);
        byte[] head = Encoding.ASCII.GetBytes("HTTP/1.1 401 Unauthorized" + CRLF +
            "Content-Type: application/json; charset=utf-8" + CRLF +
            "Content-Length: " + body.Length + CRLF + tsLine +
            "Connection: keep-alive" + CRLF + CRLF);
        ns.Write(head, 0, head.Length);
        ns.Write(body, 0, body.Length);
        ns.Flush();
    }
    public static long SkipBody(Stream ns, long len, byte[] buf)
    {
        long remain = len;
        while (remain > 0)
        {
            int want = (int)Math.Min(buf.Length, remain);
            int n = ns.Read(buf, 0, want);
            if (n <= 0) break;
            remain -= n;
        }
        return len - remain;
    }
}
'@
if (-not ('PjmFastUpload' -as [type])) {
    Add-Type -TypeDefinition $script:FastUploadCode -Language CSharp
}

function Receive-FastUpload {
    param($Stream, $Runtime, $Req)
    $cat = [string]$Req.Cat
    $date = [string]$Req.Date
    $name = [string]$Req.Name
    $uuid = [string]$Req.Uuid
    $length = [long]$Req.Length
    $index = [int]$Req.Index
    $number = [int]$Req.Total
    $buf = [byte[]]::new(262144)

    $fastHeaders = @{ 'x-pjm-nonce' = [string]$Req.Nonce; 'x-pjm-timestamp' = [string]$Req.Timestamp; 'x-pjm-auth' = [string]$Req.Auth; 'x-pjm-token' = [string]$Req.Token }
    if (-not (Test-PcRequestToken -Runtime $Runtime -Headers $fastHeaders -Method 'POST' -PathAndQuery '/')) {
        [void][PjmFastUpload]::SkipBody($Stream, $length, $buf)
        $tsHdr = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds().ToString([Globalization.CultureInfo]::InvariantCulture)
        [PjmFastUpload]::WriteOkWithTime($Stream, '{"ok":false,"error":"auth","upgrade":1}', $tsHdr)
        return
    }
    $fastProof = $script:PcServerAuthProof
    if ($script:Categories -notcontains $cat) {
        [void][PjmFastUpload]::SkipBody($Stream, $length, $buf)
        [PjmFastUpload]::WriteOk($Stream, $false, '{"ok":false,"error":"bad category"}')
        return
    }
    if ($date -notmatch '^\d{4}-\d{2}-\d{2}$') {
        [void][PjmFastUpload]::SkipBody($Stream, $length, $buf)
        [PjmFastUpload]::WriteOk($Stream, $false, '{"ok":false,"error":"bad date"}')
        return
    }
    try {
        Test-Fat32FileLimit -Bytes $length
        if (-not (Test-DiskSpaceEnough -NeedBytes $length)) { throw '电脑可用磁盘空间不足' }
    }
    catch {
        $msg = $_.Exception.Message
        [void][PjmFastUpload]::SkipBody($Stream, $length, $buf)
        [PjmFastUpload]::WriteOk($Stream, $false, ('{"ok":false,"error":' + (ConvertTo-Json -InputObject $msg) + '}'), '')
        return
    }

    $safe = Get-SafeName $name
    $dir = Join-Path (Join-Path $script:Data $cat) $date
    if (-not (Test-Path -LiteralPath $dir)) { [void](New-Item -ItemType Directory -Path $dir -Force) }

    $push = $Runtime.Push
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if (($now - [long]$push.lastAt) -gt 15000) {
        $push.done = 0; $push.bytes = [long]0; $push.skipped = 0; $push.failed = 0; $push.startedAt = $now
    }
    $push.active = $true
    $push.current = $safe
    if ($number -gt 0) { $push.total = $number }
    $push.lastAt = $now

    if ([string]::IsNullOrWhiteSpace($uuid)) { $uuid = $safe }
    $ledgerKey = $cat + '|' + $uuid
    Initialize-PushLedger -Runtime $Runtime
    $known = ''
    $tmpKnown = ''
    if ($Runtime.Ledger.map.TryGetValue($ledgerKey, [ref]$tmpKnown)) { $known = $tmpKnown }
    $knownFull = if (-not [string]::IsNullOrEmpty($known)) { Join-Path $script:Data $known } else { $null }
    if ($null -ne $knownFull -and (Test-Path -LiteralPath $knownFull -PathType Leaf)) {
        $knownLen = [long](Get-Item -LiteralPath $knownFull).Length
        if ($knownLen -eq $length) {
            [void][PjmFastUpload]::SkipBody($Stream, $length, $buf)
            $push.skipped = [int]$push.skipped + 1
            $push.done = [Math]::Max([int]$push.done, $index)
            $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            [PjmFastUpload]::WriteOk($Stream, $true, '{"ok":true,"skipped":true}', $fastProof)
            return
        }
    }

    $target = Get-UniqueTarget -Directory $dir -FileName $safe
    $part = Get-PushPartPath -Category $cat -Date $date -Identity ($ledgerKey + '|' + $safe)
    $fs = $null
    try {
        if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        $fs = [IO.File]::Open($part, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        $winStartMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        $written = [PjmFastUpload]::CopyBody($Stream, $fs, $length, $buf)
        $fs.Dispose(); $fs = $null
        if ($length -ge 0 -and $written -ne $length) { throw ('接收长度不一致：期望 ' + $length + '，实际 ' + $written) }
        [IO.File]::Move($part, $target.Path)
        Add-PushLedgerEntry -Runtime $Runtime -Key $ledgerKey -RelativePath ($cat + '/' + $date + '/' + $target.Name)
        Update-FoldersCacheIncremental -Runtime $Runtime -Category $cat -Date $date -AddedBytes $written
        $push.done = if ($index -gt 0) { $index } else { [int]$push.done + 1 }
        $push.bytes = [long]$push.bytes + $written
        $winEndMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        if ([long]$push.winAt -eq 0) { $push.winAt = $winStartMs; $push.winBytes = 0 }
        $elapsedMs = $winEndMs - [long]$push.winAt
        if ($elapsedMs -ge 1000) {
            $push.speedBps = [long](($push.bytes - [long]$push.winBytes) * 1000 / $elapsedMs)
            $push.winAt = $winEndMs
            $push.winBytes = [long]$push.bytes
        }
        $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        Write-Log ('已接收：' + $target.Name + '（' + (Format-Bytes $written) + '）')
        $json = '{"ok":true,"skipped":false,"name":' + (ConvertTo-Json -InputObject $target.Name) + ',"size":' + $written + '}'
        [PjmFastUpload]::WriteOk($Stream, $true, $json, $fastProof)
    } catch {
        $errMsg = [string]$_.Exception.Message
        if ($null -ne $fs) { try { $fs.Dispose() } catch { } }
        try { if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force } } catch { }
        # 手机主动点停止或直接拔线时 body 未发完（EOF / 连接重置）：属于取消而非失败，不计 failed、不刷错误日志
        if ($errMsg -like '接收长度不一致*' -or $errMsg -like '*forcibly closed*' -or $errMsg -like '*closed*') {
            $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            Write-Log ('手机取消或中断推送（连接已断开），已清理未完成临时文件：' + $safe)
            try { [PjmFastUpload]::WriteOk($Stream, $false, '{"ok":false,"error":"aborted"}', $fastProof) } catch { }
        } else {
            $push.failed = [int]$push.failed + 1
            Write-Log ('接收文件失败：' + $errMsg) '错误'
            try { [PjmFastUpload]::WriteOk($Stream, $false, ('{"ok":false,"error":' + (ConvertTo-Json -InputObject $errMsg) + '}'), $fastProof) } catch { }
        }
    }
}

function Invoke-FastUploadLoop {
    param($Runtime)
    $listener = $null
    try {
        $listener = [System.Net.Sockets.TcpListener]::new([System.Net.IPAddress]::Loopback, $script:LocalFastPort)
        $listener.Server.NoDelay = $true
        $listener.Start()
        $Runtime.FastListener = $listener
        Write-Log ('快速上传通道已启动：127.0.0.1:' + $script:LocalFastPort)
        while (-not $Runtime.QuitEvent.WaitOne(0)) {
            $client = $null
            try {
                $client = $listener.AcceptTcpClient()
            } catch {
                if ($Runtime.QuitEvent.WaitOne(0)) { break }
                Start-Sleep -Milliseconds 200
                continue
            }
            try {
                $client.NoDelay = $true
                $ns = $client.GetStream()
                $ns.ReadTimeout = 120000
                $ns.WriteTimeout = 30000
                $buf = [byte[]]::new(262144)
                while (-not $Runtime.QuitEvent.WaitOne(0)) {
                    $req = [PjmFastUpload]::ReadRequest($ns, $buf)
                    if ($null -eq $req) { break }
                    Receive-FastUpload -Stream $ns -Runtime $Runtime -Req $req
                }
            } catch {
                Write-Log ('快速上传连接异常：' + $_.Exception.Message) '警告'
            } finally {
                try { $client.Close() } catch { }
            }
        }
    } catch {
        Write-Log ('快速上传通道启动失败：' + $_.Exception.Message) '错误'
    } finally {
        if ($null -ne $listener) { try { $listener.Stop() } catch { } }
        $Runtime.FastListener = $null
    }
}

function Receive-UploadFile {
    param($Context, $Runtime)
    $query = $Context.Request.QueryString
    $cat = [string]$query['cat']
    $date = [string]$query['date']
    $name = [string]$query['name']
    if ($script:Categories -notcontains $cat) { Write-HttpText $Context 400 '{"ok":false,"error":"分类不合法"}'; return }
    if ($date -notmatch '^[0-9]{4}-[0-9]{2}-[0-9]{2}$') { Write-HttpText $Context 400 '{"ok":false,"error":"日期不合法"}'; return }
    $safe = Get-SafeName $name
    $dir = Join-Path (Join-Path $script:Data $cat) $date
    if (-not (Test-Path -LiteralPath $dir)) { [void](New-Item -ItemType Directory -Path $dir -Force) }
    $length = [long]$Context.Request.ContentLength64
    # 与 pull 路径一致：FAT32 4GB 门禁必须在建 .part 之前。
    # 注意要先耗尽请求流或返回错误，否则手机端会一直等响应；这里直接 500 返回。
    try {
        Test-Fat32FileLimit -Bytes $length
        if (-not (Test-DiskSpaceEnough -NeedBytes $length)) { throw '电脑可用磁盘空间不足' }
    }
    catch {
        $msg = $_.Exception.Message
        Write-Log ('拒绝接收：' + $msg) '错误'
        $authHdr = $script:PcServerAuthProof
        try { Write-HttpText $Context 500 ('{"ok":false,"error":' + (ConvertTo-Json -InputObject $msg) + '}') } catch { }
        return
    }
    $index = [int]$Context.Request.Headers['X-PJM-Index']
    $number = [int]$Context.Request.Headers['X-PJM-Total']
    $push = $Runtime.Push
    $now = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    # 上次推送已经停了 15 秒以上：这次是新一轮，计数从头开始
    if (($now - [long]$push.lastAt) -gt 15000) {
        $push.done = 0
        $push.bytes = [long]0
        $push.skipped = 0
        $push.failed = 0
        $push.startedAt = $now
    }
    $push.active = $true
    $push.current = $safe
    if ($number -gt 0) { $push.total = $number }
    $push.lastAt = $now
    $input = $Context.Request.InputStream

    # 按 uuid 认文件：这个文件以前收过（改名、换入库日期也算同一个），就不再重复落盘
    $uuid = [string]$query['uuid']
    if ([string]::IsNullOrWhiteSpace($uuid)) { $uuid = $safe }
    $ledgerKey = $cat + '|' + $uuid
    Initialize-PushLedger -Runtime $Runtime
    $known = ''
    $tmpKnown = ''
    if ($Runtime.Ledger.map.TryGetValue($ledgerKey, [ref]$tmpKnown)) { $known = $tmpKnown }
    $knownFull = if (-not [string]::IsNullOrEmpty($known)) { Join-Path $script:Data $known } else { $null }
    if ($null -ne $knownFull -and (Test-Path -LiteralPath $knownFull -PathType Leaf)) {
        $knownLen = [long](Get-Item -LiteralPath $knownFull).Length
        if ($knownLen -eq $length) {
            $buffer = [byte[]]::new(262144)
            try { while ($input.Read($buffer, 0, $buffer.Length) -gt 0) { } } catch { }
            $push.skipped = [int]$push.skipped + 1
            $push.done = [Math]::Max([int]$push.done, $index)
            $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            Write-HttpText $Context 200 '{"ok":true,"skipped":true}'
            return
        }
    }

    $target = Get-UniqueTarget -Directory $dir -FileName $safe
    # P1-2：与 pull 一致，按内容身份派生唯一 part 名（uuid + 安全名）。
    $part = Get-PushPartPath -Category $cat -Date $date -Identity ($ledgerKey + '|' + $safe)
    $stream = $null
    try {
        # P1-2：push 不续传，先清掉上次中断留下的同名残留（否则 CreateNew 会失败），
        # 再用 CreateNew 原子创建：两路并发同 identity 时只有一路能成功，
        # 另一路抛 IOException，避免交叉写同一个文件。
        if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force }
        $stream = [IO.File]::Open($part, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        $buffer = [byte[]]::new(262144)
        $written = [long]0
        $lastTick = $now
        $winAt = $now
        $winBytes = [long]$push.bytes
        $push.speedBps = [long]0
        while ($true) {
            $read = $input.Read($buffer, 0, $buffer.Length)
            if ($read -le 0) { break }
            $stream.Write($buffer, 0, $read)
            $written += $read
            $push.bytes = [long]$push.bytes + $read
            $t = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            if (($t - $lastTick) -gt 400) { $push.lastAt = $t; $lastTick = $t }
            # 1 秒滑窗速率：增量字节 / 间隔秒数（无锁字段写入，展示用）
            if ($t -gt $winAt) {
                $winSec = [Math]::Max(0.05, ($t - $winAt) / 1000.0)
                if ($winSec -ge 1.0) {
                    $push.speedBps = [long](($push.bytes - $winBytes) / $winSec)
                    $winAt = $t
                    $winBytes = [long]$push.bytes
                }
            }
        }
        $stream.Dispose()
        $stream = $null
        if ($length -ge 0 -and $written -ne $length) { throw ('接收长度不一致：期望 ' + $length + '，实际 ' + $written) }
        [IO.File]::Move($part, $target.Path)
        Add-PushLedgerEntry -Runtime $Runtime -Key $ledgerKey -RelativePath ($cat + '/' + $date + '/' + $target.Name)
        Update-FoldersCacheIncremental -Runtime $Runtime -Category $cat -Date $date -AddedBytes $written
        $push.done = if ($index -gt 0) { $index } else { [int]$push.done + 1 }
        $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
        Write-Log ('已接收：' + $target.Name + '（' + (Format-Bytes $written) + '）')
        $json = '{"ok":true,"skipped":false,"name":' + (ConvertTo-Json -InputObject $target.Name) + ',"size":' + $written + '}'
        Write-HttpText $Context 200 $json
    } catch {
        $errMsg = [string]$_.Exception.Message
        if ($null -ne $stream) { try { $stream.Dispose() } catch { } }
        try { if (Test-Path -LiteralPath $part) { Remove-Item -LiteralPath $part -Force } } catch { }
        # 手机主动取消/断线时请求流未收完：不算电脑端失败，不刷错误日志
        if ($errMsg -like '接收长度不一致*') {
            $push.lastAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            Write-Log ('手机取消或中断推送（请求未收完），已清理未完成临时文件：' + $safe)
            try { Write-HttpText $Context 200 '{"ok":false,"error":"aborted"}' } catch { }
        } else {
            $push.failed = [int]$push.failed + 1
            Write-Log ('接收文件失败：' + $errMsg) '错误'
            try { Write-HttpText $Context 500 ('{"ok":false,"error":' + (ConvertTo-Json -InputObject $errMsg) + '}') } catch { }
        }
    }
}

function Invoke-ServerLoop {
    param($Runtime)
    $listener = $null
    try {
        $listener = [System.Net.HttpListener]::new()
        $listener.Prefixes.Add('http://127.0.0.1:' + $script:LocalPullPort + '/')
        $listener.Start()
        $Runtime.Listener = $listener
        Write-Log ('电脑端取回服务已启动：电脑 127.0.0.1:' + $script:LocalPullPort + '（手机经 reverse 访问 8788）')
        # P1-4：连续 GetContext 失败计数。listener 可能已被外部 Stop()（如退出流程）
        # 或端口被临时占用，单纯 continue 会变成刷日志死循环，故达到阈值尝试重启。
        $contextFailures = 0
        while (-not $Runtime.QuitEvent.WaitOne(0)) {
            $ctx = $null
            try {
                $ctx = $listener.GetContext()
                $contextFailures = 0
            }
            catch {
                if ($Runtime.QuitEvent.WaitOne(0)) { break }
                $contextFailures++
                # P1-4：单次 GetContext 异常（客户端断连、临时 socket 错误）不该终止整个服务。
                # 旧实现直接 break，一次抖动就让电脑端取回服务永久停摆。
                if ($contextFailures -ge 5) {
                    Write-Log ('取回服务连续异常 ' + $contextFailures + ' 次，尝试重启监听：' + $_.Exception.Message) '错误'
                    try { $listener.Stop(); $listener.Close() } catch { }
                    try {
                        $fresh = [System.Net.HttpListener]::new()
                        $fresh.Prefixes.Add('http://127.0.0.1:' + $script:LocalPullPort + '/')
                        $fresh.Start()
                        $listener = $fresh
                        $Runtime.Listener = $fresh
                        $contextFailures = 0
                        Write-Log '取回服务监听已重启'
                    } catch {
                        Write-Log ('取回服务重启失败，3 秒后重试：' + $_.Exception.Message) '错误'
                        Start-Sleep -Seconds 3
                    }
                } else {
                    Write-Log ('取回服务监听异常（继续监听）：' + $_.Exception.Message) '警告'
                    Start-Sleep -Milliseconds 200
                }
                continue
            }
            try {
                $path = $ctx.Request.Url.AbsolutePath
                $query = $ctx.Request.QueryString
                $rawUrl = $ctx.Request.RawUrl
                if (-not (Test-PcRequestToken -Runtime $Runtime -Headers $ctx.Request.Headers -Method $ctx.Request.HttpMethod -PathAndQuery $rawUrl)) {
                    $script:PcServerAuthProof = ''
                    try { $ctx.Response.Headers.Add('X-PJM-Server-Time', [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds().ToString([Globalization.CultureInfo]::InvariantCulture)) } catch { }
                    Write-HttpText $ctx 401 '{"ok":false,"error":"auth","upgrade":1}'
                    continue
                }
                switch ($path) {
                    '/api/pc/state' { Write-HttpText $ctx 200 (Get-RequestJson $ctx) }
                    '/api/pc/files' {
                        $cat = [string]$query['cat']
                        $date = [string]$query['date']
                        $dir = Join-Path (Join-Path $script:Data $cat) $date
                        $items = @()
                        if ((Test-Path -LiteralPath $dir) -and $script:Categories -contains $cat -and $date -match '^\d{4}-\d{2}-\d{2}$') {
                            # 反查推送账本取原始上传身份 u（供手机取回时继承身份；查不到则留空，手机端自行回退）
                            Initialize-PushLedger -Runtime $Runtime
                            $prefix = ($cat + '/' + $date + '/').ToLowerInvariant()
                            $relToKey = @{}
                            [void](Invoke-WithLedgerLock {
                                foreach ($k in @($Runtime.Ledger.map.Keys)) {
                                    $v = [string]$Runtime.Ledger.map[$k]
                                    if ($v -and $v.ToLowerInvariant().StartsWith($prefix)) {
                                        $idx = $k.IndexOf('|')
                                        if ($idx -ge 0 -and -not $relToKey.ContainsKey($v)) { $relToKey[$v] = $k.Substring($idx + 1) }
                                    }
                                }
                            })
                            $items = @(Get-ChildItem -LiteralPath $dir -File -ErrorAction SilentlyContinue | ForEach-Object {
                                $rel = $cat + '/' + $date + '/' + $_.Name
                                $u = if ($relToKey.ContainsKey($rel)) { [string]$relToKey[$rel] } else { '' }
                                @{ name = $_.Name; size = [long]$_.Length; u = $u }
                            })
                        }
                        Write-HttpText $ctx 200 (ConvertTo-Json -InputObject @($items) -Depth 4 -Compress)
                    }
                    '/api/pc/file' {
                        Send-FileResponse $ctx ([string]$query['cat']) ([string]$query['date']) ([string]$query['name'])
                    }
                    '/api/pc/upload' {
                        # 手机端「发到电脑」：手机把文件推进来，电脑只负责落盘
                        Receive-UploadFile $ctx $Runtime
                    }
                    '/api/pc/uploaddone' {
                        $p = $Runtime.Push
                        $p.active = $false
                        $p.current = ''
                        Write-Log ('手机推送结束：完成 ' + $p.done + '/' + $p.total + ' · ' + (Format-Bytes $p.bytes) + ' · 跳过 ' + $p.skipped + ' · 失败 ' + $p.failed)
                        Write-HttpText $ctx 200 '{"ok":true}'
                    }
                    '/api/pc/diff' {
                        # Dry-run diff: pushed ledger keys present on PC for candidate scope.
                        $dCat = [string]$query['cat']
                        $dDate = [string]$query['date']
                        $hasScope = -not [string]::IsNullOrWhiteSpace($dCat) -and ($script:Categories -contains $dCat)
                        if ($hasScope -and -not [string]::IsNullOrWhiteSpace($dDate) -and $dDate -notmatch '^\d{4}-\d{2}-\d{2}$') { $hasScope = $false }
                        $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                        $scopeKey = 'diff|' + $(if ($hasScope) { $dCat + '|' + $dDate } else { '*' })
                        if ($Runtime.State.PushedScopeCache -isnot [hashtable]) { $Runtime.State.PushedScopeCache = @{} }
                        $cachedEntry = $null
                        if ($Runtime.State.PushedScopeCache.ContainsKey($scopeKey)) { $cachedEntry = $Runtime.State.PushedScopeCache[$scopeKey] }
                        if ($null -ne $cachedEntry -and ($nowMs - [long]$cachedEntry.At) -lt 10000) {
                            Write-HttpText $ctx 200 ([string]$cachedEntry.Json)
                            break
                        }
                        Initialize-PushLedger -Runtime $Runtime
                        $snapshot = @()
                        [void](Invoke-WithLedgerLock {
                            if ($hasScope) {
                                $prefix = $dCat + '|'
                                $snapshot = @($Runtime.Ledger.map.GetEnumerator() | Where-Object { ([string]$_.Key).StartsWith($prefix, [StringComparison]::Ordinal) } | ForEach-Object { ([string]$_.Key) + [char]1 + ([string]$_.Value) })
                            } else {
                                $snapshot = @($Runtime.Ledger.map.GetEnumerator() | ForEach-Object { ([string]$_.Key) + [char]1 + ([string]$_.Value) })
                            }
                        })
                        $presentRel = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
                        $catsToScan = if ($hasScope) { @($dCat) } else { $script:Categories }
                        foreach ($sc in $catsToScan) {
                            $catDir = Join-Path $script:Data $sc
                            if (-not (Test-Path -LiteralPath $catDir -PathType Container)) { continue }
                            if ($hasScope -and -not [string]::IsNullOrWhiteSpace($dDate)) {
                                $dayDir = Join-Path $catDir $dDate
                                if (-not (Test-Path -LiteralPath $dayDir -PathType Container)) { continue }
                                foreach ($fp in [IO.Directory]::EnumerateFiles($dayDir, '*', [IO.SearchOption]::TopDirectoryOnly)) {
                                    [void]$presentRel.Add($sc + '/' + $dDate + '/' + [IO.Path]::GetFileName($fp))
                                }
                            } else {
                                foreach ($fp in [IO.Directory]::EnumerateFiles($catDir, '*', [IO.SearchOption]::AllDirectories)) {
                                    [void]$presentRel.Add($fp.Substring($script:Data.Length).TrimStart('\\', '/').Replace('\\', '/'))
                                }
                            }
                        }
                        $keys = [System.Collections.Generic.List[string]]::new()
                        foreach ($entry in $snapshot) {
                            $sep = $entry.IndexOf([char]1)
                            if ($sep -le 0) { continue }
                            $k = $entry.Substring(0, $sep)
                            $rel = $entry.Substring($sep + 1)
                            if ($presentRel.Contains($rel)) { $keys.Add($k) }
                        }
                        $jsonOut = ConvertTo-JsonArray $keys.ToArray()
                        $Runtime.State.PushedScopeCache[$scopeKey] = @{ At = $nowMs; Json = $jsonOut }
                        Write-HttpText $ctx 200 $jsonOut
                    }

                    '/api/pc/pushed' {
                        # 支持按分类（cat）或目录（cat+date）范围只返回该分类/目录已传键，手机端预筛不再拉全电脑几十万条账本。
                        $qCat = [string]$query['cat']
                        $qDate = [string]$query['date']
                        $hasScope = -not [string]::IsNullOrWhiteSpace($qCat) -and ($script:Categories -contains $qCat)
                        if ($hasScope -and -not [string]::IsNullOrWhiteSpace($qDate) -and $qDate -notmatch '^\d{4}-\d{2}-\d{2}$') { $hasScope = $false }
                        $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
                        $scopeKey = if ($hasScope) { $qCat + '|' + $qDate } else { '*' }
                        if ($Runtime.State.PushedScopeCache -isnot [hashtable]) { $Runtime.State.PushedScopeCache = @{} }
                        $cachedEntry = $null
                        if ($Runtime.State.PushedScopeCache.ContainsKey($scopeKey)) { $cachedEntry = $Runtime.State.PushedScopeCache[$scopeKey] }
                        if ($null -ne $cachedEntry -and ($nowMs - [long]$cachedEntry.At) -lt 10000) {
                            Write-HttpText $ctx 200 ([string]$cachedEntry.Json)
                            break
                        }
                        Initialize-PushLedger -Runtime $Runtime
                        $snapshot = @()
                        [void](Invoke-WithLedgerLock {
                            if ($hasScope) {
                                $prefix = $qCat + '|'
                                $snapshot = @($Runtime.Ledger.map.GetEnumerator() | Where-Object { ([string]$_.Key).StartsWith($prefix, [StringComparison]::Ordinal) } | ForEach-Object { ([string]$_.Key) + [char]1 + ([string]$_.Value) })
                            } else {
                                $snapshot = @($Runtime.Ledger.map.GetEnumerator() | ForEach-Object { ([string]$_.Key) + [char]1 + ([string]$_.Value) })
                            }
                        })
                        # 目录内文件先一次性流式枚举成 HashSet（不做每键 Test-Path），几万文件也只需几十毫秒
                        $presentRel = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
                        $catsToScan = if ($hasScope) { @($qCat) } else { $script:Categories }
                        foreach ($sc in $catsToScan) {
                            $catDir = Join-Path $script:Data $sc
                            if (-not (Test-Path -LiteralPath $catDir -PathType Container)) { continue }
                            if ($hasScope -and -not [string]::IsNullOrWhiteSpace($qDate)) {
                                $dayDir = Join-Path $catDir $qDate
                                if (-not (Test-Path -LiteralPath $dayDir -PathType Container)) { continue }
                                foreach ($fp in [IO.Directory]::EnumerateFiles($dayDir, '*', [IO.SearchOption]::TopDirectoryOnly)) {
                                    $rel = $sc + '/' + $qDate + '/' + [IO.Path]::GetFileName($fp)
                                    [void]$presentRel.Add($rel)
                                }
                            } else {
                                foreach ($fp in [IO.Directory]::EnumerateFiles($catDir, '*', [IO.SearchOption]::AllDirectories)) {
                                    $rel = $fp.Substring($script:Data.Length).TrimStart('\', '/').Replace('\', '/')
                                    [void]$presentRel.Add($rel)
                                }
                            }
                        }
                        $keys = [System.Collections.Generic.List[string]]::new()
                        foreach ($entry in $snapshot) {
                            $sep = $entry.IndexOf([char]1)
                            if ($sep -le 0) { continue }
                            $k = $entry.Substring(0, $sep)
                            $rel = $entry.Substring($sep + 1)
                            if ($presentRel.Contains($rel)) { $keys.Add($k) }
                        }
                        $jsonOut = ConvertTo-JsonArray $keys.ToArray()
                        $Runtime.State.PushedScopeCache[$scopeKey] = @{ At = $nowMs; Json = $jsonOut }
                        if (-not $hasScope) {
                            $Runtime.State.PushedCacheAt = $nowMs
                            $Runtime.State.PushedCacheJson = $jsonOut
                        }
                        Write-HttpText $ctx 200 $jsonOut
                        break
                    }
                    '/api/pc/pull' {
                        # 电脑端可选：主动把手机文件拉过来（手机推送不在进行时）；支持可选 dates 与 categories
                        $dates = @()
                        $cats = @()
                        $raw = Read-RequestBody $ctx
                        if (-not [string]::IsNullOrWhiteSpace($raw)) {
                            try {
                                $obj = $raw | ConvertFrom-Json
                                if ($null -ne $obj -and $null -ne $obj.dates) {
                                    foreach ($d in @($obj.dates)) {
                                        $s = [string]$d
                                        if ($s -match '^[0-9]{4}-[0-9]{2}-[0-9]{2}$') { $dates += $s }
                                    }
                                }
                                if ($null -ne $obj -and $null -ne $obj.categories) {
                                    foreach ($c in @($obj.categories)) {
                                        $cs = [string]$c
                                        if ($script:Categories -contains $cs) { $cats += $cs }
                                    }
                                }
                            } catch { Write-Log ('解析请求体失败：' + $_.Exception.Message) '警告' }
                            $dates = @($dates | Select-Object -Unique)
                            $cats = @($cats | Select-Object -Unique)
                        }
                        if ($Runtime.Task.active -or (Test-PushLive $Runtime)) { Write-HttpText $ctx 200 '{"ok":false,"error":"正在传输中"}'; break }
                        $started = Start-Pull -Runtime $Runtime -Mode 'pull' -Dates $dates -Categories $cats
                        if ($started) {
                            Write-HttpText $ctx 200 '{"ok":true}'
                        } else {
                            Write-HttpText $ctx 200 '{"ok":false,"error":"正在传输中"}'
                        }
                        break
                    }
                    '/api/pc/stop' {
                        Stop-Pull -Runtime $Runtime
                        Write-HttpText $ctx 200 '{"ok":true}'
                    }
                    default { Write-HttpText $ctx 404 '{"ok":false,"error":"接口不存在"}' }
                }
            } catch {
                Write-Log ('处理取回请求失败：' + $_.Exception.Message) '错误'
                try { Write-HttpText $ctx 500 '{"ok":false,"error":"内部错误"}' } catch { }
            }
        }
    } catch {
        Write-Log ('取回服务启动失败：' + $_.Exception.Message) '错误'
    } finally {
        if ($null -ne $listener) {
            try { $listener.Stop() } catch { }
            try { $listener.Close() } catch { }
        }
        $Runtime.Listener = $null
    }
}

$script:Runtime = $null
$script:Closing = $false
$script:Ui = @{}

function Enter-SingleInstance {
    # 同一工具目录只允许一个实例：防止双开后争抢端口、互删隧道、重复写账本。
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
        $key = 'PJM-Link-SingleInstance-' + ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($script:Data.ToLowerInvariant()))) -replace '-', '').Substring(0, 24)
    } finally { $sha.Dispose() }
    $created = $false
    $mutex = New-Object System.Threading.Mutex($true, $key, [ref]$created)
    if (-not $created) {
        try { $mutex.Dispose() } catch { }
        return $null
    }
    return $mutex
}

function New-Runtime {
    $state = [hashtable]::Synchronized(@{
        Adb = ''
        Device = '未连接'
        DataRoot = $script:Data
        Fs = ''
        Free = [long]0
        Total = [long]0
        Writable = $false
        Token = ''
        Serial = ''
        PreferredSerial = ''
        PushedCacheAt = [long]0
        PushedCacheJson = $null
        FoldersCache = $null
        FoldersCacheAt = [long]0
    })
    $task = [hashtable]::Synchronized(@{
        active = $false
        done = 0
        total = 0
        bytes = [long]0
        speedBps = [long]0
        skipped = 0
        failed = 0
        error = $null
        cancel = $false
    })
    # 手机推送（手机是发送方，电脑只是被动收字节）
    $push = [hashtable]::Synchronized(@{
        active = $false
        done = 0
        total = 0
        bytes = [long]0
        skipped = 0
        failed = 0
        current = ''
        startedAt = [long]0
        lastAt = [long]0
        speedBps = [long]0
        winAt = [long]0
        winBytes = [long]0
    })
    # 已接收记录：cat|uuid → 相对路径。按 uuid 记账：改名、改入库日期都不会重复接收
    $ledger = [hashtable]::Synchronized(@{ loaded = $false; map = [System.Collections.Concurrent.ConcurrentDictionary[string,string]]::new() })
    return [hashtable]::Synchronized(@{
        State = $state
        Task = $task
        Push = $push
        Ledger = $ledger
        LogQueue = [System.Collections.Concurrent.ConcurrentQueue[string]]::new()
        QuitEvent = [System.Threading.ManualResetEvent]::new($false)
        Listener = $null
        FastListener = $null
        ManualStop = $false
        ServerJob = $null
        FastJob = $null
        CurrentWeb = $null
        CurrentAdb = $null
        Job = $null
        FoldersLock = [object]::new()
        AuthLock = [object]::new()
        AuthNonces = [hashtable]::Synchronized(@{})
        AuthNonceQueue = [System.Collections.Generic.Queue[string]]::new()
    })
}

# 模拟器/MuMu 串号特征：emulator-XXXX 或 127.0.0.1:XXXX（MuMu 固定 16416 等）/ localhost:XXXX。
# 这类设备绝不能在自动模式下被当成 USB 真机连上（此前真机一拔就自动连到了 MuMu）。
function Test-IsEmulatorSerial {
    param([string]$Serial)
    if ([string]::IsNullOrEmpty($Serial)) { return $false }
    if ($Serial -match '^emulator-') { return $true }
    if ($Serial -match '^(127\.0\.0\.1|localhost):') { return $true }
    return $false
}

function Get-AdbDeviceCandidates {
    param([string]$AdbPath, $Runtime, [int]$TimeoutMs = 3000, [bool]$IncludeEmulators = $false)
    $result = [System.Collections.Generic.List[object]]::new()
    $r = Invoke-Adb -AdbPath $AdbPath -Arguments 'devices' -TimeoutMs $TimeoutMs -Runtime $Runtime
    if ($r.ExitCode -ne 0) { return $result.ToArray() }
    foreach ($line in $r.Out.Split([char[]]@(13, 10))) {
        $t = $line.Trim()
        if ([string]::IsNullOrEmpty($t) -or $t.StartsWith('List of devices')) { continue }
        if ($t -notmatch '^(\S+)\s+(device|unauthorized|offline)$') { continue }
        $serial = $Matches[1]
        $status = $Matches[2]
        $isEmu = Test-IsEmulatorSerial $serial
        if ($isEmu -and -not $IncludeEmulators) { continue }
        $kind = if ($isEmu) { '模拟器' } elseif ($serial -match ':') { '无线' } else { 'USB' }
        [void]$result.Add([pscustomobject]@{ Serial = $serial; Status = $status; Kind = $kind; Ready = ($status -eq 'device') })
    }
    return $result.ToArray()
}

function Select-AdbDevice {
    param([string]$AdbPath, $Runtime, [int]$TimeoutMs = 3000, [string]$PreferredSerial = '')
    $IncludeEmulators = $true
    $all = Get-AdbDeviceCandidates -AdbPath $AdbPath -Runtime $Runtime -TimeoutMs $TimeoutMs -IncludeEmulators $IncludeEmulators
    # 用户在下拉框明确选了哪台，就用哪台（必须当前在线且已授权）；没手动选时只自动连 USB 真机
    if (-not [string]::IsNullOrEmpty($PreferredSerial)) {
        foreach ($c in $all) { if ($c.Serial -eq $PreferredSerial -and $c.Ready) { return $c.Serial } }
        return $null
    }
    foreach ($c in $all) {
        if ($c.Ready -and -not (Test-IsEmulatorSerial $c.Serial) -and $c.Serial -notmatch ':') { return $c.Serial }
    }
    return $null
}

# P1-3：设备重连。
# 旧实现只在启动时选一次 $script:Serial，之后拔插数据线 / 换手机 / 重新授权，
# serial 就过期了：所有 adb 子命令继续带旧 -s，隧道也还绑在旧设备上，永久失效。
# 这里由 UI 定时器每 5 秒轻量检查一次：设备列表变了（或状态不是「已连接」）
# 就重选 serial 并重建 forward / reverse 隧道。
# 注意：不调用 wait-for-device —— 它会阻塞 UI 线程 10 秒；设备列表里出现
# 已授权 device 即可重建隧道，无需等待。
function Ensure-Connection {
    param($Runtime, [string]$PreferredSerial = '')
    if ($null -eq $Runtime) { return }
    $adb = [string]$Runtime.State.Adb
    if ([string]::IsNullOrEmpty($adb)) { return }
    $serial = Select-AdbDevice -AdbPath $adb -Runtime $Runtime -TimeoutMs 3000 -PreferredSerial $PreferredSerial
    if ([string]::IsNullOrEmpty($serial)) {
        $hasEmuOnly = $false
        if ([string]::IsNullOrEmpty($PreferredSerial)) {
            $cands = Get-AdbDeviceCandidates -AdbPath $adb -Runtime $Runtime -TimeoutMs 2000 -IncludeEmulators $true
            foreach ($c in $cands) { if ($c.Ready -and (Test-IsEmulatorSerial $c.Serial)) { $hasEmuOnly = $true } }
        }
        $msg = if ($hasEmuOnly) { '只检测到模拟器（未连接手机）' } elseif (-not [string]::IsNullOrEmpty($PreferredSerial)) { '所选设备未连接' } else { '未找到手机' }
        if ($Runtime.State.Device -ne $msg) {
            Write-Log ($msg + '：请连接 USB 真机（模拟器不会被自动连接），或在上方手动选择设备') '警告'
            $Runtime.State.Device = $msg
        }
        if (-not [string]::IsNullOrEmpty($script:Serial)) {
            Disconnect-OldSerialTunnels -AdbPath $adb -Runtime $Runtime
        }
        $script:Serial = $null
        $Runtime.State.Serial = ''
        return
    }
    if ($serial -eq $script:Serial -and $Runtime.State.Device -eq '已连接') {
        $Runtime.State.Serial = $serial
        $Runtime.CurrentAdb = $null
        # Token file can rotate each time transfer is re-enabled on the phone; refresh without rebuilding tunnels.
        $freshToken = Get-PjmToken -AdbPath $adb
        if (-not [string]::IsNullOrEmpty($freshToken) -and $freshToken -ne [string]$Runtime.State.Token) { $Runtime.State.Token = $freshToken }
        return
    }
    if (-not [string]::IsNullOrEmpty($script:Serial) -and $script:Serial -ne $serial) {
        Disconnect-OldSerialTunnels -AdbPath $adb -Runtime $Runtime
    }
    Write-Log ('设备变化：' + ($script:Serial) + ' → ' + $serial + '，重建 USB 隧道')
    $script:Serial = $serial
    $Runtime.State.Serial = $serial
    $fwd = Invoke-Adb -AdbPath $adb -Arguments ('forward tcp:' + $script:LocalForwardPort + ' tcp:8787') -TimeoutMs 3000 -Runtime $Runtime
    $rev = Invoke-Adb -AdbPath $adb -Arguments ('reverse tcp:8788 tcp:' + $script:LocalPullPort) -TimeoutMs 3000 -Runtime $Runtime
    $revFast = Invoke-Adb -AdbPath $adb -Arguments ('reverse tcp:8789 tcp:' + $script:LocalFastPort) -TimeoutMs 3000 -Runtime $Runtime
    if ($fwd.ExitCode -eq 0 -and $rev.ExitCode -eq 0 -and $revFast.ExitCode -eq 0) {
        $Runtime.State.Device = '已连接'
        $freshToken = Get-PjmToken -AdbPath $adb
        if (-not [string]::IsNullOrEmpty($freshToken)) { $Runtime.State.Token = $freshToken }
        Write-Log ('隧道已重建：设备 ' + $serial)
    } else {
        $Runtime.State.Device = '隧道建立失败'
        Write-Log ('隧道重建失败：forward=' + ($fwd.Err + $fwd.Out).Trim() + ' reverse=' + ($rev.Err + $rev.Out).Trim()) '错误'
    }
    # 之前若未启动取回服务（例如启动时没连上），现在补上
    if ($Runtime.State.Device -eq '已连接' -and $null -eq $Runtime.Listener -and $null -eq $Runtime.ServerJob) {
        [void](Start-Pull -Runtime $Runtime -Mode 'server')
    }
    if ($Runtime.State.Device -eq '已连接' -and $null -eq $Runtime.FastJob) {
        [void](Start-Pull -Runtime $Runtime -Mode 'fast')
    }
}
function Initialize-Connection {
    param($Runtime, [string]$PreferredSerial = '')
    $adb = Find-Adb
    if ([string]::IsNullOrEmpty($adb)) {
        $Runtime.State.Device = '未找到 adb'
        Write-Log '没有找到 adb.exe：请把 adb 放进工具目录的 adb\ 子目录，或装到 PATH' '错误'
        return
    }
    $Runtime.State.Adb = $adb
    Write-Log ('使用 adb：' + $adb)
    # 不执行 adb start-server：本机可能有其它工具（如挂机脚本）跑着不同版本号的 adb server，
    # start-server 会杀掉版本不匹配的现有 server 重启，导致别人掉线。
    # 直接执行 adb devices：已有 server 就复用，没有时 adb 自己会按需拉起。
    $r = Invoke-Adb -AdbPath $adb -Arguments 'devices' -TimeoutMs 8000 -Runtime $Runtime
    if ($r.ExitCode -ne 0) { Write-Log ('adb devices 失败：' + ($r.Err + $r.Out).Trim()) '警告' }
    # 多设备（USB + 无线调试 + 模拟器）时先选定一台，否则后面的 forward/reverse 会直接失败
    $script:Serial = Select-AdbDevice -AdbPath $adb -Runtime $Runtime -PreferredSerial $PreferredSerial
    $Runtime.State.Serial = [string]$script:Serial
    if ([string]::IsNullOrEmpty($script:Serial)) {
        $Runtime.State.Device = '未找到手机'
        Write-Log '没有检测到已授权的手机：请插好数据线并在手机上允许 USB 调试' '错误'
        return
    }
    Write-Log ('使用设备：' + $script:Serial)
    # P1-3：不再用 wait-for-device 阻塞启动（最多 10 秒且拔插后无法自愈）。
    # Select-AdbDevice 只认「已授权 device」，能选到就说明可以直接建隧道；
    # 后续由 UI 定时器的 Ensure-Connection 负责断线重连。
    $Runtime.State.Device = '正在建立隧道...'
    $r = Invoke-Adb -AdbPath $adb -Arguments ('forward tcp:' + $script:LocalForwardPort + ' tcp:8787') -TimeoutMs 8000 -Runtime $Runtime
    if ($r.ExitCode -ne 0) {
        $Runtime.State.Device = '隧道建立失败'
        Write-Log ('adb forward 失败：' + ($r.Err + $r.Out).Trim()) '错误'
        return
    }
    $Runtime.State.Device = '已连接'
    Write-Log ('USB 隧道已建立：电脑 127.0.0.1:' + $script:LocalForwardPort + ' → 手机 8787')
    # 反向隧道：手机访问 127.0.0.1:8788 时走 USB 到电脑的取回服务
    $r = Invoke-Adb -AdbPath $adb -Arguments ('reverse tcp:8788 tcp:' + $script:LocalPullPort) -TimeoutMs 8000 -Runtime $Runtime
    if ($r.ExitCode -eq 0) {
        Write-Log 'USB 反向隧道已建立：手机 127.0.0.1:8788 → 电脑取回服务'
    } else {
        Write-Log ('adb reverse 失败：' + ($r.Err + $r.Out).Trim()) '错误'
    }
    # 快速上传通道（手机 8789 → 电脑 8789），全程 USB，不走手机流量
    $rFast = Invoke-Adb -AdbPath $adb -Arguments ('reverse tcp:8789 tcp:' + $script:LocalFastPort) -TimeoutMs 8000 -Runtime $Runtime
    if ($rFast.ExitCode -eq 0) {
        Write-Log 'USB 反向隧道已建立：手机 127.0.0.1:8789 → 电脑快速上传'
    } else {
        Write-Log ('快速上传 adb reverse 失败（将回退到 8788）：' + ($rFast.Err + $rFast.Out).Trim()) '警告'
    }
    $Runtime.State.Token = Get-PjmToken -AdbPath $adb
}

function Start-Pull {
    param($Runtime, [string]$Mode = 'pull', [string[]]$Dates = @(), [string[]]$Categories = @())
    if ($Mode -eq 'pull' -and $Runtime.Task.active) { return $false }
    $rs = [runspacefactory]::CreateRunspace()
    $rs.Open()
    $rs.SessionStateProxy.SetVariable('PjmLinkJob', @{ Runtime = $Runtime; Mode = $Mode; Dates = $Dates; Categories = $Categories })
    $ps = [powershell]::Create()
    $ps.Runspace = $rs
    $quoted = "'" + $script:Path.Replace("'", "''") + "'"
    [void]$ps.AddScript('& ' + $quoted)
    $h = $ps.BeginInvoke()
    $entry = @{ Ps = $ps; Handle = $h; Runspace = $rs }
    if ($Mode -eq 'server') { $Runtime.ServerJob = $entry }
    elseif ($Mode -eq 'fast') { $Runtime.FastJob = $entry }
    else { $Runtime.Job = $entry }
    return $true
}

function Stop-Pull {
    param($Runtime, [bool]$Quiet = $false)
    try { $Runtime.Task.cancel = $true } catch { }
    try { if ($null -ne $Runtime.CurrentWeb) { $Runtime.CurrentWeb.Abort() } } catch { }
    if (-not $Quiet) { Write-Log '正在停止接收...' }
}

function Stop-TransferServices {
    # 先停监听 socket，解除 server/fast runspace 阻塞在 GetContext / AcceptTcpClient 上的等待，
    # 这样后续 Stop-JobEntry 不会卡满超时甚至挂死窗口。
    param($Runtime)
    try { if ($null -ne $Runtime.Listener) { $Runtime.Listener.Stop() } } catch { }
    try { if ($null -ne $Runtime.FastListener) { $Runtime.FastListener.Stop() } } catch { }
    $Runtime.Listener = $null
    $Runtime.FastListener = $null
}

# P2：统一的后台 runspace 释放（EndInvoke + IAsyncResult + PowerShell + Runspace）。
# pull job 与 server job 共用，避免退出时留下未释放的句柄锁住工具目录。
function Stop-JobEntry {
    param($Entry, [int]$TimeoutMs = 5000)
    if ($null -eq $Entry) { return }
    try {
        if ($null -ne $Entry.Handle -and -not $Entry.Handle.IsCompleted) {
            # 服务端/fast 循环是常驻 while 监听，不会自己结束；先尝试温和停止，最多等 800ms
            try { $Entry.Ps.BeginStop($null, $null) } catch { }
            [void]$Entry.Handle.AsyncWaitHandle.WaitOne([Math]::Min($TimeoutMs, 800))
        }
        if ($null -ne $Entry.Handle) { try { [void]$Entry.Ps.EndInvoke($Entry.Handle) } catch { } }
        try { $Entry.Handle.AsyncWaitHandle.Close() } catch { }
    } catch { }
    finally {
        try { $Entry.Ps.Dispose() } catch { }
        try { $Entry.Runspace.Dispose() } catch { }
    }
}

function Wait-PullJob {
    param($Runtime, [int]$TimeoutMs = 5000)
    if ($null -eq $Runtime.Job) { return }
    Stop-JobEntry -Entry $Runtime.Job -TimeoutMs $TimeoutMs
    $Runtime.Job = $null
}

# ============================================================================
# 检查更新：独立隐藏 powershell.exe 子进程查版本与下载，主界面 Timer 只查 HasExited（零阻塞）。
# 只替换 PJM-Link.ps1 / PJM-Link.cmd / README.md，绝不触碰 PJM-Transfer、日志或 adb。
# ============================================================================
$script:ToolVersion = '1.1.0'
$script:ToolBuild = 40
$script:UpdateState = @{ Running = $false; Kind = ''; WorkDir = ''; Proc = $null; OutFile = ''; AutoSilent = $false }

function ConvertTo-PjmVersionParts {
    param([string]$Tag)
    if ([string]::IsNullOrWhiteSpace($Tag)) { return $null }
    $t = $Tag.Trim().TrimStart('v', 'V')
    $main = ($t -split '[-+]')[0]
    $segs = $main.Split('.')
    if ($segs.Count -lt 2 -or $segs.Count -gt 4) { return $null }
    $nums = @()
    foreach ($s in $segs) {
        if ($s -notmatch '^\d{1,5}$') { return $null }
        $n = 0
        if (-not [int]::TryParse($s, [ref]$n)) { return $null }
        $nums += $n
    }
    while ($nums.Count -lt 3) { $nums += 0 }
    return ,$nums
}

function Compare-PjmVersion {
    param([string]$A, [string]$B)
    $pa = ConvertTo-PjmVersionParts $A
    $pb = ConvertTo-PjmVersionParts $B
    if ($null -eq $pa -or $null -eq $pb) { return 0 }
    for ($i = 0; $i -lt 3; $i++) {
        if ($pa[$i] -gt $pb[$i]) { return 1 }
        if ($pa[$i] -lt $pb[$i]) { return -1 }
    }
    return 0
}

# 纯决策：只有远端版本严格更高，或同 tag 但远端构建号严格更高时才允许更新，杜绝用旧包覆盖本地增强版
function Get-PjmUpdateDecision {
    param([string]$RemoteTag, [string]$LocalVersion, [int]$LocalBuild, [string]$RemoteLinkVersion = '', [int]$RemoteBuild = 0)
    # PJM Link 使用独立版本号（如 1.1.0），不再跟随手机 App 的 2.3.x。
    # 更新源严格是 GitHub：读取最新 Release tag 在仓库中附带的 tools/pc-link/PJM-Link.ps1 的 ToolVersion 与 ToolBuild。
    # 线上旧版 Release（如 v2.3.6）里的 ToolVersion 仍是 2.3.6，但它属于旧编号规则且 ToolBuild <= 36；
    # 因此构建号 ToolBuild 严格大于本地构建号才代表「更新的 Link 工具」，否则按 1.x 独立版本号比较（同代内）。
    $isLocalNewScheme = $LocalVersion -match '^1\.'
    $isRemoteNewScheme = (-not [string]::IsNullOrWhiteSpace($RemoteLinkVersion)) -and ($RemoteLinkVersion -match '^1\.')
    if ($isLocalNewScheme -and $isRemoteNewScheme -and $RemoteBuild -le $LocalBuild) {
        # 同套独立版本号且远端构建号不比本地新时，按版本号比较
        $cmpSame = Compare-PjmVersion $RemoteLinkVersion $LocalVersion
        if ($cmpSame -gt 0) {
            return @{ Status = 'updateAvailable'; Tag = [string]$RemoteTag; Reason = ('发现 PJM Link 新版本 ' + $RemoteLinkVersion + '（当前 ' + $LocalVersion + '，来自 GitHub 发布 ' + $RemoteTag + '）') }
        }
    }
    if ($RemoteBuild -gt $LocalBuild) {
        $label = if ([string]::IsNullOrWhiteSpace($RemoteLinkVersion)) { [string]$RemoteTag } else { [string]$RemoteLinkVersion }
        return @{ Status = 'updateAvailable'; Tag = [string]$RemoteTag; Reason = ('发现 PJM Link 新版本 ' + $label + '（构建 #' + $RemoteBuild + '，当前 ' + $LocalVersion + ' #' + $LocalBuild + '，来自 GitHub 发布 ' + $RemoteTag + '）') }
    }
    $remoteShown = if ($isRemoteNewScheme) { $RemoteLinkVersion } else { ('旧编号 ' + $RemoteTag + ' 附带版') }
    $why = if (-not [string]::IsNullOrWhiteSpace($RemoteTag)) {
        ('PJM Link 已是最新版本 ' + $LocalVersion + '（构建 #' + $LocalBuild + '；GitHub 最新发布 ' + $RemoteTag + ' 附带 Link ' + $remoteShown + ' #' + $RemoteBuild + '）')
    } else {
        ('PJM Link 已是最新版本 ' + $LocalVersion + '（构建 #' + $LocalBuild + '）')
    }
    return @{ Status = 'upToDate'; Tag = [string]$RemoteTag; Reason = $why }
}

function Test-PjmVersionTag {
    param([string]$Tag)
    return (-not [string]::IsNullOrWhiteSpace($Tag) -and $Tag -match '^v?\d+\.\d+(\.\d+)?([.-][0-9A-Za-z]+)?$' -and $Tag.Length -le 40)
}

function Test-PjmUpdateAssetUrl {
    param([string]$Url)
    if ([string]::IsNullOrWhiteSpace($Url)) { return $false }
    if ($Url.Contains(' ') -or $Url.Contains([char]9) -or $Url.Contains([char]39)) { return $false }
    $prefix = 'https://github.com/dhhxfggg2023/PJM/releases/download/'
    if (-not $Url.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)) { return $false }
    if (-not $Url.EndsWith('/PJM-Link.zip', [StringComparison]::OrdinalIgnoreCase)) { return $false }
    $tagPart = $Url.Substring($prefix.Length)
    $tagPart = $tagPart.Substring(0, $tagPart.Length - '/PJM-Link.zip'.Length)
    if (-not (Test-PjmVersionTag $tagPart)) { return $false }
    return $true
}

function Test-PjmRedirectHost {
    param([string]$Url)
    try {
        $u = [Uri]$Url
        if ($u.Scheme -ne 'https') { return $false }
        $hostName = $u.Host.ToLowerInvariant()
        $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com', 'github-releases.githubusercontent.com', 'codeload.github.com')
        return ($allowed -contains $hostName)
    } catch { return $false }
}

# 更新包中的脚本必须经 UTF-8 BOM + 核心标识 + PowerShell 语法三重校验，拒绝截断或乱码脚本
function Test-PjmScriptForUpdate {
    param([string]$Path)
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return @{ Ok = $false; Error = '更新包中缺少 PJM-Link.ps1' } }
    $len = ([IO.FileInfo]::new($Path)).Length
    if ($len -lt 30000 -or $len -gt 2000000) { return @{ Ok = $false; Error = ('脚本体积异常（' + $len + ' 字节），疑似下载不完整') } }
    try {
        $bytes = [IO.File]::ReadAllBytes($Path)
        if (-not ($bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)) {
            return @{ Ok = $false; Error = '脚本缺少 UTF-8 BOM，PowerShell 5.1 无法正确读取中文' }
        }
        $text = [Text.Encoding]::UTF8.GetString($bytes, 3, $bytes.Length - 3)
        if (-not ($text.Contains('function Start-MainWindow') -and $text.Contains('function Invoke-PullJob') -and $text.Contains('$script:ToolBuild'))) {
            return @{ Ok = $false; Error = '脚本内容缺少 PJM-Link 核心标识，拒绝替换' }
        }
        $errs = $null; $toks = $null
        [void][System.Management.Automation.Language.Parser]::ParseInput($text, [ref]$toks, [ref]$errs)
        if ($null -ne $errs -and $errs.Count -gt 0) {
            return @{ Ok = $false; Error = ('脚本语法检查未通过（' + $errs.Count + ' 处错误）') }
        }
        return @{ Ok = $true; Error = '' }
    } catch {
        return @{ Ok = $false; Error = ('校验脚本异常：' + $_.Exception.Message) }
    }
}

# 下载完成后在主进程做校验、备份并替换（绝不靠后台进程直接改正式文件）
function Apply-PjmUpdatePackage {
    param([string]$ExtractDir, [string]$TargetDir)
    if ([string]::IsNullOrWhiteSpace($ExtractDir) -or -not (Test-Path -LiteralPath $ExtractDir)) { return @{ Ok = $false; Error = '解压目录不存在' } }
    if ([string]::IsNullOrWhiteSpace($TargetDir) -or -not (Test-Path -LiteralPath $TargetDir)) { return @{ Ok = $false; Error = '目标目录不存在' } }
    $scriptInZip = Join-Path $ExtractDir 'PJM-Link.ps1'
    $v = Test-PjmScriptForUpdate -Path $scriptInZip
    if (-not $v.Ok) { return @{ Ok = $false; Error = $v.Error } }
    $targetScript = Join-Path $TargetDir 'PJM-Link.ps1'
    $stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
    $bak = Join-Path $TargetDir ('PJM-Link.ps1.bak-update-' + $stamp)
    try {
        if (Test-Path -LiteralPath $targetScript) { Copy-Item -LiteralPath $targetScript -Destination $bak -Force }
        Copy-Item -LiteralPath $scriptInZip -Destination $targetScript -Force
        $after = Test-PjmScriptForUpdate -Path $targetScript
        if (-not $after.Ok) {
            if (Test-Path -LiteralPath $bak) { Copy-Item -LiteralPath $bak -Destination $targetScript -Force }
            return @{ Ok = $false; Error = ('替换后校验失败，已自动恢复原脚本：' + $after.Error) }
        }
        foreach ($aux in @('PJM-Link.cmd', 'README.md')) {
            $srcAux = Join-Path $ExtractDir $aux
            if (Test-Path -LiteralPath $srcAux -PathType Leaf) { Copy-Item -LiteralPath $srcAux -Destination (Join-Path $TargetDir $aux) -Force }
        }
        return @{ Ok = $true; Error = ''; Backup = $bak }
    } catch {
        return @{ Ok = $false; Error = ('写入更新失败：' + $_.Exception.Message + '（可从备份 ' + $bak + ' 恢复）') }
    }
}

# 子进程执行的 worker 脚本正文（写入临时 UTF-8 BOM .ps1 后用 powershell.exe -File 执行）
$script:UpdateWorkerScript = @'
param([string]$WorkDir, [string]$LocalVersion, [string]$Mode, [string]$TagToFetch)
$ErrorActionPreference = 'Stop'
[System.Net.ServicePointManager]::SecurityProtocol = [System.Net.SecurityProtocolType]::Tls12
$ua = 'PJM-Link-Updater/' + $LocalVersion
$script:SysProxy = [System.Net.WebRequest]::GetSystemWebProxy()

function Test-Tag([string]$Tag) {
    return (-not [string]::IsNullOrWhiteSpace($Tag) -and $Tag -match '^v?\d+\.\d+(\.\d+)?([.-][0-9A-Za-z]+)?$' -and $Tag.Length -le 40)
}

function Test-RedirectHost([string]$Url) {
    try {
        $u = [Uri]$Url
        if ($u.Scheme -ne 'https') { return $false }
        $allowed = @('github.com', 'objects.githubusercontent.com', 'release-assets.githubusercontent.com', 'github-releases.githubusercontent.com', 'codeload.github.com')
        return ($allowed -contains $u.Host.ToLowerInvariant())
    } catch { return $false }
}

try {
    # releases/latest 302 跳转读取 tag：不占 api.github.com 匿名配额，避开共享出口 IP 403 限流
    $req = [System.Net.HttpWebRequest]::Create('https://github.com/dhhxfggg2023/PJM/releases/latest')
    $req.Method = 'GET'
    $req.AllowAutoRedirect = $false
    $req.Proxy = $script:SysProxy
    $req.UserAgent = $ua
    $req.Timeout = 12000
    $req.ReadWriteTimeout = 12000
    $resp = $req.GetResponse()
    $loc = [string]$resp.Headers['Location']
    $resp.Close()
    if ([string]::IsNullOrWhiteSpace($loc) -or $loc -notmatch '/releases/tag/([^/?#]+)') { throw ('未找到最新 Release 标签：' + $loc) }
    $remoteTag = [Uri]::UnescapeDataString($Matches[1])
    if (-not (Test-Tag $remoteTag)) { throw ('最新 Release 标签格式异常：' + $remoteTag) }

    if ($Mode -eq 'check') {
        # 计算线上资产 sha256（尝试 GitHub API，限流则返回空字符串，主进程做基本体积与脚本三重校验）
        $digest = ''
        $zipUrl = 'https://github.com/dhhxfggg2023/PJM/releases/download/' + [Uri]::EscapeDataString($remoteTag) + '/PJM-Link.zip'
        try {
            $ra = [System.Net.HttpWebRequest]::Create('https://api.github.com/repos/dhhxfggg2023/PJM/releases/latest')
            $ra.Proxy = $script:SysProxy
            $ra.UserAgent = $ua
            $ra.Timeout = 3500
            $ra.ReadWriteTimeout = 3500
            $r2 = $ra.GetResponse()
            $sr = New-Object IO.StreamReader($r2.GetResponseStream(), [Text.Encoding]::UTF8)
            $apiJson = $sr.ReadToEnd()
            $sr.Close(); $r2.Close()
            if ($apiJson -match 'PJM-Link\.zip[\s\S]{0,600}?"digest"\s*:\s*"sha256:([0-9a-fA-F]{64})"') { $digest = $Matches[1].ToLowerInvariant() }
        } catch { }
        $rbVal = 0
        try {
            $rr = [System.Net.HttpWebRequest]::Create("https://raw.githubusercontent.com/dhhxfggg2023/PJM/" + [Uri]::EscapeDataString($remoteTag) + "/tools/pc-link/PJM-Link.ps1")
            $rr.Proxy = $script:SysProxy; $rr.UserAgent = $ua; $rr.Timeout = 2500; $rr.ReadWriteTimeout = 2500
            $respR = $rr.GetResponse()
            $headBuf = New-Object byte[] 8192
            $rn = $respR.GetResponseStream().Read($headBuf, 0, 8192)
            $respR.Close()
            $hTxt = [Text.Encoding]::UTF8.GetString($headBuf, 0, [Math]::Max(0, $rn))
            if ($hTxt -match '\$script:ToolBuild\s*=\s*(\d+)') { $rbVal = [int]$Matches[1] }
        } catch { }
        @{ ok = $true; tag = $remoteTag; assetUrl = $zipUrl; sha256 = $digest; remoteBuild = $rbVal; remoteLinkVersion = $remoteLinkVer; message = '' } | ConvertTo-Json -Compress
        exit 0
    }

    # Mode = download：下载指定 tag 的 zip，优先校验 API 给出的 sha256
    $shaExpected = ''
    try {
        $ra = [System.Net.HttpWebRequest]::Create('https://api.github.com/repos/dhhxfggg2023/PJM/releases/tags/' + [Uri]::EscapeDataString($TagToFetch))
        $ra.Proxy = $script:SysProxy
            $ra.UserAgent = $ua; $ra.Timeout = 5000; $ra.ReadWriteTimeout = 5000
        $r2 = $ra.GetResponse()
        $sr = New-Object IO.StreamReader($r2.GetResponseStream(), [Text.Encoding]::UTF8)
        $apiJson = $sr.ReadToEnd(); $sr.Close(); $r2.Close()
        if ($apiJson -match 'PJM-Link\.zip[\s\S]{0,600}?"digest"\s*:\s*"sha256:([0-9a-fA-F]{64})"') { $shaExpected = $Matches[1].ToLowerInvariant() }
    } catch { }

    $zipUrl = 'https://github.com/dhhxfggg2023/PJM/releases/download/' + [Uri]::EscapeDataString($TagToFetch) + '/PJM-Link.zip'
    $outZip = Join-Path $WorkDir 'PJM-Link.zip'
    $extractDir = Join-Path $WorkDir 'extract'
    if (Test-Path -LiteralPath $WorkDir) { Remove-Item -LiteralPath $WorkDir -Recurse -Force -ErrorAction SilentlyContinue }
    New-Item -ItemType Directory -Path $extractDir -Force | Out-Null

    $cur = $zipUrl
    for ($hop = 0; $hop -lt 8; $hop++) {
        if (-not (Test-RedirectHost $cur)) { throw ('下载重定向到了非官方域名，已中止：' + $cur) }
        $dl = [System.Net.HttpWebRequest]::Create($cur)
        $dl.Proxy = $script:SysProxy
        $dl.AllowAutoRedirect = $false; $dl.UserAgent = $ua; $dl.Timeout = 30000; $dl.ReadWriteTimeout = 60000
        try { $r = $dl.GetResponse() } catch [System.Net.WebException] {
            $er = $_.Exception.Response
            if ($null -ne $er) {
                $c = [int]$er.StatusCode
                if ($c -ge 300 -and $c -lt 400) {
                    $next = [string]$er.Headers['Location']; $er.Close()
                    if ([string]::IsNullOrWhiteSpace($next)) { throw '重定向缺少目标地址' }
                    $cur = ([Uri]::new([Uri]$cur, $next)).AbsoluteUri; continue
                }
                $er.Close()
            }
            throw
        }
        $code = [int]$r.StatusCode
        if ($code -ge 300 -and $code -lt 400) {
            $next = [string]$r.Headers['Location']; $r.Close()
            if ([string]::IsNullOrWhiteSpace($next)) { throw '重定向缺少目标地址' }
            $cur = ([Uri]::new([Uri]$cur, $next)).AbsoluteUri; continue
        }
        if ($code -ne 200) { $r.Close(); throw ('下载失败：HTTP ' + $code) }
        if ($r.ContentLength -gt 100MB) { $r.Close(); throw '下载包体积异常过大' }
        $in = $r.GetResponseStream()
        $fs = [IO.File]::Open($outZip, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
        $buf = New-Object byte[] 65536
        $written = [long]0
        try {
            while (($n = $in.Read($buf, 0, $buf.Length)) -gt 0) { $fs.Write($buf, 0, $n); $written += $n; if ($written -gt 100MB) { throw '下载超出大小上限' } }
        } finally { $fs.Dispose(); $in.Close(); $r.Close() }
        break
    }
    if (-not (Test-Path -LiteralPath $outZip)) { throw '下载未完成' }
    if (-not [string]::IsNullOrEmpty($shaExpected)) {
        $actualSha = (Get-FileHash -LiteralPath $outZip -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actualSha -ne $shaExpected) { Remove-Item -LiteralPath $outZip -Force -ErrorAction SilentlyContinue; throw '更新包 SHA-256 校验不匹配，已拒绝并删除下载包' }
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    [System.IO.Compression.ZipFile]::ExtractToDirectory($outZip, $extractDir)
    @{ ok = $true; tag = $TagToFetch; sha256 = $shaExpected; message = $extractDir } | ConvertTo-Json -Compress
    exit 0
} catch {
    $msg = $_.Exception.Message
    Write-Output ('{"ok":false,"message":' + ($msg | ConvertTo-Json -Compress) + '}')
    exit 1
}
'@

function Start-PjmUpdateWorkerProcess {
    param([string]$Kind, [string]$Tag = '', [bool]$AutoSilent = $false)
    $workDir = Join-Path $env:TEMP ('pjm-link-upd-' + [Guid]::NewGuid().ToString('N').Substring(0, 10))
    New-Item -ItemType Directory -Path $workDir -Force | Out-Null
    $workerPs1 = Join-Path $workDir 'worker.ps1'
    [IO.File]::WriteAllText($workerPs1, $script:UpdateWorkerScript, [Text.UTF8Encoding]::new($true))
    $outFile = Join-Path $workDir 'result.json'
    $errFile = Join-Path $workDir 'stderr.txt'
    $psi = [System.Diagnostics.ProcessStartInfo]::new()
    $psi.FileName = 'powershell.exe'
    $tagArg = if ([string]::IsNullOrWhiteSpace($Tag)) { 'NONE' } else { $Tag }
    # PowerShell 5.1 的 -File 会把空字符串参数 "" 丢弃导致后续参数错位，这里空 tag 统一传 NONE 占位
    $psi.Arguments = '-NoProfile -ExecutionPolicy Bypass -File "' + $workerPs1 + '" -WorkDir "' + $workDir + '" -LocalVersion "' + $script:ToolVersion + '" -Mode "' + $Kind + '" -TagToFetch "' + $tagArg + '"'
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.WindowStyle = [System.Diagnostics.ProcessWindowStyle]::Hidden
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $proc = [System.Diagnostics.Process]::new()
    $proc.StartInfo = $psi
    # 用异步读取事件把输出写进文件，避免管道缓冲区满导致子进程卡死
    [void]$proc.Start()
    $stdOut = $proc.StandardOutput.ReadToEndAsync()
    $stdErr = $proc.StandardError.ReadToEndAsync()
    $script:UpdateState.Running = $true
    $script:UpdateState.Kind = $Kind
    $script:UpdateState.WorkDir = $workDir
    $script:UpdateState.Proc = $proc
    $script:UpdateState.StdOutTask = $stdOut
    $script:UpdateState.StdErrTask = $stdErr
    $script:UpdateState.StartedAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $script:UpdateState.AutoSilent = $AutoSilent
}

function Reset-PjmUpdateUiButton {
    if ($null -ne $script:Ui -and $null -ne $script:Ui.UpdateBtn) {
        $script:Ui.UpdateBtn.Enabled = $true
        $script:Ui.UpdateBtn.Text = '检查更新'
    }
}

function Start-PjmUpdateCheck {
    param($Ui, [switch]$AutoSilent)
    if ([bool]$script:UpdateState.Running) {
        if (-not $AutoSilent) { Write-Log '正在检查更新，请稍候…' }
        return
    }
    if ($null -ne $Ui -and $null -ne $Ui.UpdateBtn) { $Ui.UpdateBtn.Enabled = $false; $Ui.UpdateBtn.Text = '检查中…' }
    Write-Log '正在检查工具更新…'
    try {
        Start-PjmUpdateWorkerProcess -Kind 'check' -Tag '' -AutoSilent ([bool]$AutoSilent)
    } catch {
        $script:UpdateState.Running = $false
        Reset-PjmUpdateUiButton
        Write-Log ('启动检查更新失败：' + $_.Exception.Message) '错误'
    }
}

function Start-PjmUpdateDownload {
    param([string]$Tag)
    if (-not (Test-PjmVersionTag $Tag)) { Write-Log ('非法的版本标签，拒绝下载：' + $Tag) '错误'; return }
    if ([bool]$script:UpdateState.Running) { return }
    Reset-PjmUpdateUiButton
    if ($null -ne $script:Ui -and $null -ne $script:Ui.UpdateBtn) { $script:Ui.UpdateBtn.Enabled = $false; $script:Ui.UpdateBtn.Text = '下载中…' }
    Write-Log ('开始下载工具更新包：' + $Tag)
    try {
        Start-PjmUpdateWorkerProcess -Kind 'download' -Tag $Tag -AutoSilent $false
    } catch {
        $script:UpdateState.Running = $false
        Reset-PjmUpdateUiButton
        Write-Log ('启动下载失败：' + $_.Exception.Message) '错误'
    }
}

function Stop-PjmUpdateWorker {
    try {
        if ($null -ne $script:UpdateState.Proc -and -not $script:UpdateState.Proc.HasExited) {
            $script:UpdateState.Proc.Kill()
        }
    } catch { }
    $script:UpdateState.Running = $false
    if (-not [string]::IsNullOrWhiteSpace([string]$script:UpdateState.WorkDir)) {
        try { Remove-Item -LiteralPath ([string]$script:UpdateState.WorkDir) -Recurse -Force -ErrorAction SilentlyContinue } catch { }
    }
}

# 由 Timer 每 350ms 非阻塞轮询一次（只查 HasExited），绝不在 UI 线程等待网络
function Update-PjmUpdateJobTick {
    param($Ui)
    if (-not [bool]$script:UpdateState.Running) { return }
    $proc = $script:UpdateState.Proc
    if ($null -eq $proc) { $script:UpdateState.Running = $false; return }
    $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    if (-not $proc.HasExited) {
        if (($nowMs - [long]$script:UpdateState.StartedAt) -gt 150000) {
            Stop-PjmUpdateWorker
            Reset-PjmUpdateUiButton
            Write-Log '检查更新超时，已取消后台任务' '警告'
        }
        return
    }
    $raw = ''
    try { if ($script:UpdateState.StdOutTask.Wait(1000)) { $raw = [string]$script:UpdateState.StdOutTask.Result } } catch { $raw = '' }
    try { [void]$script:UpdateState.StdErrTask.Wait(500) } catch { }
    $exitCode = $proc.ExitCode
    $script:UpdateState.Running = $false
    $script:UpdateState.Proc = $null
    Reset-PjmUpdateUiButton

    $parsed = $null
    try { $parsed = $raw.Trim() | ConvertFrom-Json } catch { }
    if ($null -eq $parsed -or -not $parsed.PSObject.Properties['ok'] -or -not $parsed.ok) {
        $errText = if ($null -ne $parsed -and $parsed.message) { [string]$parsed.message } else { ('进程异常退出（exit=' + $exitCode + '）') }
        if (-not [bool]$script:UpdateState.AutoSilent) {
            Write-Log ('检查更新失败：' + $errText) '警告'
            [void][System.Windows.Forms.MessageBox]::Show($Ui.Form, ('检查更新失败：' + $errText + [Environment]::NewLine + '请确认网络可访问 github.com，稍后重试。'), '检查更新', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Warning)
        }
        Remove-Item -LiteralPath ([string]$script:UpdateState.WorkDir) -Recurse -Force -ErrorAction SilentlyContinue
        return
    }

    if ($script:UpdateState.Kind -eq 'check') {
        $remoteTag = [string]$parsed.tag
        $rbNum = 0
        try { if ($null -ne $parsed.remoteBuild) { $rbNum = [int]$parsed.remoteBuild } } catch { }
        $rlv = if ($null -ne $parsed.remoteLinkVersion) { [string]$parsed.remoteLinkVersion } else { '' }
        $dec = Get-PjmUpdateDecision -RemoteTag $remoteTag -LocalVersion $script:ToolVersion -LocalBuild $script:ToolBuild -RemoteLinkVersion $rlv -RemoteBuild $rbNum
        if ($dec.Status -eq 'updateAvailable') {
            $msg = $dec.Reason + [Environment]::NewLine + [Environment]::NewLine + '现在下载并更新吗？' + [Environment]::NewLine + '（只替换工具脚本，不动 PJM-Transfer 里的文件；旧脚本自动备份；重启后生效）'
            $ans = [System.Windows.Forms.MessageBox]::Show($Ui.Form, $msg, '发现新版本', [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Information)
            Remove-Item -LiteralPath ([string]$script:UpdateState.WorkDir) -Recurse -Force -ErrorAction SilentlyContinue
            if ($ans -eq [System.Windows.Forms.DialogResult]::Yes) { Start-PjmUpdateDownload -Tag $remoteTag }
        } else {
            Write-Log ('检查更新：' + $dec.Reason)
            Remove-Item -LiteralPath ([string]$script:UpdateState.WorkDir) -Recurse -Force -ErrorAction SilentlyContinue
            if (-not [bool]$script:UpdateState.AutoSilent) {
                [void][System.Windows.Forms.MessageBox]::Show($Ui.Form, ($dec.Reason + [Environment]::NewLine + [Environment]::NewLine + 'PJM Link 使用独立版本号；GitHub 上附带的 Link 版本低于本地时不会用旧包覆盖你的工具。'), '检查更新', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information)
            }
        }
        return
    }

    if ($script:UpdateState.Kind -eq 'download') {
        $extractDir = [string]$parsed.message
        $res = Apply-PjmUpdatePackage -ExtractDir $extractDir -TargetDir $script:Dir
        Remove-Item -LiteralPath ([string]$script:UpdateState.WorkDir) -Recurse -Force -ErrorAction SilentlyContinue
        if (-not $res.Ok) {
            Write-Log ('更新未应用：' + $res.Error) '错误'
            [void][System.Windows.Forms.MessageBox]::Show($Ui.Form, ('更新未应用：' + $res.Error), '检查更新', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Error)
            return
        }
        Write-Log ('工具脚本已更新到磁盘（旧脚本已备份：' + $res.Backup + '）')
        $pushLive = Test-PushLive $script:Runtime
        if ($script:Runtime.Task.active -or $pushLive) {
            [void][System.Windows.Forms.MessageBox]::Show($Ui.Form, '新脚本已替换完成，但当前正在传输文件，暂不重启。等本批传输结束后请手动重新打开 PJM Link。', '更新已就绪', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information)
            return
        }
        $ans = [System.Windows.Forms.MessageBox]::Show($Ui.Form, '新版本已就绪（旧脚本已自动备份）。现在重启 PJM Link 使其生效吗？', '更新完成', [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Information)
        if ($ans -eq [System.Windows.Forms.DialogResult]::Yes) {
            Start-PjmRelauncher -ScriptPath $script:Path -OldProcessId $PID
            $script:Ui.Form.Close()
        }
    }
}

# 干净重启：等旧进程退出（释放单实例 Mutex 与隧道）后再拉起新脚本，不强杀进程
function Start-PjmRelauncher {
    param([string]$ScriptPath, [int]$OldProcessId)
    $rl = Join-Path $env:TEMP ('pjm-link-relaunch-' + [Guid]::NewGuid().ToString('N').Substring(0, 8) + '.ps1')
    $code = @(
        "`$oldPid = $OldProcessId"
        "`$target = '" + ($ScriptPath -replace "'", "''") + "'"
        'for ($i = 0; $i -lt 100; $i++) {'
        '    if (-not (Get-Process -Id $oldPid -ErrorAction SilentlyContinue)) { break }'
        '    Start-Sleep -Milliseconds 250'
        '}'
        'Start-Sleep -Milliseconds 600'
        "Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile','-ExecutionPolicy','Bypass','-File',`$target) -WorkingDirectory (Split-Path -Parent `$target)"
        'Start-Sleep -Seconds 2'
        'Remove-Item -LiteralPath $MyInvocation.MyCommand.Path -Force -ErrorAction SilentlyContinue'
    ) -join [Environment]::NewLine
    [IO.File]::WriteAllText($rl, $code, [Text.UTF8Encoding]::new($true))
    Start-Process -FilePath 'powershell.exe' -ArgumentList @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', $rl) -WindowStyle Hidden | Out-Null
}

# 高 DPI 感知与现代化自绘控件：必须在创建任何窗体之前调用，否则 Windows 会按 96 DPI 位图拉伸导致 125%/150% 下字体发虚。
function Enable-PjmDpiAwareness {
    if (-not ('PjmUi.DpiHelper' -as [type])) {
        $src = @'
using System;
using System.Runtime.InteropServices;
namespace PjmUi {
    public static class DpiHelper {
        [DllImport("user32.dll")] private static extern bool SetProcessDpiAwarenessContext(IntPtr value);
        [DllImport("user32.dll")] private static extern bool SetProcessDPIAware();
        [DllImport("user32.dll")] public static extern uint GetDpiForWindow(IntPtr hwnd);
        public static bool Enable() {
            try { if (SetProcessDpiAwarenessContext(new IntPtr(-4))) return true; } catch { }
            try { return SetProcessDPIAware(); } catch { return false; }
        }
        public static int DpiOf(IntPtr hwnd) {
            try { uint d = GetDpiForWindow(hwnd); return d > 0 ? (int)d : 96; } catch { return 96; }
        }
    }
}
'@
        try { Add-Type -TypeDefinition $src -Language CSharp } catch { }
    }
    try { [void][PjmUi.DpiHelper]::Enable() } catch { }
}

function Initialize-PjmUiTypes {
    if ('PjmUi.RndButton' -as [type]) { return }
    $code = @'
using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Text;
using System.Windows.Forms;

namespace PjmUi {
    public static class ShapeUtil {
        public static GraphicsPath RoundRect(RectangleF r, float radius) {
            var p = new GraphicsPath();
            float d = Math.Min(radius * 2f, Math.Min(r.Width, r.Height));
            if (d <= 0.5f || r.Width <= 1f || r.Height <= 1f) { p.AddRectangle(r); return p; }
            p.AddArc(r.X, r.Y, d, d, 180, 90);
            p.AddArc(r.Right - d, r.Y, d, d, 270, 90);
            p.AddArc(r.Right - d, r.Bottom - d, d, d, 0, 90);
            p.AddArc(r.X, r.Bottom - d, d, d, 90, 90);
            p.CloseFigure();
            return p;
        }
        public static Color Mix(Color a, Color b, float t) {
            return Color.FromArgb(
                (int)(a.A + (b.A - a.A) * t),
                (int)(a.R + (b.R - a.R) * t),
                (int)(a.G + (b.G - a.G) * t),
                (int)(a.B + (b.B - a.B) * t));
        }
    }

    public class CardPanel : Panel {
        public float Corner = 14f;
        public Color FillColor = Color.White;
        public Color BorderColor = Color.FromArgb(226, 233, 242);
        public CardPanel() {
            DoubleBuffered = true;
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.OptimizedDoubleBuffer | ControlStyles.UserPaint, true);
        }
        protected override void OnPaint(PaintEventArgs e) {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Color bg = Parent != null ? Parent.BackColor : Color.FromArgb(243, 246, 251);
            e.Graphics.Clear(bg);
            float corner = Corner * (DeviceDpi / 96f);
            using (var path = ShapeUtil.RoundRect(new RectangleF(0.5f, 0.5f, Width - 1f, Height - 1f), corner)) {
                using (var b = new SolidBrush(FillColor)) e.Graphics.FillPath(b, path);
                using (var pen = new Pen(BorderColor, 1f)) e.Graphics.DrawPath(pen, path);
            }
        }
    }

    public class DotPanel : Panel {
        public Color DotColor = Color.FromArgb(156, 163, 175);
        public DotPanel() { DoubleBuffered = true; }
        protected override void OnPaint(PaintEventArgs e) {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            e.Graphics.Clear(Color.White);
            float halo = Width;
            using (var hb = new SolidBrush(Color.FromArgb(38, DotColor))) e.Graphics.FillEllipse(hb, 0, 0, halo, halo);
            float inner = Width * 0.6f;
            float off = (Width - inner) / 2f;
            using (var b = new SolidBrush(DotColor)) e.Graphics.FillEllipse(b, off, off, inner, inner);
        }
    }

    public class PillLabel : Panel {
        public Color PillBg = Color.FromArgb(236, 253, 245);
        public Color PillFg = Color.FromArgb(5, 150, 105);
        public string TextValue = "";
        public float FontPoints = 8.5f;
        private Font f;
        public PillLabel() { DoubleBuffered = true; f = new Font("Microsoft YaHei UI", FontPoints, FontStyle.Bold); }
        public void SetText(string t) { TextValue = t; Invalidate(); }
        public void SetColors(Color bg, Color fg) { PillBg = bg; PillFg = fg; Invalidate(); }
        protected override void OnPaint(PaintEventArgs e) {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            e.Graphics.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
            e.Graphics.Clear(Color.White);
            float corner = (Height - 1f) / 2f;
            using (var path = ShapeUtil.RoundRect(new RectangleF(0.5f, 0.5f, Width - 1f, Height - 1f), corner)) {
                using (var b = new SolidBrush(PillBg)) e.Graphics.FillPath(b, path);
            }
            using (var fnt = new Font("Microsoft YaHei UI", FontPoints, FontStyle.Bold)) {
                var size = e.Graphics.MeasureString(TextValue, fnt);
                float tx = (Width - size.Width) / 2f;
                float ty = (Height - size.Height) / 2f - 1f;
                using (var tb = new SolidBrush(PillFg)) e.Graphics.DrawString(TextValue, fnt, tb, tx, ty);
            }
        }
    }

    public class RndButton : Button {
        public float Corner = 10f;
        public Color NormalBg = Color.White;
        public Color HoverBg = Color.FromArgb(241, 246, 253);
        public Color BorderColor = Color.FromArgb(214, 224, 236);
        public Color DisabledBg = Color.FromArgb(238, 242, 247);
        public Color DisabledFg = Color.FromArgb(148, 163, 184);
        public bool SolidFill = false;
        public bool DangerStyle = false;
        private bool hover = false;
        private bool pressed = false;
        public RndButton() {
            FlatStyle = FlatStyle.Flat;
            FlatAppearance.BorderSize = 0;
            DoubleBuffered = true;
            Cursor = Cursors.Hand;
            UseVisualStyleBackColor = false;
            TabStop = true;
        }
        protected override void OnMouseEnter(EventArgs e) { hover = true; Invalidate(); base.OnMouseEnter(e); }
        protected override void OnMouseLeave(EventArgs e) { hover = false; pressed = false; Invalidate(); base.OnMouseLeave(e); }
        protected override void OnMouseDown(MouseEventArgs e) { pressed = true; Invalidate(); base.OnMouseDown(e); }
        protected override void OnMouseUp(MouseEventArgs e) { pressed = false; Invalidate(); base.OnMouseUp(e); }
        protected override void OnEnabledChanged(EventArgs e) {
            if (!Enabled) Cursor = Cursors.Default; else Cursor = Cursors.Hand;
            Invalidate();
            base.OnEnabledChanged(e);
        }
        protected override void OnPaint(PaintEventArgs e) {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Color bg = Parent != null ? Parent.BackColor : Color.FromArgb(243, 246, 251);
            e.Graphics.Clear(bg);
            Color fill = NormalBg;
            Color border = BorderColor;
            Color fg = ForeColor;
            if (SolidFill) {
                fill = ForeColor == Color.White ? Color.FromArgb(0, 116, 190) : NormalBg;
                if (hover) fill = Color.FromArgb(0, 99, 164);
                if (pressed) fill = Color.FromArgb(0, 86, 143);
                border = fill;
            } else if (DangerStyle) {
                fill = hover ? Color.FromArgb(254, 226, 226) : Color.FromArgb(254, 242, 242);
                border = Color.FromArgb(254, 202, 202);
                fg = Color.FromArgb(220, 38, 38);
            } else {
                if (hover) fill = HoverBg;
                if (pressed) fill = Color.FromArgb(233, 240, 249);
            }
            if (!Enabled) {
                fill = SolidFill ? Color.FromArgb(226, 232, 240) : DisabledBg;
                border = fill;
                fg = DisabledFg;
            }
            float corner = Corner * (DeviceDpi / 96f);
            using (var path = ShapeUtil.RoundRect(new RectangleF(0.5f, 0.5f, Width - 1f, Height - 1f), corner)) {
                using (var b = new SolidBrush(fill)) e.Graphics.FillPath(b, path);
                using (var pen = new Pen(border, 1f)) e.Graphics.DrawPath(pen, path);
            }
            using (var tb = new SolidBrush(fg)) {
                e.Graphics.TextRenderingHint = TextRenderingHint.ClearTypeGridFit;
                var fmt = new StringFormat(StringFormatFlags.NoWrap) { Alignment = StringAlignment.Center, LineAlignment = StringAlignment.Center, Trimming = StringTrimming.EllipsisCharacter };
                var rect = new RectangleF(4f, 0, Width - 8f, Height);
                e.Graphics.DrawString(Text, Font, tb, rect, fmt);
            }
        }
    }

    public class RoundProgress : Panel {
        public int Minimum = 0;
        public int Maximum = 100;
        private int value = 0;
        public int Value {
            get { return value; }
            set { int v = Math.Max(Minimum, Math.Min(Maximum, valueOf(value))); fieldSet(ref this.value, v); }
        }
        private int valueOf(int v) { return v; }
        private void fieldSet(ref int slot, int v) { if (slot != v) { slot = v; Invalidate(); } }
        public ProgressBarStyle Style = ProgressBarStyle.Continuous;
        public Color TrackColor = Color.FromArgb(232, 238, 246);
        public Color FillColor = Color.FromArgb(0, 116, 190);
        private Timer animTimer;
        private int marqueePos = 0;
        public RoundProgress() {
            DoubleBuffered = true;
            animTimer = new Timer();
            animTimer.Interval = 40;
            animTimer.Tick += (s, e) => {
                marqueePos = (marqueePos + 9) % Math.Max(1, Width + Width / 2);
                Invalidate();
            };
        }
        public void SyncAnim() {
            if (Style == ProgressBarStyle.Marquee && Visible) animTimer.Start();
            else animTimer.Stop();
        }
        protected override void OnPaint(PaintEventArgs e) {
            e.Graphics.SmoothingMode = SmoothingMode.AntiAlias;
            Color bg = Parent != null ? Parent.BackColor : Color.White;
            e.Graphics.Clear(bg);
            float scale = DeviceDpi / 96f;
            RectangleF trackRect = new RectangleF(0, 0, Width, Height);
            using (var path = ShapeUtil.RoundRect(trackRect, Height / 2f)) {
                using (var b = new SolidBrush(TrackColor)) e.Graphics.FillPath(b, path);
            }
            if (Style == ProgressBarStyle.Marquee) {
                float bw = Width * 0.32f;
                float x = (marqueePos * 1.0f / Math.Max(1, Width + bw)) * (Width + bw * 2f) - bw;
                if (x < 0) x = 0;
                float r = x + bw; if (r > Width) r = Width;
                if (r > x) {
                    using (var path = ShapeUtil.RoundRect(new RectangleF(x, 0, r - x, Height), Height / 2f))
                    using (var b = new SolidBrush(FillColor)) e.Graphics.FillPath(b, path);
                }
            } else {
                double ratio = Maximum > Minimum ? (double)(Value - Minimum) / (Maximum - Minimum) : 0;
                if (ratio > 0) {
                    float fw = (float)(Width * Math.Min(1.0, ratio));
                    if (fw > 2f) {
                        using (var path = ShapeUtil.RoundRect(new RectangleF(0, 0, fw, Height), Height / 2f))
                        using (var b = new SolidBrush(FillColor)) e.Graphics.FillPath(b, path);
                    }
                }
            }
            SyncAnim();
        }
        protected override void Dispose(bool disposing) {
            if (disposing && animTimer != null) { animTimer.Stop(); animTimer.Dispose(); }
            base.Dispose(disposing);
        }
    }

    public class LogBox : RichTextBox {
        public LogBox() {
            BorderStyle = BorderStyle.None;
            ReadOnly = true;
            Multiline = true;
            ScrollBars = RichTextBoxScrollBars.Vertical;
            WordWrap = false;
            BackColor = Color.FromArgb(15, 23, 42);
            ForeColor = Color.FromArgb(203, 213, 225);
            DetectUrls = false;
            TabStop = false;
            Font = new Font("Consolas", 9.5f);
            try {
                foreach (System.Drawing.Text.InstalledFontCollection fc in new System.Drawing.Text.InstalledFontCollection[] { new System.Drawing.Text.InstalledFontCollection() }) {
                    foreach (var fam in fc.Families) {
                        if (string.Equals(fam.Name, "Cascadia Mono", StringComparison.OrdinalIgnoreCase)) {
                            Font = new Font("Cascadia Mono", 9.5f);
                            break;
                        }
                    }
                }
            } catch { }
        }
    }
}
'@
    try { Add-Type -TypeDefinition $code -Language CSharp -ReferencedAssemblies System.Drawing,System.Windows.Forms } catch { Write-Log ('初始化界面组件失败：' + $_.Exception.Message) '错误'; throw }
}

function New-PjmUiFont {
    param([double]$Size = 9.5, [bool]$Bold = $false)
    $style = if ($Bold) { [System.Drawing.FontStyle]::Bold } else { [System.Drawing.FontStyle]::Regular }
    return [System.Drawing.Font]::new('Microsoft YaHei UI', [single]$Size, $style)
}

function New-PjmRoundButton {
    param([string]$Text, [string]$Kind = 'Secondary')
    $b = New-Object PjmUi.RndButton
    $b.Text = $Text
    $b.Font = New-PjmUiFont 9.5 $true
    $b.UseVisualStyleBackColor = $false
    if ($Kind -eq 'Primary') {
        $b.SolidFill = $true
        $b.ForeColor = [System.Drawing.Color]::White
    } elseif ($Kind -eq 'Danger') {
        $b.DangerStyle = $true
        $b.ForeColor = [System.Drawing.Color]::FromArgb(220, 38, 38)
    } else {
        $b.NormalBg = [System.Drawing.Color]::White
        $b.ForeColor = [System.Drawing.Color]::FromArgb(30, 41, 59)
    }
    return $b
}

function Set-PjmLogColoredLine {
    param($Box, [string]$Text)
    $c = [System.Drawing.Color]::FromArgb(203, 213, 225)
    if ($Text.Contains('[错误]')) { $c = [System.Drawing.Color]::FromArgb(251, 113, 133) }
    elseif ($Text.Contains('[警告]')) { $c = [System.Drawing.Color]::FromArgb(251, 191, 36) }
    elseif ($Text.Contains('已连接') -or $Text.Contains('已打通') -or $Text.Contains('完成')) { $c = [System.Drawing.Color]::FromArgb(110, 231, 183) }
    $Box.SelectionColor = $c
    $Box.AppendText($Text + [Environment]::NewLine)
}

function Start-MainWindow {
    # 必须在创建任何 Form 之前开启 PerMonitorV2（失败后回退系统 DPI 感知），让 125%/150%/200% 缩放屏文字原生矢量渲染不发虚
    Enable-PjmDpiAwareness
    Add-Type -AssemblyName System.Windows.Forms
    Add-Type -AssemblyName System.Drawing
    [System.Windows.Forms.Application]::EnableVisualStyles()
    [System.Windows.Forms.Application]::SetCompatibleTextRenderingDefault($false)
    Initialize-PjmUiTypes

    $runtime = New-Runtime
    $script:Runtime = $runtime
    $script:Closing = $false
    $script:SuppressDeviceEvent = $false
    if (-not (Test-Path -LiteralPath $script:Data)) { New-Item -ItemType Directory -Path $script:Data -Force | Out-Null }
    $disk = Get-DiskInfo
    $runtime.State.Fs = $disk.Fs
    $runtime.State.Free = $disk.Free
    $runtime.State.Total = $disk.Total
    $runtime.State.Writable = $disk.Writable

    # ---------- 现代浅色卡片配色（与手机端晴空蓝同源） ----------
    $bg = [System.Drawing.Color]::FromArgb(243, 246, 251)
    $card = [System.Drawing.Color]::White
    $line = [System.Drawing.Color]::FromArgb(226, 233, 242)
    $text = [System.Drawing.Color]::FromArgb(21, 34, 54)
    $muted = [System.Drawing.Color]::FromArgb(100, 116, 139)
    $primary = [System.Drawing.Color]::FromArgb(0, 116, 190)
    $okGreen = [System.Drawing.Color]::FromArgb(5, 150, 105)
    $warnAmber = [System.Drawing.Color]::FromArgb(217, 119, 6)
    $grayDot = [System.Drawing.Color]::FromArgb(156, 163, 175)

    $font = New-PjmUiFont 9.5 $false
    $smallFont = New-PjmUiFont 9 $false
    $bold = New-PjmUiFont 10.5 $true
    $titleFont = New-PjmUiFont 18 $true

    $form = New-Object System.Windows.Forms.Form
    $form.Text = ('PJM Link  v' + $script:ToolVersion + ' · 手机传输助手')
    $form.AutoScaleMode = [System.Windows.Forms.AutoScaleMode]::None
    $form.FormBorderStyle = [System.Windows.Forms.FormBorderStyle]::Sizable
    $form.MaximizeBox = $true
    $form.MinimizeBox = $true
    $form.StartPosition = [System.Windows.Forms.FormStartPosition]::CenterScreen
    $form.BackColor = $bg
    $form.ForeColor = $text
    $form.Font = $font
    $null = $form.Handle
    $dpi = [PjmUi.DpiHelper]::DpiOf($form.Handle)
    $s = $dpi / 96.0
    $initW = [int](980 * $s)
    $initH = [int](740 * $s)
    $form.ClientSize = [System.Drawing.Size]::new($initW, $initH)
    $form.MinimumSize = [System.Drawing.Size]::new([int](920 * $s), [int](700 * $s))
    $screenArea = [System.Windows.Forms.Screen]::FromHandle($form.Handle).WorkingArea
    $maxW = [Math]::Min($form.Width, $screenArea.Width - 40)
    $maxH = [Math]::Min($form.Height, $screenArea.Height - 40)
    $form.Size = [System.Drawing.Size]::new($maxW, $maxH)

    # ---------- 顶部品牌区 ----------
    $logoBox = [System.Windows.Forms.PictureBox]::new()
    $logoBox.BackColor = $bg
    $logoBmp = New-Object System.Drawing.Bitmap([int](44 * $s), [int](44 * $s))
    $lg = [System.Drawing.Graphics]::FromImage($logoBmp)
    $lg.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $lg.TextRenderingHint = [System.Drawing.Text.TextRenderingHint]::AntiAliasGridFit
    $rect0 = New-Object System.Drawing.RectangleF(0, 0, $logoBmp.Width, $logoBmp.Height)
    $path0 = New-Object System.Drawing.Drawing2D.GraphicsPath
    $d0 = [float]([int](11 * $s) * 2)
    $path0.AddArc(0, 0, $d0, $d0, 180, 90)
    $path0.AddArc($rect0.Width - $d0, 0, $d0, $d0, 270, 90)
    $path0.AddArc($rect0.Width - $d0, $rect0.Height - $d0, $d0, $d0, 0, 90)
    $path0.AddArc(0, $rect0.Height - $d0, $d0, $d0, 90, 90)
    $path0.CloseFigure()
    $b0 = New-Object System.Drawing.SolidBrush($primary)
    $lg.FillPath($b0, $path0)
    $fnt0 = New-PjmUiFont 15 $true
    $br0 = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::White)
    $sf0 = New-Object System.Drawing.StringFormat
    $sf0.Alignment = 'Center'; $sf0.LineAlignment = 'Center'
    $lg.DrawString('P', $fnt0, $br0, $rect0, $sf0)
    $lg.Dispose(); $b0.Dispose(); $br0.Dispose(); $path0.Dispose(); $fnt0.Dispose()
    $logoBox.Image = $logoBmp
    $form.Controls.Add($logoBox)

    $title = [System.Windows.Forms.Label]::new()
    $title.Text = 'PJM Link'
    $title.Font = $titleFont
    $title.ForeColor = $text
    $title.AutoSize = $true
    $title.BackColor = $bg
    $form.Controls.Add($title)

    $subtitle = [System.Windows.Forms.Label]::new()
    $subtitle.Text = 'USB 直连 · 只走数据线，不经网络 · 模拟器不会被自动连接'
    $subtitle.Font = $font
    $subtitle.ForeColor = $muted
    $subtitle.AutoSize = $true
    $subtitle.BackColor = $bg
    $form.Controls.Add($subtitle)

    $btnHelp = New-PjmRoundButton '使用说明' 'Secondary'
    $btnHelp.Font = $smallFont
    $form.Controls.Add($btnHelp)
    $btnUpdate = New-PjmRoundButton '检查更新' 'Secondary'
    $btnUpdate.Font = $smallFont
    $form.Controls.Add($btnUpdate)

    # ---------- 状态卡片 ----------
    $statusCard = New-Object PjmUi.CardPanel
    $statusCard.FillColor = $card
    $statusCard.BorderColor = $line
    $form.Controls.Add($statusCard)

    $statusDot = New-Object PjmUi.DotPanel
    $statusDot.BackColor = $card
    $statusCard.Controls.Add($statusDot)

    $lblDevice = [System.Windows.Forms.Label]::new()
    $lblDevice.Text = '设备：未连接'
    $lblDevice.Font = $bold
    $lblDevice.ForeColor = $text
    $lblDevice.BackColor = $card
    $lblDevice.AutoEllipsis = $true
    $statusCard.Controls.Add($lblDevice)

    $statusBadge = New-Object PjmUi.PillLabel
    $statusBadge.BackColor = $card
    $statusBadge.SetText('等待连接')
    $statusBadge.SetColors([System.Drawing.Color]::FromArgb(241, 245, 249), $muted)
    $statusCard.Controls.Add($statusBadge)

    $lblSerial = [System.Windows.Forms.Label]::new()
    $lblSerial.Text = '序列号：—'
    $lblSerial.Font = $smallFont
    $lblSerial.ForeColor = $muted
    $lblSerial.BackColor = $card
    $lblSerial.AutoEllipsis = $true
    $statusCard.Controls.Add($lblSerial)

    $lblDisk = [System.Windows.Forms.Label]::new()
    $lblDisk.Text = '磁盘：'
    $lblDisk.Font = $smallFont
    $lblDisk.ForeColor = $muted
    $lblDisk.BackColor = $card
    $lblDisk.AutoEllipsis = $true
    $statusCard.Controls.Add($lblDisk)

    $lblData = [System.Windows.Forms.Label]::new()
    $lblData.Text = '保存位置：'
    $lblData.Font = $smallFont
    $lblData.ForeColor = $muted
    $lblData.BackColor = $card
    $lblData.AutoEllipsis = $true
    $statusCard.Controls.Add($lblData)

    $lblPick = [System.Windows.Forms.Label]::new()
    $lblPick.Text = '连接设备'
    $lblPick.Font = $smallFont
    $lblPick.ForeColor = $muted
    $lblPick.BackColor = $card
    $statusCard.Controls.Add($lblPick)

    $comboWrap = New-Object PjmUi.CardPanel
    $comboWrap.FillColor = [System.Drawing.Color]::FromArgb(248, 250, 253)
    $comboWrap.BorderColor = [System.Drawing.Color]::FromArgb(205, 215, 228)
    $comboWrap.Corner = 8
    $deviceCombo = [System.Windows.Forms.ComboBox]::new()
    $deviceCombo.DisplayMember = 'Label'
    $deviceCombo.DropDownStyle = [System.Windows.Forms.ComboBoxStyle]::DropDownList
    $deviceCombo.FlatStyle = [System.Windows.Forms.FlatStyle]::Flat
    $deviceCombo.Font = $font
    $deviceCombo.BackColor = [System.Drawing.Color]::FromArgb(248, 250, 253)
    $deviceCombo.ForeColor = $text
    $comboWrap.Controls.Add($deviceCombo)
    $statusCard.Controls.Add($comboWrap)

    # ---------- 操作按钮行（统一高度与风格，禁用态不再刺眼红框） ----------
    $btnOpen = New-PjmRoundButton '打开保存文件夹' 'Primary'
    $form.Controls.Add($btnOpen)
    $btnRefresh = New-PjmRoundButton '重新检测手机' 'Secondary'
    $form.Controls.Add($btnRefresh)
    $btnStop = New-PjmRoundButton '停止接收' 'Danger'
    $btnStop.Enabled = $false
    $form.Controls.Add($btnStop)
    $btnExit = New-PjmRoundButton '退出' 'Secondary'
    $form.Controls.Add($btnExit)

    # ---------- 进度卡片 ----------
    $progressCard = New-Object PjmUi.CardPanel
    $progressCard.FillColor = $card
    $progressCard.BorderColor = $line
    $form.Controls.Add($progressCard)

    $lblStage = [System.Windows.Forms.Label]::new()
    $lblStage.Text = '就绪'
    $lblStage.Font = $bold
    $lblStage.ForeColor = $text
    $lblStage.BackColor = $card
    $lblStage.AutoEllipsis = $true
    $progressCard.Controls.Add($lblStage)

    $lblPct = [System.Windows.Forms.Label]::new()
    $lblPct.Text = ''
    $lblPct.Font = $bold
    $lblPct.ForeColor = $primary
    $lblPct.BackColor = $card
    $lblPct.TextAlign = [System.Drawing.ContentAlignment]::MiddleRight
    $progressCard.Controls.Add($lblPct)

    $progress = New-Object PjmUi.RoundProgress
    $progress.Minimum = 0
    $progress.Maximum = 100
    $progress.Value = 0
    $progress.BackColor = $card
    $progressCard.Controls.Add($progress)

    $lblSpeed = [System.Windows.Forms.Label]::new()
    $lblSpeed.Text = '等待连接手机开始传输'
    $lblSpeed.Font = $smallFont
    $lblSpeed.ForeColor = $muted
    $lblSpeed.BackColor = $card
    $lblSpeed.AutoEllipsis = $true
    $progressCard.Controls.Add($lblSpeed)

    # ---------- 日志区（深色终端卡片 + 按级别着色） ----------
    $lblLog = [System.Windows.Forms.Label]::new()
    $lblLog.Text = '运行日志'
    $lblLog.Font = $bold
    $lblLog.ForeColor = $text
    $lblLog.BackColor = $bg
    $form.Controls.Add($lblLog)

    $btnClearLog = New-PjmRoundButton '清空显示' 'Secondary'
    $btnClearLog.Font = $smallFont
    $form.Controls.Add($btnClearLog)

    $logWrap = New-Object PjmUi.CardPanel
    $logWrap.FillColor = [System.Drawing.Color]::FromArgb(15, 23, 42)
    $logWrap.BorderColor = [System.Drawing.Color]::FromArgb(15, 23, 42)
    $form.Controls.Add($logWrap)

    $log = New-Object PjmUi.LogBox
    $logWrap.Controls.Add($log)

    $tip = [System.Windows.Forms.ToolTip]::new()
    $tip.SetToolTip($lblData, $script:Data)
    $tip.SetToolTip($deviceCombo, '默认自动连接 USB 真机；列表含模拟器时不会自动连接，手动选中才会用')

    $timer = [System.Windows.Forms.Timer]::new()
    $timer.Interval = 350
    $script:Ui = @{
        Form = $form; Device = $lblDevice; Serial = $lblSerial; Data = $lblData; Disk = $lblDisk
        Dot = $statusDot; Open = $btnOpen; Stop = $btnStop; Help = $btnHelp; Exit = $btnExit
        Progress = $progress; Stage = $lblStage; Speed = $lblSpeed; Log = $log; Timer = $timer
        Combo = $deviceCombo; Subtitle = $subtitle; UpdateBtn = $btnUpdate; Pct = $lblPct
    }

    # 响应式布局：窗口缩放、最大化、跨屏 DPI 变化时按物理像素精确重排，不重叠不裁切
    $layoutBlock = {
        $sCur = [PjmUi.DpiHelper]::DpiOf($form.Handle) / 96.0
        $cw = $form.ClientSize.Width
        $ch = $form.ClientSize.Height
        $m = [int](24 * $sCur)
        $w = [Math]::Max([int](600 * $sCur), $cw - 2 * $m)
        $gap = [int](10 * $sCur)

        $logoBox.Location = [System.Drawing.Point]::new($m, [int](20 * $sCur))
        $title.Location = [System.Drawing.Point]::new($m + [int](56 * $sCur), [int](16 * $sCur))
        $subtitle.Location = [System.Drawing.Point]::new($m + [int](58 * $sCur), [int](52 * $sCur))

        $btnHelpSize = [System.Drawing.Size]::new([int](104 * $sCur), [int](34 * $sCur))
        $btnUpdateSize = [System.Drawing.Size]::new([int](112 * $sCur), [int](34 * $sCur))
        $btnHelp.Size = $btnHelpSize
        $btnUpdate.Size = $btnUpdateSize
        $btnHelp.Location = [System.Drawing.Point]::new($m + $w - $btnHelpSize.Width, [int](28 * $sCur))
        $btnUpdate.Location = [System.Drawing.Point]::new($btnHelp.Location.X - $gap - $btnUpdateSize.Width, [int](28 * $sCur))

        $statusY = [int](92 * $sCur)
        $statusH = [int](144 * $sCur)
        $statusCard.Location = [System.Drawing.Point]::new($m, $statusY)
        $statusCard.Size = [System.Drawing.Size]::new($w, $statusH)

        $dotS = [int](20 * $sCur)
        $statusDot.Size = [System.Drawing.Size]::new($dotS, $dotS)
        $statusDot.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](21 * $sCur))
        $lblDevice.Location = [System.Drawing.Point]::new([int](48 * $sCur), [int](16 * $sCur))
        $lblDevice.Size = [System.Drawing.Size]::new([int](430 * $sCur), [int](28 * $sCur))

        $badgeW = [int](136 * $sCur)
        $badgeH = [int](24 * $sCur)
        $statusBadge.Size = [System.Drawing.Size]::new($badgeW, $badgeH)
        $statusBadge.Location = [System.Drawing.Point]::new([int](48 * $sCur), [int](46 * $sCur))
        $lblSerial.Location = [System.Drawing.Point]::new([int](196 * $sCur), [int](49 * $sCur))
        $lblSerial.Size = [System.Drawing.Size]::new($w - [int](500 * $sCur), [int](22 * $sCur))
        $lblDisk.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](84 * $sCur))
        $lblDisk.Size = [System.Drawing.Size]::new($w - [int](300 * $sCur), [int](24 * $sCur))
        $lblData.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](112 * $sCur))
        $lblData.Size = [System.Drawing.Size]::new($w - [int](300 * $sCur), [int](24 * $sCur))

        $comboW = [int](248 * $sCur)
        $comboX = $w - $comboW - [int](20 * $sCur)
        $lblPick.Location = [System.Drawing.Point]::new($comboX, [int](44 * $sCur))
        $lblPick.Size = [System.Drawing.Size]::new($comboW, [int](20 * $sCur))
        $comboWrap.Location = [System.Drawing.Point]::new($comboX, [int](68 * $sCur))
        $comboWrap.Size = [System.Drawing.Size]::new($comboW, [int](36 * $sCur))
        $deviceCombo.Location = [System.Drawing.Point]::new([int](8 * $sCur), [int](5 * $sCur))
        $deviceCombo.Size = [System.Drawing.Size]::new($comboW - [int](16 * $sCur), [int](26 * $sCur))

        $actY = $statusY + $statusH + [int](18 * $sCur)
        $btnH = [int](38 * $sCur)
        $btnOpen.Size = [System.Drawing.Size]::new([int](190 * $sCur), $btnH)
        $btnOpen.Location = [System.Drawing.Point]::new($m, $actY)
        $btnRefresh.Size = [System.Drawing.Size]::new([int](142 * $sCur), $btnH)
        $btnRefresh.Location = [System.Drawing.Point]::new($btnOpen.Right + $gap, $actY)
        $btnExit.Size = [System.Drawing.Size]::new([int](88 * $sCur), $btnH)
        $btnExit.Location = [System.Drawing.Point]::new($m + $w - $btnExit.Width, $actY)
        $btnStop.Size = [System.Drawing.Size]::new([int](116 * $sCur), $btnH)
        $btnStop.Location = [System.Drawing.Point]::new($btnExit.Left - $gap - $btnStop.Width, $actY)

        $progY = $actY + $btnH + [int](18 * $sCur)
        $progH = [int](108 * $sCur)
        $progressCard.Location = [System.Drawing.Point]::new($m, $progY)
        $progressCard.Size = [System.Drawing.Size]::new($w, $progH)
        $lblStage.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](14 * $sCur))
        $lblStage.Size = [System.Drawing.Size]::new($w - [int](140 * $sCur), [int](26 * $sCur))
        $lblPct.Size = [System.Drawing.Size]::new([int](96 * $sCur), [int](26 * $sCur))
        $lblPct.Location = [System.Drawing.Point]::new($w - $lblPct.Width - [int](20 * $sCur), [int](14 * $sCur))
        $progress.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](50 * $sCur))
        $progress.Size = [System.Drawing.Size]::new($w - [int](40 * $sCur), [int](10 * $sCur))
        $progress.Invalidate()
        $lblSpeed.Location = [System.Drawing.Point]::new([int](20 * $sCur), [int](72 * $sCur))
        $lblSpeed.Size = [System.Drawing.Size]::new($w - [int](40 * $sCur), [int](24 * $sCur))

        $logHdrY = $progY + $progH + [int](16 * $sCur)
        $lblLog.Location = [System.Drawing.Point]::new($m + [int](2 * $sCur), $logHdrY)
        $lblLog.Size = [System.Drawing.Size]::new([int](240 * $sCur), [int](30 * $sCur))
        $btnClearLog.Size = [System.Drawing.Size]::new([int](104 * $sCur), [int](30 * $sCur))
        $btnClearLog.Location = [System.Drawing.Point]::new($m + $w - $btnClearLog.Width, $logHdrY)
        $logWrapY = $logHdrY + [int](38 * $sCur)
        $logWrapH = [Math]::Max([int](120 * $sCur), $ch - $logWrapY - [int](20 * $sCur))
        $logWrap.Location = [System.Drawing.Point]::new($m, $logWrapY)
        $logWrap.Size = [System.Drawing.Size]::new($w, $logWrapH)
        $pad = [int](12 * $sCur)
        $log.Location = [System.Drawing.Point]::new($pad, $pad)
        $log.Size = [System.Drawing.Size]::new($logWrap.Width - 2 * $pad, $logWrap.Height - 2 * $pad)
    }
    $script:Ui.Layout = $layoutBlock
    $form.Add_Resize($layoutBlock)
    $form.Add_DpiChanged({
        param($sender, $e)
        $form.AutoScaleDimensions = New-Object System.Drawing.SizeF(96, 96)
        & $script:Ui.Layout
    })
    & $layoutBlock

    $btnOpen.Add_Click({
        try {
            if (-not (Test-Path -LiteralPath $script:Data)) { New-Item -ItemType Directory -Path $script:Data -Force | Out-Null }
            [System.Diagnostics.Process]::Start('explorer.exe', ('"' + $script:Data + '"')) | Out-Null
        } catch { Write-Log ('打开文件夹失败：' + $_.Exception.Message) '错误' }
    })

    $btnStop.Add_Click({
        try { Stop-Pull -Runtime $script:Runtime } catch { Write-Log ('停止失败：' + $_.Exception.Message) '错误' }
    })

    $btnRefresh.Add_Click({
        try {
            Write-Log '手动触发重新检测连接…'
            $script:LastConnectionCheck = [long]0
            $script:LastDeviceListCheck = [long]0
            $script:Ui.Timer.Start()
        } catch { }
    })

    $btnClearLog.Add_Click({ $script:Ui.Log.Clear() })

    $deviceCombo.Add_SelectedIndexChanged({
        if ($script:SuppressDeviceEvent) { return }
        $item = $deviceCombo.SelectedItem
        $serial = if ($null -ne $item) { [string]$item.Tag } else { '' }
        $script:Runtime.State.PreferredSerial = $serial
        if (-not [string]::IsNullOrEmpty($serial)) { Write-Log ('手动指定连接设备：' + $serial) }
        $script:LastConnectionCheck = [long]0
    })

    $btnHelp.Add_Click({
        try {
            $help = @(
                '1. 手机用数据线连电脑，打开开发者选项里的 USB 调试，并在手机上点「允许」。'
                '2. 默认只自动连接 USB 真机；模拟器（含 MuMu）不会自动连，需要的话在右上角手动选。'
                '3. 电脑往手机发：在手机上打开「传输到电脑」推送，电脑会自动接收。'
                '4. 手机往电脑拿：在手机上「从电脑取回」，勾选日期目录下载回来。'
                '5. 文件保存在本工具目录下的 PJM-Transfer\分类\日期\ 中。'
                '6. 若提示认证失败（401 / HMAC），请更新手机 App 与本工具为同一版本。'
            ) -join [Environment]::NewLine
            [void][System.Windows.Forms.MessageBox]::Show($script:Ui.Form, $help, 'PJM Link 使用说明', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information)
        } catch { }
    })

    $btnExit.Add_Click({ $script:Ui.Form.Close() })

    $btnUpdate.Add_Click({
        try { Start-PjmUpdateCheck -Ui $script:Ui } catch { Write-Log ('检查更新异常：' + $_.Exception.Message) '错误' }
    })

    $script:LastConnectionCheck = [long]0
    $script:LastDeviceListCheck = [long]0
    $script:LastBadgeText = ''
    $timer.Add_Tick({
        try {
            Update-PjmUpdateJobTick -Ui $script:Ui
            $rt = $script:Runtime
            if ($null -eq $rt) { return }
            $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
            if (($nowMs - [long]$script:LastConnectionCheck) -gt 5000) {
                $script:LastConnectionCheck = $nowMs
                $pref = [string]$rt.State.PreferredSerial
                Ensure-Connection -Runtime $rt -PreferredSerial $pref
                try {
                    $d = Get-DiskInfo
                    $rt.State.Fs = [string]$d.Fs
                    $rt.State.Free = [long]$d.Free
                    $rt.State.Total = [long]$d.Total
                    $rt.State.Writable = [bool]$d.Writable
                } catch { }
            }
            # 每 3 秒刷新一次下拉设备列表，保留用户当前手动选择
            if (($nowMs - [long]$script:LastDeviceListCheck) -gt 3000 -and -not $deviceCombo.DroppedDown) {
                $script:LastDeviceListCheck = $nowMs
                try {
                    $cands = @(Get-AdbDeviceCandidates -AdbPath ([string]$rt.State.Adb) -Runtime $rt -TimeoutMs 1500 -IncludeEmulators $true)
                    $oldPref = [string]$rt.State.PreferredSerial
                    $script:SuppressDeviceEvent = $true
                    try {
                        $deviceCombo.Items.Clear()
                        $autoItem = [pscustomobject]@{ Label = '自动连接（仅 USB 手机）'; Tag = '' }
                        [void]$deviceCombo.Items.Add($autoItem)
                        $selectedIdx = 0
                        foreach ($c in $cands) {
                            $tagText = ($c.Kind + ' · ' + $c.Serial + $(if (-not $c.Ready) { '（未授权）' } else { '' }))
                            $it = [pscustomobject]@{ Label = $tagText; Tag = $c.Serial }
                            $idx = $deviceCombo.Items.Add($it)
                            if ($c.Serial -eq $oldPref -and $oldPref -ne '') { $selectedIdx = $idx }
                        }
                        $deviceCombo.SelectedIndex = $selectedIdx
                    } finally { $script:SuppressDeviceEvent = $false }
                } catch { }
            }

            $st = $rt.State
            $task = $rt.Task
            $isConnected = ($st.Device -eq '已连接')
            $dotColor = if ($isConnected) { $okGreen } elseif ($st.Device -like '只检测到模拟器*') { $warnAmber } else { $grayDot }
            if ($statusDot.DotColor -ne $dotColor) { $statusDot.DotColor = $dotColor; $statusDot.Invalidate() }
            $badgeText = if ($isConnected) { 'USB 隧道已连接' } else { '等待 USB 连接' }
            if ($script:LastBadgeText -ne $badgeText) {
                $script:LastBadgeText = $badgeText
                $statusBadge.SetText($badgeText)
                if ($isConnected) {
                    $statusBadge.SetColors([System.Drawing.Color]::FromArgb(220, 252, 231), [System.Drawing.Color]::FromArgb(5, 150, 105))
                } else {
                    $statusBadge.SetColors([System.Drawing.Color]::FromArgb(241, 245, 249), $muted)
                }
            }
            $script:Ui.Device.Text = $st.Device
            $serialText = if ([string]::IsNullOrEmpty($script:Serial)) { '—' } else { $script:Serial }
            $script:Ui.Serial.Text = ('序列号：' + $serialText)
            $script:Ui.Data.Text = ('保存位置：' + $st.DataRoot)
            $script:Ui.Disk.Text = ('磁盘 ' + $st.Fs + ' · 可用 ' + (Format-Bytes $st.Free) + ' / 共 ' + (Format-Bytes $st.Total))
            $push = $rt.Push
            $pushLive = Test-PushLive $rt
            if ($pushLive) {
                $pTotal = [Math]::Max(1, [int]$push.total)
                $script:Ui.Progress.Style = [System.Windows.Forms.ProgressBarStyle]::Continuous
                $script:Ui.Progress.Maximum = $pTotal
                $script:Ui.Progress.Value = [Math]::Min($pTotal, [Math]::Max(0, [int]$push.done))
                $script:Ui.Stage.Text = ('手机推送中 · ' + $push.done + '/' + $push.total + ' 个')
                $pushRateText = if ([long]$push.speedBps -gt 0) { (' · ' + (Format-Bytes $push.speedBps) + '/s') } else { '' }
                $script:Ui.Speed.Text = ('已收 ' + (Format-Bytes $push.bytes) + $pushRateText + ' · 跳过 ' + $push.skipped + ' · 失败 ' + $push.failed + ' · 当前 ' + $push.current)
            } elseif ($task.active) {
                if ($task.total -gt 0) {
                    $script:Ui.Progress.Style = [System.Windows.Forms.ProgressBarStyle]::Continuous
                    $script:Ui.Progress.Maximum = [Math]::Max(1, [int]$task.total)
                    $script:Ui.Progress.Value = [Math]::Min([int]$task.total, [int]$task.done)
                } else {
                    $script:Ui.Progress.Style = [System.Windows.Forms.ProgressBarStyle]::Marquee
                }
                $script:Ui.Stage.Text = ('正在接收 · ' + $task.done + '/' + $task.total + ' 个')
                $script:Ui.Speed.Text = ('已收 ' + (Format-Bytes $task.bytes) + ' · ' + (Format-Bytes $task.speedBps) + '/s · 跳过 ' + $task.skipped + ' · 失败 ' + $task.failed)
            } else {
                $script:Ui.Progress.Style = [System.Windows.Forms.ProgressBarStyle]::Continuous
                if ([int]$task.total -gt 0) {
                    $script:Ui.Progress.Maximum = [Math]::Max(1, [int]$task.total)
                    $script:Ui.Progress.Value = [Math]::Min([int]$task.total, [int]$task.done)
                    $err = ''; if (-not [string]::IsNullOrEmpty($task.error)) { $err = ' · ' + $task.error }
                    $script:Ui.Stage.Text = ('上次接收完成 · ' + $task.done + '/' + $task.total + ' 个')
                    $script:Ui.Speed.Text = ('共 ' + (Format-Bytes $task.bytes) + ' · 跳过 ' + $task.skipped + ' · 失败 ' + $task.failed + $err)
                } elseif ([int]$push.total -gt 0) {
                    $script:Ui.Progress.Maximum = [Math]::Max(1, [int]$push.total)
                    $script:Ui.Progress.Value = [Math]::Min([int]$push.total, [int]$push.done)
                    $script:Ui.Stage.Text = ('上次推送完成 · ' + $push.done + '/' + $push.total + ' 个')
                    $script:Ui.Speed.Text = ('共收 ' + (Format-Bytes $push.bytes) + ' · 跳过 ' + $push.skipped + ' · 失败 ' + $push.failed)
                } else {
                    $script:Ui.Progress.Maximum = 100
                    $script:Ui.Progress.Value = 0
                    $script:Ui.Stage.Text = '就绪'
                    $script:Ui.Speed.Text = if ($isConnected) { '连接正常，等待手机端发起传输' } else { '请用数据线连接手机并在手机上允许 USB 调试' }
                }
            }
            $pMax = [Math]::Max(1, [int]$script:Ui.Progress.Maximum)
            $pPct = [int]([Math]::Round(100.0 * [int]$script:Ui.Progress.Value / $pMax))
            $script:Ui.Pct.Text = if (($pushLive -or $task.active -or [int]$script:Ui.Progress.Value -gt 0) -and $script:Ui.Progress.Style -ne [System.Windows.Forms.ProgressBarStyle]::Marquee) { ($pPct.ToString() + '%') } else { '' }
            $script:Ui.Progress.Invalidate()
            $script:Ui.Stop.Enabled = [bool]$task.active
            $count = 0
            $linesBatch = New-Object System.Collections.Generic.List[string]
            while ($count -lt 200) {
                $lineText = $null
                if (-not $rt.LogQueue.TryDequeue([ref]$lineText)) { break }
                $linesBatch.Add($lineText)
                $count++
            }
            if ($count -gt 0) {
                # 限制 RichTextBox 最大长度，避免无限增长卡顿
                if ($script:Ui.Log.TextLength -gt 400000) {
                    $trimStart = [Math]::Max(0, $script:Ui.Log.TextLength - 300000)
                    $script:Ui.Log.Select(0, $trimStart)
                    $script:Ui.Log.SelectedText = ''
                }
                $script:Ui.Log.SuspendLayout()
                try {
                    foreach ($ln in $linesBatch) { Set-PjmLogColoredLine $script:Ui.Log $ln }
                } finally { $script:Ui.Log.ResumeLayout() }
                $script:Ui.Log.SelectionStart = $script:Ui.Log.TextLength
                $script:Ui.Log.ScrollToCaret()
            }
        } catch {
            Write-Log ('界面刷新异常：' + $_.Exception.Message) '警告'
        }
    })

    $form.Add_FormClosing({
        param($sender, $e)
        try {
            if ($script:Closing) { return }
            $pushLive = Test-PushLive $script:Runtime
            if ($script:Runtime.Task.active -or $pushLive) {
                $what = if ($pushLive) { '手机正在往电脑推送文件' } else { '正在从手机接收文件' }
                $answer = ([System.Windows.Forms.MessageBox]::Show($script:Ui.Form, ($what + '，确定停止并退出吗？'), 'PJM Link', [System.Windows.Forms.MessageBoxButtons]::YesNo, [System.Windows.Forms.MessageBoxIcon]::Question, [System.Windows.Forms.MessageBoxDefaultButton]::Button2))
                if ($answer -ne [System.Windows.Forms.DialogResult]::Yes) { $e.Cancel = $true; return }
            }
            $script:Closing = $true
            $script:Ui.Stage.Text = '正在安全退出…'
            [System.Windows.Forms.Application]::DoEvents()
            $script:Ui.Timer.Stop()
            Stop-PjmUpdateWorker
            $script:Runtime.QuitEvent.Set()
            Stop-Pull -Runtime $script:Runtime -Quiet $true
            Stop-TransferServices -Runtime $script:Runtime
            Stop-JobEntry -Entry $script:Runtime.ServerJob -TimeoutMs 1200
            $script:Runtime.ServerJob = $null
            Stop-JobEntry -Entry $script:Runtime.FastJob -TimeoutMs 1200
            $script:Runtime.FastJob = $null
            Wait-PullJob -Runtime $script:Runtime -TimeoutMs 1500
            if (-not [string]::IsNullOrEmpty($script:Runtime.State.Adb) -and -not [string]::IsNullOrEmpty($script:Serial)) {
                Remove-Tunnels -AdbPath $script:Runtime.State.Adb -TargetSerial $script:Serial -Runtime $script:Runtime
            }
            Stop-BundledAdb
            Write-Log 'PJM Link 已退出'
        } catch {
            Write-Log ('退出清理异常：' + $_.Exception.Message) '错误'
        }
    })

    Remove-StalePartFiles
    Initialize-Connection -Runtime $runtime
    if ($runtime.State.Device -eq '已连接') {
        [void](Start-Pull -Runtime $runtime -Mode 'server')
        [void](Start-Pull -Runtime $runtime -Mode 'fast')
    } else {
        # 即使启动时手机未连接，也先把本机取回与快速接收服务拉起来，手机稍后插上即可直接收
        [void](Start-Pull -Runtime $runtime -Mode 'server')
        [void](Start-Pull -Runtime $runtime -Mode 'fast')
    }
    & $layoutBlock
    $timer.Start()
    Write-Log ('PJM Link 启动，数据目录：' + $script:Data)
    [System.Windows.Forms.Application]::Run($form)
    Stop-BundledAdb
    [Environment]::Exit(0)
}

$jobVar = Get-Variable -Name PjmLinkJob -Scope Global -ErrorAction SilentlyContinue
if ($null -ne $jobVar -and $jobVar.Value -is [hashtable]) {
    $script:Runtime = $jobVar.Value.Runtime
    $mode = 'pull'
    if ($null -ne $jobVar.Value.Mode) { $mode = [string]$jobVar.Value.Mode }
    if ($mode -eq 'server') {
        Invoke-ServerLoop -Runtime $script:Runtime
    } elseif ($mode -eq 'fast') {
        # 独立 runspace：只跑快速上传循环（由主界面用 Start-Pull -Mode fast 启动）
        Invoke-FastUploadLoop -Runtime $script:Runtime
    } else {
        $dates = @()
        if ($null -ne $jobVar.Value.Dates) { $dates = @($jobVar.Value.Dates) }
        $cats = @()
        if ($null -ne $jobVar.Value.Categories) { $cats = @($jobVar.Value.Categories) }
        Invoke-PullJob -Runtime $script:Runtime -Dates $dates -Categories $cats
    }
    return
}

Enable-PjmDpiAwareness
$script:InstanceMutex = Enter-SingleInstance
if ($null -eq $script:InstanceMutex) {
    Write-Log '已有 PJM Link 正在运行（同一数据目录），本次启动已忽略。' '警告'
    try {
        Add-Type -AssemblyName System.Windows.Forms
        [void][System.Windows.Forms.MessageBox]::Show('已有 PJM Link 正在运行（同一保存目录）。' + [Environment]::NewLine + '为避免争抢端口与重复接收，本次不会重复启动。', 'PJM Link', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Information)
    } catch { }
    exit 0
}

try {
    Start-MainWindow
} catch {
    $errDetail = $_.Exception.Message
    $pos = $_.InvocationInfo.PositionMessage
    if (-not [string]::IsNullOrWhiteSpace($pos)) {
        $errDetail = $errDetail + ' | ' + (($pos -replace '\s+', ' ').Trim())
    }
    Write-Log ('启动失败：' + $errDetail) '错误'
    try {
        Add-Type -AssemblyName System.Windows.Forms
        [void][System.Windows.Forms.MessageBox]::Show('PJM Link 启动失败：' + $_.Exception.Message, 'PJM Link', [System.Windows.Forms.MessageBoxButtons]::OK, [System.Windows.Forms.MessageBoxIcon]::Error)
    } catch { }
}


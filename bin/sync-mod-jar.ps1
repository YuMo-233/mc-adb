param(
  # 权威 jar：所有目标都对齐到这一份；省略时用本仓库 build/libs/mcadb-1.0.0.jar
  [string]$Jar = "",
  # 搜索根：在它下面递归找 <任意>/run/mods/mcadb-1.0.0.jar；可重复传（-Root A -Root B）
  [string[]]$Root = @('C:\Users\Administrator\orca\workspaces', 'D:\app'),
  # 精确目标：只对齐这几个文件（可重复）；文件不存在就新建；给了它就忽略 -Root
  [string[]]$Target = @(),
  # 只打印不写盘
  [switch]$DryRun
)
# sync-mod-jar.ps1 -- 把各工区的 run/mods/mcadb-1.0.0.jar 对齐到同一份权威 jar。
# 只认 */run/mods/mcadb-1.0.0.jar 这一种路径；build/libs、build/moddev 里的构建产物永远不碰。
# 用法：powershell -NoProfile -ExecutionPolicy Bypass -File bin/sync-mod-jar.ps1 [-Jar <path>] [-Root <dir> ...] [-DryRun]
# 退出码：0 = 全部一致 / 没有目标；1 = 参数错或权威 jar 不存在；2 = 至少一份覆盖失败。
$ErrorActionPreference = 'Stop'
# 中文表格在 chcp 65001 的控制台和管道里都要能读，这行和 mcadb 的做法一致。
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$script:JarName = 'mcadb-1.0.0.jar'
# 唯一判据：路径以 /run/mods/mcadb-1.0.0.jar 结尾（先把反斜杠统一成正斜杠、再小写比较）。
# 不用正则字符集：Windows PowerShell 里 [/\] 会报「未终止的 [] 集」，而这里根本不需要正则。
$script:TargetSuffix = ('/run/mods/' + $script:JarName).ToLowerInvariant()
# 改名 mc-adb 之前发出去的分发 jar 带旧前缀（见 docs/mod-jar-distribution.md）。老工区 run/mods 里
# 那份还留着的话，会和 mcadb-1.0.0.jar 一起被 FML 加载：两个模组、两个 HTTP 端口抢同一个号。
# 所以每覆盖完一份新 jar，就把同目录里旧前缀的 jar 一并删掉。只认这一个前缀，别的模组不碰。
$script:LegacyJarPattern = 'aiscaffold-*.jar'

function Get-FullPath([string]$p) {
    if ([string]::IsNullOrWhiteSpace($p)) { return $null }
    try {
        $q = $p.Trim().Trim('"')
        if ($q -match '^~') { $q = $q -replace '^~', [regex]::Escape($env:USERPROFILE) }
        return [IO.Path]::GetFullPath([Environment]::ExpandEnvironmentVariables($q))
    } catch { return $null }
}

function Test-TargetPath([string]$full) {
    if ([string]::IsNullOrWhiteSpace($full)) { return $false }
    $norm = $full.Replace('\', '/').ToLowerInvariant()
    return $norm.EndsWith($script:TargetSuffix)
}

# 不用 Get-FileHash：这台机器的 PSModulePath 里混进了 PowerShell 7 的 Utility 模块，
# Windows PowerShell 5.1 下 Get-FileHash 会直接 CommandNotFound（CI 上不一定复现，不能赌）。
function Get-Md5Of([string]$path) {
    $fs = $null
    $md5 = $null
    try {
        # FileShare.ReadWrite：客户端正开着的 jar 也能读，别因为共享冲突把「一致」误报成失败。
        $fs = [IO.File]::Open($path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
        $md5 = [Security.Cryptography.MD5]::Create()
        $bytes = $md5.ComputeHash($fs)
        return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
    } catch { return $null }
    finally {
        if ($md5) { $md5.Dispose() }
        if ($fs) { $fs.Dispose() }
    }
}

# 在若干根目录下递归找目标 jar。只收 */run/mods/* 这一种；同一路径（大小写不同）只留一份。
function Find-TargetJars([string[]]$roots) {
    $seen = @{}
    $found = New-Object System.Collections.ArrayList
    foreach ($r in @($roots)) {
        if ([string]::IsNullOrWhiteSpace($r)) { continue }
        $rp = Get-FullPath $r
        if (-not $rp -or -not [IO.Directory]::Exists($rp)) {
            [Console]::Out.WriteLine('WARN    root not found: ' + $r)
            continue
        }
        $files = @(Get-ChildItem -LiteralPath $rp -Filter $script:JarName -File -Recurse -ErrorAction SilentlyContinue)
        foreach ($f in $files) {
            $full = [string]$f.FullName
            if (-not (Test-TargetPath $full)) { continue }
            $key = $full.ToLowerInvariant()
            if ($seen.ContainsKey($key)) { continue }
            $seen[$key] = $true
            [void]$found.Add($full)
        }
    }
    return @($found)
}

# 删掉同目录里旧前缀的 jar，返回删掉的文件名。拿不到就返回空（不因为删不掉让同步失败）。
function Remove-LegacyJars([string]$dir) {
    $removed = @()
    if (-not $dir -or -not [IO.Directory]::Exists($dir)) { return @() }
    $legacy = @(Get-ChildItem -LiteralPath $dir -Filter $script:LegacyJarPattern -File -ErrorAction SilentlyContinue)
    foreach ($f in $legacy) {
        try { [IO.File]::Delete($f.FullName); $removed += [string]$f.Name } catch { }
    }
    return @($removed)
}

function Show-Table($rows) {
    $w0 = 4; $w1 = 7; $w2 = 7; $w3 = 6
    foreach ($row in @($rows)) {
        if ($row.Path.Length -gt $w0) { $w0 = $row.Path.Length }
        if ($row.Old.Length -gt $w1) { $w1 = $row.Old.Length }
        if ($row.New.Length -gt $w2) { $w2 = $row.New.Length }
        if ($row.Result.Length -gt $w3) { $w3 = $row.Result.Length }
    }
    $fmt = '{0,-' + $w0 + '}  {1,-' + $w1 + '}  {2,-' + $w2 + '}  {3}'
    [Console]::Out.WriteLine(($fmt -f 'path', 'old md5', 'new md5', 'result'))
    [Console]::Out.WriteLine(($fmt -f ('-' * $w0), ('-' * $w1), ('-' * $w2), ('-' * $w3)))
    foreach ($row in @($rows)) {
        [Console]::Out.WriteLine(($fmt -f $row.Path, $row.Old, $row.New, $row.Result))
    }
}

# ---- 权威 jar ---------------------------------------------------------

if ([string]::IsNullOrWhiteSpace($Jar)) {
    $Jar = Join-Path (Split-Path -Parent $PSScriptRoot) 'build/libs/mcadb-1.0.0.jar'
}
$jarPath = Get-FullPath $Jar
if (-not $jarPath -or -not [IO.File]::Exists($jarPath)) {
    [Console]::Error.WriteLine('ERROR   authoritative jar not found: ' + $Jar)
    [Console]::Error.WriteLine('        pass -Jar <path>, or build it first (./gradlew build)')
    exit 1
}
$newMd5 = Get-Md5Of $jarPath
if (-not $newMd5) {
    [Console]::Error.WriteLine('ERROR   cannot read md5 of ' + $jarPath)
    exit 1
}

$mode = 'copy'
if ($DryRun) { $mode = 'dry-run (no writes)' }

[Console]::Out.WriteLine('mcadb jar sync')
[Console]::Out.WriteLine('mode    : ' + $mode)
[Console]::Out.WriteLine('jar     : ' + $jarPath)
[Console]::Out.WriteLine('jar md5 : ' + $newMd5)

# ---- 目标清单 ---------------------------------------------------------

$targets = @()
if (@($Target).Count -gt 0) {
    $seen = @{}
    $list = New-Object System.Collections.ArrayList
    foreach ($t in @($Target)) {
        if ([string]::IsNullOrWhiteSpace($t)) { continue }
        $tp = Get-FullPath $t
        if (-not $tp) {
            [Console]::Error.WriteLine('ERROR   invalid -Target path: ' + $t)
            exit 1
        }
        if (-not (Test-TargetPath $tp)) {
            [Console]::Error.WriteLine('ERROR   refusing to touch a path outside */run/mods/: ' + $tp)
            exit 1
        }
        $key = $tp.ToLowerInvariant()
        if ($seen.ContainsKey($key)) { continue }
        $seen[$key] = $true
        [void]$list.Add($tp)
    }
    $targets = @($list | Sort-Object)
    [Console]::Out.WriteLine('targets : ' + $targets.Count + ' (explicit -Target; -Root ignored)')
} else {
    $rootText = (@($Root) | Where-Object { $_ }) -join ' ; '
    [Console]::Out.WriteLine('roots   : ' + $rootText)
    $targets = @(Find-TargetJars $Root | Sort-Object)
}

if ($targets.Count -eq 0) {
    [Console]::Out.WriteLine('没有找到目标 (no target jars found)')
    exit 0
}

# ---- 逐份比对 / 覆盖 ---------------------------------------------------

$rows = @()
$failures = @()
$copied = 0
$created = 0
$same = 0
$would = 0
$legacyRemoved = @()

foreach ($t in $targets) {
    $exists = [IO.File]::Exists($t)
    $old = $null
    if ($exists) { $old = Get-Md5Of $t }
    if (-not $old) { $old = 'n/a' }

    $row = [pscustomobject]@{ Path = $t; Old = [string]$old; New = $newMd5; Result = 'same' }

    if ($exists -and $old -eq $newMd5) {
        $row.Result = 'same'
        $same++
    } elseif ($DryRun) {
        if ($exists) { $row.Result = 'dry-run: copy' } else { $row.Result = 'dry-run: create' }
        $would++
    } else {
        try {
            if (-not $exists) {
                $dir = Split-Path -Parent $t
                if (-not [IO.Directory]::Exists($dir)) { [void][IO.Directory]::CreateDirectory($dir) }
                [IO.File]::Copy($jarPath, $t, $false)
                $row.Result = 'created'
                $created++
            } else {
                [IO.File]::Copy($jarPath, $t, $true)
                $row.Result = 'copied'
                $copied++
            }
            $row.New = [string](Get-Md5Of $t)
            $legacyRemoved += @(Remove-LegacyJars (Split-Path -Parent $t))
        } catch {
            $row.Result = 'FAILED'
            $failures += ($t + ' : ' + $_.Exception.Message)
        }
    }
    $rows += $row
}

Show-Table $rows
[Console]::Out.WriteLine('')
if ($legacyRemoved.Count -gt 0) {
    [Console]::Out.WriteLine('legacy  : removed ' + $legacyRemoved.Count + ' old-name jar(s): ' + ($legacyRemoved -join ', '))
}
[Console]::Out.WriteLine(('summary: targets=' + $targets.Count + ' copied=' + $copied + ' created=' + $created +
                          ' same=' + $same + ' would=' + $would + ' failed=' + $failures.Count))

if ($failures.Count -gt 0) {
    [Console]::Error.WriteLine('')
    [Console]::Error.WriteLine('FAILED (' + $failures.Count + '):')
    foreach ($f in $failures) { [Console]::Error.WriteLine('  - ' + $f) }
    exit 2
}
exit 0

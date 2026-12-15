# =====================================================================
#  common.ps1 - 输出 / 注册表 / HTTP 底座
# =====================================================================
#  最小的那层：错误输出、实例注册表读取、curl 调用、响应渲染、
#  实例解析。别的模块都往这里找函数，这里不反过来依赖任何人。
# =====================================================================

function Err([string]$m) { $script:LastError = $m; [Console]::Error.WriteLine($m) }

# ---- 路径 --------------------------------------------------------------

function Get-FullPath([string]$p) {
    if ([string]::IsNullOrWhiteSpace($p)) { return $null }
    try {
        $q = $p.Trim().Trim('"')
        if ($q -match '^~') { $q = $q -replace '^~', [regex]::Escape($env:USERPROFILE) }
        return [IO.Path]::GetFullPath([Environment]::ExpandEnvironmentVariables($q))
    } catch { return $null }
}

# ---- 实例注册表 --------------------------------------------------------

function Get-RegPath {
    if ($script:RegPath) { return $script:RegPath }
    $baseDir = $env:MCADB_HOME
    if (-not $baseDir) {
        $ad = $env:APPDATA
        if (-not $ad) { $ad = Join-Path $env:USERPROFILE 'AppData\Roaming' }
        $baseDir = Join-Path $ad 'mcadb'
    }
    $script:RegPath = Join-Path $baseDir 'instances.json'
    return $script:RegPath
}

function Get-Instances {
    $path = Get-RegPath
    if (-not (Test-Path -LiteralPath $path)) { return @() }
    $raw = $null
    try { $raw = [IO.File]::ReadAllText($path, [Text.Encoding]::UTF8) }
    catch { try { $raw = [IO.File]::ReadAllText($path) } catch { return @() } }
    if ([string]::IsNullOrWhiteSpace($raw)) { return @() }
    try { $data = $raw | ConvertFrom-Json } catch { return @() }
    if ($data -is [array]) { return @($data) }
    if ($data.PSObject.Properties.Name -contains 'instances') { return @($data.instances) }
    return @($data)
}

function Resolve-Instance([string]$WantId) {
    $list = @(Get-Instances)
    if ($list.Count -eq 0) {
        Exit-Contract 2 'NO_INSTANCE' '没有运行中的实例' '先跑 mcadb launch --project . 起一个客户端；确实不需要实例就别发这条命令'
        return
    }
    if ($WantId) {
        $hit = @($list | Where-Object { [string]$_.id -eq $WantId })
        if ($hit.Count -eq 0) {
            if (-not $script:JsonMode) {
                [Console]::Out.WriteLine('候选:')
                foreach ($e in $list) { [Console]::Out.WriteLine("  $($e.id)  (port=$($e.port), side=$($e.side))") }
            }
            Exit-Contract 1 'INSTANCE_NOT_FOUND' "找不到实例: $WantId" "先跑 mcadb devices 看当前有哪些实例（id 必须精确匹配）；候选: $($list.id -join ', ')"
            return
        }
        return $hit[0]
    }
    if ($list.Count -gt 1) {
        if (-not $script:JsonMode) {
            [Console]::Out.WriteLine('候选:')
            foreach ($e in $list) { [Console]::Out.WriteLine("  $($e.id)  (port=$($e.port), side=$($e.side))") }
        }
        Exit-Contract 1 'AMBIGUOUS_INSTANCE' '检测到多个实例，请用 -s <id> 指定' "用 -s 指定其中一条，候选: $($list.id -join ', ')"
        return
    }
    return $list[0]
}

# ---- 输出 / HTTP -------------------------------------------------------

function Out-Json($obj) {
    $s = $obj | ConvertTo-Json -Depth 30
    # PowerShell 5.1 escapes non-ASCII as \uXXXX; restore real characters.
    $s = [regex]::Replace($s, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) })
    [Console]::Out.WriteLine($s)
}

function Handle-Response([string]$raw) {
    if ([string]::IsNullOrWhiteSpace($raw)) {
        Exit-Contract 2 'EMPTY_RESPONSE' 'mcadb: 服务端返回空响应' '确认客户端在跑（mcadb devices）；没起就 mcadb launch --project .，起不来看 <project>/run/mcadb-launch.log'
        return
    }
    $obj = $null
    try { $obj = $raw | ConvertFrom-Json } catch { $obj = $null }
    if ($null -ne $obj) {
        if ($script:JsonMode) {
            # --json 下 stdout 只允许一个信封对象：把服务端响应整个放进 data，
            # ok 真假决定退出码（3 = 服务端明确拒绝）。
            if ($obj.PSObject.Properties.Name -contains 'ok' -and $obj.ok -eq $false) {
                $msg = '服务端返回 ok:false'
                if ($obj.PSObject.Properties.Name -contains 'error') { $msg = "服务端返回 ok:false：$($obj.error)" }
                Write-JsonError 'SERVER_ERROR' $msg '先看 mcadb functions --json 确认函数名与参数，再看 <project>/run/mcadb-launch.log 的服务端记录'
                exit 3
            }
            Write-JsonOk $obj
            exit 0
        }
        Out-Json $obj
        if ($obj.PSObject.Properties.Name -contains 'ok' -and $obj.ok -eq $false) { exit 3 }
        exit 0
    }
    if ($script:JsonMode) {
        # 服务端给了一堆非 JSON：--json 模式下不能把裸文本吐到 stdout，
        # 否则下游拿不到信封，直接算失败并给出排查方向。
        Exit-Contract 3 'UNPARSEABLE_RESPONSE' ("服务端返回的不是 JSON: " + $raw) '确认端口没指错（mcadb devices 看端口）；客户端版本不对就重启客户端再试'
    }
    [Console]::Out.WriteLine($raw)
    exit 0
}

function Invoke-Api([string]$Method, [string]$Path, [string]$BodyJson) {
    $url = "http://127.0.0.1:$($script:Port)$Path"
    $curlArgs = @('-s', '-S', '--max-time', 30)
    if ($script:Token) { $curlArgs += @('-H', "X-Scaffold-Token: $($script:Token)") }
    $tmp = $null
    if ($BodyJson) {
        $tmp = [IO.Path]::GetTempFileName()
        [IO.File]::WriteAllText($tmp, $BodyJson, (New-Object Text.UTF8Encoding($false)))
        $curlArgs += @('-H', 'Content-Type: application/json', '--data-binary', "@$tmp")
    }
    $curlArgs += $url
    try {
        $prev = $ErrorActionPreference
        $ErrorActionPreference = 'SilentlyContinue'
        try {
            $lines = & curl.exe @curlArgs 2>$null
            $code = $LASTEXITCODE
        } finally { $ErrorActionPreference = $prev }
        if ($code -ne 0) {
            Err "mcadb: 连不上 $url (curl 退出码 $code)"
            Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $url (curl 退出码 $code)" "先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .，起不来看 <project>/run/mcadb-launch.log"
            return
        }
        return ($lines -join "`n")
    } finally {
        if ($tmp) { Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue }
    }
}
# =====================================================================
#  common.ps1 - 输出 / 注册表 / HTTP 底座
# =====================================================================
#  最小的那层：错误输出、实例注册表读取、curl 调用、响应渲染、
#  实例解析。别的模块都往这里找函数，这里不反过来依赖任何人。
# =====================================================================

function Err([string]$m) { [Console]::Error.WriteLine($m) }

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
        Err '没有运行中的实例'
        exit 2
    }
    if ($WantId) {
        $hit = @($list | Where-Object { [string]$_.id -eq $WantId })
        if ($hit.Count -eq 0) {
            Err "找不到实例: $WantId"
            [Console]::Out.WriteLine('候选:')
            foreach ($e in $list) { [Console]::Out.WriteLine("  $($e.id)  (port=$($e.port), side=$($e.side))") }
            exit 1
        }
        return $hit[0]
    }
    if ($list.Count -gt 1) {
        Err '检测到多个实例，请用 -s <id> 指定'
        [Console]::Out.WriteLine('候选:')
        foreach ($e in $list) { [Console]::Out.WriteLine("  $($e.id)  (port=$($e.port), side=$($e.side))") }
        exit 1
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
        Err 'mcadb: 服务端返回空响应'
        exit 2
    }
    $obj = $null
    try { $obj = $raw | ConvertFrom-Json } catch { $obj = $null }
    if ($null -ne $obj) {
        Out-Json $obj
        if ($obj.PSObject.Properties.Name -contains 'ok' -and $obj.ok -eq $false) { exit 3 }
    } else {
        [Console]::Out.WriteLine($raw)
    }
    exit 0
}

function Invoke-Api([string]$Method, [string]$Path, [string]$BodyJson) {
    $url = "http://127.0.0.1:$($script:Port)$Path"
    $curlArgs = @('-s', '-S', '--max-time', '30')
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
            exit 2
        }
        return ($lines -join "`n")
    } finally {
        if ($tmp) { Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue }
    }
}

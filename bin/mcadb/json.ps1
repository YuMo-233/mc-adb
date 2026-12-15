# =====================================================================
#  json.ps1 - 机器可读输出契约（--json）
# =====================================================================
#  契约: stdout 只有一个 JSON 对象，形状固定为
#      {"ok": true,  "data": <任意>, "error": null}
#      {"ok": false, "data": null,   "error": {"code": ..., "message": ..., "hint": ...}}
#  人类提示、进度、告警一律走 stderr，所以 --json 的 stdout 可以直接喂 jq。
#  不开 --json 时这些函数不会被调用，原来的中文人类输出一个字节都不变。
#
#  error.hint 是「下一步该跑哪条命令」，不是安慰话。Err 在 --json 模式下把
#  最后一次报错文本记下来；真的有错误分支忘了带 hint 时，Exit-Contract 用这句
#  原始报错兜底，保证 hint 永远非空（自测会把这种漏网当失败抓出来）。
# =====================================================================

$script:JsonMode = $false
$script:LastError = ''

function Write-JsonObj($Obj) {
    $s = $Obj | ConvertTo-Json -Depth 30 -Compress
    # PowerShell 5.1 escapes non-ASCII as \uXXXX; restore real characters.
    $s = [regex]::Replace($s, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) })
    [Console]::Out.WriteLine($s)
    [Console]::Out.Flush()
}

function Write-JsonOk($Data) {
    Write-JsonObj ([ordered]@{ ok = $true; data = $Data; error = $null })
}

function Write-JsonError([string]$Code, [string]$Message, [string]$Hint) {
    Write-JsonObj ([ordered]@{
            ok    = $false
            data  = $null
            error = [ordered]@{ code = $Code; message = $Message; hint = $Hint }
        })
}


# 人类提示（进度、补丁说明、告警）在 --json 模式下必须让开 stdout：
# 契约要求 stdout 只有一个 JSON 对象，所以这些行改走 stderr，jq 一端不受影响。
function Write-Note([string]$Line) {
    if ($script:JsonMode) { [Console]::Error.WriteLine($Line) }
    else { [Console]::Out.WriteLine($Line) }
}

# 没带 hint 时的兜底：直接用最后一次报错文本，绝不返回空串。
function Get-FallbackHint([string]$Message) {
    if (-not [string]::IsNullOrWhiteSpace($script:LastError) -and [string]::IsNullOrWhiteSpace($Message)) {
        return $script:LastError
    }
    if (-not [string]::IsNullOrWhiteSpace($script:LastError)) { return $script:LastError }
    return '先跑 mcadb help --json 看子命令与参数'
}

# 所有错误的统一出口：先按原样把 message 打到 stderr，再按退出码收场。
#   1 = 参数错误 / 找不到实例 / 找不到项目等
#   2 = 连不上
#   3 = 服务端 ok:false
# 这两个模式下 --help 没意义（AI 要的是 JSON），所以不加 help 让 help --json 干净。
function Exit-Contract {
    param(
        [int]$Code,
        [string]$ErrCode,
        [string]$Message,
        [string]$Hint
    )
    Err $Message
    if ($script:JsonMode) {
        if ([string]::IsNullOrWhiteSpace($Hint)) { $Hint = Get-FallbackHint $Message }
        Write-JsonError $ErrCode $Message $Hint
    }
    exit $Code
}

# ---- 版本 --------------------------------------------------------------

# CLI 自己的版本。和 mod 的 jar 名（$script:ModJarName = mcadb-1.0.0.jar）保持一致。
function Get-CliVersion { return '1.0.0' }

# API 契约版本：/api/* 这些端点的形状。改了响应结构才动它。
function Get-ApiVersion { return '1.0.0' }

# mod 版本只能从运行中的实例读：/api/health 的 version 字段（HttpApiServer.health()）。
# 没有实例、或响应里没这个字段，就返回 $null —— 不编一个版本号出来。
function Get-ModVersion($Inst) {
    if ($null -eq $Inst -or [int]$Inst.port -le 0) { return $null }
    $url = "http://127.0.0.1:$($Inst.port)/api/health"
    $curlArgs = @('-s', '-S', '--max-time', '3')
    if ($script:Token) { $curlArgs += @('-H', "X-Scaffold-Token: $($script:Token)") }
    $curlArgs += $url
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'SilentlyContinue'
    try {
        $out = & curl.exe @curlArgs 2>$null
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $prev }
    if ($code -ne 0) { return $null }
    $body = (@($out) | ForEach-Object { [string]$_ }) -join "`n"
    if ([string]::IsNullOrWhiteSpace($body)) { return $null }
    try { $obj = $body | ConvertFrom-Json } catch { return $null }
    if ($null -eq $obj) { return $null }
    if (-not ($obj.PSObject.Properties.Name -contains 'version')) { return $null }
    $v = [string]$obj.version
    if ([string]::IsNullOrWhiteSpace($v)) { return $null }
    return $v
}

# ---- --wait-for-device -------------------------------------------------

# adb 的 wait-for-device：轮询 /api/health 直到就绪。
# 就绪 = 连得上 + ok:true。超时按「连不上」收场（退出码 2 + hint）。
function Wait-ForDevice($Inst, [int]$TimeoutSec) {
    $url = "http://127.0.0.1:$($Inst.port)/api/health"
    $deadline = [datetime]::UtcNow.AddSeconds($TimeoutSec)
    while ($true) {
        if (Test-Health ([int]$Inst.port)) { return }
        if ([datetime]::UtcNow -ge $deadline) {
            Exit-Contract 2 'DEVICE_NOT_READY' ("实例 $($Inst.id) 等 $TimeoutSec 秒仍未就绪 ($url)") ("看客户端起没起来：mcadb devices；还没起就跑 mcadb launch --project .，起不出来看 <project>/run/mcadb-launch.log")
        }
        Start-Sleep -Milliseconds 500
    }
}

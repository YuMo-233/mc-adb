#@mcadb-module order=20
# =====================================================================
#  common.ps1 - 输出 / 注册表 / HTTP 底座
# =====================================================================
#  最小的那层：错误输出、实例注册表读取、端点表、curl 调用（唯一一处）、
#  响应渲染、实例解析。别的模块都往这里找函数，这里不反过来依赖任何人。
#
#  HTTP 只有一条路：Invoke-HttpRequest -> Invoke-NativeCapture -> curl.exe。
#  端点路径、token 头、$LASTEXITCODE / ErrorActionPreference 的收尾都只在这里写一次；
#  上层（cli / json / client）一律不许自己拼 curl 参数。
# =====================================================================

function Err([string]$m) { $script:LastError = $m; [Console]::Error.WriteLine($m) }

# ---- 端点表（唯一真相源）-----------------------------------------------
#  客户端只监听本机 loopback；路径在这里写一次，help/usage 里的路径也是从这张表
#  取的（schema.ps1 只存端点名，不存路径）。

$script:Endpoints = [ordered]@{
    health        = '/api/health'
    state         = '/api/state'
    functions     = '/api/functions'
    call          = '/api/call'
    clientcommand = '/api/clientcommand'
    shot          = '/api/screen/shot'
    ui            = '/api/screen/ui'
    control       = '/api/control'
    inputTap      = '/api/input/tap'
    inputSwipe    = '/api/input/swipe'
    inputKey      = '/api/input/key'
    inputText     = '/api/input/text'
    fsPush        = '/api/fs/push'
    fsPull        = '/api/fs/pull'
    logcat        = '/api/logcat'
    screenRecord  = '/api/screen/record'
}

$script:HttpHost = '127.0.0.1'

function Get-Endpoint([string]$Name) {
    if ($script:Endpoints.Contains($Name)) { return [string]$script:Endpoints[$Name] }
    return '/' + $Name
}

function Get-BaseUrl([int]$Port) {
    return ('http://' + $script:HttpHost + ':' + $Port)
}

function Get-HealthUrl([int]$Port) {
    return ((Get-BaseUrl $Port) + (Get-Endpoint 'health'))
}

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

# ---- 输出 --------------------------------------------------------------

function Out-Json($obj) {
    $s = $obj | ConvertTo-Json -Depth 30
    # PowerShell 5.1 escapes non-ASCII as \uXXXX; restore real characters.
    $s = [regex]::Replace($s, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) })
    [Console]::Out.WriteLine($s)
}

# ---- 外部进程（唯一收尾处）--------------------------------------------
#  $LASTEXITCODE 和 ErrorActionPreference 只在这一次收尾：任何「跑个 exe 拿输出和退出码」
#  的地方都走这里，别再各自写一份 try/finally。

function Invoke-NativeCapture([string]$FilePath, [string[]]$ArgumentList) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'SilentlyContinue'
    try {
        $out = & $FilePath @ArgumentList 2>$null
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $prev }
    $text = ''
    if ($null -ne $out) {
        $parts = @()
        foreach ($o in @($out)) { if ($null -ne $o) { $parts += [string]$o } }
        $text = ($parts -join "`n")
    }
    return [pscustomobject]@{ ExitCode = $code; Text = $text }
}

# ---- HTTP（唯一一处 curl）----------------------------------------------
#  Invoke-HttpRequest 是唯一拼 curl 参数的地方：token 头、超时、请求体临时文件、
#  二进制落盘（-o）都在这里。返回裸结果，连不上/空响应的对外契约由 Invoke-Api 管。

function Invoke-HttpRequest {
    param(
        [int]$Port,
        [string]$Method,
        [string]$Path,
        [string]$BodyJson,
        [string]$OutFile,
        [string]$BodyFile,
        [int]$TimeoutSec = 30
    )
    $url = (Get-BaseUrl $Port) + $Path
    $curlArgs = @('-s', '-S', '--max-time', [string]$TimeoutSec)
    if ($script:Token) { $curlArgs += @('-H', ("X-Scaffold-Token: $($script:Token)")) }
    $tmp = $null
    if ($BodyFile) {
        $curlArgs += @('-H', 'Content-Type: application/octet-stream', '--data-binary', "@$BodyFile")
    } elseif ($BodyJson) {
        $tmp = [IO.Path]::GetTempFileName()
        [IO.File]::WriteAllText($tmp, $BodyJson, (New-Object Text.UTF8Encoding($false)))
        $curlArgs += @('-H', 'Content-Type: application/json', '--data-binary', "@$tmp")
    }
    if ($OutFile) { $curlArgs += @('-o', $OutFile) }
    $curlArgs += $url
    try {
        $r = Invoke-NativeCapture 'curl.exe' $curlArgs
    } finally {
        if ($tmp) { Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue }
    }
    return [pscustomobject]@{ Url = $url; ExitCode = $r.ExitCode; Text = $r.Text }
}

function Invoke-Api([string]$Method, [string]$EndpointName, [string]$BodyJson, [string]$OutFile, [string]$BodyFile) {
    $r = Invoke-HttpRequest -Port $script:Port -Method $Method -Path (Get-Endpoint $EndpointName) -BodyJson $BodyJson -OutFile $OutFile -BodyFile $BodyFile
    if ($r.ExitCode -ne 0) {
        Err "mcadb: 连不上 $($r.Url) (curl 退出码 $($r.ExitCode))"
        Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $($r.Url) (curl 退出码 $($r.ExitCode))" '先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .，起不来看 <project>/run/mcadb-launch.log'
        return
    }
    return $r.Text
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
                # 服务端错误体可能是字符串（老），也可能是 {code,message,hint} 对象（新）。
                $err = $obj.error
                $code = 'SERVER_ERROR'
                $message = $msg
                $hint = '先看 mcadb functions --json 确认函数名与参数，再看 <project>/run/mcadb-launch.log 的服务端记录'
                if ($null -ne $err -and $err.PSObject.Properties.Name -contains 'code') {
                    if ($err.PSObject.Properties.Name -contains 'code') { $code = [string]$err.code }
                    if ($err.PSObject.Properties.Name -contains 'message') { $message = [string]$err.message }
                    if ($err.PSObject.Properties.Name -contains 'hint') { $hint = [string]$err.hint }
                } elseif ($null -ne $err) {
                    $message = "服务端返回 ok:false：$($err)"
                }
                Write-JsonError $code $message $hint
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
# =====================================================================
#  mcadb-contract-selftest.ps1 - mcadb CLI 六条契约的验收脚本
# =====================================================================
#  用法: powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb-contract-selftest.ps1
#
#  造假注册表和假 HTTP 端点，用真入口 bin/mcadb.cmd 逐个跑子命令，
#  校验 JSON 信封 / 退出码 / error.hint 是否满足六条契约。
#  不读 stdin、不起任何 JVM：假端点是 PowerShell HttpListener，只回本地 loopback。
# =====================================================================

$ContractHome = Join-Path ([IO.Path]::GetTempPath()) ('mcadb-contract-' + $PID)
if (Test-Path -LiteralPath $ContractHome) { Remove-Item -LiteralPath $ContractHome -Recurse -Force }
[IO.Directory]::CreateDirectory($ContractHome) | Out-Null

# 假服务端：/api/health 回 ok:true（含 version），其余端点回 ok:false。
# 服务端跑在主线程的轮询里，被测的 mcadb 子命令放在后台 job 里跑，两边并发不死锁。
$fakePort = 59999
$listener = [System.Net.HttpListener]::new()
$listener.Prefixes.Add('http://127.0.0.1:' + $fakePort + '/')
$listener.Start()
$script:Pending = $null
$McadbCmd = Join-Path (Split-Path $PSScriptRoot -Parent) 'mcadb.cmd'
function Serve-Once($Ctx) {
    try {
        # 把请求体读干净：push 这类带文件体的 POST，不排空会让 curl 撞到断开的管道
        if ($Ctx.Request.HasEntityBody) {
            $drain = New-Object IO.StreamReader($Ctx.Request.InputStream, [Text.Encoding]::UTF8)
            $null = $drain.ReadToEnd()
            $drain.Close()
        }
        $path = $Ctx.Request.Url.AbsolutePath
        if ($path -eq '/api/health') {
            $body = '{"ok":true,"version":"1.0.0","port":' + $fakePort + '}'
        } else {
            $body = '{"ok":false,"error":{"code":"FAKE","message":"fake server refused","hint":"测试用提示"}}'
        }
        $buf = [Text.Encoding]::UTF8.GetBytes($body)
        $Ctx.Response.ContentType = 'application/json'
        $Ctx.Response.ContentLength64 = $buf.Length
        $Ctx.Response.OutputStream.Write($buf, 0, $buf.Length)
        $Ctx.Response.OutputStream.Close()
    } finally {
        $Ctx.Response.Close()
    }
}

$instances = @(
    [ordered]@{ id='contract-dead-1'; port=59998; project='contract-fake'; side='unknown'; world=''; player=''; startedAt=0; pid=0 }
    [ordered]@{ id='contract-false-1'; port=$fakePort; project='contract-fake'; side='unknown'; world=''; player=''; startedAt=0; pid=0 }
)
$reg = @{ instances = $instances }
[IO.File]::WriteAllText((Join-Path $ContractHome 'instances.json'), ($reg | ConvertTo-Json -Depth 10), (New-Object Text.UTF8Encoding($false)))
$env:MCADB_HOME = $ContractHome

$script:Checks = 0
$script:Bad = @()

function Assert-Check([bool]$Cond, [string]$What) {
    $script:Checks++
    if ($Cond) { Write-Host ('   ok   ' + $What) }
    else { Write-Host ('   FAIL ' + $What); $script:Bad += $What }
}

function New-Result($Args2, $Ec, $Raw) {
    $lines = @($Raw -split "\r?\n", -1) | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }
    $json = $null
    try { $json = $lines | ConvertFrom-Json } catch { $json = $null }
    return [pscustomobject]@{ Args=$Args2; Ec=$Ec; Out=$lines; Json=$json }
}

function Run-Mcadb([string[]]$ClArgs) {
    $cmd = $McadbCmd + ' ' + ($ClArgs -join ' ')
    $outFile = Join-Path $ContractHome ('out-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $job = Start-Job -ScriptBlock {
        param($c, $f)
        cmd /c ($c + ' > "' + $f + '" 2>nul')
        "EC=$LASTEXITCODE"
    } -ArgumentList $cmd, $outFile
    Wait-Job $job | Out-Null
    $ecStr = Receive-Job $job -ErrorAction SilentlyContinue | Select-Object -Last 1
    Remove-Job $job -Force -ErrorAction SilentlyContinue
    $ec = -1
    if ($ecStr -match '(\d+)') { $ec = [int]$Matches[1] }
    $raw = if (Test-Path -LiteralPath $outFile) { [IO.File]::ReadAllText($outFile, [Text.Encoding]::UTF8) } else { '' }
    Remove-Item -LiteralPath $outFile -Force -ErrorAction SilentlyContinue
    return New-Result $ClArgs $ec $raw
}

# 带假服务端的跑法：被测子命令放后台 job，主线程一边轮询一边应答 HTTP。
function Run-McadbServed([string[]]$ClArgs) {
    $cmd = $McadbCmd + ' ' + ($ClArgs -join ' ')
    $outFile = Join-Path $ContractHome ('out-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $job = Start-Job -ScriptBlock {
        param($c, $f)
        cmd /c ($c + ' > "' + $f + '" 2>nul')
        "EC=$LASTEXITCODE"
    } -ArgumentList $cmd, $outFile
    if ($null -eq $script:Pending) { $script:Pending = $listener.GetContextAsync() }
    $deadline = (Get-Date).AddSeconds(30)
    while (-not $job.IsCompleted -and (Get-Date) -lt $deadline) {
        if ($script:Pending.Wait(200)) {
            Serve-Once $script:Pending.Result
            $script:Pending = $listener.GetContextAsync()
        }
    }
    if ($script:Pending.IsCompleted) {
        try { Serve-Once $script:Pending.Result } catch { }
        $script:Pending = $listener.GetContextAsync()
    }
    Wait-Job $job | Out-Null
    $ecStr = Receive-Job $job -ErrorAction SilentlyContinue | Select-Object -Last 1
    Remove-Job $job -Force -ErrorAction SilentlyContinue
    $ec = -1
    if ($ecStr -match '(\d+)') { $ec = [int]$Matches[1] }
    $raw = if (Test-Path -LiteralPath $outFile) { [IO.File]::ReadAllText($outFile, [Text.Encoding]::UTF8) } else { '' }
    Remove-Item -LiteralPath $outFile -Force -ErrorAction SilentlyContinue
    return New-Result $ClArgs $ec $raw
}
function Assert-Envelope($r, [string]$What) {
    Assert-Check ($null -ne $r.Json) ($What + ': stdout 是单个 JSON 对象')
    if ($null -eq $r.Json) { return }
    $hasOk = $null -ne $r.Json.PSObject.Properties['ok']
    Assert-Check ($hasOk -and ($r.Json.ok -is [bool])) ($What + ': 含布尔 ok 字段')
    if ($r.Json.ok -eq $false) {
        $hint = ''
        if ($null -ne $r.Json.error -and $null -ne $r.Json.error.PSObject.Properties['hint']) {
            $hint = [string]$r.Json.error.hint
        }
        Assert-Check (-not [string]::IsNullOrWhiteSpace($hint)) ($What + ': ok=false 时 error.hint 非空')
    }
}

Write-Host '== 契约 1/2/3: JSON 信封 / 退出码 / error.hint'
$r = Run-Mcadb @('devices','--json')
Assert-Envelope $r 'devices'
Assert-Check ($r.Ec -eq 0 -and $r.Json.ok -eq $true) 'devices --json 退出码 0 且 ok=true'
Assert-Check ($null -ne $r.Json.data.PSObject.Properties['instances']) 'devices --json data 含 instances'
$first = @($r.Json.data.instances)[0]
foreach ($f in @('id','port','side','world','player','startedAt')) {
    Assert-Check ($null -ne $first.PSObject.Properties[$f]) ('devices --json instances[0] 保留字段 ' + $f)
}

$r = Run-Mcadb @('status','--json','-s','contract-dead-1','--wait-for-device','1')
Assert-Envelope $r 'status(死端口)'
Assert-Check ($r.Ec -eq 2) 'status(死端口) 退出码 2'
Assert-Check ($r.Json.ok -eq $false) 'status(死端口) ok=false'

$r = Run-Mcadb @('status','--json','-s','nosuch')
Assert-Envelope $r 'status -s nosuch'
Assert-Check ($r.Ec -eq 1) 'status -s nosuch 退出码 1'
Assert-Check ($r.Json.ok -eq $false) 'status -s nosuch ok=false'

$r = Run-Mcadb @('status','--json','-s','contract-dead-1','--wait-for-device','abc')
Assert-Envelope $r 'status --wait-for-device abc'
Assert-Check ($r.Ec -eq 1) 'status --wait-for-device abc 退出码 1'

Write-Host '== 契约 1/2: 服务端 ok:false -> 退出码 3 + 信封'
$r = Run-McadbServed @('status','--json','-s','contract-false-1')
Assert-Envelope $r 'status(ok:false)'
Assert-Check ($r.Ec -eq 3) 'status(ok:false) 退出码 3'
Assert-Check ($r.Json.ok -eq $false) 'status(ok:false) ok=false'
$err = $r.Json.error
Assert-Check ($null -ne $err -and $null -ne $err.PSObject.Properties['code'] -and $err.code -eq 'FAKE') 'status(ok:false) 透传服务端 error.code'
Assert-Check ($null -ne $err -and $null -ne $err.PSObject.Properties['message'] -and $err.message -eq 'fake server refused') 'status(ok:false) 透传服务端 error.message'
Assert-Check ($null -ne $err -and $null -ne $err.PSObject.Properties['hint'] -and -not [string]::IsNullOrWhiteSpace([string]$err.hint)) 'status(ok:false) 透传服务端 error.hint'

Write-Host '== 契约 1/2/3: 新动词打到假服务端时的错误信封透传'
$r = Run-McadbServed @('shell','echo hi','--json','-s','contract-false-1')
Assert-Envelope $r 'shell(ok:false)'
Assert-Check ($r.Ec -eq 3) 'shell(ok:false) 退出码 3'
Assert-Check ($r.Json.error.code -eq 'FAKE') 'shell(ok:false) error.code=FAKE'
$r = Run-McadbServed @('input','tap','1','2','--json','-s','contract-false-1')
Assert-Envelope $r 'input tap(ok:false)'
Assert-Check ($r.Ec -eq 3 -and $r.Json.error.code -eq 'FAKE') 'input tap(ok:false) 退出码 3 且 code=FAKE'
$r = Run-McadbServed @('input','tap','abc','2','--json','-s','contract-false-1')
Assert-Envelope $r 'input tap(坏坐标)'
Assert-Check ($r.Ec -eq 1 -and $r.Json.error.code -eq 'BAD_ARG') 'input tap 坏坐标 退出码 1 且 code=BAD_ARG'
$r = Run-McadbServed @('logcat','--lines','50','--json','-s','contract-false-1')
Assert-Envelope $r 'logcat(ok:false)'
Assert-Check ($r.Ec -eq 3 -and $r.Json.error.code -eq 'FAKE') 'logcat(ok:false) 退出码 3 且 code=FAKE'
$r = Run-McadbServed @('screenrecord','--fps','2','--seconds','1','--json','-s','contract-false-1')
Assert-Envelope $r 'screenrecord(ok:false)'
Assert-Check ($r.Ec -eq 3 -and $r.Json.error.code -eq 'FAKE') 'screenrecord(ok:false) 退出码 3 且 code=FAKE'
$pushFile = Join-Path $ContractHome 'push-fixture.bin'
[IO.File]::WriteAllBytes($pushFile, [byte[]](1..32))
$r = Run-McadbServed @('push',$pushFile,'data/fixture.bin','--json','-s','contract-false-1')
Assert-Envelope $r 'push(ok:false)'
Assert-Check ($r.Ec -eq 3 -and $r.Json.error.code -eq 'FAKE') 'push(ok:false) 退出码 3 且 code=FAKE'
$pullOut = Join-Path $ContractHome 'pulled.bin'
$r = Run-McadbServed @('pull','data/fixture.bin','-o',$pullOut,'--json','-s','contract-false-1')
Assert-Envelope $r 'pull(ok:false)'
Assert-Check ($r.Ec -eq 3 -and $r.Json.error.code -eq 'FAKE') 'pull(ok:false) 退出码 3 且 code=FAKE'
$r = Run-Mcadb @('forward','--list','--json')
Assert-Envelope $r 'forward --list'
Assert-Check ($r.Ec -eq 0 -and $r.Json.ok -eq $true) 'forward --list 退出码 0 且 ok=true'
Assert-Check (@($r.Json.data.forwards).Count -ge 1) 'forward --list 至少列出一条'

Write-Host '== 契约 4: version --json'
$r = Run-McadbServed @('version','--json','-s','contract-false-1')
Assert-Envelope $r 'version'
Assert-Check ($r.Ec -eq 0 -and $r.Json.ok -eq $true) 'version --json 退出码 0 且 ok=true'
foreach ($k in @('cli','mod','api')) {
    Assert-Check ($null -ne $r.Json.data.PSObject.Properties[$k]) ('version --json 含字段 ' + $k)
}
Assert-Check ($r.Json.data.mod -eq '1.0.0') 'version --json 从实例 /api/health 读到 mod=1.0.0'
$r = Run-Mcadb @('version','--json','-s','contract-dead-1')
Assert-Envelope $r 'version(无版本端点)'
Assert-Check ($r.Ec -eq 0 -and $null -eq $r.Json.data.mod) 'version(无版本端点) mod=null 且仍退出码 0'

Write-Host '== 契约 5: help --json'
$r = Run-Mcadb @('help','--json')
Assert-Envelope $r 'help'
Assert-Check ($r.Ec -eq 0 -and $r.Json.ok -eq $true) 'help --json 退出码 0 且 ok=true'
$commands = @($r.Json.data.commands)
$names = @($commands | ForEach-Object { $_.name })
Assert-Check ($names.Count -ge 8) ('help --json 列出子命令（' + $names.Count + ' 条）')
# 子命令名单的唯一真相源是 schema.ps1：这里 dot-source 它拿到应有的名单，
# 再核对 CLI 实际吐出来的就是这一份 —— 不再手抄一份名单（手抄必漂移）。
$schemaFile = Join-Path $PSScriptRoot 'schema.ps1'
$schemaNames = @()
if (Test-Path -LiteralPath $schemaFile) {
    . $schemaFile
    $schemaNames = @(Get-CommandNames | Sort-Object)
}
Assert-Check ($schemaNames.Count -ge 8) ('schema.ps1 声明了子命令（' + $schemaNames.Count + ' 条）')
foreach ($n in $schemaNames) {
    Assert-Check ($names -contains $n) ('help --json 列出 schema 里的 ' + $n)
}
Assert-Check ((@($names | Sort-Object) -join ',') -eq ($schemaNames -join ',')) 'help --json 的子命令集合与 schema 完全一致（不多不少）'
foreach ($c in $commands) {
    $okShape = ($null -ne $c.PSObject.Properties['summary']) -and ($null -ne $c.PSObject.Properties['usage']) -and ($null -ne $c.PSObject.Properties['params']) -and ($null -ne $c.PSObject.Properties['data']) -and ($null -ne $c.PSObject.Properties['exits'])
    Assert-Check $okShape ('help --json ' + $c.name + ' 带 summary/usage/params/data/exits')
}
$global = @($r.Json.data.global)
Assert-Check ($global.Count -ge 6) ('help --json global 选项（' + $global.Count + ' 条）')
foreach ($g in $global) {
    $okShape = ($null -ne $g.PSObject.Properties['name']) -and ($null -ne $g.PSObject.Properties['desc'])
    Assert-Check $okShape ('help --json global ' + $g.name + ' 带 name/desc')
}

Write-Host '== 契约 6: 每个子命令 --json 都出信封'
foreach ($name in $names) {
    $clargs = @($name, '--json')
    if ($name -eq 'launch' -or $name -eq 'stop') { $clargs += '--project','.tmp-contract-no-such' }
    $rc = Run-Mcadb $clargs
    Assert-Envelope $rc $name
}

Write-Host '== 人类模式输出不变'
$r = Run-Mcadb @('help')
Assert-Check ($r.Ec -eq 0) 'help 人类模式退出码 0'
Assert-Check ($null -eq $r.Json -and (-not [string]::IsNullOrWhiteSpace(($r.Out -join ' ')))) 'help 人类模式 stdout 是纯文本（非 JSON）'
$r = Run-Mcadb @('devices')
Assert-Check ($r.Ec -eq 0) 'devices 人类模式退出码 0'
Assert-Check ($null -eq $r.Json) 'devices 人类模式 stdout 不是 JSON'

Write-Host ''
$listener.Stop()
$listener.Close()
[Threading.Thread]::Sleep(300)
if ($script:Bad.Count -eq 0) {
    Write-Host ('CLI CONTRACT OK: ' + $script:Checks + ' checks')
    Remove-Item -LiteralPath $ContractHome -Recurse -Force -ErrorAction SilentlyContinue
    exit 0
}
Write-Host ('CLI CONTRACT FAILED: ' + $script:Bad.Count + ' of ' + $script:Checks + ' checks')
$script:Bad | ForEach-Object { Write-Host ('  - ' + $_) }
Remove-Item -LiteralPath $ContractHome -Recurse -Force -ErrorAction SilentlyContinue
exit 1
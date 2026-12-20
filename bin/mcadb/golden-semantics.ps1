# =====================================================================
#  golden-semantics.ps1 - mcadb P0 动词的语义黄金表断言（不需要真客户端）
# =====================================================================
#  用法:   powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb/golden-semantics.ps1
#  退出 0 = 全部通过；1 = 有断言失败（打印 expect vs actual）。
#
#  数据：bin/mcadb/golden/adb-semantics.json（唯一真相源）。每个 P0 动词记它的
#        adb 对应语义、我们的形态、成功退出码、错误场景 -> (退出码, error.code)、
#        是否支持 --json，外加 install/uninstall/reboot/emulator 的 NOT_SUPPORTED 契约。
#  做法：照 contract-selftest.ps1 —— 假 HTTP 端点 + 假实例注册表，用真入口
#        （bin/mcadb.cmd，和 README 里写的用法一致）逐个动词跑 --json。
#        不起任何 JVM（CI 硬规矩：本仓库不许在 runner/本机起 JVM 跑 gradle）。
#  红：信封形状 / 退出码 / error.code / hint / 不支持动词，任何一条和表不符就 exit 1。
# =====================================================================

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

# 探针护栏：selftest.ps1 在子进程里 dot-source 本文件，验证「模块/测试脚本里没有顶层
# 可执行代码」。这个环境变量只在探针里设置，用来抑制主流程（正式运行不会设置）。
if ($env:MCADB_GOLDEN_PROBE -eq '1') { exit 0 }

$script:Here     = $PSScriptRoot
$script:BinDir   = Split-Path -Parent $PSScriptRoot
$script:Entry    = Join-Path $script:BinDir 'mcadb.cmd'
$script:TablePath = Join-Path (Join-Path $script:Here 'golden') 'adb-semantics.json'
$script:FakePort  = 59990
$script:DeadPort  = 59991
$script:ServeMode = 'ok'

$script:Checks = 0
$script:Bad    = @()

function Assert-Golden([bool]$Cond, [string]$What) {
    $script:Checks++
    if ($Cond) { Write-Host ('   ok   ' + $What) }
    else {
        Write-Host ('   FAIL ' + $What)
        $script:Bad += $What
    }
}

# ---- 0) 黄金表自洽 ----------------------------------------------------

if (-not [IO.File]::Exists($script:TablePath)) {
    Write-Host ('GOLDEN FAILED: 找不到黄金表 ' + $script:TablePath)
    exit 1
}
$table = $null
try { $table = ([IO.File]::ReadAllText($script:TablePath, [Text.Encoding]::UTF8) | ConvertFrom-Json) }
catch {
    Write-Host ('GOLDEN FAILED: 黄金表不是合法 JSON: ' + $_.Exception.Message)
    exit 1
}

Write-Host '== 0. 黄金表自洽（P0 动词一个都不能漏）'
$verbs = @($table.verbs)
$unsupported = @($table.unsupported)
Assert-Golden ($verbs.Count -ge 10) ('黄金表至少 10 个动词（实际 ' + $verbs.Count + '）')
Assert-Golden ($unsupported.Count -ge 4) ('黄金表至少 4 个不支持动词（实际 ' + $unsupported.Count + '）')
Assert-Golden ($null -ne $table.exitCodes) '黄金表带退出码语义表'

$p0 = @('devices','shell','exec-out','push','pull','logcat','screencap','screenrecord','forward','input','install','version','help','stop','launch')
$known = @()
foreach ($v in $verbs) { $known += [string]$v.verb }
foreach ($u in $unsupported) { $known += [string]$u.verb }
foreach ($name in $p0) {
    Assert-Golden ($known -contains $name) ('P0 动词 ' + $name + ' 在黄金表里')
}
foreach ($v in $verbs) {
    $shape = ($null -ne $v.adb) -and ($null -ne $v.mcadb) -and ($null -ne $v.equivalence) -and ($null -ne $v.cli) -and ($null -ne $v.json)
    Assert-Golden $shape ('动词 ' + $v.verb + ' 记了 adb/mcadb/cli/equivalence/json 五项')
}

# ---- 假实例 + 假端点 ---------------------------------------------------

$script:TestHome = Join-Path ([IO.Path]::GetTempPath()) ('mcadb-golden-' + $PID)
if (Test-Path -LiteralPath $script:TestHome) { Remove-Item -LiteralPath $script:TestHome -Recurse -Force }
[IO.Directory]::CreateDirectory($script:TestHome) | Out-Null

$instances = @(
    [ordered]@{ id='golden-ok-1';     port=$script:FakePort; project='golden-fake'; side='client'; world='fake-world'; player='Fake'; startedAt=0; pid=0 }
    [ordered]@{ id='golden-refuse-1'; port=$script:FakePort; project='golden-fake'; side='client'; world='fake-world'; player='Fake'; startedAt=0; pid=0 }
    [ordered]@{ id='golden-dead-1';   port=$script:DeadPort; project='golden-fake'; side='client'; world='';           player='';     startedAt=0; pid=0 }
)
$reg = @{ instances = $instances }
[IO.File]::WriteAllText((Join-Path $script:TestHome 'instances.json'), ($reg | ConvertTo-Json -Depth 10), (New-Object Text.UTF8Encoding($false)))
$env:MCADB_HOME = $script:TestHome

# push/pull 的本地夹具：首字节刻意不是 '{'，否则 pull 会把二进制当服务端信封解析。
$script:PushFixture = Join-Path $script:TestHome 'push-fixture.bin'
[IO.File]::WriteAllBytes($script:PushFixture, [byte[]](1..32))
[IO.Directory]::CreateDirectory((Join-Path $script:TestHome 'pull-out')) | Out-Null

# stop 成功路径要一条「PID 已死」的启动记录：只清记录、不动任何进程。
$script:StopProject = Join-Path $script:TestHome 'stop-project'
[IO.Directory]::CreateDirectory((Join-Path $script:StopProject 'run')) | Out-Null
$staleRecord = @{ project = $script:StopProject; port = 25599; serial = 'golden-gone'; pid = 0; startedAt = 0 }
[IO.File]::WriteAllText((Join-Path (Join-Path $script:StopProject 'run') '.mcadb-launch.json'), ($staleRecord | ConvertTo-Json -Depth 5), (New-Object Text.UTF8Encoding($false)))

# 「没启动过」用一条只有空目录、没有 run/.mcadb-launch.json 的项目：
# stop 会因为找不到启动记录报 NO_LAUNCH_RECORD（目录不存在是 BAD_ARG，要分开测）。
$script:StopEmpty = Join-Path $script:TestHome 'stop-empty'
[IO.Directory]::CreateDirectory($script:StopEmpty) | Out-Null

$script:Listener = [System.Net.HttpListener]::new()
$script:Listener.Prefixes.Add('http://127.0.0.1:' + $script:FakePort + '/')
$script:Listener.Start()
$script:Pending = $script:Listener.GetContextAsync()

$script:RefuseBody = '{"ok":false,"error":{"code":"FAKE","message":"fake server refused","hint":"测试用提示"}}'
$script:PngBytes = [byte[]](0x89,0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A,0x00,0x00,0x00,0x0D,0x49,0x48,0x44,0x52,0x00,0x00,0x00,0x01,0x00,0x00,0x00,0x01,0x08,0x06,0x00,0x00,0x00,0x1F,0x15,0xC4,0x89)
$script:PullBytes = [byte[]](1..32)

function Get-FakeResponse([string]$Path) {
    if ($Path -eq '/api/health') {
        return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"version":"1.0.0","port":' + $script:FakePort + '}')
    }
    if ($script:ServeMode -eq 'refuse') {
        return [Text.Encoding]::UTF8.GetBytes($script:RefuseBody)
    }
    switch ($Path) {
        '/api/state'          { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"world":"fake-world","player":"Fake"}') }
        '/api/functions'      { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"count":1,"functions":[{"name":"mc.noop"}]}') }
        '/api/call'           { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"result":{"echo":true}}') }
        '/api/clientcommand'  { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"result":"fake-command-ok"}') }
        '/api/screen/ui'      { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"ui":{"screen":"fake"}}') }
        '/api/control'        { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"control":"ai"}') }
        '/api/input/tap'      { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"action":"tap"}') }
        '/api/input/swipe'    { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"action":"swipe"}') }
        '/api/input/key'      { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"action":"key"}') }
        '/api/input/text'     { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"action":"text"}') }
        '/api/fs/push'        { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"path":"data/fixture.bin","bytes":32}') }
        '/api/logcat'         { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"lines":"line-a`nline-b"}') }
        '/api/screen/record'  { return [Text.Encoding]::UTF8.GetBytes('{"ok":true,"dir":"rec","relative":"rec","frames":2,"fps":2,"seconds":1,"durationMs":1000,"manifest":{}}') }
    }
    if ($Path -eq '/api/screen/shot') { return $script:PngBytes }
    if ($Path -eq '/api/fs/pull') { return $script:PullBytes }
    return [Text.Encoding]::UTF8.GetBytes($script:RefuseBody)
}

function Serve-Once($Ctx) {
    try {
        # 把请求体读干净：push 这类带文件体的 POST，不排空会让 curl 撞到断开的管道。
        if ($Ctx.Request.HasEntityBody) {
            $drain = New-Object IO.StreamReader($Ctx.Request.InputStream, [Text.Encoding]::UTF8)
            $null = $drain.ReadToEnd()
            $drain.Close()
        }
        $path = $Ctx.Request.Url.AbsolutePath
        $bytes = Get-FakeResponse $path
        $Ctx.Response.ContentType = 'application/json'
        if ($path -eq '/api/screen/shot' -and $script:ServeMode -eq 'ok') { $Ctx.Response.ContentType = 'image/png' }
        $Ctx.Response.ContentLength64 = $bytes.Length
        $Ctx.Response.OutputStream.Write($bytes, 0, $bytes.Length)
        $Ctx.Response.OutputStream.Close()
    } finally {
        $Ctx.Response.Close()
    }
}

# ---- 跑一条 CLI 命令 ----------------------------------------------------

function Format-CmdArg([string]$a) {
    if ([string]::IsNullOrEmpty($a)) { return '""' }
    if (($a.IndexOf(' ') -ge 0) -or ($a.IndexOf([char]9) -ge 0) -or ($a.IndexOf('"') -ge 0)) { return ('"' + $a + '"') }
    return $a
}

function Join-CmdLine([string[]]$Argv) {
    $parts = @()
    foreach ($a in $Argv) { $parts += (Format-CmdArg ([string]$a)) }
    return ($parts -join ' ')
}

function Expand-Template([string]$s) {
    if ([string]::IsNullOrEmpty($s)) { return $s }
    return $s.Replace('{home}', $script:TestHome)
}

function Expand-Argv([string[]]$Argv) {
    $out = @()
    foreach ($a in $Argv) { $out += (Expand-Template ([string]$a)) }
    return $out
}

function New-Result([string[]]$Argv, [int]$Ec, [string]$OutPath, [string]$ErrPath) {
    $raw = ''
    if ([IO.File]::Exists($OutPath)) { $raw = [Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes($OutPath)) }
    $errText = ''
    if ([IO.File]::Exists($ErrPath)) { $errText = [Text.Encoding]::UTF8.GetString([IO.File]::ReadAllBytes($ErrPath)) }
    $lines = @()
    foreach ($ln in ($raw -split "`r?`n")) {
        if (-not [string]::IsNullOrWhiteSpace($ln)) { $lines += $ln }
    }
    $json = $null
    if ($lines.Count -ge 1) {
        try { $json = ($lines[0] | ConvertFrom-Json) } catch { $json = $null }
    }
    return [pscustomobject]@{ Argv = $Argv; Ec = $Ec; Lines = $lines; Json = $json; Err = $errText }
}

# 被测命令放后台 job，用 $LASTEXITCODE 拿退出码（cmd /c 里 $LASTEXITCODE 才可靠；
# Start-Process 的 Process.ExitCode 在这个组合下读出来是空，别踩这个坑）。
function Run-Cmd([string]$CmdLine, [string]$OutPath, [string]$ErrPath) {
    $job = Start-Job -ScriptBlock {
        param($c, $o, $e)
        cmd /c ($c + ' > "' + $o + '" 2> "' + $e + '"')
        'EC=' + $LASTEXITCODE
    } -ArgumentList $CmdLine, $OutPath, $ErrPath
    Wait-Job $job | Out-Null
    $ecStr = Receive-Job $job -ErrorAction SilentlyContinue | Select-Object -Last 1
    Remove-Job $job -Force -ErrorAction SilentlyContinue
    $ec = -1
    if ($ecStr -match '[0-9]+') { $ec = [int]$Matches[0] }
    return $ec
}

function Invoke-McadbSync([string[]]$Argv) {
    $argv = Expand-Argv $Argv
    $outPath = Join-Path $script:TestHome ('out-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $errPath = Join-Path $script:TestHome ('err-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $cmd = $script:Entry + ' ' + (Join-CmdLine $argv)
    $ec = Run-Cmd $cmd $outPath $errPath
    return (New-Result $argv $ec $outPath $errPath)
}

# 带假服务端的跑法：被测子命令放后台 job，主线程一边轮询一边应答 HTTP，两边并发不死锁。
function Invoke-McadbServed([string[]]$Argv) {
    $argv = Expand-Argv $Argv
    $outPath = Join-Path $script:TestHome ('out-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $errPath = Join-Path $script:TestHome ('err-' + [Guid]::NewGuid().ToString('N') + '.txt')
    $cmd = $script:Entry + ' ' + (Join-CmdLine $argv)
    $job = Start-Job -ScriptBlock {
        param($c, $o, $e)
        cmd /c ($c + ' > "' + $o + '" 2> "' + $e + '"')
        'EC=' + $LASTEXITCODE
    } -ArgumentList $cmd, $outPath, $errPath
    $deadline = (Get-Date).AddSeconds(90)
    while (-not $job.IsCompleted -and (Get-Date) -lt $deadline) {
        if ($script:Pending.Wait(100)) {
            Serve-Once $script:Pending.Result
            $script:Pending = $script:Listener.GetContextAsync()
        }
    }
    if ($script:Pending.IsCompleted) {
        try { Serve-Once $script:Pending.Result } catch { }
        $script:Pending = $script:Listener.GetContextAsync()
    }
    Wait-Job $job | Out-Null
    $ecStr = Receive-Job $job -ErrorAction SilentlyContinue | Select-Object -Last 1
    Remove-Job $job -Force -ErrorAction SilentlyContinue
    $ec = -1
    if ($ecStr -match '[0-9]+') { $ec = [int]$Matches[0] }
    return (New-Result $argv $ec $outPath $errPath)
}

function Get-TargetSerial([string]$Target) {
    if ($Target -eq 'ok') { return 'golden-ok-1' }
    if ($Target -eq 'refuse') { return 'golden-refuse-1' }
    if ($Target -eq 'dead') { return 'golden-dead-1' }
    # pinned：要有实例可解析（否则多实例会先报 AMBIGUOUS_INSTANCE），但用例根本不连服务端。
    if ($Target -eq 'pinned') { return 'golden-ok-1' }
    return ''
}

# 目标决定 -s 指向哪条假实例、要不要假端点；--json 放最前面，
# 这样像 launch --timeout 这种「缺参数」用例不会被多塞一个旗标搅乱。
function Invoke-GoldenCase([string[]]$CaseArgv, [string]$Target) {
    $serial = Get-TargetSerial $Target
    $argv = @()
    if ($serial) { $argv += @('-s', $serial) }
    $argv += @('--json')
    foreach ($a in (Expand-Argv $CaseArgv)) { $argv += $a }
    if ($Target -eq 'ok' -or $Target -eq 'refuse') {
        $script:ServeMode = $Target
        return (Invoke-McadbServed $argv)
    }
    return (Invoke-McadbSync $argv)
}

function Assert-Envelope($r, [string]$What) {
    Assert-Golden ($r.Lines.Count -eq 1) ($What + ': stdout 只有一个 JSON 对象（实际 ' + $r.Lines.Count + ' 行）')
    Assert-Golden ($null -ne $r.Json) ($What + ': 那一行是合法 JSON')
    if ($null -eq $r.Json) { return }
    $hasOk = ($null -ne $r.Json.PSObject.Properties['ok']) -and ($r.Json.ok -is [bool])
    Assert-Golden $hasOk ($What + ': 含布尔 ok 字段')
}

function Assert-DataKeys($r, [string[]]$Keys, [string]$What) {
    foreach ($k in $Keys) {
        $hit = $false
        if ($null -ne $r.Json -and $null -ne $r.Json.PSObject.Properties['data']) {
            $data = $r.Json.data
            if ($null -ne $data -and $null -ne $data.PSObject.Properties[$k]) { $hit = $true }
        }
        Assert-Golden $hit ($What + ': data 含字段 ' + $k)
    }
}

function Assert-DataEquals($r, $Expect, [string]$What) {
    if ($null -eq $Expect) { return }
    foreach ($p in $Expect.PSObject.Properties) {
        $actual = $null
        $found = $false
        if ($null -ne $r.Json -and $null -ne $r.Json.PSObject.Properties['data']) {
            $data = $r.Json.data
            if ($null -ne $data -and $null -ne $data.PSObject.Properties[$p.Name]) {
                $actual = $data.($p.Name)
                $found = $true
            }
        }
        $want = $p.Value
        if ($null -eq $want) {
            Assert-Golden ($found -and ($null -eq $actual)) ($What + ': data.' + $p.Name + ' = null')
            continue
        }
        Assert-Golden ([string]$actual -eq [string]$want) ($What + ': data.' + $p.Name + ' = ' + [string]$want + '（实际 ' + [string]$actual + '）')
    }
}

# ---- 1) 逐动词：成功路径 ----------------------------------------------

Write-Host '== 1. 每个 P0 动词 --json 出单信封（成功路径）'
foreach ($v in $verbs) {
    $name = [string]$v.verb
    $ok = $v.success
    Write-Host ('   --- ' + $name)
    if (-not [bool]$ok.runnable) {
        Assert-Golden ($null -ne $ok.skip -and -not [string]::IsNullOrWhiteSpace([string]$ok.skip)) ($name + ': 不在 CI 跑的用例写清 skip 理由')
        Assert-Golden ([int]$ok.exit -eq 0) ($name + ': 表里成功退出码是 0')
        Assert-Golden (@($ok.dataKeys).Count -ge 1) ($name + ': 表里记了成功 data 字段')
        continue
    }
    $r = Invoke-GoldenCase @($ok.argv) ([string]$ok.target)
    $what = $name + ' --json'
    Assert-Envelope $r $what
    Assert-Golden ($r.Ec -eq [int]$ok.exit) ($what + ': 退出码 ' + $ok.exit + '（实际 ' + $r.Ec + '）')
    if ($null -ne $r.Json) { Assert-Golden ($r.Json.ok -eq $true) ($what + ': ok=true') }
    Assert-DataKeys $r @($ok.dataKeys) $what
    Assert-DataEquals $r $ok.dataIs $what
}

# ---- 2) 逐动词：错误场景 ------------------------------------------------

Write-Host '== 2. 每个错误场景的退出码 / error.code / hint'
foreach ($v in $verbs) {
    $name = [string]$v.verb
    foreach ($case in @($v.errors)) {
        $argv = @($case.argv)
        $r = Invoke-GoldenCase $argv ([string]$case.target)
        $what = $name + ' [' + $case.why + ']'
        Assert-Envelope $r $what
        Assert-Golden ($r.Ec -eq [int]$case.exit) ($what + ': 退出码 ' + $case.exit + '（实际 ' + $r.Ec + '）')
        if ($null -eq $r.Json) { continue }
        if ([int]$case.exit -eq 0) {
            # 有的「看着像错误」的场景其实是成功路径（version 连不上实例端口也照常出信封），
            # 这类只要求 ok=true 并带 data，不查 code/hint。
            Assert-Golden ($r.Json.ok -eq $true) ($what + ': ok=true')
            Assert-DataKeys $r @($case.dataKeys) $what
            Assert-DataEquals $r $case.dataIs $what
            continue
        }
        Assert-Golden ($r.Json.ok -eq $false) ($what + ': ok=false')
        $code = ''
        if ($null -ne $r.Json.error -and $null -ne $r.Json.error.PSObject.Properties['code']) { $code = [string]$r.Json.error.code }
        Assert-Golden ($code -eq [string]$case.code) ($what + ': error.code=' + $case.code + '（实际 ' + $code + '）')
        $hint = ''
        if ($null -ne $r.Json.error -and $null -ne $r.Json.error.PSObject.Properties['hint']) { $hint = [string]$r.Json.error.hint }
        Assert-Golden (-not [string]::IsNullOrWhiteSpace($hint)) ($what + ': error.hint 非空')
        Assert-Golden ($null -eq $r.Json.data) ($what + ': ok=false 时 data=null')
    }
}

# ---- 3) 不支持的 adb 动词 -----------------------------------------------

Write-Host '== 3. install/uninstall/reboot/emulator -> NOT_SUPPORTED + 替代做法'
foreach ($u in $unsupported) {
    $argv = @('--json')
    foreach ($a in @($u.argv)) { $argv += (Expand-Template ([string]$a)) }
    $r = Invoke-McadbSync $argv
    $what = 'mcadb ' + $u.verb
    Assert-Envelope $r $what
    Assert-Golden ($r.Ec -eq [int]$u.exit) ($what + ': 退出码 ' + $u.exit + '（实际 ' + $r.Ec + '）')
    if ($null -eq $r.Json) { continue }
    Assert-Golden ($r.Json.ok -eq $false) ($what + ': ok=false')
    $code = ''
    if ($null -ne $r.Json.error -and $null -ne $r.Json.error.PSObject.Properties['code']) { $code = [string]$r.Json.error.code }
    Assert-Golden ($code -eq [string]$u.code) ($what + ': error.code=' + $u.code + '（实际 ' + $code + '）')
    $hint = ''
    if ($null -ne $r.Json.error -and $null -ne $r.Json.error.PSObject.Properties['hint']) { $hint = [string]$r.Json.error.hint }
    Assert-Golden (-not [string]::IsNullOrWhiteSpace($hint)) ($what + ': error.hint 非空')
    Assert-Golden ($hint.IndexOf([string]$u.hintMustContain) -ge 0) ($what + ': hint 指向替代做法（含 ' + $u.hintMustContain + '）')
    Assert-Golden ($null -eq $r.Json.data) ($what + ': ok=false 时 data=null')
}

# ---- 4) 黄金表 <-> help --json -----------------------------------------

Write-Host '== 4. 黄金表与 help --json 对得上（不新增/遗漏子命令）'
$helpRun = Invoke-McadbSync @('help', '--json')
Assert-Envelope $helpRun 'help --json'
$commandNames = @()
if ($null -ne $helpRun.Json -and $null -ne $helpRun.Json.data) {
    foreach ($c in @($helpRun.Json.data.commands)) { $commandNames += [string]$c.name }
}
Assert-Golden ($commandNames.Count -ge 10) ('help --json 列出子命令（' + $commandNames.Count + ' 条）')
foreach ($v in $verbs) {
    Assert-Golden ($commandNames -contains [string]$v.cli) ('黄金表动词 ' + $v.verb + ' 的 CLI 入口 ' + $v.cli + ' 在 help --json 里')
}
foreach ($u in $unsupported) {
    Assert-Golden (-not ($commandNames -contains [string]$u.verb)) ('不支持的动词 ' + $u.verb + ' 没有出现在 help --json 里')
}

# ---- 收尾 ---------------------------------------------------------------

try { $script:Listener.Stop(); $script:Listener.Close() } catch { }
[Threading.Thread]::Sleep(200)
Write-Host ''
if ($script:Bad.Count -eq 0) {
    Write-Host ('GOLDEN OK: ' + $script:Checks + ' checks')
    Remove-Item -LiteralPath $script:TestHome -Recurse -Force -ErrorAction SilentlyContinue
    exit 0
}
Write-Host ('GOLDEN FAILED: ' + $script:Bad.Count + ' of ' + $script:Checks + ' checks')
foreach ($b in $script:Bad) { Write-Host ('  - ' + $b) }
Remove-Item -LiteralPath $script:TestHome -Recurse -Force -ErrorAction SilentlyContinue
exit 1
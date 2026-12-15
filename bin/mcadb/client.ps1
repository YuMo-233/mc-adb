# =====================================================================
#  client.ps1 - 客户端起停（launch / stop 真实 PID）
# =====================================================================
#  为什么要这么写：
#   - ./gradlew runClient -Dxxx 只进 Gradle 自己的 JVM，进不了 Minecraft 客户端 JVM；
#     唯一不依赖 Gradle 的传参方式就是改 run/config/mcadb-common.toml 的 [http] port。
#   - launch 的顺序：对齐 jar -> 写端口 -> 起客户端 -> 等 /api/health 就绪 -> 写启动记录。
#   - stop 只按启动记录里的精确 PID 杀，且复核命令行含 net.minecraft.client.main.Main；
#     不做任何命令行模糊匹配批量杀进程。
# =====================================================================

# ---- 进程 / HTTP 小工具 -----------------------------------------------

function Test-ProcessAlive([int]$ProcId) {
    if ($ProcId -le 0) { return $false }
    try { $null = Get-Process -Id $ProcId -ErrorAction Stop; return $true } catch { return $false }
}

function Get-ProcessCommandLine([int]$ProcId) {
    try {
        $p = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcId" -ErrorAction Stop
        if ($p -and $p.CommandLine) { return [string]$p.CommandLine }
    } catch { }
    return ''
}

function Test-Health([int]$Port) {
    if ($Port -lt 1 -or $Port -gt 65535) { return $false }
    $curlArgs = @('-s', '-S', '--max-time', '3')
    if ($script:Token) { $curlArgs += @('-H', "X-Scaffold-Token: $($script:Token)") }
    $curlArgs += "http://127.0.0.1:$Port/api/health"
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'SilentlyContinue'
    try {
        $out = & curl.exe @curlArgs 2>$null
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $prev }
    if ($code -ne 0 -or $null -eq $out) { return $false }
    $body = ($out -join "`n")
    if ([string]::IsNullOrWhiteSpace($body)) { return $false }
    try { $obj = $body | ConvertFrom-Json } catch { return $false }
    if ($null -eq $obj) { return $false }
    if (-not ($obj.PSObject.Properties.Name -contains 'ok')) { return $false }
    return ($obj.ok -eq $true)
}

# ---- 启动记录 ----------------------------------------------------------

function Read-LaunchRecord([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return $null }
    try {
        $raw = (Read-TextFile $Path).Text
        if ([string]::IsNullOrWhiteSpace($raw)) { return $null }
        return ($raw | ConvertFrom-Json)
    } catch { return $null }
}

function Write-LaunchRecord([string]$Path, $Record) {
    $json = $Record | ConvertTo-Json -Depth 10
    $json = [regex]::Replace($json, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) })
    Write-TextFileAtomic -Path $Path -Text ($json + "`r`n") -Bom $false
}

# ---- launch -----------------------------------------------------------

function Invoke-Launch([string[]]$Arguments) {
    $opt = @{
        Project = $null; Port = 0; Timeout = 0; SyncJar = $null
    }
    $k = 0
    while ($k -lt $Arguments.Count) {
        $a = [string]$Arguments[$k]
        if ($a -eq '-h' -or $a -eq '--help' -or $a -eq '-?') { Show-LaunchHelp; exit 0 }
        elseif ($a -eq '--json') { $script:JsonMode = $true }
        elseif ($a -eq '--project') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb launch: --project 缺少参数' '例子：mcadb launch --project .（不给就在当前目录往上找 gradlew.bat + build.gradle）' }; $opt.Project = [string]$Arguments[$k] }
        elseif ($a -like '--project=*') { $opt.Project = $a.Substring(10) }
        elseif ($a -eq '--port') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb launch: --port 缺少参数' '例子：--port 25599；不写就用 run/config 里的 [http] port，再没有就 25599' }; $opt.Port = ConvertTo-PortNumber $Arguments[$k] 'mcadb launch' }
        elseif ($a -like '--port=*') { $opt.Port = ConvertTo-PortNumber $a.Substring(7) 'mcadb launch' }
        elseif ($a -eq '--timeout') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb launch: --timeout 缺少参数' '例子：--timeout 900（等客户端就绪的秒数，默认 900）' }; $opt.Timeout = [int]$Arguments[$k] }
        elseif ($a -like '--timeout=*') { $opt.Timeout = [int]$a.Substring(10) }
        elseif ($a -eq '--sync-jar') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb launch: --sync-jar 缺少参数' '例子：--sync-jar build/libs/mcadb-1.0.0.jar' }; $opt.SyncJar = [string]$Arguments[$k] }
        elseif ($a -like '--sync-jar=*') { $opt.SyncJar = $a.Substring(11) }
        else { Exit-Contract 1 'BAD_ARG' "mcadb launch: 未知参数: $a" '只认 --project/--port/--timeout/--sync-jar/--json/--help，看 mcadb launch --help' }
        $k++
    }
    if ($opt.Timeout -lt 0) { $opt.Timeout = 0 }

    $project = Resolve-ProjectDir $opt.Project
    $runDir = Join-Path $project 'run'
    $recPath = Join-Path $runDir '.mcadb-launch.json'
    $configPath = Join-Path $runDir 'config\mcadb-common.toml'
    # 配置里配了 token 的话，/api/health 也要带 token，否则永远等不到就绪
    if (-not $script:Token) {
        $cfgToken = Get-ConfigString $configPath 'token'
        if ($cfgToken) { $script:Token = [string]$cfgToken }
    }
    # ---- 2) 幂等：同一活实例 + 真 healthy 就不再起第二个
    $rec = Read-LaunchRecord $recPath
    if ($null -ne $rec) {
        $rPid = 0; [void][int]::TryParse([string]$rec.pid, [ref]$rPid)
        $rPort = 0; [void][int]::TryParse([string]$rec.port, [ref]$rPort)
        if ($rPid -gt 0 -and (Test-ProcessAlive $rPid) -and $rPort -gt 0 -and (Test-Health $rPort)) {
            if ($opt.Port -gt 0 -and $opt.Port -ne $rPort) {
                Err "ignoring --port $($opt.Port): an instance is already running on $rPort"
            }
            if ($script:JsonMode) {
                Write-JsonOk ([ordered]@{ already = $true; serial = [string]$rec.serial; port = $rPort; pid = $rPid })
            } else {
                Out-Json ([ordered]@{ ok = $true; already = $true; serial = [string]$rec.serial; port = $rPort; pid = $rPid })
            }
            exit 0
        }
    }

    # ---- 3) 定端口：--port > 配置 [http] port > 25599
    $configPort = Get-ConfigPort $configPath
    $port = 25599
    if ($null -ne $configPort -and [int]$configPort -gt 0) { $port = [int]$configPort }
    if ($opt.Port -gt 0) { $port = [int]$opt.Port }

    # ---- 4) 写端口：只在 --port 给了且与现有值不同时动文件
    if ($opt.Port -gt 0 -and ($null -eq $configPort -or [int]$configPort -ne [int]$opt.Port)) {
        Set-ConfigPort $configPath $opt.Port
    }

    # ---- 4.5) options.txt: 补 onboardAccessibility:false -------------------
    # 见 Set-OptionsOnboard 里的长注释（为什么必须补这个键）。
    Set-OptionsOnboard $runDir

    # ---- 4.6) jar 对齐（只复制，不 rebuild）。放在起客户端之前：
    #      jar 没弄对就不该起客户端（Invoke-SyncModJar 内部 exit 1）。
    $syncScript = Find-SyncModJarScript
    if (-not [string]::IsNullOrWhiteSpace([string]$opt.SyncJar)) {
        Invoke-SyncModJar $project ([string]$opt.SyncJar)
    } elseif ($syncScript) {
        # 不带 --sync-jar：工区自己跟版——缺 jar 自动补齐一次，落后且没有 .keep 就自动覆盖，
        # 有 .keep 才跳过。见 Invoke-JarFreshnessCheck。
        Invoke-JarFreshnessCheck $project $syncScript
    }

    $readyTimeout = 900
    if ($opt.Timeout -gt 0) { $readyTimeout = [int]$opt.Timeout }

    # ---- 5) 起客户端（后台）
    if (-not [IO.Directory]::Exists($runDir)) { [IO.Directory]::CreateDirectory($runDir) | Out-Null }
    $gradlew = Join-Path $project 'gradlew.bat'
    if (-not (Test-Path -LiteralPath $gradlew)) { Exit-Contract 1 'BAD_ARG' "mcadb launch: 找不到 $gradlew" '在项目根目录跑，或用 --project 指到有 gradlew.bat 的目录' }
    $logPath = Join-Path $runDir 'mcadb-launch.log'
    $errLogPath = Join-Path $runDir 'mcadb-launch.err.log'
    # 用 ShellExecute 起 cmd /c，让客户端进程完全不继承本进程的 stdout/stderr 句柄。
    # 否则 `mcadb launch | jq` 这类管道调用会一直等不到 EOF（客户端把管道写端带走了）。
    $comspec = $env:ComSpec
    if (-not $comspec) { $comspec = Join-Path $env:SystemRoot 'System32\cmd.exe' }
    $clientCmd = '/c ""' + $gradlew + '" runClient --console=plain > "' + $logPath + '" 2> "' + $errLogPath + '""'
    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = $comspec
    $psi.Arguments = $clientCmd
    $psi.WorkingDirectory = $project
    $psi.UseShellExecute = $true
    $psi.WindowStyle = 'Hidden'
    $client = [System.Diagnostics.Process]::Start($psi)

    # ---- 6) 等 /api/health 真的 ok
    $deadline = [datetime]::UtcNow.AddSeconds($readyTimeout)
    $ready = $false
    while ([datetime]::UtcNow -lt $deadline) {
        if (Test-Health $port) { $ready = $true; break }
        Start-Sleep -Seconds 3
    }
    if (-not $ready) {
        Exit-Contract 5 'DEVICE_NOT_READY' "client did not become ready in ${readyTimeout}s, see run/mcadb-launch.log" '看 <project>/run/mcadb-launch.err.log 里的报错；端口被占就换 --port；token 不一致就清 run/config/mcadb-common.toml 的 token'
    }

    # ---- 7) 从注册表找这条实例，写启动记录
    $hit = $null
    $regDeadline = [datetime]::UtcNow.AddSeconds(15)
    while ([datetime]::UtcNow -lt $regDeadline) {
        $hit = @(Get-Instances) | Where-Object { [string]$_.port -eq [string]$port } | Select-Object -First 1
        if ($hit) { break }
        Start-Sleep -Seconds 1
    }
    if (-not $hit) {
        Exit-Contract 5 'DEVICE_NOT_REGISTERED' "client is healthy on port $port but did not register in instances.json" '看 <project>/run/mcadb-launch.err.log；注册表在 %APPDATA%\mcadb\instances.json（或 $env:MCADB_HOME）'
    }
    $clientPid = 0
    [void][int]::TryParse([string]$hit.pid, [ref]$clientPid)

    $record = [ordered]@{
        project = $project
        port = $port
        serial = [string]$hit.id
        pid = $clientPid
        startedAt = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    }
    Write-LaunchRecord $recPath $record
    if ($script:JsonMode) {
        Write-JsonOk ([ordered]@{ already = $false; serial = [string]$hit.id; port = $port; pid = $clientPid })
    } else {
        Out-Json ([ordered]@{ ok = $true; already = $false; serial = [string]$hit.id; port = $port; pid = $clientPid })
    }
    exit 0
}

# ---- stop -------------------------------------------------------------

function Invoke-Stop([string[]]$Arguments) {
    $opt = @{ Project = $null; Port = 0 }
    $k = 0
    while ($k -lt $Arguments.Count) {
        $a = [string]$Arguments[$k]
        if ($a -eq '-h' -or $a -eq '--help' -or $a -eq '-?') { Show-StopHelp; exit 0 }
        elseif ($a -eq '--json') { $script:JsonMode = $true }
        elseif ($a -eq '--project') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb stop: --project 缺少参数' '例子：mcadb stop --project .' }; $opt.Project = [string]$Arguments[$k] }
        elseif ($a -like '--project=*') { $opt.Project = $a.Substring(10) }
        elseif ($a -eq '--port') { $k++; if ($k -ge $Arguments.Count) { Exit-Contract 1 'BAD_ARG' 'mcadb stop: --port 缺少参数' '例子：--port 25599（要和启动记录里的端口一致）' }; $opt.Port = ConvertTo-PortNumber $Arguments[$k] 'mcadb stop' }
        elseif ($a -like '--port=*') { $opt.Port = ConvertTo-PortNumber $a.Substring(7) 'mcadb stop' }
        else { Exit-Contract 1 'BAD_ARG' "mcadb stop: 未知参数: $a" '只认 --project/--port/--json/--help，看 mcadb stop --help' }
        $k++
    }

    $project = Resolve-ProjectDir $opt.Project
    $recPath = Join-Path (Join-Path $project 'run') '.mcadb-launch.json'
    $rec = Read-LaunchRecord $recPath
    if ($null -eq $rec) { Exit-Contract 1 'NO_LAUNCH_RECORD' "no launch record for $project" '这个项目没被 mcadb launch 起过；要停别的东西就自己按进程关，或先 mcadb devices 看实例' }
    $rPid = 0; [void][int]::TryParse([string]$rec.pid, [ref]$rPid)
    $rPort = 0; [void][int]::TryParse([string]$rec.port, [ref]$rPort)
    if ($opt.Port -gt 0 -and $rPort -gt 0 -and $opt.Port -ne $rPort) {
        Exit-Contract 1 'NO_LAUNCH_RECORD' "no launch record for $project (port $($opt.Port))" '启动记录里的端口和你给的不一致，去掉 --port 再跑一次'
    }
    $alive = ($rPid -gt 0 -and (Test-ProcessAlive $rPid))
    $isClient = $false
    if ($alive) {
        $cmdline = Get-ProcessCommandLine $rPid
        if ($cmdline -match 'net\.minecraft\.client\.main\.Main') { $isClient = $true }
    }
    if (-not ($alive -and $isClient)) {
        # 进程已死 / PID 被复用：只清记录，绝不杀任何进程
        Remove-Item -LiteralPath $recPath -Force -ErrorAction SilentlyContinue
        if ($script:JsonMode) { Write-JsonOk ([ordered]@{ stale = $true; stopped = $null }) }
        else { [Console]::Out.WriteLine('stale launch record removed') }
        exit 0
    }
    Stop-Process -Id $rPid -Force -ErrorAction Stop
    $deadline = [datetime]::UtcNow.AddSeconds(10)
    while ((Test-ProcessAlive $rPid) -and [datetime]::UtcNow -lt $deadline) { Start-Sleep -Milliseconds 200 }
    if (Test-ProcessAlive $rPid) {
        Exit-Contract 1 'STOP_TIMEOUT' "client $rPid did not exit within 10s" '任务管理器里看一下这个 java 进程；还活着就手动结束，再 mcadb devices 确认'
    }
    Remove-Item -LiteralPath $recPath -Force -ErrorAction SilentlyContinue
    if ($script:JsonMode) { Write-JsonOk ([ordered]@{ stopped = $rPid }) }
    else { Out-Json ([ordered]@{ ok = $true; stopped = $rPid }) }
    exit 0
}

#@mcadb-module order=60
# =====================================================================
#  jar.ps1 - jar 跟版（只复制，绝不 rebuild）
# =====================================================================
#  launch 起客户端之前把工区 run/mods 里的 jar 对齐到权威 jar
#  （build/libs/mcadb-1.0.0.jar）。规则见 docs/mod-jar-distribution.md。
# =====================================================================

function Find-SyncModJarScript {
    # 分发脚本和 mcadb.cmd 是同一个 bin/ 里的兄弟；mcadb 靠引导阶段的
    # MCADB_SELF_DIR 找回来（bin/mcadb.cmd 设的，指向 bin\）。
    if (-not [string]::IsNullOrWhiteSpace($env:MCADB_SELF_DIR)) {
        $cand = Join-Path $env:MCADB_SELF_DIR 'sync-mod-jar.ps1'
        if (Test-Path -LiteralPath $cand) { return $cand }
    }
    return $null
}

function Invoke-SyncModJar([string]$ProjectDir, [string]$JarArg) {
    # --sync-jar：只从给定 jar 复制，绝不 rebuild。rebuild 要几分钟，还会和正在跑的
    # Gradle daemon 抢锁；用户要的是「对齐到我已经有的那份 jar」，不是「重新造一份」。
    $jarPath = Get-FullPath $JarArg
    if (-not $jarPath -or -not [IO.File]::Exists($jarPath)) {
        Exit-Contract 1 'JAR_NOT_FOUND' "mcadb launch: --sync-jar 找不到 jar: $JarArg" '给绝对路径最稳；没有 jar 就先 ./gradlew build 出一个，别用 --sync-jar'
    }
    $scriptPath = Find-SyncModJarScript
    if (-not $scriptPath) {
        Exit-Contract 1 'SYNC_SCRIPT_MISSING' 'mcadb launch: --sync-jar 需要 bin/sync-mod-jar.ps1（和 mcadb.cmd 放在同一目录）' '确认 bin/sync-mod-jar.ps1 还在；被挪走就先恢复它，或干脆不带 --sync-jar'
    }
    $target = Join-Path (Join-Path (Join-Path $ProjectDir 'run') 'mods') $script:ModJarName
    # 必须另起进程跑：sync-mod-jar.ps1 结尾是 exit，直接 & 调用会把 mcadb 自己也 exit 掉。
    $syncArgs = @('-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', $scriptPath, '-Jar', $jarPath, '-Target', $target)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & powershell.exe @syncArgs 2>&1
        $code = $LASTEXITCODE
    } catch {
        Exit-Contract 1 'SYNC_FAILED' ('mcadb launch: --sync-jar 调用失败: ' + $_.Exception.Message) '手动跑一次 bin/sync-mod-jar.ps1 -Jar <jar> -Target <工区>/run/mods/mcadb-1.0.0.jar 看真实报错'
    } finally { $ErrorActionPreference = $prev }
    foreach ($o in @($out)) { if ($null -ne $o) { [Console]::Out.WriteLine([string]$o) } }
    if ($code -ne 0) {
        Exit-Contract 1 'SYNC_FAILED' "mcadb launch: --sync-jar 失败（sync-mod-jar.ps1 退出码 $code），不启动客户端" '看上面 sync-mod-jar.ps1 的输出定位原因；jar 被占用就先把客户端停掉再试'
    }
}

function Get-Md5OfFile([string]$Path) {
    # 和 sync-mod-jar.ps1 同一个做法：本机 PS 5.1 的 PSModulePath 里混进了 PS7 的
    # Microsoft.PowerShell.Utility，Get-FileHash 会报 CommandNotFound，所以自己算。
    try {
        $fs = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
        try {
            $md5 = [Security.Cryptography.MD5]::Create()
            try {
                $bytes = $md5.ComputeHash($fs)
                return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
            } finally { $md5.Dispose() }
        } finally { $fs.Dispose() }
    } catch { return $null }
}

function Resolve-AuthoritativeJar([string]$SyncScript) {
    # 权威 jar 复用 sync-mod-jar.ps1 自己的 -Jar 默认值（脚本目录上一级的 build/libs），
    # 不在这里新造路径常量、更不写死的仓库绝对路径：脚本被拷到别处，这里跟着走。
    if (-not $SyncScript) { return $null }
    $repoRoot = Split-Path -Parent (Split-Path -Parent $SyncScript)
    if (-not $repoRoot) { return $null }
    $jar = Join-Path (Join-Path (Join-Path $repoRoot 'build') 'libs') $script:ModJarName
    if ([IO.File]::Exists($jar)) { return $jar }
    return $null
}

function Invoke-JarFreshnessCheck([string]$ProjectDir, [string]$SyncScript) {
    # 不带 --sync-jar 时的自动对齐（都在起客户端之前，只复制、绝不 rebuild）：
    #   1) run/mods 里 jar 不存在（新工区第一次起客户端）+ 权威 jar 存在 → 自动对齐一次；
    #      补不上就退 1：宁可报错，也不起一个没加载 mod 的客户端。
    #   2) jar 存在但 md5 和权威 jar 不同：
    #      - run/mods/<jar>.keep 存在 → 故意锁旧版，只打一行 keep，绝不动 jar；
    #      - 没有 .keep → 直接覆盖成权威 jar，打一行 auto-sync；覆盖失败同样退 1。
    # 找不到 sync 脚本或权威 jar，就整段跳过（保持改动前的行为：照常启动，什么都不做）。
    if (-not $SyncScript) { return }
    $jarPath = Resolve-AuthoritativeJar $SyncScript
    if (-not $jarPath) { return }
    $target = Join-Path (Join-Path (Join-Path $ProjectDir 'run') 'mods') $script:ModJarName
    $wantMd5 = Get-Md5OfFile $jarPath
    if (-not $wantMd5) { return }
    if (-not [IO.File]::Exists($target)) {
        Invoke-SyncModJar $ProjectDir $jarPath
        $nowMd5 = Get-Md5OfFile $target
        Write-Note "auto-sync: 新工区 run/mods 缺 jar，已对齐到 $nowMd5"
        return
    }
    $haveMd5 = Get-Md5OfFile $target
    if ($haveMd5 -and $haveMd5 -ne $wantMd5) {
        if ([IO.File]::Exists($target + '.keep')) {
            Write-Note "keep: run/mods/$($script:ModJarName).keep 存在，跳过自动覆盖（删掉它就会自动跟版）"
            return
        }
        Invoke-SyncModJar $ProjectDir $jarPath
        Write-Note "auto-sync: 本工区 jar md5=$haveMd5 与权威 jar md5=$wantMd5 不同，已覆盖"
    }
}

#@mcadb-module order=40
# =====================================================================
#  help.ps1 - usage 文案（全局 / launch / stop 三份）
# =====================================================================
#  只放文本，不再自己抄一份命令清单：用法行从 schema.ps1 的命令表渲染
#  （summary + method/endpoint 拼出 (GET /api/state)），所以新增/改名子命令
#  不需要改这里，也不会再出现「help 漏了 help/version」这种漂移。
# =====================================================================

# 一条命令的用法行：左边是 usage（去掉尾部 [--json]，它是全局开关），右边是
# summary，带 HTTP 的再拼上「方法 + 端点路径」（路径来自 common.ps1 的端点表）。
function Get-CommandUsageRow($Entry) {
    $u = [string]$Entry['usage'] -replace ' \[--json\]$', ''
    $text = [string]$Entry['summary']
    $m = [string]$Entry['method']
    $ep = [string]$Entry['endpoint']
    if ($m -and $ep) {
        $text = $text + ' (' + $m + ' ' + (Get-Endpoint $ep) + ')'
    }
    return [pscustomobject]@{ left = ('  ' + $u); text = $text }
}

function Show-Help {
    $rows = @()
    $width = 0
    foreach ($e in @(Get-CommandSchema)) {
        $row = Get-CommandUsageRow $e
        if ($row.left.Length -gt $width) { $width = $row.left.Length }
        $rows += $row
    }

    $lines = @()
    $lines += 'mcadb - mc-adb 命令行客户端（adb 风格）'
    $lines += ''
    $lines += '用法:'
    foreach ($row in $rows) { $lines += ($row.left.PadRight($width + 2) + $row.text) }
    $lines += ''
    $lines += '选项:'
    foreach ($g in @(Get-GlobalSchema)) {
        $lines += ('  ' + ([string]$g['name']).PadRight(22) + [string]$g['desc'])
    }
    $lines += ''
    $lines += '说明:'
    $lines += '  - 用 --sync-jar 可以把 jar 对齐到指定路径；不带这个开关时 launch 会自己跟版：新工区'
    $lines += '    run/mods 缺 jar 自动补齐一次，jar 落后自动覆盖成权威 jar（都打一行 auto-sync）；'
    $lines += '    run/mods/mcadb-1.0.0.jar.keep 存在则跳过覆盖（打一行 keep）。批量分发用'
    $lines += '    bin/sync-mod-jar.ps1，规则见 docs/mod-jar-distribution.md。'
    $lines += '  - 机器可读的完整说明（参数 / 返回字段 / 退出码）：mcadb help --json'
    $lines += ''
    $lines += '退出码: 0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
    $lines += ''
    $lines += '注册表: %APPDATA%\mcadb\instances.json（可用 MCADB_HOME 覆盖）'
    $lines += '只连接 127.0.0.1，不对外暴露。'
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

function Show-LaunchHelp {
    $lines = @()
    $lines += 'mcadb launch - 启动 Minecraft 客户端（对齐 jar、写端口、等就绪、记 PID 一条龙）'
    $lines += ''
    $lines += '用法:'
    $lines += ('  ' + [string](Get-CommandEntry 'launch')['usage'])
    $lines += ''
    $lines += '选项:'
    $lines += '  --project <dir>    Gradle 项目目录（省略时从当前目录向上找 gradlew.bat + build.gradle）'
    $lines += '  --port <n>         客户端 HTTP 端口，写进 <project>/run/config/mcadb-common.toml'
    $lines += '  --timeout <秒>     等客户端就绪超时（默认 900）'
    $lines += '  --sync-jar <jar>   启动前把本工区 run/mods/mcadb-1.0.0.jar 对齐到 <jar>：'
    $lines += '                     只复制、绝不重新构建（rebuild 慢几分钟还会和 Gradle daemon 打架）；'
    $lines += '                     工区里还没有这个 jar 就新建；复制失败就退 1、一个客户端都不起'
    $lines += ''
    $lines += '默认行为：起 gradlew runClient -> 等到健康端点返回 ok:true -> 把真实客户端'
    $lines += 'PID 写进启动记录 -> 打印一行 JSON（ok / already / serial / port / pid），客户端继续在后台跑。'
    $lines += ''
    $lines += '不带 --sync-jar 时（默认行为，都在起客户端之前，只复制、绝不 rebuild）：'
    $lines += '  - 新工区 run/mods 里还没有 jar、而权威 jar（和 sync-mod-jar.ps1 同仓库的 build/libs/'
    $lines += '    mcadb-1.0.0.jar）存在：自动对齐一次，打印'
    $lines += '    auto-sync: 新工区 run/mods 缺 jar，已对齐到 <md5>；补不上就退 1，'
    $lines += '    不起一个没加载 mod 的客户端。权威 jar 不存在就退回改动前的行为：照常启动、什么都不做。'
    $lines += '  - jar 已存在但 md5 和权威 jar 不同：默认直接覆盖成权威 jar，打印'
    $lines += '    auto-sync: 本工区 jar md5=<旧> 与权威 jar md5=<新> 不同，已覆盖；覆盖失败就退 1，'
    $lines += '    不起客户端。'
    $lines += '  - 想故意锁旧版：在 run/mods 放一个空文件 mcadb-1.0.0.jar.keep，launch 只打一行'
    $lines += '    keep: ...，跳过自动覆盖（删掉它就会自动跟版）。'
    $lines += '  - 已是最新：一个字都不打；也不记录「上次用的是哪个 jar」。'
    $lines += '  判断「我这台是不是最新」只能比 md5（见 docs/mod-jar-distribution.md）。'
    $lines += ''
    $lines += '退出码: 0 成功 / 1 参数错误或找不到项目（含 --sync-jar 失败、自动补/覆盖 jar 失败） /'
    $lines += '        2 连不上或客户端已健康但没注册 / 5 客户端启动超时（5 只保留给 launch 超时）'
    $lines += '启动记录: <project>/run/.mcadb-launch.json（stop 据此精确 PID 收尾）'
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

function Show-StopHelp {
    $lines = @()
    $lines += 'mcadb stop - 停掉 mcadb launch 起的客户端（只杀启动记录里的精确 PID）'
    $lines += ''
    $lines += '用法:'
    $lines += ('  ' + [string](Get-CommandEntry 'stop')['usage'])
    $lines += ''
    $lines += '选项:'
    $lines += '  --project <dir>    Gradle 项目目录（省略时从当前目录向上找 gradlew.bat + build.gradle）'
    $lines += '  --port <n>         启动记录里的端口（多条记录时用来挑；仅一条时可省略）'
    $lines += ''
    $lines += '只杀「启动记录里的 PID 且命令行含 net.minecraft.client.main.Main」的进程；'
    $lines += '不满足（进程已死 / PID 被复用）时只删记录，不动任何进程。'
    $lines += ''
    $lines += '退出码: 0 成功或记录已失效 / 1 没有启动记录或参数错误'
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

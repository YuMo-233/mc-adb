# =====================================================================
#  help.ps1 - usage 文案（全局 / launch / stop 三份）
# =====================================================================
#  只放文本。改文案不会碰到任何逻辑，改逻辑也不用翻文案。
# =====================================================================

function Show-Help {
    $lines = @(
        'mcadb - mc-adb 命令行客户端（adb 风格）',
        '',
        '用法:',
        '  mcadb devices                            列出所有实例',
        '  mcadb [-s <id>] status                    查看状态 (GET /api/state)',
        '  mcadb [-s <id>] functions                 列出函数 (GET /api/functions)',
        '  mcadb [-s <id>] call <fn> [json|k=v ...]  调用函数 (POST /api/call)',
        '  mcadb [-s <id>] command <text ...>        直通指令 (POST /api/clientcommand)',
        '  mcadb [-s <id>] shot [-o <file>]          截图 PNG (GET /api/screen/shot)',
        '  mcadb [-s <id>] ui                        当前界面 (GET /api/screen/ui)',
        '  mcadb [-s <id>] control [ai|human]        读/写接管状态 (GET|POST /api/control)',
        '  mcadb launch [--project <目录>] [--port <n>]  起客户端（顺手对齐 jar、写端口、等就绪）',
        '  mcadb launch [--sync-jar <jar>]               启动前把本工区 run/mods 里的 jar 对齐到指定 jar（只复制不构建）',
        '  mcadb stop [--project <目录>] [--port <n>]    停掉 launch 起的客户端（详见 mcadb stop --help）',
        '',
        '选项:',
        '  -s, --serial <id>   指定实例（单实例可省略，多实例必须指定）',
        '  -o, --out <file>    截图保存路径（shot 专用）',
        '  -t, --token <tok>   HTTP token（默认取 MCADB_TOKEN 环境变量）',
        '  -h, --help          显示本帮助',
        '',
        '说明:',
        '  - 用 --sync-jar 可以把 jar 对齐到指定路径；不带这个开关时 launch 会自己跟版：新工区',
        '    run/mods 缺 jar 自动补齐一次，jar 落后自动覆盖成权威 jar（都打一行 auto-sync）；',
        '    run/mods/mcadb-1.0.0.jar.keep 存在则跳过覆盖（打一行 keep）。批量分发用',
        '    bin/sync-mod-jar.ps1，规则见 docs/mod-jar-distribution.md。',
        '',
        '退出码: 0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false',
        '',
        '注册表: %APPDATA%\mcadb\instances.json（可用 MCADB_HOME 覆盖）',
        '只连接 127.0.0.1，不对外暴露。'
    )
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

function Show-LaunchHelp {
    $lines = @(
        'mcadb launch - 启动 Minecraft 客户端（对齐 jar、写端口、等就绪、记 PID 一条龙）',
        '',
        '用法:',
        '  mcadb launch [--project <目录>] [--port <n>] [--timeout <秒>] [--sync-jar <jar>]',
        '',
        '选项:',
        '  --project <dir>    Gradle 项目目录（省略时从当前目录向上找 gradlew.bat + build.gradle）',
        '  --port <n>         客户端 HTTP 端口，写进 <project>/run/config/mcadb-common.toml',
        '  --timeout <秒>     等客户端就绪超时（默认 900）',
        '  --sync-jar <jar>   启动前把本工区 run/mods/mcadb-1.0.0.jar 对齐到 <jar>：',
        '                     只复制、绝不重新构建（rebuild 慢几分钟还会和 Gradle daemon 打架）；',
        '                     工区里还没有这个 jar 就新建；复制失败就退 1、一个客户端都不起',
        '',
        '默认行为：起 gradlew runClient -> 等到 /api/health 返回 "ok":true -> 把真实客户端',
        'PID 写进启动记录 -> 打印',
        '{"ok":true,"already":false,"serial":"...","port":...,"pid":...}，客户端继续在后台跑。',
        '',
        '不带 --sync-jar 时（默认行为，都在起客户端之前，只复制、绝不 rebuild）：',
        '  - 新工区 run/mods 里还没有 jar、而权威 jar（和 sync-mod-jar.ps1 同仓库的 build/libs/',
        '    mcadb-1.0.0.jar）存在：自动对齐一次，打印',
        '    auto-sync: 新工区 run/mods 缺 jar，已对齐到 <md5>；补不上就退 1，',
        '    不起一个没加载 mod 的客户端。权威 jar 不存在就退回改动前的行为：照常启动、什么都不做。',
        '  - jar 已存在但 md5 和权威 jar 不同：默认直接覆盖成权威 jar，打印',
        '    auto-sync: 本工区 jar md5=<旧> 与权威 jar md5=<新> 不同，已覆盖；覆盖失败就退 1，',
        '    不起客户端。',
        '  - 想故意锁旧版：在 run/mods 放一个空文件 mcadb-1.0.0.jar.keep，launch 只打一行',
        '    keep: ...，跳过自动覆盖（删掉它就会自动跟版）。',
        '  - 已是最新：一个字都不打；也不记录「上次用的是哪个 jar」。',
        '  判断「我这台是不是最新」只能比 md5（见 docs/mod-jar-distribution.md）。',
        '',
        '退出码: 0 成功 / 1 参数错误或找不到项目（含 --sync-jar 失败、自动补/覆盖 jar 失败） /',
        '        5 客户端没就绪',
        '启动记录: <project>/run/.mcadb-launch.json（stop 据此精确 PID 收尾）'
    )
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

function Show-StopHelp {
    $lines = @(
        'mcadb stop - 停掉 mcadb launch 起的客户端（只杀启动记录里的精确 PID）',
        '',
        '用法:',
        '  mcadb stop [--project <目录>] [--port <n>]',
        '',
        '选项:',
        '  --project <dir>    Gradle 项目目录（省略时从当前目录向上找 gradlew.bat + build.gradle）',
        '  --port <n>         启动记录里的端口（多条记录时用来挑；仅一条时可省略）',
        '',
        '只杀「启动记录里的 PID 且命令行含 net.minecraft.client.main.Main」的进程；',
        '不满足（进程已死 / PID 被复用）时只删记录，不动任何进程。',
        '',
        '退出码: 0 成功或记录已失效 / 1 没有启动记录或参数错误'
    )
    foreach ($l in $lines) { [Console]::Out.WriteLine($l) }
}

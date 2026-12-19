#@mcadb-module order=30
# =====================================================================
#  schema.ps1 - 子命令自述（唯一真相源）
# =====================================================================
#  这是给 AI 看的说明书，也是 CLI 自己的命令表：
#    - names / dispatch      -> cli.ps1 分发、--wait-for-device 的「这不是秒数」判定
#    - method + endpoint     -> cli.ps1 发什么请求、help.ps1 里的 (GET /api/state)
#    - usage                 -> help.ps1 的用法行（不再手抄一遍）
#    - summary / params/data/exits -> help --json 的机器可读说明书
#  端点路径本身只在 common.ps1 的端点表里写一次，这里只写端点名。
#
#  加子命令 = 这里加一条 + cli.ps1 加一段分发；两边不一致时
#  bin/mcadb/selftest.ps1 的 M5 schema<->cli 一致性检查会红（见那里）。
# =====================================================================

function Get-CommandSchema {
   return @(
        [ordered]@{
            name     = 'devices'
            summary  = '列出所有运行中的实例（读注册表，不发 HTTP）'
            dispatch = 'switch'
            method   = ''
            endpoint = ''
            usage    = 'mcadb devices [--json]'
            params   = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象（所有子命令通用）' }
            )
            data    = [ordered]@{
                count     = '实例个数'
                instances = '实例数组，每项含 id / port / side / world / player / startedAt / pid'
            }
            exits   = '0 成功（没有实例也是 0，count=0）'
        }
        [ordered]@{
            name     = 'status'
            summary  = '查看实例状态'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'state'
            usage    = 'mcadb [-s <id>] status [--json]'
            params   = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行（和 adb -s 一样精确匹配）；单实例可省略' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先轮询健康端点等客户端就绪，默认 60 秒；超时按连不上收场（退出码 2）' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ state = '服务端 state 端点的原样响应（ok / 世界 / 玩家 / 模式等）' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'functions'
            summary  = '列出可调用函数'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'functions'
            usage    = 'mcadb [-s <id>] functions [--json]'
            params   = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ functions = '函数列表（count / functions 原样透传）' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'call'
            summary  = '调用函数'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'call'
            usage    = 'mcadb [-s <id>] call <fn> [json | k=v ...] [--body-file <path>] [--json]'
            params   = @(
                [ordered]@{ name = '<fn>'; required = $true; value = '<函数名>'; desc = '函数名，见 mcadb functions' }
                [ordered]@{ name = '<json>'; required = $false; value = '{...}'; desc = '整段 JSON 参数对象' }
                [ordered]@{ name = 'k=v'; required = $false; value = 'k=v'; desc = '键值参数，可给多个' }
                [ordered]@{ name = '--body-file <path>'; required = $false; value = '<path>'; desc = '从文件读 JSON 请求体（整个 body，形如 {"name":...,"args":{...}}）；不碰 stdin' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '函数返回值，原样透传' }
            exits   = '0 成功 / 1 参数错误或 JSON 解析失败 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'command'
            summary  = '直通客户端指令'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'clientcommand'
            usage    = 'mcadb [-s <id>] command <text ...> [--json]'
            params   = @(
                [ordered]@{ name = '<text>'; required = $true; value = '<指令>'; desc = '指令文本，带空格时会自动拼回去' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '指令执行结果，原样透传' }
            exits   = '0 成功 / 1 缺少指令文本 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'shell'
            summary  = 'command 的别名（直通客户端指令）'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'clientcommand'
            usage    = 'mcadb [-s <id>] shell <text ...> [--json]'
            params   = @(
                [ordered]@{ name = '<text>'; required = $true; value = '<指令>'; desc = '指令文本，带空格时会自动拼回去' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '指令执行结果，原样透传' }
            exits   = '0 成功 / 1 缺少指令文本 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'input'
            summary  = '模拟触屏与按键：tap / swipe / key / text'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'inputTap|inputSwipe|inputKey|inputText'
            usage    = 'mcadb [-s <id>] input tap x y | swipe x1 y1 x2 y2 [durationMs] | key KEY | text 文本 [--json]'
            params   = @(
                [ordered]@{ name = 'tap x y'; required = $false; value = 'x y'; desc = '点击坐标，两个整数' }
                [ordered]@{ name = 'swipe x1 y1 x2 y2 [durationMs]'; required = $false; value = 'x1 y1 x2 y2 [ms]'; desc = '滑动起点、终点与毫秒数，默认 300' }
                [ordered]@{ name = 'key KEY'; required = $false; value = 'KEY'; desc = '按键名，如 E / ESCAPE' }
                [ordered]@{ name = 'text 文本'; required = $false; value = '文本'; desc = '要输入的文本' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '输入动作执行结果，原样透传' }
            exits   = '0 成功 / 1 参数或动作名错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'shot'
            summary  = '截当前画面 PNG'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'shot'
            usage    = 'mcadb [-s <id>] shot [-o <file>] [--json]'
            params   = @(
                [ordered]@{ name = '-o, --out <file>'; required = $false; value = '<file>'; desc = 'PNG 保存路径；不给就把 PNG 二进制写到 stdout' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象（data.path 指向落盘的 PNG）' }
            )
            data    = [ordered]@{ path = 'PNG 落盘路径' }
            exits   = '0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'ui'
            summary  = '当前界面'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'ui'
            usage    = 'mcadb [-s <id>] ui [--json]'
            params   = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ ui = '界面树，原样透传' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'control'
            summary  = '读/写 AI 接管状态'
            dispatch = 'switch'
            method   = 'GET|POST'
            endpoint = 'control'
            usage    = 'mcadb [-s <id>] control [ai|human] [--json]'
            params   = @(
                [ordered]@{ name = '[ai|human]'; required = $false; value = 'ai|human'; desc = '给值就写入；不给就是读' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ control = '接管状态，原样透传' }
            exits   = '0 成功 / 1 状态值不合法 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'push'
            summary  = '把本地文件推到实例运行目录'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'fsPush'
            usage    = 'mcadb [-s <id>] push <本地文件> <远端相对路径> [--json]'
            params   = @(
                [ordered]@{ name = '<本地文件>'; required = $true; value = '<path>'; desc = '要推送的本地文件，单文件上限 32MB' }
                [ordered]@{ name = '<远端相对路径>'; required = $true; value = '<path>'; desc = '实例运行目录下的相对路径，不能以 / 开头或越界' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '服务端回执（路径 / 字节数 / 提示）' }
            exits   = '0 成功 / 1 参数或本地文件错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'pull'
            summary  = '从实例运行目录拉回文件'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'fsPull'
            usage    = 'mcadb [-s <id>] pull <远端相对路径> [本地路径 | -o <file>] [--json]'
            params   = @(
                [ordered]@{ name = '<远端相对路径>'; required = $true; value = '<path>'; desc = '实例运行目录下的相对路径' }
                [ordered]@{ name = '[本地路径]'; required = $false; value = '<path>'; desc = '保存位置，省略时用 -o 指定' }
                [ordered]@{ name = '-o, --out <file>'; required = $false; value = '<file>'; desc = '保存到本地的文件路径' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ path = '本地落盘路径'; bytes = '字节数' }
            exits   = '0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'logcat'
            summary  = '读客户端日志尾部'
            dispatch = 'switch'
            method   = 'GET'
            endpoint = 'logcat'
            usage    = 'mcadb [-s <id>] logcat [--lines <n>] [--json]'
            params   = @(
                [ordered]@{ name = '--lines <n>'; required = $false; value = '<n>'; desc = '取日志尾部行数，默认 200，上限 5000' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ lines = '日志文本（尾部若干行）' }
            exits   = '0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'screenrecord'
            summary  = '录制客户端画面为逐帧 PNG'
            dispatch = 'switch'
            method   = 'POST'
            endpoint = 'screenRecord'
            usage    = 'mcadb [-s <id>] screenrecord [--fps <n>] [--seconds <n>] [-o <dir>] [--json]'
            params   = @(
                [ordered]@{ name = '--fps <n>'; required = $false; value = '<n>'; desc = '帧率，默认 5，上限 10' }
                [ordered]@{ name = '--seconds <n>'; required = $false; value = '<n>'; desc = '录制秒数，默认 10，上限 30' }
                [ordered]@{ name = '-o, --out <dir>'; required = $false; value = '<dir>'; desc = '输出目录，默认写到实例运行目录' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ dir = '输出目录'; relative = '相对运行目录的路径'; frames = '帧数'; fps = '帧率'; seconds = '秒数'; durationMs = '实际时长毫秒'; manifest = 'manifest.json 内容' }
            exits   = '0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name     = 'forward'
            summary  = '列出可转发的实例端口（当前版本不做真实端口转发）'
            dispatch = 'switch'
            method   = ''
            endpoint = ''
            usage    = 'mcadb forward --list [--json]'
            params   = @(
                [ordered]@{ name = '--list'; required = $true; value = $null; desc = '只支持 --list：列出运行中实例的 id / port / side' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ count = '实例个数'; forwards = '可转发项数组，每项含 id / port / side' }
            exits   = '0 成功 / 1 缺少 --list 或参数错误'
        }
        [ordered]@{
            name     = 'launch'
            summary  = '起客户端（对齐 jar、写端口、等就绪、记 PID）'
            dispatch = 'passthrough'
            method   = ''
            endpoint = ''
            usage    = 'mcadb launch [--project <目录>] [--port <n>] [--timeout <秒>] [--sync-jar <jar>] [--json]'
            params   = @(
                [ordered]@{ name = '--project <dir>'; required = $false; value = '<dir>'; desc = 'Gradle 项目目录；省略时从当前目录向上找 gradlew.bat + build.gradle' }
                [ordered]@{ name = '--port <n>'; required = $false; value = '<n>'; desc = '客户端 HTTP 端口，写进 run/config/mcadb-common.toml' }
                [ordered]@{ name = '--timeout <秒>'; required = $false; value = '<秒>'; desc = '等客户端就绪的超时，默认 900' }
                [ordered]@{ name = '--sync-jar <jar>'; required = $false; value = '<jar>'; desc = '启动前把 run/mods 里的 jar 对齐到指定 jar（只复制，不构建）' }
                [ordered]@{ name = '--help'; required = $false; value = $null; desc = 'launch 自己的帮助' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ already = '是否已经在跑 / serial = 实例 id / port = 端口 / pid = 客户端进程号' }
            exits   = '0 成功 / 1 参数错误或找不到项目 / 2 连不上或客户端已健康但没注册 / 5 客户端启动超时（5 只保留给 launch 超时）'
        }
        [ordered]@{
            name     = 'stop'
            summary  = '停掉 launch 起的客户端（只杀启动记录里的精确 PID）'
            dispatch = 'passthrough'
            method   = ''
            endpoint = ''
            usage    = 'mcadb stop [--project <目录>] [--port <n>] [--json]'
            params   = @(
                [ordered]@{ name = '--project <dir>'; required = $false; value = '<dir>'; desc = 'Gradle 项目目录；省略时从当前目录向上找' }
                [ordered]@{ name = '--port <n>'; required = $false; value = '<n>'; desc = '启动记录里的端口（多条记录时用来挑）' }
                [ordered]@{ name = '--help'; required = $false; value = $null; desc = 'stop 自己的帮助' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ stopped = '被停掉的客户端 PID；stale = true 表示记录已失效、没动任何进程' }
            exits   = '0 成功或记录已失效 / 1 没有启动记录或参数错误'
        }
        [ordered]@{
            name     = 'version'
            summary  = '打三个版本号：CLI / mod / API'
            dispatch = 'switch'
            method   = ''
            endpoint = ''
            usage    = 'mcadb version [--json]'
            params   = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{
                cli = 'CLI 版本（bin/mcadb 里的常量）'
                mod = '运行中实例的 mod 版本（读健康端点的 version）；没有实例或读不到时为 null'
                api = 'HTTP 接口契约版本'
            }
            exits   = '0 成功'
        }
        [ordered]@{
            name     = 'help'
            summary  = '子命令清单 + 参数 + 返回字段（就是这份自述）'
            dispatch = 'switch'
            method   = ''
            endpoint = ''
            usage    = 'mcadb help [--json]'
            params   = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{
                commands = '子命令数组，每项含 name / summary / dispatch / method / endpoint / usage / params[] / data{} / exits'
                global   = '全局参数数组（-s / -t / -o / --json / --wait-for-device 等）'
            }
            exits   = '0 成功'
        }
    )
}

# 命令名清单：cli.ps1 的「未知命令」「--wait-for-device 后面跟的是不是子命令」都问这里，
# 不再各自内嵌一张数组。
function Get-CommandNames {
    return @(Get-CommandSchema | ForEach-Object { [string]$_['name'] })
}

# 按分发方式取命令名：switch = cli.ps1 的 switch 分支，passthrough = 交给 client.ps1 的 launch/stop。
function Get-CommandNamesByDispatch([string]$Kind) {
    $hit = @()
    foreach ($c in @(Get-CommandSchema)) {
        if ([string]$c['dispatch'] -eq $Kind) { $hit += [string]$c['name'] }
    }
    return $hit
}

# 单个子命令的那一条自述；找不到返回 $null。
function Get-CommandEntry([string]$Name) {
    foreach ($c in @(Get-CommandSchema)) {
        if ([string]$c['name'] -eq $Name) { return $c }
    }
    return $null
}

function Get-GlobalSchema {
    return @(
        [ordered]@{ name = '--json'; value = $null; desc = 'stdout 只有一个 JSON 对象 {ok,data,error}；人类提示全走 stderr' }
        [ordered]@{ name = '-s, --serial <id>'; value = '<id>'; desc = '只在指定的实例 id 上执行（精确匹配，和 adb -s 语义一致）' }
        [ordered]@{ name = '--wait-for-device [秒]'; value = '[秒]'; desc = '先轮询健康端点等客户端就绪，省略秒数时默认 60；超时按连不上收场（退出码 2）' }
        [ordered]@{ name = '-t, --token <tok>'; value = '<tok>'; desc = 'HTTP token，默认取 MCADB_TOKEN 环境变量' }
        [ordered]@{ name = '-o, --out <file>'; value = '<file>'; desc = '截图保存路径（shot 专用）' }
        [ordered]@{ name = '-h, --help'; value = $null; desc = '人类可读的帮助（要机器可读的用 help --json）' }
    )
}

# =====================================================================
#  schema.ps1 - 子命令自述（help --json 的数据源）
# =====================================================================
#  这是给 AI 看的说明书：每个子命令有哪些参数、data 里有哪些字段、
#  会以哪些退出码收场。人类 help 文案在 help.ps1，两边互不引用。
#
#  加参数 / 改返回字段时只改这里；自测会核对「这里列的子命令」和
#  cli.ps1 里真正分发的子命令一致，漏登记会红。
#
#  字段表里 key 是返回字段名，value 是用途说明；用法见 Write-JsonOk 的 data。
# =====================================================================

function Get-CommandSchema {
    return @(
        [ordered]@{
            name    = 'devices'
            summary = '列出所有运行中的实例（读注册表，不发 HTTP）'
            usage   = 'mcadb devices [--json]'
            params  = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象（所有子命令通用）' }
            )
            data    = [ordered]@{
                count     = '实例个数'
                instances = '实例数组，每项含 id / port / side / world / player / startedAt / pid'
            }
            exits   = '0 成功（没有实例也是 0，count=0）'
        }
        [ordered]@{
            name    = 'status'
            summary = '查看实例状态 (GET /api/state)'
            usage   = 'mcadb [-s <id>] status [--json]'
            params  = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行（和 adb -s 一样精确匹配）；单实例可省略' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先轮询 /api/health 等客户端就绪，默认 60 秒；超时按连不上收场（退出码 2）' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ state = '服务端 /api/state 的原样响应（ok / 世界 / 玩家 / 模式等）' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'functions'
            summary = '列出可调用函数 (GET /api/functions)'
            usage   = 'mcadb [-s <id>] functions [--json]'
            params  = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ functions = '函数列表（count / functions 原样透传）' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'call'
            summary = '调用函数 (POST /api/call)'
            usage   = 'mcadb [-s <id>] call <fn> [json | k=v ...] [--body-file <path>] [--json]'
            params  = @(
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
            name    = 'command'
            summary = '直通客户端指令 (POST /api/clientcommand)'
            usage   = 'mcadb [-s <id>] command <text ...> [--json]'
            params  = @(
                [ordered]@{ name = '<text>'; required = $true; value = '<指令>'; desc = '指令文本，带空格时会自动拼回去' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ result = '指令执行结果，原样透传' }
            exits   = '0 成功 / 1 缺少指令文本 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'shot'
            summary = '截当前画面 PNG (GET /api/screen/shot)'
            usage   = 'mcadb [-s <id>] shot [-o <file>] [--json]'
            params  = @(
                [ordered]@{ name = '-o, --out <file>'; required = $false; value = '<file>'; desc = 'PNG 保存路径；不给就把 PNG 二进制写到 stdout' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象（data.path 指向落盘的 PNG）' }
            )
            data    = [ordered]@{ path = 'PNG 落盘路径' }
            exits   = '0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'ui'
            summary = '当前界面 (GET /api/screen/ui)'
            usage   = 'mcadb [-s <id>] ui [--json]'
            params  = @(
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ ui = '界面树，原样透传' }
            exits   = '0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'control'
            summary = '读/写 AI 接管状态 (GET|POST /api/control)'
            usage   = 'mcadb [-s <id>] control [ai|human] [--json]'
            params  = @(
                [ordered]@{ name = '[ai|human]'; required = $false; value = 'ai|human'; desc = '给值就写入；不给就是读' }
                [ordered]@{ name = '-s, --serial <id>'; required = $false; value = '<id>'; desc = '只在指定的实例 id 上执行' }
                [ordered]@{ name = '--wait-for-device [秒]'; required = $false; value = '[秒]'; desc = '先等客户端就绪，默认 60 秒' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ control = '接管状态，原样透传' }
            exits   = '0 成功 / 1 状态值不合法 / 2 连不上 / 3 服务端 ok:false'
        }
        [ordered]@{
            name    = 'launch'
            summary = '起客户端（对齐 jar、写端口、等就绪、记 PID）'
            usage   = 'mcadb launch [--project <目录>] [--port <n>] [--timeout <秒>] [--sync-jar <jar>] [--json]'
            params  = @(
                [ordered]@{ name = '--project <dir>'; required = $false; value = '<dir>'; desc = 'Gradle 项目目录；省略时从当前目录向上找 gradlew.bat + build.gradle' }
                [ordered]@{ name = '--port <n>'; required = $false; value = '<n>'; desc = '客户端 HTTP 端口，写进 run/config/mcadb-common.toml' }
                [ordered]@{ name = '--timeout <秒>'; required = $false; value = '<秒>'; desc = '等客户端就绪的超时，默认 900' }
                [ordered]@{ name = '--sync-jar <jar>'; required = $false; value = '<jar>'; desc = '启动前把 run/mods 里的 jar 对齐到指定 jar（只复制，不构建）' }
                [ordered]@{ name = '--help'; required = $false; value = $null; desc = 'launch 自己的帮助' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ already = '是否已经在跑 / serial = 实例 id / port = 端口 / pid = 客户端进程号' }
            exits   = '0 成功 / 1 参数错误或找不到项目 / 2 连不上 / 5 客户端没就绪'
        }
        [ordered]@{
            name    = 'stop'
            summary = '停掉 launch 起的客户端（只杀启动记录里的精确 PID）'
            usage   = 'mcadb stop [--project <目录>] [--port <n>] [--json]'
            params  = @(
                [ordered]@{ name = '--project <dir>'; required = $false; value = '<dir>'; desc = 'Gradle 项目目录；省略时从当前目录向上找' }
                [ordered]@{ name = '--port <n>'; required = $false; value = '<n>'; desc = '启动记录里的端口（多条记录时用来挑）' }
                [ordered]@{ name = '--help'; required = $false; value = $null; desc = 'stop 自己的帮助' }
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{ stopped = '被停掉的客户端 PID；stale = true 表示记录已失效、没动任何进程' }
            exits   = '0 成功或记录已失效 / 1 没有启动记录或参数错误'
        }
        [ordered]@{
            name    = 'version'
            summary = '打三个版本号：CLI / mod / API'
            usage   = 'mcadb version [--json]'
            params  = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{
                cli = 'CLI 版本（bin/mcadb 里的常量）'
                mod = '运行中实例的 mod 版本（读 /api/health 的 version）；没有实例或读不到时为 null'
                api = 'HTTP 接口契约版本'
            }
            exits   = '0 成功'
        }
        [ordered]@{
            name    = 'help'
            summary = '子命令清单 + 参数 + 返回字段（就是这份自述）'
            usage   = 'mcadb help [--json]'
            params  = @(
                [ordered]@{ name = '--json'; required = $false; value = $null; desc = '输出单个 JSON 对象' }
            )
            data    = [ordered]@{
                commands = '子命令数组，每项含 name / summary / usage / params[] / data{} / exits'
                global   = '全局参数数组（-s / -t / -o / --json / --wait-for-device 等）'
            }
            exits   = '0 成功'
        }
    )
}

function Get-GlobalSchema {
    return @(
        [ordered]@{ name = '--json'; value = $null; desc = 'stdout 只有一个 JSON 对象 {ok,data,error}；人类提示全走 stderr' }
        [ordered]@{ name = '-s, --serial <id>'; value = '<id>'; desc = '只在指定的实例 id 上执行（精确匹配，和 adb -s 语义一致）' }
        [ordered]@{ name = '--wait-for-device [秒]'; value = '[秒]'; desc = '先轮询 /api/health 等客户端就绪，省略秒数时默认 60；超时按连不上收场（退出码 2）' }
        [ordered]@{ name = '-t, --token <tok>'; value = '<tok>'; desc = 'HTTP token，默认取 MCADB_TOKEN 环境变量' }
        [ordered]@{ name = '-o, --out <file>'; value = '<file>'; desc = '截图保存路径（shot 专用）' }
        [ordered]@{ name = '-h, --help'; value = $null; desc = '人类可读的帮助（要机器可读的用 help --json）' }
    )
}

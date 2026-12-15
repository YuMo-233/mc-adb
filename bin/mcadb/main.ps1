# =====================================================================
#  mcadb PowerShell entry point (UTF-8 with BOM)
# =====================================================================
#  This file is what bin/mcadb.cmd hands over to. It does three things
#  and nothing else: set up the shared script state, dot-source every
#  module next to it, and hand the command line to the dispatcher.
#
#  Module contract: a module contains function definitions only. No
#  top-level executable code, no `exit` outside a function - anything
#  else would run while being dot-sourced, before the command line is
#  even parsed.
#
#  Dot-sourcing (rather than Import-Module) is deliberate: it keeps every
#  function in one script scope, so $script:Token / $script:Port /
#  $script:OutFile / $script:RegPath / $script:ModJarName behave exactly
#  as they did when this was a single file.
# =====================================================================
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$script:Token   = $env:MCADB_TOKEN
$script:Port    = 0
$script:OutFile = $null
$script:RegPath = $null
# 客户端加载的那份 jar 的名字。run/mods 里是它，权威 jar（build/libs）也叫它。
$script:ModJarName = 'mcadb-1.0.0.jar'

# 自检脚本（bin/mcadb/selftest.ps1）按这份清单核对「每个模块都被 dot-source 进来了」，
# 顺序即依赖方向（底座 -> 上层）。新增模块必须同时加到这里。
$script:McadbModules = @(
    'json.ps1'      # --json 输出契约 / 版本 / wait-for-device
    'common.ps1'    # 输出 / 注册表 / HTTP 底座
    'help.ps1'      # 三份 usage 文案
    'schema.ps1'    # 子命令自述（help --json 的数据源）
    'run-dir.ps1'   # 端口与 run 目录（配置 + options.txt）
    'jar.ps1'       # jar 跟版（只复制，不 rebuild）
    'client.ps1'    # launch / stop 真实 PID
    'cli.ps1'       # 参数解析 + 子命令分发
)

foreach ($mcadbModule in $script:McadbModules) {
    . (Join-Path $PSScriptRoot $mcadbModule)
}

Invoke-McadbMain $args

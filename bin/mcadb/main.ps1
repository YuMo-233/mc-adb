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

# 运行时模块清单只有一个真相源：每个模块首行的 `#@mcadb-module order=<n>` 标记。
# 这里按 order 从小到大自动发现并 dot-source；没有标记的 .ps1（selftest /
# contract-selftest 等测试辅助、以及入口 main.ps1 自己）不是运行时模块，
# 既不加载也不登记，所以不存在「中央清单 vs 磁盘文件」的第二真相源，
# 也不需要任何硬编码排除名单。order 即依赖方向（底座 -> 上层）。
$script:McadbModules = @()
foreach ($mcadbFile in @(Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.ps1' -File)) {
    $mcadbHead = ''
    $mcadbReader = New-Object IO.StreamReader($mcadbFile.FullName, [Text.Encoding]::UTF8)
    try { $mcadbHead = $mcadbReader.ReadLine() } finally { $mcadbReader.Dispose() }
    if ($mcadbHead -match '^#@mcadb-module\s+order=(\d+)') {
        $script:McadbModules += [pscustomobject]@{ Order = [int]$Matches[1]; Name = [string]$mcadbFile.Name }
    }
}
$script:McadbModules = @($script:McadbModules | Sort-Object Order | ForEach-Object { $_.Name })

foreach ($mcadbModule in $script:McadbModules) {
    . (Join-Path $PSScriptRoot $mcadbModule)
}

Invoke-McadbMain $args

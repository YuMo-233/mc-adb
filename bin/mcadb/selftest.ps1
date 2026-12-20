# =====================================================================
#  selftest.ps1 - mcadb 拆分后的结构自检（不需要真起客户端）
# =====================================================================
#  Usage:   powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb/selftest.ps1
#  Exit 0 = 全部通过；1 = 有断言失败（打印 expect vs actual）。
#
#  #    1) 运行时模块清单只有一个真相源：每个运行时模块首行写 `#@mcadb-module order=<n>`，
#       main.ps1 扫目录按 order 排序 dot-source；没标记的只能是入口 main.ps1 或测试辅助（*test*.ps1）。
#       新增运行时模块忘了写标记（或两个模块 order 撞了）会红；测试辅助文件不用登记。
#    2) 所有模块能被 dot-source 进来，且每个函数都真的定义好了（另起进程验，模块里
#       顶层如果混进了可执行代码/exit，这里直接炸）。
#    3) 拆分前的函数清单一个都不少（搬完家没把函数弄丢）。
#    4) 编码约束：.ps1 必须带 UTF-8 BOM（PowerShell 5.1 没有 BOM 就按 ANSI 读，中文全乱），
#       bin/mcadb.cmd 必须是纯 ASCII + CRLF，且入口 < 60 行。
# =====================================================================

$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

$script:Dir  = $PSScriptRoot
$script:Bin  = Split-Path -Parent $PSScriptRoot
$script:Entry = Join-Path $script:Bin 'mcadb.cmd'
$script:Checks = 0
$script:Bad = @()
$script:BadGroups = @()
$script:Group = ''
$script:GroupBad = 0

function Begin-Test([string]$Name) {
    $script:Group = $Name
    $script:GroupBad = 0
    Write-Host ''
    Write-Host ("== " + $Name)
}

function End-Test {
    if ($script:GroupBad -eq 0) { Write-Host ("   OK  " + $script:Group) }
    else {
        Write-Host ("   FAIL " + $script:Group + "  (" + $script:GroupBad + " bad)")
        $script:BadGroups += $script:Group
    }
}

function Check([string]$What, [bool]$Ok, [string]$Expected) {
    $script:Checks++
    if ($Ok) {
        Write-Host ("   ok   " + $What)
    } else {
        $script:GroupBad++
        $script:Bad += ($script:Group + ": " + $What + " (expected " + $Expected + ")")
        Write-Host ("   FAIL " + $What + "   expected " + $Expected)
    }
}

# ---- 1) 模块清单：main.ps1 登记的 vs 目录里真实存在的 -------------------

Begin-Test 'M1 module inventory'
$mainPath = Join-Path $script:Dir 'main.ps1'
Check 'main.ps1 exists' ([IO.File]::Exists($mainPath)) 'bin/mcadb/main.ps1'

$mainText = ''
if ([IO.File]::Exists($mainPath)) {
    $mainText = [IO.File]::ReadAllText($mainPath, [Text.Encoding]::UTF8)
}

# 运行时模块的唯一真相源 = 每个文件首行的 `#@mcadb-module order=<n>` 标记
# （和 main.ps1 的加载规则一致）。这里不比对任何中央清单：没有标记的 .ps1
# 就不是运行时模块，新增测试辅助脚本只要带 test 命名就不会让自检变红。
$declared = @()
foreach ($f in [IO.Directory]::GetFiles($script:Dir, '*.ps1')) {
    $leaf = [IO.Path]::GetFileName($f)
    $head = ''
    $rd = New-Object IO.StreamReader($f, [Text.Encoding]::UTF8)
    try { $head = $rd.ReadLine() } finally { $rd.Dispose() }
    if ($head -match '^#@mcadb-module\s+order=(\d+)') {
        $declared += [pscustomobject]@{ Name = $leaf; Order = [int]$Matches[1] }
    }
}
$declared = @($declared | Sort-Object Order)
$registered = @($declared | ForEach-Object { $_.Name })

Check 'at least 2 modules declare a #@mcadb-module order marker' ($declared.Count -ge 2) ('>=2, got ' + $declared.Count)
Check 'module order values are unique (no two modules load at the same position)' (($declared | ForEach-Object { $_.Order } | Sort-Object -Unique).Count -eq $declared.Count) 'all order values distinct'
foreach ($d in $declared) {
    Check ("module " + $d.Name + " exists on disk (declared order " + $d.Order + ")") ([IO.File]::Exists((Join-Path $script:Dir $d.Name))) 'file present'
}

# 没打标记的 .ps1 只能是入口 main.ps1 或测试/验收辅助（文件名带 test，
# 或验收脚本 golden-semantics.ps1）：它们不会被 main.ps1 加载，也不需要登记进任何清单。
foreach ($f in [IO.Directory]::GetFiles($script:Dir, '*.ps1')) {
    $leaf = [IO.Path]::GetFileName($f)
    if ($registered -contains $leaf) { continue }
    $isEntry = ($leaf -eq 'main.ps1')
    $isTest = ($leaf -match '(?i)test') -or ($leaf -eq 'golden-semantics.ps1')
    Check ("unmarked " + $leaf + " is the entry point or a test/acceptance helper") ($isEntry -or $isTest) 'main.ps1, *test*.ps1 or golden-semantics.ps1'
}

# main.ps1 里不能又冒出一份字面量模块清单（那就是第二个真相源）。
Check 'main.ps1 does not hardcode a module name list' (-not ($mainText -match "(?m)^\s*'[A-Za-z0-9_.-]+\.ps1'\s*(#|$)")) 'no literal .ps1 list in main.ps1'
Check 'main.ps1 discovers modules from #@mcadb-module markers' ($mainText -match '#@mcadb-module') 'marker-based discovery'
End-Test

# ---- 2) 每个模块的函数清单（静态解析）+ 3) 拆分前的函数一个都不少 ---------

Begin-Test 'M2 exported function inventory'
$perModule = [ordered]@{}
$allFunctions = @()
foreach ($leaf in $registered) {
    $p = Join-Path $script:Dir $leaf
    if (-not [IO.File]::Exists($p)) { continue }
    $txt = [IO.File]::ReadAllText($p, [Text.Encoding]::UTF8)
    $names = @()
    # 允许 Err 这种没有连字符的名字（PowerShell 约定是 Verb-Noun，但 Err 是历史遗留）。
    foreach ($m in [regex]::Matches($txt, '(?m)^function\s+([A-Za-z][A-Za-z0-9]*(?:-[A-Za-z0-9]+)?)\s*[\(\{]')) {
        $names += $m.Groups[1].Value
    }
    $names = @($names | Sort-Object -Unique)
    $perModule[$leaf] = $names
    $allFunctions += $names
}
$allFunctions = @($allFunctions | Sort-Object -Unique)

Write-Host ''
Write-Host '   --- functions per module ---'
foreach ($leaf in $perModule.Keys) {
    Write-Host ("   " + $leaf + "  (" + $perModule[$leaf].Count + " functions)")
    foreach ($fn in $perModule[$leaf]) { Write-Host ("       " + $fn) }
}
Write-Host ("   total: " + $allFunctions.Count + " functions in " + $perModule.Count + " modules")
Write-Host ''

# 拆分前（单文件 960 行）里存在的全部函数。一个都不能少。
$expected = @(
    'Err'
    'Show-Help'
    'Get-RegPath'
    'Get-Instances'
    'Out-Json'
    'Handle-Response'
    'Invoke-Api'
    'Resolve-Instance'
    'Show-LaunchHelp'
    'Show-StopHelp'
    'Get-FullPath'
    'Resolve-ProjectDir'
    'Test-ProcessAlive'
    'Get-ProcessCommandLine'
    'Test-Health'
    'ConvertTo-PortNumber'
    'Read-TextFile'
    'Write-TextFileAtomic'
    'Split-KeepEol'
    'Get-LineBody'
    'Get-ConfigString'
    'Get-ConfigPort'
    'Replace-TomlValue'
    'Set-ConfigPort'
    'Set-OptionsOnboard'
    'Find-SyncModJarScript'
    'Invoke-SyncModJar'
    'Get-Md5OfFile'
    'Resolve-AuthoritativeJar'
    'Invoke-JarFreshnessCheck'
    'Read-LaunchRecord'
    'Write-LaunchRecord'
    'Invoke-Launch'
    'Invoke-Stop'
    'Invoke-McadbMain'
)
foreach ($fn in $expected) {
    Check ("function " + $fn + " still defined") ($allFunctions -contains $fn) 'present'
}
End-Test

# ---- 4) 运行时：真能 dot-source，且每个函数都解析得到 --------------------

Begin-Test 'M3 dot-source and resolve in a child process'
$probe = Join-Path ([IO.Path]::GetTempPath()) ('mcadb-selftest-' + [guid]::NewGuid().ToString('N') + '.ps1')
$lines = @()
$lines += '$ErrorActionPreference = ''Stop'''
$lines += 'try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }'
foreach ($leaf in $registered) {
    $lines += ('. ''' + (Join-Path $script:Dir $leaf) + '''')
}
$lines += 'try {'
$lines += '    $missing = @()'
foreach ($fn in $expected) {
    $lines += ('    if (-not (Get-Command ' + $fn + ' -CommandType Function -ErrorAction SilentlyContinue)) { $missing += ''' + $fn + ''' }')
}
$lines += '    if ($missing.Count -gt 0) { Write-Output ("MISSING " + ($missing -join ",")); exit 1 }'
$lines += '    Write-Output ("RESOLVED " + ' + $expected.Count + ')'
$lines += '    exit 0'
$lines += '} catch { Write-Output ("THREW " + $_.Exception.Message); exit 1 }'
[IO.File]::WriteAllText($probe, ($lines -join "`r`n"), (New-Object Text.UTF8Encoding($true)))

try {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File $probe 2>&1
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $prev }
    $text = (@($out) | ForEach-Object { if ($null -eq $_) { '' } else { [string]$_ } }) -join "`n"
    Check 'child process exits 0 (modules dot-source cleanly)' ($code -eq 0) ('exit 0, got ' + $code + ' / ' + $text)
    Check 'every function resolves as a Function' ($text -match ('RESOLVED ' + $expected.Count)) ('RESOLVED ' + $expected.Count)
} finally {
    if ([IO.File]::Exists($probe)) { [IO.File]::Delete($probe) }
}
End-Test

# ---- 5) 编码与入口体积 -------------------------------------------------

Begin-Test 'M4 encoding and entry size'
foreach ($leaf in $registered) {
    $p = Join-Path $script:Dir $leaf
    if (-not [IO.File]::Exists($p)) { continue }
    $b = [IO.File]::ReadAllBytes($p)
    $hasBom = ($b.Length -ge 3 -and $b[0] -eq 0xEF -and $b[1] -eq 0xBB -and $b[2] -eq 0xBF)
    Check ($leaf + ' starts with a UTF-8 BOM') $hasBom 'EF BB BF'
}
$entryBytes = [IO.File]::ReadAllBytes($mainPath)
Check 'main.ps1 starts with a UTF-8 BOM' (($entryBytes.Length -ge 3) -and $entryBytes[0] -eq 0xEF -and $entryBytes[1] -eq 0xBB -and $entryBytes[2] -eq 0xBF) 'EF BB BF'

Check 'bin/mcadb.cmd exists' ([IO.File]::Exists($script:Entry)) 'bin/mcadb.cmd'
if ([IO.File]::Exists($script:Entry)) {
    $raw = [IO.File]::ReadAllText($script:Entry)
    $nonAscii = @($raw.ToCharArray() | Where-Object { [int]$_ -gt 127 })
    Check 'bin/mcadb.cmd is pure ASCII' ($nonAscii.Count -eq 0) ('0 non-ASCII chars, got ' + $nonAscii.Count)
    $lfOnly = [regex]::Matches($raw, "(?<!`r)`n").Count
    Check 'bin/mcadb.cmd uses CRLF only' ($lfOnly -eq 0) ('0 bare LF, got ' + $lfOnly)
    $entryLines = @([IO.File]::ReadAllLines($script:Entry)).Count
    Check ('bin/mcadb.cmd is under 60 lines (actual ' + $entryLines + ')') ($entryLines -lt 60) '< 60'
}
End-Test

# ---- 5) 子命令清单：schema（唯一来源）vs cli 分发 -----------------------

Begin-Test 'M5 command catalog (schema <-> cli dispatch)'
$schemaText = [IO.File]::ReadAllText((Join-Path $script:Dir 'schema.ps1'), [Text.Encoding]::UTF8)
$cliText = [IO.File]::ReadAllText((Join-Path $script:Dir 'cli.ps1'), [Text.Encoding]::UTF8)
$helpText = [IO.File]::ReadAllText((Join-Path $script:Dir 'help.ps1'), [Text.Encoding]::UTF8)

$schemaNames = @([regex]::Matches($schemaText, "(?m)^\s*name\s*=\s*'([a-z]+)'") | ForEach-Object { $_.Groups[1].Value })
$switchNames = @([regex]::Matches($cliText, "(?m)^\s{12}'([a-z]+)'\s*\{\s*$") | ForEach-Object { $_.Groups[1].Value })
$passthroughNames = @([regex]::Matches($cliText, "[$]cmd\s+-eq\s+'([a-z]+)'") | ForEach-Object { $_.Groups[1].Value })
$cliNames = @(@($switchNames) + @($passthroughNames) | Sort-Object -Unique)

Check 'schema.ps1 declares at least 8 subcommands' ($schemaNames.Count -ge 8) ('>=8, got ' + $schemaNames.Count)
Check 'cli.ps1 dispatches at least 8 subcommands' ($cliNames.Count -ge 8) ('>=8, got ' + $cliNames.Count)
foreach ($n in $schemaNames) {
    Check ('schema subcommand ' + $n + ' is dispatched by cli.ps1') ($cliNames -contains $n) 'switch case or launch/stop passthrough'
}
foreach ($n in $cliNames) {
    Check ('cli dispatch ' + $n + ' is declared in schema.ps1') ($schemaNames -contains $n) 'schema entry with usage'
}
Check 'schema subcommands are unique' ((@($schemaNames | Sort-Object -Unique)).Count -eq $schemaNames.Count) 'no duplicates'
Check 'help.ps1 renders usage from schema (no hand-copied usage lines)' ((-not ($helpText -match "(?m)^\s*'  mcadb")) -and ($helpText -match 'Get-CommandSchema')) 'Get-CommandSchema, no literal usage rows'
End-Test

# ---- summary -----------------------------------------------------------

Write-Host ''
if ($script:Bad.Count -eq 0) {
    Write-Host ('mcadb selftest: OK ' + $script:Checks + '/' + $script:Checks + ' checks passed')
    exit 0
}
Write-Host ('mcadb selftest: FAILED ' + $script:Bad.Count + ' of ' + $script:Checks + ' checks (bad groups: ' + ($script:BadGroups -join ', ') + ')')
foreach ($b in $script:Bad) { Write-Host ('  - ' + $b) }
exit 1

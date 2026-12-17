param(
    [string]$Root = '',
    [switch]$AsJson
)
$ErrorActionPreference = 'Stop'
try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { }

if ([string]::IsNullOrWhiteSpace($Root)) {
    $here = $PSScriptRoot
    if (-not $here) { $here = Split-Path -Parent $MyInvocation.MyCommand.Path }
    $Root = (Resolve-Path (Join-Path $here '..\..')).Path
}
$Root = [IO.Path]::GetFullPath($Root)

function RelPath([string]$Full) {
    $r = $Root.TrimEnd('\', '/')
    $p = [IO.Path]::GetFullPath($Full)
    if ($p.Length -gt $r.Length -and $p.Substring(0, $r.Length).ToLowerInvariant() -eq $r.ToLowerInvariant()) {
        $p = $p.Substring($r.Length).TrimStart('\', '/')
    }
    return $p.Replace('\', '/')
}
function Read-TextUtf8([string]$Path) {
    $b = [IO.File]::ReadAllBytes($Path)
    $start = 0
    if ($b.Length -ge 3 -and $b[0] -eq 0xEF -and $b[1] -eq 0xBB -and $b[2] -eq 0xBF) { $start = 3 }
    return [Text.Encoding]::UTF8.GetString($b, $start, $b.Length - $start)
}
function Split-Lines([string]$Text) {
    if ($null -eq $Text) { return @() }
    if ($Text.Length -eq 0) { return @() }
    $arr = @([regex]::Split($Text, "\r\n|\n|\r"))
    if ($arr.Count -gt 0 -and $arr[$arr.Count - 1] -eq '' -and $Text -match '(\r\n|\n|\r)$') {
        $arr = @($arr[0..($arr.Count - 2)])
    }
    return $arr
}
function Add-MapList($Map, [string]$Key, $Value) {
    if (-not $Map.ContainsKey($Key)) { $Map[$Key] = New-Object System.Collections.ArrayList }
    [void]$Map[$Key].Add($Value)
}
function Sorted-Keys($Map) {
    $k = @($Map.Keys)
    if ($k.Count -gt 0) { [Array]::Sort($k, [StringComparer]::Ordinal) }
    return $k
}
function Make-ArrayList {
    $l = New-Object System.Collections.ArrayList
    return ,$l
}

$binDir = Join-Path $Root 'bin'
$modDir = Join-Path $binDir 'mcadb'
$cmdPath = Join-Path $binDir 'mcadb.cmd'

$ps1Files = @()
foreach ($f in [IO.Directory]::GetFiles($modDir, '*.ps1')) { $ps1Files += $f }
$ps1Files = @($ps1Files | Sort-Object { [IO.Path]::GetFileName($_) })
$allFiles = @($cmdPath) + $ps1Files
$relOf = @{}
foreach ($f in $allFiles) { $relOf[$f] = RelPath $f }

$fileStats = Make-ArrayList
$fileLines = @{}
$fileText = @{}
$fileLeaf = @{}
$funcDefs = Make-ArrayList

foreach ($f in $allFiles) {
    $rel = $relOf[$f]
    $text = Read-TextUtf8 $f
    $fileText[$rel] = $text
    $ls = @(Split-Lines $text)
    $fileLines[$rel] = $ls
    $leaf = [IO.Path]::GetFileName($f)
    $fileLeaf[$rel] = $leaf
    $bytes = [IO.File]::ReadAllBytes($f)
    $bom = ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF)
    $nonAscii = 0
    foreach ($b in $bytes) { if ($b -gt 127) { $nonAscii++ } }
    $blank = 0; $comment = 0
    $funcCount = 0
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $ln = $i + 1
        $t = $ls[$i]
        $tr = $t.Trim()
        if ($tr.Length -eq 0) { $blank++; continue }
        $isComment = $false
        if ($tr.StartsWith('#')) { $isComment = $true }
        if ($rel.EndsWith('.cmd') -and $tr.ToLowerInvariant().StartsWith('rem ')) { $isComment = $true }
        if ($isComment) { $comment++; continue }
        if ($rel.EndsWith('.ps1')) {
            $fm = [regex]::Match($t, '^\s*function\s+([A-Za-z][A-Za-z0-9]*(?:-[A-Za-z0-9]+)?)')
            if ($fm.Success) {
                $funcCount++
                [void]$funcDefs.Add([ordered]@{ name = $fm.Groups[1].Value; file = $rel; leaf = $leaf; line = $ln })
            }
        }
    }
    [void]$fileStats.Add([ordered]@{
        path = $rel
        leaf = $leaf
        bytes = $bytes.Length
        lines = $ls.Count
        blank = $blank
        comment = $comment
        code = ($ls.Count - $blank - $comment)
        functions = $funcCount
        bom = $bom
        nonAsciiBytes = $nonAscii
    })
}

$funcByName = @{}
foreach ($fdef in $funcDefs) {
    if (-not $funcByName.ContainsKey($fdef.name)) { $funcByName[$fdef.name] = Make-ArrayList }
    [void]$funcByName[$fdef.name].Add($fdef)
}
$functionNames = @($funcByName.Keys | Sort-Object)

$dupFunctions = Make-ArrayList
foreach ($n in $functionNames) {
    $defs = @($funcByName[$n])
    if ($defs.Count -gt 1) {
        $locs = @($defs | ForEach-Object { $_.file + ':' + $_.line })
        [void]$dupFunctions.Add([ordered]@{ name = $n; count = $defs.Count; locations = $locs })
    }
}

# ---- module inventory ------------------------------------------------------
$mainRel = 'bin/mcadb/main.ps1'
$selftestRel = 'bin/mcadb/selftest.ps1'
# 运行时模块的唯一真相源：每个 .ps1 首行的 #@mcadb-module order=<n> 标记。
# 没有标记的 .ps1（main.ps1 入口、*-selftest.ps1 测试辅助）不是运行时模块，
# 因此不存在「中央清单」可以和磁盘文件对不上，也没有硬编码排除名单。
$registered = Make-ArrayList
$onDiskRule = @()
$allPs1Leaves = @()
$unmarkedLeaves = @()
foreach ($f in $ps1Files) {
    $leaf = [IO.Path]::GetFileName($f)
    $allPs1Leaves += $leaf
    $head = ''
    try {
        $sr = New-Object IO.StreamReader($f, [Text.Encoding]::UTF8)
        try { $head = $sr.ReadLine() } finally { $sr.Dispose() }
    } catch { }
    if ($head -match '^#@mcadb-module\s+order=(\d+)') {
        [void]$registered.Add([ordered]@{ name = $leaf; order = [int]$Matches[1]; location = 'bin/mcadb/' + $leaf + ':1' })
        $onDiskRule += $leaf
    } else {
        $unmarkedLeaves += $leaf
    }
}
$registered = @($registered | Sort-Object { $_.order })
$regNames = @($registered | ForEach-Object { $_.name })
$regOrders = @($registered | ForEach-Object { $_.order })
$dupReg = @($regOrders | Group-Object | Where-Object { $_.Count -gt 1 } | ForEach-Object { 'order=' + $_.Name })
$onDiskRule = @($onDiskRule | Sort-Object)
# 没标记又不是入口、又不是测试辅助的 .ps1 = 忘了打标记的运行时模块（真问题）。
$unregisteredOnDisk = @($unmarkedLeaves | Where-Object { ($_ -ne 'main.ps1') -and ($_ -notmatch '(?i)test') } | Sort-Object)
$missingOnDisk = @($regNames | Where-Object { $onDiskRule -notcontains $_ })

# ---- runtime file set and call graph ---------------------------------------
$runtimeRels = @('bin/mcadb/main.ps1')
foreach ($rn in $regNames) {
    $p = 'bin/mcadb/' + $rn
    if ($fileLines.ContainsKey($p)) { $runtimeRels += $p }
}
$testRels = @($allPs1Leaves | Where-Object { $_ -ne 'main.ps1' -and $regNames -notcontains $_ } | ForEach-Object { 'bin/mcadb/' + $_ })

function Is-CommentLine([string]$t) {
    $tr = $t.TrimStart()
    return ($tr.StartsWith('#'))
}
$defLineMap = @{}
foreach ($fdef in $funcDefs) { $defLineMap[$fdef.file + ':' + $fdef.line] = $true }

$edgeLocs = @{}
$edgeCounts = @{}
$withinCount = 0
$crossCount = 0
$runtimeCallRefs = Make-ArrayList

foreach ($rel in $runtimeRels) {
    if (-not $fileLines.ContainsKey($rel)) { continue }
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        $ln = $i + 1
        if (Is-CommentLine $t) { continue }
        if ($t -match '^\s*function\s+') { continue }
        foreach ($fn in $functionNames) {
            $defs = @($funcByName[$fn])
            $calleeFiles = @($defs | ForEach-Object { $_.file } | Select-Object -Unique)
            $rx = '(?<![A-Za-z0-9_-])' + [regex]::Escape($fn) + '(?![A-Za-z0-9_-])'
            $cnt = [regex]::Matches($t, $rx).Count
            if ($cnt -le 0) { continue }
            foreach ($cf in $calleeFiles) {
                if ($cf -eq $rel) {
                    if (-not ($defLineMap.ContainsKey($rel + ':' + $ln))) { $withinCount += $cnt }
                } else {
                    $key = $rel + '=>' + $cf
                    if (-not $edgeCounts.ContainsKey($key)) {
                        $edgeCounts[$key] = 0
                        $edgeLocs[$key] = Make-ArrayList
                    }
                    $edgeCounts[$key] += $cnt
                    $crossCount += $cnt
                    [void]$edgeLocs[$key].Add($rel + ':' + $ln)
                }
            }
            [void]$runtimeCallRefs.Add([ordered]@{ caller = $rel; line = $ln; callee = $fn; calleeFiles = $calleeFiles; count = $cnt })
        }
    }
}
$edgeKeys = @($edgeCounts.Keys | Sort-Object)
$edges = Make-ArrayList
foreach ($k in $edgeKeys) {
    $parts = $k -split '=>'
    $locs = @($edgeLocs[$k] | Select-Object -Unique)
    [void]$edges.Add([ordered]@{ from = $parts[0]; to = $parts[1]; count = $edgeCounts[$k]; locations = $locs })
}
# module graph outbound/inbound
$outMap = @{}; $inMap = @{}
foreach ($e in $edges) {
    if (-not $outMap.ContainsKey($e.from)) { $outMap[$e.from] = @{ modules = @(); calls = 0 } }
    $outMap[$e.from].calls += $e.count
    if ($outMap[$e.from].modules -notcontains $e.to) { $outMap[$e.from].modules += $e.to }
    if (-not $inMap.ContainsKey($e.to)) { $inMap[$e.to] = @{ modules = @(); calls = 0 } }
    $inMap[$e.to].calls += $e.count
    if ($inMap[$e.to].modules -notcontains $e.from) { $inMap[$e.to].modules += $e.from }
}
$outbound = Make-ArrayList
foreach ($k in @($outMap.Keys | Sort-Object)) {
    $ms = @($outMap[$k].modules | Sort-Object)
    [void]$outbound.Add([ordered]@{ module = $k; distinctTargets = $ms.Count; targets = $ms; calls = $outMap[$k].calls })
}
$inbound = Make-ArrayList
foreach ($k in @($inMap.Keys | Sort-Object)) {
    $ms = @($inMap[$k].modules | Sort-Object)
    [void]$inbound.Add([ordered]@{ module = $k; distinctCallers = $ms.Count; callers = $ms; calls = $inMap[$k].calls })
}
# cycles among runtime files (DFS)
$adj = @{}
foreach ($e in $edges) {
    if (-not $adj.ContainsKey($e.from)) { $adj[$e.from] = Make-ArrayList }
    if (-not $adj[$e.from].Contains($e.to)) { [void]$adj[$e.from].Add($e.to) }
}
$cycles = Make-ArrayList
$seenCycles = @{}
function Visit-Node([string]$node, $stack) {
    [void]$stack.Add($node)
    if ($adj.ContainsKey($node)) {
        foreach ($nx in $adj[$node]) {
            if ($stack.Contains($nx)) {
                $idx = $stack.IndexOf($nx)
                $cyc = @()
                for ($j = $idx; $j -lt $stack.Count; $j++) { $cyc += $stack[$j] }
                $cyc += $nx
                $key = ($cyc -join '->')
                if (-not $seenCycles.ContainsKey($key)) {
                    $seenCycles[$key] = $true
                    [void]$cycles.Add($key)
                }
            } else {
                Visit-Node $nx $stack
            }
        }
    }
    $stack.RemoveAt($stack.Count - 1)
}
foreach ($n in @($adj.Keys | Sort-Object)) {
    $st = Make-ArrayList
    Visit-Node $n $st
}

# hardcoded function references from test scripts
$testFuncRefs = @{}
$runtimeFnNames = @()
foreach ($fn in $functionNames) {
    $defs = @($funcByName[$fn])
    foreach ($d in $defs) { if ($runtimeRels -contains $d.file) { $runtimeFnNames += $fn; break } }
}
foreach ($rel in $testRels) {
    if (-not $fileLines.ContainsKey($rel)) { continue }
    $ls = $fileLines[$rel]
    $refs = Make-ArrayList
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        foreach ($fn in $runtimeFnNames) {
            $rx = '(?<![A-Za-z0-9_-])' + [regex]::Escape($fn) + '(?![A-Za-z0-9_-])'
            if ([regex]::IsMatch($t, $rx)) {
                [void]$refs.Add([ordered]@{ name = $fn; location = $rel + ':' + ($i + 1) })
            }
        }
    }
    $testFuncRefs[$rel] = $refs
}

# ---- shared state ----------------------------------------------------------
$scriptVarMap = @{}
$envVarMap = @{}
$allScanRels = $runtimeRels
foreach ($rel in $allScanRels) {
    if (-not $fileLines.ContainsKey($rel)) { continue }
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        $ln = $i + 1
        $loc = $rel + ':' + $ln
        foreach ($m in [regex]::Matches($t, '\$script:([A-Za-z_][A-Za-z0-9_]*)')) {
            $vn = $m.Groups[1].Value
            if (-not $scriptVarMap.ContainsKey($vn)) {
                $scriptVarMap[$vn] = @{ reads = Make-ArrayList; writes = Make-ArrayList }
            }
            $wr = [regex]::IsMatch($t, '\$script:' + [regex]::Escape($vn) + '\s*(\+=|-=|=)(?!=)')
            if ($wr) { [void]$scriptVarMap[$vn].writes.Add($loc) }
            else { [void]$scriptVarMap[$vn].reads.Add($loc) }
        }
        foreach ($m in [regex]::Matches($t, '\$env:([A-Za-z_][A-Za-z0-9_]*)')) {
            $vn = $m.Groups[1].Value
            if (-not $envVarMap.ContainsKey($vn)) { $envVarMap[$vn] = Make-ArrayList }
            [void]$envVarMap[$vn].Add($loc)
        }
    }
}
$scriptVars = Make-ArrayList
$crossVarNames = @()
foreach ($vn in @($scriptVarMap.Keys | Sort-Object)) {
    $e = $scriptVarMap[$vn]
    $wl = @($e.writes | Sort-Object -Unique)
    $rl = @($e.reads | Sort-Object -Unique)
    $wfiles = @($wl | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
    $rfiles = @($rl | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
    $allFilesTouching = @($wfiles + $rfiles | Sort-Object -Unique)
    if ($allFilesTouching.Count -gt 1) { $crossVarNames += $vn }
    [void]$scriptVars.Add([ordered]@{
        name = $vn
        readSites = $rl.Count
        writeSites = $wl.Count
        readFiles = $rfiles
        writeFiles = $wfiles
        crossModule = ($allFilesTouching.Count -gt 1)
        locations = @($wl + $rl | Sort-Object -Unique)
    })
}
$envVars = Make-ArrayList
foreach ($vn in @($envVarMap.Keys | Sort-Object)) {
    $locs = @($envVarMap[$vn] | Select-Object -Unique)
    $files = @($locs | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
    [void]$envVars.Add([ordered]@{ name = $vn; count = $locs.Count; files = $files; locations = $locs })
}

# ---- endpoints / curl / token index ---------------------------------------
$endpointMap = @{}
$curlSites = Make-ArrayList
$tokenList = @(
    'X-Scaffold-Token', 'mcadb-1.0.0.jar', 'mcadb-common.toml', '.mcadb-launch.json',
    'mcadb-launch.log', 'mcadb-launch.err.log', 'instances.json', 'options.txt',
    'onboardAccessibility:false', 'sync-mod-jar.ps1', 'http://127.0.0.1:',
    'curl.exe', 'Exit-Contract', 'Out-Json', 'Write-JsonOk', 'Write-JsonError',
    'ConvertFrom-Json', 'ConvertTo-Json', '25599', '900', '60',
    '--wait-for-device', '--json', '--project', '--port', '--sync-jar', '--body-file',
    '$script:', 'Get-Instances', 'Get-ConfigString', '1.0.0'
)
$tokenMap = @{}
foreach ($tk in $tokenList) { $tokenMap[$tk] = @{ count = 0; byFile = @{}; locations = Make-ArrayList } }
$allPs1Rels = @($ps1Files | ForEach-Object { RelPath $_ })
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        $ln = $i + 1
        if (Is-CommentLine $t) { continue }
        $loc = $rel + ':' + $ln
        foreach ($m in [regex]::Matches($t, '/api/[A-Za-z0-9_/-]+')) {
            $ep = $m.Value.TrimEnd('/')
            if (-not $endpointMap.ContainsKey($ep)) { $endpointMap[$ep] = @{ count = 0; locations = Make-ArrayList } }
            $endpointMap[$ep].count++
            [void]$endpointMap[$ep].locations.Add($loc)
        }
        if ([regex]::IsMatch($t, 'curl\.exe')) { [void]$curlSites.Add($loc) }
        foreach ($tk in $tokenList) {
            $rx = $null
            if ($tk -match '^[0-9]+$') { $rx = '(?<![0-9])' + [regex]::Escape($tk) + '(?![0-9])' }
            else { $rx = [regex]::Escape($tk) }
            $c = [regex]::Matches($t, $rx).Count
            if ($c -gt 0) {
                $tokenMap[$tk].count += $c
                if (-not $tokenMap[$tk].byFile.ContainsKey($rel)) { $tokenMap[$tk].byFile[$rel] = 0 }
                $tokenMap[$tk].byFile[$rel] += $c
                if (-not $tokenMap[$tk].locations.Contains($loc)) { [void]$tokenMap[$tk].locations.Add($loc) }
            }
        }
    }
}
$endpoints = Make-ArrayList
foreach ($ep in @($endpointMap.Keys | Sort-Object)) {
    [void]$endpoints.Add([ordered]@{
        path = $ep
        count = $endpointMap[$ep].count
        files = @($endpointMap[$ep].locations | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
        locations = @($endpointMap[$ep].locations)
    })
}
$tokensOut = [ordered]@{}
foreach ($tk in $tokenList) {
    $byf = [ordered]@{}
    foreach ($k in @($tokenMap[$tk].byFile.Keys | Sort-Object)) { $byf[$k] = $tokenMap[$tk].byFile[$k] }
    $tokensOut[$tk] = [ordered]@{
        count = $tokenMap[$tk].count
        byFile = $byf
        locations = @($tokenMap[$tk].locations)
    }
}

# ---- quoted literal duplication -------------------------------------------
$litMap = @{}
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        $ln = $i + 1
        $loc = $rel + ':' + $ln
        foreach ($m in [regex]::Matches($t, "'((?:[^']|'')*)'")) {
            $lit = $m.Groups[1].Value.Replace("''", "'")
            if ($lit.Length -lt 4) { continue }
            if ($lit -notmatch '^[A-Za-z0-9_.:/\\-]+$') { continue }
            if (-not $litMap.ContainsKey($lit)) { $litMap[$lit] = @{ count = 0; files = Make-ArrayList; locations = Make-ArrayList } }
            $litMap[$lit].count++
            $f = $loc.Substring(0, $loc.IndexOf(':'))
            if (-not $litMap[$lit].files.Contains($f)) { [void]$litMap[$lit].files.Add($f) }
            [void]$litMap[$lit].locations.Add($loc)
        }
    }
}
$dupLiterals = Make-ArrayList
foreach ($lit in $litMap.Keys) {
    if ($litMap[$lit].files.Count -lt 2) { continue }
    [void]$dupLiterals.Add([ordered]@{
        literal = $lit
        count = $litMap[$lit].count
        fileCount = $litMap[$lit].files.Count
        files = @($litMap[$lit].files | Sort-Object)
        locations = @($litMap[$lit].locations)
    })
}
$dupLiterals = @($dupLiterals | Sort-Object @{ Expression = { $_.count }; Descending = $true }, @{ Expression = { $_.literal }; Descending = $false })

# ---- duplicate normalized lines -------------------------------------------
$lineMap = @{}
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i].Trim()
        if ($t.Length -lt 12) { continue }
        if ($t.StartsWith('#')) { continue }
        if ($t -match '^[-=]{4,}$') { continue }
        if ($t -match '^[\{\}\(\)]+$') { continue }
        $loc = $rel + ':' + ($i + 1)
        if (-not $lineMap.ContainsKey($t)) { $lineMap[$t] = @{ count = 0; files = Make-ArrayList; locations = Make-ArrayList } }
        $lineMap[$t].count++
        $f = $rel
        if (-not $lineMap[$t].files.Contains($f)) { [void]$lineMap[$t].files.Add($f) }
        [void]$lineMap[$t].locations.Add($loc)
    }
}
$dupLines = Make-ArrayList
foreach ($t in $lineMap.Keys) {
    if ($lineMap[$t].files.Count -lt 2) { continue }
    [void]$dupLines.Add([ordered]@{
        line = $t
        count = $lineMap[$t].count
        fileCount = $lineMap[$t].files.Count
        files = @($lineMap[$t].files | Sort-Object)
        locations = @($lineMap[$t].locations)
    })
}
$dupLines = @($dupLines | Sort-Object @{ Expression = { $_.count }; Descending = $true }, @{ Expression = { $_.line }; Descending = $false })

# ---- CLI contract surface -------------------------------------------------
$cliRel = 'bin/mcadb/cli.ps1'
$schemaRel = 'bin/mcadb/schema.ps1'
$helpRel = 'bin/mcadb/help.ps1'
$contractRel = 'bin/mcadb/contract-selftest.ps1'

$cliSwitchItems = Make-ArrayList
$cliPassItems = Make-ArrayList
$cliLines = $fileLines[$cliRel]
for ($i = 0; $i -lt $cliLines.Count; $i++) {
    $t = $cliLines[$i]
    $ln = $i + 1
    $m = [regex]::Match($t, "^\s{8,}'([a-z]+)'\s*\{\s*$")
    if ($m.Success) { [void]$cliSwitchItems.Add([ordered]@{ name = $m.Groups[1].Value; location = $cliRel + ':' + $ln }) }
    foreach ($mm in [regex]::Matches($t, '\$firstArg\s+-eq\s+''([a-z]+)''')) {
        [void]$cliPassItems.Add([ordered]@{ name = $mm.Groups[1].Value; location = $cliRel + ':' + $ln })
    }
    foreach ($mm in [regex]::Matches($t, '\$cmd\s+-eq\s+''([a-z]+)''')) {
        $nm = $mm.Groups[1].Value
        if (-not (@($cliPassItems | ForEach-Object { $_.name }) -contains $nm)) {
            [void]$cliPassItems.Add([ordered]@{ name = $nm; location = $cliRel + ':' + $ln })
        }
    }
}

$schemaLines = $fileLines[$schemaRel]
$schemaItems = Make-ArrayList
$schemaStats = Make-ArrayList
$inCmdSchema = $false
$globalItems = Make-ArrayList
$inGlobalSchema = $false
for ($i = 0; $i -lt $schemaLines.Count; $i++) {
    $t = $schemaLines[$i]
    $ln = $i + 1
    if ($t -match '^function\s+Get-CommandSchema') { $inCmdSchema = $true; $inGlobalSchema = $false; continue }
    if ($t -match '^function\s+Get-GlobalSchema') { $inCmdSchema = $false; $inGlobalSchema = $true; continue }
    if ($inCmdSchema) {
        $m = [regex]::Match($t, "^\s+name\s*=\s*'([a-z]+)'\s*$")
        if ($m.Success) {
            [void]$schemaItems.Add([ordered]@{ name = $m.Groups[1].Value; location = $schemaRel + ':' + $ln })
            [void]$schemaStats.Add([ordered]@{ name = $m.Groups[1].Value; location = $schemaRel + ':' + $ln; paramCount = 0; dataFieldCount = 0 })
        }
    }
    if ($inGlobalSchema) {
        $gm = [regex]::Match($t, "\[ordered\]@\{\s*name\s*=\s*'([^']+)'")
        if ($gm.Success) { [void]$globalItems.Add([ordered]@{ name = $gm.Groups[1].Value; location = $schemaRel + ':' + $ln }) }
    }
}
# per-command param/data counts by slicing between command name lines
for ($c = 0; $c -lt $schemaStats.Count; $c++) {
    $startLine = [int]($schemaStats[$c].location.Split(':')[1])
    $endLine = $schemaLines.Count
    if ($c + 1 -lt $schemaStats.Count) { $endLine = [int]($schemaStats[$c + 1].location.Split(':')[1]) - 1 }
    $inParams = $false; $inData = $false
    $pc = 0; $dc = 0
    for ($ln = $startLine; $ln -le $endLine; $ln++) {
        $t = $schemaLines[$ln - 1]
        if ($t -match '^\s+params\s*=\s*@\(') { $inParams = $true; $inData = $false; continue }
        if ($t -match '^\s+data\s*=\s*\[ordered\]@\{(.*)$') {
            $inParams = $false
            $rest = $Matches[1]
            $inline = [regex]::Matches($rest, '[A-Za-z_][A-Za-z0-9_]*\s*=')
            $dc += $inline.Count
            if ($rest -match '\}') { $inData = $false } else { $inData = $true }
            continue
        }
        if ($t -match '^\s+exits\s*=') { $inParams = $false; $inData = $false; continue }
        if ($inParams -and $t -match '\[ordered\]@\{\s*name\s*=') { $pc++ }
        if ($inData) {
            if ($t -match '^\s*\}') { $inData = $false; continue }
            if ($t -match '^\s+[A-Za-z_][A-Za-z0-9_]*\s*=') { $dc++ }
        }
    }
    $schemaStats[$c].paramCount = $pc
    $schemaStats[$c].dataFieldCount = $dc
}

# contract-selftest.ps1 不再手抄命令名单：它 dot-source schema.ps1 后按
# Get-CommandNames 校验 CLI 输出。所以「契约侧命令集」= schema 的命令集；
# 是否又冒出一份字面量名单，由上面对全文的 commandArrayItems 检查兜底。
$contractLines = $fileLines[$contractRel]
$contractItems = Make-ArrayList
$contractExpectedLine = 0
foreach ($sc in @($schemaItems)) {
    [void]$contractItems.Add([ordered]@{ name = $sc.name; location = 'schema.ps1(derived via Get-CommandNames)' })
}
for ($i = 0; $i -lt $contractLines.Count; $i++) {
    if ($contractLines[$i] -match 'Get-CommandNames') { $contractExpectedLine = $i + 1; break }
}

# help 的用法行已经由 schema 渲染（help.ps1 里不再有手抄的 '  mcadb ... 字面量），
# 所以这里跑真入口拿真实输出再对拍 —— 比静态扫字面量更接近用户看到的东西。
$helpItems = Make-ArrayList
try {
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $helpOut = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Root 'bin/mcadb/main.ps1') help 2>&1
    } finally { $ErrorActionPreference = $prevEap }
    foreach ($hl in @($helpOut)) {
        $m = [regex]::Match([string]$hl, '^\s+mcadb(?:\s+\[-s <id>\])?\s+([a-z]+)')
        if ($m.Success) { [void]$helpItems.Add([ordered]@{ name = $m.Groups[1].Value; location = 'bin/mcadb/help.ps1(rendered)' }) }
    }
} catch { }
$cliAllNames = @($cliSwitchItems | ForEach-Object { $_.name }) + @($cliPassItems | ForEach-Object { $_.name })
$cliAllNames = @($cliAllNames | Sort-Object -Unique)
$schemaNames = @($schemaItems | ForEach-Object { $_.name } | Sort-Object -Unique)
$contractNames = @($contractItems | ForEach-Object { $_.name } | Sort-Object -Unique)
$helpNames = @($helpItems | ForEach-Object { $_.name } | Sort-Object -Unique)
# lines that embed 4 or more schema command names as literals (hardcoded command lists)
$commandArrayItems = @()
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i].Trim()
        if ($t.StartsWith('#')) { continue }
        $hit = @()
        foreach ($n in $schemaNames) {
            if ($t -match ("'" + [regex]::Escape($n) + "'")) { $hit += $n }
        }
        if ($hit.Count -ge 4) {
            $commandArrayItems += [ordered]@{ location = ($rel + ':' + ($i + 1)); count = $hit.Count; commands = @($hit | Sort-Object) }
        }
    }
}
function Diff-Sets($A, $B) {
    return @($A | Where-Object { $B -notcontains $_ } | Sort-Object)
}

# flags parsed per file
$flagMap = @{}
foreach ($rel in @($cliRel, 'bin/mcadb/client.ps1')) {
    if (-not $fileLines.ContainsKey($rel)) { continue }
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        foreach ($m in [regex]::Matches($t, "(?:-eq|-like)\s+'(-{1,2}[A-Za-z0-9?][A-Za-z0-9-]*)'")) {
            $fl = $m.Groups[1].Value
            if (-not $flagMap.ContainsKey($fl)) { $flagMap[$fl] = Make-ArrayList }
            [void]$flagMap[$fl].Add($rel + ':' + ($i + 1))
        }
    }
}
$flagItems = Make-ArrayList
foreach ($fl in @($flagMap.Keys | Sort-Object)) {
    $locs = @($flagMap[$fl] | Select-Object -Unique)
    $files = @($locs | ForEach-Object { $_.Substring(0, $_.IndexOf(':')) } | Sort-Object -Unique)
    [void]$flagItems.Add([ordered]@{ flag = $fl; count = $locs.Count; files = $files; locations = $locs })
}

# exit contract calls
$exitMap = @{}
$exitByFile = @{}
$exitCalls = 0
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        foreach ($m in [regex]::Matches($t, "Exit-Contract\s+(\d+)\s+'([A-Z0-9_]+)'")) {
            $code = $m.Groups[2].Value
            $exitCalls++
            if (-not $exitByFile.ContainsKey($rel)) { $exitByFile[$rel] = 0 }
            $exitByFile[$rel]++
            if (-not $exitMap.ContainsKey($code)) { $exitMap[$code] = @{ count = 0; locations = Make-ArrayList; exitCodes = @() } }
            $exitMap[$code].count++
            [void]$exitMap[$code].locations.Add($rel + ':' + ($i + 1))
            $ec = [int]$m.Groups[1].Value
            if ($exitMap[$code].exitCodes -notcontains $ec) { $exitMap[$code].exitCodes += $ec }
        }
    }
}
$exitCodes = Make-ArrayList
foreach ($code in @($exitMap.Keys | Sort-Object)) {
    [void]$exitCodes.Add([ordered]@{
        code = $code
        count = $exitMap[$code].count
        exitCodes = @($exitMap[$code].exitCodes | Sort-Object)
        locations = @($exitMap[$code].locations)
    })
}
$exitByFileOut = [ordered]@{}
foreach ($k in @($exitByFile.Keys | Sort-Object)) { $exitByFileOut[$k] = $exitByFile[$k] }

# output writers per file
$outputWriters = Make-ArrayList
foreach ($rel in $allPs1Rels) {
    $ls = $fileLines[$rel]
    $c1 = 0; $c2 = 0; $c3 = 0; $c4 = 0
    for ($i = 0; $i -lt $ls.Count; $i++) {
        $t = $ls[$i]
        if (Is-CommentLine $t) { continue }
        $c1 += [regex]::Matches($t, '\[Console\]::Out\.WriteLine').Count
        $c2 += [regex]::Matches($t, '\[Console\]::Error\.WriteLine').Count
        $c3 += [regex]::Matches($t, 'Write-Host').Count
        $c4 += [regex]::Matches($t, 'Write-Note').Count
    }
    [void]$outputWriters.Add([ordered]@{ file = $rel; consoleOut = $c1; consoleErr = $c2; writeHost = $c3; writeNote = $c4 })
}

# JSON/HTTP helper call counts
$helperCounts = [ordered]@{}
foreach ($h in @('Write-JsonOk', 'Out-Json', 'Write-JsonError', 'Handle-Response', 'Invoke-Api', 'ConvertFrom-Json', 'ConvertTo-Json')) {
    $byf = [ordered]@{}
    $tot = 0
    foreach ($rel in $allPs1Rels) {
        $ls = $fileLines[$rel]
        $c = 0
        for ($i = 0; $i -lt $ls.Count; $i++) {
            $t = $ls[$i]
            if (Is-CommentLine $t) { continue }
            $c += [regex]::Matches($t, [regex]::Escape($h) + '(?![A-Za-z0-9-])').Count
        }
        if ($c -gt 0) { $byf[$rel] = $c; $tot += $c }
    }
    $helperCounts[$h] = [ordered]@{ total = $tot; byFile = $byf }
}

# ---- assemble --------------------------------------------------------------
$totalLines = 0; $totalBytes = 0; $totalFuncs = 0
foreach ($fs in $fileStats) { $totalLines += $fs.lines; $totalBytes += $fs.bytes; $totalFuncs += $fs.functions }
$runtimeFunctionCount = 0
foreach ($fd in $funcDefs) { if ($runtimeRels -contains $fd.file) { $runtimeFunctionCount++ } }

$result = [ordered]@{
    schema = 'mcadb-audit/1'
    scope = [ordered]@{
        fileCount = $allFiles.Count
        ps1Count = $allPs1Rels.Count
        runtimeFileCount = $runtimeRels.Count
        testFileCount = $testRels.Count
        totalLines = $totalLines
        totalBytes = $totalBytes
        totalFunctions = $totalFuncs
        runtimeFunctions = $runtimeFunctionCount
    }
    files = @($fileStats)
    functions = [ordered]@{
        total = $funcDefs.Count
        runtimeTotal = $runtimeFunctionCount
        names = $functionNames
        duplicates = @($dupFunctions)
    }
    modules = [ordered]@{
        registeredCount = $registered.Count
        registered = @($registered)
        ruleOnDiskCount = $onDiskRule.Count
        ruleOnDisk = $onDiskRule
        allPs1OnDisk = $allPs1Leaves
        unregisteredOnDisk = $unregisteredOnDisk
        missingRegisteredOnDisk = $missingOnDisk
        duplicateRegistrations = $dupReg
        selftestRulePass = (($unregisteredOnDisk.Count -eq 0) -and ($missingOnDisk.Count -eq 0) -and ($dupReg.Count -eq 0))
    }
    coupling = [ordered]@{
        crossModuleCalls = $crossCount
        withinModuleCalls = $withinCount
        edgeCount = $edges.Count
        edges = @($edges)
        outbound = @($outbound)
        inbound = @($inbound)
        cycles = @($cycles)
        testFunctionReferences = [ordered]@{
            total = (@($testFuncRefs.Keys | ForEach-Object { $testFuncRefs[$_].Count }) | Measure-Object -Sum).Sum
            byFile = [ordered]@{}
            details = $testFuncRefs
        }
    }
    sharedState = [ordered]@{
        scriptVarCount = $scriptVars.Count
        crossModuleVarCount = $crossVarNames.Count
        crossModuleVars = $crossVarNames
        scriptVars = @($scriptVars)
        envVarCount = $envVars.Count
        envVars = @($envVars)
    }
    cliContract = [ordered]@{
        commandSets = [ordered]@{
            cliSwitchCount = $cliSwitchItems.Count
            cliSwitch = @($cliSwitchItems)
            cliPassthroughCount = $cliPassItems.Count
            cliPassthrough = @($cliPassItems)
            cliAllCount = $cliAllNames.Count
            cliAll = $cliAllNames
            schemaCount = $schemaNames.Count
            schema = $schemaNames
            contractSelftestCount = $contractNames.Count
            contractSelftestLine = $contractExpectedLine
            contractSelftest = $contractNames
            helpUsageLineCount = $helpItems.Count
            helpUsageDistinctCount = $helpNames.Count
            helpUsage = $helpNames
            helpUsageLines = @($helpItems)
            commandArrays = @($commandArrayItems)
            missingInCli = @(Diff-Sets $schemaNames $cliAllNames)
            extraInCli = @(Diff-Sets $cliAllNames $schemaNames)
            missingInContract = @(Diff-Sets $schemaNames $contractNames)
            extraInContract = @(Diff-Sets $contractNames $schemaNames)
            missingInHelp = @(Diff-Sets $schemaNames $helpNames)
            extraInHelp = @(Diff-Sets $helpNames $schemaNames)
        }
        schemaStats = [ordered]@{
            commandCount = $schemaStats.Count
            totalParams = (@($schemaStats | ForEach-Object { $_.paramCount }) | Measure-Object -Sum).Sum
            totalDataFields = (@($schemaStats | ForEach-Object { $_.dataFieldCount }) | Measure-Object -Sum).Sum
            commands = @($schemaStats)
        }
        globalOptions = [ordered]@{
            count = $globalItems.Count
            items = @($globalItems)
        }
        flagBranches = @($flagItems)
        exitContract = [ordered]@{
            totalCalls = $exitCalls
            distinctCodes = $exitCodes.Count
            byFile = $exitByFileOut
            codes = @($exitCodes)
        }
        helperCounts = $helperCounts
        outputWriters = @($outputWriters)
    }
    http = [ordered]@{
        curlSiteCount = $curlSites.Count
        curlSites = @($curlSites)
        endpointCount = $endpoints.Count
        endpoints = @($endpoints)
    }
    tokens = $tokensOut
    duplicateLiterals = @($dupLiterals)
    duplicateLines = @($dupLines)
}
$result.coupling.testFunctionReferences.byFile = [ordered]@{}
foreach ($k in @($testFuncRefs.Keys | Sort-Object)) { $result.coupling.testFunctionReferences.byFile[$k] = $testFuncRefs[$k].Count }

# ---- landmarks: hardcoded registries / consistency claims ------------------
$land = [ordered]@{}
$selfLs = $fileLines['bin/mcadb/selftest.ps1']
$expStart = 0; $expEnd = 0; $expCount = 0
$inExp = $false
for ($i = 0; $i -lt $selfLs.Count; $i++) {
    $t = $selfLs[$i]
    if ($t -match 'is registered in main\.ps1') { $land.selftestInventoryCheck = 'bin/mcadb/selftest.ps1:' + ($i + 1) }
    if ($t -match "[$]leaf -eq 'main\.ps1'") { $land.selftestModuleExclude = 'bin/mcadb/selftest.ps1:' + ($i + 1) }
    if ($t -match '[$]expected\s*=\s*@\(') { $expStart = $i + 1; $inExp = $true; continue }
    if ($inExp) {
        if ($t -match '^\s*\)\s*$') { $expEnd = $i + 1; $inExp = $false; continue }
        foreach ($mm in [regex]::Matches($t, "'([A-Za-z][A-Za-z0-9-]*)'")) { $expCount++ }
    }
}
$land.selftestExpectedFunctions = [ordered]@{ start = $expStart; end = $expEnd; count = $expCount; location = 'bin/mcadb/selftest.ps1:' + $expStart }
$conLs = $fileLines['bin/mcadb/contract-selftest.ps1']
for ($i = 0; $i -lt $conLs.Count; $i++) {
    $t = $conLs[$i]
    if ($t -match '[$]names\.Count\s+-ge\s+8') { $land.contractNameCountCheck = 'bin/mcadb/contract-selftest.ps1:' + ($i + 1) }
    if ($t -match 'foreach\s*\([$]n\s+in\s+@\(') { $land.contractCommandList = 'bin/mcadb/contract-selftest.ps1:' + ($i + 1) }
}
$schLs = $fileLines['bin/mcadb/schema.ps1']
for ($i = 0; $i -lt [Math]::Min(20, $schLs.Count); $i++) {
    if ($schLs[$i] -match '^\s*#' -and $schLs[$i] -match 'cli\.ps1') {
        $land.schemaConsistencyClaim = 'bin/mcadb/schema.ps1:' + $i + '-' + ($i + 1)
    }
}
$result.landmarks = $land

function J($arr) {
    $a = @($arr)
    if ($a.Count -eq 0) { return '-' }
    return ($a -join ',')
}
function Out-Line([string]$s) { [Console]::Out.WriteLine($s) }

function Write-AuditText($r) {
    $sc = $r.scope
    Out-Line 'mcadb audit v1 (default text output; -AsJson for the same data as JSON)'
    Out-Line ''
    Out-Line '== scope =='
    Out-Line ("files={0} ps1={1} runtime={2} test={3} totalLines={4} totalBytes={5} totalFunctions={6} runtimeFunctions={7}" -f $sc.fileCount, $sc.ps1Count, $sc.runtimeFileCount, $sc.testFileCount, $sc.totalLines, $sc.totalBytes, $sc.totalFunctions, $sc.runtimeFunctions)
    Out-Line ''
    Out-Line '== files =='
    Out-Line 'path | lines | code | blank | comment | bytes | funcs | bom | nonAsciiBytes'
    foreach ($f in @($r.files)) {
        Out-Line ("{0} | {1} | {2} | {3} | {4} | {5} | {6} | {7} | {8}" -f $f.path, $f.lines, $f.code, $f.blank, $f.comment, $f.bytes, $f.functions, $f.bom, $f.nonAsciiBytes)
    }
    Out-Line ''
    $m = $r.modules
    Out-Line '== modules =='
    Out-Line ("registered={0} ruleOnDisk={1} unregisteredOnDisk={2} missingRegisteredOnDisk={3} duplicates={4} selftestRulePass={5}" -f $m.registeredCount, $m.ruleOnDiskCount, (J $m.unregisteredOnDisk), (J $m.missingRegisteredOnDisk), (J $m.duplicateRegistrations), $m.selftestRulePass)
    foreach ($it in @($m.registered)) { Out-Line ("registered: {0} at {1}" -f $it.name, $it.location) }
    Out-Line ("ruleOnDisk: " + (J $m.ruleOnDisk))
    Out-Line ("allPs1OnDisk: " + (J $m.allPs1OnDisk))
    $lm = $r.landmarks
    Out-Line ("landmark selftestModuleExclude = {0}" -f $lm.selftestModuleExclude)
    Out-Line ("landmark selftestInventoryCheck = {0}" -f $lm.selftestInventoryCheck)
    Out-Line ("landmark selftestExpectedFunctions = {0} (lines {1}-{2}, count={3})" -f $lm.selftestExpectedFunctions.location, $lm.selftestExpectedFunctions.start, $lm.selftestExpectedFunctions.end, $lm.selftestExpectedFunctions.count)
    Out-Line ("landmark contractNameCountCheck = {0}" -f $lm.contractNameCountCheck)
    Out-Line ("landmark contractCommandList = {0}" -f $lm.contractCommandList)
    Out-Line ("landmark schemaConsistencyClaim = {0}" -f $lm.schemaConsistencyClaim)
    Out-Line ''
    Out-Line '== functions =='
    $fn = $r.functions
    Out-Line ("total={0} runtime={1} duplicateNames={2}" -f $fn.total, $fn.runtimeTotal, @($fn.duplicates).Count)
    $tf = $r.coupling.testFunctionReferences
    Out-Line ("testReferencesToRuntimeFunctions total={0} byFile={1}" -f $tf.total, ((@($tf.byFile.Keys | ForEach-Object { $_ + ':' + $tf.byFile[$_] })) -join ' '))
    Out-Line ''
    $cp = $r.coupling
    Out-Line '== coupling =='
    Out-Line ("crossModuleCalls={0} withinModuleCalls={1} edges={2} simpleCycles={3}" -f $cp.crossModuleCalls, $cp.withinModuleCalls, $cp.edgeCount, @($cp.cycles).Count)
    Out-Line 'outbound:'
    foreach ($o in @($cp.outbound)) { Out-Line ("  {0} targets={1} calls={2} -> {3}" -f $o.module, $o.distinctTargets, $o.calls, (J $o.targets)) }
    Out-Line 'inbound:'
    foreach ($o in @($cp.inbound)) { Out-Line ("  {0} callers={1} calls={2} <- {3}" -f $o.module, $o.distinctCallers, $o.calls, (J $o.callers)) }
    Out-Line 'edges:'
    foreach ($e in @($cp.edges)) { Out-Line ("  {0} -> {1} calls={2} locations={3}" -f $e.from, $e.to, $e.count, (J $e.locations)) }
    Out-Line 'cycles:'
    foreach ($c in @($cp.cycles)) { Out-Line ("  " + $c) }
    Out-Line ''
    $sh = $r.sharedState
    Out-Line '== sharedState =='
    Out-Line ("scriptVars={0} crossModuleVars={1} envVars={2}" -f $sh.scriptVarCount, $sh.crossModuleVarCount, $sh.envVarCount)
    Out-Line ("crossModuleVarNames=" + (J $sh.crossModuleVars))
    foreach ($v in @($sh.scriptVars)) {
        Out-Line ("var {0} crossModule={1} reads={2} writes={3} readFiles={4} writeFiles={5} locations={6}" -f $v.name, $v.crossModule, $v.readSites, $v.writeSites, (J $v.readFiles), (J $v.writeFiles), (J $v.locations))
    }
    foreach ($v in @($sh.envVars)) { Out-Line ("env {0} count={1} files={2} locations={3}" -f $v.name, $v.count, (J $v.files), (J $v.locations)) }
    Out-Line ''
    $cc = $r.cliContract
    $cs = $cc.commandSets
    Out-Line '== cliContract =='
    Out-Line ("commandSets schema={0} cliAll={1} cliSwitch={2} cliPassthrough={3} contract={4} helpUsageDistinct={5} helpUsageLines={6}" -f $cs.schemaCount, $cs.cliAllCount, $cs.cliSwitchCount, $cs.cliPassthroughCount, $cs.contractSelftestCount, $cs.helpUsageDistinctCount, $cs.helpUsageLineCount)
    Out-Line ("diff missingInCli={0} extraInCli={1} missingInContract={2} extraInContract={3} missingInHelp={4} extraInHelp={5}" -f (J $cs.missingInCli), (J $cs.extraInCli), (J $cs.missingInContract), (J $cs.extraInContract), (J $cs.missingInHelp), (J $cs.extraInHelp))
    Out-Line ("cliSwitch: " + ((@($cs.cliSwitch | ForEach-Object { $_.name + '@' + $_.location })) -join ' '))
    Out-Line ("cliPassthrough: " + ((@($cs.cliPassthrough | ForEach-Object { $_.name + '@' + $_.location })) -join ' '))
    Out-Line ("schemaCommands: " + ((@($cs.schema)) -join ' '))
    Out-Line ("contractCommands (" + $cs.contractSelftestLine + "): " + (J $cs.contractSelftest))
    Out-Line ("helpUsageLines: " + ((@($cs.helpUsageLines | ForEach-Object { $_.name + '@' + $_.location })) -join ' '))
    foreach ($ca in @($cs.commandArrays)) { Out-Line ("commandArray @{0} names={1} [ {2} ]" -f $ca.location, $ca.count, (J $ca.commands)) }
    $ss = $cc.schemaStats
    Out-Line ("schemaStats commands={0} params={1} dataFields={2}" -f $ss.commandCount, $ss.totalParams, $ss.totalDataFields)
    foreach ($c in @($ss.commands)) { Out-Line ("  {0} params={1} dataFields={2} @{3}" -f $c.name, $c.paramCount, $c.dataFieldCount, $c.location) }
    Out-Line ("globalOptions count={0} items={1}" -f $cc.globalOptions.count, ((@($cc.globalOptions.items | ForEach-Object { $_.name + '@' + $_.location })) -join ' '))
    $fb = @($cc.flagBranches)
    $fbSites = 0
    foreach ($f in $fb) { $fbSites += $f.count }
    Out-Line ("flagBranches distinct={0} sites={1}" -f $fb.Count, $fbSites)
    foreach ($f in $fb) { Out-Line ("  {0} count={1} files={2} locations={3}" -f $f.flag, $f.count, (J $f.files), (J $f.locations)) }
    $ec = $cc.exitContract
    Out-Line ("exitContract calls={0} distinctCodes={1} byFile={2}" -f $ec.totalCalls, $ec.distinctCodes, ((@($ec.byFile.Keys | ForEach-Object { $_ + ':' + $ec.byFile[$_] })) -join ' '))
    foreach ($c in @($ec.codes)) { Out-Line ("  {0} count={1} exit={2} locations={3}" -f $c.code, $c.count, (J $c.exitCodes), (J $c.locations)) }
    Out-Line 'helperCounts:'
    foreach ($h in @($cc.helperCounts.Keys | Sort-Object)) {
        $hc = $cc.helperCounts[$h]
        $bf = @($hc.byFile.Keys | Sort-Object | ForEach-Object { $_ + ':' + $hc.byFile[$_] })
        Out-Line ("  {0} total={1} byFile={2}" -f $h, $hc.total, (J $bf))
    }
    Out-Line 'outputWriters:'
    foreach ($w in @($cc.outputWriters)) {
        if ($w.consoleOut + $w.consoleErr + $w.writeHost + $w.writeNote -eq 0) { continue }
        Out-Line ("  {0} consoleOut={1} consoleErr={2} writeHost={3} writeNote={4}" -f $w.file, $w.consoleOut, $w.consoleErr, $w.writeHost, $w.writeNote)
    }
    Out-Line ''
    $ht = $r.http
    Out-Line '== http =='
    Out-Line ("curlSites={0} curlLocations={1}" -f $ht.curlSiteCount, (J $ht.curlSites))
    Out-Line ("endpoints={0}" -f $ht.endpointCount)
    foreach ($e in @($ht.endpoints)) { Out-Line ("  {0} count={1} files={2} locations={3}" -f $e.path, $e.count, (J $e.files), (J $e.locations)) }
    Out-Line ''
    Out-Line '== tokens =='
    foreach ($tk in @($r.tokens.Keys)) {
        $v = $r.tokens[$tk]
        $bf = @($v.byFile.Keys | Sort-Object | ForEach-Object { $_ + ':' + $v.byFile[$_] })
        $line = "token {0} count={1} byFile={2}" -f $tk, $v.count, (J $bf)
        if ($tk -notmatch '^--' -and $tk -notin @('$script:', 'Exit-Contract', 'Out-Json', 'Write-JsonOk', 'Write-JsonError', 'ConvertFrom-Json', 'ConvertTo-Json', 'Get-Instances', 'Get-ConfigString')) {
            $line += (" locations=" + (J $v.locations))
        }
        Out-Line $line
    }
    Out-Line ''
    Out-Line ("== duplicateLiterals count={0} ==" -f @($r.duplicateLiterals).Count)
    foreach ($d in @($r.duplicateLiterals)) {
        Out-Line ("  literal {0} count={1} fileCount={2} files={3}" -f $d.literal, $d.count, $d.fileCount, (J $d.files))
    }
    Out-Line ''
    Out-Line ("== duplicateLines count={0} ==" -f @($r.duplicateLines).Count)
    foreach ($d in @($r.duplicateLines)) {
        Out-Line ("  line count={0} fileCount={1} files={2} text={3} locations={4}" -f $d.count, $d.fileCount, (J $d.files), $d.line, (J $d.locations))
    }
}

if ($AsJson) {
    $jsonText = $result | ConvertTo-Json -Depth 12
    $jsonText = [regex]::Replace($jsonText, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) })
    [Console]::Out.WriteLine($jsonText)
} else {
    Write-AuditText $result
}

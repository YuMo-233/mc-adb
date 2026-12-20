# scope-tests.ps1 - decide test scope from changed paths (item475).
# Pure git text processing; no JVM, no Gradle. Windows PowerShell 5.1 compatible (ASCII only).
# Rules (hard-coded per item475):
#   C (checked first): version-only diff (every +/- content line matches
#      ^[+-]\s*(mod_version\s*=|version\s*=)) -> mode=skip, tests empty.
#      Simplification: no lookup of whether the previous same-commit CI was green.
#   A: any changed path in the public base layer -> mode=full:
#      build.gradle, settings.gradle, gradle.properties, gradle/wrapper/**,
#      .github/**, src/main/resources/**, src/main/java/com/yumo233/mcadb/api/**,
#      .../http/**, .../core/**, src/main/java/com/yumo233/mcadb/AiScaffoldMod.java,
#      and any path not under src/main/java/com/yumo233/mcadb/<pkg>/ or
#      src/test/java/com/yumo233/mcadb/<pkg>/.
#   B: all changes fall under mcaddb/<pkg>/ (main or test) and <pkg> is not a
#      base-layer package (api, http, core) -> mode=partial; tests = every
#      *Test.java under src/test/java/com/yumo233/mcadb/<pkg>/ as FQCN.
#      No test classes for a touched <pkg> -> mode=full. Multiple packages -> union.
#   Any uncertainty (missing base, git failure, parse doubt) -> mode=full.
# Output: appends mode=<full|partial|skip> and tests=<space separated FQCN> to $env:GITHUB_OUTPUT.
# Last stdout line is always: SCOPE: mode=<mode> tests=<n> paths=<n>
param(
    [string]$BaseRef = ''
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = Split-Path -Parent (Split-Path -Parent $scriptDir)

if ($BaseRef -eq '') {
    if ($env:GITHUB_BASE_REF) { $BaseRef = [string]$env:GITHUB_BASE_REF } else { $BaseRef = 'main' }
}
$baseGitRef = 'origin/' + $BaseRef

function Invoke-GitText {
    param([string[]]$GitArgs)
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = & git -C $repoRoot @GitArgs 2>$null
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prev
    }
    if ($code -ne 0) { return $null }
    if ($null -eq $out) { return '' }
    return (@($out) -join "`n")
}

$protectedExact = @('build.gradle', 'settings.gradle', 'gradle.properties')
$protectedPrefixes = @(
    'gradle/wrapper/',
    '.github/',
    'src/main/resources/',
    'src/main/java/com/yumo233/mcadb/api/',
    'src/main/java/com/yumo233/mcadb/http/',
    'src/main/java/com/yumo233/mcadb/core/'
)
$protectedFile = 'src/main/java/com/yumo233/mcadb/AiScaffoldMod.java'
$protectedPackages = @('api', 'http', 'core')
$pkgRegex = [regex]'^src/(main|test)/java/com/yumo233/mcadb/([^/]+)/.+$'
$javaTestRoot = Join-Path $repoRoot 'src/test/java'

function Test-ProtectedPath {
    param([string]$Path)
    foreach ($e in $protectedExact) {
        if ($Path -ceq $e) { return $true }
    }
    if ($Path -ceq $protectedFile) { return $true }
    foreach ($p in $protectedPrefixes) {
        if ($Path.StartsWith($p, [System.StringComparison]::Ordinal)) { return $true }
    }
    return $false
}

# True only when the diff definitely consists of version-assignment line edits.
function Test-VersionOnlyDiff {
    param([string[]]$DiffLines)
    $versionRegex = '^[+-]\s*(mod_version\s*=|version\s*=)'
    $inHunk = $false
    $sawContent = $false
    foreach ($raw in $DiffLines) {
        $line = $raw
        if ($line.EndsWith("`r")) { $line = $line.Substring(0, $line.Length - 1) }
        if ($line.StartsWith('@@')) { $inHunk = $true; continue }
        if ($line.StartsWith('diff --git ')) { $inHunk = $false; continue }
        if (-not $inHunk) {
            if ($line -eq '') { continue }
            if ($line.StartsWith('index ')) { continue }
            if ($line.StartsWith('--- ')) { continue }
            if ($line.StartsWith('+++ ')) { continue }
            # mode change, rename, binary, new/deleted file, submodule...: uncertain -> not skip
            return $false
        }
        if ($line.StartsWith('+') -or $line.StartsWith('-')) {
            $sawContent = $true
            if ($line -cnotmatch $versionRegex) { return $false }
            continue
        }
        if ($line.StartsWith('\')) { continue }
        if ($line.StartsWith(' ')) { continue }
        if ($line -eq '') { continue }
        return $false
    }
    return $sawContent
}

$mode = 'full'
$reason = 'unknown'
$testList = @()
$pathCount = 0
$skipNotice = $false
$partialPackages = @()

try {
    $baseOk = Invoke-GitText @('rev-parse', '--verify', '--quiet', ($baseGitRef + '^{commit}'))
    if ($null -eq $baseOk -or $baseOk.Trim() -eq '') {
        $mode = 'full'; $reason = 'base-unavailable:' + $baseGitRef
    } else {
        $range = $baseGitRef + '...HEAD'
        $namesText = Invoke-GitText @('-c', 'core.quotepath=false', 'diff', '--name-only', $range)
        $diffText = Invoke-GitText @('-c', 'core.quotepath=false', 'diff', '--no-color', '--no-ext-diff', '--unified=0', $range)
        if ($null -eq $namesText -or $null -eq $diffText) {
            $mode = 'full'; $reason = 'git-diff-failed'
        } else {
            $paths = @($namesText -split "`n" | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne '' })
            $pathCount = $paths.Count
            if ($pathCount -eq 0) {
                $mode = 'full'; $reason = 'no-changed-paths'
            } else {
                $diffLines = @($diffText -split "`n")
                if (Test-VersionOnlyDiff -DiffLines $diffLines) {
                    $mode = 'skip'; $reason = 'version-only'; $skipNotice = $true
                } else {
                    $pkgs = New-Object System.Collections.Generic.List[string]
                    $hitBase = $false
                    $baseReason = ''
                    foreach ($p in $paths) {
                        if (Test-ProtectedPath -Path $p) {
                            $hitBase = $true; $baseReason = 'base-layer:' + $p; break
                        }
                        $m = $pkgRegex.Match($p)
                        if (-not $m.Success) {
                            $hitBase = $true; $baseReason = 'outside-package:' + $p; break
                        }
                        $pkg = $m.Groups[2].Value
                        if ($protectedPackages -ccontains $pkg) {
                            $hitBase = $true; $baseReason = 'base-package:' + $pkg; break
                        }
                        if (-not $pkgs.Contains($pkg)) { $pkgs.Add($pkg) }
                    }
                    if ($hitBase) {
                        $mode = 'full'; $reason = $baseReason
                    } else {
                        $union = New-Object 'System.Collections.Generic.SortedSet[string]'
                        $missing = $null
                        foreach ($pkg in ($pkgs | Sort-Object)) {
                            $pkgTestDir = Join-Path $javaTestRoot ('com/yumo233/mcadb/' + $pkg)
                            if (-not (Test-Path -LiteralPath $pkgTestDir -PathType Container)) {
                                $missing = $pkg; break
                            }
                            $found = 0
                            $testFiles = @(Get-ChildItem -LiteralPath $pkgTestDir -Recurse -File | Where-Object { $_.Name -clike '*Test.java' })
                            foreach ($tf in $testFiles) {
                                $rel = $tf.FullName.Substring($javaTestRoot.Length + 1)
                                $rel = $rel -replace '\\', '/'
                                if (-not $rel.EndsWith('.java')) { continue }
                                $fqcn = ($rel.Substring(0, $rel.Length - 5)) -replace '/', '.'
                                [void]$union.Add($fqcn)
                                $found++
                            }
                            if ($found -eq 0) { $missing = $pkg; break }
                        }
                        if ($null -ne $missing) {
                            $mode = 'full'; $reason = 'no-tests-for-package:' + $missing
                        } else {
                            $mode = 'partial'
                            $reason = 'packages:' + (($pkgs | Sort-Object) -join ',')
                            $partialPackages = @($pkgs | Sort-Object)
                            $testList = @($union)
                        }
                    }
                }
            }
        }
    }
} catch {
    $mode = 'full'; $reason = 'error-fallback:' + $_.Exception.Message; $testList = @(); $skipNotice = $false
}

# Never emit partial without test classes; downgrade to full.
if ($mode -eq 'partial' -and @($testList).Count -eq 0) { $mode = 'full'; $reason = 'partial-empty-fallback'; $testList = @() }
if ($mode -ne 'partial') { $testList = @() }
if ($mode -ne 'skip') { $skipNotice = $false }

$testsValue = (@($testList) -join ' ')
if ($env:GITHUB_OUTPUT) {
    try {
        $text = "mode=$mode`ntests=$testsValue`n"
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        [System.IO.File]::AppendAllText([string]$env:GITHUB_OUTPUT, $text, $utf8NoBom)
    } catch {
        Write-Output ('SCOPE WARN: failed to write GITHUB_OUTPUT: ' + $_.Exception.Message)
    }
}

if ($skipNotice) {
    Write-Output 'TESTS SKIPPED: version-only'
}
if ($mode -eq 'partial') {
    Write-Output ('SCOPE packages: ' + ($partialPackages -join ' '))
    Write-Output ('SCOPE tests: ' + $testsValue)
}
Write-Output ('SCOPE reason: ' + $reason)
Write-Output ("SCOPE: mode=$mode tests=$(@($testList).Count) paths=$pathCount")

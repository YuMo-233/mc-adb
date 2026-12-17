#@mcadb-module order=50
# =====================================================================
#  run-dir.ps1 - 端口与 run 目录
# =====================================================================
#  工区定位、端口校验、run/config 的 TOML 读写（只碰 [http] 段的那几行）、
#  以及 run/options.txt 的 onboardAccessibility 兜底。
#  这一层不碰进程、不碰槽，只跟文件打交道。
# =====================================================================

function ConvertTo-PortNumber([string]$s, [string]$who) {
    $n = 0
    if (-not [int]::TryParse($s, [ref]$n) -or $n -lt 1 -or $n -gt 65535) {
        Exit-Contract 1 'BAD_ARG' "${who}: 端口必须是 1-65535 的整数（收到 '$s'）" '例子：--port 25599；不写就用配置里的端口'
    }
    return $n
}

function Resolve-ProjectDir([string]$Given) {
    if (-not [string]::IsNullOrWhiteSpace($Given)) {
        $p = Get-FullPath $Given
        if (-not $p) { Exit-Contract 1 'BAD_ARG' "mcadb: 无效的 --project 路径: $Given" '给绝对路径最稳，比如 --project D:\work\my-mod' }
        if (-not (Test-Path -LiteralPath $p)) { Exit-Contract 1 'BAD_ARG' "mcadb: 目录不存在: $p" '路径拼错了？用 --project 指到项目根（有 gradlew.bat 的那层）' }
        return $p
    }
    $start = (Get-Location).Path
    $cur = $start
    while ($true) {
        if ((Test-Path -LiteralPath (Join-Path $cur 'gradlew.bat')) -and
            (Test-Path -LiteralPath (Join-Path $cur 'build.gradle'))) { return $cur }
        $parent = Split-Path -Parent $cur
        if (-not $parent -or $parent -eq $cur) { break }
        $cur = $parent
    }
    Exit-Contract 1 'NOT_GRADLE_PROJECT' "not a gradle project: $start" 'cd 到项目根（同时有 gradlew.bat 和 build.gradle 的那层）再跑，或用 --project 指过去'
}

# ---- 配置文件读写（只碰 [http] 段的那几行） --------------------------

function Read-TextFile {
    param([string]$Path)
    $res = [PSCustomObject]@{ Exists = $false; Bom = $false; Text = '' }
    if (-not (Test-Path -LiteralPath $Path)) { return $res }
    $bytes = [IO.File]::ReadAllBytes($Path)
    $res.Exists = $true
    if ($bytes.Length -ge 3 -and $bytes[0] -eq 0xEF -and $bytes[1] -eq 0xBB -and $bytes[2] -eq 0xBF) {
        $res.Bom = $true
        $res.Text = [Text.Encoding]::UTF8.GetString($bytes, 3, $bytes.Length - 3)
    } elseif ($bytes.Length -ge 2 -and $bytes[0] -eq 0xFF -and $bytes[1] -eq 0xFE) {
        $res.Text = [Text.Encoding]::Unicode.GetString($bytes, 2, $bytes.Length - 2)
    } elseif ($bytes.Length -ge 2 -and $bytes[0] -eq 0xFE -and $bytes[1] -eq 0xFF) {
        $res.Text = [Text.Encoding]::BigEndianUnicode.GetString($bytes, 2, $bytes.Length - 2)
    } else {
        $res.Text = [Text.Encoding]::UTF8.GetString($bytes)
    }
    return $res
}

function Write-TextFileAtomic {
    param([string]$Path, [string]$Text, [bool]$Bom = $false)
    $dir = [IO.Path]::GetDirectoryName($Path)
    if (-not [IO.Directory]::Exists($dir)) { [IO.Directory]::CreateDirectory($dir) | Out-Null }
    $enc = New-Object Text.UTF8Encoding($Bom)
    $tmp = [IO.Path]::Combine($dir, ('.tmp-' + [guid]::NewGuid().ToString('N') + '.tmp'))
    [IO.File]::WriteAllText($tmp, $Text, $enc)
    if ([IO.File]::Exists($Path)) { [IO.File]::Delete($Path) }
    [IO.File]::Move($tmp, $Path)
}

function Split-KeepEol([string]$Text) {
    $items = @()
    if ([string]::IsNullOrEmpty($Text)) { return @() }
    foreach ($m in [regex]::Matches($Text, '[^\r\n]*(?:\r\n|\n|\r)?')) {
        if ($m.Length -eq 0) { continue }
        $items += $m.Value
    }
    return $items
}

function Get-LineBody([string]$piece) {
    return ($piece -replace '(\r\n|\n|\r)$', '')
}

function Get-ConfigString([string]$Path, [string]$Key) {
    $info = Read-TextFile $Path
    if (-not $info.Exists) { return $null }
    $inHttp = $false
    $pat = '^\s*' + [regex]::Escape($Key) + '\s*=\s*(.*)$'
    foreach ($piece in @(Split-KeepEol $info.Text)) {
        $body = Get-LineBody $piece
        if ($body -match '^\s*\[([^\]]+)\]') { $inHttp = ($Matches[1].Trim() -eq 'http'); continue }
        if ($inHttp -and $body -match $pat) {
            $v = $Matches[1].Trim()
            if ($v.Length -ge 2 -and $v.StartsWith('"') -and $v.EndsWith('"')) { $v = $v.Substring(1, $v.Length - 2) }
            return $v
        }
    }
    return $null
}
function Get-ConfigPort([string]$Path) {
    $info = Read-TextFile $Path
    if (-not $info.Exists) { return $null }
    $inHttp = $false
    foreach ($piece in @(Split-KeepEol $info.Text)) {
        $body = Get-LineBody $piece
        if ($body -match '^\s*\[([^\]]+)\]') {
            $inHttp = ($Matches[1].Trim() -eq 'http')
            continue
        }
        if ($inHttp -and $body -match '^\s*port\s*=\s*([0-9]+)') { return [int]$Matches[1] }
    }
    return $null
}

function Replace-TomlValue([string]$piece, [string]$key, [string]$value) {
    $body = Get-LineBody $piece
    $eol = $piece.Substring($body.Length)
    $m = [regex]::Match($body, '^(?<pre>\s*' + [regex]::Escape($key) + '\s*=\s*)(?<val>[^#\r\n]*?)(?<post>\s*(?:#.*)?)$')
    if (-not $m.Success) { return $piece }
    if ($m.Groups['val'].Value.Trim() -eq $value) { return $piece }
    return $m.Groups['pre'].Value + $value + $m.Groups['post'].Value + $eol
}

function Set-ConfigPort([string]$Path, [int]$Port) {
    $info = Read-TextFile $Path
    $eol = "`r`n"
    if ($info.Exists) {
        if ($info.Text.Contains("`r`n")) { $eol = "`r`n" }
        elseif ($info.Text.Contains("`n")) { $eol = "`n" }
        elseif ($info.Text.Contains("`r")) { $eol = "`r" }
    }
    if (-not $info.Exists) {
        $text = '[http]' + $eol + 'enabled = true' + $eol + 'port = ' + $Port + $eol
        Write-TextFileAtomic -Path $Path -Text $text -Bom $false
        return
    }
    $pieces = @(Split-KeepEol $info.Text)
    $httpHeader = -1; $portIdx = -1; $enabledIdx = -1; $inHttp = $false
    for ($k = 0; $k -lt $pieces.Count; $k++) {
        $body = Get-LineBody $pieces[$k]
        if ($body -match '^\s*\[([^\]]+)\]') {
            $inHttp = ($Matches[1].Trim() -eq 'http')
            if ($inHttp) { $httpHeader = $k }
            continue
        }
        if (-not $inHttp) { continue }
        if ($portIdx -lt 0 -and $body -match '^\s*port\s*=') { $portIdx = $k; continue }
        if ($enabledIdx -lt 0 -and $body -match '^\s*enabled\s*=') { $enabledIdx = $k; continue }
    }
    if ($httpHeader -lt 0) {
        # 没有 [http] 段：整份文件一字不动，只在尾部追加一个新段
        $textOut = $info.Text
        if ($textOut.Length -gt 0 -and -not ($textOut.EndsWith("`r`n") -or $textOut.EndsWith("`n") -or $textOut.EndsWith("`r"))) { $textOut += $eol }
        if ($textOut.Length -gt 0) { $textOut += $eol }
        $textOut += '[http]' + $eol + 'enabled = true' + $eol + 'port = ' + $Port + $eol
        Write-TextFileAtomic -Path $Path -Text $textOut -Bom $info.Bom
        return
    }
    $newPieces = @()
    for ($k = 0; $k -lt $pieces.Count; $k++) {
        $piece = $pieces[$k]
        if ($k -eq $portIdx) { $piece = Replace-TomlValue $piece 'port' ([string]$Port) }
        elseif ($k -eq $enabledIdx) { $piece = Replace-TomlValue $piece 'enabled' 'true' }
        $newPieces += $piece
    }
    if ($portIdx -lt 0) {
        $headerPiece = [string]$newPieces[$httpHeader]
        $headerBody = Get-LineBody $headerPiece
        if ($headerPiece.Length -eq $headerBody.Length) { $newPieces[$httpHeader] = $headerPiece + $eol }
        $newPieces = @($newPieces[0..$httpHeader]) + @('port = ' + $Port + $eol) + @($newPieces[($httpHeader + 1)..($newPieces.Count - 1)])
    }
    if ($enabledIdx -lt 0) {
        $headerPiece = [string]$newPieces[$httpHeader]
        $headerBody = Get-LineBody $headerPiece
        if ($headerPiece.Length -eq $headerBody.Length) { $newPieces[$httpHeader] = $headerPiece + $eol }
        $newPieces = @($newPieces[0..$httpHeader]) + @('enabled = true' + $eol) + @($newPieces[($httpHeader + 1)..($newPieces.Count - 1)])
    }
    Write-TextFileAtomic -Path $Path -Text ($newPieces -join '') -Bom $info.Bom
}

# ---- run/options.txt 兜底 ---------------------------------------------

function Set-OptionsOnboard([string]$RunDir) {
    # 原版首次启动的辅助功能引导（AccessibilityOnboardingScreen，标题 Welcome to
    # Minecraft!）只要 options.txt 里没有 onboardAccessibility:false 就会排在主菜单之前，
    # 不点 Continue 就一直挡着，无人值守的客户端等于死在门口。Java 侧本来还有一道自动按
    # （client.autoDismissBlockingScreens），这里再兜一层：launch 前直接把这个键写成 false，
    # 即使 Java 侧开关被关掉，走 mcadb 的客户端也不会被卡。
    try {
        if (-not [IO.Directory]::Exists($RunDir)) { [IO.Directory]::CreateDirectory($RunDir) | Out-Null }
        $optionsPath = Join-Path $RunDir 'options.txt'
        $onboardLine = 'onboardAccessibility:false'
        $utf8NoBom = New-Object System.Text.UTF8Encoding($false)
        if (-not (Test-Path -LiteralPath $optionsPath)) {
            [IO.File]::WriteAllText($optionsPath, $onboardLine + "`r`n", $utf8NoBom)
            Write-Note ('options.txt: 新建 ' + $optionsPath + '，写入 ' + $onboardLine)
        } else {
            $lines = @([IO.File]::ReadAllLines($optionsPath))
            $idx = -1
            for ($i = 0; $i -lt $lines.Count; $i++) {
                if ($lines[$i] -match '^\s*onboardAccessibility\s*:') { $idx = $i; break }
            }
            if ($idx -lt 0) {
                $sep = if ($lines.Count -gt 0) { "`r`n" } else { '' }
                [IO.File]::AppendAllText($optionsPath, $sep + $onboardLine + "`r`n", $utf8NoBom)
                Write-Note ('options.txt: 补写 ' + $onboardLine)
            } elseif ($lines[$idx].Trim() -ne $onboardLine) {
                $lines[$idx] = $onboardLine
                $sw = New-Object System.IO.StreamWriter($optionsPath, $false, $utf8NoBom)
                try { $sw.Write([string]::Join("`r`n", $lines) + "`r`n") } finally { $sw.Close() }
                Write-Note ('options.txt: 修正 ' + $onboardLine)
            }
        }
    } catch {
        Err ('warn: 补 options.txt 的 onboardAccessibility:false 失败: ' + $_.Exception.Message)
    }
}

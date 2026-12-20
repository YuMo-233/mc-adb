#@mcadb-module order=80
# =====================================================================
#  cli.ps1 - 参数解析 + 子命令分发
# =====================================================================
#  这是唯一知道「命令行长什么样」的模块：全局选项、子命令分流、
#  每个子命令发哪个 HTTP 请求。main.ps1 只负责把 $args 交进来。
#
#  契约（--json）：stdout 只放一个 JSON 对象，人类文字一律走 stderr；
#  每个错误分支都带 error.hint（下一步该跑什么）；退出码沿用老的
#  0 成功 / 1 参数错误 / 2 连不上 / 3 服务端 ok:false。
# =====================================================================

# 连实例的统一入口：先按 -s 精确匹配，再按 --wait-for-device 等就绪。
# 所有发 HTTP 的子命令都走这里，免得 --wait-for-device 在某个分支上漏掉。
function Connect-Instance([string]$WantSerial) {
    $inst = Resolve-Instance $WantSerial
    $script:Port = $inst.port
    if ($null -ne $script:WaitForDevice) { Wait-ForDevice $inst ([int]$script:WaitForDevice) }
    return $inst
}

function Invoke-McadbMain([string[]]$Arguments) {

    $script:WaitForDevice = $null
    $script:OptProject = $null
    $script:OptPortRaw = $null
    $wantHelp = $false

    # ---------------------------------------------------------------- 参数解析
    # 全局旗标（-s/-t/-o/--json/--wait-for-device/--help）只在这里解析一次；
    # launch/stop 与其它子命令共用同一套，旗标写在子命令前后都能认出来。
    $serial = $null
    $rest = @()
    $i = 0
    while ($i -lt $Arguments.Count) {
        $a = [string]$Arguments[$i]
        if ($a -eq '-s' -or $a -eq '--serial') {
            $i++; if ($i -lt $Arguments.Count) { $serial = [string]$Arguments[$i] }
        } elseif ($a -like '-s=*') { $serial = $a.Substring(3) }
        elseif ($a -eq '-t' -or $a -eq '--token') {
            $i++; if ($i -lt $Arguments.Count) { $script:Token = [string]$Arguments[$i] }
        } elseif ($a -like '-t=*') { $script:Token = $a.Substring(3) }
        elseif ($a -eq '-o' -or $a -eq '--out') {
            $i++; if ($i -lt $Arguments.Count) { $script:OutFile = [string]$Arguments[$i] }
        } elseif ($a -like '-o=*') { $script:OutFile = $a.Substring(3) }
        elseif ($a -eq '--json') { $script:JsonMode = $true }
        elseif ($a -eq '--wait-for-device') {
            # 只有后面紧跟纯数字才吃掉它，否则用默认 60 秒 ——
            # 不然 `--wait-for-device status` 会把子命令名当秒数吞掉。
            $waitSec = 60
            if (($i + 1) -lt $Arguments.Count) {
                $nxt = [string]$Arguments[$i + 1]
                if ($nxt -match '^\d+$') {
                    $i++
                    $waitSec = [int]$nxt
                } elseif ($nxt -like '-*' -or ((Get-CommandNames) -contains $nxt)) {
                    # 后面跟的是子命令名或开关，不是秒数，走默认 60 秒。
                } else {
                    Exit-Contract 1 'BAD_ARG' "mcadb: --wait-for-device 需要秒数（收到 '$nxt'）" '例子：mcadb status --wait-for-device 30；只写 --wait-for-device 默认 60 秒'
                }
            }
            $script:WaitForDevice = $waitSec
        } elseif ($a -like '--wait-for-device=*') {
            $wv = $a.Substring(18)
            if ($wv -notmatch '^\d+$') {
                Exit-Contract 1 'BAD_ARG' "mcadb: --wait-for-device 需要秒数（收到 '$wv'）" '例子：mcadb status --wait-for-device 30；只写 --wait-for-device 默认 60 秒'
            }
            $script:WaitForDevice = [int]$wv
        } elseif ($a -eq '--project') {
            $i++
            if ($i -lt $Arguments.Count) { $script:OptProject = [string]$Arguments[$i] }
            else { Exit-Contract 1 'BAD_ARG' 'mcadb: --project 缺少参数' '例子：mcadb launch --project .（不给就在当前目录往上找 gradlew.bat + build.gradle）' }
        } elseif ($a -like '--project=*') {
            $script:OptProject = $a.Substring(10)
        } elseif ($a -eq '--port') {
            $i++
            if ($i -lt $Arguments.Count) { $script:OptPortRaw = [string]$Arguments[$i] }
            else { Exit-Contract 1 'BAD_ARG' 'mcadb: --port 缺少参数' '例子：--port 25599；不写就用 run/config 里的 [http] port，再没有就 25599' }
        } elseif ($a -like '--port=*') {
            $script:OptPortRaw = $a.Substring(7)
        } elseif ($a -eq '-h' -or $a -eq '--help' -or $a -eq '-?') {
            # 帮助旗标只记下来、不立刻退出：子命令自己的帮助在 cmd 确定后统一分派。
            $wantHelp = $true
        }
        else { $rest += $a }
        $i++
    }

    if ($rest.Count -eq 0) {
        if ($wantHelp -or -not $script:JsonMode) { Show-Help }
        if ($wantHelp) { exit 0 }
        Exit-Contract 1 'NO_COMMAND' 'mcadb: 没有给子命令' '先跑 mcadb help --json 看全部子命令和参数'
    }
    $cmd = [string]$rest[0]
    $sub = @()
    if ($rest.Count -gt 1) { $sub = @($rest[1..($rest.Count - 1)]) }

    # 帮助旗标统一在这里分派：launch/stop 有自己的帮助页，其余子命令走全局帮助。
    if ($wantHelp) {
        if ($cmd -eq 'launch') { Show-LaunchHelp; exit 0 }
        elseif ($cmd -eq 'stop') { Show-StopHelp; exit 0 }
        else { Show-Help; exit 0 }
    }

    # 明确「本轮不支持」的 adb 动词：给能照着做的替代路径，而不是笼统的 UNKNOWN_COMMAND。
    # 特意放在 switch 之外：它们不进 help --json 的子命令表（M5 只认 switch case）。
    $notSupported = @{
        install   = '装 jar 走 mcadb launch --project .（它会把 jar 放进 <project>/run/mods 并起客户端）；单独分发 jar 用 bin/sync-mod-jar.ps1'
        uninstall = '先 mcadb stop --project . 停掉客户端，再从 <project>/run/mods 里删掉 mcadb-1.0.0.jar（别用外部方式乱删运行中的进程）'
        reboot    = '客户端重启就是 mcadb stop --project . 之后 mcadb launch --project .（需要重连就先 mcadb devices 确认没有旧实例）'
        emulator  = 'mcadb 管的是客户端实例，不派生模拟器；起客户端用 mcadb launch --project .'
    }
    if ($notSupported.ContainsKey([string]$cmd)) {
        Exit-Contract 1 'NOT_SUPPORTED' ('mcadb: ' + $cmd + ' 不在本轮支持范围内') $notSupported[[string]$cmd]
    }

    # launch/stop 的 --project/--port 已由上面的全局解析收走；
    # 这里只剩它们自己的 --timeout/--sync-jar。
    if ($cmd -eq 'launch' -or $cmd -eq 'stop') {
        try {
            if ($cmd -eq 'launch') { Invoke-Launch $sub } else { Invoke-Stop $sub }
        } catch {
            Exit-Contract 2 'LAUNCH_FAILED' "mcadb: $($_.Exception.Message)" '看 <project>/run/mcadb-launch.log 和 mcadb-launch.err.log；参数写错就 mcadb launch --help'
        }
        Exit-Contract 1 'UNEXPECTED_EXIT' "mcadb ${cmd}: 没有按预期收场（既没成功也没报错）" '这是 CLI 内部异常，把命令和输出一起报上来'
    }

    try {
        switch ($cmd) {
            'devices' {
                $list = @(Get-Instances)
                if ($script:JsonMode) {
                    $items = @()
                    foreach ($e in $list) {
                        $items += [ordered]@{
                            id        = [string]$e.id
                            port      = $e.port
                            project   = [string]$e.project
                            side      = [string]$e.side
                            world     = [string]$e.world
                            player    = [string]$e.player
                            startedAt = $e.startedAt
                            pid       = $e.pid
                        }
                    }
                    Write-JsonOk ([ordered]@{ count = $items.Count; instances = $items })
                    exit 0
                }
                if ($list.Count -eq 0) {
                    [Console]::Out.WriteLine('没有运行中的实例')
                    exit 0
                }
                [Console]::Out.WriteLine(('{0,-24} {1,-6} {2,-12} {3,-24} {4}' -f 'ID', 'PORT', 'SIDE', 'WORLD', 'PLAYER'))
                foreach ($e in $list) {
                    [Console]::Out.WriteLine(('{0,-24} {1,-6} {2,-12} {3,-24} {4}' -f $e.id, $e.port, $e.side, $e.world, $e.player))
                }
                exit 0
            }
            'status' {
                $inst = Connect-Instance $serial
                Handle-Response (Invoke-Api 'GET' 'state' $null)
            }
            'functions' {
                $inst = Connect-Instance $serial
                Handle-Response (Invoke-Api 'GET' 'functions' $null)
            }
            'ui' {
                $inst = Connect-Instance $serial
                Handle-Response (Invoke-Api 'GET' 'ui' $null)
            }
            'call' {
                # --body-file：长参数体从文件读，绕开命令行长度限制和引号转义；
                # 仍然不读 stdin（AI 不该被卡在等输入上）。
                $bodyFile = $null
                $tokens = @()
                $j = 0
                while ($j -lt $sub.Count) {
                    $t = [string]$sub[$j]
                    if ($t -eq '--body-file') {
                        $j++
                        if ($j -ge $sub.Count) {
                            Exit-Contract 1 'BAD_ARG' 'mcadb call: --body-file 缺少路径' '例子：mcadb call echo --body-file args.json'
                        }
                        $bodyFile = [string]$sub[$j]
                    } elseif ($t -like '--body-file=*') { $bodyFile = $t.Substring(12) }
                    else { $tokens += $t }
                    $j++
                }
                if ($tokens.Count -eq 0) {
                    Exit-Contract 1 'BAD_ARG' 'mcadb call: 缺少函数名' '例子：mcadb call echo msg=hi；不知道函数名就 mcadb functions --json'
                }
                $fn = [string]$tokens[0]
                $body = $null
                if ($bodyFile) {
                    if (-not [IO.File]::Exists($bodyFile)) {
                        Exit-Contract 1 'BAD_ARG' "mcadb call: --body-file 找不到文件: $bodyFile" '路径写绝对路径最稳；文件里要放合法 JSON 对象'
                    }
                    $raw = [IO.File]::ReadAllText($bodyFile)
                    try { $argsObj = $raw | ConvertFrom-Json }
                    catch {
                        Exit-Contract 1 'BAD_ARG' "mcadb call: --body-file 不是合法 JSON: $bodyFile" '用 jq . <文件> 检查一下；要传对象，比如 {"msg":"hi"}'
                    }
                    $body = @{ name = $fn; args = $argsObj } | ConvertTo-Json -Compress -Depth 30
                } elseif ($tokens.Count -gt 1) {
                    $argTokens = @($tokens[1..($tokens.Count - 1)])
                    $first = ([string]$argTokens[0]).TrimStart()
                    if ($first.StartsWith('{')) {
                        $argStr = $argTokens -join ' '
                        try { $argsObj = $argStr | ConvertFrom-Json }
                        catch {
                            Exit-Contract 1 'BAD_ARG' "mcadb call: JSON 参数解析失败: $argStr" '要么整段是合法 JSON，要么改用 key=value；长参数用 --body-file'
                        }
                        $body = @{ name = $fn; args = $argsObj } | ConvertTo-Json -Compress -Depth 30
                    } else {
                        $argsObj = @{}
                        foreach ($pair in $argTokens) {
                            $idx = ([string]$pair).IndexOf('=')
                            if ($idx -lt 0) {
                                Exit-Contract 1 'BAD_ARG' "mcadb call: 参数格式错误（需 key=value 或 JSON）: $pair" '例子：mcadb call echo msg=hi；值本身带等号就改用 --body-file'
                            }
                            $k = ([string]$pair).Substring(0, $idx)
                            $v = ([string]$pair).Substring($idx + 1)
                            try { $argsObj[$k] = ($v | ConvertFrom-Json -ErrorAction Stop) } catch { $argsObj[$k] = $v }
                        }
                        $body = @{ name = $fn; args = $argsObj } | ConvertTo-Json -Compress -Depth 30
                    }
                } else {
                    $body = '{"name":' + ($fn | ConvertTo-Json -Compress) + '}'
                }
            $inst = Connect-Instance $serial
            Handle-Response (Invoke-Api 'POST' 'call' $body)
        }
            'command' {
                Invoke-CommandLike $sub 'mcadb command' $serial
            }
            'shell' {
                Invoke-CommandLike $sub 'mcadb shell' $serial
            }
            'input' {
                if ($sub.Count -lt 2) {
                    Exit-Contract 1 'BAD_ARG' 'mcadb input: 需要动作与参数' '动作: tap x y / swipe x1 y1 x2 y2 [durationMs] / key KEY / text 文本'
                }
                $action = [string]$sub[0]
                $inst = Connect-Instance $serial
                switch ($action) {
                    'tap' {
                        if ($sub.Count -lt 3 -or $sub[1] -notmatch '^-?\d+$' -or $sub[2] -notmatch '^-?\d+$') {
                            Exit-Contract 1 'BAD_ARG' 'mcadb input tap: 需要整数坐标 x y' '例子：mcadb input tap 100 200'
                        }
                        $body = @{ x = [int]$sub[1]; y = [int]$sub[2] }
                        Handle-Response (Invoke-Api 'POST' 'inputTap' ($body | ConvertTo-Json -Compress))
                    }
                    'swipe' {
                        if ($sub.Count -lt 5 -or $sub[1] -notmatch '^-?\d+$' -or $sub[2] -notmatch '^-?\d+$' -or $sub[3] -notmatch '^-?\d+$' -or $sub[4] -notmatch '^-?\d+$') {
                            Exit-Contract 1 'BAD_ARG' 'mcadb input swipe: 需要 x1 y1 x2 y2 [durationMs]' '例子：mcadb input swipe 10 20 100 200 300'
                        }
                        $duration = 300
                        if ($sub.Count -ge 6) { $duration = [int]$sub[5] }
                        $body = @{ x1 = [int]$sub[1]; y1 = [int]$sub[2]; x2 = [int]$sub[3]; y2 = [int]$sub[4]; durationMs = $duration }
                        Handle-Response (Invoke-Api 'POST' 'inputSwipe' ($body | ConvertTo-Json -Compress))
                    }
                    'key' {
                        $body = @{ key = [string]$sub[1] }
                        Handle-Response (Invoke-Api 'POST' 'inputKey' ($body | ConvertTo-Json -Compress))
                    }
                    'text' {
                        $body = @{ text = (($sub[1..($sub.Count - 1)]) -join ' ') }
                        Handle-Response (Invoke-Api 'POST' 'inputText' ($body | ConvertTo-Json -Compress))
                    }
                    default {
                        Exit-Contract 1 'BAD_ARG' "mcadb input: 未知动作 '$action'（支持 tap/swipe/key/text）" '例子：mcadb input tap 100 200'
                    }
                }
            }
            'push' {
                if ($sub.Count -lt 2) {
                    Exit-Contract 1 'BAD_ARG' 'mcadb push: 需要 <本地文件> <远端相对路径>' '例子：mcadb push ./local.txt data/a.txt'
                }
                $local = [string]$sub[0]
                $remote = [string]$sub[1]
                $localFull = Get-FullPath $local
                if (-not $localFull -or -not (Test-Path -LiteralPath $localFull -PathType Leaf)) {
                    Exit-Contract 1 'BAD_ARG' "mcadb push: 本地文件不存在: $local" '用绝对路径最稳，或先确认文件在'
                }
                $fi = Get-Item -LiteralPath $localFull
                if ($fi.Length -gt 33554432) {
                    Exit-Contract 1 'BUDGET_EXCEEDED' "mcadb push: 文件 $($fi.Length) 字节，超过单文件上限 32MB" '把大文件拆小，或分多次 push'
                }
                $inst = Connect-Instance $serial
                $enc = [Uri]::EscapeDataString($remote)
                $resp = Invoke-HttpRequest -Port ([int]$script:Port) -Method 'POST' -Path ((Get-Endpoint 'fsPush') + '?path=' + $enc) -BodyFile $localFull
                if ($resp.ExitCode -ne 0) {
                    Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $($resp.Url) (curl 退出码 $($resp.ExitCode))" '先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .'
                }
                Handle-Response $resp.Text
            }
            'pull' {
                if ($sub.Count -lt 1) {
                    Exit-Contract 1 'BAD_ARG' 'mcadb pull: 需要 <远端相对路径> [本地路径]' '例子：mcadb pull logs/latest.log ./latest.log'
                }
                $remote = [string]$sub[0]
                $local = $script:OutFile
                if (-not $local -and $sub.Count -ge 2) { $local = [string]$sub[1] }
                if (-not $local) {
                    Exit-Contract 1 'BAD_ARG' 'mcadb pull: 需要本地输出路径或 -o' '例子：mcadb pull logs/latest.log ./latest.log'
                }
                $localFull = Get-FullPath $local
                if (-not $localFull) {
                    Exit-Contract 1 'BAD_ARG' "mcadb pull: 本地输出路径无效: $local" '写绝对路径最稳'
                }
                $parent = Split-Path -Parent $localFull
                if ($parent -and -not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
                $inst = Connect-Instance $serial
                $enc = [Uri]::EscapeDataString($remote)
                $resp = Invoke-HttpRequest -Port ([int]$script:Port) -Method 'GET' -Path ((Get-Endpoint 'fsPull') + '?path=' + $enc) -OutFile $localFull
                if ($resp.ExitCode -ne 0) {
                    Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $($resp.Url) (curl 退出码 $($resp.ExitCode))" '先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .'
                }
                $bytes = [IO.File]::ReadAllBytes($localFull)
                if ($bytes.Length -gt 0 -and $bytes[0] -eq 0x7B) {
                    Handle-Response ([Text.Encoding]::UTF8.GetString($bytes))
                }
                if ($script:JsonMode) {
                    Write-JsonOk ([ordered]@{ path = [IO.Path]::GetFullPath($localFull); bytes = $bytes.Length })
                    exit 0
                }
                [Console]::Out.WriteLine("saved: $localFull ($($bytes.Length) bytes)")
                exit 0
            }
            'logcat' {
                $lines = 200
                $j = 0
                while ($j -lt $sub.Count) {
                    $t = [string]$sub[$j]
                    if ($t -eq '--lines') {
                        $j++
                        if ($j -ge $sub.Count -or $sub[$j] -notmatch '^-?\d+$') {
                            Exit-Contract 1 'BAD_ARG' 'mcadb logcat: --lines 需要正整数' '例子：mcadb logcat --lines 300'
                        }
                        $lines = [int]$sub[$j]
                    } elseif ($t -like '--lines=*') {
                        if ($t.Substring(8) -notmatch '^-?\d+$') { Exit-Contract 1 'BAD_ARG' 'mcadb logcat: --lines 需要正整数' '例子：mcadb logcat --lines=300' }
                        $lines = [int]$t.Substring(8)
                    }
                    $j++
                }
                $inst = Connect-Instance $serial
                $resp = Invoke-HttpRequest -Port ([int]$script:Port) -Method 'GET' -Path ((Get-Endpoint 'logcat') + '?lines=' + $lines)
                if ($resp.ExitCode -ne 0) {
                    Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $($resp.Url) (curl 退出码 $($resp.ExitCode))" '先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .'
                }
                Handle-Response $resp.Text
            }
            'screenrecord' {
                $fps = 5
                $seconds = 10
                $j = 0
                while ($j -lt $sub.Count) {
                    $t = [string]$sub[$j]
                    if ($t -eq '--fps') {
                        $j++
                        if ($j -ge $sub.Count -or $sub[$j] -notmatch '^-?\d+$') {
                            Exit-Contract 1 'BAD_ARG' 'mcadb screenrecord: --fps 需要正整数（上限 10）' '例子：mcadb screenrecord --fps 5'
                        }
                        $fps = [int]$sub[$j]
                    } elseif ($t -like '--fps=*') { $fps = [int]$t.Substring(6) }
                    elseif ($t -eq '--seconds') {
                        $j++
                        if ($j -ge $sub.Count -or $sub[$j] -notmatch '^-?\d+$') {
                            Exit-Contract 1 'BAD_ARG' 'mcadb screenrecord: --seconds 需要正整数（上限 30）' '例子：mcadb screenrecord --seconds 10'
                        }
                        $seconds = [int]$sub[$j]
                    } elseif ($t -like '--seconds=*') { $seconds = [int]$t.Substring(10) }
                    $j++
                }
                $body = @{ fps = $fps; seconds = $seconds }
                if ($script:OutFile) { $body['outputDir'] = $script:OutFile }
                $inst = Connect-Instance $serial
                Handle-Response (Invoke-Api 'POST' 'screenRecord' ($body | ConvertTo-Json -Compress -Depth 30))
            }
            'forward' {
                if ($sub.Count -eq 0 -or [string]$sub[0] -ne '--list') {
                    Exit-Contract 1 'BAD_ARG' 'mcadb forward: 只支持 --list（列出可转发的实例端口）' '例子：mcadb forward --list；当前版本不做真实端口转发'
                }
                $list = @(Get-Instances)
                if ($script:JsonMode) {
                    $items = @()
                    foreach ($e in $list) {
                        $items += [ordered]@{ id = [string]$e.id; port = $e.port; side = [string]$e.side }
                    }
                    Write-JsonOk ([ordered]@{ count = $items.Count; forwards = $items })
                    exit 0
                }
                if ($list.Count -eq 0) { [Console]::Out.WriteLine('没有运行中的实例'); exit 0 }
                [Console]::Out.WriteLine(('{0,-24} {1,-6} {2}' -f 'ID', 'PORT', 'SIDE'))
                foreach ($e in $list) { [Console]::Out.WriteLine(('{0,-24} {1,-6} {2}' -f $e.id, $e.port, $e.side)) }
                exit 0
            }
            'control' {
                $inst = Connect-Instance $serial
                if ($sub.Count -eq 0) {
                    Handle-Response (Invoke-Api 'GET' 'control' $null)
                } else {
                    $state = [string]$sub[0]
                    if ($state -notin @('ai', 'human')) {
                        Exit-Contract 1 'BAD_ARG' "mcadb control: 状态只能是 ai 或 human（收到 '$state'）" '例子：mcadb control ai；不带参数就是查当前状态'
                    }
                    $body = '{"state":"' + $state + '"}'
                    Handle-Response (Invoke-Api 'POST' 'control' $body)
                }
            }
            'shot' {
                $inst = Connect-Instance $serial
                # 二进制落盘也走同一个 HTTP 底座（-o），shot 不再自己拼 curl。
                $tmp = [IO.Path]::GetTempFileName()
                try {
                    $resp = Invoke-HttpRequest -Port ([int]$script:Port) -Method 'GET' -Path (Get-Endpoint 'shot') -OutFile $tmp
                    if ($resp.ExitCode -ne 0) {
                        Exit-Contract 2 'CANNOT_CONNECT' "mcadb: 连不上 $($resp.Url) (curl 退出码 $($resp.ExitCode))" '先跑 mcadb devices 确认实例在跑、端口对不对；没起就 mcadb launch --project .'
                    }
                    $bytes = [IO.File]::ReadAllBytes($tmp)
                } finally { Remove-Item -LiteralPath $tmp -ErrorAction SilentlyContinue }
                if ($bytes.Length -lt 8 -or $bytes[0] -ne 0x89 -or $bytes[1] -ne 0x50 -or $bytes[2] -ne 0x4E -or $bytes[3] -ne 0x47) {
                    Handle-Response ([Text.Encoding]::UTF8.GetString($bytes))
                }
                if ($script:JsonMode) {
                    # --json 时 stdout 只能有 JSON，图片必须落盘，路径放 data.path。
                    $path = $script:OutFile
                    if (-not $path) {
                        $path = Join-Path ([IO.Path]::GetTempPath()) ("mcadb-shot-" + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff') + '.png')
                    }
                    [IO.File]::WriteAllBytes($path, $bytes)
                    Write-JsonOk ([ordered]@{ path = [IO.Path]::GetFullPath($path); bytes = $bytes.Length })
                    exit 0
                }
                if ($script:OutFile) {
                    [IO.File]::WriteAllBytes($script:OutFile, $bytes)
                    [Console]::Out.WriteLine("saved: $script:OutFile")
                } else {
                    $so = [Console]::OpenStandardOutput()
                    $so.Write($bytes, 0, $bytes.Length)
                    $so.Flush()
                }
                exit 0
            }
            'version' {
                # mod 版本只能问运行时：读注册表里那条实例的 /api/health。
                # 没实例 / 端点不给 version 就是 null，但命令本身仍然成功（退出码 0）。
                $cli = Get-CliVersion
                $api = Get-ApiVersion
                $mod = $null
                $note = 'mod: null（没有运行中的实例，取不到版本）'
                $inst = $null
                $reg = @(Get-Instances)
                if ($serial) {
                    $inst = Resolve-Instance $serial
                } elseif ($reg.Count -eq 1) {
                    $inst = $reg[0]
                }
                if ($null -ne $inst) {
                    $v = Get-ModVersion $inst
                    if ($v) {
                        $mod = $v
                        $note = "mod: 从实例 $($inst.id) 的 $(Get-Endpoint 'health') 读到（端口 $($inst.port)）"
                    } else {
                        $note = "mod: null（实例 $($inst.id) 的 $(Get-Endpoint 'health') 没给出 version）"
                    }
                } elseif ($reg.Count -gt 1) {
                    $note = 'mod: null（有多个实例，不确定问哪个；用 -s <id> 指定）'
                }
                if ($script:JsonMode) {
                    Write-Note $note
                    Write-JsonOk ([ordered]@{ cli = $cli; mod = $mod; api = $api })
                    exit 0
                }
                [Console]::Out.WriteLine("cli: $cli")
                [Console]::Out.WriteLine("mod: " + $(if ($null -eq $mod) { 'null' } else { $mod }))
                [Console]::Out.WriteLine("api: $api")
                [Console]::Out.WriteLine($note)
                exit 0
            }
            'help' {
                if (-not $script:JsonMode) { Show-Help; exit 0 }
                Write-JsonOk ([ordered]@{
                        commands = Get-CommandSchema
                        global   = Get-GlobalSchema
                    })
                exit 0
            }
            default {
                if (-not $script:JsonMode) { Show-Help }
                Exit-Contract 1 'UNKNOWN_COMMAND' "未知子命令: $cmd" ('先跑 mcadb help --json 看全部子命令（' + ((Get-CommandNames) -join '/') + '）')
            }
        }
    } catch {
        Exit-Contract 2 'UNEXPECTED' "mcadb: $($_.Exception.Message)" '参数写法先看 mcadb help --json；连不上就先跑 mcadb devices，没起就 mcadb launch --project .'
    }
}
# command/shell 共用的请求体：两者都走 clientcommand POST。
function Invoke-CommandLike([string[]]$Sub, [string]$Label, [string]$Serial) {
    if ($Sub.Count -eq 0) {
        Exit-Contract 1 'BAD_ARG' ($Label + ': 缺少指令文本') ('例子：' + $Label + ' "list"；不确定能发什么就先 mcadb help --json')
    }
    $text = $Sub -join ' '
    if ([string]::IsNullOrWhiteSpace($text)) {
        Exit-Contract 1 'BAD_ARG' ($Label + ': 指令文本为空') ('例子：' + $Label + ' "list"')
    }
    $body = '{"command":' + ($text | ConvertTo-Json -Compress) + '}'
    $inst = Connect-Instance $Serial
    Handle-Response (Invoke-Api 'POST' 'clientcommand' $body)
}

#!/usr/bin/env bash
# 通用层：mc-adb HTTP 客户端 + 分段计时。
#
# 这一层不含任何项目专属的东西——没有世界种子、没有门禁断言，也不认具体哪个仓库。
# 所有可变项走环境变量（VB_PORT / VB_BASE / 超时 / VB_OUT_DIR / VB_RUN_DIR / VB_SCENE）。
# 由 mc-adb 的 reusable workflow `visual-shot.yml` 调用。
#
# 用法：在场景脚本里 `. "$VB_LIB_DIR/lib.sh"`（或按相对路径 source），调用者自己负责 set -euo pipefail。

# Windows 的 Git Bash（MSYS2）会在启动原生程序前「猜路径」：任何含 / 的参数都被
# 改写成 C:/Program Files/Git/...，于是 JSON 体里的 "/execute ..." 到了游戏里变成
# "C:/Program Files/Git/execute ..."（实测回包原文）。含冒号的字符串它不动，所以
# 只有一部分指令会坏——最难查。这一层发的全是 JSON 体和 URL，一律关掉这项改写。
# Linux/云端没有这个变量，设了也无副作用。
export MSYS_NO_PATHCONV=1
export MSYS2_ARG_CONV_EXCL='*'
export MSYS2_ENV_CONV_EXCL='*'

# ---------------------------------------------------------------- 目录约定
# 输出目录由 workflow 固定为 ci-visual-out/<scene>/（调用方只给场景名，不许自己指路径：
# artifact 路径是回流契约，一散就没人找得到图）。VB_OUT_DIR / VB_SHOT_DIR / VB_RUN_DIR
# 都从这里派生。
VB_SCENE="${VB_SCENE:-default}"
VB_OUT_DIR="${VB_OUT_DIR:-${GITHUB_WORKSPACE:-$PWD}/ci-visual-out/${VB_SCENE}}"
VB_SHOT_DIR="${VB_SHOT_DIR:-${VB_OUT_DIR}/shots}"
# 客户端运行目录（runClient 的工作区）。MDG 项目默认在检出根的 run/。
VB_RUN_DIR="${VB_RUN_DIR:-${GITHUB_WORKSPACE:-$PWD}/run}"

# ---------------------------------------------------------------- HTTP 客户端
VB_PORT="${VB_PORT:-25599}"
VB_BASE="${VB_BASE:-http://127.0.0.1:${VB_PORT}}"
# 建世界最长 180 s（scaffold 侧的 CREATE_TIMEOUT_MS），HTTP 超时必须比它宽。
VB_HTTP_TIMEOUT="${VB_HTTP_TIMEOUT:-60}"
# JSON 字符串转义只做两件事：反斜杠、双引号。游戏指令里不会有控制字符，
# 所以**不用 python**——Windows 的 Git Bash（MSYS2）会把带 / 的字符串当路径改写
# （参数和环境变量都改），`/execute ...` 到游戏里变成 `C:/Program Files/Git/execute ...`
# （实测回包原文）。纯 bash + sed 转义，压根不经过原生程序的参数，绕开这条改写。
vb_json_str() {
    local s=$1
    s=${s//\\/\\\\}
    s=${s//\"/\\\"}
    printf '%s' "$s"
}

vb_curl() { curl -sS --max-time "$VB_HTTP_TIMEOUT" "$@"; }

# GET <path>
vb_get() { vb_curl "$VB_BASE$1"; }

# POST <path> <json-body>
vb_post() { vb_curl -H 'Content-Type: application/json' -X POST --data "$2" "$VB_BASE$1"; }

# 调 scaffold 注册函数：vb_call client.createWorld '{"name":"x","seed":"1"}'
vb_call() {
    local args="${2:-}"
    [ -n "$args" ] || args='{}'
    vb_post /api/call "{\"name\":\"$1\",\"args\":$args}"
}

# 发一条游戏指令（客户端指令优先，否则交服务端）。参数里带引号/空格也安全：
# JSON 转义走 vb_json_str（纯 bash），不吃 shell 的亏。
#
# 指令文本也走**环境变量**式的 JSON 体，不走命令行参数：Windows 的 Git Bash（MSYS2）
# 会把以 / 开头的参数当路径改写成 C:/Program Files/Git/...，于是 `/execute ...`
# 到游戏里变成 `C:/Program Files/Git/execute ...`（实测：回包原文就是这句）。
vb_cmd() {
    vb_post /api/clientcommand "{\"command\":\"$(vb_json_str "$1")\"}"
}

# 以**服务端控制台**身份（权限 4）执行一条指令：scaffold 的 mc.runCommand。
#
# 为什么要这个而不只用 vb_cmd：vb_cmd 走 /api/clientcommand，它先在客户端指令表里找，
# 找不到才转发服务端 —— 但只要指令的**第一个词**同时存在于客户端指令表（NeoForge 把
# 客户端 / 服务端两张表并给补全用），scaffold 就判「这是客户端指令」，直接回
# unknown_command，永远到不了服务端。worldbox 的客户端侧注册了 /worldbox view，
# 于是所有 /worldbox 服务端子指令都会被这条规则吃掉（实测：setup / sim / ui 全是
# unknown_command）。服务端指令一律走这里。
vb_server_cmd() {
    vb_call mc.runCommand "{\"command\":\"$(vb_json_str "$1")\"}"
}

# 拍一张整帧 PNG 到 <file>。只存盘，绝不回看。
vb_shot() {
    mkdir -p "$(dirname "$1")"
    vb_curl --max-time 120 -o "$1" "$VB_BASE/api/screen/shot"
}

# 等 /api/health 报 client=true（客户端侧 scaffold 已起来）。
# vb_wait_client <超时秒> [日志文件]
vb_wait_client() {
    local limit="${1:-600}" log="${2:-}" i
    for ((i = 0; i < limit; i++)); do
        if vb_get /api/health 2>/dev/null | grep -q '"client":true'; then
            return 0
        fi
        # 客户端进程已经死了就别干等了
        if [ -n "$log" ] && [ -f "$log" ] && grep -qa -m1 -E 'Process .* finished with non-zero|BUILD FAILED' "$log"; then
            echo "[vb] 客户端进程已退出，看 $log" >&2
            return 1
        fi
        sleep 1
    done
    echo "[vb] 等客户端超时（${limit}s）" >&2
    return 1
}

# ---------------------------------------------------------------- 分段计时
# 只打「标记名 + 绝对毫秒」，谁开始谁结束由汇总阶段按标记名配对算，
# 这样跨 shell step 的分段（环境 / 构建、 客户端 / 拍图、 收尾）也能串起来。
VB_TIMING_FILE="${VB_TIMING_FILE:-${VB_OUT_DIR}/timing.tsv}"

vb_mark() {
    mkdir -p "$(dirname "$VB_TIMING_FILE")"
    printf '%s\t%s\n' "$1" "$(date +%s%3N)" >>"$VB_TIMING_FILE"
}

# 读标记表，按固定配对打印分段耗时（秒），并可选写进 $GITHUB_STEP_SUMMARY。
vb_timing_summary() {
    [ -f "$VB_TIMING_FILE" ] || { echo "(没有计时数据 $VB_TIMING_FILE)"; return 0; }
    awk -F'\t' '
        { t[$1] = $2 }
        # 两端标记都在才算得出耗时；缺一端就报「未测到」，不要把缺项当 0 算成天文数字
        function span(a, b) { return ((a in t) && (b in t)) ? (t[b] - t[a]) / 1000.0 : -1 }
        END {
            n = split("env build client shoot teardown total", names, " ")
            label["env"]      = "环境准备"
            label["build"]    = "构建"
            label["client"]   = "客户端启动"
            label["shoot"]    = "拍图"
            label["teardown"] = "收尾"
            label["total"]    = "一轮总耗时"
            d["env"]      = span("t0",           "env_end")
            d["build"]    = span("build_start",  "build_end")
            d["client"]   = span("client_start", "client_ready")
            d["shoot"]    = span("client_ready", "shoot_end")
            d["teardown"] = span("shoot_end",    "teardown_end")
            d["total"]    = span("t0",           "teardown_end")
            print "分段耗时（秒）"
            for (i = 1; i <= n; i++) {
                k = names[i]
                if (d[k] < 0) printf "  %-12s  未测到\n", label[k]
                else          printf "  %-12s  %6.1f\n", label[k], d[k]
            }
        }
    ' "$VB_TIMING_FILE" >"${VB_TIMING_FILE%.tsv}.txt"
    cat "${VB_TIMING_FILE%.tsv}.txt"

    if [ -n "${GITHUB_STEP_SUMMARY:-}" ] && [ -f "${VB_TIMING_FILE%.tsv}.txt" ]; then
        {
            echo '### 分段耗时'
            echo '```'
            cat "${VB_TIMING_FILE%.tsv}.txt"
            echo '```'
        } >>"$GITHUB_STEP_SUMMARY"
    fi
}

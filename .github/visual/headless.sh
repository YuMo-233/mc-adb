#!/usr/bin/env bash
# 通用层：把一台无显卡、无声卡的 Linux 机器变成能跑 Minecraft 客户端的机器。
#
# 做的事：假显示器（Xvfb）+ 软件渲染（Mesa llvmpipe）+ 空音频设备（OpenAL null driver）。
# 不认任何模组名 / 仓库名，整块可搬到 mc-adb。
#
# 为什么不用 xvfb-run：Gradle 守护进程是在**它自己启动时**的环境里 fork 游戏 JVM 的，
# 不继承调用方的环境变量。xvfb-run 是给单条命令开个临时 DISPLAY，那个 DISPLAY
# 到不了游戏进程。所以这里自己起一个常驻 Xvfb（:99）并把 DISPLAY 写进
# $GITHUB_ENV，让后面所有 step（含守护进程）都在同一个 DISPLAY 下。
set -euo pipefail

DISPLAY_NUM="${VB_DISPLAY_NUM:-99}"
SCREEN_GEOMETRY="${VB_SCREEN_GEOMETRY:-1280x800x24}"
export DISPLAY=":${DISPLAY_NUM}"

echo "== 安装系统包 =="
# 包列表按 MC 大版本分支（VB_MC_MAJOR，默认 1.21）。换大版本时先在这里加一行，
# 别让「跑起来了但缺库」这种问题在场景里才炸出来。
MC_MAJOR="${VB_MC_MAJOR:-1.21}"
# fonts-noto-cjk：AUI 这类界面层自己排 HTML、走系统字体栈，runner 上没 CJK 字体时中文全是方块
# （原版 MC 自己画的字走内置 unicode 页，不受影响）。这是所有用 AUI 的模组共用的能力，放通用层。
case "$MC_MAJOR" in
  1.21*|1.22*)
    # 1.21/1.22 都是 LWJGL 3.3.3 + GLFW：Xvfb、GLX 客户端库、llvmpipe DRI、OpenAL，外加 CJK 字体
    MC_PKGS=(xvfb mesa-utils libgl1-mesa-dri libglx-mesa0 libopenal1 fonts-noto-cjk)
    ;;
  *)
    echo "【注意】没为 MC ${MC_MAJOR} 钉过系统包列表，按 1.21 那套试跑；跑不起来先补这里" >&2
    MC_PKGS=(xvfb mesa-utils libgl1-mesa-dri libglx-mesa0 libopenal1 fonts-noto-cjk)
    ;;
esac
NEED_PKGS=()
for pkg in "${MC_PKGS[@]}"; do
  case "$pkg" in
    xvfb)             command -v Xvfb    >/dev/null || NEED_PKGS+=("$pkg") ;;
    mesa-utils)       command -v glxinfo >/dev/null || NEED_PKGS+=("$pkg") ;;
    *)                dpkg -s "$pkg" >/dev/null 2>&1 || NEED_PKGS+=("$pkg") ;;
  esac
done
if [ ${#NEED_PKGS[@]} -gt 0 ]; then
  echo "缺：${NEED_PKGS[*]}"
  # 抗抖动：runner 拉 archive.ubuntu.com 偶尔掉到 64.8 kB/s（实测整步卡 19 分 56 秒），
  # 加超时与重试让 apt 自己重连，别整轮卡死。Keep-Downloaded-Packages 保证 deb 留在
  # /var/cache/apt/archives 里，回填缓存用。
  APT_OPTS=(-o Acquire::Retries=3 -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o APT::Keep-Downloaded-Packages=true)
  # deb 缓存：Actions 每轮都是新机器，只有 actions/cache 能把上一轮下载的 .deb 带过来
  # （workflow 里 path: ~/.visual-deb-cache 的那一步）。本脚本只管复用与回填。
  # fonts-noto-cjk 一个包就 61.2 MB，这部分别再每轮现下。
  DEB_CACHE="${HOME}/.visual-deb-cache"
  mkdir -p "$DEB_CACHE" 2>/dev/null || true

  # 命中判据：缺失的每个包在缓存里都有对应 deb（文件名形如 <包名>_<版本>_<架构>.deb）
  DEB_CACHE_READY=1
  for pkg in "${NEED_PKGS[@]}"; do
    if ! compgen -G "${DEB_CACHE}/${pkg}_*.deb" >/dev/null; then
      DEB_CACHE_READY=0
      break
    fi
  done

  DEB_VIA_CACHE=0
  if [ "$DEB_CACHE_READY" -eq 1 ]; then
    # 命中：deb 拷回 apt 下载目录，只拉索引（约 3 秒），安装不再联网下载包体
    if sudo cp -f "${DEB_CACHE}"/*.deb /var/cache/apt/archives/ 2>/dev/null \
      && sudo apt-get update -qq "${APT_OPTS[@]}" \
      && sudo apt-get install -y --no-install-recommends --no-download "${APT_OPTS[@]}" "${NEED_PKGS[@]}"; then
      echo "deb 缓存命中：$(find "$DEB_CACHE" -maxdepth 1 -name '*.deb' | wc -l) 个包，跳过下载"
      DEB_VIA_CACHE=1
    else
      # 缓存里的 deb 与索引对不上（仓库更新过）等：按未缓存处理，重新拉一次
      echo "deb 缓存失效，回退 apt"
    fi
  fi

  if [ "$DEB_VIA_CACHE" -eq 0 ]; then
    # 未命中：先只下载 deb（含依赖）存进缓存，再照常安装；任一环节失败就退回纯 apt
    if sudo apt-get update -qq "${APT_OPTS[@]}" \
      && sudo apt-get install -y --no-install-recommends --download-only "${APT_OPTS[@]}" "${NEED_PKGS[@]}" \
      && sudo cp -f /var/cache/apt/archives/*.deb "${DEB_CACHE}/"; then
      # 上面是 sudo 拷的，文件属 root；改回当前用户，免得下一步 actions/cache 打包时读不到
      sudo chown -R "$(id -u):$(id -g)" "$DEB_CACHE" 2>/dev/null || true
      echo "deb 缓存未命中：已下载并存入缓存（$(find "$DEB_CACHE" -maxdepth 1 -name '*.deb' | wc -l) 个 deb）"
    else
      echo "deb 缓存失效，回退 apt"
      sudo apt-get update -qq "${APT_OPTS[@]}" || true
    fi
    sudo apt-get install -y --no-install-recommends "${APT_OPTS[@]}" "${NEED_PKGS[@]}"
  fi
else
  echo "系统包齐全，跳过 apt"
fi
# 自证：字体包装上了不等于 fontconfig 认得中文。这里打一行「系统可见的 CJK 字体数」，
# 面板里中文变方块时先看这行是不是 0（0 = 字体包没装或没被 fontconfig 扫到）。
if command -v fc-list >/dev/null; then
  CJK_FONTS=$(fc-list :lang=zh family 2>/dev/null | wc -l)
  echo "fontconfig 可见 CJK 字体条目：${CJK_FONTS}（0 = 中文会渲染成方块）"
  fc-match -s 'sans-serif:lang=zh-cn' 2>/dev/null | head -1 | sed 's/^/中文字体匹配：/'
fi

echo "== 软件渲染环境变量 =="
# llvmpipe = Mesa 的纯 CPU 光栅器。强制走它，避免 runner 上没有 DRI 设备时选到失败路径。
export LIBGL_ALWAYS_SOFTWARE=1
export GALLIUM_DRIVER=llvmpipe
# 这几个变量是本脚本起的进程树用的；写进 GITHUB_ENV 让后续 step 也吃到
if [ -n "${GITHUB_ENV:-}" ]; then
  {
    echo "DISPLAY=${DISPLAY}"
    echo "LIBGL_ALWAYS_SOFTWARE=1"
    echo "GALLIUM_DRIVER=llvmpipe"
  } >>"$GITHUB_ENV"
fi

echo "== 空音频设备（OpenAL soft null driver）=="
# runner 上没有声卡。OpenAL soft 的 null 驱动会给出一个能正常打开的假设备，
# 让客户端的 SoundEngine 走完初始化，而不是抛 "Failed to init audio"。
cat >"$HOME/.alsoftrc" <<'EOF'
[general]
drivers = null
EOF
echo "写入 $HOME/.alsoftrc"

echo "== 起 Xvfb =="
if [ -e "/tmp/.X${DISPLAY_NUM}-lock" ]; then
  echo "【注意】/tmp/.X${DISPLAY_NUM}-lock 已存在，可能已有 Xvfb 占着 ${DISPLAY}"
fi
rm -f "/tmp/.X${DISPLAY_NUM}-lock" "/tmp/.X11-unix/X${DISPLAY_NUM}" 2>/dev/null || true
Xvfb "${DISPLAY}" -screen 0 "${SCREEN_GEOMETRY}" -nolisten tcp >/tmp/xvfb.log 2>&1 &
XVFB_PID=$!
sleep 2
if ! kill -0 "$XVFB_PID" 2>/dev/null; then
  echo "【失败】Xvfb 起不来，日志：" >&2
  cat /tmp/xvfb.log >&2
  exit 1
fi
echo "Xvfb pid=$XVFB_PID DISPLAY=$DISPLAY screen=$SCREEN_GEOMETRY"
if [ -n "${GITHUB_ENV:-}" ]; then echo "VB_XVFB_PID=${XVFB_PID}" >>"$GITHUB_ENV"; fi

echo "== GL 渲染器自证 =="
if command -v glxinfo >/dev/null; then
  glxinfo -B 2>&1 | sed -n '1,25p' || true
else
  echo "（没有 glxinfo，跳过）"
fi

echo "== 机器规格（读耗时用）=="
nproc
free -m | head -3
# 云端拍图（visual-shot）

无显卡机器上拍 Minecraft 画面的 reusable workflow：ubuntu-latest + Xvfb + Mesa llvmpipe
起一个开发态客户端，通过本模组的 HTTP 接口摆场景、拍 PNG、出统计数字。
本机客户端只留给人眼观感、手感调参、合并前真机终验。

## 调用方长什么样

```yaml
name: visual
on:
  workflow_dispatch:
    inputs:
      seed:
        type: string
        default: '20261206'

jobs:
  shot:
    uses: YuMo-233/mc-adb/.github/workflows/visual-shot.yml@visual-v1
    with:
      scene: worldbox/g168
      scenario: ci/visual/scenario/worldbox/three-cities.sh
      prep_script: ci/visual/prep-yumoai.sh
      seed: ${{ inputs.seed }}
```

- 版本一律写 `@<tag>`（如 `visual-v1`），不写 `@main`；workflow 内部取工具脚本也用同一个 ref。
- 工具脚本只从 `ci-visual/` 引用，**不要拷进调用方仓库**（拷进去就会多份漂移）。
- 产物目录由 workflow 固定为 `ci-visual-out/<scene>/`，调用方只给 `scene`，不许自己指路径。

## 输入

| 输入 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `scene` | 是 | — | 场景名，也是产物目录名 |
| `scenario` | 是 | — | 场景脚本（调用方仓库内），负责摆场景与拍照 |
| `prep_script` | 否 | 空 | 准备脚本：发布本地 Maven 工件、抄 `options.txt` 等 |
| `gate_script` | 否 | 空 | 判据脚本；非 0 退出即判本次失败 |
| `scenario_args` | 否 | 空 | 传给场景脚本的参数 |
| `seed` | 否 | 空 | 世界种子，透传为 `VB_WORLD_SEED` |
| `java_version` | 否 | `21` | JDK 大版本，换 MC 版本时由调用方指定 |
| `mc_major` | 否 | `1.21` | 决定 `headless.sh` 装哪套系统包 |
| `build_task` | 否 | `build` | 调用方项目的构建任务 |
| `run_client_task` | 否 | `runClient` | 起客户端的 gradle 任务 |
| `client_args` | 否 | 空 | 额外程序参数；**别传窗口尺寸**（MDG 的 `--args` 会覆盖入口参数） |
| `cold` | 否 | `false` | 跳过 Gradle 缓存恢复，量冷启动耗时 |
| `artifact_name` | 否 | `visual-<仓库名>-<run_number>` | 产物名 |
| `timeout_minutes` | 否 | `45` | job 超时 |
| `scaffold_ref` | 否 | `visual-v1` | 工具层版本（开发期可指分支） |

## 场景脚本可用的环境与函数

`lib.sh`（`ci-visual/.github/visual/lib.sh`）提供：

- 目录：`VB_OUT_DIR`、`VB_SHOT_DIR`、`VB_RUN_DIR`、`VB_TIMING_FILE`；
- HTTP：`vb_get` / `vb_post` / `vb_call` / `vb_cmd`（client.command）/ `vb_server_cmd`（`mc.runCommand`）/ `vb_shot <file>` / `vb_wait_client`；
- 计时：`vb_mark <name>`（`t0` / `env_end` / `build_start` / `build_end` / `client_start` / `client_ready` / `shoot_end` / `teardown_end`）。

服务端指令一律走 `vb_server_cmd`：`/api/clientcommand` 只在客户端指令表找不到时才转发服务端，
只要根节点在客户端也注册过（NeoForge 会把两张表并给补全），就永远到不了服务端。

## 拿产物

```sh
gh run download <run-id> -n visual-<仓库名>-<run-number> -D ci-visual-out
```

里面是 `shots/*.png`、`timing.txt`、`png-stats.txt`、`client.log`。
**图只存盘，不要用 Read 回看**（会话会被图片撑爆）；看数字。

## 新仓库接入：先把产物保留期设成 7 天

Actions 产物与日志的仓库默认保留期，新仓库是 **90 天**。接入云端拍图前先改成 7 天，
否则截图、jar、客户端日志会长期占存储额度：

```sh
# 改成本仓库（把 <owner>/<repo> 换成实际仓库）
gh api -X PUT repos/<owner>/<repo>/actions/permissions/artifact-and-log-retention -F days=7

# 回读确认，应输出 {"days":7}
gh api repos/<owner>/<repo>/actions/permissions/artifact-and-log-retention
```

- **默认值只管将来的上传**：已存在的产物保留原来的到期日，不会被改短（存量不追溯）。
- `upload-artifact` 步骤里写 `retention-days` 可覆盖仓库默认值：本仓库 `build.yml` 与
  `visual-shot.yml` 都显式写 7；worldbox 的 `visual-spike.yml` 例外用 14 天。
- 不写 `retention-days` 的上传就吃仓库默认值。此前三个仓库默认全是 90 天，漏网的产物
  （如 yumoai `build.yml` 的 `llama-server-log`）能躺三个月。
- 额度：Actions 计算分钟对 public 仓库免费；Free 计划存储 500 MB（与 Packages 共池）。
  官方计费文档把计量范围写在「私有仓库」下，但别把 public 仓库当无限。

## 新项目接入

1. 先把产物与日志默认保留期设成 7 天（见上一节）。
2. 复制上面的薄壳 workflow，改 `uses` 的版本、`scene`、`scenario`。
3. 写自己的场景脚本；把本机 `run/options.txt` 抄一份（云端缺键会用内置默认值回填，像素一比就假红）。
4. 手动跑一次，artifact 里应有 PNG + `png-stats.txt` + `timing.txt`，把第一轮
   `unique_colors / nonblack_ratio / mean_brightness` 记成该项目基线。

同技术栈（NeoForge 1.21 + MDG）半天能出第一张云图；不同加载器或 MC 版本另做一次 spike。

## 边开发边接入

每加一个画面特性，同一个 PR 里加一条场景（固定种子 / 固定机位 / 干净帧 + 结构判据），跑一次出基线。
云端独有渲染差异设 30 分钟排查上限，超时就记「云端已知差异」改结构判据或留本机，
**不为软件渲染改产品渲染**。

## 云端字体（CJK）

云端已装 CJK 字体（`headless.sh` 里 `MC_PKGS` 含 `fonts-noto-cjk`），AUI 画的界面中文能正常出字形。
如果文字仍显示成方块，先查是不是字体包没装上：看环境准备那一步的日志里
「fontconfig 可见 CJK 字体条目」是不是 0（0 就是没装上）。

## 本机跑同一套脚本的两个坑（Windows / Git Bash）

1. **调 Windows python 必须 `cygpath -w` 转路径**。Git Bash 里脚本位置是 `/c/...` 形式，
   Windows 版 python 打不开，`frame_nonblack` 会恒返回 0——表现是「每张图都黑带、重拍 3 次
   仍失败」，重拍机制形同虚设。场景脚本已做处理（有 cygpath 就转，云端没有 cygpath 走原样），
   自己写新脚本时照这个做。
2. **本机要显式指 `VB_RUN_LOG`**（例如 `build/visual-client-local.log`）。不指的话脚本去读默认的
   `build/visual-client.log`，名牌诊断一行都看不到，「等名牌画稳定」会空等满 180 秒才继续。
   本机客户端 stdout 是 GBK，读中文日志先 `iconv -f GBK -t UTF-8`。

## 哪类验收能上云：三档口径

| 档位 | 例子 | 去哪跑 | 判据 |
|---|---|---|---|
| **UI 观感** | 居中、配色、字体、好不好看 | **只能本机** | 人眼。软件渲染下 AUI 面板会画成暗块，像素没有参考价值 |
| **UI 交互逻辑** | 点不点得中、点了游戏状态变没变 | **可以上云** | `/api/input/tap`、`/api/input/key` 发输入，`/api/screen/ui` 拿 UI 树取包围盒，**断言读游戏状态**（如城数 +1），不读像素 |
| **世界内画面** | 名牌、地形、精灵、血迹火焰 | **云端主力** | 像素级（透视 01/05/06）或结构判据（正交/贴地） |

### 交互逻辑上云怎么写（坐标系别搞错）

- 窗口固定 **854×480**，`guiScale` 自动时是 **2**，所以 `/api/input/tap` 的坐标系是 **427×240**
  （GUI 缩放后坐标；`/api/screen/state` 的 `screen.width/height/scale` 可以查到当前值）。
  `/api/input/cursor`、`/api/input/move` 那套是**窗口物理像素**，两套别混。
- **按钮包围盒必须来自 `/api/screen/ui` 的 UI 树，不许从截图上量**。截图在软件渲染下不可信，
  UI 树给的是布局坐标，与渲染后端无关。

```bash
# 1) 拿 UI 树，找到目标按钮的 x/y/width/height（GUI 缩放坐标）
vb_get /api/screen/ui > "$VB_OUT_DIR/ui-before.json"
# 2) 点包围盒中心（示例：按钮 x=170 y=200 w=88 h=20 → 中心 214,210）
vb_post /api/input/tap '{"x":214,"y":210}'
# 3) 断言读游戏状态，不读像素：比如建城指令后城数 +1
vb_call mc.runCommand '{"command":"/worldbox city count"}'
```

### 对照图必须同机位、同一世界时间（硬要求）

- 开/关两组对照图必须**同机位、同一世界时间**。世界时间在走时，同状态两两差分能到 **9~18%**，
  比信号本身大 5 倍，任何阈值判据都会失效。
- 进沙盘后逐维度冻住：`/execute in worldbox:sandbox run gamerule doDaylightCycle false`、
  `doWeatherCycle false`、`time set 6000`、`weather clear`；`sim tick` 之后要重设一次（模拟会推时间）。
- 拍对照图之间**不动相机**；要换机位就重拍整组。

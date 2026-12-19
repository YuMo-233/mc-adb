# mc-adb

Minecraft 版 ADB（Android Debug Bridge）。一个 **可复用的 NeoForge 核心模组**：别的模组把功能注册进来，AI（或人）通过本地 HTTP 接口或游戏内 `/scaffold` 指令查状态、调函数、定时触发——像调试一个安卓应用一样调试 Minecraft 模组。

- **Minecraft** 1.21.1 / **NeoForge** 21.1.268 / **Java** 21
- mod id：`mcadb`
- 包名：`com.yumo233.mcadb`
- 作者：郁子酱（YuMo233）

命令面唯一真相源是 **`mcadb help --json`**。本 README 不铺全量表：子命令、参数、`--json` 支不支持，都看那棵树，文档里抄一份只会漂。

## 三分钟上手

下面这一整段按顺序跑完，就是「装好 → 起来 → 查世界 → 截图 → 收工」。命令行入口是 `bin\mcadb.cmd`（PowerShell 实现，Windows 10+，自带 curl.exe），所以下面按 PowerShell 语法写。每条子命令的参数、返回体、`--json` 支不支持，一律跑 `bin\mcadb.cmd help --json` 看，不逐条在这里解释。

```powershell
# 0. 只有开发工作区需要：先构建出 jar（玩家路径从发布页直接拿 jar，跳过 0）
./gradlew build

# 1. jar 放进 run/mods —— 客户端只加载这一份，不是 build/libs 里那份
Copy-Item build\libs\mcadb-1.0.0.jar run\mods\ -Force

# 2. 起客户端：对齐 jar → 写端口 → 起游戏 → 等 /api/health → 记 PID，一步到底
bin\mcadb.cmd launch --project .

# 3. 看有哪些实例在跑（序列号、端口、PID）
bin\mcadb.cmd devices

# 4. 调一个内置函数：读 (0,64,0) 的方块是什么
bin\mcadb.cmd call mc.getBlock x=0 y=64 z=0

# 5. 截一张图落盘
bin\mcadb.cmd shot -o shot.png

# 6. 收工，停掉第 2 步起的那个客户端
bin\mcadb.cmd stop
```

跑不通时最先看这两处：`launch` 起不来读 `run\mcadb-launch.log` 和 `run\mcadb-launch.err.log`；其余子命令的 `error.hint` 已经把下一步写好了。

## 安装

**玩家 / 整合包**：把 `mcadb-1.0.0.jar` 扔进该实例的 `mods/` 目录（官方启动器默认 `.minecraft/mods/`，Windows 是 `C:\Users\<你>\AppData\Roaming\.minecraft\mods\`），用启动器正常开游戏即可。客户端和专用服务端都要装：HTTP 服务在哪个端被拉起，`mcadb devices` 才看得见哪个端。

**开发工作区**：`./gradlew build` 产出 `build/libs/mcadb-1.0.0.jar`，放到 `<工区>/run/mods/`。日常不用手动同步——`mcadb launch` 在起客户端**之前**会自动把 `run/mods/` 那份对齐到权威 jar（`build/libs/` 那份）：版本落后就覆盖，`run/mods/mcadb-1.0.0.jar.keep` 存在则只提示不覆盖，权威 jar 不存在就照常启动。

机器上有几十份工区要一起更新，用 `bin/sync-mod-jar.ps1`（`-DryRun` 先看会改哪些，一个字节都不写）。完整的加载路径、`.keep` 锁旧版、md5 自查和自检脚本见 [`docs/mod-jar-distribution.md`](docs/mod-jar-distribution.md)。

## adb 动词映射

懂 adb 的话照这张表换词就行。表里没有的动词通常也没有等价物：没有端口转发、没有 push/pull、没有日志流、没有 reboot 动词（停掉再 launch 就是重启）。完整差距矩阵见 [`docs/reports/mcadb-ci-semantics-audit.md`](docs/reports/mcadb-ci-semantics-audit.md) §3。

| adb | mcadb | 备注 |
| --- | --- | --- |
| `devices` | `mcadb devices` | 本地实例清单；多实例用 `-s <序列号>` 精确选一个 |
| `shell` | `mcadb command "list"` | 不是 OS shell：把 MC 指令文本直通给客户端 |
| `exec-out` | `mcadb call mc.getBlock x=0 y=64 z=0` | 结构化调用：具名函数 + `key=value` 或 JSON 参数，结果在信封 `data` 里 |
| `screencap` | `mcadb shot -o shot.png` | 成功返回 PNG 二进制（信封契约的例外）；加 `--json` 则图片落盘、路径放 `data.path` |
| `install` | jar 放进 `run/mods/` | 没有 install 动词；`launch` 自动跟版本，批量用 `bin/sync-mod-jar.ps1` |
| `logcat` | 读日志文件 | 开发工作区 `run/logs/latest.log`，玩家 `.minecraft/logs/latest.log`；没有日志流子命令 |
| `forward` | 不需要 | 每个实例自占一个 `127.0.0.1` 端口，用 `-s` 切，不转发 |

## 返回信封

除 `shot` 的成功路径（PNG 二进制）外，每个子命令加 `--json` 都往 stdout 吐**一个** JSON 信封：

```json
{"ok": true,  "data": { ... }}
{"ok": false, "error": {"code": "NO_INSTANCE", "message": "没有运行中的实例", "hint": "先跑 mcadb launch --project . 起一个客户端"}}
```

- `ok:false` 一定带 `error.hint`（告诉你下一句该跑什么）；`error.code` 是稳定字符串，程序里按 `code` 判分支，别匹配 `message`。
- 退出码：`0` 成功；`1` 参数/用法错（含找不到实例、多实例没写 `-s`）；`2` 连不上、空响应、没有实例；`3` 服务端明确拒绝或回的不是 JSON。`launch` 另有一个 `5` = 客户端就绪超时（见下节）。

这六条契约——单 JSON 信封、退出码语义、`ok:false` 带 `hint`、`version --json` 三版本、`help --json` 自描述、每个子命令 `--json` 都出信封——由 `bin/mcadb/contract-selftest.ps1` 验收（假端点、不读 stdin、不起任何 JVM）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb/contract-selftest.ps1
```

## 起客户端

两种方式，按省事的程度挑：

**最直接：`./gradlew runClient`**。在项目根目录跑这一条就行，起的是加载了本模组的客户端，不需要任何辅助脚本。

**顺手一点：`bin\mcadb.cmd launch --project .`**。一条指令把「对齐 jar → 写端口 → 起客户端 → 等 `/api/health` 就绪 → 记 PID」串起来；起来之后还能继续用 `mcadb` 当 adb 使（截图、调函数、直通指令）：

```bat
REM 起客户端（--project 省略时从当前目录向上找 gradlew.bat）
bin\mcadb.cmd launch --project .

REM 指定端口（写进 run\config\mcadb-common.toml，只改 [http] 那一段的 port 一行）
bin\mcadb.cmd launch --project . --port 25621

REM 停掉 launch 起的那个客户端
bin\mcadb.cmd stop
```

- 成功打印 `{"ok": true, "already": false, "serial": "Steve", "port": 25621, "pid": 12345}`，客户端留在后台继续跑。
- **幂等**：启动记录（`run/.mcadb-launch.json`）里的 PID 还活着、端口上 `/api/health` 也真回 `ok` 时，再跑一次 `launch` 只会打印 `"already": true`，不会起第二个客户端。想换端口先 `stop`。
- **`stop` 只杀启动记录里的那个 PID**，且杀之前复核命令行确实是 Minecraft 客户端（防 PID 复用）。
- 退出码：`0` 成功（含已存在）、`1` 参数错 / 没有启动记录、`5` 客户端就绪超时。详细参数见 `bin\mcadb.cmd launch --help`。

端口为什么写配置文件而不是命令行：`./gradlew runClient -Dfoo=bar` 只会把 `-D` 交给 Gradle 自己的 JVM，传不进游戏客户端；`run/config/mcadb-common.toml` 的 `[http] port` 是客户端自己读的，所以这是唯一不依赖 Gradle 的传参方式。

## 鼠标与光标（AI 接管）

AI 接管时，游戏内光标和操作系统光标按控制权分开管理：

- **AI 态**：游戏内坐标由逻辑光标决定，AI 的移动、点击、拖拽只改它；原版抓放指针时
  不再改操作系统光标位置，也不会每 tick 抓了又放。AI 非注入期，真人的移动、点击和
  滚轮在鼠标回调入口整体断开，所以不会出现按钮发白、槽位高亮、tooltip 残留，世界内
  也不会被真人转视角。屏幕顶部的「AI 操作中 · 点击接管」胶囊始终可以用真鼠标点击。
- **HUMAN 态**：逻辑光标失效，抓放、系统光标、悬停、世界视角全部回到原版行为。

这套模型的取舍见 [`docs/adr/0001-mouse-ownership.md`](docs/adr/0001-mouse-ownership.md)，
术语见 [`CONTEXT.md`](CONTEXT.md)。

配套两个调试接口，用来摆光标 / 读光标（**不做** AI 态限制 —— 人态也要能用，方便对照）：

```bash
# 读当前光标、是否被窗口抓住、当前控制态；AI 态另有 physicalX/physicalY 记录真人鼠标旁路
curl -s http://127.0.0.1:25599/api/input/cursor
# -> {"ok":true,"x":300,"y":300,"grabbed":false,"ai":true,"state":"ai",
#     "physicalX":312,"physicalY":288,"physicalSeen":true}

# 把光标移到 (300,300)，只移动、不点击；越界会被夹回窗口内。
# 坐标是窗口屏幕像素（不是 GUI 缩放坐标）；AI 态只走逻辑光标，系统光标不动。
curl -s -X POST -H "Content-Type: application/json" \
     -d '{"x":300,"y":300}' http://127.0.0.1:25599/api/input/move
# -> {"ok":true,"x":300,"y":300,"grabbed":false,"ai":true,"state":"ai",
#     "path":"logical","requestedX":300,"requestedY":300,"clamped":false}
```

对应的函数名是 `client.cursor`（无参）与 `client.move`（参数 `x`、`y`），也能走 `/api/call` 调。
注意 `POST /api/input/move` 只管光标位置，要真的点一下请用 `/api/input/tap`（后者用 GUI 坐标）。

## 配置文件在哪

配置文件**不叫** `mcadb.toml` —— NeoForge 按 `<modid>-common.toml` 落盘，所以真实文件名是 **`mcadb-common.toml`**。目录看你是谁：

| 你是什么身份 | 文件绝对在哪里 |
| --- | --- |
| 玩家 / 整合包 | `.minecraft/config/mcadb-common.toml`（Windows 官方启动器默认 `C:\Users\<你>\AppData\Roaming\.minecraft\config\`） |
| 开发工作区 | `<工作区>/run/config/mcadb-common.toml` |

两个不用翻目录的查法：

- 游戏里敲 **`/mcadb config`**（等价写法 `/scaffold config`）：一行一条打印配置目录的绝对路径、这个文件的绝对路径和「存不存在」、每个开关现在生效的值，以及哪些改动要重启、哪些保存就生效。
- 启动日志里也有一行：`[mc-adb] 配置文件目录：…，mcadb-common.toml：…`，客户端和专用服务端都会打（路径现取，跟着你的游戏目录走，不写死盘符）。

改完怎么生效：保存文件即可，NeoForge 会自己重载，不用手动 `/reload`；只有 `[http]` 的 `enabled` / `port` / `token` 需要重启客户端或服务端（HTTP 服务是启动阶段才拉起的，端口在那一步绑死 `127.0.0.1`）。

## 附录 A：给别的模组用（模组开发者）

在模组的初始化阶段把自己注册成一个具名函数（带参数 schema）：

```java
ScaffoldApi.register(
    "worldbox.spawnCitizen",
    "在指定位置生成一个市民",
    List.of(Param.intParam("x"), Param.intParam("y"), Param.intParam("z")),
    args -> { ... return Map.of("ok", true); }
);
```

注册后就能调用：`mcadb call worldbox.spawnCitizen x=10 y=64 z=20`，或 `POST /api/call {"name":"worldbox.spawnCitizen","args":{"x":10,"y":64,"z":20}}`。游戏内同一棵树挂在 `/scaffold` 下（`/mcadb` 是别名），人在游戏里也能手动试。

内置世界函数覆盖：查方块、改方块、批量填充、列实体、列玩家、传送、执行原版命令、快进 tick 等；还有调度器，能把一个函数安排成 N tick 后执行、或每 N tick 重复一次。函数名和参数 schema 用 `mcadb functions --json` 现查。

## 附录 B：同一个 config 目录里还躺着一堆别家的配置

认准自己那份，别改错（各家归各家仓库管，本仓库只管 `mcadb-common.toml`）：

| 文件 | 归谁 |
| --- | --- |
| `mcadb-common.toml` | 本项目（mc-adb） |
| `yumoai-server.toml` / `yumoai-client.toml` | YuMoAI 引擎（`yumoai`） |
| `worldbox-common.toml` / `worldbox-client.toml` | WorldBox |
| `apricityui_config.toml` | ApricityUI（界面库） |

## 许可证

本项目采用 **Apache License 2.0**，作者：郁子酱 (YuMo233)。完整条款见仓库根目录的 [`LICENSE`](LICENSE)。

- 可以自由使用、修改、再分发，包括商用，无需另行申请授权。
- 分发修改后的版本时，须保留许可证与版权声明，并注明你做了哪些改动（Apache 2.0 第 4 条）。
- 许可证不授予商标使用权，模组名称与标识不随代码一起授权。

## 状态

v1 骨架搭建中。

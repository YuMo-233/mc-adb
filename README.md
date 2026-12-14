# mc-adb（mc-adb）

Minecraft 版 ADB（Android Debug Bridge）。一个 **可复用的 NeoForge 核心模组**：别的模组把功能注册进来，AI（或人）通过本地 HTTP 接口或游戏内 `/scaffold` 指令查状态、调函数、定时触发——像调试一个安卓应用一样调试 Minecraft 模组。

- **Minecraft** 1.21.1 / **NeoForge** 21.1.268 / **Java** 21
- mod id：`mcadb`
- 包名：`com.yumo233.mcadb`
- 作者：郁子酱（YuMo233）

## 它解决什么问题

开发 NeoForge 模组时，「看世界状态 / 改方块 / 触发某个函数 / 等 N tick 再跑一次」这些事，现在只能靠进游戏手点、写临时指令、或者加一堆调试代码。AI 想帮忙，也没有一个统一的入口。

mc-adb 就是那个统一入口：

- **函数注册表**：任何模组把自己的能力注册成一个具名函数（带参数 schema），AI 就能发现并调用它。
- **本地 HTTP 接口**：`127.0.0.1` 上开一个小 HTTP 服务，外部脚本 / AI / curl 都能查状态、调函数、定时任务。
- **游戏内指令**：`/scaffold list | call | state | schedule | cancel | config`（同一棵树也挂在 `/mcadb` 下），人在游戏里也能手动试。
- **调度器**：`schedule` 一个函数在 N tick 后执行，或每 N tick 重复执行。
- **内置世界函数**：查方块、改方块、批量填充、列实体、列玩家、传送、执行原版命令、快进 tick 等。

## 给别的模组用

```java
// 在模组的初始化阶段注册自己的函数
ScaffoldApi.register(
    "worldbox.spawnCitizen",
    "在指定位置生成一个市民",
    List.of(Param.intParam("x"), Param.intParam("y"), Param.intParam("z")),
    args -> { ... return Map.of("ok", true); }
);
```

注册后，AI 通过 `POST /api/call {"name":"worldbox.spawnCitizen","args":{"x":10,"y":64,"z":20}}` 就能调用。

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

**同一个 config 目录里还躺着一堆别家的配置**，认准自己那份，别改错（各家归各家仓库管，本仓库只管 `mcadb-common.toml`）：

| 文件 | 归谁 |
| --- | --- |
| `mcadb-common.toml` | 本项目（mc-adb） |
| `yumoai-server.toml` / `yumoai-client.toml` | YuMoAI 引擎（`yumoai`） |
| `worldbox-common.toml` / `worldbox-client.toml` | WorldBox |
| `apricityui_config.toml` | ApricityUI（界面库） |

改完怎么生效：保存文件即可，NeoForge 会自己重载，不用手动 `/reload`；只有 `[http]` 的 `enabled` / `port` / `token` 需要重启客户端或服务端（HTTP 服务是启动阶段才拉起的，端口在那一步绑死 `127.0.0.1`）。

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

## 许可证

本项目采用 **Apache License 2.0**，作者：郁子酱 (YuMo233)。完整条款见仓库根目录的 [`LICENSE`](LICENSE)。

- 可以自由使用、修改、再分发，包括商用，无需另行申请授权。
- 分发修改后的版本时，须保留许可证与版权声明，并注明你做了哪些改动（Apache 2.0 第 4 条）。
- 许可证不授予商标使用权，模组名称与标识不随代码一起授权。


## 状态

v1 骨架搭建中。

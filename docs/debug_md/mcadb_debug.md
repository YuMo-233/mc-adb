# mcadb 调试手册

> 模块范围：内置 HTTP 服务、命令行客户端、实例注册表、接管层、截图 / 输入注入 / 控件树 dump / 指令直通。
> 采样基线：Minecraft 1.21.1 / NeoForge，mcadb 1.0.0，集成服（单人）实例，端口 25603，客户端窗口 854×480（GUI 缩放 2，界面坐标空间 427×240），采样日期 2026-12-04。

---

## 1. 形态与入口

两半：**游戏里的 HTTP 服务**（只绑 `127.0.0.1`）+ **命令行客户端**（Windows 下是 `bin/mcadb.cmd`，换成 shell 里调 curl 也一样）。

| 东西 | 在哪 |
|---|---|
| 端口 | 游戏目录 `config/mcadb-common.toml` 的 `[http] port`，默认 `25599`；`enabled=false` 时不起服务 |
| 鉴权 | 同一份配置的 `[http] token`，为空不校验；非空时请求带 `X-Scaffold-Token` 头或 `?token=` |
| 实例注册表 | `%APPDATA%\mcadb\instances.json`（可用环境变量改家目录），每个活着的游戏实例一行：id / port / side / world / player / pid / startedAt |
| 实例 id | 默认是玩家名；同名多开会自动加后缀（如 `Dev-28788`） |

命令行客户端常用选项：`-s <实例>` 指定实例（**多实例必须给**，不给会列出候选并以退出码 1 退出）、`-o <文件>` 截图落盘、`-t <token>` 或环境变量 `MCADB_TOKEN`。
退出码：`0` 成功 / `1` 参数错 / `2` 连不上 / `3` 服务端返回 `ok:false`。

通道自检：模组自带一条客户端指令 `/mcadbclient ping`（还有 `status`，会回报当前接管态）。世界里发它，聊天栏出现「客户端指令通道正常」就说明「HTTP → 客户端指令」这条链路是通的；不通先查这个，别接着调试别人。

## 2. 子命令

| 子命令 | 作用 | 备注 |
|---|---|---|
| `devices` | 列活着的实例 | 一行一个：id / 端口 / side / 世界 / 玩家 |
| `status` | 完整状态 JSON | 相当于 `/api/state`，含界面、玩家、世界、手持物 |
| `functions` | 列全部可调用函数 | 服务端 + 客户端，进来先跑这条 |
| `call <函数> [JSON 或 k=v ...]` | 调一个函数 | 没有 `--args`，直接跟 JSON 对象或成对的 `键=值` |
| `command <指令>` | 发一条游戏指令 | **客户端指令优先**，没人认领才交服务端；返回的 `executed` 说明谁接了、`command` 是去掉前导斜杠后的内容。`ok:true` 只代表「派发出去了」，不是服务端执行成功 |
| `shot -o <文件>` | 截图 | 落一张 PNG |
| `ui` | dump 当前界面的控件树 | 世界内是 `screen: null` |
| `control [ai｜human]` | 读/切接管态 | 不带参数只读；**只接受位置参数**，写成 `-X` 会被拒 |

## 3. HTTP 接口全表

返回都是 JSON，唯一例外是截图接口直接回 `image/png` 字节。

**核心**

| 路由 | 说明 |
|---|---|
| `GET /api/health` | 存活探测：模组名、版本、端口、side、有没有进世界、实例 id、函数总数、`lastRequestMs`（最近一次 HTTP 请求的 epoch 毫秒，读不到为 0）、`activityFile`（活动戳文件绝对路径） |
| `GET /api/functions` | 函数注册表（每条含名字、说明、参数、所属来源） |
| `POST /api/call` | 调函数，体形如 `{"name":"<函数>","args":{...}}`，参数也可写在 query 上 |
| `GET /api/state` | 界面 / 玩家 / 世界 / 手持物 |
| `GET /api/instances` | 实例注册表全量（含注册表文件路径） |
| `GET /api/control`、`POST /api/control` | 读 / 切接管态 |

**调度**（本次未验）

`GET /api/schedules`、`POST /api/schedule`、`DELETE /api/schedule/<id>`：定时/延时调用函数，上限由 `[scheduler] maxTasks` 控制。

**客户端控制层**（专服上全部不可用，会返回「client-scope endpoint is unavailable on this side」）

| 路由 | 说明 |
|---|---|
| `GET /api/screen/shot` | 整帧 PNG（窗口像素，含界面） |
| `GET /api/screen/ui` | 后台原版控件树 |
| `GET /api/screen/state` | 尺寸 / GUI 缩放 / 当前界面名 / 鼠标位置 |
| `POST /api/input/tap` | `{"x","y"}`，界面坐标 |
| `POST /api/input/swipe` | `{"x1","y1","x2","y2","durationMs"}` |
| `POST /api/input/key` | `{"key":"E"}` / `{"key":"KEYCODE_E"}` |
| `POST /api/input/text` | `{"text":"..."}` |
| `POST /api/game/enter` / `create` / `leave` | 进存档 / 建存档 / 退回标题 |

## 4. 函数清单怎么查

先 `mcadb functions`（或 `GET /api/functions`）。每条带名字、说明、参数（含默认值）和来源（内置 / 哪个模组暴露的）。

内置的那批按用途分四组：

- **看**：截图、控件树、屏幕状态、游戏状态、模组清单、注册表查询。
- **点/打**：点击、拖动、按键、输入文本。
- **走**：进存档、建存档、退到标题。
- **改世界 / 发指令**：收聊天、发指令（服务端控制台身份）、拿方块、放方块、批量填方块、拿实体、拿玩家、设时间、设天气、传送、写日志。

参数一定按清单里写的那份传：同一个动作在不同版本里参数名可能变（本次踩到 `name` 被吞，见 §7-P1），别照旧文档抄。

## 5. 操作顺序（照这个走，别自创）

1. `devices` 确认实例与端口；多实例时记下 `-s` 要用的 id。
2. `status` 读 `screen.width/height/scale` 和 `screen.name`，后面算坐标全按这套来。
3. `ui` 拿目标控件的类型 + 文本 + 位置，算中心点。
4. `call client.tap x=… y=…` 点下去。
5. 再 `ui` / `shot` 断言界面真的变了（旧屏唯一锚点消失 + 新屏唯一锚点出现）。**不许连点。**

进世界：`call client.leaveWorld` → `call client.enterWorld world=<存档名>`（名字不区分大小写，模糊匹配）→ 轮询 `status` 直到玩家和世界都不为空。
建世界：只能**不在世界里**的时候调 `client.createWorld`；在世界里调会直接返回 `already_in_world`。
截图：`shot` 出来的是窗口像素（本次 854×480），而 `ui` / `tap` 用的是 GUI 缩放后的坐标（本次 427×240）—— 两套坐标别混用，换算按 `status.screen.scale`。

## 6. 控件树怎么读

`GET /api/screen/ui`（`mcadb ui`）返回：当前界面名、宽高、`widgets` 数组。每个控件一行：类型、id（原版控件的 id 形如 `button.continue`、`editbox.0`）、可见文本、`x/y/w/h`、`active`，聚焦的还有 `focused`。

三条边界：

- **只遍历原版控件树。** 自绘 / 页面渲染（DOM 式）的界面一条都不返回，`widgets` 是空数组 —— 看到空数组先怀疑「这是不是自绘界面」，不要以为界面没打开（`screen.name` 会给出来）。
- 世界内没有控件树，`screen: null`，改用 `status` 里的玩家坐标与朝向。
- 文本是原样 dump 的（含换行），匹配用「类型 + 文本包含」，不要整串相等，尤其多语言环境下。

## 7. 坑

- **P1 参数名 `name` 会被吞。** 调用接口的外层就用 `name` 表示「要调哪个函数」，所以参数里叫 `name` 的字段一律被丢掉。实测 `client.createWorld name=dbg-1` 和 `{"name":"dbg-1"}` 都没生效，返回里 `requested` 仍是默认的 `scaffold`，新世界叫 `scaffold`、`scaffold-2`、`scaffold-3`… 换别的参数名也绕不过去（这是外层字段冲突），要么接受默认名，要么自己改存档目录名。
- **P2 合成点击打不进自绘界面。** 有界面时，`client.tap` 直接调界面对象的点击方法（不经过操作系统的鼠标事件），自绘界面收不到；`client.text` 同理走字符输入回调，自绘输入框收不到。按键反而能到（有界面走界面对象的按键回调，无界面走游戏的键盘处理器）。所以页面渲染的界面只能靠真鼠标真键盘，或者按快捷键绕（比如 <kbd>Esc</kbd> 退、<kbd>V</kbd> 开面板）。
- **P3 命令通道不在渲染线程。** `/api/clientcommand` 的客户端指令在后台线程执行。凡是会打开界面 / 切界面的客户端指令，都会抛「渲染系统被错误的线程调用」，界面初始化跑不完，紧接着客户端崩溃（本次实测：一条「打开设置页」的客户端指令把客户端打崩，崩溃报告里是叙述回调拿到空对象）。只打聊天栏的客户端指令没事。
- **P4 客户端指令只在世界里可用。** 标题界面下 `/api/clientcommand` 返回 `not_in_game`。要在标题界面做事，走原版界面点击。
- **P5 服务端派发器跑不了客户端指令。** `mc.runCommand` 是以服务端控制台身份（权限 4）执行原版指令；把客户端指令塞给它，会卡到 10 秒超时后返回 `command timed out after 10s`。
- **P6 Git Bash 会改写以 `/` 开头的指令。** 在 Git Bash 里发 `/time set day`，斜杠被当成路径、实际发出去的是 `C:/Program Files/Git/time set day`，服务端返回「执行成功」但什么都没发生。写法：指令前面多一个斜杠（`//time set day`），或设 `MSYS_NO_PATHCONV=1`，或直接用 JSON 形式发。
- **P7 接管态有三档，不是两档。** `idle`（从没注入过）、`ai`（AI 在操作，人类真实键鼠被拦）、`human`（人点过接管）。只有 `human` 会拒绝注入（返回 `human_control`，命令行退出码 3），且不会自动抢回来；`idle` 和 `ai` 的显示文案都是「未接管」，区别在允许不允许注入。第一次注入后自动转 `ai`。
- **P8 界面截图里能看到接管胶囊。** 采样中在设置类界面截图里拍到了顶部「AI 操作中 · 点击接管」的长条；同一时段世界内截图里没拍到。看到胶囊不影响读界面，但别把它当成界面的一部分。
- **P9 截图不含鼠标指针，也不含游戏窗口以外的任何东西。** 判断「点没点中」要看界面前后差异，不要指望在图上看到光标。
- **P10 一个实例连错的端口会静默失败。** 实例注册表里的端口是实例启动时写的，改了配置要重启游戏才更新；`mcadb` 连不上回退出码 2，别当成函数报错。

## 8. 卡住判定

1. `devices` 里没有目标实例 → 游戏没起、没装模组、或 `[http] enabled=false`；先看游戏日志里 HTTP 服务有没有起来。
2. `ui` 返回空 `widgets` 但 `screen.name` 有值 → 自绘界面（§6），改截图判读或换快捷键。
3. 点了没反应 → 先读 `control`：`human` 说明有人接管了；再确认是自绘界面（§7-P2）。
4. 客户端崩了 → 看崩溃报告的时间点是不是刚好在发过客户端指令之后（§7-P3）。
5. 指令「成功」但世界没变 → 检查是不是被 Git Bash 改写了（§7-P6），或指令本身是客户端指令却被服务端派发器执行（§7-P5）。
6. 连续两次 `ui` 完全一致（排除时间类文本）且点击无效 → 停，按通用方法报告，别硬试。

## 9. 缺口（还没验的）

- [ ] 调度接口（`/api/schedules`、`/api/schedule`、`DELETE /api/schedule/<id>`）的实际行为与超时/取消表现。
- [ ] 专服（dedicated server）侧的 `/api/health`、`/api/call` 与客户端接口的 404 文案。
- [ ] `client.swipe` 在界面里的真实效果（本次只验了点按与按键）。
- [ ] 带 token 的鉴权链路（本次采样 token 为空）。
- [ ] 接管胶囊在世界内为什么不出现（本次只在界面截图里拍到）。
- [ ] 多实例同时在线时的 `-s` 解析与端口冲突处理。
- [ ] 活动戳文件（`run/mcadb-activity.txt`）在真机上的落盘位置、5 秒节流窗口、只读盘时的告警文案（单测已覆盖逻辑，真机未跑）。

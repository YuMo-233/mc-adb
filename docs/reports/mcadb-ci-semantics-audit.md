# mc-adb CI 与语义审计（CI 成熟度 / 语义清单 / adb 差距矩阵 / README 评估）

> 基线：commit 889090e（= origin/main），只读审计。未跑 gradle/JVM/runClient。
> 所有 file:line 均在撰写时当场 grep/read 核验；未核验的数字一律不写。
> 与上一篇的关系：docs/reports/mcadb-interface-review.md 已完成 bin/mcadb/*.ps1 的内部结构审计（模块注册、契约漂移、耦合），本篇不重复推导其结论，只补 CI、语义面、adb 对照、README 四个角度。

## 大白话结论

1. CI 管了编译+单测+datagen+jar+Windows 自检+CLI 契约验收，但没有静态检查、没有依赖审计、没有门槛判定、没有测试报告产物；GATES.md 根本不在仓库里，盘上唯一一份 GATES.md.localbak 还是 aiscaffold 时代的老内容。
2. 两处「现在就是红的但 CI 看不见」：selftest.ps1 的模块清单检查因 contract-selftest.ps1 未注册而会失败，但 CI 不跑 selftest.ps1；build.yml:34-35 注释说「单测（含 HTTP API 那组）在这里真跑」，可 src/test 只有 3 个测试类，没有任何 HTTP 测试。
3. 语义面三层：HTTP 22 个端点、CLI 12 个子命令、函数注册表 28 个内建函数，另有游戏内 /scaffold、/mcadbclient 和 8 个客户端 mixin。CLI 六条契约由 contract-selftest.ps1 验收，但服务端失败信封 {ok:false,error:string} 没有 code/hint，对不齐契约③；HTTP-only 面（input/game/schedule）没有 CLI 入口，契约管不到。
4. 对 adb：devices/screencap/-s/wait-for-device 有等价物；shell/exec-out/sync/reboot 是变体；install/uninstall/push/pull/logcat/forward/bugreport 缺失；backup/emulator 概念不适用。
5. README 定位一句话立住了（:3），但没有安装路径、没有 adb 动词映射、没有入门式端到端流程、没有信封形状说明——懂 adb 的模型照着 README 上不了手。

---

## 1. CI 成熟度

### 1.1 覆盖了什么

| 环节 | 位置 | 证据 |
|---|---|---|
| 编译+jar | build job，ubuntu-latest | build.yml:7；./gradlew build（:45）；artifact mcadb-jar（:61-68） |
| 单测 | 同上 | ./gradlew test --no-build-cache（build.yml:37）；3 个测试类：MouseFocusRulesTest / ScaffoldConfigReportTest / MixinShadowIntegrityTest；JUnit 5.11.4（build.gradle:245）+ useJUnitPlatform（build.gradle:276） |
| datagen | 同上 | ./gradlew runData（build.yml:41） |
| jar 体积/内容报告 | 同上 | build.yml:49-58：jar_bytes（:54）、nested_jars/class_count（:56-57）、HttpApiServer 存在性（:58） |
| Windows 自检 | windows-latest job | build.yml:70；sync-mod-jar selftest（:78-79）+ mcadb CLI contract selftest（:83-84），都用 Windows PowerShell 5.1 |
| CLI 契约验收 | contract-selftest.ps1 | 六条契约：:127（契约1/2/3 信封+退出码+hint）、:151（ok:false→退出码3）、:157（契约4 version）、:169（契约5 help）、:190（契约6 每子命令出信封）；末行 CLI CONTRACT OK: <n> checks（:211） |
| 画面验收 | visual-shot.yml | 可复用工作流（workflow_call，visual-shot.yml:17），本仓库不触发；工具层 .github/visual/（client.sh/headless.sh/lib.sh/png_stats.py/plate_stats.py/frame_diff.py） |

### 1.2 缺了什么

- 静态检查：无 checkstyle/spotbugs/pmd/spotless（build.gradle 与 workflows 均 grep 无）。
- 依赖审计：无 dependabot 配置，无 dependency-review/OWASP 步骤。
- 门槛判定：GATES.md 不在仓库（git ls-files 无）；CLAUDE.md:5/10/14/40 引用它；盘上只有未跟踪的 GATES.md.localbak（941 行），内容是 aiscaffold 时代：G2 EXPECT `aiscaffold-1.0.0.jar`（GATES.md.localbak:14）、G3 CHECK `unzip -p build/libs/aiscaffold-1.0.0.jar`（:23），与现状不一致（gradle.properties:31 mod_id=mcadb；main.ps1:26 jar 名 mcadb-1.0.0.jar）。
- 失败透明度：无测试报告 artifact 上传；jar 体积只打数字，无对照基线（注释说与 main 读数对照，但无自动化）；无 step annotation。
- 缓存：build.yml 靠 setup-gradle@v4 内建缓存（:21-23），无显式 cache 步骤；visual-shot 有显式缓存（gradle key 含调用方仓库 :152；deb 缓存 :169-173）。
- GameTest：build.gradle:106-107 定义了 gameTestServer run 配置，但 src 无 @GameTest（grep 空），CI 也不跑。
- selftest.ps1 未接入 CI：模块清单 + 35 函数名单（selftest.ps1:125-161）只在本地跑。

### 1.3 已知坑（按步骤）

1. gradlew 权限位：仓库里 gradlew 是 100644，runner 上会 exit 126；build.yml:25-26 与 visual-shot.yml:156-162 都要 chmod +x（注释写明原因）。
2. gradle.properties:8 硬编码 org.gradle.java.home=C:/Program Files/Java/jdk-21.0.11，runner 必须 sed 删掉（build.yml:31-32；visual-shot.yml:156-162，两个仓库都要）。
3. 单测跑两遍：test 步骤（build.yml:37）和 build 步骤（:45，build 含 check→test）都会跑；第二遍可能命中 build cache，--no-build-cache 管不到 build 步骤。
4. build.yml:34-35 注释「单测（含 HTTP API 那组）在这里真跑」过时：src/test 没有任何 HTTP API 测试（只有 3 个类）。
5. fetch-depth 0 + fetch-tags（build.yml:12-13）无消费者：build job 没有任何步骤用 git 历史/标签（体积对照注释是人工动作）。
6. jar 体积步骤的 nested_jars/class_count 用 `|| true`（build.yml:56-57）——这是计数语义，不是吞红。
7. upload-artifact if-no-files-found: error（build.yml:66）防空 artifact；retention-days: 7（:68）。
8. contract-selftest.ps1 未注册进 main.ps1 模块清单（main.ps1:30-38 只登记 8 个模块）；CI 按路径直调所以能跑，但 selftest.ps1 的 M1 检查会因此红（selftest.ps1:78-90：onDisk 里有 contract-selftest.ps1、registered 里没有）——而 CI 不跑 selftest.ps1，这个红在 CI 上不可见。
9. 命令名单四处手工维护：cli.ps1 dispatch（cli.ps1:97-311）、--wait-for-device 白名单（cli.ps1:70）、schema.ps1 命令表（12 条）、contract-selftest.ps1 硬编码 12 个名字（contract-selftest.ps1:176）。加子命令漏改任何一处就漂移；上一篇评审已证明 help.ps1 usage 行缺 help/version（help.ps1:12-22）。
10. selftest.ps1 M2 硬编码 35 个函数名（selftest.ps1:125-161）；改任何运行时函数的名/位置就红。
11. visual-shot 缓存 key 必须含调用方仓库（visual-shot.yml:152 key 含 github.repository；:108-109 GRADLE_USER_HOME 落在工作区由 actions/cache 管）；deb 缓存按 headless.sh 内容 hash（:169-173）。
12. visual-shot 收尾/统计/计时/产物步骤全部 if: always()（:226/:234/:257/:264）；gate_script 非零退出即失败（:254-255）；artifact retention 7 天（:271-272）；失败时 tail -200 客户端日志（:277-278）。
13. 全仓库无 continue-on-error（grep 无）——不吞红；但也没有门槛汇总机制。
14. sync-mod-jar.ps1 的 -Root 默认值是机器路径（bin/sync-mod-jar.ps1:5，C:\Users\Administrator\orca\workspaces 与 D:\app）——机器专属默认，CI 上只是扫描、无害，但不可移植。
15. 本仓库自身没有画面工作流：.github/workflows 只有 build.yml + visual-shot.yml（可复用）；CLAUDE.md:25 提到 `gh workflow run visual.yml`，该文件在本仓库不存在。

---

## 2. 语义面清单

### 2.1 HTTP API（src/main/java/com/yumo233/mcadb/http/HttpApiServer.java，656 行）

通用规则：

- 只绑 127.0.0.1（HttpApiServer.java:76-79），4 线程守护池（:82）。
- Token：X-Scaffold-Token 头或 ?token=（:53、:571-581）；token 为空 = 不鉴权（:572-574）；不过则 403（:176-179）。
- 请求体上限 1 MiB（:51、:534-535）；超限抛 IllegalArgumentException → handle 的 Throwable catch → HTTP 200 + {ok:false,error:"request body too large..."}（:157-163）。注意：不是 413。
- 错误形状：{ok:false,error:string}（FunctionRegistry.java:278），无 code/hint 字段。
- 意外异常一律 200+ok:false（:157-163）；未知路径 404（:242）；方法不符 405（:259、:497）。
- 唯一二进制端点：/api/screen/shot 返回 image/png（:433 路由的 binary 标志）。

端点表（dispatch 行号）：

| 方法 | 路径 | 行 | 输入 | 输出 |
|---|---|---|---|---|
| GET | /api/health | :183 | — | {ok,mod,version,port,side,world,client,instance,functions} |
| GET | /api/functions | :188 | — | {ok,count,functions:[{name,description,params,builtin,mod,scope,exposed?}]} |
| GET | /api/instances | :193 | — | {ok,registry,count,instances} |
| POST | /api/call | :200 | body {"name","args"}；query 合并时丢弃 name/function/fn/args 调用语法键（:330-335） | 归一化结果 |
| GET | /api/state | :205 | — | world 状态 |
| GET | /api/schedules | :212 | — | {ok,schedules} |
| POST | /api/schedule | :217 | {delayTicks/intervalTicks,...} | {ok,id,intervalTicks} |
| DELETE | /api/schedule/<id> | :222-226 | — | {ok} |
| GET/POST | /api/control | :229 | {state: ai 或 human} | client.control 结果 |

客户端路由（:433-446，全部是同名函数的薄壳，:43-45 注释）：

- GET /api/screen/shot（二进制 PNG）、/api/screen/ui、/api/screen/state
- POST /api/input/tap、/api/input/swipe、/api/input/key、/api/input/text、/api/input/move；GET /api/input/cursor
- POST /api/game/enter、/api/game/create、/api/game/leave、/api/clientcommand

- client.* 函数转发到客户端线程（ScaffoldServer.java:366 invokeFunction、:211 isClientAvailable）。

### 2.2 CLI（bin/mcadb.cmd → bin/mcadb/*.ps1）

入口：mcadb.cmd（28 行）chcp 65001、透传退出码、仅双击无参时 pause；main.ps1 dot-source 8 个模块（main.ps1:30-41），$script:Token=$env:MCADB_TOKEN，ModJarName=mcadb-1.0.0.jar（main.ps1:26）。契约注释在 cli.ps1:6-9：stdout 只放一个 JSON 对象、人类文字走 stderr、每个错误分支带 error.hint、退出码 0/1/2/3。

12 个子命令（dispatch cli.ps1:97-311；--wait-for-device 白名单 cli.ps1:70）：

| 子命令 | 输入 | 输出 | 退出码 | 主要错误码 |
|---|---|---|---|---|
| devices | 无 | count/instances（读注册表，无 HTTP；cli.ps1:98-126） | 0（count=0 也是 0，schema.ps1:26） | NO_INSTANCE=2（common.ps1:51） |
| status | -s/--wait-for-device/--json | GET /api/state（cli.ps1:127-130） | 0/1/2/3 | INSTANCE_NOT_FOUND=1（common.ps1:61）、AMBIGUOUS=1（:71） |
| functions | --json | GET /api/functions（cli.ps1:131-134） | 0/1/2/3 | 同上 |
| call | <fn> json 或 k=v 或 --body-file | POST /api/call（cli.ps1:139-199） | 0/1/2/3 | BAD_ARG=1（cli.ps1:150/:158/:164/:169/:179/:187） |
| command | 文本原样透传 | POST /api/clientcommand（cli.ps1:201-211） | 0/1/2/3 | BAD_ARG=1（:203/:207） |
| shot | -o | GET /api/screen/shot 直连 curl --max-time 30（cli.ps1:234）；PNG 魔数校验（:242-243） | 成功是 PNG 不是信封；失败 2 | CANNOT_CONNECT=2（cli.ps1:238） |
| ui | --json | GET /api/screen/ui（cli.ps1:135-138） | 0/1/2/3 | 同 status |
| control | [ai 或 human] | GET/POST /api/control（cli.ps1:213-224） | 0/1/2/3 | BAD_ARG=1（:220） |
| launch | --project/--port/--timeout/--sync-jar/--json/--help | 透传 cli.ps1:28-42、自解析 client.ps1:66-204；成功信封 {ok,already,serial,port,pid} | 0/1/5 | BAD_ARG=1（client.ps1:75-83/:147）、DEVICE_NOT_READY=5（:171）、DEVICE_NOT_REGISTERED=5（:183） |
| stop | --project/--port/--json/--help | client.ps1:206-251 | 0/1 | NO_LAUNCH_RECORD=1（:224/:228）、STOP_TIMEOUT=1（:247） |
| version | --json | cli/mod/api（cli.ps1:265-299；json.ps1:78/:81/:85） | 0 | — |
| help | [子命令] [--json] | 人类文本或 --json commands+global（cli.ps1:301-309；schema.ps1） | 0 | — |

信封：{ok,data,error{code,message,hint}}（json.ps1:18-30 Write-JsonObj/Ok/Error）。

退出码表：0 成功 / 1 参数错误或找不到实例 / 2 连不上 / 3 服务端 ok:false / 5 launch 没就绪（json.ps1:60 Exit-Contract；使用点：common.ps1:51/61/71/88/101/113/139，client.ps1:75-83/:147/:171/:183/:213-217/:224/:228/:247，jar.ps1:23/:27/:38/:42，run-dir.ps1:12/:20/:21/:33，cli.ps1:39/:41/:73/:80/:90/:150-187/:203-207/:220/:238/:311/:315）。

漂移点（本次复核）：

- DEVICE_NOT_READY 同名码两个退出码：json.ps1:118=2（wait-for-device 超时）vs client.ps1:171=5（launch 就绪超时）。
- 零实例 → NO_INSTANCE 退出 2（common.ps1:51），但 schema.ps1:38 文档写「1 参数错误或找不到实例」，help.ps1:36 footer 只列 0/1/2/3、不提 5（launch 的 help 里有 5：help.ps1:76）。
- help.ps1 usage 行缺 help/version（help.ps1:12-22，上一篇评审 P1-2 的漂移仍在）。
- 错误消息中英混用：client.ps1:171/:183/:224/:247 是英文，其余多为中文。
- UNKNOWN_COMMAND 的 hint 不含 launch/stop（cli.ps1:311）。

### 2.3 函数注册表（内建 api/builtin）

- 28 个内建函数：14 个 mc.*（ServerFunctions.java:27/:32/:36/:40/:44/:48：runCommand/getWorldInfo/setTime/setWeather/chat/log；WorldFunctions.java:49/:53/:59/:68/:75/:79：getBlock/setBlock/fill/getEntities/getPlayers/teleportPlayer；DiscoveryFunctions.java:54/:59：mods/registry）+ 14 个 client.*（ClientFunctions.java:29/:31/:33/:35/:38/:43/:46/:49/:51/:53/:55/:57/:68/:83：screenshot/ui/screenState/tap/swipe/key/text/cursor/move/enterWorld/createWorld/leaveWorld/control/command）。
- 注册入口：AiScaffoldMod.java:76-78（三个 registerAll），客户端侧 ClientFunctions.registerAll；@ScaffoldExpose 注解自动挂载（core/ExposeScanner.java；FunctionRegistry.java RegisteredFunction exposed 字段；覆盖语义见 G42）。
- 名字模式 ^[a-z0-9_]+\.[a-zA-Z0-9_]+$（FunctionRegistry.java:37）。
- 参数 schema：api/Param.java、api/ParamType.java；校验失败一律 {ok:false,error}（FunctionRegistry.java）。
- 线程模型：注册表是全局 ConcurrentHashMap，invoke 只查表+校验+调用，由调用方线程处理（FunctionRegistry.java 类注释；ScaffoldServer.java:366）。

### 2.4 游戏内命令

- /scaffold 与 /mcadb 别名根（ScaffoldCommand.java:29-31、:37-40），op 级 2（:33）；9 个子命令：list/state/call/schedule/every/tasks/cancel/http/config（:42-73）。
- 输出是聊天 Component（sendSuccess/sendFailure，如 :91-96 无 world 失败），无退出码概念。
- /mcadbclient ping|status|aui（ClientCommands.java:56-61），经 RegisterClientCommandsEvent 注册（:48-55）。

### 2.5 mixin

- mcadb.mixins.json：server mixins 为空，client 8 个（src/main/resources/mcadb.mixins.json）。
- MouseHandlerMixin（鼠标回调归属闸门）、InputConstantsMixin（系统光标零触碰闸门）、MinecraftFocusMixin（焦点变化 → WindowFocusSync）、AbstractContainerScreenMixin + GuiGraphicsTooltipMixin（AI 态 tooltip 抑制）、BackupConfirmScreenMixin + ConfirmExperimentalFeaturesScreenMixin + AccessibilityOnboardingScreenMixin（无人值守启动护栏，自动按按钮）。
- @Shadow 护栏：MixinShadowIntegrityTest（build.gradle:255 注释）。

### 2.6 实例注册表

- %APPDATA%\mcadb\instances.json，可用 MCADB_HOME 覆盖（common.ps1:23-31；InstanceRegistry.java:50 FILE_NAME、:74-86）。
- launch 写启动记录 run/.mcadb-launch.json（client.ps1:58/:90/:195），stop 读它（:222）。
- InstanceRegistry 是进程级注册表，mcadb 进程启动时写一条记录（InstanceRegistry.java:30 注释）。

---

## 3. adb 语义对照差距矩阵

六条契约（contract-selftest.ps1:127/:151/:157/:169/:190）：① stdout 单 JSON 信封 ② 退出码语义 0/1/2/3 ③ ok:false 带 error.hint ④ version --json 三版本 ⑤ help --json 自描述 ⑥ 每个子命令 --json 都出信封。

| adb 动词 | 状态 | mc-adb 等价物 | 信封/退出码契约符合性 |
|---|---|---|---|
| devices | 等价 | mcadb devices（cli.ps1:98） | ①⑥ 符合；count=0 也退出 0 |
| -s 序列号 | 等价 | -s/--serial 精确匹配（common.ps1:59-65） | INSTANCE_NOT_FOUND=1（:61）、AMBIGUOUS=1（:71），符合 |
| wait-for-device | 等价 | --wait-for-device 轮询 /api/health（json.ps1:112-118） | 超时退出 2，符合；但与 launch 的退出码 5 同名漂移 |
| shell | 变体 | mcadb command 是 MC 命令透传，不是 OS shell（cli.ps1:201）；服务端是 mc.runCommand（ServerFunctions.java:27） | command 有信封+hint，符合 |
| exec-out | 变体 | mcadb call 结构化调用（cli.ps1:139）；二进制结果透传 | ①②③⑥ 符合 |
| screencap | 等价 | mcadb shot / GET /api/screen/shot（cli.ps1:226；HttpApiServer.java:433） | 成功是 PNG 二进制不是 JSON 信封（契约①例外）；失败退出 2+hint，符合 |
| install | 缺（动词） | 概念变体：jar 放 run/mods；launch --sync-jar / sync-mod-jar.ps1（sync-mod-jar.ps1:14 退出码 0/1/2） | 无信封（人类工具） |
| uninstall | 缺 | 无动词；概念上 = 从 mods 移除 jar | — |
| push/pull | 缺 | 无文件传输通道；只有 call 的 args 和 shot | — |
| sync | 变体 | sync-mod-jar.ps1 批量 jar 版本同步（退出码 0/1/2，:14；-Root 默认机器路径 :5） | 无信封 |
| logcat | 缺 | 无日志流动词；只有 run/mcadb-launch.log、client.log（visual-shot.yml:278）、mc.log | — |
| forward | 缺 | 无端口转发；多实例多端口 + -s 是替代 | — |
| reboot | 变体 | 无 restart 动词；stop+launch 组合（stop 只杀记录 PID，client.ps1:206-251） | launch/stop 有信封，符合 |
| backup | 概念不适用 | MC 世界备份是游戏 UI 流程；BackupConfirmScreenMixin 只自动确认 | — |
| bugreport | 缺 | 无等价物 | — |
| emulator | 概念不适用 | 无模拟器控制台；客户端生命周期就是 launch/stop | — |
| input | HTTP-only | /api/input/tap/swipe/key/text/cursor/move（HttpApiServer.java:436-442）；无 CLI 动词 | 契约不适用（无 CLI 入口） |

小结：六条契约只约束 CLI --json。HTTP-only 面（input/game/schedule/instances/state）没有 CLI 动词，契约管不到；服务端失败信封 {ok:false,error:string} 没有 code/hint（FunctionRegistry.java:278），对不齐契约③的 hint 要求——CLI 的 hint 来自 CLI 侧映射，服务端不提供。

---

## 4. README 评估（协调者补充范围）

目标口径：让懂 adb 的模型只读 README 就能上手。

**能直接上手的部分**：

- :1 标题 + :3 定位句「Minecraft 版 ADB…像调试安卓应用一样调试 Minecraft 模组」——定位一句话立住。
- :93-117 起客户端：两条路径（:97 gradlew runClient；:99-106 mcadb.cmd launch）、幂等（:111）、stop 只杀 PID（:112）、退出码 0/1/5（:115）——入门式、可执行。
- :50-65 真实 curl 请求/响应示例（/api/input/cursor、/api/input/move）。
- :68-91 配置文件在哪：身份→路径表 + 两种查法 + 生效方式。

**教科书式死板目录部分**：

- :10-19「它解决什么问题」功能列表——功能目录，不是调用流程。
- :22-34「给别的模组用」Java 注册 snippet——模组开发者视角。
- :13 /scaffold 子命令列表「list | call | state | schedule | cancel | config」——半个目录且不全（缺 every/tasks/http，对照 ScaffoldCommand.java:42-73）。
- :82-90 配置归属表——目录，对 AI 调用无用。

**缺口**：

- ① 无安装路径：README 全文没说 jar 从哪拿、放哪个目录；:74 只给 config 目录，没提 mods 目录。人说「装一下 mc-adb」时，AI 在 README 里找不到安装步骤。
- ② 无 adb 动词映射：懂 adb 的模型会找 devices/shell/screencap，README 没给 mcadb devices/command/shot 的对应关系，也没指向唯一真相源 mcadb help --json。
- ③ 无入门式完整流程（安装→launch→devices→call→shot→stop 端到端）。
- ④ 没提信封形状 {ok,data,error} 与六条契约。
- ⑤ 标题行 :1 「# mc-adb（mc-adb）」括号重复名（小问题）。

**入门式重写要点**（不铺全量命令表）：

1. 定位句保持在最前，加一句「命令面唯一真相源是 mcadb help --json，本 README 不铺全量表」。
2. 加「三分钟上手」：拿 jar → 放 run/mods → mcadb.cmd launch --project . → mcadb devices → mcadb call mc.getBlock x=0 y=64 z=0 → mcadb shot -o shot.png → mcadb stop。
3. 加「安装」小节：玩家路径（mods 目录 + 启动器）与开发路径（build/libs jar → run/mods，launch 自动跟版本），指向 docs/mod-jar-distribution.md。
4. 加 5-8 行 adb→mcadb 映射小表（devices/shell/command/screencap/shot/install≈jar 同步/logcat≈run 日志/forward≈多实例 -s）。
5. 功能列表、配置归属表、Java 注册示例降级为模组开发者附录或外链；保留 launch 幂等与退出码段（已是入门式）。
6. 信封形状点一次 + 指向 contract-selftest.ps1。

README 本身未改动，重写留给后续实现 worker。

---

## 附：复跑命令

```
git ls-files | grep -i gate
grep -rn "continue-on-error" .github/
grep -n "checkstyle\|spotbugs\|pmd\|spotless" build.gradle
find src/test -type f
grep -rn "@GameTest" src/
grep -n "DEVICE_NOT_READY" bin/mcadb/*.ps1
grep -n "契约" bin/mcadb/contract-selftest.ps1
```

（bin/mcadb 静态结构见 docs/reports/mcadb-interface-review.md 附录 audit.ps1。）

# mcadb 接口与耦合审查

范围：`bin/mcadb.cmd` + `bin/mcadb/*.ps1`。本轮只做静态审计与报告，不改 `bin/` 下产品代码，不做解耦修改。

复跑方式（脚本纯静态扫描，不启动 JVM、不调用 mcadb 运行时）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/mcadb-audit/audit.ps1
# 机器可读：追加 -AsJson
```

下文所有计数都来自文末粘贴的 `audit.ps1` 默认输出；引用格式为 `文件:行号`，行号同样来自该输出的 locations / landmarks。

## 大白话结论

- 现在的 mcadb 功能能跑，但子命令、参数、模块清单靠手工多份对齐；加一个子命令或模块，通常不只改一个文件，漏改就出现帮助里没有、自检红、`--wait-for-device` 误判。
- 当前已经有两处现成漂移：`contract-selftest.ps1` 在磁盘上却没注册（`selftestRulePass=False`，复跑 `bin/mcadb/selftest.ps1` 的模块清单检查失败）；`help.ps1` 少 `help`、`version` 的用法行（`missingInHelp=help,version`）。
- 最重的结构耦合不是单个函数大小，而是：跨模块调用环（`simpleCycles=21`）、底座反向依赖（`common.ps1 -> json.ps1`、`json.ps1 -> client.ps1`）、HTTP/token/JSON 序列化多处复制、以及 `launch`/`stop` 绕过全局参数解析各自再解析一遍。
- 同一个错误码 `DEVICE_NOT_READY` 已经出现两种退出码（`exit=2,5`），属于现成的对外契约不一致。

## P1（改一处漏一处就会红/行为不一致）

### P1-1 模块注册表与磁盘文件双真相源，自检当前已红
- 证据：`modules` 行 `registered=8 ruleOnDisk=9 unregisteredOnDisk=contract-selftest.ps1 missingRegisteredOnDisk=- duplicates=- selftestRulePass=False`；注册项在 `bin/mcadb/main.ps1:31-38`，注册循环在 `bin/mcadb/main.ps1:30` / `:41`；自检排除名单在 `bin/mcadb/selftest.ps1:80`，清单校验在 `bin/mcadb/selftest.ps1:87`。
- 将来改什么会踩到：在 `bin/mcadb/` 新增任何 `.ps1`（运行时模块、测试辅助、临时脚本都算）都会进入 selftest 的 onDisk 集合，必须改 `bin/mcadb/main.ps1:30-41` 的 `$McadbModules` 或 `bin/mcadb/selftest.ps1:80` 的排除名单；把测试辅助注册进运行时数组又会让每次 CLI 启动都 dot-source 它。现有 `bin/mcadb/contract-selftest.ps1` 就是未注册导致自检失败；若为了变绿而注册进运行时列表，会把测试文件拖进产品加载链。
- 复跑 `bin/mcadb/selftest.ps1` 可见模块清单检查失败，而 `bin/mcadb/contract-selftest.ps1` 自己通过；`selftestRulePass=False` 与此一致。

### P1-2 子命令契约多处手工维护，已有漂移，注释承诺的自检不存在
- 证据：`cliContract` 行 `commandSets schema=12 cliAll=12 cliSwitch=10 cliPassthrough=3 contract=12 helpUsageDistinct=10 helpUsageLines=11`；`missingInHelp=help,version`；`helpUsageLines` 里 `launch` 在 `bin/mcadb/help.ps1:20` 和 `:21` 写了两遍，`help`/`version` 没有；`commandArray @bin/mcadb/cli.ps1:70 names=12` 与 `commandArray @bin/mcadb/contract-selftest.ps1:176 names=12` 各内嵌整张命令表；`schemaStats commands=12 params=41 dataFields=20`。`bin/mcadb/schema.ps1:7-8` 注释声称加参数只改 schema、自测会核对，但 audit landmarks 显示 selftest 只做模块清单（`bin/mcadb/selftest.ps1:80` / `:87`）和硬编码函数表（`bin/mcadb/selftest.ps1:125-161`），contract-selftest 只核对名字数量与硬编码名单（`bin/mcadb/contract-selftest.ps1:175-176`），没有 schema↔cli 命令一致性检查。
- 将来改什么会踩到：新增/改名子命令至少要同步 `bin/mcadb/cli.ps1` 的 switch 分发（`devices@98 status@127 functions@131 ui@135 call@139 command@201 control@213 shot@226 version@265 help@301`）、`launch`/`stop` 直通（`cli.ps1:30` / `:37`）、`bin/mcadb/schema.ps1` 命令表、`bin/mcadb/help.ps1:12-22` 用法行、`bin/mcadb/contract-selftest.ps1:176`、`bin/mcadb/cli.ps1:70` 的 `--wait-for-device` 命令名数组、`bin/mcadb/cli.ps1:311` 的未知命令提示（命令名拼在一个字符串里，只在此退出点可见）。漏掉 `cli.ps1:70` 会把 `--wait-for-device <新子命令>` 里的子命令误当秒数并报 `BAD_ARG`（`bin/mcadb/cli.ps1:73` / `:80`）；漏掉 help 只漂移不报错（已发生）；漏掉 schema 会让 `help --json` 少命令。改参数则要同时照顾 `schema.ps1` 的 41 个参数，以及 launch/stop 在 `bin/mcadb/schema.ps1:120` / `:135` 与 `bin/mcadb/client.ps1` 解析器里的重复定义。

### P1-3 全局参数与 launch/stop 独立解析器分裂
- 证据：`flagBranches distinct=16 sites=27`；`--json count=4` 在 `bin/mcadb/cli.ps1:35`、`bin/mcadb/cli.ps1:60`、`bin/mcadb/client.ps1:74`、`bin/mcadb/client.ps1:212`；`--project count=2` 在 `bin/mcadb/client.ps1:75` / `:213`；`--port count=2` 在 `bin/mcadb/client.ps1:77` / `:215`；`--help`、`-h`、`-?` 各 `count=3`（`bin/mcadb/cli.ps1:83`、`bin/mcadb/client.ps1:73`、`bin/mcadb/client.ps1:211`）；`--sync-jar` 在 `bin/mcadb/client.ps1:81`；`--timeout` 在 `bin/mcadb/client.ps1:79`；`--wait-for-device` 只在 `bin/mcadb/cli.ps1:61`；`globalOptions count=6`（`bin/mcadb/schema.ps1:179-184`）；`launch params=6 @bin/mcadb/schema.ps1:120`、`stop params=4 @bin/mcadb/schema.ps1:135`；`cliPassthrough launch@bin/mcadb/cli.ps1:30 stop@bin/mcadb/cli.ps1:30 launch@bin/mcadb/cli.ps1:37`。
- 将来改什么会踩到：给 launch/stop 加参数要同时改 `bin/mcadb/schema.ps1:120` / `:135`（及 help 文案，如 `bin/mcadb/help.ps1:53-55`、`bin/mcadb/schema.ps1:126`）、`bin/mcadb/client.ps1` 两个独立解析循环（`:74-83` 和 `:212-217`）、`bin/mcadb/help.ps1` 的 launch/stop 段以及 contract-selftest 用例；漏改 client 会走 `BAD_ARG`（`bin/mcadb/client.ps1:83` / `:217`）。给全局加旗标要改 `bin/mcadb/cli.ps1:51-61`、`bin/mcadb/schema.ps1:179-184`、`bin/mcadb/help.ps1`；并且因为 launch/stop 只认第一个参数（`bin/mcadb/cli.ps1:30` / `:37` 检测后直接进 client 解析），把 `--json`、`--project` 等放到 launch/stop 前面或新增全局旗标时，必须改直通分支或两个子解析器，否则漏传或报未知参数。`--json` 的四处分支就是现成例子。

### P1-4 HTTP / JSON 底座多处直连，鉴权和响应约定复制
- 证据：`curlSites=4 curlLocations=bin/mcadb/cli.ps1:234,bin/mcadb/client.ps1:35,bin/mcadb/common.ps1:134,bin/mcadb/json.ps1:94`；`X-Scaffold-Token count=3` 只在 `bin/mcadb/client.ps1:30`、`bin/mcadb/common.ps1:122`、`bin/mcadb/json.ps1:89`，`shot` 的直连 `curl.exe`（`bin/mcadb/cli.ps1:234`）不在其中；`duplicateLines` 显示 token header 行 `count=3`、`$code = $LASTEXITCODE` `count=6`、`$prev = $ErrorActionPreference` `count=6`、`} finally { $ErrorActionPreference = $prev }` `count=6`、`SilentlyContinue` 行 `count=4`、`$curlArgs = @('-s', '-S', '--max-time', '3')` `count=2`（`bin/mcadb/client.ps1:29`、`bin/mcadb/json.ps1:88`）；`endpoints=8`，每个 endpoint 都出现在 cli/help/schema 三个文件（例如 `/api/call count=3` 在 `bin/mcadb/cli.ps1:199`、`bin/mcadb/help.ps1:15`、`bin/mcadb/schema.ps1:54`；`/api/screen/shot count=3` 在 `bin/mcadb/cli.ps1:228`、`bin/mcadb/help.ps1:17`、`bin/mcadb/schema.ps1:83`）；`/api/health count=11` 分布在 6 个文件（`bin/mcadb/cli.ps1:283` / `:285`、`bin/mcadb/client.ps1:31`、`bin/mcadb/contract-selftest.ps1:26` / `:164`、`bin/mcadb/help.ps1:59`、`bin/mcadb/json.ps1:87` / `:113`、`bin/mcadb/schema.ps1:34` / `:156` / `:181`）；helper 计数 `Invoke-Api total=9`、`Handle-Response total=10`、`Write-JsonOk total=10`、`Out-Json total=6`、`Write-JsonError total=3`、`ConvertFrom-Json total=9`、`ConvertTo-Json total=9`。
- 将来改什么会踩到：改 endpoint 路径要同步 `bin/mcadb/cli.ps1`、`bin/mcadb/help.ps1`、`bin/mcadb/schema.ps1`（`/api/control` 有 4 次因为 cli 调了两处，见 `bin/mcadb/cli.ps1:216` / `:223`）；改 `/api/health` 响应要同时看 `bin/mcadb/client.ps1:31-35`、`bin/mcadb/json.ps1:87`、`bin/mcadb/json.ps1:113`、`bin/mcadb/cli.ps1:283-285`；改 token 鉴权、超时、握手要改四处 `curl.exe` 调用点（`bin/mcadb/cli.ps1:234`、`bin/mcadb/client.ps1:35`、`bin/mcadb/common.ps1:134`、`bin/mcadb/json.ps1:94`），`shot` 直连绕过 `Invoke-Api` 且不带 token，统一加鉴权/重试会漏掉它。改 `--json` 信封或错误文案要动 `bin/mcadb/json.ps1` 的写 JSON 函数和 `bin/mcadb/common.ps1` 的 `Exit-Contract`/`Out-Json`/`Write-JsonOk`；退出调用分布在 cli(17)/client(14)/common(6)/jar(4)/json(1)/run-dir(4)（`exitContract calls=46`）。

### P1-5 分层出现反向依赖环，底座改动向上波及
- 证据：`coupling crossModuleCalls=121 withinModuleCalls=50 edges=18 simpleCycles=21`；`common.ps1 targets=1 calls=8 -> bin/mcadb/json.ps1`，调用点在 `bin/mcadb/common.ps1:51`、`:61`、`:71`、`:88`、`:100`、`:103`、`:113`、`:139`；`json.ps1 targets=2 calls=2`，其中 `bin/mcadb/json.ps1:116 -> bin/mcadb/client.ps1`、`bin/mcadb/json.ps1:67 -> bin/mcadb/common.ps1`；入向 `json.ps1 callers=5 calls=66`、`common.ps1 callers=5 calls=28`；典型环：`bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/common.ps1`、`bin/mcadb/client.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1`。
- 将来改什么会踩到：`bin/mcadb/common.ps1` 本应是最底层，却调用 `bin/mcadb/json.ps1` 的 `Exit-Contract`/`Write-JsonError`/`Write-JsonOk` 等；`bin/mcadb/json.ps1:116` 又调用 `bin/mcadb/client.ps1` 的 `Test-Health`（`Wait-ForDevice`），形成 common↔json 与 client→common→json→client 的环。想抽独立 JSON/错误层、给 common 加单测、改 `Exit-Contract` 签名或搬文件，会同时改 common/client/jar/run-dir/cli 的调用点与 `bin/mcadb/main.ps1:30-41` 的加载顺序。当前加载顺序是 json→common→help→schema→run-dir→jar→client→cli（`bin/mcadb/main.ps1:31-38`），函数靠晚绑定掩盖了环；提前执行顶层代码或按模块拆出独立入口会直接踩未定义函数。

### P1-6 同一错误码出现不同退出码，错误码/退出码无中心表
- 证据：`exitContract calls=46 distinctCodes=20 byFile=bin/mcadb/cli.ps1:17 bin/mcadb/client.ps1:14 bin/mcadb/common.ps1:6 bin/mcadb/jar.ps1:4 bin/mcadb/json.ps1:1 bin/mcadb/run-dir.ps1:4`；`BAD_ARG count=23` 分布在 cli/client/run-dir；`DEVICE_NOT_READY count=2 exit=2,5 locations=bin/mcadb/client.ps1:171,bin/mcadb/json.ps1:118`；`CANNOT_CONNECT count=2 exit=2`；`DEVICE_NOT_READY` 之外还有 `UNPARSEABLE_RESPONSE exit=3` 等单点映射。
- 将来改什么会踩到：修掉 `DEVICE_NOT_READY` 的退出码不一致时，要确认调用方（contract-selftest 与外部脚本）依赖的是 `bin/mcadb/client.ps1:171` 的 2 还是 `bin/mcadb/json.ps1:118` 的 5；新增错误码需要在 6 个文件的 46 处调用里选退出值和文案，schema 里没有统一错误码表，改退出码语义只能全局 grep `Exit-Contract`。`BAD_ARG` 有 23 处，改参数错误提示或退出值要大面积同步。

## P2（中等耦合，改功能容易漏同步）

### P2-1 `$script:` 共享状态跨模块
- 证据：`sharedState scriptVars=9 crossModuleVars=7 envVars=7`；跨模块变量 `crossModuleVarNames=JsonMode,LastError,ModJarName,OutFile,Port,RegPath,Token`；`JsonMode` 在 cli/client/common/json 四文件有 16 读 5 写（locations 含 `bin/mcadb/cli.ps1:100`、`:245`、`:290`、`:302`、`:310`、`:35`、`:60`、`:89`，`bin/mcadb/client.ps1:106`、`:196`、`:212`、`:239`、`:250`、`:74`，`bin/mcadb/common.ps1:57`、`:67`、`:94`、`:110`，`bin/mcadb/json.ps1:15`、`:42`、`:68`）；`Token` locations `bin/mcadb/cli.ps1:55` / `:56`、`bin/mcadb/client.ps1:30` / `:93` / `:95`、`bin/mcadb/common.ps1:122`、`bin/mcadb/json.ps1:89`、`bin/mcadb/main.ps1:21`；`$script:` 全局出现 `count=124`。
- 将来改什么会踩到：给命令加输出、端口、token 行为会碰到这些变量；`--out` 只在 `bin/mcadb/cli.ps1:57-59` 解析、写 `bin/mcadb/cli.ps1:247` / `:255-257`，launch/stop 的独立解析器不经过它；新增共享变量必须在 `bin/mcadb/main.ps1:21-26` 初始化并保证所有入口重置，否则会出现状态泄漏或未定义变量。

### P2-2 版本号/产物名硬编码分散
- 证据：`token 1.0.0 count=12` 出现在 6 个文件（`bin/mcadb/client.ps1:81`、`bin/mcadb/contract-selftest.ps1:27` / `:164`、`bin/mcadb/help.ps1:33` / `:55` / `:65` / `:71`、`bin/mcadb/jar.ps1:38`、`bin/mcadb/json.ps1:78` / `:81`、`bin/mcadb/main.ps1:26`）；`token mcadb-1.0.0.jar count=7` 出现在 client/help/jar/main 四个文件。
- 将来改什么会踩到：升版本时除 `bin/mcadb/main.ps1:26` 的 `$ModJarName` 外，还要改 `bin/mcadb/json.ps1:78` / `:81`（CLI/API 版本返回值）、`bin/mcadb/client.ps1:81`（jar 检查）、`bin/mcadb/help.ps1:33` / `:55` / `:65` / `:71`、`bin/mcadb/jar.ps1:38` 和 `bin/mcadb/contract-selftest.ps1:27` / `:164`（fixture）；漏改会出现版本显示旧值或自检 fixture 对不上。

### P2-3 路径/文件名契约分散
- 证据：`instances.json count=5`（`bin/mcadb/client.ps1:183`、`bin/mcadb/common.ps1:31`、`bin/mcadb/contract-selftest.ps1:46`、`bin/mcadb/help.ps1:38`）；`.mcadb-launch.json count=3`（`bin/mcadb/client.ps1:90` / `:222`、`bin/mcadb/help.ps1:78`）；`mcadb-launch.log count=7`；`mcadb-launch.err.log count=4`；`options.txt count=6`（`bin/mcadb/main.ps1:35`、`bin/mcadb/run-dir.ps1:189` / `:194` / `:204` / `:209` / `:213`）；`mcadb-common.toml count=4`（`bin/mcadb/client.ps1:91` / `:171`、`bin/mcadb/help.ps1:53`、`bin/mcadb/schema.ps1:125`）；`sync-mod-jar.ps1 count=8`（`bin/mcadb/help.ps1:34` / `:64`、`bin/mcadb/jar.ps1:12` / `:27` / `:38` / `:42`）；环境变量 7 个，其中 `MCADB_HOME` 在 `bin/mcadb/common.ps1:25` 与 `bin/mcadb/client.ps1:183` 两处读，`MCADB_SELF_DIR` 只在 `bin/mcadb/jar.ps1:11-12`，`MCADB_TOKEN` 只在 `bin/mcadb/main.ps1:21`。
- 将来改什么会踩到：改 launch 记录字段/文件名、实例注册表文件名、运行目录 options 内容，需同步 common/client/jar/run-dir/help 以及 contract-selftest fixture（`instances.json` 在 `bin/mcadb/contract-selftest.ps1:46`，`options.txt` 在 run-dir 的 5 个位置和 `bin/mcadb/main.ps1:35`）；只改调用处会让 `stop` 找不到记录（`NO_LAUNCH_RECORD bin/mcadb/client.ps1:224` / `:228`）或帮助指向旧文件。改 `MCADB_HOME` 名字会出现半新半旧两套路径。

### P2-4 结构自检与契约测试硬编码函数/命令名单
- 证据：`functions total=57 runtime=48 duplicateNames=0`；`testReferencesToRuntimeFunctions total=35 byFile=bin/mcadb/contract-selftest.ps1:0 bin/mcadb/selftest.ps1:35`；`landmark selftestExpectedFunctions = bin/mcadb/selftest.ps1:125 (lines 125-161, count=35)`；`landmark contractNameCountCheck = bin/mcadb/contract-selftest.ps1:175`；`landmark contractCommandList = bin/mcadb/contract-selftest.ps1:176`；`selftest.ps1` 里 `$script:Bad`/`$script:Checks` 与 contract-selftest 重复（`duplicateLines`：`bin/mcadb/contract-selftest.ps1:49`/`:50`/`:53`/`:210` 对应 `bin/mcadb/selftest.ps1:23`/`:24`/`:45`/`:231`）。
- 将来改什么会踩到：改名/移动任何运行时函数都会打断 `bin/mcadb/selftest.ps1:125-161` 的 35 项名单；新增函数虽然不一定失败，但要被测就得改这份名单。contract-selftest 只断言已有 12 个命令名存在（`bin/mcadb/contract-selftest.ps1:175-176`），新增命令不会被它强制覆盖，容易误以为契约测试已通过。`duplicateNames=0` 只是当下没有重名，新增同名函数会按 `bin/mcadb/main.ps1:31-38` 的加载顺序静默覆盖。

## P3（清洁项/基线观察）

### P3-1 入口薄壳稳定，加功能不用改 cmd
- 证据：`files` 表 `bin/mcadb.cmd | 28 | 15 | 0 | 13 | 1322 | 0 | False | 0`；`main.ps1` 45 行、0 函数；唯一耦合 `bin/mcadb/main.ps1 -> bin/mcadb/cli.ps1 calls=1 locations=bin/mcadb/main.ps1:45`。
- 将来改什么会踩到：新增子命令/参数不需要动 `bin/mcadb.cmd`；只有改启动器转发、环境变量或解释器选择时才需要碰它，现有 28 行/0 非 ASCII 字节保持即可。

### P3-2 文件规模与函数分布基线
- 证据：`scope files=12 ps1=11 runtime=9 test=2 totalLines=1968 totalBytes=104231 totalFunctions=57 runtimeFunctions=48`；大文件 `bin/mcadb/cli.ps1` 317 行/17348 字节/2 函数、`bin/mcadb/client.ps1` 253 行/14186 字节/7 函数、`bin/mcadb/selftest.ps1` 237 行/9893 字节/3 函数、`bin/mcadb/contract-selftest.ps1` 218 行/10849 字节/6 函数、`bin/mcadb/run-dir.ps1` 215 行/10555 字节/11 函数；`schema.ps1` 186 行/2 函数、`json.ps1` 122 行/10 函数。
- 将来改什么会踩到：`cli.ps1` 同时放全局解析、switch 分发、shot 直连和输出，后续再加命令或参数会继续推高这 317 行；本轮不拆分，仅作为将来拆分的基线。

### P3-3 输出通道分散（当前不是契约错误）
- 证据：`outputWriters`：`bin/mcadb/cli.ps1 consoleOut=8 consoleErr=0 writeHost=0 writeNote=1`、`common.ps1 consoleOut=6 consoleErr=1`、`json.ps1 consoleOut=2 consoleErr=1 writeNote=1`、`help.ps1 consoleOut=3`、`client.ps1 consoleOut=1`、`jar.ps1 writeNote=3`；helper `Write-JsonOk count=10`、`Out-Json count=6`、`Write-JsonError count=3`。
- 将来改什么会踩到：如果要统一 `--json` 的 stdout/stderr 分隔或改文本提示样式，要一并检查 direct `[Console]::Out.WriteLine` 与 `Write-Note` 调用；只改 `Write-JsonOk`/`Exit-Contract` 会漏掉 help、common、json 的直接输出。

## 附：audit.ps1 原始输出（默认文本模式）

```text
mcadb audit v1 (default text output; -AsJson for the same data as JSON)

== scope ==
files=12 ps1=11 runtime=9 test=2 totalLines=1968 totalBytes=104231 totalFunctions=57 runtimeFunctions=48

== files ==
path | lines | code | blank | comment | bytes | funcs | bom | nonAsciiBytes
bin/mcadb.cmd | 28 | 15 | 0 | 13 | 1322 | 0 | False | 0
bin/mcadb/cli.ps1 | 317 | 284 | 7 | 26 | 17348 | 2 | True | 2397
bin/mcadb/client.ps1 | 253 | 201 | 22 | 30 | 14186 | 7 | True | 1785
bin/mcadb/common.ps1 | 146 | 121 | 11 | 14 | 6812 | 8 | True | 1098
bin/mcadb/contract-selftest.ps1 | 218 | 188 | 18 | 12 | 10849 | 6 | True | 927
bin/mcadb/help.ps1 | 100 | 92 | 3 | 5 | 6404 | 3 | True | 2637
bin/mcadb/jar.ps1 | 101 | 74 | 5 | 22 | 5978 | 5 | True | 1605
bin/mcadb/json.ps1 | 122 | 78 | 14 | 30 | 5643 | 10 | True | 1401
bin/mcadb/main.ps1 | 45 | 21 | 4 | 20 | 2168 | 0 | True | 402
bin/mcadb/run-dir.ps1 | 215 | 188 | 12 | 15 | 10555 | 11 | True | 897
bin/mcadb/schema.ps1 | 186 | 173 | 2 | 11 | 13073 | 2 | True | 3492
bin/mcadb/selftest.ps1 | 237 | 190 | 23 | 24 | 9893 | 3 | True | 1071

== modules ==
registered=8 ruleOnDisk=9 unregisteredOnDisk=contract-selftest.ps1 missingRegisteredOnDisk=- duplicates=- selftestRulePass=False
registered: json.ps1 at bin/mcadb/main.ps1:31
registered: common.ps1 at bin/mcadb/main.ps1:32
registered: help.ps1 at bin/mcadb/main.ps1:33
registered: schema.ps1 at bin/mcadb/main.ps1:34
registered: run-dir.ps1 at bin/mcadb/main.ps1:35
registered: jar.ps1 at bin/mcadb/main.ps1:36
registered: client.ps1 at bin/mcadb/main.ps1:37
registered: cli.ps1 at bin/mcadb/main.ps1:38
ruleOnDisk: cli.ps1,client.ps1,common.ps1,contract-selftest.ps1,help.ps1,jar.ps1,json.ps1,run-dir.ps1,schema.ps1
allPs1OnDisk: cli.ps1,client.ps1,common.ps1,contract-selftest.ps1,help.ps1,jar.ps1,json.ps1,main.ps1,run-dir.ps1,schema.ps1,selftest.ps1
landmark selftestModuleExclude = bin/mcadb/selftest.ps1:80
landmark selftestInventoryCheck = bin/mcadb/selftest.ps1:87
landmark selftestExpectedFunctions = bin/mcadb/selftest.ps1:125 (lines 125-161, count=35)
landmark contractNameCountCheck = bin/mcadb/contract-selftest.ps1:175
landmark contractCommandList = bin/mcadb/contract-selftest.ps1:176
landmark schemaConsistencyClaim = bin/mcadb/schema.ps1:7-8

== functions ==
total=57 runtime=48 duplicateNames=0
testReferencesToRuntimeFunctions total=35 byFile=bin/mcadb/contract-selftest.ps1:0 bin/mcadb/selftest.ps1:35

== coupling ==
crossModuleCalls=121 withinModuleCalls=50 edges=18 simpleCycles=21
outbound:
  bin/mcadb/cli.ps1 targets=5 calls=53 -> bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/help.ps1,bin/mcadb/json.ps1,bin/mcadb/schema.ps1
  bin/mcadb/client.ps1 targets=5 calls=40 -> bin/mcadb/common.ps1,bin/mcadb/help.ps1,bin/mcadb/jar.ps1,bin/mcadb/json.ps1,bin/mcadb/run-dir.ps1
  bin/mcadb/common.ps1 targets=1 calls=8 -> bin/mcadb/json.ps1
  bin/mcadb/jar.ps1 targets=2 calls=8 -> bin/mcadb/common.ps1,bin/mcadb/json.ps1
  bin/mcadb/json.ps1 targets=2 calls=2 -> bin/mcadb/client.ps1,bin/mcadb/common.ps1
  bin/mcadb/main.ps1 targets=1 calls=1 -> bin/mcadb/cli.ps1
  bin/mcadb/run-dir.ps1 targets=2 calls=9 -> bin/mcadb/common.ps1,bin/mcadb/json.ps1
inbound:
  bin/mcadb/cli.ps1 callers=1 calls=1 <- bin/mcadb/main.ps1
  bin/mcadb/client.ps1 callers=2 calls=3 <- bin/mcadb/cli.ps1,bin/mcadb/json.ps1
  bin/mcadb/common.ps1 callers=5 calls=28 <- bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/jar.ps1,bin/mcadb/json.ps1,bin/mcadb/run-dir.ps1
  bin/mcadb/help.ps1 callers=2 calls=6 <- bin/mcadb/cli.ps1,bin/mcadb/client.ps1
  bin/mcadb/jar.ps1 callers=1 calls=3 <- bin/mcadb/client.ps1
  bin/mcadb/json.ps1 callers=5 calls=66 <- bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1,bin/mcadb/run-dir.ps1
  bin/mcadb/run-dir.ps1 callers=1 calls=12 <- bin/mcadb/client.ps1
  bin/mcadb/schema.ps1 callers=1 calls=2 <- bin/mcadb/cli.ps1
edges:
  bin/mcadb/cli.ps1 -> bin/mcadb/client.ps1 calls=2 locations=bin/mcadb/cli.ps1:37
  bin/mcadb/cli.ps1 -> bin/mcadb/common.ps1 calls=19 locations=bin/mcadb/cli.ps1:15,bin/mcadb/cli.ps1:99,bin/mcadb/cli.ps1:129,bin/mcadb/cli.ps1:133,bin/mcadb/cli.ps1:137,bin/mcadb/cli.ps1:199,bin/mcadb/cli.ps1:211,bin/mcadb/cli.ps1:216,bin/mcadb/cli.ps1:223,bin/mcadb/cli.ps1:243,bin/mcadb/cli.ps1:273,bin/mcadb/cli.ps1:275
  bin/mcadb/cli.ps1 -> bin/mcadb/help.ps1 calls=4 locations=bin/mcadb/cli.ps1:83,bin/mcadb/cli.ps1:89,bin/mcadb/cli.ps1:302,bin/mcadb/cli.ps1:310
  bin/mcadb/cli.ps1 -> bin/mcadb/json.ps1 calls=26 locations=bin/mcadb/cli.ps1:17,bin/mcadb/cli.ps1:39,bin/mcadb/cli.ps1:41,bin/mcadb/cli.ps1:73,bin/mcadb/cli.ps1:80,bin/mcadb/cli.ps1:90,bin/mcadb/cli.ps1:114,bin/mcadb/cli.ps1:150,bin/mcadb/cli.ps1:158,bin/mcadb/cli.ps1:164,bin/mcadb/cli.ps1:169,bin/mcadb/cli.ps1:179,bin/mcadb/cli.ps1:187,bin/mcadb/cli.ps1:203,bin/mcadb/cli.ps1:207,bin/mcadb/cli.ps1:220,bin/mcadb/cli.ps1:238,bin/mcadb/cli.ps1:252,bin/mcadb/cli.ps1:268,bin/mcadb/cli.ps1:269,bin/mcadb/cli.ps1:280,bin/mcadb/cli.ps1:291,bin/mcadb/cli.ps1:292,bin/mcadb/cli.ps1:303,bin/mcadb/cli.ps1:311,bin/mcadb/cli.ps1:315
  bin/mcadb/cli.ps1 -> bin/mcadb/schema.ps1 calls=2 locations=bin/mcadb/cli.ps1:304,bin/mcadb/cli.ps1:305
  bin/mcadb/client.ps1 -> bin/mcadb/common.ps1 calls=5 locations=bin/mcadb/client.ps1:104,bin/mcadb/client.ps1:109,bin/mcadb/client.ps1:178,bin/mcadb/client.ps1:199,bin/mcadb/client.ps1:251
  bin/mcadb/client.ps1 -> bin/mcadb/help.ps1 calls=2 locations=bin/mcadb/client.ps1:73,bin/mcadb/client.ps1:211
  bin/mcadb/client.ps1 -> bin/mcadb/jar.ps1 calls=3 locations=bin/mcadb/client.ps1:132,bin/mcadb/client.ps1:134,bin/mcadb/client.ps1:138
  bin/mcadb/client.ps1 -> bin/mcadb/json.ps1 calls=18 locations=bin/mcadb/client.ps1:75,bin/mcadb/client.ps1:77,bin/mcadb/client.ps1:79,bin/mcadb/client.ps1:81,bin/mcadb/client.ps1:83,bin/mcadb/client.ps1:107,bin/mcadb/client.ps1:147,bin/mcadb/client.ps1:171,bin/mcadb/client.ps1:183,bin/mcadb/client.ps1:197,bin/mcadb/client.ps1:213,bin/mcadb/client.ps1:215,bin/mcadb/client.ps1:217,bin/mcadb/client.ps1:224,bin/mcadb/client.ps1:228,bin/mcadb/client.ps1:239,bin/mcadb/client.ps1:247,bin/mcadb/client.ps1:250
  bin/mcadb/client.ps1 -> bin/mcadb/run-dir.ps1 calls=12 locations=bin/mcadb/client.ps1:52,bin/mcadb/client.ps1:61,bin/mcadb/client.ps1:77,bin/mcadb/client.ps1:78,bin/mcadb/client.ps1:88,bin/mcadb/client.ps1:94,bin/mcadb/client.ps1:116,bin/mcadb/client.ps1:123,bin/mcadb/client.ps1:128,bin/mcadb/client.ps1:215,bin/mcadb/client.ps1:216,bin/mcadb/client.ps1:221
  bin/mcadb/common.ps1 -> bin/mcadb/json.ps1 calls=8 locations=bin/mcadb/common.ps1:51,bin/mcadb/common.ps1:61,bin/mcadb/common.ps1:71,bin/mcadb/common.ps1:88,bin/mcadb/common.ps1:100,bin/mcadb/common.ps1:103,bin/mcadb/common.ps1:113,bin/mcadb/common.ps1:139
  bin/mcadb/jar.ps1 -> bin/mcadb/common.ps1 calls=1 locations=bin/mcadb/jar.ps1:21
  bin/mcadb/jar.ps1 -> bin/mcadb/json.ps1 calls=7 locations=bin/mcadb/jar.ps1:23,bin/mcadb/jar.ps1:27,bin/mcadb/jar.ps1:38,bin/mcadb/jar.ps1:42,bin/mcadb/jar.ps1:89,bin/mcadb/jar.ps1:95,bin/mcadb/jar.ps1:99
  bin/mcadb/json.ps1 -> bin/mcadb/client.ps1 calls=1 locations=bin/mcadb/json.ps1:116
  bin/mcadb/json.ps1 -> bin/mcadb/common.ps1 calls=1 locations=bin/mcadb/json.ps1:67
  bin/mcadb/main.ps1 -> bin/mcadb/cli.ps1 calls=1 locations=bin/mcadb/main.ps1:45
  bin/mcadb/run-dir.ps1 -> bin/mcadb/common.ps1 calls=2 locations=bin/mcadb/run-dir.ps1:19,bin/mcadb/run-dir.ps1:213
  bin/mcadb/run-dir.ps1 -> bin/mcadb/json.ps1 calls=7 locations=bin/mcadb/run-dir.ps1:12,bin/mcadb/run-dir.ps1:20,bin/mcadb/run-dir.ps1:21,bin/mcadb/run-dir.ps1:33,bin/mcadb/run-dir.ps1:194,bin/mcadb/run-dir.ps1:204,bin/mcadb/run-dir.ps1:209
cycles:
  bin/mcadb/client.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/common.ps1
  bin/mcadb/client.ps1->bin/mcadb/jar.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/client.ps1->bin/mcadb/jar.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/json.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1
  bin/mcadb/client.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1
  bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/common.ps1
  bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/jar.ps1->bin/mcadb/common.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/jar.ps1->bin/mcadb/json.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/json.ps1
  bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1->bin/mcadb/common.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1->bin/mcadb/json.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/jar.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1
  bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1
  bin/mcadb/jar.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/jar.ps1
  bin/mcadb/jar.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/jar.ps1
  bin/mcadb/run-dir.ps1->bin/mcadb/common.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1
  bin/mcadb/run-dir.ps1->bin/mcadb/json.ps1->bin/mcadb/client.ps1->bin/mcadb/run-dir.ps1

== sharedState ==
scriptVars=9 crossModuleVars=7 envVars=7
crossModuleVarNames=JsonMode,LastError,ModJarName,OutFile,Port,RegPath,Token
var JsonMode crossModule=True reads=16 writes=5 readFiles=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1 writeFiles=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/json.ps1 locations=bin/mcadb/cli.ps1:100,bin/mcadb/cli.ps1:245,bin/mcadb/cli.ps1:290,bin/mcadb/cli.ps1:302,bin/mcadb/cli.ps1:310,bin/mcadb/cli.ps1:35,bin/mcadb/cli.ps1:60,bin/mcadb/cli.ps1:89,bin/mcadb/client.ps1:106,bin/mcadb/client.ps1:196,bin/mcadb/client.ps1:212,bin/mcadb/client.ps1:239,bin/mcadb/client.ps1:250,bin/mcadb/client.ps1:74,bin/mcadb/common.ps1:110,bin/mcadb/common.ps1:57,bin/mcadb/common.ps1:67,bin/mcadb/common.ps1:94,bin/mcadb/json.ps1:15,bin/mcadb/json.ps1:42,bin/mcadb/json.ps1:68
var LastError crossModule=True reads=3 writes=2 readFiles=bin/mcadb/json.ps1 writeFiles=bin/mcadb/common.ps1,bin/mcadb/json.ps1 locations=bin/mcadb/common.ps1:8,bin/mcadb/json.ps1:16,bin/mcadb/json.ps1:48,bin/mcadb/json.ps1:49,bin/mcadb/json.ps1:51
var McadbModules crossModule=False reads=1 writes=1 readFiles=bin/mcadb/main.ps1 writeFiles=bin/mcadb/main.ps1 locations=bin/mcadb/main.ps1:30,bin/mcadb/main.ps1:41
var ModJarName crossModule=True reads=4 writes=1 readFiles=bin/mcadb/jar.ps1 writeFiles=bin/mcadb/main.ps1 locations=bin/mcadb/jar.ps1:29,bin/mcadb/jar.ps1:67,bin/mcadb/jar.ps1:83,bin/mcadb/jar.ps1:95,bin/mcadb/main.ps1:26
var OutFile crossModule=True reads=4 writes=3 readFiles=bin/mcadb/cli.ps1 writeFiles=bin/mcadb/cli.ps1,bin/mcadb/main.ps1 locations=bin/mcadb/cli.ps1:247,bin/mcadb/cli.ps1:255,bin/mcadb/cli.ps1:256,bin/mcadb/cli.ps1:257,bin/mcadb/cli.ps1:58,bin/mcadb/cli.ps1:59,bin/mcadb/main.ps1:23
var Port crossModule=True reads=2 writes=2 readFiles=bin/mcadb/cli.ps1,bin/mcadb/common.ps1 writeFiles=bin/mcadb/cli.ps1,bin/mcadb/main.ps1 locations=bin/mcadb/cli.ps1:16,bin/mcadb/cli.ps1:228,bin/mcadb/common.ps1:120,bin/mcadb/main.ps1:22
var RegPath crossModule=True reads=2 writes=2 readFiles=bin/mcadb/common.ps1 writeFiles=bin/mcadb/common.ps1,bin/mcadb/main.ps1 locations=bin/mcadb/common.ps1:24,bin/mcadb/common.ps1:31,bin/mcadb/common.ps1:32,bin/mcadb/main.ps1:24
var Token crossModule=True reads=4 writes=4 readFiles=bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1 writeFiles=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/main.ps1 locations=bin/mcadb/cli.ps1:55,bin/mcadb/cli.ps1:56,bin/mcadb/client.ps1:30,bin/mcadb/client.ps1:93,bin/mcadb/client.ps1:95,bin/mcadb/common.ps1:122,bin/mcadb/json.ps1:89,bin/mcadb/main.ps1:21
var WaitForDevice crossModule=False reads=1 writes=3 readFiles=bin/mcadb/cli.ps1 writeFiles=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:17,bin/mcadb/cli.ps1:23,bin/mcadb/cli.ps1:76,bin/mcadb/cli.ps1:82
env APPDATA count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:27
env ComSpec count=1 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:152
env MCADB_HOME count=2 files=bin/mcadb/client.ps1,bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:25,bin/mcadb/client.ps1:183
env MCADB_SELF_DIR count=2 files=bin/mcadb/jar.ps1 locations=bin/mcadb/jar.ps1:11,bin/mcadb/jar.ps1:12
env MCADB_TOKEN count=1 files=bin/mcadb/main.ps1 locations=bin/mcadb/main.ps1:21
env SystemRoot count=1 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:153
env USERPROFILE count=2 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:16,bin/mcadb/common.ps1:28

== cliContract ==
commandSets schema=12 cliAll=12 cliSwitch=10 cliPassthrough=3 contract=12 helpUsageDistinct=10 helpUsageLines=11
diff missingInCli=- extraInCli=- missingInContract=- extraInContract=- missingInHelp=help,version extraInHelp=-
cliSwitch: devices@bin/mcadb/cli.ps1:98 status@bin/mcadb/cli.ps1:127 functions@bin/mcadb/cli.ps1:131 ui@bin/mcadb/cli.ps1:135 call@bin/mcadb/cli.ps1:139 command@bin/mcadb/cli.ps1:201 control@bin/mcadb/cli.ps1:213 shot@bin/mcadb/cli.ps1:226 version@bin/mcadb/cli.ps1:265 help@bin/mcadb/cli.ps1:301
cliPassthrough: launch@bin/mcadb/cli.ps1:30 stop@bin/mcadb/cli.ps1:30 launch@bin/mcadb/cli.ps1:37
schemaCommands: call command control devices functions help launch shot status stop ui version
contractCommands (176): call,command,control,devices,functions,help,launch,shot,status,stop,ui,version
helpUsageLines: devices@bin/mcadb/help.ps1:12 status@bin/mcadb/help.ps1:13 functions@bin/mcadb/help.ps1:14 call@bin/mcadb/help.ps1:15 command@bin/mcadb/help.ps1:16 shot@bin/mcadb/help.ps1:17 ui@bin/mcadb/help.ps1:18 control@bin/mcadb/help.ps1:19 launch@bin/mcadb/help.ps1:20 launch@bin/mcadb/help.ps1:21 stop@bin/mcadb/help.ps1:22
commandArray @bin/mcadb/cli.ps1:70 names=12 [ call,command,control,devices,functions,help,launch,shot,status,stop,ui,version ]
commandArray @bin/mcadb/contract-selftest.ps1:176 names=12 [ call,command,control,devices,functions,help,launch,shot,status,stop,ui,version ]
schemaStats commands=12 params=41 dataFields=20
  devices params=1 dataFields=2 @bin/mcadb/schema.ps1:16
  status params=3 dataFields=1 @bin/mcadb/schema.ps1:29
  functions params=3 dataFields=1 @bin/mcadb/schema.ps1:41
  call params=7 dataFields=1 @bin/mcadb/schema.ps1:53
  command params=4 dataFields=1 @bin/mcadb/schema.ps1:69
  shot params=4 dataFields=1 @bin/mcadb/schema.ps1:82
  ui params=3 dataFields=1 @bin/mcadb/schema.ps1:95
  control params=4 dataFields=1 @bin/mcadb/schema.ps1:107
  launch params=6 dataFields=4 @bin/mcadb/schema.ps1:120
  stop params=4 dataFields=2 @bin/mcadb/schema.ps1:135
  version params=1 dataFields=3 @bin/mcadb/schema.ps1:148
  help params=1 dataFields=2 @bin/mcadb/schema.ps1:162
globalOptions count=6 items=--json@bin/mcadb/schema.ps1:179 -s, --serial <id>@bin/mcadb/schema.ps1:180 --wait-for-device [秒]@bin/mcadb/schema.ps1:181 -t, --token <tok>@bin/mcadb/schema.ps1:182 -o, --out <file>@bin/mcadb/schema.ps1:183 -h, --help@bin/mcadb/schema.ps1:184
flagBranches distinct=16 sites=27
  -? count=3 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1 locations=bin/mcadb/cli.ps1:83,bin/mcadb/client.ps1:73,bin/mcadb/client.ps1:211
  --body-file count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:147
  -h count=3 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1 locations=bin/mcadb/cli.ps1:83,bin/mcadb/client.ps1:73,bin/mcadb/client.ps1:211
  --help count=3 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1 locations=bin/mcadb/cli.ps1:83,bin/mcadb/client.ps1:73,bin/mcadb/client.ps1:211
  --json count=4 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1 locations=bin/mcadb/cli.ps1:35,bin/mcadb/cli.ps1:60,bin/mcadb/client.ps1:74,bin/mcadb/client.ps1:212
  -o count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:57
  --out count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:57
  --port count=2 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:77,bin/mcadb/client.ps1:215
  --project count=2 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:75,bin/mcadb/client.ps1:213
  -s count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:51
  --serial count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:51
  --sync-jar count=1 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:81
  -t count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:54
  --timeout count=1 files=bin/mcadb/client.ps1 locations=bin/mcadb/client.ps1:79
  --token count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:54
  --wait-for-device count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:61
exitContract calls=46 distinctCodes=20 byFile=bin/mcadb/cli.ps1:17 bin/mcadb/client.ps1:14 bin/mcadb/common.ps1:6 bin/mcadb/jar.ps1:4 bin/mcadb/json.ps1:1 bin/mcadb/run-dir.ps1:4
  AMBIGUOUS_INSTANCE count=1 exit=1 locations=bin/mcadb/common.ps1:71
  BAD_ARG count=23 exit=1 locations=bin/mcadb/cli.ps1:73,bin/mcadb/cli.ps1:80,bin/mcadb/cli.ps1:150,bin/mcadb/cli.ps1:158,bin/mcadb/cli.ps1:164,bin/mcadb/cli.ps1:169,bin/mcadb/cli.ps1:179,bin/mcadb/cli.ps1:187,bin/mcadb/cli.ps1:203,bin/mcadb/cli.ps1:207,bin/mcadb/cli.ps1:220,bin/mcadb/client.ps1:75,bin/mcadb/client.ps1:77,bin/mcadb/client.ps1:79,bin/mcadb/client.ps1:81,bin/mcadb/client.ps1:83,bin/mcadb/client.ps1:147,bin/mcadb/client.ps1:213,bin/mcadb/client.ps1:215,bin/mcadb/client.ps1:217,bin/mcadb/run-dir.ps1:12,bin/mcadb/run-dir.ps1:20,bin/mcadb/run-dir.ps1:21
  CANNOT_CONNECT count=2 exit=2 locations=bin/mcadb/cli.ps1:238,bin/mcadb/common.ps1:139
  DEVICE_NOT_READY count=2 exit=2,5 locations=bin/mcadb/client.ps1:171,bin/mcadb/json.ps1:118
  DEVICE_NOT_REGISTERED count=1 exit=5 locations=bin/mcadb/client.ps1:183
  EMPTY_RESPONSE count=1 exit=2 locations=bin/mcadb/common.ps1:88
  INSTANCE_NOT_FOUND count=1 exit=1 locations=bin/mcadb/common.ps1:61
  JAR_NOT_FOUND count=1 exit=1 locations=bin/mcadb/jar.ps1:23
  LAUNCH_FAILED count=1 exit=2 locations=bin/mcadb/cli.ps1:39
  NO_COMMAND count=1 exit=1 locations=bin/mcadb/cli.ps1:90
  NO_INSTANCE count=1 exit=2 locations=bin/mcadb/common.ps1:51
  NO_LAUNCH_RECORD count=2 exit=1 locations=bin/mcadb/client.ps1:224,bin/mcadb/client.ps1:228
  NOT_GRADLE_PROJECT count=1 exit=1 locations=bin/mcadb/run-dir.ps1:33
  STOP_TIMEOUT count=1 exit=1 locations=bin/mcadb/client.ps1:247
  SYNC_FAILED count=2 exit=1 locations=bin/mcadb/jar.ps1:38,bin/mcadb/jar.ps1:42
  SYNC_SCRIPT_MISSING count=1 exit=1 locations=bin/mcadb/jar.ps1:27
  UNEXPECTED count=1 exit=2 locations=bin/mcadb/cli.ps1:315
  UNEXPECTED_EXIT count=1 exit=1 locations=bin/mcadb/cli.ps1:41
  UNKNOWN_COMMAND count=1 exit=1 locations=bin/mcadb/cli.ps1:311
  UNPARSEABLE_RESPONSE count=1 exit=3 locations=bin/mcadb/common.ps1:113
helperCounts:
  ConvertFrom-Json total=9 byFile=bin/mcadb/cli.ps1:3,bin/mcadb/client.ps1:2,bin/mcadb/common.ps1:2,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/json.ps1:1
  ConvertTo-Json total=9 byFile=bin/mcadb/cli.ps1:5,bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:1,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/json.ps1:1
  Handle-Response total=10 byFile=bin/mcadb/cli.ps1:8,bin/mcadb/common.ps1:1,bin/mcadb/selftest.ps1:1
  Invoke-Api total=9 byFile=bin/mcadb/cli.ps1:7,bin/mcadb/common.ps1:1,bin/mcadb/selftest.ps1:1
  Out-Json total=6 byFile=bin/mcadb/client.ps1:3,bin/mcadb/common.ps1:2,bin/mcadb/selftest.ps1:1
  Write-JsonError total=3 byFile=bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:2
  Write-JsonOk total=10 byFile=bin/mcadb/cli.ps1:4,bin/mcadb/client.ps1:4,bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:1
outputWriters:
  bin/mcadb/cli.ps1 consoleOut=8 consoleErr=0 writeHost=0 writeNote=1
  bin/mcadb/client.ps1 consoleOut=1 consoleErr=0 writeHost=0 writeNote=0
  bin/mcadb/common.ps1 consoleOut=6 consoleErr=1 writeHost=0 writeNote=0
  bin/mcadb/contract-selftest.ps1 consoleOut=0 consoleErr=0 writeHost=12 writeNote=0
  bin/mcadb/help.ps1 consoleOut=3 consoleErr=0 writeHost=0 writeNote=0
  bin/mcadb/jar.ps1 consoleOut=1 consoleErr=0 writeHost=0 writeNote=3
  bin/mcadb/json.ps1 consoleOut=2 consoleErr=1 writeHost=0 writeNote=1
  bin/mcadb/run-dir.ps1 consoleOut=0 consoleErr=0 writeHost=0 writeNote=3
  bin/mcadb/selftest.ps1 consoleOut=0 consoleErr=0 writeHost=16 writeNote=0

== http ==
curlSites=4 curlLocations=bin/mcadb/cli.ps1:234,bin/mcadb/client.ps1:35,bin/mcadb/common.ps1:134,bin/mcadb/json.ps1:94
endpoints=8
  /api/call count=3 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:199,bin/mcadb/help.ps1:15,bin/mcadb/schema.ps1:54
  /api/clientcommand count=3 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:211,bin/mcadb/help.ps1:16,bin/mcadb/schema.ps1:70
  /api/control count=4 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:216,bin/mcadb/cli.ps1:223,bin/mcadb/help.ps1:19,bin/mcadb/schema.ps1:108
  /api/functions count=3 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:133,bin/mcadb/help.ps1:14,bin/mcadb/schema.ps1:42
  /api/health count=11 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/help.ps1,bin/mcadb/json.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:283,bin/mcadb/cli.ps1:285,bin/mcadb/client.ps1:31,bin/mcadb/contract-selftest.ps1:26,bin/mcadb/contract-selftest.ps1:164,bin/mcadb/help.ps1:59,bin/mcadb/json.ps1:87,bin/mcadb/json.ps1:113,bin/mcadb/schema.ps1:34,bin/mcadb/schema.ps1:156,bin/mcadb/schema.ps1:181
  /api/screen/shot count=3 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:228,bin/mcadb/help.ps1:17,bin/mcadb/schema.ps1:83
  /api/screen/ui count=3 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:137,bin/mcadb/help.ps1:18,bin/mcadb/schema.ps1:96
  /api/state count=4 files=bin/mcadb/cli.ps1,bin/mcadb/help.ps1,bin/mcadb/schema.ps1 locations=bin/mcadb/cli.ps1:129,bin/mcadb/help.ps1:13,bin/mcadb/schema.ps1:30,bin/mcadb/schema.ps1:37

== tokens ==
token X-Scaffold-Token count=3 byFile=bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:1 locations=bin/mcadb/client.ps1:30,bin/mcadb/common.ps1:122,bin/mcadb/json.ps1:89
token mcadb-1.0.0.jar count=7 byFile=bin/mcadb/client.ps1:1,bin/mcadb/help.ps1:4,bin/mcadb/jar.ps1:1,bin/mcadb/main.ps1:1 locations=bin/mcadb/client.ps1:81,bin/mcadb/help.ps1:33,bin/mcadb/help.ps1:55,bin/mcadb/help.ps1:65,bin/mcadb/help.ps1:71,bin/mcadb/jar.ps1:38,bin/mcadb/main.ps1:26
token mcadb-common.toml count=4 byFile=bin/mcadb/client.ps1:2,bin/mcadb/help.ps1:1,bin/mcadb/schema.ps1:1 locations=bin/mcadb/client.ps1:91,bin/mcadb/client.ps1:171,bin/mcadb/help.ps1:53,bin/mcadb/schema.ps1:125
token .mcadb-launch.json count=3 byFile=bin/mcadb/client.ps1:2,bin/mcadb/help.ps1:1 locations=bin/mcadb/client.ps1:90,bin/mcadb/client.ps1:222,bin/mcadb/help.ps1:78
token mcadb-launch.log count=7 byFile=bin/mcadb/cli.ps1:1,bin/mcadb/client.ps1:2,bin/mcadb/common.ps1:3,bin/mcadb/json.ps1:1 locations=bin/mcadb/cli.ps1:39,bin/mcadb/client.ps1:148,bin/mcadb/client.ps1:171,bin/mcadb/common.ps1:88,bin/mcadb/common.ps1:100,bin/mcadb/common.ps1:139,bin/mcadb/json.ps1:118
token mcadb-launch.err.log count=4 byFile=bin/mcadb/cli.ps1:1,bin/mcadb/client.ps1:3 locations=bin/mcadb/cli.ps1:39,bin/mcadb/client.ps1:149,bin/mcadb/client.ps1:171,bin/mcadb/client.ps1:183
token instances.json count=5 byFile=bin/mcadb/client.ps1:2,bin/mcadb/common.ps1:1,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/help.ps1:1 locations=bin/mcadb/client.ps1:183,bin/mcadb/common.ps1:31,bin/mcadb/contract-selftest.ps1:46,bin/mcadb/help.ps1:38
token options.txt count=6 byFile=bin/mcadb/main.ps1:1,bin/mcadb/run-dir.ps1:5 locations=bin/mcadb/main.ps1:35,bin/mcadb/run-dir.ps1:189,bin/mcadb/run-dir.ps1:194,bin/mcadb/run-dir.ps1:204,bin/mcadb/run-dir.ps1:209,bin/mcadb/run-dir.ps1:213
token onboardAccessibility:false count=2 byFile=bin/mcadb/run-dir.ps1:2 locations=bin/mcadb/run-dir.ps1:190,bin/mcadb/run-dir.ps1:213
token sync-mod-jar.ps1 count=8 byFile=bin/mcadb/help.ps1:2,bin/mcadb/jar.ps1:6 locations=bin/mcadb/help.ps1:34,bin/mcadb/help.ps1:64,bin/mcadb/jar.ps1:12,bin/mcadb/jar.ps1:27,bin/mcadb/jar.ps1:38,bin/mcadb/jar.ps1:42
token http://127.0.0.1: count=6 byFile=bin/mcadb/cli.ps1:1,bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:1,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/json.ps1:2 locations=bin/mcadb/cli.ps1:228,bin/mcadb/client.ps1:31,bin/mcadb/common.ps1:120,bin/mcadb/contract-selftest.ps1:19,bin/mcadb/json.ps1:87,bin/mcadb/json.ps1:113
token curl.exe count=4 byFile=bin/mcadb/cli.ps1:1,bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:1 locations=bin/mcadb/cli.ps1:234,bin/mcadb/client.ps1:35,bin/mcadb/common.ps1:134,bin/mcadb/json.ps1:94
token Exit-Contract count=47 byFile=bin/mcadb/cli.ps1:17,bin/mcadb/client.ps1:14,bin/mcadb/common.ps1:6,bin/mcadb/jar.ps1:4,bin/mcadb/json.ps1:2,bin/mcadb/run-dir.ps1:4
token Out-Json count=6 byFile=bin/mcadb/client.ps1:3,bin/mcadb/common.ps1:2,bin/mcadb/selftest.ps1:1
token Write-JsonOk count=10 byFile=bin/mcadb/cli.ps1:4,bin/mcadb/client.ps1:4,bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:1
token Write-JsonError count=3 byFile=bin/mcadb/common.ps1:1,bin/mcadb/json.ps1:2
token ConvertFrom-Json count=9 byFile=bin/mcadb/cli.ps1:3,bin/mcadb/client.ps1:2,bin/mcadb/common.ps1:2,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/json.ps1:1
token ConvertTo-Json count=9 byFile=bin/mcadb/cli.ps1:5,bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:1,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/json.ps1:1
token 25599 count=5 byFile=bin/mcadb/client.ps1:4,bin/mcadb/run-dir.ps1:1 locations=bin/mcadb/client.ps1:77,bin/mcadb/client.ps1:117,bin/mcadb/client.ps1:215,bin/mcadb/run-dir.ps1:12
token 900 count=5 byFile=bin/mcadb/client.ps1:3,bin/mcadb/help.ps1:1,bin/mcadb/schema.ps1:1 locations=bin/mcadb/client.ps1:79,bin/mcadb/client.ps1:141,bin/mcadb/help.ps1:54,bin/mcadb/schema.ps1:126
token 60 count=14 byFile=bin/mcadb/cli.ps1:3,bin/mcadb/schema.ps1:8,bin/mcadb/selftest.ps1:3 locations=bin/mcadb/cli.ps1:64,bin/mcadb/cli.ps1:73,bin/mcadb/cli.ps1:80,bin/mcadb/schema.ps1:34,bin/mcadb/schema.ps1:46,bin/mcadb/schema.ps1:62,bin/mcadb/schema.ps1:75,bin/mcadb/schema.ps1:88,bin/mcadb/schema.ps1:100,bin/mcadb/schema.ps1:113,bin/mcadb/schema.ps1:181,bin/mcadb/selftest.ps1:224
token --wait-for-device count=21 byFile=bin/mcadb/cli.ps1:8,bin/mcadb/contract-selftest.ps1:4,bin/mcadb/schema.ps1:9
token --json count=66 byFile=bin/mcadb/cli.ps1:7,bin/mcadb/client.ps1:4,bin/mcadb/common.ps1:1,bin/mcadb/contract-selftest.ps1:24,bin/mcadb/json.ps1:1,bin/mcadb/main.ps1:2,bin/mcadb/schema.ps1:27
token --project count=32 byFile=bin/mcadb/cli.ps1:2,bin/mcadb/client.ps1:11,bin/mcadb/common.ps1:3,bin/mcadb/contract-selftest.ps1:1,bin/mcadb/help.ps1:6,bin/mcadb/json.ps1:1,bin/mcadb/run-dir.ps1:4,bin/mcadb/schema.ps1:4
token --port count=24 byFile=bin/mcadb/client.ps1:13,bin/mcadb/help.ps1:6,bin/mcadb/run-dir.ps1:1,bin/mcadb/schema.ps1:4
token --sync-jar count=19 byFile=bin/mcadb/client.ps1:5,bin/mcadb/help.ps1:6,bin/mcadb/jar.ps1:6,bin/mcadb/schema.ps1:2
token --body-file count=10 byFile=bin/mcadb/cli.ps1:8,bin/mcadb/schema.ps1:2
token $script: count=124 byFile=bin/mcadb/cli.ps1:23,bin/mcadb/client.ps1:10,bin/mcadb/common.ps1:12,bin/mcadb/contract-selftest.ps1:18,bin/mcadb/jar.ps1:4,bin/mcadb/json.ps1:10,bin/mcadb/main.ps1:7,bin/mcadb/selftest.ps1:40
token Get-Instances count=6 byFile=bin/mcadb/cli.ps1:2,bin/mcadb/client.ps1:1,bin/mcadb/common.ps1:2,bin/mcadb/selftest.ps1:1
token Get-ConfigString count=3 byFile=bin/mcadb/client.ps1:1,bin/mcadb/run-dir.ps1:1,bin/mcadb/selftest.ps1:1
token 1.0.0 count=12 byFile=bin/mcadb/client.ps1:1,bin/mcadb/contract-selftest.ps1:3,bin/mcadb/help.ps1:4,bin/mcadb/jar.ps1:1,bin/mcadb/json.ps1:2,bin/mcadb/main.ps1:1 locations=bin/mcadb/client.ps1:81,bin/mcadb/contract-selftest.ps1:27,bin/mcadb/contract-selftest.ps1:164,bin/mcadb/help.ps1:33,bin/mcadb/help.ps1:55,bin/mcadb/help.ps1:65,bin/mcadb/help.ps1:71,bin/mcadb/jar.ps1:38,bin/mcadb/json.ps1:78,bin/mcadb/json.ps1:81,bin/mcadb/main.ps1:26

== duplicateLiterals count=31 ==
  literal --json count=26 fileCount=4 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal BAD_ARG count=23 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/run-dir.ps1
  literal status count=8 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal version count=8 fileCount=4 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/json.ps1,bin/mcadb/schema.ps1
  literal devices count=7 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal help count=7 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal stop count=7 fileCount=5 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/main.ps1,bin/mcadb/schema.ps1,bin/mcadb/selftest.ps1
  literal launch count=6 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal --help count=5 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/schema.ps1
  literal call count=4 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal command count=4 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal control count=4 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal functions count=4 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal POST count=4 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/run-dir.ps1
  literal shot count=4 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/schema.ps1
  literal SilentlyContinue count=4 fileCount=4 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1
  literal 1.0.0 count=3 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/json.ps1
  literal --max-time count=3 fileCount=3 files=bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1
  literal PORT count=3 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1,bin/mcadb/run-dir.ps1
  literal --project count=3 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/contract-selftest.ps1
  literal --wait-for-device count=3 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1
  literal CANNOT_CONNECT count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/common.ps1
  literal Continue count=2 fileCount=2 files=bin/mcadb/jar.ps1,bin/mcadb/selftest.ps1
  literal DEVICE_NOT_READY count=2 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/json.ps1
  literal gradlew.bat count=2 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/run-dir.ps1
  literal instances count=2 fileCount=2 files=bin/mcadb/common.ps1,bin/mcadb/contract-selftest.ps1
  literal instances.json count=2 fileCount=2 files=bin/mcadb/common.ps1,bin/mcadb/contract-selftest.ps1
  literal mcadb.cmd count=2 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1
  literal PLAYER count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1
  literal SIDE count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1
  literal WORLD count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/contract-selftest.ps1

== duplicateLines count=30 ==
  line count=8 fileCount=4 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=if ($script:JsonMode) { locations=bin/mcadb/cli.ps1:100,bin/mcadb/cli.ps1:245,bin/mcadb/cli.ps1:290,bin/mcadb/client.ps1:106,bin/mcadb/client.ps1:196,bin/mcadb/common.ps1:94,bin/mcadb/common.ps1:110,bin/mcadb/json.ps1:68
  line count=6 fileCount=6 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1,bin/mcadb/json.ps1,bin/mcadb/selftest.ps1 text=$code = $LASTEXITCODE locations=bin/mcadb/cli.ps1:235,bin/mcadb/client.ps1:36,bin/mcadb/common.ps1:135,bin/mcadb/jar.ps1:36,bin/mcadb/json.ps1:95,bin/mcadb/selftest.ps1:193
  line count=6 fileCount=6 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1,bin/mcadb/json.ps1,bin/mcadb/selftest.ps1 text=$prev = $ErrorActionPreference locations=bin/mcadb/cli.ps1:231,bin/mcadb/client.ps1:32,bin/mcadb/common.ps1:131,bin/mcadb/jar.ps1:32,bin/mcadb/json.ps1:91,bin/mcadb/selftest.ps1:189
  line count=6 fileCount=6 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1,bin/mcadb/json.ps1,bin/mcadb/selftest.ps1 text=} finally { $ErrorActionPreference = $prev } locations=bin/mcadb/cli.ps1:236,bin/mcadb/client.ps1:37,bin/mcadb/common.ps1:136,bin/mcadb/jar.ps1:39,bin/mcadb/json.ps1:96,bin/mcadb/selftest.ps1:194
  line count=5 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1 text=Write-Host '' locations=bin/mcadb/contract-selftest.ps1:206,bin/mcadb/selftest.ps1:32,bin/mcadb/selftest.ps1:115,bin/mcadb/selftest.ps1:122,bin/mcadb/selftest.ps1:230
  line count=4 fileCount=4 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=$ErrorActionPreference = 'SilentlyContinue' locations=bin/mcadb/cli.ps1:232,bin/mcadb/client.ps1:33,bin/mcadb/common.ps1:132,bin/mcadb/json.ps1:92
  line count=4 fileCount=2 files=bin/mcadb/jar.ps1,bin/mcadb/run-dir.ps1 text=return $null locations=bin/mcadb/jar.ps1:15,bin/mcadb/jar.ps1:69,bin/mcadb/run-dir.ps1:96,bin/mcadb/run-dir.ps1:110
  line count=3 fileCount=3 files=bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1 text=} catch { return $null } locations=bin/mcadb/client.ps1:55,bin/mcadb/common.ps1:18,bin/mcadb/jar.ps1:58
  line count=3 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/client.ps1 text=elseif ($a -eq '--json') { $script:JsonMode = $true } locations=bin/mcadb/cli.ps1:60,bin/mcadb/client.ps1:74,bin/mcadb/client.ps1:212
  line count=3 fileCount=3 files=bin/mcadb/cli.ps1,bin/mcadb/common.ps1,bin/mcadb/jar.ps1 text=if ($code -ne 0) { locations=bin/mcadb/cli.ps1:237,bin/mcadb/common.ps1:137,bin/mcadb/jar.ps1:41
  line count=3 fileCount=3 files=bin/mcadb/client.ps1,bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=if ($script:Token) { $curlArgs += @('-H', "X-Scaffold-Token: $($script:Token)") } locations=bin/mcadb/client.ps1:30,bin/mcadb/common.ps1:122,bin/mcadb/json.ps1:89
  line count=2 fileCount=2 files=bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=$curlArgs += $url locations=bin/mcadb/common.ps1:129,bin/mcadb/json.ps1:90
  line count=2 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/json.ps1 text=$curlArgs = @('-s', '-S', '--max-time', '3') locations=bin/mcadb/client.ps1:29,bin/mcadb/json.ps1:88
  line count=2 fileCount=2 files=bin/mcadb/jar.ps1,bin/mcadb/selftest.ps1 text=$ErrorActionPreference = 'Continue' locations=bin/mcadb/jar.ps1:33,bin/mcadb/selftest.ps1:190
  line count=2 fileCount=2 files=bin/mcadb/main.ps1,bin/mcadb/selftest.ps1 text=$ErrorActionPreference = 'Stop' locations=bin/mcadb/main.ps1:18,bin/mcadb/selftest.ps1:17
  line count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/run-dir.ps1 text=$items = @() locations=bin/mcadb/cli.ps1:101,bin/mcadb/run-dir.ps1:69
  line count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/common.ps1 text=$list = @(Get-Instances) locations=bin/mcadb/cli.ps1:99,bin/mcadb/common.ps1:49
  line count=2 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/json.ps1 text=$out = & curl.exe @curlArgs 2>$null locations=bin/mcadb/client.ps1:35,bin/mcadb/json.ps1:94
  line count=2 fileCount=2 files=bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=$s = [regex]::Replace($s, '\\u([0-9a-fA-F]{4})', { param($m) [char][int]('0x' + $m.Groups[1].Value) }) locations=bin/mcadb/common.ps1:82,bin/mcadb/json.ps1:21
  line count=2 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1 text=$script:Bad = @() locations=bin/mcadb/contract-selftest.ps1:50,bin/mcadb/selftest.ps1:24
  line count=2 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1 text=$script:Checks = 0 locations=bin/mcadb/contract-selftest.ps1:49,bin/mcadb/selftest.ps1:23
  line count=2 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1 text=$script:Checks++ locations=bin/mcadb/contract-selftest.ps1:53,bin/mcadb/selftest.ps1:45
  line count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/common.ps1 text=$tmp = [IO.Path]::GetTempFileName() locations=bin/mcadb/cli.ps1:229,bin/mcadb/common.ps1:125
  line count=2 fileCount=2 files=bin/mcadb/common.ps1,bin/mcadb/json.ps1 text=[Console]::Out.WriteLine($s) locations=bin/mcadb/common.ps1:83,bin/mcadb/json.ps1:22
  line count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/run-dir.ps1 text=if ($idx -lt 0) { locations=bin/mcadb/cli.ps1:186,bin/mcadb/run-dir.ps1:201
  line count=2 fileCount=2 files=bin/mcadb/cli.ps1,bin/mcadb/common.ps1 text=if ($list.Count -eq 0) { locations=bin/mcadb/cli.ps1:117,bin/mcadb/common.ps1:50
  line count=2 fileCount=2 files=bin/mcadb/contract-selftest.ps1,bin/mcadb/selftest.ps1 text=if ($script:Bad.Count -eq 0) { locations=bin/mcadb/contract-selftest.ps1:210,bin/mcadb/selftest.ps1:231
  line count=2 fileCount=2 files=bin/mcadb/client.ps1,bin/mcadb/run-dir.ps1 text=if (-not [IO.Directory]::Exists($runDir)) { [IO.Directory]::CreateDirectory($runDir) | Out-Null } locations=bin/mcadb/client.ps1:145,bin/mcadb/run-dir.ps1:188
  line count=2 fileCount=2 files=bin/mcadb/main.ps1,bin/mcadb/selftest.ps1 text=try { [Console]::OutputEncoding = [Text.Encoding]::UTF8 } catch { } locations=bin/mcadb/main.ps1:19,bin/mcadb/selftest.ps1:18
  line count=2 fileCount=2 files=bin/mcadb/json.ps1,bin/mcadb/run-dir.ps1 text=while ($true) { locations=bin/mcadb/json.ps1:115,bin/mcadb/run-dir.ps1:26
```

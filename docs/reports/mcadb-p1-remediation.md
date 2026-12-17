# mcadb P1 整改报告（接口与耦合审查 283）

对应审查清单：`docs/reports/mcadb-interface-review.md` 的 P1-1 ~ P1-4；本 PR 分支 `YuMo-233/seahorse`（base `main`）。

## 结论

- P1-1 ~ P1-4 全部落地，只收敛重复与双真相源，**不改产品行为**（子命令参数、退出码、输出文本保持原样）。
- `bin/mcadb/selftest.ps1`：**OK 94/94**（整改前因 P1-1 模块注册表检查红）。
- `bin/mcadb/contract-selftest.ps1`：**CLI CONTRACT OK: 113 checks**。
- `scripts/mcadb-audit/audit.ps1`（整改后）：`selftestRulePass=True`、`missingInCli=-`、`missingInHelp=-`、`flagBranches distinct=16 sites=16`、`curlSites=1`、`X-Scaffold-Token count=1`。
- 未合并 PR，等监工合并。

## P1-1 模块注册表与磁盘双真相源

改法：每个运行时模块在**文件第 1 行**写标记 `#@mcadb-module order=<n>`，顺序即给 `main.ps1` dot-source 的顺序：

| order | 模块 |
|---|---|
| 10 | json.ps1 |
| 20 | common.ps1 |
| 30 | schema.ps1 |
| 40 | help.ps1 |
| 50 | run-dir.ps1 |
| 60 | jar.ps1 |
| 70 | client.ps1 |
| 80 | cli.ps1 |

- `main.ps1` 扫描 `bin/mcadb/*.ps1`，按标记的 order 排序 dot-source；**没有**手写文件清单，也**没有**硬编码排除名单。
- 未标记文件只允许两类：入口 `main.ps1`、测试类（文件名含 `test`，即 `selftest.ps1` / `contract-selftest.ps1`）；其余未标记运行时文件会在启动时直接报错。
- `selftest.ps1` M1 改为同样的标记扫描：要求磁盘上标记数与已加载运行时模块一致、order 唯一、无非法的未标记 .ps1；并断言 `main.ps1` 里不出现字面 `.ps1` 清单。新增一个测试辅助 .ps1（文件名含 test，或未标记但属于测试）不再让自检误红。
- `contract-selftest.ps1` 未注册进 `$McadbModules` 的问题随 `$McadbModules` 硬编码表一起消失：它现在是未标记的测试脚本，不是运行时模块。

验收读数：`modules registered=8 ruleOnDisk=8 unregisteredOnDisk=- missingRegisteredOnDisk=- duplicates=- selftestRulePass=True`。

## P1-2 子命令契约单一来源

- `schema.ps1` 新增 `Get-CommandSchema` / `Get-CommandNames` / `Get-CommandEntry` / `Get-CommandNamesByDispatch` / `Get-GlobalSchema`，成为子命令名、参数、用法行、全局选项的**唯一来源**。
- `help.ps1` 由 schema 渲染用法行（`Show-Help` / `Show-LaunchHelp` / `Show-StopHelp`），不再手抄；help 里不再漏 `help`/`version`，`launch` 不再重复出现。
- `cli.ps1` 里 `--wait-for-device` 的白名单数组改成 `(Get-CommandNames) -contains $nxt`；未知命令提示的候选列表也由 `Get-CommandNames` 生成。
- `contract-selftest.ps1` 删掉硬编码 12 个命令名的 `foreach ($n in @(...))`，改为 dot-source `schema.ps1` 取 `Get-CommandNames` 做集合断言。
- `selftest.ps1` 新增 **M5 command catalog（schema ↔ cli dispatch）**：从 `schema.ps1` 读命令名，从 `cli.ps1` 读 switch case 标签与直通 `launch`/`stop`（client.ps1 入口），两边集合必须相等；新增/改名子命令只改一处就红。

验收读数：`commandSets schema=12 cliAll=12 contract=12 helpUsageDistinct=12 helpUsageLines=12`，`diff missingInCli=- extraInCli=- missingInContract=- extraInContract=- missingInHelp=- extraInHelp=-`。

## P1-3 全局参数解析收敛

- `cli.ps1` 统一解析 `--json`、`-s/--serial`、`--wait-for-device`、`-t/--token`、`-o/--out`、`--project`、`--port`、`-h/--help/-?`，写入 `$script:Opt*`；launch/stop 不再各自跑参数循环。
- `client.ps1` 的 `Invoke-Launch` / `Invoke-Stop` 删掉重复的 `-h`/`--json`/`--project`/`--port` 分支，改用全局解析结果，只保留自身参数（`--timeout`、`--sync-jar`）。
- 帮助分派统一：`mcadb --help`、`mcadb help`、`mcadb launch --help`、`mcadb stop --help` 都由一处出口处理；`--json --help` 帮助优先、退出码 0。

验收读数：`flagBranches distinct=16 sites=16`（整改前 24 处），`--json` / `--project` / `--port` / `-h|--help|-?` 各只剩 cli.ps1 一处。

## P1-4 HTTP/JSON 底座

- `common.ps1` 的 `Invoke-HttpRequest` 是唯一 curl 调用点，带 `-TimeoutSec`、`-OutFile`；`X-Scaffold-Token` 头只在此处拼一次。
- `$script:Endpoints` 表 + `Get-Endpoint`：endpoint 常量只存在 `common.ps1`；health URL 由 `Get-HealthUrl` 派生。
- `shot` 不再自己拼 curl，改走 `Invoke-HttpRequest -OutFile`；`json.ps1` 的版本探测与 `client.ps1` 的 `Test-Health` 也走同一层。
- `$curlArgs` 只剩 `Invoke-HttpRequest` 内一份；HTTP 相关的 `ErrorActionPreference`/`$LASTEXITCODE`/try-finally 收进 `Invoke-HttpRequest` 与 `Invoke-NativeCapture` 两处底座。

验收读数：`curlSites=1 curlLocations=bin/mcadb/common.ps1:166`；`token X-Scaffold-Token count=1 locations=bin/mcadb/common.ps1:156`；endpoint 8 个全部只在 `bin/mcadb/common.ps1` 定义（`/api/health` 另在 `contract-selftest.ps1` 的假服务端里出现 2 次，那是测试替身自己声明的路径，保留）。

## 复跑命令与读数（整改后，真实输出截取）

```
powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb/selftest.ps1
  ...
  OK  M5 command catalog (schema <-> cli dispatch)

mcadb selftest: OK 94/94 checks passed
```

```
powershell -NoProfile -ExecutionPolicy Bypass -File bin/mcadb/contract-selftest.ps1

CLI CONTRACT OK: 113 checks
```

```
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/mcadb-audit/audit.ps1

== scope ==
files=12 ps1=11 runtime=9 test=2 totalLines=2147 totalBytes=112075 totalFunctions=66 runtimeFunctions=57

== modules ==
registered=8 ruleOnDisk=8 unregisteredOnDisk=- missingRegisteredOnDisk=- duplicates=- selftestRulePass=True

== cliContract ==
commandSets schema=12 cliAll=12 cliSwitch=10 cliPassthrough=2 contract=12 helpUsageDistinct=12 helpUsageLines=12
diff missingInCli=- extraInCli=- missingInContract=- extraInContract=- missingInHelp=- extraInHelp=-
cliPassthrough: launch@bin/mcadb/cli.ps1:100 stop@bin/mcadb/cli.ps1:101

globalOptions count=6
flagBranches distinct=16 sites=16
  --json count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:46
  --port count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:75
  --project count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:69
  -h count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:81
  --help count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:81
  -? count=1 files=bin/mcadb/cli.ps1 locations=bin/mcadb/cli.ps1:81

== http ==
curlSites=1 curlLocations=bin/mcadb/common.ps1:166
endpoints=8
  /api/call count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:23
  /api/clientcommand count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:24
  /api/control count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:27
  /api/functions count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:22
  /api/health count=3 files=bin/mcadb/common.ps1,bin/mcadb/contract-selftest.ps1 locations=bin/mcadb/common.ps1:20,bin/mcadb/contract-selftest.ps1:26,bin/mcadb/contract-selftest.ps1:164
  /api/screen/shot count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:25
  /api/screen/ui count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:26
  /api/state count=1 files=bin/mcadb/common.ps1 locations=bin/mcadb/common.ps1:21

== tokens ==
token X-Scaffold-Token count=1 byFile=bin/mcadb/common.ps1:1 locations=bin/mcadb/common.ps1:156
```

读数对照（整改前 → 整改后）：

| 项 | 整改前 | 整改后 |
|---|---|---|
| selftest 模块清单检查 | `selftestRulePass=False`（unregisteredOnDisk=contract-selftest.ps1） | `selftestRulePass=True` |
| selftest 检查数 | 66（仅修 P1-1 后；原基线 M1 红） | 94（新增 M5） |
| cli 分发集合差 | 漂移 | `missingInCli=- extraInCli=-` |
| help 用法行 | 漏 help/version，launch 重复 | 12 行、去重 12、差集为空 |
| `--json` 分支 | 4 | 1 |
| `--project` / `--port` 分支 | 各 2 | 各 1 |
| `-h/--help/-?` 分支 | 3 | 1 |
| flagBranches 站点 | 多处重复（同一旗标分散 cli/client） | 16（16 个旗标各恰一处） |
| curl 直连点 | 4 | 1 |
| `X-Scaffold-Token` 头 | 3 | 1 |

## 刻意没改 / 边界说明

- **不改行为**：`launch`/`stop` 未知参数仍报 `BAD_ARG` 退出 1，`--port` 非法值报错的命令名仍是 `mcadb launch` / `mcadb stop`；`--wait-for-device` 语义、退出码不变。
- `audit.ps1` 的取数口径同步到新的单一来源（模块看首行标记、help 实际渲染、契约从 schema 派生、cli 分发额外认 `Invoke-Launch`/`Invoke-Stop` 直通），否则旧正则抓不到被消除的重复点。
- **保留的两处非 HTTP try-finally**：`jar.ps1`（同步子进程，需合并 stderr 并打印）与 `selftest.ps1`（探针，需 `Continue` 与 stderr 文本）。它们不在 P1-4 的 HTTP/JSON 底座范围，改动会变输出，故不动。
- `contract-selftest.ps1` 里假 HTTP 服务端的 `/api/health` 字面量保留：那是测试替身自身的路径声明，不是产品 endpoint 复制。
- `bin/mcadb/contract-selftest.ps1` 未加 BOM（原文件就没有），避免无关 diff；其余模块的 UTF-8 BOM 已核对（audit files 表 bom 全 True）。

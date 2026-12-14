# mcadb jar 怎么发到各工区

结论先行：**客户端只认 `<project>/run/mods/mcadb-1.0.0.jar`**，这个 jar 靠脚本分发，云端流水线不读本机的它。脚手架 main 前进以后，落后不会有人报出来，只能比 md5 才知道。

## 1. 客户端加载的是哪个 jar

`gradlew runClient`（ModDevGradle）加载的是 `<project>/run/mods/` 下的 jar，**不是** `build/libs/mcadb-1.0.0.jar`，也不是 `build/moddev/`。`run/mods/` 里那份不会自己跟着 main 走，所以全机几十份工区的 jar 会长期停在旧版本，而且没有任何地方会报警。

## 2. 云端不读本机 jar

`visual-shot.yml` 按 `scaffold_ref` tag 自己 checkout + 构建再拍图，所以云端拍图不受本机 `run/mods` 影响。**只有本机跑客户端才需要这件事。**

## 3. 两条命令

批量分发（全机所有工区）：

```powershell
# 先看会改哪些（不写盘）
powershell -NoProfile -ExecutionPolicy Bypass -File bin/sync-mod-jar.ps1 -DryRun

# 真改：把各工区 run/mods 里的 jar 对齐到权威 jar
powershell -NoProfile -ExecutionPolicy Bypass -File bin/sync-mod-jar.ps1 -Jar <权威 jar>
```

- `-Jar <path>`：权威 jar。省略时用本仓库 `build/libs/mcadb-1.0.0.jar`（要先 `./gradlew build`，否则可能是旧的）。
- `-Root <dir>`：搜索根，可重复（`-Root A -Root B`）。默认 `C:\Users\Administrator\orca\workspaces` 和 `D:\app`。
- `-DryRun`：只打印表格，一个字节都不写。
- `-Target <path>`：只对齐这几个精确目标（可重复，文件不存在就新建），给了它就忽略 `-Root`。
- 只认 `*/run/mods/mcadb-1.0.0.jar` 这一种路径；`build/libs/`、`build/moddev/` 永远不碰（给 `-Target` 指到它们外面会直接退 1）。
- 退出码：`0` 全部一致或没找到目标；`1` 参数错或权威 jar 不存在；`2` 至少一份覆盖失败（末尾列失败项）。

单工区（启动前顺手对齐）：

```powershell
bin\mcadb.cmd launch --project <目录> --sync-jar <权威 jar>
```

`--sync-jar` 只做「从给定 jar 复制到本工区 `run/mods`」，**绝不 rebuild**（rebuild 慢几分钟，还会和正在跑的 Gradle daemon 打架）。复制失败就退 1，一个客户端都不起。

不带 `--sync-jar` 时也有这些事会发生（都在起客户端**之前**，权威 jar = 和 `sync-mod-jar.ps1` 同仓库的 `build/libs/mcadb-1.0.0.jar`）：

| 情况 | launch 做什么 | 输出 |
| --- | --- | --- |
| `run/mods` 里还没有 jar（新工区第一次起客户端），且权威 jar 存在 | 自动对齐一次（只复制，不 rebuild） | `auto-sync: 新工区 run/mods 缺 jar，已对齐到 <md5>` |
| jar 落后、无 `.keep` | **自动覆盖**成权威 jar，打 `auto-sync: ...已覆盖` | `auto-sync: 本工区 jar md5=<旧> 与权威 jar md5=<新> 不同，已覆盖` |
| jar 落后、有 `.keep` | 跳过，打 `keep: ...删除它就会自动跟版` | `keep: run/mods/mcadb-1.0.0.jar.keep 存在，跳过自动覆盖（删掉它就会自动跟版）` |
| 权威 jar 不存在（这个仓库还没 `./gradlew build` 过） | 什么都不做，照常启动 | 无 |
| jar 存在且 md5 与权威 jar 相同 | 什么都不做 | 无 |

**故意锁旧版**：工区需要停在旧 jar 时，在 `run/mods/` 放一个空文件 `mcadb-1.0.0.jar.keep`（内容无所谓，存在即可）。launch 见到它就只打一行 `keep:`、不覆盖；删掉这个文件，下次 launch 就会自动跟版。

补/覆盖 jar 失败（例如目标只读）就退 1，不会起一个没加载 mod 的客户端。launch 也不记录「上次用的是哪个 jar」——要临时指定别的 jar 就显式加 `--sync-jar`（它的优先级高于自动覆盖）。

## 4. 怎么判断「我这台是不是最新」

唯一可靠的办法是**比 md5**，别看时间戳、别看版本号（jar 里的版本字符串不随构建变）。

Git Bash（Linux/WSL 侧同理，把前两个路径换成你的搜索根）：

```bash
find /c/Users/Administrator/orca/workspaces /d/app -path "*/run/mods/*" -name mcadb-1.0.0.jar -exec md5sum {} +
```

PowerShell（和 `sync-mod-jar.ps1 -DryRun` 同一套判据）：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File bin/sync-mod-jar.ps1 -DryRun
```

拿上面那份权威 jar 的 md5（`md5sum build/libs/mcadb-1.0.0.jar`）和表里的 `new md5` 对：不相等的就是落后项，`same` 的就是已经对齐。表里 `targets=N` 就是全机份数，和 `find` 数出来的份数应当一致。

## 5. 自检

`bin/sync-mod-jar-selftest.ps1`（CI 的 `windows-selftest` job 里跑）造 3 个假工区（2 份旧 jar、1 份新 jar）+ 1 个 `build/libs/` 诱饵，断言：真跑后 3 份 `run/mods` 全变成新 md5、诱饵一根毫毛没动、`-DryRun` 不写盘、`-Target` 指到 `run/mods` 外会被拒。最后一组经 `bin/mcadb.cmd launch`（假 gradlew）覆盖：jar 缺失 → 自动补齐、jar 落后无 `.keep` → 自动覆盖成权威 md5、jar 落后有 `.keep` → 只打 `keep:` 不覆盖、jar 已最新 → 提示都不出；再补一个「权威 jar 不存在 → 什么都不做、照常启动」。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File bin/sync-mod-jar-selftest.ps1
```

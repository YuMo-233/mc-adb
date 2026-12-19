# Java / Gradle 项目 GitHub Actions CI 提速指南

> 适用对象：在 GitHub Actions 上跑 **Java + Gradle**（含 NeoForge / Forge / 纯 JVM）的项目。
> 目标：在 **不放松任何验收口径**（测试断言、required-tests 数量、视觉门槛、必须全绿的 job）的前提下，
> 缩短一次 workflow 的墙钟时间。所有数字都来自 [YuMo-233/worldbox](https://github.com/YuMo-233/worldbox) 的实测，
> 换到别的项目时方法照搬、数字重测。

CI 提速不是「把步骤删掉」，而是「把同一份时间在更少的地方重复花」。顺序永远是：
**先测基线 → 找到时间真正花在哪 → 只动有把握的环节 → 用同一条分支重跑验证 → 确认验收口径没被动过。**

---

## 0. 先测基线，别凭感觉

不知道时间花在哪就动手，多半白忙。先用 `gh` 把每个 job、每个 step 的耗时拉出来。

```bash
# 列出最近的 run（注意：number 不等于 API id，取 databaseId）
gh run list --workflow build.yml --limit 5 \
  --json number,databaseId,headBranch,status,conclusion

# 拿某个 run 的 job 明细（databaseId 才是 gh api / gh run view 要的那个 id）
gh api repos/<owner>/<repo>/actions/runs/<databaseId>/jobs \
  --jq '.jobs[] | {name, status, conclusion, started_at, completed_at}'
```

job 级只有总时长；要看 **step 级**，直接翻某个 job 的日志，找每个 `##[group` 的时间戳差。
worldbox 当时量出来的基线（`master`、缓存已热）：

| job | 总时长 | 其中 |
|---|---|---|
| build | 104 s | Setup Gradle 10 s · yumoai publishToMavenLocal 25 s · `./gradlew build` 57 s |
| game-test (512) | 581 s | Setup Gradle 18 s · yumoai 编译 23 s · GameTest 528 s |
| game-test (1024) | 2226 s | Setup Gradle 12 s · yumoai 编译 33 s · GameTest 2172 s（≈36 min） |

整条 workflow 墙钟 ≈ **39 分钟**，其中 1024 档一档就占了 36 分钟。**这一步的产出是「时间都花在哪」的结论，比任何改动都值钱。**

---

## 1. 缓存：让重复的编译不重复做

### 1.1 单个 job 内：`gradle/actions/setup-gradle`

这是 Java/Gradle 项目性价比最高的一步。它缓存 Gradle User Home（依赖 jar + build cache），
并在 job 结束时自动保存。配合 `gradle.properties` 里的三个开关：

```properties
org.gradle.caching=true          # build cache：命中时直接复用任务输出，跳过编译
org.gradle.parallel=true         # 多模块并行
org.gradle.configuration-cache=true  # 缓存配置阶段，省掉每次重新 configure
```

```yaml
- uses: actions/setup-java@v4
  with: { java-version: '21', distribution: 'temurin' }
- uses: gradle/actions/setup-gradle@v4   # 自动 restore/save Gradle 缓存
```

> 注意 build cache 的取舍：它会让「结果」被复用。如果你的目的是**每次都真正执行**（比如单测要暴露 flaky），
> 那一步要显式加 `--no-build-cache`。mc-adb 的 `build.yml` 就对单测这么做了——那是刻意为之，不是漏配。
> **提速前想清楚哪些步骤需要「真跑」，别为了快把验收步骤也缓存成假绿。**

### 1.2 跨 job：把公共前置产物做成 artifact 复用

如果多个 job 都要同一份「先编译出来的东西」（典型：私有依赖、代码生成产物、公共子模块），
别让每个 job 各编译一遍——**编一次，传成 artifact，其余 job 下载**。

worldbox 的三个 job（build / 512 / 1024）原先各自 `checkout` + `publishToMavenLocal` 编译一遍 yumoai（25–33 s/档）。
改成 build job 编一次、传制品、两档下载：

```yaml
# build job：编译完顺手上传
- name: 上传 yumoai 制品
  uses: actions/upload-artifact@v4
  with:
    name: yumoai-m2
    path: ~/.m2/repository/com/yumo233/yumoai
    if-no-files-found: error      # 没产物就直接红，避免下游拿到空目录还往下跑

# game-test 各档：下载复用，不再各自编译
- name: 下载 yumoai 制品
  uses: actions/download-artifact@v4
  with:
    name: yumoai-m2
    path: ~/.m2/repository/com/yumo233/yumoai
```

要点：
- `path` 指到**具体子目录**（如 `com/yumo233/yumoai`），别把整个 `~/.m2` 传上去——又慢又占配额。
- `if-no-files-found: error` 是安全带：产物缺失时让上游 job 立刻红，而不是下游静默拿到空路径。
- 版本号这类「校验信息」仍从源文件现抠（worldbox 从 `build.gradle` 里 grep 版本号再 `ls` 确认），别在 workflow 里写死。

---

## 2. 并行化与依赖结构

### 2.1 互相独立的档位用 matrix 并行

worldbox 的 512 / 1024 两档 GameTest 互不依赖，就该是矩阵里的两个并行 job，而不是一条 `needs` 串起来的长链：

```yaml
game-test:
  needs: build
  strategy:
    fail-fast: false            # 一档红不让另一档被取消，两档结果都要看
    matrix:
      sandbox: [512, 1024]
  runs-on: ubuntu-latest
```

先确认现状：很多项目「感觉慢」其实是**已经是并行**，却在串行链上找原因。用 `gh api .../jobs` 看各 job 的
`started_at` 是否重叠，一眼就能判断串行还是并行。

### 2.2 删掉没必要的 `needs`

`needs` 是有代价的：下游 job 要等上游**整个**跑完。只有当下游真的依赖上游产物时才加。
worldbox 里 game-test 依赖 build 是因为要复用 build 产出的制品；如果某 job 自己就能编译出所需一切，
就别挂 `needs`，让它跟 build 并行。

### 2.3 去重重复步骤

同一份编译/检查在一个 workflow 里出现三次，就是三倍的墙钟（并行时取最大值，串行时全算）。
第 1.2 节的 artifact 复用就是最典型的一次去重。**先数一数「同一个动作出现了几次」，往往比加机器更管用。**

---

## 3. 按需跳过

不是每次 push 都需要跑全部。两类常见跳过：

- **路径过滤**：只改文档 / 只改某个子模块时，用 `paths` / `paths-ignore` 或不相关 job 的条件 `if` 跳过。
  ```yaml
  on:
    pull_request:
      paths-ignore: ['**/*.md', 'docs/**']
  ```
  ⚠️ 别把「会改变构建结果的目录」也 ignore 掉——判断标准是「这个文件变了，构建产物会不会变」。
- **手动触发单独分组**：`workflow_dispatch` 的 run 往往要保留（排查用），别被 `cancel-in-progress` 误杀（见第 4 节）。

---

## 4. 超时与排队

- **给每个 job 设 `timeout-minutes`**：卡死的 job 不该占着 runner 烧到默认 6 小时。worldbox 给 GameTest 档设了
  分档超时（512 一档、1024 一档更宽），既兜底又不至于误杀正常长跑。
- **concurrency 组**：同分支连续 push 时取消排队中的旧 run，省 runner；但手动触发要豁免。
  ```yaml
  concurrency:
    group: ${{ github.workflow }}-${{ github.ref }}-${{ github.event_name == 'workflow_dispatch' && format('dispatch-{0}', github.run_id) || 'auto' }}
    cancel-in-progress: ${{ github.event_name != 'workflow_dispatch' }}
  ```
- **排队时间也是墙钟**：大 runner（`-4xl` 等）池子小、排队久。如果 job 本身吃不到那么多核，
  换大 runner 只会把「跑得快」换成「排得久」。先看第 6 节的单线程判据再决定。

---

## 5. 验证方法（每次改动都走一遍）

1. **同一分支重跑**：把改动 push 到特性分支，让 PR 触发 CI，跟 `master` 基线比。
2. **比 job 级 + step 级耗时**：用第 0 节的命令拉前后两次的 `started_at/completed_at`，逐 step 对差值。
3. **确认验收口径没动**：
   - 三档（或所有必须绿的 job）仍全部 `success`；
   - GameTest 仍输出 `All 198 required tests passed`，**required-tests 数量一字不差**；
   - 结果校验脚本 / 视觉门槛的 md5 或阈值行没被改（用 `git diff` 证明，而不是口头保证）。
4. **多跑一次排除偶然**：缓存冷热、runner 负载都会让单次数字抖动，至少跑两次取稳定值。

---

## 6. 常见坑

- **坑一：把验收步骤也「优化」掉。** 提速的边界是「不放松验收」。测试断言、required-tests 数量、视觉门槛、
  必须全绿的 job——这些一个都不能少。缓存、并行、跳过都只是改变「在哪跑、跑几次」，不改变「跑什么、过不过」。
- **坑二：给单线程负载上大 runner。** 先看线程 dump 判断并行度：
  ```bash
  # 从 job 日志里抓线程 dump 的 cpu=/elapsed=，粗算总核数
  grep -aoE 'cpu=[0-9.]+ms' run.log | awk -F'[=m]' '{s+=$2} END {print s/1000 " s CPU"}'
  ```
  worldbox 1024 档实测总 CPU ≈ 656 s / 448 s ≈ **1.5 核**，`Server thread` 单线程占大头、GC 线程空闲——
  这是**单线程瓶颈**，加核不会快，只会多排队。这种瓶颈只能靠「少跑 / 换算法」解，CI 层面动不了。
- **坑三：缓存 key 写错，缓存永远不命中或命中错的。** setup-gradle 默认 key 含 lockfile 哈希；
  自建 `actions/cache` 时 key 要带上「会影响产物的输入」，否则要么永不命中、要么复用了过期产物。
- **坑四：artifact 传了个寂寞。** `path` 太宽（传整个 `.m2`/`build`）又慢又占配额；
  没加 `if-no-files-found: error` 时产物缺失也静默通过，下游才炸。
- **坑五：只看一次数字就下结论。** 缓存冷/热、runner 争抢会让单次耗时差出几十秒甚至几分钟，务必多跑。

---

## 7. 案例复盘：worldbox 实测

**基线**（`master`、热缓存）：整条 workflow ≈ 39 min，1024 档一档占 36 min。

**能动的**：三个 job 各自重复编译 yumoai（25–33 s/档）→ 改成编一次、artifact 复用（第 1.2 节）。
**动不了的**：1024 档的 36 min 是单线程游戏逻辑（≈1.5 核），CI 层面无解；512/1024 本就并行，缓存本就开着。

结论很朴素：**先量出来时间在哪，再决定动不动手。** worldbox 里真正可省的是重复编译那一小段；
真正的大头（单线程 GameTest）不是 CI 配置能救的——认清这一点，就不会把预算浪费在换大 runner 上。

| job | 优化前 | 说明 |
|---|---|---|
| build | 104 s | 不变（新增上传制品数秒） |
| game-test 512 | 581 s | 省掉 yumoai 编译 ≈23 s |
| game-test 1024 | 2226 s | 省掉 yumoai 编译 ≈33 s |

> 优化后实测数字见 worldbox PR 里同分支重跑的对照表；方法同上，换项目重测。

---

## 参考

- GitHub Docs · Caching dependencies to speed up workflows — https://docs.github.com/actions/using-workflows/caching-dependencies-to-speed-up-workflows
- GitHub Docs · Workflow syntax（`concurrency` / `timeout-minutes` / `paths`）— https://docs.github.com/actions/using-workflows/workflow-syntax-for-github-actions
- gradle/actions（`setup-gradle` 缓存与 build cache 集成）— https://github.com/gradle/actions
- Gradle Docs · The Gradle build cache — https://docs.gradle.org/current/userguide/build_cache.html
- actions/upload-artifact · actions/download-artifact — https://github.com/actions/upload-artifact 、https://github.com/actions/download-artifact

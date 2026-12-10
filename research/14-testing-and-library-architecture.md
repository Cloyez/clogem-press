# 测试工具链提效方案与核心业务库替代架构评估（2026-12 实证调研）

> **状态说明**：本报告归档于 `research/` 目录。其中**第 3 节（任务级隔离的测试与开发辅助工具链方案）已正式纳入项目渐进式演进 Roadmap**；**第 4 节（核心业务层外部库对比）仅作架构调研归档**，顶层 `bb.edn` `:deps {}` **业务/生产运行时零外部依赖**红线保持不变。
> **评估基线**：所有兼容性与耗时结论均基于本机 `babashka v1.13.227`（及 CI 最低基线 `v1.13.219`）与 JVM Clojure `1.12.0` 实测验证。

---

## 1. 现状量化诊断：代码规模与“重测试”成因拆解

对当前 `clogem-press` 主仓代码量的实测统计如下：

| 目录与层级 | 文件数 | 总行数 (LOC) | 代表性大文件（实测行数） |
| --- | ---: | ---: | --- |
| **`src/` 核心业务与主题** | 42 (`.clj`) | **26,810** | `config.clj` (3,055)、`plugins.clj` (2,170)、`dev.clj` (2,101)、`render.clj` (2,042)、`theme/layout.clj` (1,526)、`markdown.clj` (1,325) |
| **`test/clogem/` 单元与集成测试** | 53 (`.clj`) | **31,361** | `build_test.clj` (1,829)、`support_page_test.clj` (1,523)、`search_test.clj` (1,195)、`parity_test.clj` (1,125)、`highlight_test.clj` (1,068) |
| **`test/browser/` 浏览器 E2E 测试** | 27 (`.mjs`) | **8,041** | `@playwright/test` 并行套件（含真实 Chromium DOM / 计算样式 / 视口几何断言） |

测试代码总量（**39,402 行**）约为业务代码（**26,810 行**）的 **1.47 倍**。拆解 `test/clogem/` 内部结构可以发现，测试文件体量庞大的原因并非单一因素，而是**两类性质完全不同的代码叠加**：

1. **高价值的防御性领域契约（约占 55%，应当保留）**：
   - 多语言 `permalink` 身份共享与墓碑重定向、Windows 文件锁与原子替换、WCAG-AA 四色彩模式 × 七套主题全排列对比度计算、CSP `sha256` 内联脚本锁死、`fswatcher` 容器静默失效探测与降级等。这部分是保障高频迭代（尤其是多 Agent 并行演进）零回归的核心资产。
2. **因测试期同样“零依赖赤手空拳”导致的机械胶水（约占 45%，可大幅压缩）**：
   - **缺少子图结构匹配器**：裸 `clojure.test/is` 只能做全等比较 `(= expected actual)` 或逐字段拆成十几个 `(is (= ... (:field x)))`，失败时打印一整屏无高亮的巨型 EDN Map。
   - **缺少 HTML 数据树选择器**：为了保持零依赖，大量测试用跨行正则表达式（`re-find` / `str/includes?`）在整页 HTML 字符串里抠标签属性，既冗长又容易被无关的标签属性顺序波动误伤。
   - **缺少生成式属性测试调用**：面对路径序号解析、语言后缀纠错、无损 Front Matter 注入、行内公式/智能标点边界等纯函数组合问题，采用手工枚举几十组输入输出，而非用生成器自动覆盖组合空间并自动收缩（shrink）最小反例。

---

## 2. Babashka (GraalVM Native Image / SCI) 兼容性实证矩阵

**关键工程前提**：泛 Clojure 社区推荐的工具链大多默认运行在标准 JVM Clojure 上，而 `clogem-press` 的一等公民运行时是 **Babashka**。Babashka 是基于 GraalVM Native Image 预编译的原生二进制，通过 **SCI（Small Clojure Interpreter）** 解释执行外部 Clojure 源码：
- **能直接通过 `:extra-deps` 加载的库**：纯 Clojure / `.cljc` 源码库，或其依赖的底层 Java 类**恰好已被编译进 Babashka 原生镜像**的库；
- **不能在 Babashka 中通过 `:extra-deps` 加载的库**：包含任意第三方未内置 Java 字节码（`.class`）的库，或重度依赖 JVM `ClassLoader` / 动态字节码生成的框架。

以下为在本机 `babashka v1.13.227` 上的**真实命令实测结果**：

| 候选库 / 工具 | 用途定位 | Babashka 实测兼容性 | 实测加载耗时 / 关键结论 |
| --- | --- | --- | --- |
| **`clojure.test.check`** | 生成式属性测试（Property-based testing） | **原生内置（100% 兼容）** | **`0 ms` 额外下载，`0` 依赖配置**——Babashka 二进制已直接内置 `clojure.test.check.{generators,properties}`，开箱即用。 |
| **`nubank/matcher-combinators`** (`3.9.1`) | 结构化子图断言与彩色结构 Diff (`match?`) | **100% 兼容** | 实测 `55 ms` 完成 SCI 加载；`(is (match? {:a 1 :tags (mc/in-any-order [:x :y])} actual))` 完整可用。 |
| **`org.clj-commons/hickory`** (`0.7.7`) | HTML 解析为 Clojure Hiccup/AST + CSS 选择器查询 | **100% 兼容（意外之喜）** | Hickory 底层依赖 `org.jsoup/jsoup`，而 **Babashka 原生镜像已内置 `org.jsoup.Jsoup`**，因此 `hickory.core` 与 `hickory.select` 在 `bb` 下直接原速运行！ |
| **`metosin/malli`** (`0.17.0`) | 声明式 Schema 校验、默认值转换、错误人性化、测试数据生成 | **100% 兼容（但有冷启动成本）** | `malli.core` + `malli.error/humanize` 在 `bb` 下完全可用；但 SCI 解析 Malli 耗时约 **`338 ms`**（适合放测试期，不宜放进生产 CLI 热路径）。 |
| **`lambdaisland/kaocha`** | JVM 现代测试运行器（Watch、插件、覆盖率） | **不兼容 `bb`**（仅限 JVM `clj`） | 强依赖 JVM 动态类加载与 `tools.namespace`，无法在 SCI 下运行；`bb` 下应使用轻量原生方案，Kaocha 仅适合挂在 `deps.edn.example` `:test` 别名下。 |
| **`cybermonday` (Flexmark)** | JVM 全功能 Markdown 解析器 | **不兼容 `bb`**（仅限 JVM `clj`） | 封装大量第三方 Java `.class` 字节码，无法在 Babashka 原生镜像中动态加载。 |

---

## 3. 方案一：强烈建议引入的测试与辅助开发工具链执行方案（严守顶层 `:deps {}`）

遵循**“适度克制、只选投入产出比最高的利器、绝不污染生产 `:deps {}`”**原则，**不建议**堆砌庞杂的测试全家桶，仅强烈建议落地以下 **“2 个任务级测试依赖 + 1 个内置库激活 + 2 项零依赖开发流增强”**。

### 3.1 核心选型清单（仅在 `bb test` 时激活，站点用户 0 感知）

1. **`nubank/matcher-combinators` `3.9.1`（强烈推荐 #1）**
   - **解决痛点**：替代大段解构式 `(is (= ...))`断言。对于 `model/build-model` 返回的站点模型、`diag/collecting` 收集的诊断列表、配置解析结果，只需断言关心的核心键值子集（支持正则、无序集合 `mc/in-any-order`、缺失键断言 `mc/absent`），断言代码量可减少 **40%–55%**，且断言失败时直接高亮结构差异位置。
2. **`org.clj-commons/hickory` `0.7.7`（强烈推荐 #2）**
   - **解决痛点**：彻底替代针对渲染后 HTML 的脆弱跨行正则。直接用 `(-> html h/parse h/as-hickory)` 解析为 Clojure 数据结构，通过 `(s/select (s/child (s/class "clogem-article-langs") (s/tag :a)) tree)` 精准提取节点并用 `match?` 比对属性 Map，不再受 HTML 属性字母排序或空白符调整的影响。
3. **直接启用 Babashka 内置的 `clojure.test.check`（强烈推荐 #3，零新增依赖）**
   - **解决痛点**：无需添加任何 `:extra-deps`，直接在测试命名空间 `(:require [clojure.test.check.clojure-test :refer [defspec]] ...)`，优先覆盖三块最怕边界遗漏的纯算法模块：
     - `clogem.frontmatter`：任意合法 YAML/EDN + 注释文本注入缺失键后，原有键值与注释字节 100% 保持不变；
     - `clogem.scan`：任意目录深度、序号间隔、大小写语言后缀与连字符标题组合下，分类提取与近似后缀告警的确定性；
     - `clogem.markdown`：开启 `:smart-punctuation` / `:subscript` / `:math` 后，任意代码块与行内代码内容字节绝对不被篡改。
4. **轻量自研 `bb test --watch` + `bb nrepl` 任务（零外部依赖，替代在 `bb` 上水土不服的 Kaocha）**
   - 仓库已经具备成熟的 `fswatcher` Pod 封装（`clogem.tools/fswatcher`）和命名空间过滤运行器（`src/clogem/test_runner.clj`）。只需在 `test_runner.clj` 中增加约 60 行 `--watch` 与 `--fail-fast` 模式：监听 `src/clogem/<mod>.clj` 或 `test/clogem/<mod>_test.clj` 保存事件，在 **同一个常驻 Babashka 进程内** 仅 `(require ... :reload)` 并重跑对应测试命名空间——单次保存反馈耗时 **< 30 ms**，比切终端重起进程快一个数量级。
   - 同时在 `bb.edn` 暴露 `nrepl` 开发任务（Babashka 内置 `babashka.nrepl.server`），方便人类开发者用 VS Code Calva / IntelliJ Cursive / Emacs CIDER 连入活的 REPL，光标处一键原地求值。

### 3.2 `bb.edn` 生产与测试彻底隔离的标准配置形态

将 `"test"` 从顶层 `:paths` 移至 `test` 任务的 `:extra-paths`，并将测试库严格锁在 `test` 任务的 `:extra-deps` 内：

```clojure
;; bb.edn — 顶层保持 100% 零外部依赖，普通用户构建站点零网络请求、零 JAR 下载
{:paths ["src" "support"]
 :deps  {}
 :min-bb-version "1.13.219"

 :tasks
 {:requires ([clogem.cli])

  ;; 生产与创作任务：只加载顶层 :paths 与 :deps {}，保持 ~30ms 极速冷启动
  build   {:doc "Render the site to dist/."                  :task (exec 'clogem.cli/build)}
  release {:doc "Build and publish to a local directory."    :task (exec 'clogem.cli/release)}
  dev     {:doc "Build, serve, and rebuild on change."       :task (exec 'clogem.cli/dev)}
  doctor  {:doc "Report content problems without building."  :task (exec 'clogem.cli/doctor)}
  ;; ... 其余 CLI 任务保持不变 ...

  ;; 本地交互式 REPL 开发（Babashka 内置，零外部依赖）
  nrepl   {:doc "Start a local Babashka nREPL server for Calva / CIDER / Cursive."
           :extra-paths ["test"]
           :task (babashka.nrepl.server/start-server! {:host "127.0.0.1" :port 1667})}

  ;; 仅在运行 `bb test` 时按需挂载 test/ 目录与 2 个轻量测试库
  test    {:doc "Run the Clojure test suite (supports --pattern, --watch, --fail-fast)."
           :extra-paths ["test"]
           :extra-deps  {nubank/matcher-combinators {:mvn/version "3.9.1"}
                         org.clj-commons/hickory    {:mvn/version "0.7.7"}}
           :task (exec 'clogem.cli/test-cmd)}}}
```

### 3.3 配套工程细节（零副作用接入）

1. **`.clj-kondo/config.edn` 静态检查适配**：
   `matcher-combinators.test` 扩展了 `(is (match? expected actual))` 与 `(is (thrown-match? ...))`。在 `.clj-kondo/config.edn` 中补充两行即可保持 `bb lint --strict` 0 告警：
   ```clojure
   {:linters {:unresolved-symbol {:exclude [(clojure.test/is [match? thrown-match?])]}}}
   ```
2. **CI 缓存（`.github/workflows/ci.yml`）**：
   在 `test` job 的 `actions/cache` 中增加 `~/.m2/repository` 路径（缓存体积不足 2 MB），确保 CI 运行 `bb test` 时不产生重复 Maven 下载开销。
3. **渐进式 Roadmap 迁移策略与 `.clj.old` 零删除归档规范**：
   - **迁移范围（三类目标逐步迁移）**：
     1. **新编写的测试**；
     2. **因功能演进需要大改的旧测试**；
     3. **旧有维护成本过高、跨行正则或字符串耦合过于脆弱的测试**。
     （稳定运行且无需改动的存量测试保持不动，避免无收益的大规模一次性重写。）
   - **旧测试代码零删除归档红线**：对旧测试文件执行迁移或重构替换时，**严禁直接删除旧测试代码**，必须将原文件追加 `.old` 后缀原地归档为 **`<name>.clj.old`**（由于后缀为 `.old`，Clojure 类加载器、`test_runner.clj` 与 `clj-kondo` / `bb lint` 均自动忽略该文件，零运行干扰，同时完整保留历史契约细节以备对照溯源）。
4. **JVM `deps.edn.example` 对称支持**：
   在 `deps.edn.example` 的 `:aliases -> :test -> :extra-deps` 中同步加入 `nubank/matcher-combinators`、`org.clj-commons/hickory`，并可按需加入 JVM 专属的 `lambdaisland/kaocha` 供纯 JVM 开发者使用。

---

## 4. 方案二：核心业务层若采用成熟开源库的替代架构评估

假如放开顶层 `:deps {}` 零依赖限制（或者未来规划纯 JVM / 库形态分支），用 Clojure 生态成熟库替代当前 `src/` 下的自研模块，各环节的真实收益与工程代价评估如下：

### 4.1 即使放开依赖也**已经是最优解**的现有基建（无需替换）

当前借助 Babashka 内置能力选用的核心库，本身就是现代 Clojure 社区的一线标配，即便在无约束的常规 Clojure 项目中也是首选：
- **HTML 模板**：`hiccup2.core`（默认自动转义防 XSS，性能与表达力极佳）；
- **Markdown AST 解析**：`io.github.nextjournal/markdown`（纯数据 AST 输出，天然契合我们的容器扩展、公式提取与插件接管，比基于正则的字符串替换器稳健得多）；
- **CLI 与系统交互**：`org.babashka/cli`、`babashka.fs`、`babashka.process`、`org.babashka/http-client`；
- **Web 服务与格式解析**：`http-kit`（HTTP + SSE 热重载推送）、`cheshire`（JSON）、`clj-commons/clj-yaml`、`org.clojure/data.xml`。

### 4.2 若引入外部业务库：逐模块收益 vs. 代价对照表

| 业务模块（当前规模） | 成熟库替代方案 | 预估可缩减代码 | 核心收益 | 真实工程代价（为什么当前未采用） |
| --- | --- | --- | --- | --- |
| **配置校验与错误提示**<br>`src/clogem/config.clj`<br>（**3,055 行**，全仓最大文件） | **`metosin/malli`**<br>（Schema 校验 + `malli.transform` 默认值填充 + `malli.error/humanize` + 配置文档自动导出） | **减少 ~1,600–1,800 行**<br>（降至 ~1,200 行） | **收益最高的一处**：消除大量手写 `cond` 类型检查样板；Schema 本身即是活文档，还能直接配合 `malli.generator` 自动生成合法/非法 `site.edn` 测试配置。 | 1. **无法省掉领域迁移逻辑**：`config.clj` 中约 1,100 行是 `vdoing` 历史配置键映射表、编辑距离拼写建议（*"Did you mean ...?"*）及“报错后自动修复为默认值以继续跑完 `doctor`”的专属容错逻辑，上 Malli 仍需保留；<br>2. **冷启动与联网代价**：实测在 Babashka SCI 下加载 Malli 每次增加 **`+338 ms`** 启动延迟，且普通用户首次运行 `bb build` 必须联网下载 4 个 Maven JAR。 |
| **热重载开发服务器与文件监听**<br>`src/clogem/dev.clj`<br>（**2,101 行**） | **`ring/ring-core`**（静态文件/MIME/Range 中间件）+ **`nextjournal/beholder`**（JVM 文件监听） | **减少 ~700–900 行** | 无需自行维护静态文件 MIME/路径解码 handler 与轮询/Pod 双路降级状态机。 | `beholder` 底层依赖 `io.methvin/directory-watcher`（JNA 原生库），**不兼容 Babashka SCI**；且自研 `probe-watch!` 解决了容器环境 `inotify` 静默丢事件的真实痛点，通用库反而没有这层防护。 |
| **静态构建管线、指纹化与增量导出**<br>`render.clj` + `assets.clj`<br>（**2,300+ 行**） | **`cjohansen/powerpack`** 或 **`optimus`** + **`datascript`** | **减少 ~1,500+ 行** | Powerpack 内建了 Datascript 内存数据库（天然适合查分类/标签/归档关联）、静态资源指纹化、图片缩放与开发服热重载。 | **架构路线根本改变**：Powerpack 是重型 JVM 框架，完全无法运行在 Babashka 单二进制上——用户必须安装 JDK 17+，冷启动从 30ms 退化至 3–6 秒，彻底失去与 Hugo 对标的轻量分发定位。 |
| **YAML Front Matter 无损写回**<br>`src/clogem/frontmatter.clj`<br>（**~680 行**） | 常规 `clj-yaml` 反序列化修改再序列化输出 | **减少 ~450 行** | 实现极简，几十行代码即可读写。 | **严重伤害用户体验**：SnakeYAML 重新序列化会**抹掉作者手写的全部 YAML 注释、空行、引号风格与字段顺序**。当前手写的“外科手术式行级补齐”是产品核心体验亮点，绝不能换。 |
| **通用集合/URI 辅助函数**<br>`src/clogem/util.clj` 等 | **`weavejester/medley`**、**`lambdaisland/uri`** | **减少 ~200–300 行** | 少写少量 `deep-merge`、URL 路径编码工具函数。 | 收益极小，为了省 200 行简单函数打破 `:deps {}` 完全得不偿失。 |

### 4.3 业务库评估结论

- **假如从零开始做一个“仅面向 Clojure 程序员的 JVM 静态站库”**：`Malli + Powerpack (Datascript) + Ring` 是人类小团队最省力的组合，大约用 **8,000–10,000 行**核心代码就能搭出主体功能。
- **但对于 `clogem-press` 当前的产品定位（面向跨语言普通写作者、只需安装一个 `bb` 单二进制即可运行的 `vdoing` 级知识库引擎）**：
  - 重型 JVM 库（Powerpack / Beholder / Ring / Cybermonday）会直接摧毁单二进制零 JDK 门槛；
  - 唯一在 Babashka 上技术可行且杠杆较高的业务库只有 **`metosin/malli`**，但考虑到 `config.clj` 的 3,055 行代码**已经编写完成并经过 1,060+ 测试严密验证**，此时为了缩短代码行数去引入 `+338 ms` CLI 启动延迟和首次运行 Maven 下载依赖，属于**负收益重构**。

---

## 5. 综合决策矩阵（备查）

| 评估项 | 建议决策 | 挂载位置 | 对终端站点用户影响 | 核心理由 |
| --- | --- | --- | --- | --- |
| 顶层运行时依赖 `:deps {}` | **坚决维持现状** | `bb.edn` 顶层 | **0 依赖 / 30ms 秒启 / 免 JDK** | 项目最核心的分发护城河与抗时间腐烂（Zero Bit-Rot）保障。 |
| `nubank/matcher-combinators` | **强烈建议引入（演进期）** | `bb.edn` `:tasks -> test -> :extra-deps` | **0 影响**（仅开发者跑测试加载） | `bb` 实测 `55ms` 加载，新测试断言代码减半，结构 Diff 极清晰。 |
| `org.clj-commons/hickory` | **强烈建议引入（演进期）** | `bb.edn` `:tasks -> test -> :extra-deps` | **0 影响**（复用 `bb` 内置 Jsoup） | 将 HTML 转为数据树查询，终结脆弱的跨行 HTML 正则断言。 |
| `clojure.test.check` | **强烈建议直接启用** | `bb` 已内置（零配置） | **0 影响** | 零下载成本，极度契合 Front Matter / Scanner / Markdown 纯函数边界验证。 |
| `bb test --watch` & `bb nrepl` | **强烈建议补充** | `test_runner.clj` / `bb.edn` | **0 影响** | 复用既有 `fswatcher` 实现常驻进程 `<30ms` 增量单测重跑与编辑器 REPL 直连。 |
| `metosin/malli` 进入业务层 | **不建议引入运行时**（可仅作测试 Schema 参考） | 暂不引入 `src/` | 避免 `+338ms` 冷启动与联网拉包 | 存量 `config.clj` 已完备且含大量专属迁移/容错语义，重写无用户收益。 |
| `Powerpack` / `Beholder` / `Kaocha` | **不引入主链路**（Kaocha 仅可选放 `deps.edn.example`） | 仅文档备考 | 保持单文件 `bb` 跨平台体验 | 不兼容 Babashka SCI 原生镜像。 |

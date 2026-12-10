---
home: true
title: clogem-press
heroText: clogem-press
tagline: "单二进制、零工具链负担的多语言知识库、博客与文档静态站点生成器。"
actionText: 快速开始 →
actionLink: /pages/guide-start/
postList: none
hideRightBar: true
features:
  - title: "单二进制，零工具链负担"
    details: "仅需一个预编译 bb 可执行文件与 clogem-starter.zip——无需 Node.js、npm、Java/JDK、Maven JAR 或 JAVA_HOME 环境变量，彻底告别依赖腐化。"
    link: /pages/guide-start/
  - title: "写作与 10 语种永久链接身份"
    details: "编号目录自动生成侧边栏、无损补全 Front Matter、丰富容器与卡片语法，以及全站界面与单篇正文解耦的 10 语种共享永久链接体系。"
    link: /pages/guide-writing/
  - title: "本地或零安装云端一键发布"
    details: "通过 bb release 原子发布到本地静态目录，或直接推送至 GitHub Actions 实现本地零软件安装的云端自动构建与部署。"
    link: /pages/guide-deploy/
  - title: "7 套视觉主题、公式与插件"
    details: "内置 7 款 WCAG-AA 视觉预设与 4 种色彩模式，按需启用自托管 KaTeX 公式、Mermaid/TikZ 图表、代码标签页与图片灯箱。"
    link: /pages/7a3e50/
---

## 为什么选择 clogem-press？

**clogem-press** 专为普通写作者、科研人员与工程师打造，**彻底消除运行时工具链膨胀**。你只需安装一个独立的预编译原生可执行文件（[Babashka](https://babashka.org/) `bb`）并解压 GitHub Releases 中的 `clogem-starter.zip`（甚至可以通过 GitHub Actions 纯云端自动发布，**本地零软件安装**）。**无需 Node.js、无需 `npm` / `node_modules` 依赖树、无需安装 Java / JDK、无需下载 Maven / JAR 包，也无需配置 `JAVA_HOME` 等任何环境变量**——无论是今天首次搭建，还是数年后重新构建同一个仓库，都不会遭遇版本兼容冲突或依赖腐化（dependency rot）。

站点结构直接由文件系统自然长成：带编号的文件夹与 Markdown 文件自动构建可折叠侧边栏与专题目录卡片页（Catalogue），无损 Front Matter 自动补全为每篇文章生成 `git mv` 安全的稳定永久链接，并与 `_posts/` 博客流及分类／标签／归档索引无缝协同。Pagefind WASM 全文搜索、Chroma 双色代码高亮、自托管 KaTeX 数学公式、`fswatcher` 以及官方 Mermaid / TikZ 图表等独立预编译工具包均在首次运行时按需自动下载、SHA-256 校验并缓存至用户缓存目录，全程零手动配置。

原生**多语言发布体系**内置 **10 种界面语言**（`en`、`zh-Hant`、`zh-Hans`、`fr`、`de`、`es`、`pt`、`it`、`ms`、`ta`），支持全站界面语言与当前文章阅读语言独立切换，并围绕一条简洁铁律构建：*文章的唯一身份是其永久链接（permalink），同一文章的所有语言译本共享该链接。*

## 四种站点形态

无需分叉主题，同一引擎直接根据 `content/` 目录结构、`index.md` Front Matter 与 `site.edn` 开关自然呈现四种站点形态：

| 站点形态 | 在线参考示例 | 定位与内容组织方式 |
| --- | --- | --- |
| **1. 知识库兼博客**（Knowledge Base + Blog） | [`EchoJustus.github.io`](https://echojustus.github.io/) | 融合完整博客特性（`_posts/` 文章流、分类／标签／归档索引、右侧栏 **Blogger** 博主名片与社交／联系方式模块）与结构化知识库组织（编号目录树可折叠侧边栏、`Catalogue` 专题概览卡片页及多级顶部 `Navbar` 下拉菜单）。 |
| **2. 知识库**（Knowledge Base / `KB-only`） | [`EchoJustus.github.io/kb-builder`](https://echojustus.github.io/kb-builder/) | 专注于结构化技术笔记、工程沉淀与严谨层级组织（编号目录树、`Catalogue` 卡片网格、面包屑路径、右侧目录 TOC 与上下文翻页），省略或关闭 `_posts/` 博客流与博主社交名片等博客挂件（`postList: simple` 或 `none`，省略 `:blogger` 或设 `hideRightBar: true`）。 |
| **3. 博客**（Blog / `Blog-only`） | — | **管理成本极低**：相比**知识库兼博客**省略了编号知识库目录与 `Catalogue` 目录页——无需手动维护编号目录树或编排侧边栏层级，只需将 Markdown 文章直接放入单一目录（`content/_posts/`），即可完整保留分类、标签、归档、置顶文章、摘要卡片与 **Blogger** 博主名片。 |
| **4. 文档站**（Documentation Site / `Docs site`） | [`clogem-press`](https://cloyez.github.io/clogem-press/) | 面向开源项目与软件产品文档：关闭博客分类／标签／归档索引（`:content {:category false :tag false :archive false}`）及首页文章列表与右侧栏（`postList: none`、`hideRightBar: true`），以清爽的 Hero 行动按钮 + `features` 特性卡片搭配顶部 `Navbar` 分区导航、指南／参考侧边栏、TOC 与 Pagefind 全文搜索。 |

如果你在本地同一父目录下维护多个 `clogem-press` 站点，一条命令 `bb showcase --dir <parent-dir> --open`（或配置 `CLOGEM_SHOWCASE_DIR=<parent-dir>` 后运行 `bb showcase -o`，详见[命令行参考](/pages/ref-cli/)）即可在连续端口（`http://127.0.0.1:4001/`、`4002`……）并发启动并自动在默认浏览器中打开全部站点。

## 三十秒体验

```bash
# 1. 从 GitHub Releases 下载并解压 clogem-starter.zip
curl -fsSLO https://github.com/Cloyez/clogem-press/releases/latest/download/clogem-starter.zip
unzip clogem-starter.zip && mv clogem-starter my-site

# 2. 初始化站点并启动实时热重载预览（无需输入 --config 参数）
cd my-site
bb init
bb dev
```

在浏览器中打开 `http://localhost:1888/` 即可预览并享受保存自动热重载！进阶用户也依然可以直接基于 `Cloyez/clogem-press` 源码检出目录通过 `bb --config` 运行——详见[快速开始指南](/pages/guide-start/)、[指南目录](/pages/guide-catalogue/)或[配置参考](/pages/ref-config/)。

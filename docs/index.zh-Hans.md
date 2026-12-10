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
    details: "编号目录自动生成侧边栏、无损补全 Front Matter、vdoing 容器语法，以及全站界面与单篇正文解耦的 10 语种共享永久链接体系。"
    link: /pages/guide-writing/
  - title: "本地或零安装云端一键发布"
    details: "通过 bb release 原子发布到本地静态目录，或直接推送至 GitHub Actions 实现本地零软件安装的云端自动构建与部署。"
    link: /pages/guide-deploy/
  - title: "从 vdoing 无缝迁移"
    details: "一键导入现有 VuePress-vdoing 站点，完整保留原有 6 位与 16 位永久链接、Front Matter 及 giscus 严格模式评论讨论串。"
    link: /pages/guide-migrate/
---

## 为什么选择 clogem-press？

**clogem-press** 专为普通写作者、科研人员与工程师打造，**彻底消除运行时工具链膨胀**。你只需安装一个独立的预编译原生可执行文件（[Babashka](https://babashka.org/) `bb`）并解压 GitHub Releases 中的 `clogem-starter.zip`（甚至可以通过 GitHub Actions 纯云端自动发布，**本地零软件安装**）。**无需 Node.js、无需 `npm` / `node_modules` 依赖树、无需安装 Java / JDK、无需下载 Maven / JAR 包，也无需配置 `JAVA_HOME` 等任何环境变量**——无论是今天首次搭建，还是数年后重新构建同一个仓库，都不会遭遇版本兼容冲突或依赖腐化（dependency rot）。

在写作体验上，clogem-press 完整继承了 [vuepress-theme-vdoing](https://github.com/xugaoyi/vuepress-theme-vdoing) 的核心内容约定——编号目录驱动的可折叠侧边栏、带稳定永久链接的 Front Matter 无损自动补全、目录页（Catalogue）以及分类／标签／归档索引；同时在首次运行时按需自动下载、SHA-256 校验并缓存 Pagefind WASM 全文搜索、Chroma 双色代码高亮、自托管 KaTeX 数学公式、`fswatcher` 以及官方 Mermaid / TikZ 图表等独立预编译工具包，全程无需手动配置。

在此基础上，clogem-press 内置 **10 种界面语言**（`en`、`zh-Hant`、`zh-Hans`、`fr`、`de`、`es`、`pt`、`it`、`ms`、`ta`）与**全站界面／单篇正文解耦切换**，围绕一条简洁铁律构建：*文章的唯一身份是其永久链接（permalink），同一文章的所有语言译本共享该链接。*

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

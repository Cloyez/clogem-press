---
home: true
title: clogem-press
heroText: clogem-press
tagline: 面向多语言 VuePress-vdoing 博客与知识库的 Babashka 静态站点生成器。
actionText: 快速开始 →
actionLink: /pages/guide-start/
postList: none
hideRightBar: true
features:
  - title: 快速开始
    details: 安装 Babashka，分离生成器与内容仓库，几分钟内启动支持热重载的本地开发服务器。
    link: /pages/guide-start/
  - title: 写作与多语言
    details: 使用编号目录自动生成侧边栏、无损自动补全 Front Matter、vdoing 容器语法以及基于固定永久链接的多语言变体。
    link: /pages/guide-writing/
  - title: 发布与本地部署
    details: 通过 bb release 一键发布到本地静态服务器目录，或借助固定版本的 GitHub Actions 工作流部署至 GitHub Pages。
    link: /pages/guide-deploy/
  - title: 从 vdoing 迁移
    details: 一键导入现有 VuePress-vdoing 站点，完整保留原有 16 位永久链接、Front Matter 及 giscus 严格模式评论映射。
    link: /pages/guide-migrate/
---

## 为什么选择 clogem-press？

**clogem-press** 完整继承了 [vuepress-theme-vdoing](https://github.com/xugaoyi/vuepress-theme-vdoing) 的核心内容约定——编号目录驱动的结构化侧边栏、带随机永久链接的 Front Matter 自动补全、目录页（Catalogue）以及分类、标签与归档索引——全部运行在零外部依赖的 [Babashka](https://babashka.org/) 之上。

在此基础上，clogem-press 围绕一条简洁规则构建了原生**多语言支持**：*文章的唯一身份是其永久链接（permalink），同一文章的所有语言版本共享该链接。*

## 三十秒体验

```bash
# 1. 克隆一次生成器仓库
git clone https://github.com/EchoJustus/clogem-press

# 2. 在你的内容仓库目录中运行
cd my-site
bb --config ../clogem-press/bb.edn dev
```

在浏览器中打开 `http://localhost:1888/` 即可预览并享受保存自动重载，也可以直接阅读[快速开始指南](/pages/guide-start/)或查看[配置参考](/pages/ref-config/)。

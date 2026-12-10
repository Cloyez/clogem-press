---
home: true
title: clogem-press
heroText: clogem-press
tagline: "Single-binary, zero-toolchain static site generator for multilingual knowledge bases, blogs, and documentation sites."
actionText: Get Started →
actionLink: /pages/guide-start/
postList: none
hideRightBar: true
features:
  - title: "Single-Binary, Zero Toolchain"
    details: "Download one prebuilt bb binary and clogem-starter.zip — no Node.js, npm, Java/JDK, Maven JARs, or JAVA_HOME setup, today or years later."
    link: /pages/guide-start/
  - title: "Writing & 10-Language Identity"
    details: "Author with numbered directories, surgical front-matter auto-fill, vdoing containers, and decoupled 10-language permalink identity groups."
    link: /pages/guide-writing/
  - title: "Local or Zero-Install Cloud Publish"
    details: "Publish atomically to any local folder with bb release, or push to GitHub Actions for zero-install cloud builds with auto-cached tools."
    link: /pages/guide-deploy/
  - title: "Migration from vdoing"
    details: "Import an existing VuePress-vdoing repository while keeping legacy 6- and 16-char permalinks, front matter, and giscus threads intact."
    link: /pages/guide-migrate/
---

## Why clogem-press?

**clogem-press** is built for ordinary writers, researchers, and engineers who want structured publishing with **zero runtime toolchain bloat**. Install one standalone prebuilt native executable ([Babashka](https://babashka.org/) `bb`) and unpack `clogem-starter.zip` from GitHub Releases — or publish purely in the cloud via GitHub Actions with **zero** local software installed. There is **no Node.js, no `npm` / `node_modules` dependency trees, no Java / JDK installation, no Maven / JAR package downloads, and no `JAVA_HOME` or environment-variable configuration**, eliminating version-compatibility headaches and dependency rot whether you set up today or rebuild the same repository years later.

Under the hood, clogem-press preserves the file-driven authoring conventions of [vuepress-theme-vdoing](https://github.com/xugaoyi/vuepress-theme-vdoing) — numbered directories that generate a collapsible sidebar, surgical front-matter auto-fill with stable permalinks, catalogue grids, and category/tag/archive indexes — while automatically fetching, SHA-256-verifying, and caching standalone prebuilt bundles for Pagefind WASM search, Chroma syntax highlighting, self-hosted KaTeX math, `fswatcher`, and official Mermaid/TikZ diagrams on first run.

On top of vdoing's workflow, clogem-press ships **10 built-in UI locales** (`en`, `zh-Hant`, `zh-Hans`, `fr`, `de`, `es`, `pt`, `it`, `ms`, `ta`) with decoupled Site UI and Article content language switching built around one rule: *an article's identity is its permalink, and every language variant shares it.*

## Quick start

```bash
# 1. Download & unpack clogem-starter.zip from GitHub Releases
curl -fsSLO https://github.com/Cloyez/clogem-press/releases/latest/download/clogem-starter.zip
unzip clogem-starter.zip && mv clogem-starter my-site

# 2. Initialize & launch the live-reloading preview server (no --config flags needed)
cd my-site
bb init
bb dev
```

Open `http://localhost:1888/` for live reload! Power users can also run directly against a `Cloyez/clogem-press` checkout via `bb --config` — explore the [Getting Started guide](/pages/guide-start/), [Guide](/pages/guide-catalogue/), and [Reference](/pages/ref-catalogue/).

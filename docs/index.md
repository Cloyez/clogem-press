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
    details: "Author with numbered directories, surgical front-matter auto-fill, rich callout containers, and decoupled 10-language permalink identity groups."
    link: /pages/guide-writing/
  - title: "Local or Zero-Install Cloud Publish"
    details: "Publish atomically to any local folder with bb release, or push to GitHub Actions for zero-install cloud builds with auto-cached tools."
    link: /pages/guide-deploy/
  - title: "7 Visual Themes, Math & Plugins"
    details: "Switch across 7 WCAG-AA theme presets and 4 colour modes, or enable self-hosted KaTeX math, Mermaid/TikZ diagrams, tabs, and zoom."
    link: /pages/7a3e50/
---

## Why clogem-press?

**clogem-press** is built for ordinary writers, researchers, and engineers who want structured publishing with **zero runtime toolchain bloat**. Install one standalone prebuilt native executable ([Babashka](https://babashka.org/) `bb`) and unpack `clogem-starter.zip` from GitHub Releases — or publish purely in the cloud via GitHub Actions with **zero** local software installed. There is **no Node.js, no `npm` / `node_modules` dependency trees, no Java / JDK installation, no Maven / JAR package downloads, and no `JAVA_HOME` or environment-variable configuration**, eliminating version-compatibility headaches and dependency rot whether you set up today or rebuild the same repository years later.

Your site structure comes directly from your filesystem: numbered folders and Markdown files automatically generate collapsible sidebars and directory catalogue grids, while surgical front-matter auto-fill assigns `git mv`-safe permalinks alongside `_posts/` streams and category/tag/archive indexes. Optional standalone tools — Pagefind WASM full-text search, Chroma dual-palette syntax highlighting, self-hosted KaTeX math, `fswatcher`, and official Mermaid/TikZ diagrams — are automatically fetched, SHA-256-verified, and cached in your user cache directory on first run.

First-class **multilingual publishing** ships **10 built-in UI locales** (`en`, `zh-Hant`, `zh-Hans`, `fr`, `de`, `es`, `pt`, `it`, `ms`, `ta`) with independent Site UI and Article content language switching built around one rule: *an article's identity is its permalink, and every language variant shares it.*

## Four site morphologies

One engine adapts naturally to four distinct publishing layouts from your `content/` structure, `index.md` front matter, and `site.edn` toggles:

| Morphology | Live Example | Positioning & Structure |
| --- | --- | --- |
| **1. Knowledge Base + Blog** | [`EchoJustus.github.io`](https://echojustus.github.io/) | Combines blog features (`_posts/` stream, categories, tags, archives, and right-rail **Blogger** profile & contact/social card) with structured KB organization (numbered directory-tree collapsible sidebars, `Catalogue` overview pages, and multi-level top `Navbar` dropdown menus). |
| **2. Knowledge Base** (`KB-only`) | [`EchoJustus.github.io/kb-builder`](https://echojustus.github.io/kb-builder/) | Dedicated to structured technical notes, engineering sharing, and strong hierarchy (numbered directory trees, `Catalogue` card grids, breadcrumbs, right-rail TOC, and prev/next traversal), omitting `_posts/` feeds and blog-centric social/blogger widgets (`postList: simple` or `none`, blogger card omitted or `hideRightBar: true`). |
| **3. Blog** (`Blog-only`) | — | **Minimal management overhead**: omits numbered KB folders and `Catalogue` pages relative to **Knowledge Base + Blog** — never maintain numbered directory trees or curate sidebar hierarchies; drop Markdown articles straight into `content/_posts/` while keeping categories, tags, archives, sticky posts, excerpts, and the **Blogger** profile card. |
| **4. Documentation Site** (`Docs site`) | [`clogem-press`](https://cloyez.github.io/clogem-press/) | Product/library documentation layout: disables blog taxonomy indexes (`:content {:category false :tag false :archive false}`) and homepage post stream / right rail (`postList: none`, `hideRightBar: true`), pairing a clean Hero CTA + `features` cards with top `Navbar` section links, structured sidebars, TOC, and Pagefind search. |

Maintaining multiple `clogem-press` sites under one local parent directory? Run `bb showcase --dir <parent-dir> --open` (or set `CLOGEM_SHOWCASE_DIR=<parent-dir>` and run `bb showcase -o`; see [CLI Reference](/pages/ref-cli/)) to build, serve on sequential local ports (`http://127.0.0.1:4001/`, `4002`, …), and open all sites in your browser at once.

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

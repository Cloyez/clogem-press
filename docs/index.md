---
home: true
title: clogem-press
heroText: clogem-press
tagline: A Babashka static site generator built for multilingual VuePress-vdoing blogs and knowledge bases.
actionText: Get Started →
actionLink: /pages/guide-start/
postList: none
hideRightBar: true
features:
  - title: Getting Started
    details: Install Babashka, separate your content repo from the generator, and launch a live-reloading local dev server in minutes.
    link: /pages/guide-start/
  - title: Writing & i18n
    details: Author with numbered directories, surgical front-matter auto-fill, vdoing containers, and five-language identity groups.
    link: /pages/guide-writing/
  - title: CLI & Local Release
    details: Publish cleanly to any local static server with bb release, or automate GitHub Pages deployments with pinned generator refs.
    link: /pages/guide-deploy/
  - title: Migration from vdoing
    details: Import an existing VuePress-vdoing repository while keeping legacy 16-char permalinks, front matter, and giscus threads intact.
    link: /pages/guide-migrate/
---

## Why clogem-press?

**clogem-press** preserves the content conventions of [vuepress-theme-vdoing](https://github.com/xugaoyi/vuepress-theme-vdoing) — numbered directories that generate a structured sidebar, automatic front matter with stable random permalinks, catalogue pages, and category/tag/archive indexes — on a zero-dependency [Babashka](https://babashka.org/) stack.

On top of vdoing's workflow, clogem-press adds first-class **multilingual publishing** around one rule: *an article's identity is its permalink, and every language variant shares it.*

## Quick start

```bash
# 1. Clone the generator once
git clone https://github.com/EchoJustus/clogem-press

# 2. Run from your content repository
cd my-site
bb --config ../clogem-press/bb.edn dev
```

Open `http://localhost:1888/` for live reload, or explore the [Guide](/pages/guide-catalogue/) and [Reference](/pages/ref-catalogue/).

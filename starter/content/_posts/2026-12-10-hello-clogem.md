---
title: Hello from Clogem Press
date: "2026-12-10 14:30:00"
permalink: /pages/b10c01/
categories:
  - Notes
tags:
  - Blog
  - Babashka
---

# Hello from Clogem Press

Not every piece of writing belongs in a numbered chapter tree. Quick engineering jottings, release notes, reading logs, and essays live naturally in `content/_posts/` — right where this post sits!

<!-- more -->

## How `_posts/` Works

- **No sidebar clutter**: Files inside `content/_posts/` appear in the homepage post stream, [Categories](/categories/), [Tags](/tags/), [Archives](/archives/), and `/feed.xml`, without adding items to your structured knowledge-base sidebar.
- **Excerpt control with `<!-- more -->`**: Everything above `<!-- more -->` renders as the rich preview card on the homepage (`postList: detailed`), while the full post opens at its stable `/pages/b10c01/` permalink.
- **One-command scaffolding**: Run `bb new --post "My Next Essay"` whenever inspiration strikes.

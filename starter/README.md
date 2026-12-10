# My Clogem Site

A batteries-included multilingual knowledge base and blog starter powered by [Babashka](https://babashka.org/) and [`clogem-press`](https://github.com/Cloyez/clogem-press).

## Quick Start

1. **Install [Babashka](https://github.com/babashka/babashka#installation)** (`bb >= 1.13.219`).
2. **Initialize your site** (auto-downloads `clogem-press` to your user cache and updates `site.edn`):
   ```bash
   bb init
   ```
3. **Start the live-reloading preview server**:
   ```bash
   bb dev
   ```
   Open `http://localhost:1888/` in your browser.

## Common Commands

| Command | Description |
| --- | --- |
| `bb dev` | Build, serve at `http://localhost:1888/`, and live-reload on change |
| `bb new --dir 01.Guide "My First Note"` | Scaffold a numbered knowledge-base article |
| `bb new --post "Release Notes"` | Scaffold a dated blog post under `content/_posts/` |
| `bb new --variant-of content/01.Guide/10.welcome.md --lang fr` | Add a language variant sharing the same permalink |
| `bb doctor` | Validate `site.edn`, `langs.edn`, front matter, and internal links |
| `bb fm-fix` | Mint missing permalinks, dates, and categories in source files |
| `bb build` | Render production static HTML + Pagefind search indexes to `dist/` |
| `bb release --to ./published-site` | Build and publish cleanly to any local folder or static server |

## Project Layout

- `site.edn` — Site title, URL, theme presets (`:presets :all`), navigation, math, search, and plugins.
- `langs.edn` — Active site locales and fallback order (edit to `[:en :zh-Hant :zh-Hans]` or `[:en]` to subset).
- `content/` — Numbered knowledge-base folders (`01.Guide/`, `02.Showcase/`), `00.Catalogue/`, and `_posts/`.
- `assets/` — Static images and media served under `/assets/...`.
- `.github/workflows/publish.yml` — Zero-secret GitHub Pages deployment via GitHub Actions.

## Deploy to GitHub Pages

1. On GitHub, open **Settings → Pages → Build and deployment** and set **Source** to **GitHub Actions**.
2. Commit and push to `main`:
   ```bash
   git add .
   git commit -m "Initial site"
   git push -u origin main
   ```

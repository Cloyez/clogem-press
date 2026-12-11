# My Clogem Site

A batteries-included multilingual knowledge base and blog starter powered by [Babashka](https://babashka.org/) and [`clogem-press`](https://github.com/Cloyez/clogem-press).

> **Single-binary, zero-toolchain experience:** **No Node.js, no `npm` / `node_modules`, no Java / JDK, no Maven / JAR packages, and no `JAVA_HOME` or environment-variable setup** is ever required — today or years from now. One standalone prebuilt `bb` executable + `bb init` / `bb dev` runs the entire authoring, Pagefind search, Chroma highlighting, KaTeX math, Mermaid/TikZ diagram, and publishing pipeline (or push directly to GitHub to publish in the cloud via GitHub Actions with **zero** local software installed).

## Quick Start

1. **Install [Babashka](https://github.com/babashka/babashka#installation)** (`bb >= 1.13.219` — a single standalone prebuilt executable; optional tools for search, syntax highlighting, math, file watching, and diagrams are SHA-256-verified and cached automatically on first run).
2. **Initialize your site** (auto-downloads `clogem-press` to your user cache and updates `site.edn`):
   ```bash
   bb init          # default nested layout (Markdown under content/)
   # or: bb init --flat   # flattened layout (:content {:dir "."} — index.md, 01.Guide/, _posts/ beside site.edn)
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
- `content/` — Numbered knowledge-base folders (`01.Guide/`, `02.Showcase/`), `00.Catalogue/`, `_posts/`, and `@pages/` (or placed directly beside `site.edn` when initialized with `bb init --flat` / `:content {:dir "."}`, which automatically ignores `README.md`, `assets/`, `public/`, `themes/`, `overrides/`, and `dist/`).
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

*(Using `bb init --flat` at the repository root requires **zero changes** to `bb dev`, `bb release`, or `.github/workflows/publish.yml`. If this starter lives inside a code repository's `docs/` subfolder instead, pass `--site-dir docs` in CI / local commands and keep GitHub Pages **Source** set to **GitHub Actions** or **`gh-pages` `/ (root)`** — never `main` `/docs`, which holds raw Markdown.)*

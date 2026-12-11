# clogem-press

**A zero-dependency, Babashka-powered static site generator for structured knowledge bases,
blogs, and documentation sites.**

`clogem-press` turns a plain folder of Markdown files into a fast, self-contained knowledge base,
blog, or documentation site — with numbered directories that automatically build collapsible
sidebars, surgical front-matter auto-fill with URL-stable permalinks, decoupled 10-language
article identity, category/tag/archive indexes, and directory catalogue grids — on a pure
Clojure/Babashka stack with **zero external Maven/Clojars dependencies** (`:deps {}`).
Markdown AST parsing, YAML/EDN front matter, Hiccup templating, live-reload HTTP serving,
JSON, and Atom/sitemap XML all run directly on Babashka built-ins.

### Highlights

- **Single-binary, zero-toolchain experience** — Download one prebuilt `bb` (Babashka) executable and `clogem-starter.zip` from GitHub Releases and run immediately. **No Node.js, no `npm` / `node_modules`, no Java / JDK, no Maven / JAR downloads, and no `JAVA_HOME` / environment-variable wrangling or dependency version-rot headaches** — today or years from now.
- **4 emergent site morphologies** — Knowledge Base + Blog (`kb-blog`), Knowledge Base
  (`kb-only`), Blog (`blog-only`), and Documentation Site (`docs-site`) emerge naturally from
  directory layout, `index.md` front matter, and `site.edn`, with no separate theme fork.
- **10 built-in UI languages & decoupled switching** — Ships complete UI locales for `en`,
  `zh-Hant`, `zh-Hans`, `fr`, `de`, `es`, `pt`, `it`, `ms`, and `ta`. Pick your active subset
  and exact dropdown order in `langs.edn`, and switch **Site UI language** independently of
  **Article content language** (`.clogem-article-langs`).
- **Permalink-first article identity** — Every article's identity is its permalink
  (`/pages/a1b2c3/`), tracked in `permalinks.edn` with tombstone redirects. Moving or renaming
  files never breaks URLs, and all translations of an article share one sidebar slot, one index
  row, reciprocal `hreflang` links, and one shared **giscus** discussion thread.
- **External static page & online CV integration** — Mount pre-built third-party web bundles or
  single-file HTML CVs via `:static-pages` under a configurable subpath (`cv/`, `cv~/`) or root hash
  route (`#/`), complete with automatic root-relative asset rewriting and navbar/blogger jump links.
- **Offline-cached search, syntax highlighting & self-hosted KaTeX math** — SHA-256-verified
  standalone bundles for **Pagefind** (per-language WASM full-text indexes with CJK segmentation
  and optional cross-language search), **Chroma** (build-time dual-palette syntax highlighting with
  CSS-counter line numbers, optional `:wrap-lines`, and `:default-lang`), and **KaTeX** (`:markdown :math`,
  zero-CDN, shipping **0 bytes** on non-math pages) are fetched once and cached outside your site.
- **Rich Markdown typography & data-driven `Plugin API v1`** — Built-in `:markdown` toggles for
  GitHub alerts (`> [!NOTE]`…`[!CAUTION]`), `H~2~O` / `X^2^` / `==mark==`, smart punctuation, and
  `2em` prose indentation, plus a zero-bloat Babashka plugin runtime (`:ns` via Git/`:deps/root` or
  zero-deps local `:path`) with official `tabs`, `diagrams` (self-hosted Mermaid v11), and `zoom` plugins.
- **7 visual theme presets, custom themes & one-command publishing** — 7 built-in presets
  (`:default`, `:porcelain`, `:bento`, `:washi`, `:gazette`, `:atelier`, `:monograph`) across
  4 WCAG-AA colour modes (`auto`, `light`, `dark`, `read`), zero-storage `?theme=<id>` live
  switching, first-class `:custom-themes`, and safe atomic publishing (`bb release`).

---

## Quick Start

Built for writers, researchers, and engineers who want structured publishing without runtime
toolchain bloat: install one standalone prebuilt [`bb` (Babashka)](https://babashka.org/) binary
and unpack **`clogem-starter.zip`** from GitHub Releases (or publish purely in the cloud via GitHub
Actions with **zero** local software installed).

- **Zero runtime dependencies:** **No Node.js, no `npm` / `node_modules` dependency trees, no
  Java / JDK installation, no Maven / JAR downloads, and no `JAVA_HOME` or environment-variable
  configuration** — eliminating version-compatibility and dependency-rot issues whether setting up
  today or rebuilding the same repository years later.
- **Zero manual tool setup:** Optional standalone tools (Pagefind WASM search, Chroma syntax
  highlighting, self-hosted KaTeX math, `fswatcher`, and official Mermaid / TikZ diagram bundles)
  are automatically downloaded as prebuilt single-purpose archives, SHA-256-verified, and cached in
  your user cache directory on first run.

### 1. Install Babashka & Unpack `clogem-starter`

1. **Install [Babashka](https://babashka.org/) (`bb` 1.13.219+)** (one command, no JDK/Node.js needed; [Git](https://git-scm.com/) is optional for commit dates & GitHub publishing):

   ```bash
   # macOS / Linux (Homebrew or official installer)
   brew install borkdude/brew/babashka
   # or: bash < <(curl -s https://raw.githubusercontent.com/babashka/babashka/master/install)

   # Windows (winget or Scoop)
   winget install babashka
   # or: scoop install babashka
   ```

2. **Download [`clogem-starter.zip`](https://github.com/Cloyez/clogem-press/releases/latest/download/clogem-starter.zip)** from the [latest GitHub Release](https://github.com/Cloyez/clogem-press/releases/latest) and unzip its contents into your new site folder (for example, `my-blog/`):

   ```bash
   curl -fsSLO https://github.com/Cloyez/clogem-press/releases/latest/download/clogem-starter.zip
   unzip clogem-starter.zip && mv clogem-starter my-blog
   ```

   **What ships inside `clogem-starter`:**
   - Ready-to-edit **Quick Usage** & **Features** guides (English) so you can learn by editing live examples.
   - A multilingual **Welcome** article (`en` / `zh-Hant` / `zh-Hans`) demonstrating shared permalink identity and decoupled UI/article language switching.
   - An **Advanced Scientific Showcase** (*1D KDE Benchmark across R, Python & Clojure* in `en` / `zh-Hant` / `zh-Hans`) with self-hosted **KaTeX** math, **TikZ** figures, tabbed code fences, and click-to-zoom lightboxes.

### 2. Initialize & Preview Locally (`bb init` → `bb dev`)

Enter your site folder and run `bb init` (or `bb init --flat` if you prefer keeping Markdown files directly beside `site.edn` without a `content/` subfolder):

```bash
cd my-blog
bb init          # default nested layout (content/index.md, content/01.Guide/..., content/_posts/...)
# or: bb init --flat   # flattened layout (:content {:dir "."} — index.md, 01.Guide/, _posts/ beside site.edn)
```

- **Automatic engine setup:** Downloads and caches the release-pinned `clogem-press` engine automatically (into `~/.cache/clogem-press/engine/` by default, or into any custom folder via `bb init --engine-dir <path>`).
- **Site, layout & Git setup:** Configures your site title and URL in `site.edn` (and with `--flat`, moves `content/*` beside `site.edn`, updates `permalinks.edn`, and sets `:content {:dir "."}`), initializes a local `git` repository (`main`), and optionally binds your remote GitHub repository (`--remote <git-url>`; pass `--yes` for non-interactive setup or `bb init --help` for all options).

Once initialized, run every authoring command directly inside `my-blog/` — **zero `--config` flags required**:

```bash
bb dev                                  # live-reload preview at http://127.0.0.1:1888/
bb new --dir 01.Guide "My First Note"   # scaffold a numbered knowledge-base article
bb new --post "Hello World"             # scaffold a dated blog post in content/_posts/
bb doctor                               # check config, links, and front matter
```

### 3. Publish Locally (`bb release`) or Online via GitHub Actions

#### Option A — Publish Locally to Any Directory (`bb release`)

Export a clean, production-ready static build to any folder on your machine:

```bash
bb release --to ../my-published-site
```

`bb release` builds in an isolated staging area, verifies safety guards (never wiping `.git` or source folders), strips internal build markers, and atomically writes pure static HTML/CSS/JS — ready to serve via Nginx / Caddy / VPS web roots, sync into cloud-storage folders, or drag-and-drop onto static hosts (Cloudflare Pages, Netlify, Surge).

#### Option B — Publish Online with GitHub Actions (Zero Local Build Required)

1. Create an **empty repository** on GitHub (use `<username>.github.io` for a root user site, or any repo name such as `my-notes` for a project site at `https://<username>.github.io/my-notes/`).
2. In your GitHub repository, open **Settings → Pages → Build and deployment** and set **Source** to **GitHub Actions**.
3. Commit and push your folder (if you did not pass `--remote` during `bb init`, add `git remote add origin https://github.com/<username>/<repo>.git` first):

   ```bash
   git add . && git commit -m "Initial site" && git push -u origin main
   ```

That's it! On every push to `main`, the bundled `.github/workflows/publish.yml` automatically normalizes missing front matter and permalinks, builds Pagefind search, Chroma syntax highlighting, KaTeX math, and diagrams, and deploys your site to GitHub Pages.

> **Deploying flattened sites (`:content {:dir "."}`):**
> - **Flat at the repository root (`bb init --flat`):** **Zero extra steps** — `bb dev`, `bb release --to ../my-published-site` (or `bb release --to ../gh-pages` into a `gh-pages` worktree), and `.github/workflows/publish.yml` work **100% identically** with no flag changes.
> - **Flat inside a code repo's `docs/` subfolder (`my-project/docs/site.edn` + `docs/index.md`):** No staging or copy scripts needed — simply pass `--site-dir docs` (`bb dev --site-dir docs`, `bb release --site-dir docs --to ../gh-pages`, or `--site-dir docs` in CI), set `:site {:base "/my-project/"}` + `:content {:dir "." :edit-link {:repo "owner/my-project" :branch "main" :dir "docs"}}`, and in GitHub **Settings → Pages** choose **GitHub Actions** or **`gh-pages` `/ (root)`** (never `main` `/docs`, which holds raw Markdown sources). See [`docs/01.Guide/30.deploying-and-release.md`](docs/01.Guide/30.deploying-and-release.md).

### 4. Advanced: Generator Checkout, Tool Cache & Optional JVM Clojure (`clj`)

- **Running directly against a `clogem-press` checkout:** Power users and contributors can clone `https://github.com/Cloyez/clogem-press.git` and point `CLOGEM_ENGINE_DIR=/path/to/clogem-press` from a `clogem-starter` site, or invoke the engine's `bb.edn` directly from any content directory:

  ```bash
  git clone https://github.com/Cloyez/clogem-press.git
  cd clogem-press/test/examples/demo-site
  bb --config ../../../bb.edn dev                        # live-reload demo at http://127.0.0.1:1888/
  bb --config ../../../bb.edn release --to ../published  # clean local static export
  ```

- **Tool binary cache & air-gapped CI overrides:** On first use, `pagefind`, `chroma`, `katex`, and `fswatcher` are downloaded and SHA-256-verified into `~/.cache/clogem-press/tools/` (`$XDG_CACHE_HOME`). Pre-warm them with `bb fetch-tool` (`--tool pagefind|chroma|katex|fswatcher`), or override paths via `CLOGEM_PAGEFIND`, `CLOGEM_CHROMA`, `CLOGEM_KATEX`, `CLOGEM_FSWATCHER`, `CLOGEM_TOOLS_DIR`, and `CLOGEM_ENGINE_DIR`. Set `CLOGEM_RELEASE_DIR` as a default `bb release` target or `CLOGEM_JOBS=1` for single-threaded builds.
- **Optional traditional JVM Clojure (`clj` 1.11+ / JDK 11+):** Babashka (`bb`) is the recommended instant-startup default (`:deps {}`). To run on JVM Clojure instead, copy [`deps.edn.example`](deps.edn.example) to `deps.edn` inside a generator checkout and invoke `clj -M:doctor`, `clj -M:build`, `clj -M:dev` (uses polling file watch), or `clj -M:release` with `--site-dir <dir>`.

---

## Four Site Morphologies

`clogem-press` derives its layout and navigation automatically from your directory structure,
`content/index.md` front matter, and `site.edn` toggles:

| Morphology | Live Example | Positioning & `content/` Structure | `content/index.md` & `site.edn` Setup |
| --- | --- | --- | --- |
| **1. Knowledge Base + Blog** (`kb-blog`) | [`EchoJustus.github.io`](https://echojustus.github.io/) | Unites structured KB trees (numbered folders with collapsible sidebars, `Catalogue` overview pages, and multi-level top `Navbar` dropdown menus) with full blog features (`_posts/` stream, categories, tags, archives, and right-rail **Blogger** profile & social/contact card). | `home: true`, `postList: detailed`; `:content {:category true :tag true :archive true}`, `:theme {:blogger {…} :social {…}}` |
| **2. Knowledge Base** (`kb-only`) | [`EchoJustus.github.io/kb-builder`](https://echojustus.github.io/kb-builder/) | Dedicated to structured technical notes, engineering sharing, and deep hierarchy (numbered directory trees, `Catalogue` card grids, breadcrumbs, right-rail TOC, and prev/next traversal), omitting `_posts/` feeds and blog-centric social/blogger widgets. | `home: true`, `postList: simple` or `none`, `hideRightBar: true` (or blogger card omitted); `:right-menu-bar true` |
| **3. Blog** (`blog-only`) | — | **Minimal management overhead**: omits numbered KB folders and `Catalogue` pages relative to **Knowledge Base + Blog** — never maintain directory numbering or curate sidebar trees; simply drop Markdown files into a single `content/_posts/` folder while keeping categories, tags, archives, sticky posts, excerpts, and the **Blogger** card. | `home: true`, `postList: detailed` or `simple`; `:content {:category true :tag true :archive true}`, `:theme {:blogger {…}}` |
| **4. Documentation Site** (`docs-site`) | [`clogem-press`](https://cloyez.github.io/clogem-press/) | Product and library documentation layout: disables blog taxonomy indexes and homepage post streams/right rail, pairing a clean Hero CTA + feature cards with top `Navbar` section links, structured guide/reference sidebars, TOC, and Pagefind search. | `home: true`, `postList: none`, `hideRightBar: true`, hero CTA + `features`; `:content {:category false :tag false :archive false}` |

> **Maintain & preview multiple local sites in one command (`bb showcase`):** If you maintain
> several `clogem-press` sites under one local parent directory, build/serve all of them
> concurrently on sequential local ports (`http://127.0.0.1:4001/`, `4002`, …) and open every
> started site URL in your default browser at once:
>
> ```bash
> bb showcase --dir <parent-dir> --open   # or positional: bb showcase <parent-dir> -o
> # Or set CLOGEM_SHOWCASE_DIR=<parent-dir> and run: bb showcase --open
> ```
>
> Key flags: `--dir` / `-d` (falls back to `CLOGEM_SHOWCASE_DIR`, else `showcase/`), `--open` / `-o`
> (open all site tabs at once), `--only <id>` (filter specific site subfolders), `--out-root <dir>`
> (stage built output outside site source folders), `--port` / `-p`, and `--no-build`.

---

## Themes & Visual Presets

Every `clogem-press` site ships **7 built-in theme presets**, each supporting all 4 WCAG-AA colour
modes (`auto`, `light`, `dark`, `read`):

| Preset (`:preset`) | Theme Name | Visual Style & Comfort Highlights | Inspiration |
| --- | --- | --- | --- |
| `:default` | **Classic** (经典原版) | Crisp emerald accents (`#1a7350`), clean `:card` / `:line` page styles, balanced 3-column knowledge-base hierarchy | Built-in `clogem-press` foundation |
| `:porcelain` | **Porcelain** (素瓷纯白) | Pure `#ffffff` canvas, zero shadows, crisp `1px #e2e4e8` hairlines, `#124f8f` academic blue, soft ice-blue `h2` rule | [Hyunsik Yoo](https://hsyoo32.github.io/#about) |
| `:bento` | **Elevated Bento** (悬浮秩序) | Cool `#f1f5f9` slate canvas, borderless `18px` `#ffffff` floating islands, ambient shadows, `-2px` hover lift, `#2563eb` pills | [Junha Hyung](https://junhahyung.github.io/) |
| `:washi` | **Charcoal & Washi** (撞色和纸) | Dark `#292b2f` honeycomb topbar (`#d1ae15` gold active bar) over `#f2f1ed` Japanese wave-paper SVG canvas & frosted panels | [Yasushi Kawase (`yambi.jp`)](https://yambi.jp/#/) |
| `:gazette` | **Broadsheet Gazette** (报刊印艺) | Warm `#faf8f4` / `#14110d` newsprint, `#b53816` terracotta ink, serif prose + uppercase mono metadata, `0px` hairline grid | [Samyadeep Basu](https://samyadeepbasu.github.io/) |
| `:atelier` | **Scholarly Atelier** (温润学府) | Warm `#fafaf7` alabaster, `#2b4a8b` Oxford navy, display serif headings with `28×2px` navy lead-in bar, `14px` stone-bordered cards | [Senuri Wijenayake](https://www.senuriwijenayake.com/) |
| `:monograph` | **Classic Monograph** (经典学术) | Pure `#ffffff` university monograph, old-style book serif (`oldstyle-nums` & `small-caps`), `#2874a6` cerulean links, full-width `<hr>` rules | [Roman Garnett](https://www.cse.wustl.edu/~garnett/) |

Pick one fixed `:preset`, list 2+ presets in `:presets` (or `:presets :all`) to enable the
**bottom-left interactive theme picker** with zero-storage `?theme=<id>` URL previewing, or
register your own `[data-theme="<id>"]` stylesheets under `:custom-themes`:

```clojure
:theme
{:preset        :porcelain
 :presets       [:default :porcelain :bento :washi :gazette :atelier :monograph :nord-ink]
 :custom-themes [{:id     :nord-ink
                  :css    "themes/nord-ink.css"
                  :swatch "#5e81ac"
                  :label  {:en "Nord Ink" :zh-Hans "北极墨色"}
                  :desc   {:en "Cool Arctic slate & frost accents" :zh-Hans "冷冽北极灰蓝配色"}}]}
```

> **Authoring your own theme:** Read the full step-by-step **Theme Presets & Custom Theme Manual** in
> [`docs/01.Guide/50.custom-themes.md`](docs/01.Guide/50.custom-themes.md)
> (简体中文版：[`docs/01.Guide/50.custom-themes.zh-Hans.md`](docs/01.Guide/50.custom-themes.zh-Hans.md)).

---

## Core Authoring Conventions

All **4 site morphologies** support two directory layout habits — **nested** (`:content {:dir "content"}`, default) or **flattened** (`:content {:dir "."}`, or `bb init --flat` in `clogem-starter`):

```text
my-site/                                           # Nested (default: :content {:dir "content"})
├── site.edn                                       site, theme, search, comments & static-pages config
├── langs.edn                                      optional active language subset & order: [:en :zh-Hant :zh-Hans]
├── permalinks.edn                                 auto-maintained permalink ledger & retired URL tombstones
├── assets/                                        copied/fingerprinted site media (/assets/...)
├── themes/                                        optional switchable custom theme stylesheets (:custom-themes)
├── overrides/                                     optional global custom.css or `bb theme eject` overrides
└── content/                                       (with :content {:dir "."} / `bb init --flat`, entries below sit directly beside site.edn!)
    ├── index.md                                   homepage (localized via index.zh-Hant.md, etc.)
    ├── 01.Guide/10.Basics/10.intro.md             numbered KB article (default language)
    ├── 01.Guide/10.Basics/10.intro.zh-Hant.md     sibling translation → shares one permalink & sidebar leaf
    ├── 01.Guide/10.Basics/10.intro.zh-Hans.md     sibling translation → switchable via .clogem-article-langs
    ├── 01.Guide/20.Deep-Dive/10.tamil-note.ta.md  article with no English file → served at its bare /pages/<id>/
    ├── 00.Catalogue/01.Guide.md                   pageComponent: Catalogue → auto card-grid outline of 01.Guide
    ├── _posts/2026-08-01-release-notes.md         dated blog posts (no sidebar tree; sorted newest-first)
    └── @pages/                                    auto-created categoriesPage.md, tagsPage.md, archivesPage.md
```

*(In flattened layout `:content {:dir "."}`, top-level repository files such as `README.md` and non-content folders like `assets/`, `public/`, `themes/`, `overrides/`, `i18n/`, and `dist/` are automatically ignored by the content scanner — ideal for standalone `docs/` folders or minimal repositories.)*

1. **Numbered folders & files build the sidebar:** Everything before the first `.` sets the sort
   order (`01.Guide`, `10.intro.md` — gaps of `10` recommended); everything after becomes the
   title unless front matter `title:` overrides it. Duplicate numbers across *different* articles
   in the same folder are hard errors.
2. **Language suffixes define translations:** Appending an active locale code before `.md`
   (`10.intro.zh-Hant.md`, `10.intro.fr.md`, matched case-insensitively) marks a translation of
   the sibling article. Hyphenated slugs (`02.api-design.md`) remain ordinary titles, while
   near-miss typos (`01.a.zh-Hanz.md`, `01.a.zh-CN.md`) fail fast with a *"did you mean …?"* hint.
3. **Shared permalink identity & surgical auto-fill:** Missing front matter (`title`, `date`,
   `permalink`, `categories`, `tags`) is inserted surgically without reserializing your YAML/EDN.
   New translations inherit their sibling's `/pages/xxxxxx/` permalink: the article's primary
   variant serves `/pages/xxxxxx/` and non-primary variants serve `/<lang>/pages/xxxxxx/`, uniting
   sidebar navigation, `hreflang` SEO, and **giscus** comments.
4. **Directory `Catalogue` pages & Markdown containers:** Front matter
   `pageComponent: {name: Catalogue, data: {path: 01.Guide}}` renders a card-grid outline of that
   subtree. Prose supports `[[wikilinks]]`, `::: tip|note|warning|danger|details|theorem|right|center`
   containers, and YAML-driven `::: cardList` / `::: cardImgList` blocks.
5. **Fragmented `_posts/` & `@pages/` indexes:** Unnumbered posts under `content/_posts/` sort by
   `date` and `sticky` rank without a directory sidebar. Enabled index systems (`:category`,
   `:tag`, `:archive`) auto-create `@pages/` stubs on first build.
6. **Active language subsetting (`langs.edn`):** List only the languages your site uses in
   `langs.edn` (e.g. `[:en :zh-Hant]`) or `:langs {:enabled […]}`. Any `.md` or `i18n/<lang>.edn`
   files for unlisted built-in locales are ignored automatically.

---

## Plugins (`Plugin API v1`)

Core `clogem-press` stays `:deps {}` with zero unused client code. Sites opt into pure-Babashka
plugins under `:plugins` in `site.edn` — either via `:ns` from Git / `:deps/root` dependencies in a
site's own `bb.edn` (supporting both [`cloyez/clogem-press-plugins`](https://github.com/Cloyez/clogem-press-plugins)
and third-party standalone or monorepo plugins) or via zero-deps local `:path` directories / `.clj` files.
Plugin assets are isolated under `<out>/clogem/plugins/<slug>/`, fingerprinted, self-hosted (zero
external CDNs), and injected **only on pages that actually use them**:

| Official Plugin | Namespace | `:deps/root` | Capability |
| --- | --- | --- | --- |
| **`tabs`** | `clogem-plugin.tabs` | `"tabs"` | WAI-ARIA `::: tabs` panels (`@tab` / `@tab:active`), nested Markdown/code/diagrams, `:underline` & `:pills` styles, no-JS fallback. |
| **`diagrams`** | `clogem-plugin.diagrams` | `"diagrams"` | Self-hosted Mermaid v11 (`mermaid`, `flowchart`, `sequence` fences), SHA-256 cached at build time, per-fence themes & live dark/light sync. |
| **`zoom`** | `clogem-plugin.zoom` | `"zoom"` | Click-to-zoom article image lightbox (`medium-zoom@1.1.0`), shipping **0 bytes** on pages without matching content images. |

```clojure
;; site.edn — enable official, third-party Git (:ns), or zero-deps local (:path) plugins
{:plugins [{:ns clogem-plugin.tabs     :opts {:style :underline}}
           {:ns clogem-plugin.diagrams :opts {:theme :auto}}
           {:ns clogem-plugin.zoom     :opts {:margin 24}}
           {:path "plugins/callout.clj"}]}
```

> **Full installation & authoring specification:** See [`docs/02.Reference/60.plugin-api.md`](docs/02.Reference/60.plugin-api.md)
> for `:containers`, `:code-fences`, `:ast-renderers`, `:page-transform`, multi-file/WASM/font
> bundling, and verified download caching.

---

## CLI Reference

Inside a `clogem-starter` site, run `bb init --help` for first-time setup flags and `bb <task> --help` for any command below (or `bb --config /path/to/clogem-press/bb.edn <task> --help` when running directly against a generator checkout).

| Command | Description |
| --- | --- |
| `bb build` | Auto-fills missing front matter (unless `--no-write`), renders all pages in memory in parallel, writes changed files atomically to `dist/` (`--out`), highlights code with Chroma (`--no-highlight` to skip), and builds per-language Pagefind indexes (`--no-search` to skip). Sweeps stale `.html` files in previously marked output directories. |
| `bb dev` | Builds, serves at `http://localhost:1888/` (at `:site :base`), watches files via `fswatcher` (with automatic `--poll` fallback), pushes SSE reloads or in-place CSS swaps, and re-indexes Pagefind in the background. Displays build errors in a browser overlay without stopping. |
| `bb serve` | Serves an already-built output directory (`dist/`, `--dir`, or `--out`) at `:site :base` on `127.0.0.1:1888` (`--port`, `--host`) without watching or rebuilding. |
| `bb doctor` | Lints `site.edn`, `langs.edn`, front matter, filename suffixes, `permalinks.edn` tombstones, internal links, Markdown containers, and static-file collisions in memory without writing files. Exits non-zero on errors. |
| `bb new` | Scaffolds a numbered KB article (`--dir 01.Guide/10.Basics`), a dated blog post (`--post`), or a sibling translation (`--variant-of <path> --lang zh-Hant`) using gap-of-10 numbering and automatic permalink inheritance. |
| `bb edit-fm` | Surgically batch-edits front matter across glob-matched Markdown files (`--set k=v`, `--unset k`, `--add-tag t`, `--remove-tag t`, `--dry-run`) without reformatting surrounding YAML or comments. |
| `bb fm-fix` | Runs front-matter auto-fill, `@pages/` stub creation, and `permalinks.edn` updates without rendering HTML — the exact normalization step CI runs before building (`--dry-run` to preview). |
| `bb migrate` | Imports an existing [`vuepress-theme-vdoing`](https://github.com/xugaoyi/vuepress-theme-vdoing) site (`--from <source-dir> --to <site-dir>`), preserving legacy 6- and 16-char permalinks, translating `config.js` to `site.edn`, auditing deferred/removed keys, and printing giscus SHA-1 markers. |
| `bb theme` | Lists (`list`), ejects (`eject <target>`), or diffs (`status`) built-in theme CSS, JS, `icons.svg`, and Hiccup template namespaces into `overrides/` so sites can shadow defaults cleanly. |
| `bb indexnow` | Validates `:seo :indexnow` and `<static-dir>/<key>.txt`, then submits all canonical URLs from the built `sitemap.xml` to IndexNow (`--dry-run` to preview payloads). |
| `bb release` | Builds into an isolated staging directory, validates `--to <dir>` (`CLOGEM_RELEASE_DIR`) against root/source/`.git`/symlink safety guards, strips internal build markers, and publishes clean static output (`--dry-run` supported). |
| `bb showcase` | Builds and serves multiple site folders under `--dir <dir>` / `-d` (or positional `<dir>`; falls back to `CLOGEM_SHOWCASE_DIR`, else `showcase/`) concurrently on sequential local ports starting at `4001` (`--port` / `-p`, `--no-build`), with `--open` / `-o` to open every started site URL in the default browser at once, `--only <id>` to filter specific site subfolders, and `--out-root <dir>` to stage built output outside site source folders. |
| `bb clean` | Safely deletes the build output directory, refusing any folder lacking `.clogem-output` or containing a `.git` worktree. |
| `bb fetch-tool` | Downloads, SHA-256-verifies, and caches `pagefind` (default), `--tool chroma`, `--tool fswatcher`, or `--tool katex` and prints the resolved binary or bundle path. |

*(Contributors working on the generator itself can run `bb lint` for sub-second `clj-kondo` + `node --check` static checks, `bb test` — or `bb test --pattern <ns>` — for Clojure unit suites, and `bb test-browser` / `npm --prefix test/browser test` for `@playwright/test` browser checks; see [`AGENTS.md`](AGENTS.md).)*

---

## Documentation & Architecture Map

- **[`config.example.edn`](config.example.edn)** — Complete `.vimrc`-style annotated `site.edn`
  schema with defaults and ready-to-uncomment recipes (plus optional [`deps.edn.example`](deps.edn.example)
  for running on traditional JVM Clojure `clj`).
- **[`docs/02.Reference/60.plugin-api.md`](docs/02.Reference/60.plugin-api.md)** — Plugin API v1 reference & author guide (`:ns` /
  `:deps/root` / local `:path` loading, the 4 extension hooks, multi-file/WASM/font bundling, and
  verified SHA-256 asset caching).
- **[`docs/01.Guide/50.custom-themes.md`](docs/01.Guide/50.custom-themes.md)**
  ([简体中文](docs/01.Guide/50.custom-themes.zh-Hans.md)) — End-to-end manual for the 7
  built-in theme presets, zero-storage `?theme=<id>` switcher, CSS custom properties, and authoring
  `:custom-themes`.
- **[`docs/02.Reference/50.configuration-and-security.md`](docs/02.Reference/50.configuration-and-security.md)** — Deep reference
  for `langs.edn`, decoupled language switching, `:static-pages` CV mounting, theme presets & modes,
  `:html-modules`, `:static-dir`, CSP SHA-256 hashes, analytics guards, and privacy/PDPA notes.
- **[`DESIGN.md`](DESIGN.md)** — Present-tense system architecture, pipeline stages, filename
  grammar, URL/SEO invariants, and active design contracts.
- **[`CHANGELOG.md`](CHANGELOG.md)** — Release history in Keep a Changelog format (`Unreleased`,
  `0.3.0`, `0.2.0`, `0.1.1`, `0.1.0`).
- **[`docs/`](docs/)** — Dogfooded bilingual (`en` + `zh-Hans`) user documentation site built by
  `clogem-press` under `:base "/clogem-press/"`.
- **[`starter/`](starter/)** — Standalone beginner-ready site starter template packaged into
  `clogem-starter.zip` on every GitHub Release (`bb init`, bundled guides, multilingual `Welcome`,
  scientific showcase, and zero-setup `.github/workflows/publish.yml`).
- **[`test/examples/demo-site/`](test/examples/demo-site/)** — Multilingual reference site built and verified
  on every CI push.
- **[`support/README.md`](support/README.md)** — Operational manual for the five-language
  support page (`bb support-page` and `support/fonts.sh`).
- **[`history/README.md`](history/README.md)** — Zero-loss archaeological archive of
  `v1`/`v2`/`v2.1` design chronicles, empirical benchmarks, and unabridged engineering logs.

## License

Eclipse Public License 2.0 (`EPL-2.0`). See [`LICENSE`](LICENSE).

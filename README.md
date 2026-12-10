# clogem-press

**A zero-dependency, Babashka-powered static site generator for structured knowledge bases,
blogs, and documentation sites.**

`clogem-press` brings the file-driven authoring ergonomics of
[`vuepress-theme-vdoing`](https://github.com/xugaoyi/vuepress-theme-vdoing) — numbered
directories that become collapsible sidebars, surgical front-matter auto-fill with URL-stable
permalinks, category/tag/archive indexes, and directory catalogue grids — to a pure
Clojure/Babashka stack with **zero external Maven/Clojars dependencies** (`:deps {}`).
Markdown AST parsing, YAML/EDN front matter, Hiccup templating, live-reload HTTP serving,
JSON, and Atom/sitemap XML all run directly on Babashka built-ins.

### Highlights

- **4 emergent site morphologies** — Knowledge Base + Blog (`kb-blog`), Blog-only (`blog-only`),
  Knowledge Base-only (`kb-only`), and Documentation site (`docs-site`) emerge naturally from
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

### 1. Prerequisites

- [Babashka](https://babashka.org/) (`bb` **1.13.219+**)
- [Git](https://git-scm.com/) (optional; used for `:last-updated` commit dates and CI workflows)

```bash
# Install Babashka (macOS / Linux; on Windows: `scoop install babashka` or `winget install babashka`)
bash < <(curl -s https://raw.githubusercontent.com/babashka/babashka/master/install)
git clone https://github.com/EchoJustus/clogem-press.git
```

### 2. Run in 5 Minutes

`clogem-press` runs **from your content directory** against a local or CI checkout of the
generator (`:paths` resolve against `clogem-press/bb.edn` while the working directory stays
your site):

```bash
# Preview the bundled multilingual demo site
cd clogem-press/examples/demo-site
bb --config ../../bb.edn doctor                     # lint config, links, and front matter
bb --config ../../bb.edn dev                        # live-reload server at http://localhost:1888/

# Build static HTML or publish cleanly to a target directory
bb --config ../../bb.edn build                      # outputs to dist/
bb --config ../../bb.edn release --to ../published  # atomic clean release (no build markers)
```

Minimal starter configuration (`site.edn` + optional `langs.edn`) for a new site:

```clojure
;; langs.edn — choose active languages and exact dropdown / fallback order
[:en :zh-Hant :zh-Hans]

;; site.edn
{:site      {:title {:en "My Notes" :zh-Hant "我的筆記" :zh-Hans "我的笔记"}
             :url   "https://example.github.io"
             :base  "/"}
 :search    {:provider :pagefind :cross-language true}
 :highlight {:provider :chroma}}
```

### 3. Binary Cache & Environment Variables

The first build using search, code blocks, math, or native file watching downloads and
SHA-256-verifies `pagefind`, `chroma`, `katex`, or `fswatcher` into `~/.cache/clogem-press/tools/`
(`$XDG_CACHE_HOME`). Pre-warm the cache with `bb fetch-tool` (`--tool pagefind|chroma|fswatcher|katex`),
or set `CLOGEM_PAGEFIND`, `CLOGEM_CHROMA`, `CLOGEM_KATEX`, `CLOGEM_FSWATCHER`, and
`CLOGEM_TOOLS_DIR` for air-gapped CI. Use `CLOGEM_JOBS=1` for single-threaded builds or
`CLOGEM_RELEASE_DIR` as the default `bb release` target.

### 4. Running with Traditional JVM Clojure (Optional)

Babashka (`bb` + `bb.edn`) is the recommended default: all runtime libraries are compiled into `bb`
with instant startup and zero external dependencies (`:deps {}`). If you prefer running on
traditional JVM Clojure (`clj` 1.11+ / JDK 11+), copy or rename [`deps.edn.example`](deps.edn.example)
to `deps.edn` (and optionally rename `bb.edn` to `bb.edn.disabled` so you only maintain a single
active `.edn` configuration file):

```bash
cp deps.edn.example deps.edn          # optional: mv bb.edn bb.edn.disabled
clj -M:doctor  --site-dir examples/demo-site
clj -M:build   --site-dir examples/demo-site
clj -M:dev     --site-dir examples/demo-site
clj -M:release --site-dir examples/demo-site --to ../published
```

*(JVM notes: cold startup takes ~1–2 s vs. milliseconds on Babashka; `clj -M:dev` automatically
uses the built-in `babashka.fs` polling watcher instead of the Babashka-native `fswatcher` pod.)*

---

## Four Site Morphologies

Like `vuepress-theme-vdoing`, `clogem-press` derives its layout and navigation automatically
from your directory structure, `content/index.md` front matter, and `site.edn` toggles:

| Morphology | `content/` Layout | `content/index.md` Front Matter | Key `site.edn` Toggles |
| --- | --- | --- | --- |
| **KB + Blog** (`kb-blog`) | Numbered folders (`01.Guide/…`), `00.Catalogue/…`, and `_posts/` | `home: true`, `postList: detailed` (with hero banner or feature cards) | `:content {:category true :tag true :archive true}`, `:theme {:blogger {…}}` |
| **Blog-only** (`blog-only`) | `_posts/` and `@pages/` (no numbered folders needed) | `home: true`, `postList: detailed` or `simple` | `:content {:category true :tag true :archive true}`, `:theme {:blogger {…}}` |
| **KB-only** (`kb-only`) | Numbered folders (`01.Notes/…`) and `00.Catalogue/…` (no `_posts/`) | `home: true`, `postList: simple` or `none`, `features: […]` | `:content {:category true :tag true :archive false}`, `:right-menu-bar true` |
| **Docs site** (`docs-site`) | Numbered folders (`01.Getting-Started/…`, `02.API/…`) | `home: true`, `postList: none`, `hideRightBar: true`, hero CTA + `features` | `:content {:category false :tag false :archive false}`, `:page-style :line` |

> **Preview side by side:** Place multiple site folders under one directory and run
> `bb showcase --dir <parent-dir>` to build and serve all morphologies concurrently on separate
> local ports (`http://localhost:4001/`, `4002`, …).

---

## Themes & Visual Presets

Every `clogem-press` site ships **7 built-in theme presets**, each supporting all 4 WCAG-AA colour
modes (`auto`, `light`, `dark`, `read`):

| Preset (`:preset`) | Theme Name | Visual Style & Comfort Highlights | Inspiration |
| --- | --- | --- | --- |
| `:default` | **Default** (默认经典) | Classic `vdoing` emerald accents (`#1a7350`), clean `:card` / `:line` page styles, balanced 3-column hierarchy | [`vuepress-theme-vdoing`](https://github.com/xugaoyi/vuepress-theme-vdoing) |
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
> [`doc/content/01.Guide/50.custom-themes.md`](doc/content/01.Guide/50.custom-themes.md)
> (简体中文版：[`doc/content/01.Guide/50.custom-themes.zh-Hans.md`](doc/content/01.Guide/50.custom-themes.zh-Hans.md)).

---

## Core Authoring Conventions

```text
my-site/
├── site.edn                                       site, theme, search, comments & static-pages config
├── langs.edn                                      optional active language subset & order: [:en :zh-Hant :zh-Hans]
├── permalinks.edn                                 auto-maintained permalink ledger & retired URL tombstones
├── assets/                                        copied/fingerprinted site media (/assets/...)
├── themes/                                        optional switchable custom theme stylesheets (:custom-themes)
├── overrides/                                     optional global custom.css or `bb theme eject` overrides
└── content/
    ├── index.md                                   homepage (localized via index.zh-Hant.md, etc.)
    ├── 01.Guide/10.Basics/10.intro.md             numbered KB article (default language)
    ├── 01.Guide/10.Basics/10.intro.zh-Hant.md     sibling translation → shares one permalink & sidebar leaf
    ├── 01.Guide/10.Basics/10.intro.zh-Hans.md     sibling translation → switchable via .clogem-article-langs
    ├── 01.Guide/20.Deep-Dive/10.tamil-note.ta.md  article with no English file → served at its bare /pages/<id>/
    ├── 00.Catalogue/01.Guide.md                   pageComponent: Catalogue → auto card-grid outline of 01.Guide
    ├── _posts/2026-08-01-release-notes.md         dated blog posts (no sidebar tree; sorted newest-first)
    └── @pages/                                    auto-created categoriesPage.md, tagsPage.md, archivesPage.md
```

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

> **Full installation & authoring specification:** See [`docs/plugin-api.md`](docs/plugin-api.md)
> for `:containers`, `:code-fences`, `:ast-renderers`, `:page-transform`, multi-file/WASM/font
> bundling, and verified download caching.

---

## CLI Reference

Run `bb <task> --help` (or `bb --config /path/to/clogem-press/bb.edn <task> --help`) for all flags.

| Command | Description |
| --- | --- |
| `bb build` | Auto-fills missing front matter (unless `--no-write`), renders all pages in memory in parallel, writes changed files atomically to `dist/` (`--out`), highlights code with Chroma (`--no-highlight` to skip), and builds per-language Pagefind indexes (`--no-search` to skip). Sweeps stale `.html` files in previously marked output directories. |
| `bb dev` | Builds, serves at `http://localhost:1888/` (at `:site :base`), watches files via `fswatcher` (with automatic `--poll` fallback), pushes SSE reloads or in-place CSS swaps, and re-indexes Pagefind in the background. Displays build errors in a browser overlay without stopping. |
| `bb serve` | Serves an already-built output directory (`dist/`, `--dir`, or `--out`) at `:site :base` on `127.0.0.1:1888` (`--port`, `--host`) without watching or rebuilding. |
| `bb doctor` | Lints `site.edn`, `langs.edn`, front matter, filename suffixes, `permalinks.edn` tombstones, internal links, Markdown containers, and static-file collisions in memory without writing files. Exits non-zero on errors. |
| `bb new` | Scaffolds a numbered KB article (`--dir 01.Guide/10.Basics`), a dated blog post (`--post`), or a sibling translation (`--variant-of <path> --lang zh-Hant`) using gap-of-10 numbering and automatic permalink inheritance. |
| `bb edit-fm` | Surgically batch-edits front matter across glob-matched Markdown files (`--set k=v`, `--unset k`, `--add-tag t`, `--remove-tag t`, `--dry-run`) without reformatting surrounding YAML or comments. |
| `bb fm-fix` | Runs front-matter auto-fill, `@pages/` stub creation, and `permalinks.edn` updates without rendering HTML — the exact normalization step CI runs before building (`--dry-run` to preview). |
| `bb migrate` | Imports an existing `vuepress-theme-vdoing` site (`--from <vdoing-dir> --to <site-dir>`), preserving legacy 6- and 16-char permalinks, translating `config.js` to `site.edn`, auditing deferred/removed keys, and printing giscus SHA-1 markers. |
| `bb theme` | Lists (`list`), ejects (`eject <target>`), or diffs (`status`) built-in theme CSS, JS, `icons.svg`, and Hiccup template namespaces into `overrides/` so sites can shadow defaults cleanly. |
| `bb indexnow` | Validates `:seo :indexnow` and `<static-dir>/<key>.txt`, then submits all canonical URLs from the built `sitemap.xml` to IndexNow (`--dry-run` to preview payloads). |
| `bb release` | Builds into an isolated staging directory, validates `--to <dir>` (`CLOGEM_RELEASE_DIR`) against root/source/`.git`/symlink safety guards, strips internal build markers, and publishes clean static output (`--dry-run` supported). |
| `bb showcase` | Builds and serves every site folder under `--dir <dir>` (default `showcase/`) on sequential local ports starting at `4001` (`--port`, `--no-build`) for side-by-side morphology previews. |
| `bb clean` | Safely deletes the build output directory, refusing any folder lacking `.clogem-output` or containing a `.git` worktree. |
| `bb fetch-tool` | Downloads, SHA-256-verifies, and caches `pagefind` (default), `--tool chroma`, `--tool fswatcher`, or `--tool katex` and prints the resolved binary or bundle path. |

*(Contributors working on the generator itself can run `bb lint` for sub-second `clj-kondo` + `node --check` static checks, `bb test` — or `bb test --pattern <ns>` — for Clojure unit suites, and `bb test-browser` / `npm --prefix test/browser test` for `@playwright/test` browser checks; see [`AGENTS.md`](AGENTS.md).)*

---

## Documentation & Architecture Map

- **[`config.example.edn`](config.example.edn)** — Complete `.vimrc`-style annotated `site.edn`
  schema with defaults and ready-to-uncomment recipes (plus optional [`deps.edn.example`](deps.edn.example)
  for running on traditional JVM Clojure `clj`).
- **[`docs/plugin-api.md`](docs/plugin-api.md)** — Plugin API v1 reference & author guide (`:ns` /
  `:deps/root` / local `:path` loading, the 4 extension hooks, multi-file/WASM/font bundling, and
  verified SHA-256 asset caching).
- **[`doc/content/01.Guide/50.custom-themes.md`](doc/content/01.Guide/50.custom-themes.md)**
  ([简体中文](doc/content/01.Guide/50.custom-themes.zh-Hans.md)) — End-to-end manual for the 7
  built-in theme presets, zero-storage `?theme=<id>` switcher, CSS custom properties, and authoring
  `:custom-themes`.
- **[`docs/configuration-and-security.md`](docs/configuration-and-security.md)** — Deep reference
  for `langs.edn`, decoupled language switching, `:static-pages` CV mounting, theme presets & modes,
  `:html-modules`, `:static-dir`, CSP SHA-256 hashes, analytics guards, and privacy/PDPA notes.
- **[`DESIGN.md`](DESIGN.md)** — Present-tense system architecture, pipeline stages, filename
  grammar, URL/SEO invariants, and active design contracts.
- **[`CHANGELOG.md`](CHANGELOG.md)** — Release history in Keep a Changelog format (`Unreleased`,
  `0.3.0`, `0.2.0`, `0.1.1`, `0.1.0`).
- **[`doc/`](doc/)** — Dogfooded bilingual (`en` + `zh-Hans`) user documentation site built by
  `clogem-press` under `:base "/clogem-press/"`.
- **[`examples/demo-site/`](examples/demo-site/)** — Multilingual reference site built and verified
  on every CI push.
- **[`support/README.md`](support/README.md)** — Operational manual for the five-language Clogem
  Support page (`bb support-page` and `support/fonts.sh`).
- **[`history/README.md`](history/README.md)** — Zero-loss archaeological archive of
  `v1`/`v2`/`v2.1` design chronicles, empirical benchmarks, and unabridged engineering logs.

## License

Eclipse Public License 2.0 (`EPL-2.0`). See [`LICENSE`](LICENSE).

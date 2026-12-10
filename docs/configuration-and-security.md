# Configuration, Theme & Security Reference

This manual documents `clogem-press`'s deep configuration options, multilingual controls, external static page mounting, theme customization ladder, Content-Security-Policy (CSP) hashes, and privacy guarantees.

For an annotated `site.edn` template showing every supported key and its default value, see [`../config.example.edn`](../config.example.edn). For system internals and data-model contracts, see [`../DESIGN.md`](../DESIGN.md).

---

## 1. Active Languages, Ordering & Decoupled Switching

### 1.1 Built-in Locales & Active Subsetting (`langs.edn` / `:langs`)

`clogem-press` ships complete UI string tables, typography rules, Open Graph locale mappings, and giscus locale mappings for **10 built-in languages**:

| Key | Native `:label` | `<html lang>` | `:og` | `:giscus` | Search Stemming / Segmentation |
| --- | --- | --- | --- | --- | --- |
| `:en` | English | `en` | `en_US` | `en` | Pagefind English stemmer |
| `:zh-Hant` | 繁體中文 | `zh-Hant` | `zh_TW` | `zh-TW` | Pagefind `zh-TW` UI + character index |
| `:zh-Hans` | 简体中文 | `zh-Hans` | `zh_CN` | `zh-CN` | Pagefind `charabia` CJK word segmenter |
| `:fr` | Français | `fr` | `fr_FR` | `fr` | Pagefind French stemmer |
| `:de` | Deutsch | `de` | `de_DE` | `de` | Pagefind German stemmer |
| `:es` | Español | `es` | `es_ES` | `es` | Pagefind Spanish stemmer |
| `:pt` | Português | `pt` | `pt_PT` | `pt` | Pagefind Portuguese stemmer |
| `:it` | Italiano | `it` | `it_IT` | `it` | Pagefind Italian stemmer |
| `:ms` | Bahasa Melayu | `ms` | `ms_MY` | `en` *(mandatory)* | Custom theme UI strings (no stemmer) |
| `:ta` | தமிழ் | `ta` | `ta_IN` | `en` *(mandatory)* | Pagefind Tamil stemmer + `:lang(ta)` stack |

> [!IMPORTANT]
> giscus routes `data-lang` directly into its widget iframe URL and has no `ms` or `ta` route. `:giscus "en"` is mandatory for `:ms` and `:ta` and is validated at build time so an unroutable locale never 404s the comment iframe.

You can choose **which subset of languages is active** and **the exact order** in which they appear across dropdowns, per-article switchers, and per-article primary fallback resolution in either of two ways:

1. **A standalone `langs.edn` file** beside `site.edn` (recommended for clean separation):
   ```clojure
   ;; langs.edn — vector form (active subset + exact display/priority order)
   [:en :zh-Hant :zh-Hans]
   ```
   Map form is also accepted:
   ```clojure
   ;; langs.edn — map form
   {:enabled [:en :zh-Hant :zh-Hans]
    :default :en}
   ```
2. **Inline in `site.edn`** under `:langs`:
   ```clojure
   :langs {:default :en
           :enabled [:en :zh-Hant :zh-Hans]
           :file    "langs.edn"}   ; optional custom path; defaults to "langs.edn" when present
   ```
   *(Legacy compatibility: setting unwanted locales to `nil` under `:langs {:locales {:fr nil ...}}` continues to work.)*

**What active-language subsetting does automatically:**
- **Dropdown & fallback ordering:** The sequence in `:enabled` (or `langs.edn`) sets the display order of the navbar language menu, mobile drawer language list, per-article language switcher, and cross-language search filter, as well as the default `:langs :priority` vector.
- **Zero-noise ignoring of unlisted locales:** Any Markdown variant file (`02.guide.fr.md`, `_posts/2026-08-01-hello.de.md`, `index.es.md`, `@pages/tagsPage.pt.md`) or `i18n/<lang>.edn` file belonging to a known locale **not** in your active `:enabled` list is automatically ignored during scanning and rendering — no index pages, feeds, or search bundles are emitted for disabled languages, and no false-positive near-miss errors are raised. Genuine typos (`02.guide.zh-Hanz.md`) remain caught as hard errors with suggestions.

### 1.2 Decoupled Site UI Language vs. Article Content Language

`clogem-press` decouples **Site UI chrome language** from **Article content language**:

- **Site UI language switcher (`.clogem-langs` in navbar & mobile drawer):** Switches the entire site chrome (navbar items, search modal labels, sidebar/index headings, footer, and UI strings) and stores the reader's choice in `localStorage['clogem-lang']`. When visiting an article that has no translation in the reader's chosen UI language, the UI chrome stays in the reader's language while the main column displays the article's primary variant.
- **External per-article content switcher (`.clogem-article-langs`):** Rendered outside `<article>` (at the top of the right-hand rail on desktop ≥ 80rem, or inline above the article card on narrower viewports) whenever an article has two or more active variants. Clicking a variant swaps **only the article content** in place (prose body, right-hand TOC, edit-this-page link, code-copy bindings, document title, and URL `?variant=<lang>` / variant path) **without** modifying site UI chrome or overwriting `localStorage['clogem-lang']`.
- **Bare-URL preference behaviour (`:i18n :preference`):** Controls what happens when a reader with a stored `clogem-lang` opens a bare identity URL (`/pages/a1b2c3/`) that has a variant in their preferred language:
  - `:banner` *(default)* — shows a dismissible *"Also available in …"* notice written in the target language.
  - `:redirect` — redirects immediately via an inline `<head>` script before first paint.
  - `:ignore` — renders the primary variant with no notice.
- **Dual-language labels (`:lang/names`):** Language menus display each non-current language as `<native :label> (<name in current page language>)`, e.g. `简体中文 (Simplified Chinese)` on an English page and `English (英文)` on a Simplified Chinese page. Customize or suppress (`nil`) glosses in `i18n/<lang>.edn` under `:lang/names`.

---

## 2. External Static Pages & Online CV Mounting (`:static-pages`)

Use `:static-pages` in `site.edn` to mount standalone HTML documents (such as a single-file online CV/resume) or pre-built third-party frontend bundles (Vite, React, Vue, Svelte, Astro, or interactive portfolios) alongside your knowledge base:

```clojure
:static-pages
[{;; Subpath mount: served at <base>cv~/ (e.g. https://example.com/cv~/)
  :id            "cv-bundle"
  :dir           "static-pages/cv-dist"      ; :dir (directory) or :file (single .html), relative to site dir
  :prefix        "cv~/"                      ; any non-conflicting subpath prefix (or "#/" for root hash mount)
  :rewrite-paths true                        ; rewrite root-relative /assets/... paths to match mount prefix & :site :base
  :label         {:en "Online CV" :zh-Hant "線上履歷" :zh-Hans "在线简历"} ; clean button text only — never embed "(cv~/)" in :label
  :tooltip       :prefix                     ; nil/false (off), :prefix/true (hover route pill), or string / lang map
  :position      :both}                      ; optional jump buttons (:navbar, :blogger, :both, or :none)

 {;; Root hash mount: reachable via <base>#/ (e.g. https://example.com/#/)
  :id            "academic-hash"
  :file          "static-pages/academic.html"
  :prefix        "#/"
  :rewrite-paths true
  :label         {:en "Academic Profile" :zh-Hans "学术主页"}
  :tooltip       {:en "Route: #/" :zh-Hans "路由：#/"}
  :position      :blogger}]
```

### Mounting Modes & Guarantees

- **Subpath prefix (`:prefix "cv/"`, `"cv~/"`, or `"academic~/"`):** Copies the external directory tree or single HTML file (as `<prefix>/index.html`) into the built output directory. `bb doctor` and `bb build` check mounted paths for collisions against generated article permalinks, index routes, `assets/`, `clogem/`, and `pagefind/` before writing a single byte.
- **Root hash prefix (`:prefix "#/"`):** Mounts an external hash-routed view at the site root (`#/` and `#/<subroute>`) without colliding with regular in-page `#heading-slug` anchor jumps (`#section-1` continues to scroll normally; `#/` activates the mounted view).
- **Root-relative asset rewriting (`:rewrite-paths true`):** Third-party bundlers frequently emit root-relative references (`src="/assets/app.js"`, `href="/favicon.svg"`, CSS `url(/fonts/x.woff2)`). Enabling `:rewrite-paths true` rewrites those references at build time to include `:site :base` and the mount `:prefix`, so an unchanged third-party export works identically under `http://localhost:1888/`, a subpath `cv~/`, and a GitHub Pages project base `/my-repo/`.
- **Clean labels & optional route tooltips (`:label`, `:tooltip`, `:position`):** Setting `:position` to `:navbar`, `:blogger`, or `:both` injects localized jump links into the top navbar and/or the homepage/drawer blogger card. Keep `:label` strictly to clean visible button text (never put route suffixes like `(#/)` or `(cv~/)` inside `:label`!). Instead, set optional `:tooltip` to `:prefix` (or `true`) to display the mounted route prefix (such as `#/` or `/cv~/`) in a hover pill tooltip, pass a custom string or per-language map (`{:en "Route: #/" :zh-Hans "路由：#/"}`), or leave `nil`/`false` *(default)* to show no tooltip.
- **Full lifecycle support:** Mounted static pages are live-served and watched in `bb dev`, previewed in `bb serve`, staged and stripped of internal markers in `bb release --to <dir>`, and packaged cleanly in GitHub Actions Pages deployments.

---

## 3. Theme Presets, Colour Modes, Layout & `vuepress-theme-vdoing` Chrome

### 3.1 Built-In Theme Presets, Interactive Switcher & Custom Themes

`clogem-press` ships **7 built-in theme presets** (`:default`, `:porcelain`, `:bento`, `:washi`, `:gazette`, `:atelier`, and `:monograph`), all supporting all 4 WCAG-AA colour modes (`auto`, `light`, `dark`, `read`), plus first-class switchable user custom themes:

```clojure
:theme
{:preset        :porcelain   ; active default theme (:default | :porcelain | :bento | :washi | :gazette | :atelier | :monograph | custom :id)
 :presets       [:default :porcelain :bento :washi :gazette :atelier :monograph :nord-ink]
                             ; optional: when 2+ themes are listed (or :all), renders the bottom-left theme indicator & picker!
 :custom-themes [{:id     :nord-ink
                  :css    "themes/nord-ink.css"
                  :swatch "#5e81ac"
                  :label  {:en "Nord Ink" :zh-Hans "北极墨色"}
                  :desc   {:en "Cool Arctic slate & frost accents" :zh-Hans "冷冽北极灰蓝配色"}}]}
```

- **7 built-in presets:** `:default` (*Default* / 默认经典, emerald `vdoing`), `:porcelain` (*Porcelain* / 素瓷纯白, zero-shadow `#ffffff` & `#124f8f` academic blue), `:bento` (*Elevated Bento* / 悬浮秩序, `#f1f5f9` slate canvas & `18px` floating islands), `:washi` (*Charcoal & Washi* / 撞色和纸, `#292b2f` honeycomb topbar & `#f2f1ed` Japanese wave-paper SVG canvas), `:gazette` (*Broadsheet Gazette* / 报刊印艺, `#faf8f4` / `#14110d` newsprint & `#b53816` terracotta ink), `:atelier` (*Scholarly Atelier* / 温润学府, `#fafaf7` alabaster & `#2b4a8b` Oxford navy), and `:monograph` (*Classic Monograph* / 经典学术, old-style book serif with `oldstyle-nums` & full-width `<hr>` rules).
- **Zero-storage `?theme=<id>` switcher:** When `:presets` lists 2+ themes (or `:all`), `clogem-press` renders a bottom-left theme indicator & popover picker. Previewing or switching themes uses `?theme=<id>` URL query parameters propagated across same-origin internal links in-session — requiring **zero extra `localStorage` keys or cookies** and preserving the single inline `<head>` script CSP hash (`§5.1`).
- **Authoring `:custom-themes`:** Scope rules in `themes/<id>.css` to `[data-theme="<id>"]` (across `.theme-mode-light`, `.theme-mode-read`, `.theme-mode-dark`, and `@media (prefers-color-scheme: dark)` `.theme-mode-auto`). For the complete CSS custom property reference and starter template, see [`../doc/content/01.Guide/50.custom-themes.md`](../doc/content/01.Guide/50.custom-themes.md) ([简体中文版](../doc/content/01.Guide/50.custom-themes.zh-Hans.md)).

### 3.2 Colour Modes & Page Styles

- **Four WCAG-AA colour modes (`:theme :default-mode`):** `:auto` *(Follow system, default)*, `:light`, `:dark`, and `:read` *(sepia surface with dark code blocks)*. Chosen mode is persisted in `localStorage['clogem-mode']`. Every surface meets **≥ 4.5:1** contrast for body text, muted text, and accent links, and **≥ 3:1** for `:focus-visible` keyboard rings; prose links are underlined. Printing forces the light palette and hides navigation chrome.
- **Styling classes on `<html>`:** Mode and page-style classes live on `<html>`: `.theme-mode-light`, `.theme-mode-dark`, `.theme-mode-read`, and `.theme-style-card` / `.theme-style-line`.
  - With JavaScript active, `auto` resolves to `.theme-mode-light` or `.theme-mode-dark` on `<html>` while recording the reader's raw choice in `data-mode="auto|light|dark|read"`. Style colour tokens against `.theme-mode-dark`; style the active toggle state against `[data-mode="..."]`. Without JS, `.theme-mode-auto` follows `@media (prefers-color-scheme: dark)`.
- **Page styles (`:theme :page-style`):**
  - `:card` *(default)* — draws article columns, the sidebar, and homepage right-bar boxes as elevated cards with subtle radius and shadow on a contrasting canvas (`#f4f5f7` light, `#22252b` dark, `#ece6d6` read); homepage post cards sit directly on the canvas as individual cards.
  - `:line` — flat `1px solid var(--borderColor)` boxes with no shadow on a uniform canvas.
- **Content background patterns (`:theme :content-bg-style`):** `nil` *(default)*, `1` grid, `2` horizontal lines, `3` vertical lines, `4` / `5` diagonals, `6` dots (`--linesColor`, contrast-checked).

### 3.3 Responsive Widescreen Layout, Navbar & Navigation Controls

- **Widescreen-centered columns:**
  - **> 50rem (800 px):** Sticky single-row navbar (`--navbarHeight: 3.6rem`), with `sidebar | article` layout; from **80rem (1280 px)**, the right-hand rail (`.clogem-article-langs` + scroll-spy TOC) joins in a centered three-column shell (`calc(var(--maxWidth) + 18rem)`). Single-column pages without a sidebar show the right-hand TOC from **64rem**.
  - **≤ 50rem (800 px):** Compact sticky row (menu toggle, brand, search icon, mode button) with a `<details>` mobile drawer containing nav items, active languages, the blogger card, and the article sidebar. Without JS, the navbar wraps statically and the sidebar renders below the article.
- **Smooth scroll & dynamic jump offset:** Fragment jumps and keyboard `Tab` focus land `0.75rem` below the sticky navbar (`js/nav.js` measures wrapped navbars dynamically via `--navbarMeasured`; respects `prefers-reduced-motion`).
- **Sidebar & TOC toggles:**
  - `:theme :sidebar-open` (`true` opens all directory groups; `false` opens only the active trail).
  - `:theme :sidebar-collapsed` (`false` default; `true` starts the desktop sidebar collapsed, toggled per page via the top chevron). Front matter `sidebar: false` or `showSidebar: false` removes the sidebar on that page while keeping the TOC.
  - `:theme :right-menu-bar false` removes the right-hand TOC site-wide and widens the article column from 80rem (`sidebarDepth: 0..5` controls heading depth per site or page).
- **Logo, repository link, page buttons & prev/next:**
  - `:theme :logo` (`"/assets/logo.svg"` or `https://...`) and `:theme :repo` (`"owner/name"` or `https://...`, labelled via `:repo-label` or forge auto-detection).
  - `:theme :page-button` (`true` default; fixed edge chevrons ≥ 84rem), `:prev-links` / `:next-links` (`true` default; overridden by front matter `prev:` / `next:` boolean, permalink, or `.md` path), and `:back-to-top` (`true` default; shown after 100 px scroll).

### 3.4 Blog Identity, Article Parity, Highlighting & Search

- **Blog identity (`css/identity.css`, linked only when used):**
  - `:theme :blogger {:avatar :name :slogan}` — profile card atop the homepage right bar and mobile drawer.
  - `:theme :social {:icons [{:icon :title :link :svg}]}` — rendered in the blogger card and footer with `rel="me"`. Uses a single custom-built SVG sprite (`dist/clogem/icons.svg`) bundling only the vendored Lucide / Simple Icons / Tabler icons your site actually references.
  - `:theme :footer {:create-year :end-year :copyright-info :powered-by}` — `:copyright-info` accepts trusted HTML (or a per-language map) with `{{base}}` interpolation.
  - **Home banner & background rotation:** Activated by `index.md` front matter (`heroText`, `tagline`, `heroImage`, `heroAlt`, `actionText` + `actionLink`, `bannerBg`) and `:theme :banner-bg` / `:body-bg-img` (`:body-bg-img-opacity`, `:body-bg-img-interval`, paused when hidden or under reduced motion).
  - `:theme :title-badge` (`true` default; deterministic per-permalink icon before article/archive titles, customizable via `:title-badge-icons`).
- **Article metadata & parity:**
  - `:content :edit-link {:repo :branch :dir}` — *Edit this page* link targeting each variant's exact `.<lang>.md` file on GitHub, GitLab (`/-/edit/`), or Bitbucket (`/src/...?mode=edit`); hide per page with `editLink: false`.
  - `:content :history-link` (`true` to inherit from `:edit-link` / `:theme :repo`, or `{:repo :branch :dir}`) — *View history* link targeting each variant's exact commit history on GitHub (`/commits/<branch>/<path>`), GitLab (`/-/commits/`), or Bitbucket (`/history-node/...?at=<branch>`); hide per variant with `historyLink: false`.
  - `:theme :last-updated true` — git commit calendar date (`yyyy-mm-dd`) via a single `git log` pass (requires full history in CI: `actions/checkout` with `fetch-depth: 0`; shallow clones warn and omit dates).
  - `:theme :update-bar {:show-to-article true :more-article nil}` — 3 newest articles + *More →* footer block.
  - Front matter `pageClass` — appends validated CSS class names to `<body>`.
- **Chroma syntax highlighting & configurable code font (`:highlight` / `:theme :code-font`):** Highlighting is enabled by default (`:provider :chroma`, `:style "github"`, `:dark-style "github-dark"`, `:line-numbers true`, `:copy-button true`), supporting fence ranges (`` ```clojure{1,3-5} ``) and per-block `:no-line-numbers` / `:line-numbers` with pure CSS-counter line numbers (never copied or indexed). Disable with `--no-highlight` or `:highlight {:provider :none}`.
  - **Default & custom monospace font (`:code-font`):** Code blocks, inline `code`, `kbd`, `samp`, and inner Chroma token spans across all 10 locales and all 7 theme presets default to `--fontMono` (`"Cascadia Code", "Cascadia Mono", ui-monospace, ...`) with zero extra CSS or font bytes shipped. Set `:code-font` under `:theme` or `:highlight` (`:theme :code-font` wins if both are set) to a font name/stack string (`"Fira Code"`) or a map (`{:family "Fira Code" :src "assets/fonts/FiraCode-VF.woff2" :weight "300 700" :ligatures true}` or `:stylesheet "https://..."`). Local `:src` font files are validated inside `site-dir`, exported under `clogem/fonts/code/`, and fingerprinted in external `clogem/css/code-font.css?v=<sha8>` with zero inline `<style>` tags.
  - **Sticky code line numbers (`:sticky-line-numbers`):** Set `:sticky-line-numbers true` under `:highlight` (or `:theme`), or override per Markdown file in front matter (`sticky-line-numbers: true|false`, `stickyLineNumbers: true|false`, or `highlight: {sticky-line-numbers: ...}`), to keep the pure-CSS line-number gutter pinned at the left edge while scrolling wide code blocks horizontally (`0` bytes of extra JS).
- **Markdown table overflow & sticky left columns (`:markdown :tables` / front matter `tables:`):** Defaults to `{:overflow :scroll :sticky-columns 0}` (zero extra HTML attributes or JS). Set `:overflow :fit` to wrap wide tables inside the prose column without horizontal scrolling, or set `:sticky-columns 1..16` under `:overflow :scroll` (`1` is pure CSS; `2+` ships `js/tables.js` using `adoptedStyleSheets` with zero browser storage) to freeze the leftmost `n` columns. Also accepted under `:theme :tables` and overridable per page via front matter `tables: fit`, `tables: scroll`, or `tables: {overflow: scroll, sticky-columns: 2}` (`stickyColumns` accepted).
- **Pagefind & cross-language search (`:search`):** `:search {:provider :pagefind}` indexes `<article data-pagefind-body>` into per-language WASM chunks. Adding `:cross-language true` places an opt-in *Search all languages* checkbox inside the search modal (`localStorage['clogem-search-all']`), lazily merging other active languages' indexes via `pagefind.mergeIndex` (`indexWeight: 0.001`) with a language filter dropdown.

---

## 4. Customization Ladder: `:custom-themes`, `overrides/`, `:html-modules` & `:static-dir`

### 4.1 Switchable Custom Themes, Additive CSS & Theme Ejection

1. **Switchable user themes (`:theme :custom-themes` + `themes/<id>.css`):** Author named stylesheets scoped to `[data-theme="<id>"]` so readers can preview or switch between visual themes via `:preset`, `:presets`, or `?theme=<id>` (see [`../doc/content/01.Guide/50.custom-themes.md`](../doc/content/01.Guide/50.custom-themes.md)).
2. **Global additive stylesheet (`overrides/custom.css`):** Place site-wide CSS tokens or rules that should apply across *all* presets in `overrides/custom.css`. It ships as `dist/clogem/overrides/custom.css?v=<sha256-8>`, is linked **after** all built-in, preset, custom-theme, and Pagefind stylesheets, and hot-swaps in `bb dev` without a page reload.
3. **Asset & template ejection (`bb theme`):**
   - `bb theme list` — lists all ejectable CSS, JS, font, `icons.svg`, and Hiccup template targets (`layout`, `page`, `home`, `indexes`, `catalogue`, `identity`, `modules`, `parity`, `icons`).
   - `bb theme eject <target>` — copies the built-in file into `overrides/`, where it shadows the built-in at build time and reloads automatically in `bb dev`.
   - `bb theme status` — compares ejected files in `overrides/` against the generator's current built-in versions.

### 4.2 Raw HTML Slots (`:theme :html-modules`)

`:theme :html-modules` injects owner-authored HTML (plain string or per-language map; `""` suppresses a language; `{{base}}` expands to `:site :base`) into 7 body slots plus `<head>`:

| Slot Key | Placement |
| --- | --- |
| `:home-sidebar-b` | Bottom card of the homepage right bar (omitted when `hideRightBar: true`) |
| `:sidebar-t`, `:sidebar-b` | Inside `aside.clogem-sidebar`, directly above and below the sidebar navigation tree |
| `:page-t` | Above article prose (or below the card grid on `Catalogue` pages) |
| `:page-b` | Directly below article prose, above the edit link |
| `:window-lb`, `:window-rb` | Fixed corner widgets (≤ 200 × 400 px, shown > 60rem / 960 px, closable with JS; omitted on `404.html`) |
| `:head-extra` | Appended to `<head>` (`<link>`, `<meta>`, `<script>`, `<style>`, `<noscript>`, `<template>`, and comments only; validated with an HTML state machine so body tags, `<title>`, `<base>`, or unclosed `<script>` blocks warn and are dropped) |

`:page-t-show-mode` and `:page-b-show-mode` accept `:all` *(default)*, `:article` (pages without `article: false` or `pageComponent`), or `:custom` (catalogues and `article: false` pages). Body slots carry `data-pagefind-ignore` and sideways overflow clipping.

> [!CAUTION]
> **Raw HTML Trust Model:** Values in `:theme :html-modules` and `:theme :footer :copyright-info` are **trusted owner code and injected unescaped**. Never paste untrusted third-party HTML or user input into `site.edn`.

### 4.3 Static Root Directory (`:content :static-dir`), `404.html`, Verification & IndexNow

- **Static root files (`:content :static-dir "public"`):** Copies files byte-for-byte (dotfiles like `.nojekyll` and `.well-known/security.txt` included) to the output root (`dist/`).
  - **Skipped automatically:** `.git`, editor/OS temp files (`*.swp`, `*~`, `.#*`, `#*#`, `*.tmp`, `4913`, `.DS_Store`, `Thumbs.db`, `desktop.ini`), and symlinks pointing outside the site directory or into `.git` (with a warning).
  - **Hard-error collision guard:** Any static file that would overwrite a generated HTML page, `feed.xml`, `sitemap.xml`, `robots.txt` (use `assets/robots.txt` to customize `robots.txt`), or paths under `clogem/`, `assets/`, or `pagefind/` fails `bb doctor` and `bb build` before writing. **Exception:** a static `404.html` cleanly replaces the generated multilingual `dist/404.html`.
- **Search-console meta verification:**
  ```clojure
  :seo {:verification {:google "abc123..."          ; <meta name="google-site-verification">
                       :bing   ["1A2B..." "3C4D..."]} ; <meta name="msvalidate.01">
        :indexnow     {:enabled true :key "your-8-to-128-char-key"}}
  ```
- **IndexNow submission (`bb indexnow`):** Place `<key>.txt` containing the key inside `:content :static-dir`, build the site, and run `bb indexnow` (`--dry-run` to preview) to validate `<static-dir>/<key>.txt` and POST all URLs from `sitemap.xml`.

---

## 5. Content-Security-Policy (CSP), Analytics & Privacy

### 5.1 Inline Script Hash & Per-Feature CSP Directives

Every generated page contains **exactly one inline `<script>`** in `<head>` — the 551-byte FOUC-free colour-mode initializer — and it is byte-identical across every page of the site, so a single SHA-256 hash covers a strict CSP:

```http
script-src 'self' 'sha256-aykGrfu05czJ6oIj+Xn+Qrjxa7JG8hF3RGl0W0liGmw='
```

If a host omits that hash under `script-src 'self'`, `js/mode.js` (same-origin) detects the missing `data-mode` attribute and applies the stored colour mode one frame after load. All other theme scripts (`js/mode.js`, `js/nav.js`, `js/tables.js`, `js/toc.js`, `js/code.js`, `js/lang.js`, `js/search.js`, `js/search-all.js`, `js/comments.js`, `js/bodybg.js`, `js/window.js`, `js/analytics.js`) are external same-origin files; JSON config blocks use `<script type="application/json">`, which CSP does not execute.

Add directives only for the optional features your site enables:

| Feature / Option | Additional CSP Directives Required |
| --- | --- |
| **Baseline theme + Chroma copy button** (incl. self-hosted `:code-font {:src "assets/fonts/..."}`) | `default-src 'self'; script-src 'self' 'sha256-aykGrfu05czJ6oIj+Xn+Qrjxa7JG8hF3RGl0W0liGmw='; style-src 'self'; img-src 'self'; font-src 'self'` |
| **External CDN `:code-font`** (`:stylesheet "https://..."` / remote `:src`) | Add the CDN origin to `style-src` (for `:stylesheet`) and `font-src` |
| **Pagefind search** (`:search {:provider :pagefind}`, incl. `:cross-language true`) | `script-src 'wasm-unsafe-eval'`; `worker-src 'self'`; `connect-src 'self'` |
| **giscus comments** (`:comments {:provider :giscus}`) | `script-src https://giscus.app`; `frame-src https://giscus.app`; `style-src https://giscus.app` *(client.js injects `default.css` into `<head>`)* |
| **Immediate bare-URL language redirect** (`:i18n {:preference :redirect}`) | Adds a second per-page inline redirect `<script>` in `<head>` (requires its SHA-256 hash or `'unsafe-inline'`; default `:banner` adds none) |
| **Custom CSS `bannerBg` / `data:` images / `:html-modules`** | `style-src-attr 'unsafe-inline'` for `bannerBg: "background: …"`; `img-src data:` for `data:image/…` URIs; custom hashes/origins for owner `<script>`/`<style>` in `:html-modules` |
| **Analytics — GA4** (`:analytics {:provider :ga4}`) | `script-src https://www.googletagmanager.com`; `img-src https://www.googletagmanager.com https://*.google-analytics.com`; `connect-src https://www.googletagmanager.com https://*.google-analytics.com https://*.google.com` |
| **Analytics — Plausible** (`:analytics {:provider :plausible}`) | `https://plausible.io` (or custom `:src` origin) in `script-src` and `connect-src` |
| **Analytics — Umami Cloud** (`:analytics {:provider :umami}`) | `script-src https://cloud.umami.is`; `connect-src https://gateway.umami.is` (or self-hosted `:src` origin) |

### 5.2 Analytics Safeguards (`:analytics`)

Analytics defaults to `:none` (zero analytics markup or scripts emitted). When `:ga4`, `:plausible` (new `:src` + `:init` or legacy `:domain`), or `:umami` (`:website-id`) is configured, the theme links same-origin `js/analytics.js`, which enforces three privacy guards before loading any third-party script:

1. **Never in `bb dev`:** `bb dev` omits `js/analytics.js` completely.
2. **Exact production host match:** The provider script loads **only** when `window.location.hostname` matches the host of `:site :url` — `localhost`, `bb serve`, staging previews, and repository forks never record hits.
3. **DNT & Global Privacy Control respected by default:** When `:respect-dnt` is `true` *(default)*, browsers sending ` navigator.doNotTrack === "1"` or `navigator.globalPrivacyControl === true` load nothing.
4. **GA4 Consent Mode v2:** Setting `:consent-default :denied` starts GA4 with all storage categories denied until your own consent UI calls `gtag('consent', 'update', {analytics_storage: 'granted'})`. Plausible and Umami are cookieless by design.

### 5.3 Browser Storage Inventory & Personal Data Note

A built `clogem-press` site makes **zero third-party network requests** unless the site owner explicitly enables `:comments`, `:analytics`, or external `https://` media, sets **zero cookies** of its own, and stores at most **four reader-initiated keys** in `localStorage` (every read/write wrapped in `try/catch` so blocked storage degrades cleanly):

| `localStorage` Key | Written When | Purpose |
| --- | --- | --- |
| `clogem-mode` | Reader picks a colour mode in the navbar toggle | Remembers `auto`, `light`, `dark`, or `read` across visits |
| `clogem-lang` | Reader picks a site UI language in `.clogem-langs` | Remembers preferred site UI language (never seeded from `navigator.languages`; untouched by `.clogem-article-langs`) |
| `clogem-banner-dismissed` | Reader dismisses an *"Also available in …"* notice | Remembers up to 100 dismissed bare paths |
| `clogem-search-all` | Reader ticks *Search all languages* (only when `:search {:cross-language true}`) | Remembers `"1"` so cross-language search stays active across pages |

**Personal data & legal note:** Whether an analytics configuration requires visitor consent is the site owner's responsibility, not the generator's. Under Singapore's Personal Data Protection Act (PDPA), the PDPC's *Advisory Guidelines on the PDPA for Selected Topics* (revised May 2024) address cookies at ¶7.7, note at ¶7.12 that an individual's failure to configure browser settings does not constitute blanket consent, and place compliance obligations at ¶7.13 on the organization collecting personal data (directly or through data intermediaries). *This is technical documentation, not legal advice.*

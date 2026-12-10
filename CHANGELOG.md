# Changelog

All notable changes to `clogem-press` are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html). For the complete,
unabridged per-task engineering logs, fix-round postmortems, and test-by-test inventories, see
[`history/changelog-archive.md`](history/changelog-archive.md).

---

## [Unreleased]

### Added

- **10 built-in UI languages & configurable active subset (`langs.edn`):**
  - Expanded built-in UI locales from 5 to **10 languages**: English (`:en`), Traditional Chinese
    (`:zh-Hant`), Simplified Chinese (`:zh-Hans`), French (`:fr`), German (`:de`), Spanish (`:es`),
    Portuguese (`:pt`), Italian (`:it`), Malay (`:ms`), and Tamil (`:ta`).
  - Added `langs.edn` (vector `[:en :zh-Hant]` or map `{:enabled […]}`) and `site.edn`
    `:langs {:enabled […] :file "langs.edn"}` to choose active languages and exact dropdown /
    fallback ordering; unlisted built-in locales and their `.md` / `i18n/<lang>.edn` files are
    ignored automatically.
- **Decoupled Site UI language vs. Article Content language:**
  - Added external `.clogem-article-langs` switcher (desktop right-hand rail and mobile inline bar
    outside `<article>`) that swaps article prose, TOC, edit link, code-copy bindings, and
    `?variant=<lang>` URL state in place without altering site UI chrome or overwriting
    `localStorage['clogem-lang']`.
  - Added dual-language switcher labels (`:lang/names` and `:lang/gloss` — half-width `" ({{name}})"`
    such as `简体中文 (Simplified Chinese)` on English pages and full-width `"（{{name}}）"` such as
    `English（英文）` and `தமிழ்（淡米尔文/⁠泰米尔文）` on Chinese pages) with `bb doctor` validation.
- **External static HTML & online CV mounting (`:static-pages`):**
  - Mount standalone HTML CVs or pre-built third-party static bundles at either a clean subpath
    prefix (`:prefix "cv~/"` or `"cv/"`) or root hash route (`:prefix "#/"`), with automatic root-relative
    asset path rewriting (`:rewrite-paths true`), collision validation, and localized navbar /
    blogger jump buttons (`:label`, `:position`).
  - Works seamlessly across `bb dev`, `bb serve`, `bb build`, `bb release`, and GitHub Actions
    Pages deployments.
- **Four `vuepress-theme-vdoing` morphology parity & `bb showcase`:**
  - Symmetric widescreen layout centering and parity polish across all four emergent site
    morphologies (`kb-blog`, `blog-only`, `kb-only`, and `docs-site`).
  - Added `bb showcase` (`--dir`, `--port`, `--no-build`) to build and serve multiple showcase
    sites concurrently on sequential local ports (`4001`, `4002`, …).
- **Authoring, migration, theme ejection & release CLI (`Phase 5`):**
  - `bb release` (`--to <dir>` / `CLOGEM_RELEASE_DIR`, `--dry-run`): builds in isolated staging,
    enforces target directory safety guards, strips internal build markers, and publishes clean
    static files locally.
  - `bb new` & `bb edit-fm`: scaffolds numbered articles (gap-of-10), `_posts/`, and permalink-sharing
    language variants, and surgically batch-edits front matter across globs without reformatting YAML.
  - `bb migrate`: imports existing `vuepress-theme-vdoing` repositories, preserving 6- and 16-char
    permalinks, generating `site.edn`, auditing deferred/dropped keys, and printing giscus strict-mode
    SHA-1 markers.
  - `bb theme` (`list`, `eject <target>`, `status`): shadows built-in CSS, JS, `icons.svg`, or Hiccup
    template namespaces under `overrides/` while keeping `overrides/custom.css` additive.
  - `bb indexnow`: validates `:seo :indexnow` and `<static-dir>/<key>.txt`, then submits built
    `sitemap.xml` URLs to IndexNow.
  - Expanded `bb doctor` with case-only permalink collision errors, dangling/cyclic tombstone
    warnings, and advisory `info:` checks; added dogfooded `doc/` site (`:base "/clogem-press/"`),
    `.github/workflows/pages.yml`, and `.github/workflows/release.yml`.

### Changed

- **Documentation & archival architecture:** Distilled root [`README.md`](README.md), present-tense
  [`DESIGN.md`](DESIGN.md), and [`CHANGELOG.md`](CHANGELOG.md); extracted operational manuals to
  [`docs/configuration-and-security.md`](docs/configuration-and-security.md) and
  [`support/README.md`](support/README.md); preserved 100% of historical design chronicles,
  empirical benchmarks, and task logs under [`history/`](history/README.md).
- **Language menu ordering, `:lang/gloss` & responsive layout:**
  - The current page language now heads `.clogem-langs` (and the Clogem Support page's `<details>`
    menu, **180,171 bytes** in all across its five pages) in its native `:label` alone above a light
    divider (`.clogem-langs__current`), with remaining languages in `langs.edn` / `:langs :priority` order.
  - Switcher links render `<span lang="…">` on the native `:label` only (rather than `a[lang]`),
    format gloss brackets via page-language `:lang/gloss` (`word-break: keep-all` plus U+2060 word
    joiner after `/` in `淡米尔文/泰米尔文`), stack one item per row at `≤ 50rem`, and place the
    cross-language search filter on its own row at `≤ 640 px`.

### Fixed

- **Native Windows compatibility:** Normalized `\` → `/` path separators, Win32 `a/.` symlink
  checks, NTFS `file-key` watcher fallbacks, missing-binary `ExceptionInfo` handling, CRLF support
  page hashing, and `.exe` test stubs.
- **Build & search edge cases:** Resolved symlinked output-root stale-HTML sweeps, portable two-step
  case-only permalink directory renames (`fix-dir-case!`), staged concurrent Pagefind runs
  (`.pagefind-staging-<tag>`), and blank/non-string locale `:label` fallbacks.

### Upgrading

- Sites using custom CSS or JS targeting `a[lang]` in language switchers should switch to
  `a[hreflang]` or `a[data-clogem-lang]` / `a[data-article-lang]`.
- To restrict a site away from the 10 built-in languages, add a `langs.edn` vector (for example
  `[:en :zh-Hant :zh-Hans]`) beside `site.edn`.

### Needs native review

- Newly added UI string tables and `:lang/names` glosses for Malay (`ms.edn`), Tamil (`ta.edn`),
  and regional Chinese script glosses (`zh-Hans` vs. `zh-Hant`).

> Full per-task audit trail: [`history/changelog-archive.md`](history/changelog-archive.md)

---

## [0.3.0] — Phase 4: Theme Polish, Accessibility & Full `vdoing` Audit

### Added

- **Accessible colour modes & page styles:** Four WCAG-AA modes (`:auto`, `:light`, `:dark`,
  `:read`, ≥ 4.5:1 text/accent contrast, ≥ 3:1 `:focus-visible` rings) stamped on `<html>` via a
  hash-pinned 551-byte FOUC-free `<head>` script, keyboard-accessible navbar disclosure menu, print
  stylesheet, `:card` / `:line` page styles, and `:content-bg-style` (`1`–`6`) patterns.
- **Chroma syntax highlighting (on by default):** Build-time highlighting across 297 languages
  (`github` / `github-dark` `--hl-*` CSS variables), CSS-counter line numbers, `{1,3-5}` line
  highlights, and clipboard copy buttons (`--no-highlight` or `:provider :none` disables).
- **Responsive navbar, mobile drawer & page chrome:** Single-row `3.6rem` sticky navbar with
  dynamic `--navbarMeasured` jump offsets, `<details>` mobile drawer (`≤ 50rem`) moving the sidebar
  on narrow screens, desktop sidebar collapse button, `:right-menu-bar`, fixed edge `:page-button`
  chevrons (`≥ 84rem`), `:prev-links`/`:next-links`, `:back-to-top`, `:logo`, and `:repo` link.
- **Blog identity, `htmlModules` & article parity:** `:blogger` profile card, `:social` links backed
  by a custom minimal SVG sprite (`dist/clogem/icons.svg` from vendored Lucide / Simple Icons /
  Tabler), `:footer`, home hero banner, rotating `:body-bg-img`, deterministic `:title-badge`, 7
  trusted `:html-modules` body slots + HTML-parsed `:head-extra`, forge-aware `:edit-link`, single-pass
  git `:last-updated`, `:update-bar`, `pageClass`, and generated `dist/404.html`.
- **Cross-language search, static root & analytics:** Opt-in `:search {:cross-language true}`
  checkbox merging secondary Pagefind indexes lazily (`indexWeight: 0.001`) with a language filter;
  `:content :static-dir` root copying with collision checks; `:seo :verification` meta tags;
  `bb fetch-tool --tool pagefind|chroma|fswatcher`; and `CLOGEM_JOBS` parallel rendering.
- **Complete `vuepress-theme-vdoing` 1.12.9 key audit:** Every `themeConfig` and front-matter key is
  verified in CI (`clogem.release-test`) as implemented, deferred, or removed, with actionable
  `bb doctor` warnings for unknown, camelCase, deferred, or dropped keys.
- **Standalone Clogem Support page (`support/`):** Zero-JS, five-language product support page
  (`en`, `zh-Hant`, `zh-Hans`, `pt-BR`, `es-ES` — **178,503 bytes** in all, each within 64 KB) with
  subsetted SIL OFL 1.1 LXGW WenKai WOFF2 fonts and two-job SSH deploy-key workflow; see
  [`support/README.md`](support/README.md).

### Changed

- **Atomic in-memory builds & resilient `bb dev`:** Pages and assets render/read in memory before
  atomic temp-file writes, leaving `dist/` and `permalinks.edn` untouched on render errors and
  ~4.8× faster on 300-article trees. `bb dev` binds `127.0.0.1:1888` (`http://localhost:1888/`),
  debounces at 100 ms, suppresses self-writes, shows an in-browser build-error overlay, indexes
  Pagefind in the background across 8 retained generations, and dynamically tracks created/replaced
  directories with automatic `--poll` fallback.
- **Output directory markers:** Builds stamp `.clogem-output`; `bb clean` and stale sweeps operate
  only on marked directories without `.git`. Minimum Babashka version raised to `1.13.219`.

### Security

- Single byte-identical inline `mode-script` enables a hash-pinned `script-src` CSP with zero
  `'unsafe-inline'`.
- Loopback `bb dev` and `bb serve` reject unexpected `Host` headers (`403`) against DNS rebinding
  and enforce lexical + canonical path containment.
- `js/analytics.js` (`:ga4`, `:plausible`, `:umami`) never emits in `bb dev`, loads only on the exact
  `:site :url` hostname, honours `DNT` and `GPC` by default, and supports GA4 `:consent-default :denied`.

### Upgrading

- Mode and page-style classes moved from `<body>` to `<html>` (update `body.theme-mode-dark` in
  custom CSS to `.theme-mode-dark`).
- Chroma highlighting is now enabled by default (fetches Chroma 2.27.0 on first build with code
  blocks; pass `--no-highlight` or `:highlight {:provider :none}` for plain `<pre><code>`).
- Planned `0.2.0` keys (`:analytics`, `:content :static-dir`, `:theme :html-modules`) are now live;
  static files colliding with generated build outputs fail fast before writing.

> Full per-task audit trail (`Tasks A`–`G`, `SP.1`–`SP.9`): [`history/changelog-archive.md`](history/changelog-archive.md)

---

## [0.2.0] — Phase 3: Internationalization, Search, SEO & Comments

### Added

- **Multilingual SEO, Atom feeds & sitemap:** Self-referencing `<link rel="canonical">`, reciprocal
  `hreflang` sets + `x-default`, validated `og:locale` (`language_TERRITORY`), per-language Atom
  feeds (`/feed.xml`, `/<lang>/feed.xml`), `/sitemap.xml` with `xhtml:link` alternates, and root
  `/robots.txt`.
- **Pagefind WASM search & `bb fetch-tool`:** Per-language `pagefind_extended` 1.5.2 indexing over
  `<article data-pagefind-body>` only, SHA-256-verified external binary cache, `lang="zh-TW"`
  Traditional UI wiring, and custom Malay search translations.
- **Language preference, notice banner & Tamil typography:** Remembered `localStorage['clogem-lang']`
  choice, `:i18n {:preference :banner | :redirect | :ignore}` on bare URLs, `:i18n :fallback` chain,
  `bb doctor` orphaned-translation & missing-key checks, and optional subsetted SIL OFL 1.1
  Noto Sans Tamil (`:theme {:fonts {:tamil :self-hosted}}`).
- **Shared-thread giscus comments:** `:comments {:provider :giscus}` keyed on `data-mapping="specific"`
  and bare `data-term="/pages/<id>/"` with `data-strict="1"` and build-time `data-lang` validation.

### Fixed

- Excluded article metadata lines and `titleTag` badges from Pagefind excerpts; added stale `.html`
  cleanup on rebuilds; re-verified cached tool stamps on every run with lockfile concurrency protection;
  preserved zoned YAML timestamps in feeds; and percent-encoded non-ASCII article hrefs.

> Full Phase 3 audit trail: [`history/changelog-archive.md`](history/changelog-archive.md)

---

## [0.1.1] — Phase 2 Defect-Fix Round

### Changed

- Sanitized category/tag URL slugs for Windows filenames (`< > : " | ? *` and reserved device names)
  and promoted category/tag slug collisions to build errors.
- Made near-miss language-tag rule (c) case-aware with configured-script anchoring (`01.en-dash.md`
  and `01.MS-Word.md` parse as titles; `01.a.ta-IN.md` and `01.a.ZH-HANT-HK.md` error); restricted
  homepage post excerpts to explicit `<!-- more -->` markers.

### Fixed

- Fixed non-BMP emoji percent-encoding (`%3F%3F`), gated `bb build --no-write` and `index*.md` /
  `@pages/*` YAML parsing before creating `dist/`, typed `:per-page` and `:sidebar-depth`, enforced
  semver precedence on `:generator :min-version`, sorted unpadded dates by value, and applied
  `:category-labels` across sidebars and catalogues.

> Full `0.1.1` audit trail: [`history/changelog-archive.md`](history/changelog-archive.md)

---

## [0.1.0] — Phases 0–2: Foundation & Core `vuepress-theme-vdoing` Parity

### Added

- **Zero-dependency Babashka core (`Phase 0` & `Phase 1`):** `bb.edn` CLI (`build`, `dev`, `serve`,
  `clean`, `doctor`, `fm-fix`, `test`) runnable via `bb --config`, `site.edn` schema & deep-merge
  validator, numbered-directory + language-suffix scanner with near-miss detection, surgical
  front-matter auto-fill, shared-permalink identity model with `permalinks.edn` ledger & tombstones,
  `nextjournal/markdown` AST wrapper, `http-kit` SSE live-reload dev server with probed `fswatcher` /
  `--poll` fallback, and five-language `examples/demo-site`.
- **Core `vdoing` parity (`Phase 2`):** Collapsible `<details>` sidebar trees, identity-deduped
  `/categories/`, `/tags/`, and `/archives/` index pages with pagination, blog homepage (`detailed` /
  `simple` / `none`, `sticky` posts, `features`), breadcrumbs, `ArticleInfo`, prev/next navigation,
  `Catalogue` directory grids, `@pages/` auto-creation, scroll-spy TOC (`js/toc.js`), 8 Markdown
  containers (`note`, `tip`, `warning`, `danger`, `details`, `theorem`, `right`, `center`), and
  YAML `cardList` / `cardImgList` blocks across all four emergent usage modes.

> Full `0.1.0` & `Phase 0/1` audit trail: [`history/changelog-archive.md`](history/changelog-archive.md)

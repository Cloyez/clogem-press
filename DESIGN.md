# clogem-press — Architecture & Technical Specification

**Present-tense design contract for `clogem-press`, a zero-dependency Babashka static site
generator inspired by `vuepress-theme-vdoing`.**

> **Historical & Empirical Archives:** This document specifies **how `clogem-press` works today**.
> All historical `v1` → `v2` → `v2.1` proposal debates, Clojure SSG survey tables, and Phase 1–5
> item-by-item revision chronicles (`§11.1`–`§11.3`) are preserved verbatim in
> [`history/design-chronicle.md`](history/design-chronicle.md). Sandbox benchmarks and vendor
> source verifications (Appendix A) live in [`history/empirical-notes.md`](history/empirical-notes.md),
> backed by thirteen primary reports in [`research/`](research/).

---

## 1. Goals, Emergent Morphologies & Pipeline Architecture

### 1.1 Design Goals & Zero-Dependency Babashka Stack

`clogem-press` reimplements the authoring and navigation conventions of
[`vuepress-theme-vdoing`](https://github.com/xugaoyi/vuepress-theme-vdoing) (v1.12.9) while adding
first-class multilingual publishing, external static bundle mounting, WCAG-AA colour palettes, and
Node-free operations:

1. **File-tree conventions as the authoring API:** Numbered directories define the sidebar hierarchy
   and default categories; surgical front-matter auto-fill mints URL-stable random permalinks inside
   source files so `git mv` never breaks links; `@pages/`, `_posts/`, and `Catalogue` pages power
   systematic multi-dimensional indexing.
2. **Permalink-first multilingual identity:** Every article's identity is its permalink
   (`/pages/xxxxxx/`), shared by all its language variants. Sidebar trees, category/tag/archive
   indexes, `hreflang` alternates, and giscus comment threads key on article identity rather than
   individual files.
3. **Zero external Clojure dependencies (`:deps {}`):** Markdown parsing (`nextjournal.markdown`),
   YAML (`clj-yaml.core`), HTML rendering (`hiccup2.core`), dev/preview HTTP + SSE (`org.httpkit.server`),
   JSON (`cheshire.core`), XML (`clojure.data.xml`), and CLI/FS utilities (`babashka.cli`, `babashka.fs`)
   are all compiled into Babashka (`≥ 1.13.219`). Full-text WASM search (**Pagefind**) and build-time
   syntax highlighting (**Chroma**) run as SHA-256-pinned standalone binaries cached outside the site.
4. **Static HTML + progressive enhancement:** Pages ship pre-rendered semantic HTML and CSS custom
   properties with small, deferred, same-origin vanilla JS enhancers and a single hash-pinned inline
   `<head>` colour-mode script.

### 1.2 Four Emergent Site Morphologies

`vuepress-theme-vdoing`'s four usage modes are not a theme switch; they emerge directly from which
content directories, `content/index.md` front-matter keys, and `site.edn` flags a site enables:

| Morphology | Content Tree | `content/index.md` Front Matter | `site.edn` Configuration | Resulting Surface |
| --- | --- | --- | --- | --- |
| **KB + Blog** (`kb-blog`) | Numbered dirs (`01.Guide/…`), `00.Catalogue/…`, `_posts/`, `@pages/` | `home: true`, `postList: detailed`, optional hero banner & `features` | `:category true :tag true :archive true`, `:blogger {…}` | Structured book-style sidebars for KB trees + paginated blog home with right-hand blogger/category/tag rail. |
| **Blog-only** (`blog-only`) | `_posts/` and `@pages/` (no numbered dirs) | `home: true`, `postList: detailed` or `simple` | `:category true :tag true :archive true`, `:blogger {…}` | Chronological + sticky post stream, category/tag filter bars, and year/month archives; no directory sidebar. |
| **KB-only** (`kb-only`) | Numbered dirs (`01.Notes/…`) and `00.Catalogue/…` (no `_posts/`) | `home: true`, `postList: simple` or `none`, `features: […]` | `:category true :tag true :archive false`, `:right-menu-bar true` | Structured knowledge base with directory catalogues, breadcrumbs, right-hand TOC, and category/tag cross-cuts. |
| **Docs site** (`docs-site`) | Numbered dirs (`01.Getting-Started/…`, `02.Reference/…`) | `home: true`, `postList: none`, `hideRightBar: true`, hero CTA + `features` | `:category false :tag false :archive false`, `:page-style :line` | Clean product/library documentation site with landing hero, feature grid, collapsible sidebar, TOC, and Pagefind search. |

### 1.3 Repository Seam & Source Layout

`clogem-press` separates the **generator repository** (`clogem-press`) from **content repositories**
(such as `EchoJustus.github.io` or `docs/`). Content sites invoke the generator via
`bb --config /path/to/clogem-press/bb.edn <task>`: Babashka resolves `:paths` (`["src" "test" "support"]`)
against `clogem-press/bb.edn` while keeping the content directory as `user.dir`.

- **Authoritative generator pin (`D-14`):** Content CI checks out `EchoJustus/clogem-press` at an
  explicit Git tag or SHA (`ref: v0.3.0`). `site.edn` carries no `:ref`; instead, optional
  `:generator {:min-version "0.3.0"}` asserts a semver compatibility floor (pre-releases sort below
  their release) against `src/clogem/version.edn` and hard-fails on version skew.
- **Core namespaces (`src/clogem/`):**
  - `cli.clj` — `babashka.cli` task entry points (`:org.babashka/cli` var metadata), two-pass build
    orchestration, unknown-option warnings, and `--help` formatting.
  - `config.clj` — deep-merge (`defaults < langs.edn < site.edn < CLI`), schema & `vdoing-keys`
    diagnostics, locale validation, and output-path safety guards.
  - `scan.clj` — numbered-directory walker, active language-suffix stripping, near-miss tag error
    detection, and identity-scoped duplicate-number checks.
  - `frontmatter.clj` — `---` splitter, YAML/EDN parser, and surgical missing-key inserter.
  - `model.clj` — immutable site model: identity groups, primary-variant resolution, sidebar trees,
    `:categories`/`:tags`/`:archives`/`:posts`/`:sticky`/`:catalogue` indexes, `permalinks.edn`
    ledger & tombstones, and `doctor` structural checks.
  - `i18n.clj` — theme + site `i18n/<lang>.edn` deep-merge, fallback chain, `{{var}}` interpolation,
    and `:lang/names` dual-label formatting.
  - `markdown.clj`, `math.clj` & `highlight.clj` — container pre-pass (`::: tip`, `cardList`,
    `cardImgList`, plus plugin `:containers`), configurable `:markdown` typography & syntax
    extensions (autolinks, GitHub `> [!NOTE]`…`[!CAUTION]` alerts, `H~2~O` / `X^2^` / `==mark==`,
    smart punctuation, `:breaks`, `:indent-first-line`), built-in self-hosted KaTeX math
    (`:markdown :math`), `nextjournal.markdown` AST transforms (`[[wikilinks]]`, raw HTML
    passthrough, heading slug whitespace repair, `$withBase` & same-language permalink link
    rewriting), and Chroma worker pool (`:wrap-lines`, `:default-lang`).
  - `plugins.clj` — Plugin API v1 runtime (`:ns` classpath & zero-deps local `:path` discovery,
    `:opts` validation, per-page `*page-collector*`, `:containers` / `:code-fences` /
    `:ast-renderers` / `:page-transform` dispatch, isolated `<out>/clogem/plugins/<slug>/`
    multi-file/WASM/font bundling, and SHA-256 cached downloads).
  - `render.clj`, `assets.clj`, `pages.clj`, `theme_ops.clj` & `theme/*.clj` — `{uri -> hiccup-fn}`
    page-map assembly, parallel in-memory rendering, `?v=<sha256-8>` asset fingerprinting, `overrides/`
    ejection/shadowing, `:static-dir` & `:static-pages` mounting, and atomic file export.
  - `seo.clj`, `feed.clj` & `indexnow.clj` — canonical/`hreflang`/`og:locale` tags, per-language
    Atom feeds, `sitemap.xml`, `robots.txt`, and IndexNow batch submission.
  - `tools.clj` & `search.clj` — SHA-256-verified binary/bundle downloader & cache (`pagefind`,
    `chroma`, `fswatcher`, `katex`) and staged Pagefind indexing.
  - `dev.clj`, `showcase.clj`, `scaffold.clj`, `migrate.clj`, `publish.clj`, `gitlog.clj`, `diag.clj`,
    `sprite.clj` & `util.clj` — live-reload server, multi-site previewer, `bb new`/`edit-fm`, vdoing
    importer, `bb release`, single-pass git last-updated dates, diagnostics, and custom SVG sprite builder.

### 1.4 End-to-End Build Pipeline

```mermaid
flowchart LR
    A["load-config\n(site.edn + langs.edn)"] --> B["scan\n(numbered tree + lang suffixes)"]
    B --> C["frontmatter\n(surgical auto-fill)"]
    C --> D["model\n(identity groups + indexes)"]
    D --> E["render in memory\n(Markdown AST + Chroma + Hiccup)"]
    E --> F["assets & static-pages\n(?v= hashes + path rewrite)"]
    F --> G["atomic write\n(temp+rename + stale sweep)"]
    G --> H["search\n(staged Pagefind WASM)"]
    H --> I["publish\n(bb release / Pages artifact)"]
```

**Pipeline safety invariants (`D-P2-12`, `D-P4-11`):**
1. **Pass 1 (Normalization, skipped under `--no-write`):** Scans and analyses the tree; any config
   or content error aborts **before** mutating a single `.md` file or creating `@pages/` stubs.
2. **Pass 2 (Gated Analysis & Output Collision Check):** Re-analyses the normalized tree (including
   `content/index*.md` and `@pages/*`) and runs `check-output-collisions!` across all generated URIs,
   `assets/`, `:static-dir`, and `:static-pages`. Any error exits `1` before touching `dist/` or
   `permalinks.edn`.
3. **Parallel In-Memory Render Before Disk Write:** Every HTML page, feed, sitemap, and sprite is
   rendered in memory across a bounded thread pool (`CLOGEM_JOBS`, default processor count), and
   every site asset is read and hashed, before a single output file is written. Any render exception
   or unreadable asset leaves an existing `dist/` and `permalinks.edn` completely untouched.
4. **Atomic Byte-Diff Writes & Scoped Sweeps:** Each output file writes via `.clogem-tmp-<pid>-<ns>`
   and atomic rename (with bounded Windows lock retries and in-place fallback), skipping files whose
   bytes are unchanged. `dist/` is stamped with `.clogem-output`; stale `.html` and `dist/clogem/*`
   sweeps run **only** in directories previously marked by `.clogem-output`. `permalinks.edn` is
   updated only after `dist/` writes succeed.

---

## 2. Content Model, Filename Grammar & Permalink Identity

### 2.1 Directory Hierarchy & Special Roots

Scanning walks `:content :dir` (`"content"` by default), excluding dotfiles and four special roots:

- **Numbered knowledge-base directories:** Level 1 directories may be numbered or unnumbered
  (`01.Guide`, `00.Catalogue`); levels 2 and 3 require numeric prefixes (`10.Basics`); level 4 holds
  files only (`bb doctor` warns on deeper nesting). Directory order is `parseInt` before the first
  `.`; directory title (and category segment) is everything after the first `.`. Directories are
  **never** language-suffixed.
- **`content/_posts/`:** Unnumbered blog posts (optionally nested in category subfolders; root posts
  default to `:content :category-text`, `"Notes"`). Sorted newest-first by normalized value of `date`
  (with `sticky` rank leading on the homepage). Posts render without a directory sidebar.
- **`content/@pages/`:** Optional source files (`categoriesPage.md`, `tagsPage.md`, `archivesPage.md`,
  plus localized `.<lang>.md` siblings) auto-created when `:category`, `:tag`, or `:archive` is `true`
  and `--no-write` is off. Their front-matter `permalink:` sets the index root and their Markdown
  body renders above the generated index.
- **`content/index.md` (`index.<lang>.md`):** Per-language homepages; list options (`postList`,
  `simplePostListLength`, `hideRightBar`) inherit from the default homepage unless overridden.
- **`Catalogue` pages:** Any page whose primary variant sets
  `pageComponent: {name: Catalogue, data: {path: "01.Guide"}}` (or vdoing's `data.key`; `data.path`
  wins when non-blank) renders a recursive card/section outline of that numbered subtree instead of
  its Markdown body and registers in `:catalogue {"/01.Guide" "/pages/xyz/"}` for breadcrumb links.

### 2.2 Filename Parsing Grammar & Near-Miss Detection

To support sibling translations (`02.conventions.zh-Hant.md`) without breaking filenames containing
dots (`01.Vue.js.md`) or hyphens (`02.api-design.md`), `scan.clj` parses numbered files as follows:

```text
segs ← split(filename, ".")
last(segs) must be "md"                        ; else warn + skip
body ← segs[0 .. n-2]                          ; drop ".md"

if (count(body) ≥ 2) and (lower(last(body)) ∈ lower(knownbuilt-in ∪ configured :langs codes)):
    if canonical(last(body)) ∉ active :langs:
        IGNORE file                            ; disabled locale (§3.2)
    lang ← configured canonical keyword        ; e.g. "zh-hant" → :zh-Hant
    body ← drop-last(body)
else if near-miss-lang-tag?(last(body)):
    ERROR with "did you mean …?" suggestion
else:
    lang ← site :langs :default

order ← parseInt(first(body))                  ; NaN or < 0 → warn + skip (level ≥ 2)
title ← join(rest(body), ".")                  ; "" → warn + skip
```

**Near-miss detection rules (`D-P2-14`):** A final dot-segment not matching a configured locale is a
hard **error** iff **any** of:
- **(a) Confusable code:** Lowercased, it matches a locale confusable (`zh`, `zh-cn`, `zh-tw`,
  `zh-hk`, `en-us`, `en-gb`, `pt-br`, `es-es`, etc.) for an active language.
- **(b) Single-edit hyphenated typo:** Lowercased, its Damerau-Levenshtein distance to an active
  locale code is `≤ 1` **and** either the segment or that locale code contains a hyphen (`zh-hanz`,
  `zh-han`, `zhhans`, `zh_Hans`, `ta-`). Requiring a hyphen prevents `01.Vue.js.md` (`js` vs `ms`)
  from false-positiving.
- **(c) BCP-47 primary + script/region shape:** Preserving original case, either:
  1. The primary subtag is lower-case `[a-z]{2,3}` matching an active primary (`en`, `zh`, `fr`, `de`,
     `es`, `pt`, `it`, `ms`, `ta`) and all remaining subtags are Title-case 4-letter scripts (`Hanz`),
     UPPERCASE 2-letter or 3-digit regions (`IN`, `001`), or ≤ 2-edit 4-letter typos of a configured
     script for that primary (`hsna` → `Hans`);
  2. A configured script (or ≤ 2-edit typo of it) anchors the tag in **any** case (`zh-hant-hk`,
     `ZH-HANT-HK`, `Zh-Hant-HK`, `ZH-HSNA`); or
  3. The entire segment is **ALL-CAPS** with an active primary followed solely by UPPERCASE 2-letter
     or 3-digit regions (`EN-NZ`, `MS-BN`, `TA-MY`). Title-case words after an uppercase primary do
     not match, keeping `01.MS-Word.md` a valid title (accepted trade-off: all-caps `01.TA-DA.md`
     errors, whereas `ta-da` and `Ta-Da` parse as titles).

Worked examples (verified row-for-row by `test/clogem/scan_test.clj`, assuming active `:en :zh-Hans :zh-Hant :ms :ta`):

| Filename | order | title | lang |
| --- | --- | --- | --- |
| `01.article.md` | 1 | `article` | `:en` (site default) |
| `01.Vue.js 入门.md` | 1 | `Vue.js 入门` | `:en` |
| `01.Vue.js.md` | 1 | `Vue.js` | `:en` (`js` ∉ `:langs`) |
| `hello.md` (unnumbered, level ≥ 2) | — | — | skipped with warning |
| `01.article.zh-Hans.md` | 1 | `article` | `:zh-Hans` |
| `10.article.ZH-HANS.md` | 10 | `article` | `:zh-Hans` (canonicalized) |
| `01.article.zh-Hanz.md` | — | — | **error**: did you mean `zh-Hans`? |
| `02.api-design.md` | 2 | `api-design` | `:en` (hyphenated word, not tag) |
| `03.my-notes.md` | 3 | `my-notes` | `:en` |
| `05.re-frame.md` | 5 | `re-frame` | `:en` |
| `01.en-passant.md` | 1 | `en-passant` | `:en` |
| `01.en-dash.md` | 1 | `en-dash` | `:en` (lowercase `dash` ≠ script/region) |
| `01.ta-da.md` | 1 | `ta-da` | `:en` (lowercase `da` ≠ UPPERCASE region) |
| `01.article.en-us.md` | — | — | **error**: did you mean `en`? (confusable) |
| `01.article.ta-IN.md` | — | — | **error**: did you mean `ta`? (primary + region) |
| `01.article.zh-han.md` | — | — | **error**: did you mean `zh-Hans`? (distance 1) |
| `01.article.zh-hsna.md` | — | — | **error**: did you mean `zh-Hans`? (script typo) |
| `01.article.zh-hant-hk.md` | — | — | **error**: did you mean `zh-Hant`? (script anchor) |
| `01.article.ZH-HANT-HK.md` | — | — | **error**: did you mean `zh-Hant`? (script anchor) |
| `01.article.ZH-HSNA.md` | — | — | **error**: did you mean `zh-Hans`? (script typo anchor) |
| `01.article.EN-NZ.md` | — | — | **error**: did you mean `en`? (ALL-CAPS primary + region) |
| `01.MS-Word.md` | 1 | `MS-Word` | `:en` (Title-case word after uppercase primary) |

**Identity-scoped duplicate-number rule (`D-3`):** Entries in a directory group by `[order, parsed-filename-title]`
(directories group by `order` alone). Multiple files in the same `[order, title]` group are legal
language variants of **one** sidebar entry; two distinct `[order, title]` groups sharing the same
`order` in one directory (or two sibling directories sharing an `order`) fail the build with a hard
collision error naming both paths.

### 2.3 Surgical Front-Matter Auto-Fill & Article Predicate

- **Parsing & surgical write-back:** Files open with YAML (`---`) or EDN (`---` wrapping `{...}`)
  front matter; non-map blocks (scalars, sequences, YAML sets) are rejected as content errors before
  auto-fill runs. When `:content :write-front-matter` is `true` (default; disabled by `--no-write`),
  missing keys (`title`, `date`, `permalink`, `categories`, `tags`, plus `:extend-frontmatter`
  defaults) are **inserted as lines** at the end of the existing front-matter fence without
  reserializing existing keys, comments, quoting, BOM, or CRLF/LF line endings. Manual values are
  never overwritten, making normalization strictly idempotent.
- **The article predicate:** A page group enters `:posts`, `:categories`, `:tags`, `:archives`, Atom
  feeds, and *Recently updated* lists iff its primary variant satisfies:
  `not (pageComponent || article == false || home == true)`.

### 2.4 Permalink Identity, Variant Grouping & `permalinks.edn` Ledger

Two files belong to the same **article identity group** iff they resolve to the same `permalink`:

1. **Implicit grouping (normal case):** Sibling files in the same numbered directory sharing
   `(directory, order, filename-parsed-title)` — never front-matter `title:`, which translations
   localize for display. In `_posts/`, implicit identity is `(post-directory-with-subfolder, full-filename-stem-keeping-YYYY-MM-DD-)`;
   only the display title strips the date prefix.
2. **Explicit grouping (cross-directory escape hatch):** Two files in different locations writing the
   exact same `permalink:` in front matter merge into one group (`bb doctor` warns on path disagreement
   in case it was accidental). Conversely, two files inside **one** implicit `(directory, order, title)`
   group that declare *different* explicit `permalink:` values are a **hard error**.

**Group-level attributes** resolve from the identity group's **primary variant** (the first language
in `:langs :priority` present in `:variants`), ensuring language-invariant index ordering:

| Group Attribute | Authoritative Source | Invariant |
| --- | --- | --- |
| `permalink` | Shared across all variants | New variants inherit the group's permalink during auto-fill; fresh `/pages/<6-hex>/` minted only for brand-new groups. |
| `categories` & sidebar slot | Primary variant's directory path & `order` | Every language displays one sidebar leaf and identical category membership (`doctor` warns if explicit variants live in different folders). |
| `tags` | Set union across all variants | Adding a tag on a translation surfaces the article under that tag without duplicating rows. |
| `date` & `sticky` | Primary variant | Every language's homepage, category, tag, and archive lists sort in identical order (dates zero-padded and compared by value). |
| `article`, `pageComponent`, `comment` | Primary variant | Defines what kind of page the group is (`doctor` warns if a non-primary variant disagrees). |
| `title`, `titleTag`, `author`, body | Per rendered variant | Shown in the reader's language on variant pages and localized index rows. |

**Three-tier permalink persistence & safety:**
1. **In-file front matter (primary):** Keeps identity attached to content across `git mv`.
2. **`permalinks.edn` ledger (auxiliary):** Maps canonical permalinks to primary source paths for
   whole-site collision checks (including case-insensitive collisions on Windows/macOS, which are
   hard errors), reproducible `--no-write` URLs, and `:tombstones {"/pages/old123/" "/pages/new456/"}`
   emitting `<meta http-equiv="refresh">` `noindex` redirect stubs (`D-15`; `doctor` warns on dangling
   or cyclic tombstones).
3. **Deterministic path-hash fallback:** Used solely during `--no-write` builds for brand-new files
   not yet recorded in front matter or `permalinks.edn`; collision-checked and never persisted.
- Permalinks containing `.` or `..` segments or backslashes (`clogem.util/unsafe-permalink?`) are
  hard errors across source front matter, `@pages/`, and `permalinks.edn`.

**Immutable site-model data contract (`model.clj`):** Every index holds **article identity IDs**
(permalinks) rather than individual file paths, making multilingual deduplication structural across
all templates:

```clojure
{:pages      {regular-path {:front-matter {…} :permalink "/pages/a1b2c3/"
                            :lang :en :title "Conventions" :content-fn (fn [] …)}}
 :articles   {"/pages/a1b2c3/" {:primary    :en
                                :variants   {:en page-ref :zh-Hant page-ref :zh-Hans page-ref}
                                :categories ["Guide" "Basics"]
                                :tags       ["conventions" "i18n"]
                                :date       "2026-08-01 00:00:00"
                                :sticky     nil}}
 :tree       {:kind :dir :children [{:kind :dir :name "01.Guide" :order 1 :title "Guide"
                                     :children [… {:kind :article :permalink "/pages/a1b2c3/"}]}]}
 :sidebar    {"01.Guide" <top-dir-subtree>}       ; scoped per top-level numbered directory
 :permalinks {"/pages/a1b2c3/" regular-path}      ; two-path routing table
 :categories {"Guide" ["/pages/a1b2c3/" …]}       ; article IDs, newest-first
 :tags       {"i18n"  ["/pages/a1b2c3/" …]}
 :archives   {2026 {8 ["/pages/a1b2c3/" …]}}
 :posts      ["/pages/a1b2c3/" …]                 ; all article-predicate groups, newest-first
 :post-order ["/pages/post01/" …]                 ; _posts/ prev/next sequence, computed once
 :sticky     ["/pages/pinned/" …]                 ; ordered by numeric sticky rank
 :catalogue  {"/01.Guide" "/pages/cat001/"}}      ; keyed by numbered dir-key for breadcrumbs
```

---

## 3. Multilingual Architecture

### 3.1 Ten Built-in Locales & Typography

`clogem-press` bundles complete UI translations (`src/clogem/theme/resources/i18n/<lang>.edn`) and
locale metadata for **10 languages**:

```clojure
[:en :zh-Hant :zh-Hans :fr :de :es :pt :it :ms :ta]
```

Each locale entry in `:langs :locales` defines:
- `:label` — native autonym (`"English"`, `"繁體中文"`, `"简体中文"`, `"Français"`, `"Deutsch"`,
  `"Español"`, `"Português"`, `"Italiano"`, `"Bahasa Melayu"`, `"தமிழ்"`).
- `:html-lang` — BCP-47 document tag emitted on `<html lang="…">` and `hreflang`.
- `:og` — Open Graph `[a-z]{2}_[A-Z]{2}` territory tag (`en_US`, `zh_TW`, `zh_CN`, `fr_FR`, `de_DE`,
  `es_ES`, `pt_PT`, `it_IT`, `ms_MY`, `ta_IN`).
- `:giscus` — validated against giscus's routable iframe locales (`:ms` and `:ta` map to `"en"`).
- `:dir` — `:ltr` (or `:rtl` for custom site-added RTL locales).

**Script-aware typography:** Low-specificity `:where(:lang(…))` rules assign distinct system CJK
stacks to `:lang(zh-Hant)` (*PingFang TC*, *Microsoft JhengHei*, *Noto Sans CJK TC*) and
`:lang(zh-Hans)` (*PingFang SC*, *Microsoft YaHei*, *Noto Sans CJK SC*), and a tall `line-height: 1.85`
stack to `:lang(ta)` (*Noto Sans Tamil*, *Tamil Sangam MN*, *Nirmala UI*), without overriding
monospace `code, pre, kbd, samp`. Setting `:theme {:fonts {:tamil :self-hosted}}` bundles subsetted
SIL OFL 1.1 Noto Sans Tamil Regular/Bold WOFF2 (~24 KB each, `unicode-range: U+0B80-0BFF`).

### 3.2 Configurable Active Subset & Ordering (`langs.edn` & `:langs`)

Sites can activate any subset of the 10 built-in languages (plus custom locales) and control their
exact ordering across menus and primary fallback resolution via:

1. **Top-level `langs.edn`** in the site root:
   - Vector shorthand: `[:en :zh-Hant :zh-Hans]`
   - Map form: `{:enabled [:en :zh-Hant :zh-Hans] :default :en}`
2. **`site.edn` `:langs` configuration:**
   - `:langs {:enabled [:en :zh-Hant] :file "langs.edn" :default :en :priority […]}`
   - Setting a locale to `nil` in `:langs {:locales {:fr nil …}}` also disables it.

**Active-subset semantics:**
- `(config/lang-keys cfg)` follows `:enabled` order, driving navbar/drawer language menus,
  `.clogem-article-langs` variant lists, cross-language search filters, and default `:langs :priority`.
- When only one language is active, all language switchers and `js/lang.js` are omitted automatically.
- **Clean ignoring of disabled locales:** Any `.md` file (`01.intro.fr.md`, `index.de.md`,
  `@pages/tagsPage.es.md`) or `i18n/<lang>.edn` file whose suffix matches a known built-in locale
  excluded from `:enabled` is **silently skipped** at scan/load time — emitting no pages, feeds, or
  Pagefind indexes for that locale and raising no near-miss or orphan warnings.

### 3.3 Localized UI Strings & Dual-Language Labels

- **Resolution chain:** Site overrides in `i18n/<lang>.edn` deep-merge over built-in theme maps.
  UI keys resolve along `requested-lang -> :i18n :fallback (default [:site-default :en]) -> key-name`
  (rendering visibly as `⟦:ns/key⟧` in `bb dev`), while per-language config maps (`{:en "…" :zh-Hans "…"}`)
  fall back along `requested-lang -> :i18n :fallback -> map's first value`.
- **Dual-language labels & page-language brackets (`:lang/names` & `:lang/gloss`):** Switchers and
  search filters format each language other than the current page's as `<native :label>` (wrapped in
  `<span lang="…">`) followed by its name in the current page's language inside the page language's
  `:lang/gloss` bracket (`" ({{name}})"` in English/European/Malay/Tamil locales, `"（{{name}}）"`
  full-width and closed up in `zh-Hans` and `zh-Hant`), read strictly from the current page
  language's own string file (no fallback-chain leakage; omitted when `:label` already contains the
  gloss as a whole word; slashes inside names receive a U+2060 word joiner as in `淡米尔文/⁠泰米尔文`,
  with `word-break: keep-all` on switcher links and search filter labels). In `.clogem-langs`, the
  current page language heads the list first in its native `:label` alone above a light divider
  (`.clogem-langs__current`), while the remaining languages follow `(config/lang-keys cfg)`
  (`:langs :priority`) order.
- **`bb doctor` string & language-name checks:** Reports five language-name/gloss warnings on site
  `i18n/<lang>.edn` files — unknown `:lang/names` locale keys (with edit-distance hints for keys ≥ 5
  chars), non-string/blank gloss values, non-map `:lang/names`, non-string `:lang/name`, and
  `:lang/gloss` values missing `{{name}}` (falling back to `" ({{name}})"`).

### 3.4 Decoupled Site UI Language vs. Article Content Language

`clogem-press` separates **what each static URL renders** from **interactive client-side switching**
across two independent controls (`js/lang.js`):

1. **Static document coherence:** Every built HTML file has one `<html lang>` matching its rendered
   UI chrome and initial prose, satisfying HTML5 and Pagefind's per-language indexer.
2. **Site UI Language Switcher (`.clogem-langs` in navbar & mobile drawer):** The **only** control
   that writes `localStorage['clogem-lang']` (never seeded from `navigator.languages`). Selecting a
   UI language navigates to that language's equivalent route (or keeps the primary article on screen
   when untranslated while syncing UI chrome — navbar, search trigger, breadcrumbs home link, mode
   menu, footer — to the chosen UI language).
3. **External Article Content Language Switcher (`.clogem-article-langs`):** Rendered outside
   `<article>` — in the desktop right-hand rail (`.clogem-article-langs--rail`) and inline above the
   article card on narrow viewports (`.clogem-article-langs--inline`) — whenever an article has ≥ 2
   active variants. Clicking a variant link (`data-article-lang`) fetches and swaps **only** the
   article content (`<article>`, right-hand TOC & scroll-spy, edit & commit-history links, code-copy bindings, document
   title, and URL `?variant=<lang>` / history state) **in place**, without altering site UI chrome or
   overwriting `localStorage['clogem-lang']`. Without JavaScript, `.clogem-article-langs` links work
   as standard `<a href>` navigations to each variant's static URL.
4. **Bare-URL stored-preference behaviour (`:i18n :preference`):** On a bare URL (`/pages/<id>/`, `/`,
   `/categories/`) when `localStorage['clogem-lang']` holds another available language `L`:
   - `:banner` *(default, `D-11`)* — displays a dismissible notice in `L` (`localStorage['clogem-banner-dismissed']`,
     capped at 100 paths).
   - `:redirect` — navigates immediately via an inline `<head>` script before first paint.
   - `:ignore` — does nothing.

---

## 4. URLs, SEO & Asset Fingerprinting

### 4.1 Per-Article Primary URL Scheme

```text
/pages/a1b2c3/                  primary variant (first active language in :priority this article has)
/zh-Hant/pages/a1b2c3/          non-primary variant (emitted only for variants ≠ primary)
/   and   /zh-Hant/             site-default home vs. localized homes
/categories/  /tags/  /archives/  /page/2/
/zh-Hant/categories/<slug>/     per-language index overviews, filtered views, and pagination
```

- **Per-article primary (`D-10`):** An article with only a Tamil file (`01.note.ta.md`) has primary
  `:ta` and lives at `/pages/<id>/` with `<html lang="ta">`. Every article is therefore guaranteed
  reachable at its bare identity URL. Setting `:i18n {:prefix-default? true}` moves every variant
  under `/<lang>/pages/<id>/` and turns `/pages/<id>/` into a `noindex` redirect stub to the primary.
- **Base path & Windows-safe slugs:** On disk, `dist/` always represents the deploy root (stripping
  `:site :base`), while all emitted HTML hrefs, asset links, and Markdown root-relative links prepend
  `:site :base`. Category and tag slugs preserve Unicode (CJK/Tamil) verbatim, sanitize Windows-illegal
  characters (`< > : " | ? *`, trailing dots/spaces, and `CON`/`AUX`/`COM0`/`LPT1` device stems),
  percent-encode in hrefs, and hard-error on slug collisions (`Clojure` vs `clojure`).

### 4.2 Canonical, `hreflang`, Open Graph & Verification

When `:site :url` is non-blank (a blank `:site :url` warns once and skips absolute-URL tags while
still building):
- **Self-canonical & reciprocal `hreflang`:** Every indexable page emits `<link rel="canonical">` to
  its own absolute URL and a complete bidirectional `<link rel="alternate" hreflang="…">` set across
  its equivalence group (identity group for articles/catalogues; all active locales for homes, index
  overviews, and filtered category/tag pages), plus `hreflang="x-default"` pointing to the bare URL.
  Pagination pages (`…/page/N/`) emit self-canonical only and no `hreflang`. Redirect stubs and
  `404.html` are `noindex` and carry neither.
- **Open Graph & Search Consoles:** Every page (even without `:site :url`) emits `og:locale` and
  `og:locale:alternate` from `:langs :locales <lang> :og`. `:seo :verification {:google … :bing …}`
  emits `<meta name="google-site-verification">` and `<meta name="msvalidate.01">` on non-stub pages.

Example emitted `<head>` SEO block for a `zh-Hant` variant of a three-language article:

```html
<html class="theme-mode-auto theme-style-card" data-default-mode="auto" lang="zh-Hant">
<head>
  <meta charset="utf-8" />
  <link rel="canonical" href="https://example.github.io/zh-Hant/pages/a1b2c3/" />
  <link rel="alternate" hreflang="en"        href="https://example.github.io/pages/a1b2c3/" />
  <link rel="alternate" hreflang="zh-Hant"   href="https://example.github.io/zh-Hant/pages/a1b2c3/" />
  <link rel="alternate" hreflang="zh-Hans"   href="https://example.github.io/zh-Hans/pages/a1b2c3/" />
  <link rel="alternate" hreflang="x-default" href="https://example.github.io/pages/a1b2c3/" />
  <meta property="og:locale"           content="zh_TW" />
  <meta property="og:locale:alternate" content="en_US" />
  <meta property="og:locale:alternate" content="zh_CN" />
  <link rel="alternate" type="application/atom+xml" hreflang="zh-Hant" href="/zh-Hant/feed.xml" />
</head>
```

### 4.3 Atom Feeds, `sitemap.xml`, `robots.txt` & IndexNow

- **Per-language Atom feeds (`:seo {:feeds true}`):** `/feed.xml` (site-default language) and
  `/<lang>/feed.xml` list the 20 newest dated variants in that language with RFC 3339 timestamps,
  `hreflang` alternate links, `<!-- more -->` plain-text summaries, and category/tag elements.
- **`sitemap.xml` & `robots.txt`:** `/sitemap.xml` lists every indexable URL with `<xhtml:link>`
  alternates. `/robots.txt` is generated only when `:site :base` is `"/"` (unless `assets/robots.txt`
  is supplied, which always copies to the output root).
- **IndexNow (`bb indexnow`):** Validates `:seo :indexnow {:enabled true :key "…"}` (`8–128`
  alphanumeric/hyphen chars) against `<static-dir>/<key>.txt` and POSTs all URLs from `sitemap.xml`.

### 4.4 Asset Fingerprinting (`?v=<sha256-8>`) & Static Root (`:static-dir`)

- **Fingerprinting (`D-P4-7`):** Every theme asset URL under `/clogem/…` (CSS, JS, `icons.svg`, font
  CSS, `overrides/custom.css`) and relative `url()` inside theme CSS carries `?v=<first 8 hex of SHA-256>`,
  computed from the exact bytes written to `dist/` (after any `overrides/` shadowing). Pagefind UI
  assets carry `?v=<pinned-pagefind-version>`. GitHub Pages' non-configurable 10-minute CDN cache
  (`max-age=600`) can never pair new HTML with stale CSS/JS.
- **Static root (`:content :static-dir`):** Copies files byte-for-byte (including dotfiles like
  `.well-known/security.txt`, skipping `.git`, OS/editor temp files, and external symlinks) to the
  output root. Collisions with generated pages, feeds, `robots.txt`, `clogem/`, `assets/`, or
  `pagefind/` fail before write, except root `404.html`, which replaces the generated 404 page.

---

## 5. External Static Page & Online CV Mounting (`:static-pages`)

Sites frequently need to host an online CV, interactive portfolio, or pre-exported SPA alongside
their knowledge base without running a separate repository or subdomain. `:static-pages` mounts
external single-file HTML documents or static bundle directories directly into the build:

### 5.1 Subpath Prefix (`cv/` / `cv~/`) vs. Root Hash Prefix (`#/`)

- **Subpath prefix (`:prefix "cv/"` or `"cv~/"`):** Mounts a directory tree under `<out>/cv/` (or
  a single `.html` file as `<out>/cv/index.html`), served at `<base>cv/` (RFC 3986 unreserved `~`
  prefixes such as `"cv~/"` stay unencoded).
- **Root hash prefix (`:prefix "#/"`):** Mounts an external hash-routed CV/SPA view at the site root
  so URLs like `https://example.github.io/#/` or `#/projects` activate the mounted bundle while
  standard in-page fragment anchors (`#installation`, `#heading-id`) continue to scroll prose normally.

```clojure
:static-pages
[{:id            "online-cv"
  :dir           "static-pages/cv-bundle"        ; :dir (directory) or :file (single .html) inside site dir
  :prefix        "cv~/"                          ; configurable subpath mount ("cv/", "cv~/") or hash ("#/")
  :rewrite-paths true                            ; rewrite root-relative /assets/... & url(/...)
  :label         {:en "CV" :zh-Hant "履歷" :zh-Hans "简历"}
  :position      :both}]
```

### 5.2 Collision Invariants & Output Isolation

During Pass 2 (`check-output-collisions!`) and `bb doctor`, every mounted subpath prefix and asset is
checked against:
- all generated article permalinks, localized routes, and `@pages/` index paths;
- reserved theme and indexer namespaces (`clogem/`, `assets/`, `pagefind/`, `feed.xml`, `sitemap.xml`,
  `robots.txt`); and
- other `:static-pages` entries and `:content :static-dir` files.

Source paths outside the site directory, symlinks escaping the site root, or `.git` directories inside
a bundle are rejected or skipped with diagnostics matching `assets/` and `:static-dir`. Mounted HTML
files never carry `data-pagefind-body`, keeping third-party bundles out of article search indexes.

### 5.3 Root-Relative Asset Path Rewriting (`:rewrite-paths true`)

Third-party static exports (Vite, Next static export, Astro, single-file HTML templates) commonly
emit root-relative URLs (`href="/styles.css"`, `src="/assets/index.js"`, CSS `url(/fonts/a.woff2)`).
When `:rewrite-paths true` is set on a mount entry, `clogem-press` rewrites root-relative asset
attributes and CSS `url(...)` references inside the mounted files to prepend `<site-base><mount-prefix>`,
leaving external `https://`, `data:`, `mailto:`, and protocol-relative URLs untouched.

### 5.4 Navigation Entry Points & Lifecycle Parity

Each mount entry may declare localized `:label` text (`"CV"` or `{:en "CV" :zh-Hant "履歷"}`) and
`:position` (`:nav`, `:blogger`, or both) to render jump buttons in the top navbar and/or blogger
card. Mounted pages participate identically across `bb dev` (live-watched & served under `:base`),
`bb serve`, `bb build`, `bb release` (staged and marker-stripped), and GitHub Actions Pages deploys.

---

## 6. Search, Syntax Highlighting, Comments, Theme & Security Contracts

### 6.1 Pagefind Search & Cross-Language Merging

- **Single-pass per-language WASM indexing (`D-P3-8`, `D-P3-9`):** Under `:search {:provider :pagefind}`,
  `pagefind_extended` runs over the finished output directory via staged `--output-path`
  (`.pagefind-staging-<tag>`) and atomic `swap-live!`, creating one index per `<html lang>` value.
  Only `<article data-pagefind-body>` on articles and catalogues is indexed; article metadata lines,
  heading `#` anchors, switchers, and `:html-modules` carry `data-pagefind-ignore`, while categories
  and tags emit `data-pagefind-filter`.
- **Script & locale nuances:** `zh-Hans` uses `charabia` CJK word segmentation; `zh-Hant` indexes at
  character granularity and sets `lang="zh-TW"` on `<pagefind-config>` so Pagefind's Traditional UI
  strings load; `ta` uses Snowball Tamil stemming; `ms` injects custom UI translations from the theme's
  `:search/*` i18n keys via `js/search.js`.
- **Opt-in cross-language search (`D-P4-17`):** `:search {:cross-language true}` adds a *Search all
  languages* checkbox (`localStorage['clogem-search-all']`) to pages whose language has indexed
  content when ≥ 1 other language is indexed. When ticked, `js/search-all.js` lazily initialises a
  secondary Pagefind instance merging other active languages via `mergeIndex(absoluteBundleUrl, {language: lowerKey, baseUrl: encodedBase, indexWeight: 0.001, mergeFilter: …})`
  with a `<pagefind-filter-dropdown>` language filter, falling back cleanly to single-language search
  if any secondary `pf_meta` fetch fails.

### 6.2 Chroma Build-Time Syntax Highlighting

- **Architecture (`:highlight {:provider :chroma}`):** Enabled by default (`--no-highlight` or
  `:provider :none` disables). Renders fenced code blocks via one Chroma subprocess per language
  backed by a thread-safe `(hash [lang opts code])` cache. A missing/failing Chroma binary fails
  `bb build` (exit `1`) and warns once in `bb dev` (degrading to plain `<pre><code>`).
- **Styling & accessibility:** Emits semantic `.chroma` token classes mapped to `--hl-*` CSS custom
  properties generated from `:style` (`"github"`, light & print) and `:dark-style` (`"github-dark"`,
  dark & read modes, verified ≥ 4.5:1 on `--codeBg`). Line numbers (`:line-numbers true`, per-fence
  `:no-line-numbers` / `{1,3-5}` line highlights) use CSS counters so they are never copied or
  indexed; `:wrap-lines true` soft-wraps long code lines cleanly alongside CSS-counter numbers, and
  optional `:default-lang` supplies a fallback Chroma lexer for bare ```` ``` ```` fences (while
  fences claimed by `:plugins` `:code-fences` bypass Chroma altogether). `js/code.js` attaches copy
  buttons when `navigator.clipboard` is available.

### 6.3 giscus Shared-Identity Comments

- **One thread per article (`D-P3-15`):** Under `:comments {:provider :giscus :repo "owner/name" :repo-id … :category … :category-id …}`,
  every article variant (unless primary front matter sets `comment: false`) renders `client.js`
  (`defer`) with `data-mapping="specific"`, `data-term="/pages/<id>/"` (the bare permalink without
  base or language prefix), `data-strict="1"`, and `data-lang` from the locale's validated `:giscus`
  code. `js/comments.js` sets the initial `data-theme` from `<html data-mode>` before `client.js`
  executes and pushes live `postMessage` theme updates on `clogem:modechange`.
- **Migrating pre-giscus Discussions:** Because `data-strict="1"` matches `<!-- sha1: <sha1-of-term> -->`
  in the Discussion **body**, `bb migrate` computes the exact SHA-1 comment marker to append when
  migrating legacy threads.

```html
<script src="https://giscus.app/client.js"
        data-repo="owner/site.github.io"
        data-repo-id="R_..."
        data-category="Announcements"
        data-category-id="DIC_..."
        data-mapping="specific"
        data-term="/pages/a1b2c3/"
        data-strict="1"
        data-lang="zh-TW"
        data-theme="preferred_color_scheme"
        data-loading="lazy"
        crossorigin="anonymous"
        defer></script>
```

### 6.4 Accessible Theme Modes, Widescreen Layout & Customization

- **Colour modes & styles (`D-P4-2`..`D-P4-4`, `D-P4-9`):** `<html class="theme-mode-<default> theme-style-<card|line>" data-default-mode="…">`
  supports `:auto`, `:light`, `:dark`, and `:read`. All foreground/surface pairs meet **≥ 4.5:1**
  WCAG-AA contrast (verified across the merged CSS cascade by `test/clogem/css_palette.clj`) and all
  `:focus-visible` rings meet **≥ 3:1**.
- **Symmetric widescreen layout:** Centered shell with sticky `3.6rem` single-row navbar (`--navbarHeight`),
  dynamic wrapped-navbar measurement (`--navbarMeasured` -> `scroll-margin-top`), 3-column desktop
  rail ≥ `80rem` (`sidebar | article | .clogem-article-langs + TOC`), 2-column `50–80rem`, and a
  `<details>` mobile drawer ≤ `50rem` with full no-JS graceful degradation.
- **SVG sprite & customization ladder:** `clogem.sprite` compiles a minimal `dist/clogem/icons.svg`
  containing the 30 UI icons (Lucide) plus **only** the social brand icons (Simple Icons / Tabler)
  referenced in `site.edn`, prefixed with their ISC/MIT/CC0 licence notices. Sites customize via:
  (1) `site.edn`, (2) `i18n/<lang>.edn`, (3) `overrides/custom.css` (linked last, hot-swapped in
  `bb dev`), (4) `:theme :html-modules` (7 body slots + HTML-parser-validated `:head-extra`; raw
  trusted owner HTML), and (5) `bb theme eject <target>` asset/Hiccup namespace shadowing.

### 6.5 Security, CSP Hash & Privacy Contracts

- **Single hash-pinned inline script:** `layout/mode-script` (551 bytes, placed before all
  stylesheets in `<head>`) is byte-identical on every page:
  `script-src 'self' 'sha256-aykGrfu05czJ6oIj+Xn+Qrjxa7JG8hF3RGl0W0liGmw='`. If blocked by a stricter
  policy without the hash, `js/mode.js` applies the mode on load.
- **External feature CSP additions:** Pagefind requires `worker-src 'self'` and `script-src 'wasm-unsafe-eval'`;
  giscus requires `https://giscus.app` in `script-src`, `frame-src`, and `style-src`; analytics
  (`js/analytics.js`, omitted in `bb dev`, host-locked to `:site :url`, honouring DNT/GPC by default)
  requires only the chosen provider's origin. See
  [`docs/02.Reference/50.configuration-and-security.md`](docs/02.Reference/50.configuration-and-security.md) for the full directive
  matrix and 4-key `localStorage` inventory (`clogem-mode`, `clogem-lang`, `clogem-banner-dismissed`,
  `clogem-search-all`).

### 6.6 Markdown Typography, Self-Hosted KaTeX Math & Plugin API v1

- **Configurable `:markdown` typography (`src/clogem/markdown.clj`):** Preserves 100% CommonMark +
  GFM backward compatibility by default (`:autolinks true`, `:github-alerts true` rendering localized
  `> [!NOTE]`, `> [!TIP]`, `> [!IMPORTANT]`, `> [!WARNING]`, and `> [!CAUTION]` callouts) while
  providing opt-in `:subscript` (`H~2~O`, safe alongside `~~strikethrough~~`, code, and math),
  `:superscript` (`X^2^`), `:highlight` (`==mark==`), `:smart-punctuation` (`true` or
  `{:quotes :english|:guillemets|:german|:none, :dashes boolean}`, skipping code, HTML, and math),
  `:breaks` (`<br>` on softbreaks), and `:indent-first-line` (`2em` on top-level `.clogem-content > p`).
- **Built-in self-hosted KaTeX (`:markdown :math`, `src/clogem/math.clj`):** Under
  `:provider :katex` (default `:none`), `clogem-press` fetches and SHA-256-verifies the prebuilt
  KaTeX release bundle (`:tools :katex`, `katex.min.js` + `katex.min.css` + `fonts/*.woff2`) into
  the shared tools cache and copies fingerprinted assets to `<out>/clogem/vendor/katex/` **only**
  when at least one rendered page contains math — emitting **0 bytes** on non-math pages and non-math
  sites. Supports `:inline` (`$...$`), `:latex-delimiters` (`\(...\)` / `\[...\]`), `:code-block`
  (```` ```math ````), `:equation-numbering` (`:none` | `:ams` | `:all`), custom `:macros`, and
  `:physics-macros` (`\dv`, `\pdv`, `\bra`, `\ket`, `\abs`, `\norm`, …), re-rendering automatically
  on `.clogem-article-langs` in-place variant swaps.
- **Data-driven Plugin API v1 (`src/clogem/plugins.clj` & [`docs/02.Reference/60.plugin-api.md`](docs/02.Reference/60.plugin-api.md)):**
  Core `clogem-press` retains `:deps {}`; sites declare `:plugins` entries loaded either by `:ns`
  (via a site `bb.edn` Git dependency or `:deps/root` slice) or by zero-deps local `:path`
  (directory or `.clj` file, with automatic `src/` + `resources/` classpath wiring). Plugins expose
  data-driven `:containers`, `:code-fences`, `:ast-renderers`, and `:page-transform` hooks collected
  per rendered page via `*page-collector*`. Assets materialize through 5 safe descriptor forms
  (`:content`, `:resource`, `:source`, `:dir-source`, `:resource-dir`) and verified build-time
  download helpers (`ensure-cached-file!`, `ensure-cached-archive!`) into isolated, fingerprinted
  namespaces under `<out>/clogem/plugins/<slug>/` (with relative CSS `url(...)` fingerprint rewriting
  for WASM/font bundles and zero direct writes to `dist/`).
- **Official `cloyez/clogem-press-plugins` suite (`plugins/`):**
  - **`tabs` (`clogem-plugin.tabs`):** WAI-ARIA `::: tabs` panels (`@tab` / `@tab:active`), nested
    Markdown/code/diagrams, `:underline` & `:pills` styles, optional cross-tab sync, and stacked
    no-JS fallback.
  - **`diagrams` (`clogem-plugin.diagrams`):** Self-hosted Mermaid v11 (`11.4.1`, SHA-256 cached at
    build time) claiming `mermaid`, `flowchart`, and `sequence` fences with per-fence theme overrides
    and live dark/light mode re-rendering.
  - **`zoom` (`clogem-plugin.zoom`):** Click-to-zoom lightbox on content images via bundled
    `medium-zoom@1.1.0`, using `:page-transform` so pages without matching content images load 0 bytes.

---

## 7. Local Development, Showcase & Publishing Pipelines

### 7.1 Live Dev Server (`bb dev`) & Multi-Site Preview (`bb showcase`)

- **Fast full-rebuild loop (`D-P4-11`, `D-P4-12`):** `bb dev` binds `http-kit` on `127.0.0.1:1888`
  (printing `http://localhost:1888<base>` so origin allow-lists like giscus's `localhost` regex match)
  **before** the initial build. File events across `content/`, `assets/`, `i18n/`, `overrides/`,
  `:static-dir`, `:static-pages`, `site.edn`, `langs.edn`, and theme resources feed a single
  100 ms-debounced queue that filters editor temp files and self-writes recorded in
  `util/*source-writes*` (`frontmatter`, `permalinks.edn`, `@pages/`).
- **Resilient watching:** At startup, `bb dev` probes `fswatcher` (`:delay-ms 100`) against a single
  `--probe-ms` deadline, dynamically registers newly created/replaced subdirectories by path + file
  key, watches `site.edn` via its parent directory (surviving atomic inode-replacing editor saves and
  symlinks), and falls back automatically to `babashka.fs/modified-since` polling if the probe stalls,
  the pod exits, or Linux's `fs.inotify.max_user_instances` limit is reached.
- **Live SSE & background search:** Pushes `data: css` for stylesheet-only edits, `data: reload` for
  HTML edits, and `event: build-error` (rendered as a dismissible browser overlay) on exceptions.
  Pagefind runs asynchronously after `reload`, retaining up to 8 retired `.pagefind-prev-<pid>-<start>-<ms>/`
  bundles so open tabs keep querying their loaded index until refreshed. Loopback binds enforce a
  strict `Host` header check (`403` against DNS rebinding) and lexical + canonical path containment.
- **Multi-site showcase (`bb showcase`):** Discovers site subdirectories under `--dir`, builds each,
  and serves them concurrently on sequential local ports (`4001`, `4002`, …) with clean Ctrl-C teardown.

### 7.2 Atomic Local Publishing (`bb release`)

`bb release --to <dir>` (or `CLOGEM_RELEASE_DIR`) builds the site into an isolated temporary staging
directory, refuses unsafe targets (filesystem roots, the site directory or its ancestors, `content/`
/ `assets/` / `i18n/` / `overrides/`, any directory containing `.git`, or symlinks/junctions), strips
internal markers (`.clogem-output`, `.pagefind-*`), clears prior target contents with Windows/OneDrive
lock retries, and copies clean static artifacts into place (`--dry-run` previews without mutating `<dir>`).

### 7.3 GitHub Actions Split Build & Artifact Deployment

Content repositories deploy via GitHub Pages' **"GitHub Actions" artifact flow** (`publish.yml`),
requiring zero SSH deploy keys or PATs and committing zero built HTML:

1. **`build` job (`contents: write`):** Guarded by `!contains(github.event.head_commit.message, '[clogem-normalize]')`,
   checks out the content repo (`fetch-depth: 0` for `:last-updated`) and `EchoJustus/clogem-press` at
   a pinned tag, runs `bb fm-fix`, commits normalized front matter + `permalinks.edn` back to `main`
   using `GITHUB_TOKEN` (protected from re-triggering by GitHub's `GITHUB_TOKEN` event contract, the
   `[clogem-normalize]` job guard, and `git diff --cached --quiet` idempotence), builds to `../dist`,
   enforces a hard **500 MB** output budget (half of GitHub Pages' 1 GB limit), and uploads the
   artifact via `actions/upload-pages-artifact`.
2. **`deploy` job (`pages: write`, `id-token: write`, `contents: read`):** Publishes the artifact via
   `actions/deploy-pages` under `concurrency: {group: "pages", cancel-in-progress: false}`.

Reference content-repository workflow structure (`.github/workflows/publish.yml`):

```yaml
concurrency: { group: "pages", cancel-in-progress: false }
permissions: { contents: read }
env: { TZ: Asia/Singapore }

jobs:
  build:
    runs-on: ubuntu-latest
    if: "!contains(github.event.head_commit.message, '[clogem-normalize]')"
    permissions: { contents: write }
    steps:
      - uses: actions/checkout@v7
        with: { path: site, fetch-depth: 0 }
      - uses: actions/checkout@v7
        with: { repository: EchoJustus/clogem-press, ref: v0.3.0, path: generator }
      - uses: DeLaGuardo/setup-clojure@13
        with: { bb: latest }
      - working-directory: site
        run: bb --config ../generator/bb.edn fm-fix
      - working-directory: site
        run: |
          git config user.name  "github-actions[bot]"
          git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
          git add -A && git diff --cached --quiet && exit 0
          git commit -m "chore: auto front matter [clogem-normalize]"
          git pull --rebase --autostash origin main || true
          git push || echo "::warning::normalization push deferred to next run"
      - working-directory: site
        run: bb --config ../generator/bb.edn build --out ../dist
      - run: test "$(du -sm dist | cut -f1)" -lt 500
      - uses: actions/upload-pages-artifact@v3
        with: { path: dist }
  deploy:
    needs: build
    runs-on: ubuntu-latest
    permissions: { pages: write, id-token: write }
    environment: { name: github-pages, url: "${{ steps.deployment.outputs.page_url }}" }
    steps:
      - id: deployment
        uses: actions/deploy-pages@v5
```

---

## 8. Implementation plan

All six planned phases (Phases 0–5) and post-release multilingual/morphology extensions are
implemented and verified in CI:

| Phase | Milestone | Delivered Surface |
| --- | --- | --- |
| **Phase 0** | Repo split & Pages pipeline | Generator/content repository split, `publish.yml` artifact flow, 3-guard `fm-fix` CI write-back. |
| **Phase 1** | Core foundation | `bb.edn` CLI, `site.edn` validator, §2.2 scanner & near-miss parser, surgical front matter, permalink identity & `permalinks.edn`. |
| **Phase 2** (`0.1.0` / `0.1.1`) | Core `vdoing` parity | Collapsible sidebar trees, `/categories/`, `/tags/`, `/archives/`, paginated blog home, `Catalogue` pages, `@pages/`, scroll-spy TOC, 8 containers + `cardList`/`cardImgList`. |
| **Phase 3** (`0.2.0`) | Internationalization & SEO | Multilingual UI strings, canonical/`hreflang`/`og:locale`, Atom feeds, `sitemap.xml`, Pagefind per-language WASM search, Tamil font subset, shared-permalink giscus threads. |
| **Phase 4** (`0.3.0`) | Theme polish & 100% key audit | 4 WCAG-AA colour modes, Chroma highlighting, resilient `bb dev`, `:card`/`:line` styles, responsive 1-row navbar & mobile drawer, blogger identity, `htmlModules`, edit & commit-history links (`:edit-link` / `:history-link`, `editLink` / `historyLink`), last-updated, analytics, `:static-dir`, cross-language search, Clogem Support page. |
| **Phase 5 & Extensions** | Authoring ops, 10 locales & static mounts | `bb new`, `bb edit-fm`, `bb migrate`, `bb theme`, `bb indexnow`, `bb release`, `bb showcase`, Windows parity, dogfooded `docs/` site, 10 UI locales + `langs.edn` subsetting, decoupled `.clogem-article-langs`, 7 theme presets + `:custom-themes`, and `:static-pages` (`cv~/` & `#/`). |
| **Markdown, Math & Plugin API v1** | Rich typography, KaTeX & official plugins | Configurable `:markdown` extensions (GitHub alerts, sub/sup/mark, smart punctuation, `:breaks`, `:indent-first-line`), `:highlight` `:wrap-lines`/`:default-lang`, built-in zero-CDN self-hosted KaTeX math (`:markdown :math`), `clogem.plugins` (`Plugin API v1`, [`docs/02.Reference/60.plugin-api.md`](docs/02.Reference/60.plugin-api.md)), and official `cloyez/clogem-press-plugins` (`plugins/tabs`, `plugins/diagrams` Mermaid/flowchart/sequence rendering, and `plugins/zoom` image zoom). |

**`vuepress-theme-vdoing` 1.12.9 Coverage Contract (asserted in CI by `test/clogem/release_test.clj`):**
Every key of vdoing's `themeConfig` and every front-matter key vdoing reads is implemented, deferred
(below), or removed (below); `bb doctor` names every deferred, implicit, or removed key a site sets.
Built-in `:markdown :math` delivers self-hosted KaTeX, while official Plugin API v1 modules deliver
`::: tabs` containers (`clogem-plugin.tabs`), Mermaid / flowchart / sequence diagrams
(`clogem-plugin.diagrams`), and article image zoom (`clogem-plugin.zoom`) with zero core bloat.

- **Removed, not deferred:** `displayAllHeaders`, `sidebarHoverTriggerOpen`, `searchMaxSuggestions`,
  custom `sidebar` arrays and `sidebar: 'auto'` — the sidebar is always generated from the directory
  tree, and search is Pagefind's — and a nav item's `target` and `rel`, which VuePress's types
  declare but vdoing never reads (clogem-press's nav links open in the same tab). A site that sets
  one gets a warning naming it.
- **Deliberately deferred** (post-v1): `demo-block` containers, `algolia` (Algolia DocSearch
  provider), incremental production builds, JVM execution mode, localized *assets*
  (mkdocs-static-i18n's `image.fr.png` trick), machine-translation tooling, translation-staleness
  tracking (comparing variant mtimes to flag drift), full RTL layout polish (the `:dir` locale key is
  present and wired, exercised primarily on `:ltr` built-ins), Jawi script for Malay, comment
  providers other than giscus, and the front-matter keys `navbar: false` and `search: false`,
  together with vdoing's site-wide `navbar` switch beside the first. `bb doctor` and `bb migrate`
  report any of these found in an imported site.

---

## 9. Decision points

Active architectural contracts governing the codebase (full historical context and `D-P2-*` /
`D-P3-*` / `D-P4-*` implementation logs live in [`history/design-chronicle.md`](history/design-chronicle.md)):

| ID | Decision | Active Contract |
| --- | --- | --- |
| **D-1** | Generator substrate | Pure Babashka page-map architecture (`{uri -> hiccup-fn}`) over built-in libraries; zero Maven/Clojars deps. |
| **D-2** | Theme templating | Composable Hiccup functions (`src/clogem/theme/*.clj`), customizable via `site.edn`, `i18n/`, `overrides/custom.css`, `:html-modules`, and `bb theme eject`. |
| **D-3** | `vdoing` convention strictness | Full directory/front-matter/permalink compatibility, upgrading duplicate numbers across *distinct* identities (files or directories) to hard errors and making front-matter auto-fill surgical. |
| **D-4** | Execution runtime | Babashka-native (`bb >= 1.13.219`) across Linux, macOS, and Windows. |
| **D-5** | Multilingual identity & locales | Identity = shared permalink; 10 built-in UI locales configurable via `langs.edn` / `:langs :enabled`; decoupled Site UI vs. Article Content (`.clogem-article-langs`) switching. |
| **D-6** | External services & privacy | Zero third-party CDNs; vendored SVG sprite; giscus comments (`data-mapping="specific"`); China-specific Baidu/iconfont plugins replaced by `sitemap.xml`, `bb indexnow`, and host-guarded `:analytics`. |
| **D-7 / D-P3-8** | Binary & bundle tools | `pagefind_extended` 1.5.2, `chroma` 2.27.0, `fswatcher` 0.0.7, and `katex` 0.16.21 fetched on demand, SHA-256-verified on every run, and cached outside the site under `$XDG_CACHE_HOME/clogem-press/tools/`. |
| **D-8** | Repo split & Pages deploy | Generator and content live in separate repos; content deploys via GitHub Actions `upload-pages-artifact` + `deploy-pages` (or `bb release` locally) with zero committed HTML. |
| **D-9** | CI front-matter normalization | `publish.yml` runs `bb fm-fix` and commits back with `GITHUB_TOKEN` under three independent loop guards (`GITHUB_TOKEN` contract, `[clogem-normalize]` filter, surgical idempotence). |
| **D-10** | Primary-variant URLs | `:i18n {:prefix-default? false}` serves each article's highest-priority available variant at `/pages/<id>/` and others at `/<lang>/pages/<id>/` (`true` emits redirect stubs at bare URLs). |
| **D-11 / D-P3-14** | Stored language on bare URLs | `:i18n {:preference :banner}` shows a dismissible target-language notice rather than silently redirecting canonical URLs (`:redirect` and `:ignore` supported). |
| **D-12** | Category & tag localization | Category keys and URL slugs stay directory-derived; `:i18n :category-labels` localizes display names everywhere (indexes, breadcrumbs, sidebars, catalogues, cards). |
| **D-13 / D-P4-14** | Analytics & IndexNow | Both off by default (`:none` / `:enabled false`); `js/analytics.js` enforces production-host matching, DNT/GPC, and optional GA4 `:consent-default :denied`. |
| **D-14** | Generator version pinning | Workflow `ref:` is the single authoritative pin; `site.edn` `:generator :min-version` asserts a hard semver compatibility floor. |
| **D-15** | Retired permalinks | `permalinks.edn` `:tombstones` emit `noindex` `<meta http-equiv="refresh">` redirect stubs so retired `/pages/…/` URLs keep resolving. |
| **D-16** | Plugin API v1 | Core stays `:deps {}`; plugins load via site `bb.edn` `:ns` (Git / `:deps/root`) or zero-deps local `:path`, emitting per-page self-hosted assets isolated under `<out>/clogem/plugins/<slug>/`. |
| **D-P4-2..9** | Accessibility & CSP | Mode/style classes on `<html>`, WCAG-AA contrast (≥ 4.5:1 text, ≥ 3:1 focus rings), `?v=<sha256-8>` asset hashes, and one hash-pinned inline `mode-script`. |
| **D-P4-11..12** | Atomic builds & resilient `bb dev` | Two-pass error gating, parallel in-memory render before atomic disk write, probed `fswatcher` with automatic polling fallback, and 8-generation staged Pagefind swaps. |
| **D-P4-17** | Cross-language search | Opt-in `:search {:cross-language true}` lazily merges secondary language indexes at query time (`indexWeight: 0.001`) with a language filter dropdown. |

---

## 10. Dependencies and footprint

### 10.1 Zero-Dependency Babashka Core

`bb.edn` declares `:deps {}` and `:min-bb-version "1.13.219"`. Every runtime library is built into the
Babashka binary:

| Capability | Built-in Namespace | Role in `clogem-press` |
| --- | --- | --- |
| Markdown AST | `nextjournal.markdown` | CommonMark + GFM tables/tasks/strikethrough, walkable AST, heading slugs, `:toc` extraction |
| Front matter | `clj-yaml.core`, `clojure.edn` | YAML and EDN front-matter parsing + `cardList`/`cardImgList` block data |
| HTML rendering | `hiccup2.core` | Automatic HTML-escaping component trees (`hiccup2.core/raw` restricted to trusted slots) |
| HTTP & live reload | `org.httpkit.server`, `babashka.http-client` | `bb dev` / `bb serve` / `bb showcase` static serving, SSE `/__reload`, binary fetching, IndexNow POST |
| Data & XML | `cheshire.core`, `clojure.data.xml` | Pagefind/JSON payloads, RFC 4287 Atom feeds, `sitemap.xml` with `xhtml:link` |
| CLI & filesystem | `babashka.cli`, `babashka.fs`, `babashka.process`, `babashka.pods` | Task dispatch, atomic file ops, Chroma/Pagefind subprocesses, `fswatcher` pod |

### 10.2 Pinned Standalone Binaries & Cache Verification

External binaries and prebuilt asset bundles are optional (`--no-search`, `--no-highlight`, `--poll`,
`:markdown {:math {:provider :none}}`), pinned by version and SHA-256 in `src/clogem/tools.clj`
(overridable under `:tools` in `site.edn` or via `CLOGEM_PAGEFIND`, `CLOGEM_CHROMA`,
`CLOGEM_FSWATCHER`, `CLOGEM_KATEX`, `CLOGEM_TOOLS_DIR`), and re-verified against their recorded
SHA-256 stamp on every invocation:

| Tool | Pinned Version | Licence | Platforms Bundled | Invocation Seam |
| --- | --- | --- | --- | --- |
| **Pagefind (`pagefind_extended`)** | `1.5.2` | MIT | 6 (`{x86_64,aarch64}` × `{linux-musl,apple-darwin,pc-windows-msvc}`) | Post-build / background staged HTML indexer (`src/clogem/search.clj`) |
| **Chroma** | `2.27.0` | MIT | 8 (`{linux,darwin,windows}-{amd64,arm64}`, `{linux,windows}-386`) | Render-time code lexer pool (`src/clogem/highlight.clj`) |
| **`org.babashka/fswatcher` pod** | `0.0.7` | MIT | 5 (`{linux,macos}-{amd64,aarch64}`, `windows-amd64`; automatic `--poll` elsewhere) | Probed `bb dev` file watcher (`src/clogem/dev.clj`) |
| **KaTeX prebuilt bundle** | `0.16.21` | MIT | Platform-independent (`katex.tar.gz`: `katex.min.js`, `katex.min.css`, `fonts/*.woff2`) | Per-page self-hosted math (`src/clogem/math.clj`) |

### 10.3 Client Asset & Performance Budgets

`bb test` enforces strict size and accessibility budgets on shipped client assets:
- **`css/theme.css`:** ≤ `12,288 B` gzipped (~8.5 KB actual), zero preprocessor, conditional linking
  for optional stylesheets (`css/highlight.css`, `css/identity.css`, `css/search-all.css`,
  `fonts/tamil.css`, `overrides/custom.css`).
- **`icons.svg`:** ≤ `12,288 B` (~9.4 KB default sprite), containing only active UI and configured
  social brand `<symbol>` elements.
- **Inline `<head>` `mode-script`:** < `600 B` (`551 B` actual).
- **`js/search-all.js` & `css/search-all.css`:** ≤ `2,048 B` gzipped and ≤ `512 B` raw, respectively,
  linked only when `:search {:provider :pagefind :cross-language true}` is active.

### 10.4 Support Page Governance

`support/` houses a standalone, zero-JS, five-language product page generator (`bb support-page` +
`support/fonts.sh`) published to `https://echojustus.github.io/clogem-support/clogem-press/` (`en`,
`zh-Hant` Taiwan wording, `zh-Hans`, `pt-BR`, `es-ES`). It shares zero runtime namespaces with
`src/clogem/`, enforces strict structural parity across `support/i18n/*.edn`, subsets SIL OFL 1.1
**LXGW WenKai** v1.530 WOFF2 files for `en`/`zh-Hant`/`zh-Hans` (keeping system stacks for `pt-BR`
and `es-ES`, with a current-language-first `<details>` menu using `:lang-names` / `:lang-gloss` and
`<span lang>` font resolution via `.langs a [lang]`), holds every built HTML page under a 64 KB budget, isolates its SSH deploy key
(`CLOGEM_SUPPORT_DEPLOY_KEY`) in a zero-checkout `publish` job (`.github/workflows/support-page.yml`),
and opens every language's footer with the exact publisher copyright string
`© 2026 EchoJustus (Jiapeng Ji). clogem-press.` — pinned in `support/support_page.clj` and verified
by `test/clogem/support_page_test.clj`. Inside `<main>`, every direct prose block (`section > p`,
`section > ul`, `section > h3`) spans the full `.page` content width (`62rem` shell, `main` track
`minmax(0, 1fr)`) with no narrower flush-left `max-width` cap (following the standing layout rule in
`cloyez/_sites` `CLAUDE.md`). Full operational instructions live in
[`support/README.md`](support/README.md).

### 10.5 Progressive Test-Toolchain Roadmap

While top-level `bb.edn` `:deps {}` remains permanently zero-dependency for site builds and CLI runtime,
the test suite follows an approved progressive modernization roadmap
([`research/14-testing-and-library-architecture.md`](research/14-testing-and-library-architecture.md) §3):
- **Task-scoped test dependencies (`bb.edn` `:tasks -> test -> :extra-deps`):** Isolate
  `nubank/matcher-combinators` (structural submap matching & readable diffs) and
  `org.clj-commons/hickory` (HTML-to-data-tree parsing over Babashka's built-in `org.jsoup.Jsoup`)
  strictly inside the `test` task alongside Babashka's built-in `clojure.test.check` and lightweight
  in-process `bb test --watch` / `bb nrepl` tasks—adding **0 bytes and 0 network requests** to `bb build`,
  `bb dev`, `bb doctor`, or `bb release`.
- **Progressive migration & `.clj.old` archival rule:** Apply the modern test stack incrementally to
  **(1) newly authored tests**, **(2) existing tests undergoing major feature changes**, and
  **(3) legacy tests with excessive maintenance cost or brittle regex coupling**. Replaced legacy test
  files MUST NOT be deleted; archive the original file in place by appending `.old`
  (`test/clogem/<name>_test.clj.old`, inert to classloaders and `bb lint`).

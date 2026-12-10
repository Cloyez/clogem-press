# AGENTS.md — Contributor & Agent Guide for clogem-press

Keep sessions fast, focused, and low-noise. Read only the files relevant to your task—do **not** bulk-read `history/`, `*.clj.old` archived tests, or unrelated multi-thousand-line files unless tracing a specific regression.

## Project Invariants (Non-Negotiable)

- **Zero runtime deps**: `bb.edn` MUST stay `:deps {}` (Babashka `>= 1.13.219` built-ins only; dev-only tools like `clj-kondo` and `node` must never be required by `bb build`, `bb dev`, or `bb release`).
- **Zero-Node-at-Root toolchain isolation**: Keep the repository root completely free of `package.json`, `package-lock.json`, `node_modules/`, and `playwright.config.mjs`. Node-based development/testing dependencies live strictly isolated inside `test/browser/package.json` (`"private": true`, using `@playwright/test` directly—never non-standard filenames like `package.dev.json`). Syntax checking via `node --check` uses Node's built-in parser with zero npm packages.
- **EPL-2.0 headers**: Every new Clojure/JS source file starts with `Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).` (use `;;` in `.clj`/`.edn` and `//` or `/* ... */` in `.js`/`.mjs`).
- **No personal paths & no committed build output**: Never hardcode machine-specific paths or personal example tokens in `src/`, `test/`, or tracked docs, and never leave temporary `dist/` directories in tracked paths.
- **Core data model**: An article's identity is its `permalink`; all language variants share one permalink, one sidebar entry, one index row, and one comment thread. Site UI language and per-article content language are decoupled (`.clogem-article-langs` switches prose/TOC/edit-link in-place without mutating `localStorage['clogem-lang']`).
- **No-JS, security & accessibility baseline**: Interactive controls degrade gracefully without JS; `theme.css` must pass `clogem.css-palette` WCAG AA contrast checks and keep its `position: fixed` selector allowlist (`layout_test` / `identity_test`); inline `<head>` scripts must respect CSP hashes (`theme_modes_test`); theme `localStorage` keys are strictly audited against the 5-language privacy note (`support_page_test` — do not add new `localStorage` keys without updating `support/i18n/*.edn`).
- **Test & schema registration**: Every new `test/clogem/*_test.clj` namespace MUST be added to `test-namespaces` in `src/clogem/test_runner.clj` and every new `site.edn` option MUST be registered in `clogem.config/known-keys`.

## Module Map (Read Targeted Files First)

| Area | Primary Files |
|---|---|
| CLI entry, lint & runner | `bb.edn`, `src/clogem/cli.clj`, `src/clogem/lint.clj`, `src/clogem/test_runner.clj` |
| Config, `langs.edn` & schema | `src/clogem/config.clj`, `config.example.edn`, `docs/02.Reference/50.configuration-and-security.md` |
| Content scan & front matter | `src/clogem/scan.clj`, `src/clogem/frontmatter.clj`, `src/clogem/pages.clj` |
| Site model, i18n & doctor | `src/clogem/model.clj`, `src/clogem/i18n.clj`, `src/clogem/diag.clj` |
| Render, assets & static mounts | `src/clogem/render.clj`, `src/clogem/assets.clj`, `src/clogem/static_pages.clj`, `src/clogem/markdown.clj`, `src/clogem/seo.clj` |
| Theme templates | `src/clogem/theme/{layout,page,home,indexes,catalogue,identity,modules,parity}.clj` |
| Theme CSS / JS / i18n | `src/clogem/theme/resources/{css/*.css,js/*.js,i18n/*.edn}` |
| Search & highlight | `src/clogem/search.clj`, `src/clogem/highlight.clj`, `src/clogem/tools.clj` |
| Ops, showcase & tooling | `src/clogem/dev.clj`, `src/clogem/publish.clj`, `src/clogem/showcase.clj`, `src/clogem/scaffold.clj`, `src/clogem/migrate.clj`, `src/clogem/theme_ops.clj`, `src/clogem/indexnow.clj` |
| Browser test suite (`@playwright/test`) | `test/browser/{playwright.config.mjs,harness.mjs,*.test.mjs,README.md}` |
| Support page & archives | `support/support_page.clj`, `support/README.md`, `DESIGN.md` (current contract), `history/` (read only on demand) |

## Tiered Testing Discipline (Strict)

Avoid running the full suite during inner-loop edits. Follow a four-step loop from milliseconds to full acceptance:

### Tier 0 — Sub-Second Static & REPL Check (milliseconds; run first after edits)
Catch syntax, arity, and unresolved-symbol errors before starting any test harness (`bb lint` enforces `--fail-level error` by default; pass `--strict` to fail on warnings):
```bash
bb lint <changed-path ...>
# Examples:
bb lint src/clogem/render.clj src/clogem/theme/resources/js/lang.js
bb lint src
bb -e "(require 'clogem.render :reload)"
```

### Tier 1 — Inner Loop (seconds; run after each logical edit)
Run **only** the 1–2 Clojure test namespaces touching your change:
```bash
bb test --pattern <substring>
# Examples:
bb test --pattern lang
bb test --pattern static-pages
bb test --pattern config
```
For browser/CSS/JS work, run **only** the relevant `@playwright/test` spec or `-g` title filter (`playwright.config.mjs` auto-builds/serves `test/examples/demo-site` when port `8000` is not already serving):
```bash
bb test-browser <file-or-playwright-args>
# Examples:
bb test-browser widescreen-lang
bb test-browser layout -g "item11"
bb test-browser overflow
```

### Tier 2 — Targeted Cross-Check (before wrapping up)
Run related guard suites when touching shared surfaces:
- Repo-wide static check → `bb lint`
- CSS / palette / budget edits → `bb test --pattern identity`, `bb test --pattern page-style`, and `bb test --pattern layout`
- Config / vdoing keys / `DESIGN.md` edits → `bb test --pattern release` and `bb test --pattern config`
- Docs / `support/` / storage-key / CI edits → `bb test --pattern support-page` and `bb test --pattern theme-modes`

### Tier 3 — Final Acceptance Gate (run ONCE before finishing)
1. Static check: `bb lint` (must exit 0 with 0 errors).
2. Full unit suite: `bb test` (must exit 0 with 0 failures / 0 errors).
3. If HTML, CSS, JS, search, or layout changed: run the parallel `@playwright/test` suite (`bb test-browser` or `npm --prefix test/browser test`).
4. Clean up any temporary `dist/` folders created during verification (`bb clean --site-dir test/examples/demo-site`).

## Local Tool Binaries

Avoid repeated binary downloads or probing. When pre-cached tool binaries exist on the host, prefer env vars:
- `CLOGEM_PAGEFIND` (`pagefind_extended`)
- `CLOGEM_CHROMA` (`chroma`)
- `CLOGEM_FSWATCHER` (`pod-babashka-fswatcher`)

Run `bb fetch-tool` (or `--tool chroma` / `--tool fswatcher`) once to populate and print cached paths if unset.

## Writing & Maintaining Tests

- **Assert contracts and behavior, not raw source text**: Prefer testing rendered DOM/HTML semantics, parsed CSS rules (`clogem.css-palette/parse`), Node VM execution behavior, model data, diagnostics, or real browser geometry over `slurp`ing `.css`/`.js` files for exact variable names or regex line counts.
- **Avoid brittle over-pinning**: Only keep source-level assertions when guarding a hard security, CSP hash, privacy-disclosure (`localStorage` inventory), or zero-dependency invariant that cannot be verified cleanly at runtime.
- **Progressive test-toolchain roadmap & `.clj.old` archival rule** (see `research/14-testing-and-library-architecture.md` §3):
  - Top-level `bb.edn` `:deps` MUST stay `{}` forever; test-only libraries (`nubank/matcher-combinators`, `org.clj-commons/hickory`, plus Babashka's built-in `clojure.test.check`) belong strictly under `:tasks -> test -> :extra-deps` (`:extra-paths ["test"]`).
  - Migrate progressively across **(1) new tests**, **(2) existing tests requiring major edits**, and **(3) high-maintenance brittle legacy tests** (leave stable untouched legacy tests as-is).
  - **Never delete replaced legacy test code**: when rewriting or replacing an existing test file, archive the original file in place by renaming it with a `.clj.old` suffix (e.g. `foo_test.clj.old`, automatically ignored by Clojure classloading and `bb lint`).

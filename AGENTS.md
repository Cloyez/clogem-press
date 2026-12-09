# AGENTS.md — Contributor & Agent Guide for clogem-press

Keep sessions fast, focused, and low-noise. Read only the files relevant to your task—do **not** bulk-read `history/` or unrelated multi-thousand-line files unless tracing a specific regression.

## Project Invariants (Non-Negotiable)

- **Zero runtime deps**: `bb.edn` MUST stay `:deps {}` (Babashka `>= 1.13.219` built-ins only; dev-only tools like `clj-kondo` and `node` must never be required by `bb build`, `bb dev`, or `bb release`).
- **EPL-2.0 headers**: Every new Clojure/JS source file starts with `Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).` (use `;;` in `.clj`/`.edn` and `//` or `/* ... */` in `.js`/`.mjs`).
- **No personal paths & no committed build output**: Never hardcode machine-specific paths in `src/`, `test/`, or tracked docs, and never leave temporary `dist/` directories in tracked paths.
- **Core data model**: An article's identity is its `permalink`; all language variants share one permalink, one sidebar entry, one index row, and one comment thread. Site UI language and per-article content language are decoupled (`.clogem-article-langs` switches prose/TOC/edit-link in-place without mutating `localStorage['clogem-lang']`).
- **No-JS, security & accessibility baseline**: Interactive controls degrade gracefully without JS; `theme.css` must pass `clogem.css-palette` WCAG AA contrast checks and keep its `position: fixed` selector allowlist (`layout_test` / `identity_test`); inline `<head>` scripts must respect CSP hashes (`theme_modes_test`); theme `localStorage` keys are strictly audited against the 5-language privacy note (`support_page_test` — do not add new `localStorage` keys without updating `support/i18n/*.edn`).
- **Test registration**: Every new `test/clogem/*_test.clj` namespace MUST be added to `test-namespaces` in `src/clogem/test_runner.clj` and every new `site.edn` option MUST be registered in `clogem.config/known-keys`.

## Module Map (Read Targeted Files First)

| Area | Primary Files |
|---|---|
| CLI entry, lint & runner | `bb.edn`, `src/clogem/cli.clj`, `src/clogem/lint.clj`, `src/clogem/test_runner.clj` |
| Config, `langs.edn` & schema | `src/clogem/config.clj`, `config.example.edn`, `docs/configuration-and-security.md` |
| Content scan & front matter | `src/clogem/scan.clj`, `src/clogem/frontmatter.clj`, `src/clogem/pages.clj` |
| Site model, i18n & doctor | `src/clogem/model.clj`, `src/clogem/i18n.clj`, `src/clogem/diag.clj` |
| Render, assets & static mounts | `src/clogem/render.clj`, `src/clogem/assets.clj`, `src/clogem/static_pages.clj`, `src/clogem/markdown.clj`, `src/clogem/seo.clj` |
| Theme templates | `src/clogem/theme/{layout,page,home,indexes,catalogue,identity,modules,parity}.clj` |
| Theme CSS / JS / i18n | `src/clogem/theme/resources/{css/*.css,js/*.js,i18n/*.edn}` |
| Search & highlight | `src/clogem/search.clj`, `src/clogem/highlight.clj`, `src/clogem/tools.clj` |
| Ops, showcase & tooling | `src/clogem/dev.clj`, `src/clogem/publish.clj`, `src/clogem/showcase.clj`, `src/clogem/scaffold.clj`, `src/clogem/migrate.clj`, `src/clogem/theme_ops.clj`, `src/clogem/indexnow.clj` |
| Support page & archives | `support/support_page.clj`, `support/README.md`, `DESIGN.md` (current contract), `history/` (read only on demand) |

## Tiered Testing Discipline (Strict)

Avoid running the full suite during inner-loop edits. Follow a four-step loop from milliseconds to full acceptance:

### Tier 0 — Sub-Second Static & REPL Check (milliseconds; run first after edits)
Catch syntax, arity, and unresolved-symbol errors before starting any test harness:
```bash
bb lint <changed-path ...>
# Examples:
bb lint src/clogem/render.clj src/clogem/theme/resources/js/lang.js
bb lint src
bb -e "(require 'clogem.render :reload)"
```

### Tier 1 — Inner Loop (seconds; run after each logical edit)
Run **only** the 1–2 test namespaces touching your change:
```bash
bb test --pattern <substring>
# Examples:
bb test --pattern lang
bb test --pattern static-pages
bb test --pattern config
```
For browser/CSS/JS work, serve the rebuilt `examples/demo-site/dist` and run **only** the relevant Playwright file(s):
```bash
node test/browser/run.mjs <substring>
# Examples:
node test/browser/run.mjs widescreen-lang
node test/browser/run.mjs overflow
```

### Tier 2 — Targeted Cross-Check (before wrapping up)
Run related guard suites when touching shared surfaces:
- Repo-wide static check → `bb lint`
- CSS / palette / budget edits → `bb test --pattern identity`, `bb test --pattern page-style`, and `bb test --pattern layout`
- Config / vdoing keys / `DESIGN.md` edits → `bb test --pattern release` and `bb test --pattern config`
- Docs / `support/` / storage-key edits → `bb test --pattern support-page` and `bb test --pattern theme-modes`

### Tier 3 — Final Acceptance Gate (run ONCE before finishing)
1. Static check: `bb lint` (must exit 0 with 0 errors).
2. Full unit suite: `bb test` (must exit 0 with 0 failures / 0 errors).
3. If HTML, CSS, JS, search, or layout changed: rebuild `examples/demo-site` and run the full Playwright suite (`node test/browser/run.mjs`).
4. Clean up any temporary `dist/` folders created during verification (`bb clean --site-dir examples/demo-site`).

## Local Tool Binaries

Avoid repeated binary downloads or probing. When pre-cached tool binaries exist on the host, prefer env vars:
- `CLOGEM_PAGEFIND` (`pagefind_extended`)
- `CLOGEM_CHROMA` (`chroma`)
- `CLOGEM_FSWATCHER` (`pod-babashka-fswatcher`)

Run `bb fetch-tool` (or `--tool chroma` / `--tool fswatcher`) once to populate and print cached paths if unset.

## Writing & Maintaining Tests

- **Assert contracts and behavior, not raw source text**: Prefer testing rendered DOM/HTML semantics, parsed CSS rules (`clogem.css-palette/parse`), Node VM execution behavior, model data, diagnostics, or real browser geometry over `slurp`ing `.css`/`.js` files for exact variable names or regex line counts.
- **Avoid brittle over-pinning**: Only keep source-level assertions when guarding a hard security, CSP hash, privacy-disclosure (`localStorage` inventory), or zero-dependency invariant that cannot be verified cleanly at runtime.

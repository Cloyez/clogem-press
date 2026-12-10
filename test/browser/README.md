# Browser tests

Parallel `@playwright/test` suites over a **built** site (Phase 4, D-P4-18). They run in CI's
`browser` job; nothing here ships, and `bb test` never loads it (its test
namespaces are listed in `src/clogem/test_runner.clj`, and nothing here is
Clojure).

`playwright.config.mjs` runs every `*.test.mjs` in this directory across parallel
headless Chromium workers (`fullyParallel: true`, 4 workers on CI, multi-core
default locally). Each test imports `{ test } from './harness.mjs'`, which
provides the `t` fixture (`t.browser`, `t.baseURL`, `t.dist`, `t.pages`,
`t.url(rel)`, `t.newPage(opts)`, and `t.check(ok, message)`). Third-party
requests (giscus, …) are aborted by `t.newPage`'s context route guard, so no
test depends on external network access.

| Test | What it asserts |
|---|---|
| `overflow.test.mjs` | Sharded across `[320, 360]` × 4 parallel shards: every HTML page has `document.documentElement.scrollWidth <= innerWidth`, also scrolled 200 px (where back to top then shows); where the menu toggle renders (P4-B2b), also with the drawer and every `<details>` in it open, and the drawer's own `scrollWidth <= clientWidth`. |
| `dev.test.mjs` | `bb dev` (Phase 4 Task D) on a temp copy of the demo with `--no-search`: an edit to an article is visible within 3 s; breaking its front matter shows the build-error overlay within 3 s, naming the file and covering the viewport, with `window.clogem` intact; the fix clears it within 3 s. Skips (passes, saying why) when `bb` is not on `PATH` or `bb dev` is still starting after 90 s; a `bb dev` that exits before it is ready is a failure that prints its output (`dev-harness.mjs`), and so is one that watches by polling while `CLOGEM_FSWATCHER` is set, as on CI. |
| `search-swap.test.mjs` | Search across `bb dev`'s background index swap (P4-D.1 item 1), with real Pagefind (`CLOGEM_PAGEFIND` on CI): edit a page, initialise search in the page dev's reload loaded, before the swap, then search after it — no request under `/pagefind/` fails and every term finds results; a reload then sees the new index. Same skip and failure rules as `dev.test.mjs`, and one skip of its own: initialising search between the reload and the swap is a race against the index run (~0.4 s on the demo), so after three edits that all lost it, the test prints `skip: could not initialise search before the swap in 3 attempts` and passes without having checked the swap — a skip, not a pass. |
| `modes.test.mjs` | Colour modes and page styles (Phase 4 B1, B2a), split across 5 parallel tests. Expected colours are what the served stylesheets compute, read in the browser (not re-parsed). First animation frame root background for stored, OS, blocked-storage, garbage and no-JS cases; keyboard toggle (Tab, Enter, arrows, Escape) and stored choice; mode-named toggle (en and zh-Hans, after keyboard choice, across tabs, literal `$&`); `Content-Security-Policy: script-src 'self'` fallback; live OS change in auto mode; Pagefind trigger, dialog, and `--pf-*` cascade precedence in light, dark and read; card and line styles across 5 pages × 4 modes; 40 Tab stops focus rings at 1280 and 360 px; print chrome hiding and box removal (preserving highlighted code line accent bars); `overrides/custom.css` applied last. |
| `layout.test.mjs` | The navbar and page chrome (Phase 4 Task B2b), registered as 24 parallel test cases across the 17 items (`item1`, `item1Load`, `item1Focus`, `item2`, `item2Resize`, `item2LongNav`, `item3`, `item3RightMenuBar`, `item4`, `item5`, `item6`, `item6Desktop`, `item7`, `item10`, `item11`, `item12`, `item13`). Covers `--navbarHeight` single-row geometry (801–1600 px), fragment/TOC/`<p id>`/`<a name>`/`scrollIntoView()` anchor clearance, TOC scroll-spy and dynamic page growth, Shift+Tab focus clearance under sticky navbar, smooth vs reduced-motion scrolling, navbar focus stability while scrolled, cross-50rem resize anchoring, language dropdown and icon-only search trigger, 13-item wrapping navs, `:right-menu-bar false` temp build, 2/3-column shells and scrollable 60-entry TOC, mobile drawer (320/360/768 px) with JS / no-JS / blocked `nav.js` / no `(scripting: enabled)`, desktop dropdown focusout & Escape precedence, home text card padding, sidebar collapse, widescreen page buttons, background patterns 1–6, and back-to-top button behavior. `npx playwright test layout -g "item11"` or `CLOGEM_LAYOUT_ITEMS=item1,item13` runs selected items (an unknown name in `CLOGEM_LAYOUT_ITEMS` fails). |
| `parity.test.mjs` | Article-page parity (Phase 4 Task E2), split across 6 parallel tests (`item1`–`item4Baseline`): repository link in mobile drawer and desktop navbar, navbar logo sizing and responsive site title visibility, print hiding of edit link and update bar, and row badges (`titleTag` and fallback marker) single-line geometry, long-word wrapping at 320 px, and baseline alignment. |
| `widescreen-lang.test.mjs` | Widescreen viewport centering (1440, 1600, 1920 px) for articles with/without TOC, homes with right sidebar, single-column pages, and page button clearance; plus decoupled Article Content Language switcher (`.clogem-article-langs`) vs Site UI Chrome language (`localStorage['clogem-lang']`). |
| `identity.test.mjs` | The blog identity (Phase 4 Task E1a), split across 3 parallel tests: blogger card in mobile drawer vs desktop right bar, mobile overflow, home banner 4.5:1 contrast, and print rules on the served demo; plus temp builds testing rotating `:body-bg-img` gutter painting, reduced motion, print hiding, and 4.5:1 text contrast over black and white background images. |
| `modules.test.mjs` | htmlModules (Phase 4 Task E1b) on a temp copy of the demo setting `:page-t`, `:sidebar-t`, `:home-sidebar-b`, `:window-lb`, and `:window-rb`: zero page overflow at 320/360 px (wrappers scroll internally), `sidebar-t` above tree in open drawer, 4 px focus ring contained within wrapper, floating windows clearing back-to-top and page buttons at 1280–1600 px (hidden at 960 px, shown at 961 px), keyboard close button behavior, no-JS fallback, and print hiding. |
| `support-page.test.mjs` | The support page's header (`support/support_page.clj`, SP.5): builds the five pages with `bb support-page --out <temp>` and serves them via `page.route` at `https://support.test/clogem-press/`. Checks single-line `<h1>` from 480 px up, switcher row alignment at 1280 px, zero horizontal overflow (320–1440 px) closed and open, language menu viewport containment, and zero CSP console messages. |
| `code.test.mjs` | Code blocks (Phase 4 C), split across 2 parallel tests: ≥ 4.5:1 contrast for every highlighted token, line number, and language label in light, dark, read, and dark-OS auto (plus `highlight.css` verification); and copy button clipboard source fidelity, localized Tamil labels, non-text CSS line numbers, no-JS fallback, and 320 px wide-code scrolling. |
| `search-all.test.mjs` | Cross-language search (Phase 4 Task G, D-P4-17), split across 12 parallel tests: default off / English-only fetch, cross-language merge, storage persistence, `indexWeight` 0.001 own-language ranking, Malay and Traditional Chinese summary strings, language filter dropdown, 320–480 px filter menu viewport fit and WCAG 1.4.12 text-spacing wrapping, keyboard Tab/Space toggle, blocked storage fallback, print hiding, non-root `--base /clogem-demo/` temp build + `bb serve`, foreign `.pf_meta` 404/abort graceful fallback, and pre-init open modal preservation. |
| `analytics.test.mjs` | The analytics loader (Phase 4 Task F), split across 2 parallel provider suites (GA4 with `:consent-default :denied` + Plausible new and legacy scripts, and Umami default + `:respect-dnt false`): verifies production host vs localhost gating, DNT / `window.doNotTrack` / `msDoNotTrack` / GPC gating, `dataLayer` `Arguments` ordering, `plausible.o` options, script attributes, and zero unrouted network requests. |

## Running locally

`@playwright/test` and `playwright` are pinned to the exact same version in
`package.json` and `package-lock.json`; install with `npm ci`, never `npm install`.

```sh
cd test/browser
npm ci
npx playwright install --with-deps chromium   # or use CLOGEM_CHROMIUM below

# Run the full parallel suite (auto-builds test/examples/demo-site if dist/ is missing
# and auto-starts `bb serve` on 127.0.0.1:8000 if nothing is already listening):
npm test

# Run a single spec file or filter by test title:
npx playwright test widescreen-lang
npx playwright test layout -g "item11"

# Headed or interactive UI mode:
npm run test:headed
npm run test:ui

# Backward-compatible CLI wrapper (works from repo root or test/browser):
node test/browser/run.mjs
node test/browser/run.mjs layout
node test/browser/run.mjs layout -g "item11"
```

### Auto `webServer` vs. external server (`CLOGEM_BROWSER_BASE_URL`)

- **Default (`CLOGEM_BROWSER_BASE_URL` unset)**: `playwright.config.mjs` configures
  `webServer` (`node serve-demo.mjs` with `reuseExistingServer: true` on
  `http://127.0.0.1:8000/`). If a server is already running on port `8000` (such as
  CI's `python3 -m http.server` or a manual `bb serve`), Playwright attaches in
  0 ms. Otherwise, `serve-demo.mjs` builds `test/examples/demo-site` (with `--no-write`)
  if `dist/index.html` is absent and starts `bb serve` for the duration of the run.
- **Custom URL / directory**: Set `CLOGEM_BROWSER_BASE_URL` (default
  `http://127.0.0.1:8000/`, disables `webServer` auto-start when explicitly set)
  and `CLOGEM_BROWSER_DIST` (default `test/examples/demo-site/dist`) to test against a
  site served elsewhere.

### A preinstalled Chromium

Playwright looks for its browsers in `PLAYWRIGHT_BROWSERS_PATH` (default
`~/.cache/ms-playwright`), and each Playwright version wants one exact
Chromium revision there (1.63.0 wants `chromium-1243`). A machine that
already has a different revision — a sandbox with
`PLAYWRIGHT_BROWSERS_PATH=/opt/pw-browsers` holding `chromium-1194`, say —
need not download another: skip `npx playwright install` and point the
runner at the executable instead.

```sh
CLOGEM_CHROMIUM=/opt/pw-browsers/chromium-1194/chrome-linux/chrome npm test
```

CI always uses the pinned download.

# Support Page

clogem-press's page on the Clogem support site,
**https://echojustus.github.io/clogem-support/clogem-press/**: what it is,
what it does today, how to start, where to ask, and a privacy note, in five
languages. Each page is built as the hub's own pages are (one file: no JavaScript,
no cookies, nothing loaded from other sites, a Content-Security-Policy
that allows only its own style, `data:` images and, on the pages set in LXGW WenKai, the site's own fonts, light and dark after the
system or a no-script switcher), and lives outside the generator, in
`support/` ([`DESIGN.md` §10.4](../DESIGN.md#104-support-page-governance); full decision log in [`history/design-chronicle.md`](../history/design-chronicle.md)).

```bash
bb support-page                # dist-support/clogem-press/, five pages (--out DIR elsewhere)
support/fonts.sh               # then their fonts, into dist-support/clogem-press/fonts/ (Python 3.12 or 3.13, below)
bb test --pattern support-page # the pages' rules and the workflow's publishing step
```

| Language | Address | Built file | Size |
| --- | --- | --- | --- |
| English (default) | [`clogem-press/`](https://echojustus.github.io/clogem-support/clogem-press/) | `clogem-press/index.html` | 37,373 bytes |
| 繁體中文 (Traditional Chinese, Taiwan wording) | [`clogem-press/zh-Hant/`](https://echojustus.github.io/clogem-support/clogem-press/zh-Hant/) | `clogem-press/zh-Hant/index.html` | 38,855 bytes |
| 简体中文 (Simplified Chinese) | [`clogem-press/zh-Hans/`](https://echojustus.github.io/clogem-support/clogem-press/zh-Hans/) | `clogem-press/zh-Hans/index.html` | 38,811 bytes |
| Português (Brasil) | [`clogem-press/pt-BR/`](https://echojustus.github.io/clogem-support/clogem-press/pt-BR/) | `clogem-press/pt-BR/index.html` | 38,579 bytes |
| Español (España) | [`clogem-press/es-ES/`](https://echojustus.github.io/clogem-support/clogem-press/es-ES/) | `clogem-press/es-ES/index.html` | 38,828 bytes |

- **The words** are `support/i18n/<tag>.edn`, one file per language:
  `en.edn` (English, which was `support/page.edn`), `zh-Hant.edn`,
  `zh-Hans.edn`, `pt-BR.edn` and `es-ES.edn`, all of one shape (`en.edn`'s
  header describes it). The generator, `support/support_page.clj`, adds
  markup only. The icon is `support/clogem-press.svg`, the v3 48-unit
  master, embedded as a `data:` URI in the header and as the favicon.
- **The languages** are offered by a dropdown in each page's header, beside
  the theme switcher: a `<details>` whose summary shows a globe, the current
  language's name and a chevron. Its panel lists the five as plain links:
  - first the current language, in its own name alone, above a light
    divider;
  - then the others, each in its own name and then, in brackets, in the
    page's language: "简体中文 (Simplified Chinese)", or "English（英文）"
    with the full-width bracket on the Chinese pages (the owner, 2026-11-02;
    `:lang-names` and `:lang-gloss` in each language's words);
  - in this order: English, 繁體中文, 简体中文, Português (Brasil), Español
    (España) (the table's, `support-page/languages`; Traditional Chinese
    before Simplified is the owner's order). Five links laid out flat crowded the header; a `<details>` folds
  them away with no script, since the browser opens and closes it (click,
  Enter or Space). Without a script it does not close on Escape or on a
  click outside; a second click on the summary closes it. They are also offered and by `hreflang` alternates in each `<head>` (the
  Portuguese page also for `pt`, the Spanish for `es`; English is
  `x-default`). Nothing redirects by the browser's language. Links to pages
  in English only (the README, the CHANGELOG, DESIGN.md, the demo site,
  the licence, babashka.org, the hub, GitHub's privacy statement) carry
  `hreflang="en"` and a short note on the other pages.
- **To change the words**, change `en.edn` and the same place in the four
  translations. Sections, blocks, link targets, `[:code]` and `[:pre]` are
  shared: the build refuses a translation whose ones differ from English's
  (`support-page/parity-problems`), so a link or a command is changed in all
  five at once. A changed translation is reviewed by a native speaker
  (CHANGELOG, "Needs native review (support page)").
- **To add a language**, add its tag to `support-page/languages` (its
  folder is the tag, with its case), copy `en.edn` to `<tag>.edn` and
  translate it (`:url` is its own page's address, `:lang-name` its name in
  itself, `:lang-label` its word for "Language", `:lang-names` every language's
  name in it and `:lang-gloss` its bracket around one, `:en-note` the note after
  an English-only link), add the new language's name to every other file's
  `:lang-names`, add its tag to `langs` in `test/clogem/support_page_test.clj`,
  and add its row above.
- **The font**: on the English, Traditional Chinese and Simplified Chinese
  pages, all text that is not a heading is set in
  [LXGW WenKai](https://github.com/lxgw/LxgwWenKai) (霞鹜文楷), v1.530, Regular
  (400) and Medium (500, for `<strong>`, the chips, the buttons, the eyebrow
  and the switchers); zh-Hant takes the main WenKai's own Traditional
  glyphs. Headings keep the system's font and code the monospace one; the
  system fonts stay behind WenKai in each stack (`font-display: swap`). In
  English, "…" is left to the system's font (WenKai draws it centred, as
  Chinese sets it). **The Portuguese and Spanish pages keep the system's
  fonts** (the hub's text and heading stacks), declare no `@font-face`,
  load no font file and have no `font-src` in their CSP; Portuguese and
  Spanish words on the other pages (the dropdown's names) take the
  system's stack by `:lang(pt)` and `:lang(es)`, so no accented letter
  outside English is drawn in WenKai (the owner's decision, 2026-10-26:
  DESIGN.md §7.5 item 8).
- **Where the font files come from**: `support/fonts.edn` pins the font's
  release tag, each TTF's URL on `github.com/lxgw/…` and its SHA-256, and the
  repository's `OFL.txt`, and names the pages set in it; `bb support-fonts` prints the plan as lines.
  `bb support-page` writes each subset's characters to
  `dist-support/glyphs/<subset>.txt` (never published), read from the pages
  as the stylesheet sets them. **The font step**, `support/fonts.sh`,
  downloads each file (cached in `~/.cache/clogem-press/fonts`) and checks its
  SHA-256, installs fontTools 4.66.1 and brotli 1.2.0 by hash into a venv
  outside the repository, cuts each subset with `pyftsubset` as WOFF2, checks
  that every listed character is in it and that it is within its cap, and
  copies the licences beside the subsets. CI runs it on every push (the
  `support-fonts` job, whose artifact is the built folder) and the publishing
  workflow before it publishes. The repository holds no Python for it.
- **To run it locally** you need Python 3.12 or 3.13 as `python3`, with
  `venv` (fontTools' and brotli's pinned wheels are those versions'; on any
  other the step stops with "the font step needs Python 3.12 or 3.13; found
  X.Y"), `curl` and `sha256sum`: `bb support-page && support/fonts.sh`. It makes its venv in
  `$TMPDIR` (`CLOGEM_FONT_VENV` to change it) and its downloads cache in
  `~/.cache/clogem-press/fonts` (`CLOGEM_FONT_CACHE`), both outside the
  repository; about 52 MB is downloaded once. To preview, serve the folder
  above the pages: `cd dist-support && python3 -m http.server`, then open
  `http://localhost:8000/clogem-press/`. Without the font step the pages
  still work, in the system fonts (the font requests 404, unseen).
- **The fonts' sizes** (v1.530, `support/fonts.sh`'s report; each subset's cap
  in `support/fonts.edn`):

  | Subset | Used by | Size |
  | --- | --- | --- |
  | `wenkai-latin-400` | en, zh-Hant, zh-Hans | 22,884 bytes |
  | `wenkai-latin-500` | en, zh-Hant, zh-Hans | 22,520 bytes |
  | `wenkai-hant-400` | zh-Hant | 102,804 bytes |
  | `wenkai-hant-500` | zh-Hant | 19,320 bytes |
  | `wenkai-sc-400` | zh-Hans | 86,972 bytes |
  | `wenkai-sc-500` | zh-Hans | 16,124 bytes |
  | `wenkai-names-500` | en's dropdown (繁體中文, 简体中文) | 3,416 bytes |

  The Latin lists are built from the English page and the Latin of the
  Chinese pages only (product names, commands and the like); each Chinese
  page's list holds its own Chinese, the other script's dropdown name
  included. A page's download, HTML and fonts, when it opens and with the
  language list opened: English 80,499 / 83,915 bytes; zh-Hant 204,019
  (both); zh-Hans 184,870 (both); pt-BR 36,062 and es-ES 36,153, the HTML
  alone.
- **The licence**: LXGW WenKai is under the SIL Open Font License 1.1; its
  `OFL.txt`, from the same tag, is published beside the subsets as
  `fonts/OFL-LXGW-WenKai.txt`, and each subset keeps the font's copyright
  and licence records. Its licence lets its reserved names stay in subsets
  made solely for web delivery. The footers of the three pages set in it
  credit it; pt-BR's and es-ES's credit no font.
- **The footer** opens with the copyright notice, the same characters in
  every language: `© 2026 EchoJustus (Jiapeng Ji). clogem-press.` It is the
  owner's rule for every Clogem support page (2026-10-26): the publisher
  always in full, the product's name after it (DESIGN.md §7.5 item 9). It
  is written in `support/support_page.clj` (`copyright-holder`), not in the
  words, so no translation changes it.
- **The `<main>` layout width**: `.page` (`max-width: 62rem`, centered) is
  the sole column-width bound for `<main>`. Direct prose blocks inside each
  section (`section > p`, `section > ul`, `section > h3`) span the full
  section width with no narrower flush-left `max-width`, aligning on both
  edges with `.cards`, `<pre>`, and `<footer>` (`main` uses
  `grid-template-columns: minmax(0, 1fr)` and `section` uses
  `min-width: 0`). Only `<header>`'s `.lead` keeps its own hero measure.
- **The built pages** go to `dist-support/` (ignored): built HTML is never
  committed. They are **192,446 bytes** in all; each page is within the
  64 KB budget `bb test` holds it to.
- **Publishing:** `.github/workflows/support-page.yml`, on pushes to `main`
  that touch `support/`, its test, the workflow or `bb.edn`, and by hand
  (**Actions > support-page > Run workflow**); never on pull requests. It
  runs as two jobs: `build`, with no secret, tests and builds the pages, runs
  the font step and uploads the folder; `publish`, after it, takes that
  folder (it checks out and installs nothing), clones clogem-support's `gh-pages` over SSH
  with a deploy key, replaces `clogem-press/` with the built folder (all
  five pages and `fonts/`; it refuses a folder without fonts) and stages that folder alone,
  and pushes without force, starting again from a fresh clone (3 attempts)
  if someone else published at the same moment. The push starts a Pages
  build; the job then waits up to 10 minutes for the live page and warns if
  it hasn't changed. Without the deploy key it builds the page and stops
  with a notice, successfully.

**The owner's one-time steps** (done on 2026-10-26; kept here for replacing
the key):
1. Make an SSH key pair for this repository alone:
   `ssh-keygen -t ed25519 -N "" -C "clogem-press support page" -f clogem-support-deploy`.
2. Add the public half (`clogem-support-deploy.pub`) to
   EchoJustus/clogem-support under **Settings > Deploy keys**, with
   **Allow write access**. GitHub takes a public key as a deploy key on one
   repository only; a key of its own is best, so that each can be revoked
   alone.
3. Add the private half (`clogem-support-deploy`) as an Actions secret
   named `CLOGEM_SUPPORT_DEPLOY_KEY` in this repository (**Settings >
   Secrets and variables > Actions**): the whole file, with no passphrase.
   Then delete the local copy.
4. Approve the privacy note's wording (`support/i18n/en.edn`, the
   `privacy` section; the four translations mirror it fact for fact, and
   change when it changes) before the first publication: once the secret
   is set, the next push to `main` that touches the page publishes it.
   The owner approved it on 2026-10-26, and each file marks it so. Task G's
   clause about cross-language search (`clogem-search-all`, the fourth
   thing a site may keep) was approved on 2026-10-26 too (CHANGELOG,
   *Approved by the owner (G)*).

**When it's live:** the hub's own session adds the link on its front page's
clogem-press card and a row in its README's table. Nothing in this
repository does that.

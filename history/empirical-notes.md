# Empirical Verification Notes & Primary Research Bibliography

> **Archival Notice:** This file preserves 100% of `DESIGN.md` **Appendix A — Empirically validated claims** (items 1–21: Babashka built-ins probes, `nextjournal/markdown` slug measurements, `http-kit` SSE reload, `fswatcher` container latency & probe benchmarks, Pagefind CJK/stemming/mergeIndex inspections, giscus strict-mode & `data-lang` routing verification, and Phase 4 build-speed benchmarks) and **Appendix B — Primary research reports** verbatim.
>
> For the current present-tense system architecture specification, see [`../DESIGN.md`](../DESIGN.md). For the archive index, see [`README.md`](README.md).

---
## Appendix A — Empirically validated claims

Run in the v1 research session on babashka **v1.13.219** (Linux, sandboxed container):

1. **bb built-ins probe** — `hiccup2.core`, `selmer.parser`, `clj-yaml.core`, `org.httpkit.server`,
   `babashka.{http-client,fs,cli,pods}`, `cheshire.core`, `clojure.data.xml` all require cleanly;
   `markdown.core` (markdown-clj) does **not** (it's a regular dep, not a built-in).
2. **nextjournal/markdown under bb** — parse + `->hiccup` verified: AST with `:attrs {:id "hello"}`
   heading slugs, GFM tables → hiccup, `:toc` tree. (Bundled 0.7.225; pinning a different version in
   bb.edn is ineffective — built-in wins.)
3. **markdown-clj under bb** — works as a dep; heading anchor IDs confirmed ugly
   (`id="hello_*world*"`), consistent with the CommonMark findings.
4. **SSE live reload** — http-kit `as-channel` + `send!` (`close-after-send? false`) served an
   `EventSource` stream and pushed `data: reload` to a connected client, end-to-end in one bb process.
5. **fswatcher pod** — loads and registers under bb, but **inotify events never fire in this
   container** (reproduced twice, tmpfs and home dir) — the concrete justification for the `--poll`
   fallback.

   **Re-measured in the Phase 1 defect-fix pass, in a different container, and three of the numbers
   are load-bearing for the probe (§5.4):**

   - *Events do arrive there*, on ext4 and tmpfs alike, for hidden and visible files — so "fswatcher
     works" is a property of the container, not of babashka, and the original claim licenses a
     fallback but never a conclusion.
   - *The pod's default event latency is its own debounce, not the filesystem's.* Events landed
     **exactly 2002 ms after the write**, invariant to how long the watcher had been registered
     (gaps of 200/900/1800 ms all gave 2002 ms). A poll clock is anchored to its own interval, so a
     write-anchored constant is not one; it is `watch`'s event-coalescing window. Passing
     `:delay-ms` tracks it one-for-one — 100 → 101 ms, 500 → 501 ms — and clogem-press now passes
     100 ms, the same debounce §5.4 already specifies for the dev loop. Both the probe and the dev
     rebuild loop went from ~2 s to ~0.1 s as a result.
   - *`watch` intermittently never returns.* Reproduced with the bare pod and no clogem-press code,
     so it is the pod or the container; under load it stalled a noticeable fraction of starts. The
     probe therefore budgets registration and delivery against one shared deadline, and abandons a
     registration that overruns it rather than letting `bb dev` hang before printing anything.
6. **Pagefind CJK** — indexed two `lang="zh-CN"` pages; emitted the chunked `pagefind/` bundle, with the
   standalone `pagefind_extended` binary producing per-language `zh-cn` index files, no Node.

Verified in the v2 session, from **source and vendor documentation** rather than by execution (no
five-language build was performed — that is a Phase 3 acceptance test, not a completed verification):

7. **Pagefind routes `zh-Hant` to its segmenter, which does not segment it** — `should_segment` matches
   on the primary subtag `"zh" | "ja" | "th"` (`pagefind/src/fossick/mod.rs`), and
   `extended = ["dep:charabia"]` (`pagefind/Cargo.toml`) is what supplies the segmenters. *Corrected in
   Phase 3 (§11.2 item 37):* the original claim, "Pagefind segments `zh-Hant`", was wrong. charabia
   runs jieba with its Simplified dictionary, so with Pagefind 1.5.2 extended `每個月都` indexes as
   `每`/`個`/`月`/`都` while `每个月都` gives `每个`/`月`/`都`: zh-Hant pages are found, matching is
   loose, and quoted phrases fail. `get_stemmer` maps `ta` → Snowball Tamil; there is no Malay stemmer.
   `<html lang>` is lowercased and used whole as the index key, defaulting to `"unknown"`.
8. **`GITHUB_TOKEN` pushes do not start new workflow runs** — GitHub docs, quoted verbatim in
   [research/13](research/13-pages-actions-deploy.md) §5, with the `workflow_dispatch` /
   `repository_dispatch` exceptions.
9. **Pages action versions** — probed by fetching each tag's `action.yml`: `deploy-pages` v5,
   `upload-pages-artifact` v5, `configure-pages` v6, `checkout` v7, `setup-clojure` 13 all exist; the
   next major of each does not. GitHub's starter workflow pins `deploy-pages@v5`,
   `upload-pages-artifact@v3`, `configure-pages@v5`, `checkout@v4`.
10. **Google supports `zh-Hans`/`zh-Hant` in hreflang**, documented with those exact codes as its own
    examples; self-reference and bidirectionality are mandatory; `x-default` is for "when no other
    language/region matches the user's browser setting."
11. **giscus mapping vocabulary** — `'pathname' | 'url' | 'title' | 'og:title' | 'specific' | 'number'`,
    with `data-term` accompanying `specific`; `availableLanguages` includes `en`/`zh-CN`/`zh-TW`/`zh-HK`
    and excludes `ms`/`ta`. **Corrected 2026-10-01** (§11.2 item 49): the routable set is
    `availableLanguages` plus `gsw`, `zh-Hans` and `zh-Hant` — `ar be bg ca cs da de en eo es eu fa fr
    gr hbs he hu id it ja kh ko nl pl pt ro ru th tr uk uz vi zh-CN zh-TW zh-HK gsw zh-Hans zh-Hant` —
    verified from `lib/i18n.tsx` and the live routes; `ms` and `ta` still 404.
12. **Noto Sans Tamil is SIL OFL 1.1** — `notofonts/tamil` `OFL.txt`.

Settled in the **v2.1 verification pass**, from vendor documentation and source — these were open in
v2 and are no longer:

13. **Pagefind's browser JS API does expose a cross-language path** — `pagefind.mergeIndex(bundleUrl,
    {language: "…"})`, documented on the multisite page. The *primary* index's language is not
    overridable (hardcoded `<html lang>` detection); merging the same site's own bundle path is
    silently skipped by a `basePath.startsWith` guard, so the absolute URL must be passed. The
    Component UI's `lang` attribute swaps UI strings only, never the index. (§6.7)
14. **Pagefind UI custom translations: the Default UI option is `translations`**; the Component UI
    equivalent is `instance.setTranslations()` / `instance.setLanguage()`. Also established: UI-string
    resolution has **no language-script key**, so `<html lang="zh-Hant">` resolves to `zh.json`
    (Simplified) despite `zh-tw.json` shipping — `zh-Hant` needs explicit `translations` exactly as
    `ms` does. (§6.7)
15. **`upload-pages-artifact` tars with `--dereference --hard-dereference`**, so symlinks in `dist/`
    are materialized rather than rejected. "No symbolic or hard links" describes the resulting tar,
    not an input constraint. (§7.1)
16. **giscus strict mode matches a `<!-- sha1: <hash-of-term> -->` marker in the discussion body**, not
    the title, so discussions not created by the giscus bot are invisible under `data-strict="1"` until
    the marker is added. (§6.8, §7.4)
17. **giscus `data-lang` is routed into the widget's iframe URL**, so an unroutable value 404s the
    iframe rather than degrading — which is why the `ms`/`ta` → `en` mapping is mandatory and
    config-validated. (§6.8)

Settled during the **Phase 1 implementation**, by measurement under bb 1.13.219:

18. **CJK and Tamil heading slugs are preserved verbatim** — the risk the design carried from v1 does
    not materialize. `你好世界` → `你好世界`; `வணக்கம் உலகம்` → `வணக்கம்-உலகம்` with grapheme
    clusters intact; `你好 World 123` → `你好-world-123`. **But the slugger is not GitHub-style**:
    punctuation is preserved (`Hello, World!` → `hello,-world!`, `100% Done` → `100%-done`), space
    runs are not collapsed, and a tab survives into the id — invalid HTML, and the one genuine defect.
    Recorded as characterization tests in `test/clogem/markdown_test.clj`; see the risk table.
19. **`bb --config <other>/bb.edn <task>` keeps the working directory** while resolving `:paths`
    against the other bb.edn — the mechanism §7.3's workflow depends on, exercised on every CI run.
20. **The fswatcher pod's absence degrades cleanly to `--poll`.** Reproduced again in this session
    (the pod download fails behind the sandbox proxy), and the polling watcher was verified
    end-to-end: file change → detected → rebuild in ~30 ms → served.
21. **Build speed, Phase 4 Task A (§11.3 item 11).** Native babashka 1.13.219, 4 cores, Linux; median
    of three; `--no-write --no-search` unless noted. 0.2.0 (`03249b7`) → Task A:
    `util/damerau-levenshtein` on ~19-character strings ~22 ms → ~0.5 ms a call (~44×, identical
    results; the pre-flight measured ~60×); analysing a synthetic 300-article site (400 files) 4.40 s → 0.25 s;
    building it 7.7 s → 1.6 s (3.3 s with `CLOGEM_JOBS=1`); the demo (227 pages) 0.68 s → 0.37 s
    (0.55 s with `CLOGEM_JOBS=1`), with Pagefind 1.0 s → 0.66 s; `bb test` 37 s (404 tests) → 35 s
    (430 tests, of which the 26 new ones take ~4.6 s). A rebuild with no change writes 0 files. The
    figures are this container's; the shape, not the seconds, is the claim.

Explicitly **still not** verified: release *dates* for the Pages action
majors (the session's proxy blocks `api.github.com`, and a summarized read of the releases page gave
conflicting years, so no date is asserted); whether `EchoJustus.github.io`'s branch protection would
reject a `github-actions[bot]` push; and the five-language Pagefind build itself, which remains a
**Phase 3** acceptance test.

## Appendix B — Primary research reports

Thirteen verified research reports underpin this document:

| # | Report | Topic |
|---|---|---|
| 01 | [vdoing-features](research/01-vdoing-features.md) | vdoing feature inventory |
| 02 | [vdoing-conventions](research/02-vdoing-conventions.md) | exact `getSidebarData` / `setFrontmatter` / `handlePage` algorithms |
| 03 | [cryogen](research/03-cryogen.md) | Cryogen as candidate foundation |
| 04 | [quickblog](research/04-quickblog.md) | quickblog as candidate foundation |
| 05 | [eden-fabricate](research/05-eden-fabricate.md) | Eden + Fabricate; Eden's i18n model |
| 06 | [clojure-ssg-survey](research/06-clojure-ssg-survey.md) | the wider Clojure SSG landscape |
| 07 | [markdown-libraries](research/07-markdown-libraries.md) | markdown parsing under bb |
| 08 | [search-syntax-highlighting](research/08-search-syntax-highlighting.md) | Pagefind + Chroma |
| 09 | [comments-deployment](research/09-comments-deployment.md) | comment systems; **v1's** cross-repo deploy design |
| 10 | [dev-server-live-reload](research/10-dev-server-live-reload.md) | http-kit, SSE, file watching |
| 11 | [styling-assets](research/11-styling-assets.md) | CSS strategy, dark mode, icons |
| **12** | **[i18n-multilingual](research/12-i18n-multilingual.md)** | **new in v2** — i18n prior art, Pagefind multilingual internals, hreflang, typography, China-feature replacements |
| **13** | **[pages-actions-deploy](research/13-pages-actions-deploy.md)** | **new in v2** — Pages artifact flow, action versions, `GITHUB_TOKEN` contract, permalink-mechanism comparison |

Note that **report 09 Part B is superseded** by report 13 for everything deployment-related; its Part A
(comment systems) still stands, amended only by v2's mapping change (§6.8).

Key primary sources across the corpus: vdoing source + doc.xugaoyi.com; cryogen-core 0.5.1 source;
quickblog @ 0637fab; anteoas/eden; fabricate-site/fabricate; magnars/stasis; cjohansen/powerpack;
babashka deps.edn/CHANGELOG (issue #1825); nextjournal/markdown CHANGELOG; pagefind.app docs +
Pagefind source (`Cargo.toml`, `fossick/mod.rs`, `fossick/parser.rs`); alecthomas/chroma releases;
giscus source (`lib/i18n.tsx`, `components/Configuration.tsx`); GitHub Pages + Actions docs and
`github/docs` content source; `actions/{checkout,configure-pages,upload-pages-artifact,deploy-pages}`
and `actions/starter-workflows`; Google Search Central *Localized versions of your pages*; W3C
*Language tags in HTML and XML*; gohugoio/hugoDocs; ultrabug/mkdocs-static-i18n; vitepress.dev;
docusaurus.io; notofonts/tamil; readium.org CSS defaults; indexnow.org; lambdaisland/garden;
babashka/http-server + pod-babashka-fswatcher sources.


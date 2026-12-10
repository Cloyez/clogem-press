# Engineering History & Archaeological Archive

This directory preserves **100% of `clogem-press`'s historical design reasoning, empirical verification benchmarks, and per-task engineering logs** with zero deletion.

As `clogem-press` matured through Phases 0–5, the root documents (`README.md`, `DESIGN.md`, and `CHANGELOG.md`) accumulated nearly 9,000 lines of inline `v1` → `v2` → `v2.1` amendment trails, fix-round postmortems, and per-test checklists. Separating those records into `history/` keeps the living root documentation fast to read and strictly present-tense while retaining every historical decision, measurement, and audit trail verbatim for maintainers and `git blame` / docstring cross-references.

## Archive Contents

| File | Origin | What it preserves |
| --- | --- | --- |
| [`design-chronicle.md`](design-chronicle.md) | [`../DESIGN.md`](../DESIGN.md) §11 + historical §§1–10 blocks | **100% verbatim** `DESIGN.md` §11 (`v2` changelog, `v2.1` verification pass, `§11.2` Phase 2 & Phase 3 implementation items 1–50, `§11.3` Phase 4 implementation items 1–22, and Phase 5 known-limitation resolutions), plus the original Clojure SSG ecosystem survey tables, rejected-alternative debates, multi-round `bb dev` amendment trails, day-by-day phase estimates, `D-1`..`D-15` proposal narratives, and the 20-row risk table. |
| [`empirical-notes.md`](empirical-notes.md) | [`../DESIGN.md`](../DESIGN.md) Appendices A & B | **100% verbatim** empirical probes and container benchmarks (items 1–21: Babashka 1.13.219 built-ins, `nextjournal/markdown` CJK/Tamil heading slugs, `http-kit` SSE live reload, `fswatcher` 2,002 ms default debounce vs. `:delay-ms 100`, Pagefind `zh-Hans`/`zh-Hant` `charabia` segmentation & `mergeIndex` behaviour, giscus `<!-- sha1: ... -->` strict-mode body markers and `data-lang` iframe routing, and Phase 4 parallel build speedups) plus the 13 primary [`../research/`](../research/) report citations. |
| [`changelog-archive.md`](changelog-archive.md) | [`../CHANGELOG.md`](../CHANGELOG.md) (original 3,678 lines) | **100% verbatim** per-task engineering changelog covering `Phase 0 + Phase 1`, `0.1.0`, `0.1.1`, `0.2.0`, `0.3.0` (Tasks `A`, `B1`, `B2a`, `B2b`, `C`, `D`, `E1a`, `E1b`, `E2`, `F`, `G`, `P4 follow-ups`, and support-page rounds `SP.1`–`SP.9`), and `Phase 5` audit logs, including full test-by-test inventories and native-speaker review notes. |
| [`migrating-from-peer-frameworks.md`](migrating-from-peer-frameworks.md) | `docs/01.Guide/40.migrating-from-vdoing.md` | Archived `bb migrate` operational guide for importing legacy peer knowledge-base repositories (6-/16-char permalinks, `.vuepress/` config & plugin audit mapping, and giscus strict-mode `<!-- sha1: ... -->` discussion migration). |

## Living Documentation Map

For current, present-tense documentation and operational references, start here instead:

- **Quick start, 4 site morphologies, authoring conventions & CLI reference:** [`../README.md`](../README.md)
- **Annotated `site.edn` schema & defaults:** [`../config.example.edn`](../config.example.edn)
- **Theme customization, active languages, external static pages, privacy & CSP reference:** [`../docs/configuration-and-security.md`](../docs/configuration-and-security.md)
- **Present-tense system architecture & technical contracts:** [`../DESIGN.md`](../DESIGN.md)
- **Concise release changelog (Keep a Changelog):** [`../CHANGELOG.md`](../CHANGELOG.md)
- **Clogem Support hub page operational manual:** [`../support/README.md`](../support/README.md)
- **Primary research corpus (reports 01–13):** [`../research/`](../research/)

## Searching Historical Decision & Round IDs

Source comments and test docstrings across `src/` and `test/` cite historical decision IDs and round labels. Use the table below to jump straight to the matching archive file:

| Citation Pattern | Era / Scope | Primary Archive File | Example Search Pattern |
| --- | --- | --- | --- |
| `D-1` .. `D-15` | Foundational `v1` / `v2` / `v2.1` architectural decisions | [`design-chronicle.md`](design-chronicle.md) | `D-11` or `D-14` |
| `D-P2-1` .. `D-P2-14` | Phase 2 (`0.1.0` / `0.1.1`) core vdoing parity & near-miss rules | [`design-chronicle.md`](design-chronicle.md), [`changelog-archive.md`](changelog-archive.md) | `D-P2-14` |
| `D-P3-1` .. `D-P3-15` | Phase 3 (`0.2.0`) i18n, SEO, Pagefind, Tamil fonts & giscus | [`design-chronicle.md`](design-chronicle.md), [`changelog-archive.md`](changelog-archive.md) | `D-P3-8` or `D-P3-15` |
| `D-P4-1` .. `D-P4-18` | Phase 4 (`0.3.0`) accessible modes, Chroma, dev loop & parity | [`design-chronicle.md`](design-chronicle.md), [`changelog-archive.md`](changelog-archive.md) | `D-P4-11` or `D-P4-17` |
| `§11.2 item <1..50>` | Numbered Phase 2 (`1–29`) & Phase 3 (`30–50`) implementation amendments | [`design-chronicle.md`](design-chronicle.md) (under `## 11.2`) | `^37\. \*\*` or `item 46` |
| `§11.3 item <1..22>` | Numbered Phase 4 (`0.3.0`) implementation decisions & corrections | [`design-chronicle.md`](design-chronicle.md) (under `## 11.3`) | `^12\. \*\*` or `item 17` |
| `P4-A` .. `P4-G`, `B2b.1`, `D.1`..`D.4`, `E1a.1`, `E1b.2` | Phase 4 task & fix-round audit logs | [`changelog-archive.md`](changelog-archive.md), [`design-chronicle.md`](design-chronicle.md) | `### Fixed \(E1b\.2\)` or `P4-D\.2` |
| `SP.1` .. `SP.9` | Support page five-language & LXGW WenKai subsetting rounds | [`changelog-archive.md`](changelog-archive.md), [`design-chronicle.md`](design-chronicle.md) | `SP\.7` |
| `Appendix A item <1..21>` | Empirical sandbox benchmarks & source-verified claims | [`empirical-notes.md`](empirical-notes.md) | `^21\. \*\*` |

Quick terminal lookup examples from the repository root:

```bash
# Ripgrep (macOS / Linux / Windows)
rg "D-P4-17|item 17" history/

# PowerShell
Select-String -Path "history/*.md" -Pattern "D-P4-17"
```

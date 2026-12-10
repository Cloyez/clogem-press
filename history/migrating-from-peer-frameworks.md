# Migrating from Peer Knowledge-Base Frameworks

> Archived from `docs/01.Guide/40.migrating-from-vdoing.md` so the primary `docs/` site focuses purely on `clogem-press`'s native authoring workflow while preserving full `bb migrate` operational reference details with zero loss.

Import an existing VuePress / `vuepress-theme-vdoing` knowledge-base repository into `clogem-press` without breaking legacy URLs or existing giscus comment threads.

## Running `bb migrate`

Point `--from` at your source repository root (containing `docs/`) or directly at its `docs/` directory, and pass a separate target directory with `--to`:

```bash
# Preview the migration and full audit report without writing files
bb --config ../clogem-press/bb.edn migrate --from ../old-vdoing-blog --to ../my-new-site --dry-run

# Perform the import and save a giscus migration checklist
bb --config ../clogem-press/bb.edn migrate \
  --from ../old-vdoing-blog \
  --to ../my-new-site \
  --giscus-map ../my-new-site/giscus-migration.md
```

What `bb migrate` does:
- Copies every Markdown and content file from `docs/` into `<to>/content/` **byte-for-byte unchanged**, skipping `.vuepress/`, `node_modules/`, `.git/`, and `dist/`.
- Copies `.vuepress/public/` (when non-empty) into `<to>/public/` and enables `:content {:static-dir "public"}` so existing `/img/...` URLs continue to resolve.
- Populates `<to>/permalinks.edn` (when absent) from every imported article and catalogue permalink.
- Writes a starter `<to>/site.edn` (when absent, or when `--write-config` is passed; pass `--no-write-config` to skip) seeded with `title`, `description`, and `base` extracted from `.vuepress/config.{js,ts,cjs,mjs}`.
- Audits `.vuepress/` JS/TS config files and every Markdown file, printing a full compatibility report.

## Preserving front matter and 16-char permalinks

`clogem-press` treats permalinks as **opaque paths**, so every legacy permalink passes through untouched:

- Both modern 6-hex-character permalinks (`/pages/a1b2c3/`) and older 16-character permalinks (`/pages/0123456789abcdef/`) remain valid URLs and are recorded verbatim in `permalinks.edn`.
- Unquoted YAML timestamps (`date: 2026-08-01 09:30:00`) are normalized at parse time to the same internal representation as quoted dates (`date: "2026-08-01 09:30:00"`), so old and new posts sort cleanly together.
- Catalogue pages using `data.key` work identically to `data.path`.

## Migrating existing giscus discussions

`clogem-press` keys giscus threads on each article's bare permalink (`data-mapping="specific"`, `data-term="/pages/xxxxxx/"`) with strict matching enabled (`data-strict="1"`), so every language variant of an article shares **one** discussion thread.

> **Warning — Strict mode requires a body marker, not just a new title:**
> Under `data-strict="1"`, giscus looks for `<!-- sha1: <sha1-of-term> -->` inside the **discussion body**, not only the discussion title. Retitling an existing GitHub Discussion without adding the marker leaves the thread invisible and causes the next comment to open a duplicate discussion.

If your site has pre-existing discussions:

1. Run `bb migrate` with `--giscus-map giscus-migration.md` (or read the markers printed at the end of the migration report).
2. For each existing discussion, perform **both** updates:
   - Retitle the discussion to the article's bare permalink (`term`, for example `/pages/a1b2c3/`).
   - Append the exact HTML comment marker to the discussion body:

```html
<!-- sha1: 9f86d081884c7d659a2feaa0c55ad015a3bf4f1b -->
```

3. Verify one migrated article in your browser (via `bb dev` on `http://localhost:1888/`) to confirm the old comments appear before announcing the switch.

Sites with no prior discussions need no manual action — giscus creates new threads with the marker automatically.

## Reviewing the audit report

`bb migrate` scans `.vuepress/` config files and Markdown content for items that need attention:

### Plugins

| Status | VuePress / vdoing plugin | clogem-press equivalent |
|---|---|---|
| Built-in | `one-click-copy`, `last-updated`, `sitemap`, `feed` | Enabled natively (`:highlight :copy-button`, `:theme :last-updated`, `:seo :sitemap`, `:seo :feeds`). |
| Replaced | `fulltext-search`, `thirdparty-search`, `algolia` | Pagefind (`:search {:provider :pagefind}`). |
| Replaced | `vssue`, `gitalk`, `valine`, `twikoo`, `waline`, `artalk` | giscus (`:comments {:provider :giscus ...}`). |
| Replaced | `baidu-tongji`, `google-analytics` | `:analytics` (`:ga4`, `:plausible`, or `:umami`). |
| Removed | `baidu-autopush`, `baiduPush` | Use `sitemap.xml` with Search Console / Bing Webmaster Tools or `bb indexnow`. |
| Deferred / Plugin API v1 | `zooming`, `tabs`, `demo-block`, `flowchart`, `mathjax` / `katex`, `mermaid` | Self-hosted `:markdown :math` (KaTeX) and official Plugin API v1 modules (`:tabs`, `:diagrams`, `:zoom`, `:tikz`). |

### `themeConfig` and front-matter keys

- **Mapped keys:** camelCase vdoing keys (such as `pageStyle`, `defaultMode`, `sidebarDepth`, `htmlModules`, `editLinks`, `updateBar`, `prevLinks`, `nextLinks`) map directly to kebab-case paths in `site.edn`. Note that `sidebarOpen: false` inverts to `:theme {:sidebar-collapsed true}`.
- **Implicit keys:** `sidebar` (structured tree is always generated), `smoothScroll`, `iconfontCssFile` (replaced by vendored SVG sprite icons), `editLinkText` (`i18n/<lang>.edn`), `searchPlaceholder`, and `activeHeaderLinks` are handled automatically and can be removed.
- **Deferred keys:** `navbar` (site-wide and `navbar: false` front matter), `search: false` front matter, and `algolia` are deferred past v1.
- **Dropped keys:** `searchMaxSuggestions`, `displayAllHeaders`, `sidebarHoverTriggerOpen`, nav `target` / `rel`, `sidebar: 'auto'`, and custom `sidebar` arrays/objects were removed.
- **Unsupported containers:** any `::: name` block outside the built-in container set (`note`, `tip`, `warning`, `danger`, `details`, `theorem`, `right`, `center`, `left`, `cardList`, `cardImgList`) is reported with file and line number.

## Post-migration checklist

1. Set `:site :url` (your origin, without `:base` repeated) and finish porting `:nav`, `:theme`, `:comments`, and `:analytics` in `site.edn`.
2. Run `bb doctor` and resolve every reported error and warning.
3. Preview locally with `bb dev` and verify internal links, catalogues, search, and code highlighting.
4. Run `bb build` and deploy via `bb release` or `.github/workflows/publish.yml`.

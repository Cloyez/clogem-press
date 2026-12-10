# Plugin API v1 Reference & Author Guide

`clogem-press` provides a first-class, pure-Clojure/Babashka **Plugin API (`:api-version 1`)** designed around three core principles:

1. **Zero Core Bloat**: Core `clogem-press` ships with `:deps {}` in its `bb.edn` and zero unused JavaScript or CSS. Sites that do not configure `:plugins` pay zero runtime or bundle cost.
2. **Per-Page Zero-Overhead Emission**: Plugin stylesheets, scripts, `<head>` metadata, and static/WASM/font bundles are collected **per rendered page** (`*page-collector*`). A page without tabs, diagrams, or content images loads **zero bytes** from those plugins.
3. **100% Self-Hosted, Reproducible & `:site :base`-Safe**: Plugins never inject external `<script src="https://cdn...">` tags into readers' browsers and **never write directly to `dist/`**. All plugin assets are emitted through `clogem.plugins` into isolated, fingerprinted namespaces under `<out>/clogem/plugins/<plugin-slug>/`, with verified SHA-256 build-time caching for heavy upstream assets.

Official plugins are maintained in the [`cloyez/clogem-press-plugins`](https://github.com/Cloyez/clogem-press-plugins) monorepo (`:tabs`, `:diagrams`, `:zoom`), and third-party authors can publish standalone Git repositories, organization monorepos, or single-file local plugins using the exact same API.

---

## 1. Installing & Configuring Plugins in a Site

Configure plugins under the top-level `:plugins` vector in `site.edn`. Each entry is a map supporting `:ns`, `:path`, `:opts`, and `:enabled` (default `true`).

### 1.1 Mode A: Git or Maven Dependencies via a Site's `bb.edn`

While the `clogem-press` generator itself keeps `:deps {}`, a **content site** can declare its own `bb.edn` (or `deps.edn`) specifying pinned Git, Maven, or `:local/root` dependencies — either a standalone third-party plugin repository or individual modules from a monorepo via `:deps/root`. Whenever `:plugins` includes an enabled `:ns` entry, `clogem-press` automatically resolves `<site-dir>/bb.edn` (falling back to `<site-dir>/deps.edn`) `:deps` and `:paths` via `babashka.deps/add-deps` — even when you invoke Babashka against the generator's config via `bb --config /path/to/clogem-press/bb.edn <task>`:

```clojure
;; my-site/bb.edn
{:deps
 {;; 1. Selective single plugin from the official monorepo via :deps/root
  io.github.cloyez/clogem-press-plugins$tabs
  {:git/url  "https://github.com/Cloyez/clogem-press-plugins.git"
   :git/tag  "v0.1.0"
   :git/sha  "0123456789abcdef0123456789abcdef01234567"
   :deps/root "tabs"}

  ;; 2. Or pull all official plugins at once via the monorepo root deps.edn
  io.github.cloyez/clogem-press-plugins
  {:git/url  "https://github.com/Cloyez/clogem-press-plugins.git"
   :git/tag  "v0.1.0"
   :git/sha  "0123456789abcdef0123456789abcdef01234567"}

  ;; 3. Standalone third-party plugin repository
  io.github.author/clogem-plugin-katex
  {:git/tag "v0.2.0"
   :git/sha "89abcdef0123456789abcdef0123456789abcdef"}}}
```

Then activate the namespaces in `site.edn`:

```clojure
;; my-site/site.edn
{:site {:title "My Knowledge Base"}

 :plugins
 [{:ns   clogem-plugin.tabs
   :opts {:style :pills
          :remember-selection true}}

  {:ns   clogem-plugin.diagrams
   :opts {:theme :auto}}

  {:ns      clogem-plugin.zoom
   :enabled true
   :opts    {:margin 24}}

  ;; Custom var name when a namespace exports something other than `plugin`:
  {:ns   author.katex/math-plugin
   :opts {:macros {}}}]}
```

### 1.2 Mode B: Zero-Deps Local `:path` (Directories or Single `.clj` Files)

You do **not** need a `bb.edn` or Git dependency to use local or vendored plugins. Point `:path` (resolved relative to `site.edn`'s directory) at either a plugin directory or a `.clj` file:

```clojure
;; my-site/site.edn
{:plugins
 [;; Directory with deps.edn (or src/ + resources/) — namespace is auto-discovered!
  {:path "plugins/tabs"
   :opts {:style :underline}}

  ;; Directory with explicit :ns (useful when a directory holds multiple namespaces)
  {:path "../clogem-press-plugins"
   :ns   clogem-plugin.diagrams
   :opts {:theme :auto}}

  ;; Single-file site-local plugin
  {:path "plugins/callout.clj"}

  ;; Temporarily disabled with zero load or runtime overhead
  {:path "plugins/experimental"
   :enabled false}]}
```

> [!TIP]
> **Identical Classpath Resource Resolution Across Every Mode**: When `:path` points to a plugin directory (reading `<dir>/deps.edn` `:paths`, defaulting to `["src" "resources"]`) or to a `.clj` file inside `.../src/...`, `clogem.plugins` automatically adds both `src/` and sibling `resources/` to Babashka's classpath. Consequently, `(clojure.java.io/resource "clogem_plugin/tabs/tabs.css")` works identically whether a plugin is loaded via Git `:deps`, `:local/root`, directory `:path`, or `.clj` file `:path`.

---

## 2. Plugin Descriptor Contract (`:api-version 1`)

Every plugin namespace exposes a public `plugin` var (or a custom var named via `{:ns my.ns/custom-var}`). The var may be either:
- a **descriptor map**: `(def plugin {...})`, or
- a **0-argument factory function** returning a descriptor map: `(defn plugin [] {...})`.

### 2.1 Descriptor Keys Overview

| Key | Required | Type | Description |
| --- | --- | --- | --- |
| `:id` | **Yes** | `keyword` | Unique plugin identifier (e.g. `:tabs` or `:acme/callout`). Normalized via `plugins/plugin-slug` (`:tabs` -> `"tabs"`, `:acme/callout` -> `"acme-callout"`), validated against `^[a-z0-9][a-z0-9-]*$`. Duplicate slugs across enabled plugins fail pre-build validation. |
| `:api-version` | **Yes** | `integer` | Must be `1`. Mismatched versions emit a `clogem.diag/error!` with an upgrade hint. |
| `:min-clogem-version` | No | `string` | Optional `"MAJOR.MINOR.PATCH"` semver floor checked against `(clogem.config/generator-version)`. |
| `:default-opts` | No | `map` | Default option values shallow-merged with user `:opts` via `(merge default-opts user-opts)`. |
| `:validate-opts` | No | `(fn [opts] ...)` | Validates merged `:opts` during `bb doctor` and pre-build checks. Returns `nil` / `[]` when valid, or a sequence of error strings or maps `{:level :error\|:warning :message "..." :hint "..."}`. |
| `:containers` | No | `map` or `(fn [opts] map)` | Maps container names (`"tabs"`) to block pre-pass handler functions. |
| `:code-fences` | No | `map` or `(fn [opts] map)` | Maps fenced code block languages (`"mermaid"`) to AST renderer functions. Claimed fences automatically bypass Chroma syntax highlighting. |
| `:ast-renderers` | No | `map` or `(fn [opts] map)` | Middleware map `{node-type (fn [next-renderer env] ...)}` wrapping `nextjournal.markdown` hiccup renderers. |
| `:page-transform` | No | `(fn [env] ...)` | Whole-page hiccup inspection/transformation hook executed once per rendered page. |
| `:assets` / `:styles` / `:scripts` / `:head` | No | `vector` | Optional static assets/tags emitted unconditionally on every page. Prefer emitting from hooks so pages that do not use your plugin stay 0-byte clean! |

---

## 3. The Four Extension Hooks & Per-Page Collection

During page rendering, `clogem-press` wraps each page in `(plugins/collect-page (fn [] ...))`, binding `plugins/*page-collector*`. Any hook can register per-page assets and `<head>` tags either by returning them in its result map (`{:assets [...] :styles [...] :scripts [...] :head [...]}`) or by calling `(plugins/emit! :my-plugin {...})`.

All emitted items are **deduplicated per page in insertion order** (including `<head>` elements sharing an HTML `:id`, such as `<script type="application/json" id="my-plugin-config">`).

### 3.1 `:containers` — Custom `::: name args` Markdown Containers

`:containers` is a map `{"tabs" handler-fn}` (or `(fn [merged-opts] {"tabs" handler-fn})`). Lookup is case-insensitive; the first registered plugin claiming a name wins.

`handler-fn` receives:

```clojure
{:cfg             cfg              ; full validated site config map
 :name            "tabs"           ; container name as written
 :args            "os-group"       ; optional trailing argument string on the opening ::: line (or nil)
 :body            "..."            ; raw container body joined with "\n"
 :body-lines      ["..." "..."]    ; raw container body as a vector of lines
 :indent          ""               ; leading 0-3 space indentation of the opening ::: fence
 :ctx             ctx              ; container/link context (:from-path, :lang, :strings, :rewrite-href)
 :opts            merged-opts      ; validated plugin options
 :cache-dir       "/.../plugins/tabs"
 :asset-url       (fn [rel-path])  ; returns <base>/clogem/plugins/<slug>/<rel-path>
 :render-markdown (fn [md-str])}   ; renders nested Markdown -> HTML string while preserving *page-collector*!
```

**Return value**: either an HTML `String`, or:

```clojure
{:html    "<div class=\"my-box\">...</div>"
 :assets  [{:path "box.css" :resource "my_plugin/box.css"}]
 :styles  ["box.css"]
 :scripts ["box.js"]
 :head    []}
```

> [!NOTE]
> **Nested Markdown & CommonMark Type-6 Blank-Line Safety**: Calling `(:render-markdown md-str)` inside a container handler preserves the outer `*page-collector*`, so a Mermaid code fence or nested container inside a tab automatically registers its own CSS/JS on that page. Furthermore, `plugins/dispatch-container` automatically sanitizes physical blank lines inside `<pre>`, `<textarea>`, and HTML attributes (`&#10;`) so CommonMark's Type-6 HTML block parser never splits your container HTML prematurely.

### 3.2 `:code-fences` — Custom Fenced Code Blocks

`:code-fences` is a map `{"mermaid" handler-fn}` or `(fn [merged-opts] {"mermaid" handler-fn, ...})`.
- Lookup is case-insensitive; first registered plugin wins.
- `(plugins/claimed-fences registry)` exposes the set of lower-cased fence names (e.g. `#{"mermaid" "flowchart" "sequence"}`) so Chroma pre-warming and highlighting skip them completely.

`handler-fn` receives:

```clojure
{:cfg       cfg
 :lang      "mermaid"              ; lower-cased fence language
 :code      "graph TD\n  A --> B"  ; raw code string inside the fence
 :info      "mermaid theme=forest" ; full raw info string after opening backticks
 :node      ast-node               ; nextjournal.markdown :code AST node
 :page-ctx  link-ctx               ; page/link context (:cfg, :lang, :from-path, ...)
 :opts      merged-opts
 :cache-dir "/.../plugins/diagrams"
 :asset-url (fn [rel-path])}
```

**Return value**: either a hiccup vector `[:div ...]`, or:

```clojure
{:hiccup  [:div.my-diagram ...]
 :assets  [...]
 :styles  ["diagrams.css"]
 :scripts ["mermaid.min.js" "diagrams.js"]
 :head    [[:script {:type "application/json" :id "my-diagram-cfg"}
            (hiccup2.core/raw (plugins/json-script-content {:theme "auto"}))]]}
```

### 3.3 `:ast-renderers` — Wrapping `nextjournal.markdown` AST Nodes

`:ast-renderers` maps `nextjournal.markdown` node keywords (`:image`, `:link`, `:heading`, `:table`, `:blockquote`, etc.) to middleware functions:

```clojure
:ast-renderers
{:image
 (fn [next-renderer {:keys [ctx node page-ctx opts asset-url]}]
   (let [base-hiccup (next-renderer ctx node)] ; 1-arity (next-renderer node) also works
     {:hiccup [:figure.my-figure base-hiccup]
      :assets [{:path "figure.css" :resource "my_plugin/figure.css"}]
      :styles ["figure.css"]}))}
```

### 3.4 `:page-transform` — Whole-Page Hiccup Inspection & Transformation

`:page-transform` runs over the rendered page hiccup, making it ideal for plugins like `:zoom` that inspect whether matching elements exist on the page before emitting any CSS or JS:

```clojure
:page-transform
(fn [{:keys [cfg page-ctx hiccup opts cache-dir asset-url]}]
  (if (page-needs-widget? hiccup)
    {:hiccup  hiccup
     :assets  [{:path "widget.js" :resource "my_plugin/widget.js"}]
     :scripts ["widget.js"]}
    {:hiccup hiccup}))
```

---

## 4. Multi-File, WASM & Font Asset Bundling

> [!IMPORTANT]
> **Strict House Rule**: Plugins **MUST NEVER** write files directly to `dist/` (`(:out (:build cfg))`) and **MUST NEVER** create symbolic links. Every plugin asset must be declared through `:assets` descriptors so `clogem.plugins/materialize-assets` and `write-assets!` can validate relative paths, rewrite CSS `url(...)` fingerprints, and isolate files under `<out>/clogem/plugins/<plugin-slug>/`.

### 4.1 All 5 Supported `:assets` Descriptor Forms

```clojure
;; 1. Inline string or byte[] content
{:path "generated.css" :content ".my-box { color: var(--accent); }"}

;; 2. Single classpath resource (via clojure.java.io/resource)
{:path "tabs.css" :resource "clogem_plugin/tabs/tabs.css"}

;; 3. Single verified file on disk (e.g. returned by plugins/ensure-cached-file!)
{:path "mermaid.min.js" :source cached-file-path}

;; 4. Whole directory tree on disk (e.g. WASM + .dump + fonts/ from ensure-cached-archive!)
{:dir-source unpacked-cache-dir
 :prefix     ""}                  ; optional subpath prefix under <out>/clogem/plugins/<slug>/

;; 5. Classpath resource directory (works for both file-backed checkouts and .jar deps)
{:resource-dir "clogem_plugin/tikz/public"
 :prefix       ""}
```

Every emitted path is strictly validated: no `..`, no leading `/`, no `\`, no `.git` segments, and no symlinks.

### 4.2 Verified Build-Time Download & Archive Caching (`ensure-cached-file!` & `ensure-cached-archive!`)

Heavy plugins (such as Mermaid ~2.5 MB or TeX/TikZ WASM + font bundles) should **not** commit multi-megabyte prebuilt binaries into Git and **must not** load third-party CDNs in the reader's browser. Instead, fetch and verify them at build time into the shared user cache (`<tools/cache-root>/plugins/<plugin-slug>/`):

```clojure
;; Single file (e.g. mermaid.min.js)
(let [js-path (plugins/ensure-cached-file!
               cfg
               :my-plugin
               {:url        "https://example.org/releases/v1.2.0/engine.min.js"
                :sha256     "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
                :filename   "engine.min.js"
                :version    "1.2.0"
                :env        "CLOGEM_MY_ENGINE_JS"     ; offline CI / air-gapped override
                :local-path (:engine-path opts)})]    ; site.edn :opts override
  {:assets  [{:path "engine.min.js" :source js-path}]
   :scripts ["engine.min.js"]})

;; Multi-file .tar.gz or .zip archive (e.g. engine.js + tex.wasm + core.dump + fonts/*.woff2)
(let [bundle-dir (plugins/ensure-cached-archive!
                  cfg
                  :tikz
                  {:url        "https://example.org/releases/v1.0.0/tikz-bundle.tar.gz"
                   :sha256     "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
                   :archive    :tar.gz                ; :tar.gz or :zip
                   :version    "1.0.0"
                   :env        "CLOGEM_TIKZ_BUNDLE_DIR"
                   :local-path (:bundle-dir opts)})]
  {:assets  [{:dir-source bundle-dir :prefix ""}]
   :styles  ["tikzjax.css"]
   :scripts ["tikzjax.js"]})
```

**Why `:dir-source` works under any `:site {:base "/subpath/"}`**:
- All files inside `bundle-dir` keep their exact relative paths on disk under `<out>/clogem/plugins/<slug>/` (e.g. `tikzjax.js`, `tikzjax.css`, `tex.wasm`, `core.dump`, `fonts/cmr10.woff2`).
- `<link>` and `<script>` tags in HTML carry `<base>/clogem/plugins/<slug>/tikzjax.js?v=<8-char-sha256>`.
- Relative `url("fonts/cmr10.woff2")` references inside `.css` files are automatically rewritten to `url("fonts/cmr10.woff2?v=<font-fp>")`.
- Inside classic `<script defer>` files, resolve sibling `.wasm` / `.dump` assets relative to `document.currentScript.src`:
  ```js
  const scriptBase = new URL(".", document.currentScript.src);
  const wasmUrl = new URL("./tex.wasm", scriptBase).href;
  ```
  And inside ES module scripts (`{:src "engine.mjs" :module? true}`), use `new URL("./tex.wasm", import.meta.url).href`. Both resolve cleanly whether `:site :base` is `"/"` or `"/my-project/"`!

---

## 5. Client-Side Theme, Accessibility & i18n Best Practices

1. **Use Theme CSS Custom Properties**: Style components with `var(--mainBg)`, `var(--customBlockBg)`, `var(--textColor)`, `var(--textColorSubtle)`, `var(--borderColor)`, `var(--accent)`, `var(--blurBg)`, `var(--codeBg)`, `var(--codeColor)`, and `var(--focusRing, var(--accent))` so your UI automatically adapts to all 4 colour modes (`light`, `read`, `dark`, `auto`) and all 7 visual presets at WCAG-AA contrast.
2. **Re-initialize on In-Place Article Language Switches**: When a reader switches an article's language via `.clogem-article-langs`, `clogem-press` swaps `<article class="clogem-article">` in place and dispatches `clogem:article-lang-change`. Listen for it idempotently:
   ```js
   document.addEventListener("clogem:article-lang-change", initMyPlugin);
   ```
3. **Graceful No-JS Degradation**: Server-rendered HTML should remain readable when JavaScript is disabled (e.g., visible panels in `:tabs`, `<pre><code>` source in `:diagrams`).
4. **Guard Storage Access**: Never touch `localStorage` or `sessionStorage` unless opted in, and always wrap reads/writes in `try { ... } catch (e) {}`.

---

## 6. Minimal Custom Plugin Starter Template

Save as `plugins/badge/deps.edn` and `plugins/badge/src/my_site/badge.clj` (or load directly as `{:path "plugins/badge"}` in `site.edn`):

```clojure
;; plugins/badge/deps.edn
{:paths ["src" "resources"]}
```

```clojure
;; plugins/badge/src/my_site/badge.clj
(ns my-site.badge
  (:require [clojure.string :as str]
            [hiccup2.core :as h]))

(def badge-css
  ".my-callout { margin: 1rem 0; padding: 0.85rem 1rem; border-left: 4px solid var(--accent); background: var(--customBlockBg); border-radius: 0.375rem; }
   .my-callout__title { font-weight: 600; margin-bottom: 0.35rem; color: var(--textColor); }")

(defn validate-opts [opts]
  (when-not (string? (:default-title opts))
    [{:level   :error
      :message ":default-title must be a string."
      :hint    "Example: :opts {:default-title \"Note\"}"}]))

(defn render-callout [{:keys [args body opts render-markdown]}]
  (let [title (or (not-empty (str/trim (str args))) (:default-title opts))]
    {:html   (str (h/html
                   [:aside.my-callout
                    [:div.my-callout__title title]
                    [:div.my-callout__body (h/raw (render-markdown body))]]))
     :assets [{:path "callout.css" :content badge-css}]
     :styles ["callout.css"]}))

(def plugin
  {:id                 :my-site/callout
   :api-version        1
   :min-clogem-version "0.3.0"
   :default-opts       {:default-title "Highlight"}
   :validate-opts      validate-opts
   :containers         {"callout" render-callout}})
```

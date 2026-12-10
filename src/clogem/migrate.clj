;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.migrate
  "Import an existing VuePress / vuepress-theme-vdoing repository into a
  clogem-press site (DESIGN.md §6.8, §7.4, §8 Phase 5).

  Rules:
    - Markdown and front matter pass through byte-for-byte unchanged: every
      legacy 16-char permalink, date, category, tag and body is preserved
      verbatim.
    - Root-level `docs/README(.<lang>).md` maps to `content/index(.<lang>).md`
      when no corresponding `index(.<lang>).md` already exists, so VuePress/vdoing
      homepages render without manual renaming.
    - `.vuepress/public/` (when present and non-empty) copies to `<to>/public/`
      so legacy `/img/...` URLs keep working via `:content {:static-dir \"public\"}`.
    - `permalinks.edn` is populated in clogem-press's canonical ledger schema
      when absent at the target.
    - Every migrated article with a permalink gets its exact giscus strict-mode
      discussion-body marker (`<!-- sha1: <sha1(term)> -->`, §6.8).
    - JS/TS config files under `.vuepress/` and migrated Markdown files are
      audited for unsupported/replaced plugins, vdoing `themeConfig` keys
      (classified directly from `clogem.config/vdoing-keys`), deferred/removed
      front-matter keys, and unsupported custom containers.
    - `--dry-run` performs the full scan, giscus marker calculation and audit
      without creating or writing any files."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [clojure.pprint :as pprint]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.containers :as containers]
            [clogem.diag :as diag]
            [clogem.frontmatter :as fm]
            [clogem.model :as model]
            [clogem.scan :as scan]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Constants

(def skipped-dirs
  "Directory names skipped when copying a vdoing docs tree into `content/`."
  #{".vuepress" "node_modules" ".git" "dist"})

(def supported-containers
  "Lower-cased container names supported by clogem-press."
  (conj containers/known-containers "left"))

(def known-plugins
  "VuePress / vdoing plugins detected in `.vuepress/` JS/TS config files.
  Each entry carries `:id`, `:status` (:removed | :deferred | :replaced | :built-in),
  `:pattern` (matched against comment-stripped config text), and `:note`."
  [{:id      "baidu-autopush"
    :status  :removed
    :pattern #"(?i)['\"][^'\"]*baidu-autopush[^'\"]*['\"]|\bbaiduPush\b"
    :note    "China-oriented browser push was removed (DESIGN.md §6.10); use sitemap.xml with Search Console / Bing Webmaster Tools or `bb indexnow`."}
   {:id      "baidu-tongji"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*baidu-tongji[^'\"]*['\"]|\bbaiduTongji\b"
    :note    "Replaced by `:analytics {:provider :ga4 | :plausible | :umami}` (DESIGN.md §6.10)."}
   {:id      "zooming"
    :status  :deferred
    :pattern #"['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?zooming['\"]|(?i)['\"][^'\"]*vuepress-plugin-zooming['\"]"
    :note    "Image zoom is deferred past v1 (DESIGN.md §8)."}
   {:id      "medium-zoom"
    :status  :deferred
    :pattern #"(?i)['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?(?:plugin-)?medium-zoom['\"]"
    :note    "Image zoom is deferred past v1 (DESIGN.md §8)."}
   {:id      "tabs"
    :status  :deferred
    :pattern #"['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?tabs['\"]|(?i)['\"][^'\"]*vuepress-plugin-tabs['\"]"
    :note    "`::: tabs` container plugin is deferred past v1 (DESIGN.md §8)."}
   {:id      "demo-block"
    :status  :deferred
    :pattern #"(?i)['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?demo-(?:block|container)['\"]"
    :note    "`demo-block` / `demo-container` is deferred past v1 (DESIGN.md §8)."}
   {:id      "flowchart"
    :status  :deferred
    :pattern #"['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?flowchart['\"]|(?i)['\"][^'\"]*vuepress-plugin-flowchart['\"]"
    :note    "Flowchart rendering is deferred past v1 (DESIGN.md §8)."}
   {:id      "mathjax"
    :status  :deferred
    :pattern #"(?i)['\"][^'\"]*mathjax[^'\"]*['\"]"
    :note    "MathJax rendering is deferred past v1 (DESIGN.md §8)."}
   {:id      "katex"
    :status  :deferred
    :pattern #"(?i)['\"][^'\"]*(?:katex|texmath)[^'\"]*['\"]"
    :note    "KaTeX rendering is deferred past v1 (DESIGN.md §8)."}
   {:id      "mermaid"
    :status  :deferred
    :pattern #"(?i)['\"][^'\"]*mermaid[^'\"]*['\"]"
    :note    "Mermaid diagram rendering is deferred past v1 (DESIGN.md §8)."}
   {:id      "one-click-copy"
    :status  :built-in
    :pattern #"(?i)['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?(?:one-click-copy|code-copy)['\"]"
    :note    "Built-in: code copy buttons are on by default (`:highlight {:copy-button true}`)."}
   {:id      "last-updated"
    :status  :built-in
    :pattern #"(?i)['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?(?:plugin-)?last-updated['\"]"
    :note    "Built-in: enable `:theme {:last-updated true}` to read git commit dates."}
   {:id      "fulltext-search"
    :status  :replaced
    :pattern #"(?i)['\"](?:(?:@vuepress/(?:plugin-)?search)|(?:@[^'\"]*/)?(?:vuepress-plugin-)?(?:fulltext-search|thirdparty-search))['\"]"
    :note    "Replaced by Pagefind (`:search {:provider :pagefind}`, DESIGN.md §6.7)."}
   {:id      "algolia"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*(?:algolia|docsearch)[^'\"]*['\"]|\balgolia\s*:"
    :note    "Algolia is deferred past v1; use Pagefind (`:search {:provider :pagefind}`, DESIGN.md §6.7)."}
   {:id      "vssue"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*vssue[^'\"]*['\"]|\bvssue\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "gitalk"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*gitalk[^'\"]*['\"]|\bgitalk\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "valine"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*valine[^'\"]*['\"]|\bvaline\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "twikoo"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*twikoo[^'\"]*['\"]|\btwikoo\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "waline"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*waline[^'\"]*['\"]|\bwaline\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "artalk"
    :status  :replaced
    :pattern #"(?i)['\"][^'\"]*artalk[^'\"]*['\"]|\bartalk\s*:"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "vuepress-plugin-comment"
    :status  :replaced
    :pattern #"(?i)['\"](?:@[^'\"]*/)?vuepress-plugin-comment['\"]"
    :note    "Replaced by giscus (`:comments {:provider :giscus ...}`, DESIGN.md §6.8, §6.10)."}
   {:id      "sitemap"
    :status  :built-in
    :pattern #"['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?sitemap['\"]|(?i)['\"][^'\"]*vuepress-plugin-sitemap['\"]"
    :note    "Built-in: `sitemap.xml` is emitted by default when `:site :url` is set (`:seo {:sitemap true}`)."}
   {:id      "feed"
    :status  :built-in
    :pattern #"['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?(?:feed|rss)['\"]|(?i)['\"][^'\"]*vuepress-plugin-(?:feed|rss)['\"]"
    :note    "Built-in: per-language Atom feeds are emitted by default when `:site :url` is set (`:seo {:feeds true}`)."}
   {:id      "google-analytics"
    :status  :replaced
    :pattern #"(?i)['\"](?:@[^'\"]*/)?(?:vuepress-plugin-)?google-analytics['\"]"
    :note    "Replaced by `:analytics {:provider :ga4 :id \"G-...\"}`."}])

;; ---------------------------------------------------------------------------
;; Path helpers

(defn- fail!
  [msg & [hint data]]
  (throw (ex-info (str "clogem-press: migrate: " msg (when hint (str "\n  hint: " hint)))
                  (merge {:babashka/exit 1} data))))

(defn- unix-rel
  "Relative path of `p` under `root`, normalized with `/` separators."
  [root p]
  (str/replace (str (fs/relativize root p)) "\\" "/"))

(defn- norm-path-str
  [p]
  (let [s (str (fs/normalize (fs/absolutize p)))]
    (cond-> (str/replace s "\\" "/")
      (= "\\" java.io.File/separator) u/lower)))

(defn- same-or-inside?
  "True when `child` is the same path as `parent` or nested inside it."
  [parent child]
  (let [p (str/replace (norm-path-str parent) #"/+$" "")
        c (str/replace (norm-path-str child) #"/+$" "")]
    (or (= p c)
        (str/starts-with? c (str p "/")))))

(defn- walk-files
  "Recursively collect regular files under `root`, pruning any directory whose
  name is in `skip-dirs` and skipping OS/editor junk (`u/junk-file?`).
  Returns a vector of `[path rel-path]` sorted by `rel-path`."
  [root skip-dirs]
  (let [acc (transient [])]
    (letfn [(walk [dir]
              (when (fs/directory? dir)
                (doseq [p (sort-by #(str (fs/file-name %)) (fs/list-dir dir))
                        :let [nm (str (fs/file-name p))]]
                  (cond
                    (fs/directory? p {:nofollow-links true})
                    (when-not (contains? skip-dirs nm)
                      (walk p))

                    (and (fs/regular-file? p) (not (u/junk-file? p)))
                    (conj! acc [p (unix-rel root p)])))))]
      (walk root)
      (vec (sort-by second (persistent! acc))))))

(defn- markdown-file?
  [rel]
  (str/ends-with? (u/lower (str rel)) ".md"))

(def ^:private readme-filename-re
  #"(?i)^readme(\.[A-Za-z0-9-]+)?\.md$")

(defn- plan-content-files
  "Map root-level `README(.<lang>).md` files to `index(.<lang>).md` when
  `docs-root` does not already contain the corresponding `index(.<lang>).md`
  (case-insensitively). Returns `{:files [[src dst-rel] ...] :renamed-files [...]}`."
  [raw-files]
  (let [root-lower (into #{}
                         (comp (map second)
                               (remove #(str/includes? % "/"))
                               (map u/lower))
                         raw-files)]
    (loop [[[src rel] & more] raw-files
           taken   root-lower
           files   []
           renamed []]
      (if-not src
        {:files         (vec (sort-by second files))
         :renamed-files (vec (sort-by :from renamed))}
        (if-let [[_ suffix] (and (not (str/includes? rel "/"))
                                 (re-matches readme-filename-re rel))]
          (let [dst-rel   (str "index" (or suffix "") ".md")
                dst-lower (u/lower dst-rel)]
            (if (contains? taken dst-lower)
              (recur more taken (conj files [src rel]) renamed)
              (recur more
                     (conj taken dst-lower)
                     (conj files [src dst-rel])
                     (conj renamed {:from rel :to dst-rel}))))
          (recur more taken (conj files [src rel]) renamed))))))

(defn- nested-unnumbered-readme?
  "True when `rel` is an unnumbered `README(.<lang>).md` at depth >= 1 outside
  `_posts/` and `@pages/`."
  [rel]
  (and (str/includes? rel "/")
       (not (str/starts-with? rel "_posts/"))
       (not (str/starts-with? rel "@pages/"))
       (boolean (re-matches readme-filename-re (last (str/split rel #"/"))))))

;; ---------------------------------------------------------------------------
;; JS/TS config parsing & audit

(defn- js-config-files
  "Return `[path rel-from-docs-root]` for JS/TS config files under
  `<docs-root>/.vuepress/`, sorted by relative path."
  [docs-root]
  (let [vp (fs/path docs-root ".vuepress")]
    (if-not (fs/directory? vp)
      []
      (let [top (for [nm ["config.js" "config.ts" "config.cjs" "config.mjs"]
                      :let [f (fs/path vp nm)]
                      :when (fs/regular-file? f)]
                  [f (unix-rel docs-root f)])
            sub-dir (fs/path vp "config")
            sub (when (fs/directory? sub-dir)
                  (->> (walk-files sub-dir #{"node_modules" ".git"})
                       (filter (fn [[_ rel]] (re-find #"(?i)\.(?:[cm]?js|ts)$" rel)))
                       (map (fn [[p _]] [p (unix-rel docs-root p)]))))]
        (vec (sort-by second (concat top sub)))))))

(defn strip-js-comments
  "Remove `// ...` and `/* ... */` comments from JS/TS source while leaving
  quoted string literals (including URLs like `https://...`) intact."
  [s]
  (str/replace (str s)
               #"(?s)('(?:\\.|[^'\\])*'|\"(?:\\.|[^\"\\])*\"|`(?:\\.|[^`\\])*`)|/\*.*?\*/|//[^\r\n]*"
               (fn [[whole quoted]]
                 (cond
                   quoted quoted
                   (str/starts-with? whole "/*") " "
                   :else ""))))

(defn- unescape-js-str
  [s]
  (-> (str s)
      (str/replace "\\'" "'")
      (str/replace "\\\"" "\"")
      (str/replace "\\\\" "\\")))

(defn- extract-site-meta
  "Best-effort extraction of top-level `title`, `description`, and `base` string
  literals from `.vuepress/config.{js,ts,cjs,mjs}`."
  [config-entries]
  (let [main (first (filter (fn [[_ rel]]
                              (re-matches #"\.vuepress/config\.(?:[cm]?js|ts)" rel))
                            config-entries))]
    (if-not main
      {}
      (let [text (strip-js-comments (slurp (fs/file (first main))))
            ;; Prefer the top-level portion before `themeConfig:` so nested
            ;; social/nav `title:` fields are not mistaken for the site title.
            head (if-let [idx (str/index-of text "themeConfig")]
                   (subs text 0 idx)
                   text)
            grab (fn [src k]
                   (when-let [[_ sq dq]
                              (re-find (re-pattern
                                        (str "(?<![A-Za-z0-9_$.])['\"]?" k "['\"]?\\s*:\\s*(?:'((?:\\\\.|[^'\\\\])*)'|\"((?:\\\\.|[^\"\\\\])*)\")"))
                                       src)]
                     (u/blank->nil (unescape-js-str (or sq dq)))))
            title (or (grab head "title") (grab text "title"))
            desc  (or (grab head "description") (grab text "description"))
            base  (or (grab head "base") (grab text "base"))]
        (cond-> {}
          title (assoc :title title)
          desc  (assoc :description desc)
          base  (assoc :base (u/clean-url base)))))))

(defn audit-plugins
  "Detect known unsupported, deferred, replaced or built-in VuePress/vdoing
  plugins across `config-entries` (`[[path rel] ...]`)."
  [config-entries]
  (let [stripped (mapv (fn [[p rel]] [rel (strip-js-comments (slurp (fs/file p)))]) config-entries)]
    (->> known-plugins
         (keep (fn [{:keys [id status pattern note]}]
                 (let [files (->> stripped
                                  (keep (fn [[rel txt]] (when (re-find pattern txt) rel)))
                                  vec)]
                   (when (seq files)
                     {:plugin id :status status :note note :files files}))))
         (sort-by :plugin)
         vec)))

(def ^:private js-key-re
  ;; Match quoted property keys (`'key':` / `"key":`), skip string/template
  ;; literals that are values, or match unquoted property keys (`key:`) and
  ;; `themeConfig.<key>` assignments.
  #"(?s)(?:'([A-Za-z][A-Za-z0-9_]*)'|\"([A-Za-z][A-Za-z0-9_]*)\")\s*:|'(?:\\.|[^'\\])*'|\"(?:\\.|[^\"\\])*\"|`(?:\\.|[^`\\])*`|(?<![A-Za-z0-9_$.])([A-Za-z][A-Za-z0-9_]*)\s*:(?!:)|\bthemeConfig\.([A-Za-z][A-Za-z0-9_]*)")

(defn audit-theme-keys
  "Find vdoing `themeConfig` keys present in `.vuepress/` JS/TS config files
  and classify them directly using `clogem.config/vdoing-keys`."
  [config-entries]
  (let [found (reduce
               (fn [acc [p rel]]
                 (let [txt (strip-js-comments (slurp (fs/file p)))]
                   (reduce (fn [m [_ q1 q2 bare dot]]
                             (if-let [k (or q1 q2 bare dot)]
                               (if (contains? config/vdoing-keys k)
                                 (update m k (fnil conj (sorted-set)) rel)
                                 m)
                               m))
                           acc (re-seq js-key-re txt))))
               {} config-entries)
        classify (fn [bucket]
                   (->> found
                        (keep (fn [[k files]]
                                (let [[target status note hint] (get config/vdoing-keys k)]
                                  (when (= bucket status)
                                    (cond-> {:key k :status status :files (vec files)}
                                      target (assoc :target target)
                                      note   (assoc :note note)
                                      hint   (assoc :hint hint))))))
                        (sort-by :key)
                        vec))]
    {:mapped   (classify :ok)
     :dropped  (classify :dropped)
     :deferred (classify :deferred)
     :implicit (classify :implicit)}))

;; ---------------------------------------------------------------------------
;; Markdown scanning: containers, front-matter notes, ledger, giscus markers

(def ^:private code-open-re #"^(\s{0,3})(`{3,}|~{3,})(.*)$")
(def ^:private container-open-re #"^\s{0,3}:{3,}[ \t]*([A-Za-z0-9_-]+)(?:[ \t].*)?$")

(defn- code-close?
  [line {:keys [char len]}]
  (when-let [[_ _ fence] (re-matches #"^(\s{0,3})(`{3,}|~{3,})\s*$" line)]
    (and (= char (first fence)) (>= (count fence) len))))

(defn scan-unsupported-containers
  "Scan Markdown `body` (starting at 1-based line `start-line`) for custom
  `::: name` containers not in `supported-containers`, ignoring anything inside
  fenced code blocks."
  [rel body start-line]
  (let [lines (str/split (str body) #"\r?\n" -1)]
    (loop [i 0 code nil out (transient [])]
      (if (>= i (count lines))
        (persistent! out)
        (let [line (nth lines i)]
          (cond
            code
            (recur (inc i) (if (code-close? line code) nil code) out)

            (re-matches code-open-re line)
            (let [[_ _ fence info] (re-matches code-open-re line)]
              ;; CommonMark: backtick info strings cannot contain backticks.
              (if (and (= \` (first fence)) (str/includes? (str info) "`"))
                (recur (inc i) nil out)
                (recur (inc i) {:char (first fence) :len (count fence)} out)))

            (re-matches container-open-re line)
            (let [[_ nm] (re-matches container-open-re line)
                  lc     (u/lower nm)]
              (recur (inc i) nil
                     (if (contains? supported-containers lc)
                       out
                       (conj! out {:file rel :line (+ start-line i) :name nm}))))

            :else
            (recur (inc i) nil out)))))))

(defn- body-start-line
  "1-based line number where `:body` starts inside `:raw`."
  [{:keys [has-fm? raw body]}]
  (if-not has-fm?
    1
    (let [prefix (subs raw 0 (- (count raw) (count body)))]
      (inc (count (re-seq #"\r?\n" prefix))))))

(defn- front-matter-notes-for
  "Inspect parsed front matter `fm` of `rel` for deferred or removed vdoing keys."
  [rel fm]
  (let [sidebar (:sidebar fm)
        sidebar-str (when (or (string? sidebar) (keyword? sidebar))
                      (u/lower (str/trim (if (keyword? sidebar) (name sidebar) sidebar))))]
    (cond-> []
      (false? (:navbar fm))
      (conj {:file rel :key :navbar :value false :status :deferred
             :note "`navbar: false` is deferred past v1 (DESIGN.md §8); every page shows the navbar."})

      (false? (:search fm))
      (conj {:file rel :key :search :value false :status :deferred
             :note "`search: false` is deferred past v1 (DESIGN.md §8); per-page search toggle is ignored."})

      (= "auto" sidebar-str)
      (conj {:file rel :key :sidebar :value sidebar :status :removed
             :note "`sidebar: 'auto'` was removed (DESIGN.md §8); clogem-press always generates the sidebar from the directory tree."})

      (or (sequential? sidebar) (map? sidebar))
      (conj {:file rel :key :sidebar :value sidebar :status :removed
             :note "Custom `sidebar` arrays/objects were removed (DESIGN.md §8); clogem-press always generates the sidebar from the directory tree."})

      (nested-unnumbered-readme? rel)
      (conj {:file rel :key :filename :value (last (str/split rel #"/")) :status :skipped
             :note "clogem-press skips unnumbered `README.md` files in numbered directories unless renamed (e.g. `00.intro.md`) or turned into a Catalogue page."}))))

(defn- index-page-fm?
  [rel fm]
  (boolean (or (str/starts-with? rel "@pages/")
               (:categoriesPage fm)
               (:tagsPage fm)
               (:archivesPage fm))))

(defn- ledger-key-and-lang
  "Derive `[implicit-key lang-str]` for a migrated Markdown file `rel`,
  matching `clogem.scan` and `clogem.model/implicit-key`."
  [rel fm]
  (let [segs     (str/split rel #"/")
        filename (peek segs)
        dirs     (pop segs)
        default-cfg config/defaults
        ;; Normalize langs lookup map so default language suffixes work cleanly
        locales  (get-in default-cfg [:langs :locales])
        cfg      (assoc-in default-cfg [:langs :by-lower]
                           (into {} (map (fn [k] [(u/lower (name k)) k])) (keys locales)))
        lang-from-fm (when-let [l (:lang fm)] (name l))
        ;; Posts under `_posts/...`
        post?    (= "_posts" (first dirs))]
    (if post?
      (let [fsegs    (str/split filename #"\." -1)
            body0    (vec (butlast fsegs))
            last-seg (peek body0)
            lang-hit (when (>= (count body0) 2) (config/lang-for-suffix cfg last-seg))
            stem     (str/join "." (if lang-hit (butlast body0) body0))
            dir-key  (str/join "/" dirs)
            lang     (or lang-from-fm (some-> lang-hit name) "en")]
        [(str dir-key "||" stem) lang])
      (let [parsed  (scan/parse-filename cfg filename)
            dir-key (if (seq dirs) (str "/" (str/join "/" dirs)) "")]
        (if (and (not (:error parsed)) (not (:skip parsed)))
          [(str dir-key "|" (:order parsed) "|" (:title parsed))
           (or lang-from-fm (some-> (:lang parsed) name) "en")]
          (let [stem (str/replace filename #"(?i)\.md$" "")]
            [(str dir-key "||" stem) (or lang-from-fm "en")]))))))

(defn- file-display-title
  [rel fm]
  (or (some-> (:title fm) str u/blank->nil)
      (-> (last (str/split rel #"/"))
          (str/replace #"(?i)\.md$" "")
          (str/replace #"^\d+\." ""))))

(defn giscus-marker-for
  "Compute `{:file :title :term :sha1 :marker}` for an article with `permalink`
  per DESIGN.md §6.8 & §7.4 (`term` is bare permalink with no base or language
  prefix, normalized via `clogem.util/clean-url`)."
  [rel title permalink]
  (let [term (u/clean-url (str permalink))
        hex  (u/sha1-hex term)]
    {:file   rel
     :title  title
     :term   term
     :sha1   hex
     :marker (str "<!-- sha1: " hex " -->")}))

(defn- analyse-markdown-files
  "Parse all Markdown files in `content-files` (read-only) to extract:
    - `:permalinks` (canonical ledger `:permalinks` map)
    - `:giscus-markers` (vector sorted by `:file`, deduplicated by `:term`)
    - `:front-matter-notes`
    - `:unsupported-containers`"
  [content-files]
  (let [ledger-entries (atom {})
        giscus-raw     (atom [])
        fm-notes       (atom [])
        bad-containers (atom [])]
    (doseq [[p rel] content-files
            :when (markdown-file? rel)]
      (let [[parsed _ds] (diag/collecting (fm/read-file p))
            fm-map       (or (:front-matter parsed) {})
            raw-pl       (:permalink fm-map)
            valid-pl     (when (and raw-pl (not (str/blank? (str raw-pl)))
                                    (not (u/unsafe-permalink? raw-pl)))
                           (u/clean-url (str raw-pl)))
            home?        (true? (:home fm-map))
            idx-page?    (index-page-fm? rel fm-map)
            page-comp?   (some? (:pageComponent fm-map))
            non-article? (or home? idx-page? page-comp? (false? (:article fm-map)))]
        ;; Front-matter audit notes
        (doseq [n (front-matter-notes-for rel fm-map)]
          (swap! fm-notes conj n))
        ;; Custom container audit
        (doseq [c (scan-unsupported-containers rel (:body parsed) (body-start-line parsed))]
          (swap! bad-containers conj c))
        ;; Permalink ledger (matches clogem-press's model/ledger-from-model:
        ;; excludes root home and @pages/ index pages, includes articles and catalogues)
        (when (and valid-pl (not home?) (not idx-page?))
          (let [[ikey lang] (ledger-key-and-lang rel fm-map)]
            (swap! ledger-entries update valid-pl
                   (fn [prev]
                     (if prev
                       (-> prev
                           (update :langs #(vec (sort (distinct (conj % lang)))))
                           (update :paths #(vec (sort (distinct (conj % rel))))))
                       {:key   ikey
                        :langs [lang]
                        :paths [rel]})))))
        ;; giscus strict-mode discussion body markers (articles with comments enabled)
        (when (and valid-pl (not non-article?) (not (false? (:comment fm-map))))
          (swap! giscus-raw conj
                 (giscus-marker-for rel (file-display-title rel fm-map) valid-pl)))))
    (let [;; Deduplicate by :term after sorting by :file so shared-permalink
          ;; variants produce a single discussion thread marker.
          giscus-markers (->> @giscus-raw
                              (sort-by :file)
                              (reduce (fn [[seen acc] m]
                                        (if (contains? seen (:term m))
                                          [seen acc]
                                          [(conj seen (:term m)) (conj acc m)]))
                                      [#{} []])
                              second)]
      {:permalinks             (into (sorted-map) @ledger-entries)
       :giscus-markers         giscus-markers
       :front-matter-notes     (vec (sort-by (juxt :file (comp name :key)) @fm-notes))
       :unsupported-containers (vec (sort-by (juxt :file :line) @bad-containers))})))

;; ---------------------------------------------------------------------------
;; Writing outputs

(defn- starter-site-edn
  [site-meta has-static?]
  (let [site (cond-> {:title (or (:title site-meta) "Migrated site")
                      :url   ""
                      :base  (or (:base site-meta) "/")}
               (:description site-meta) (assoc :description (:description site-meta)))
        content (cond-> {:dir "content"
                         :write-front-matter true}
                  has-static? (assoc :static-dir "public"))]
    (str ";; Starter site.edn generated by `bb migrate`.\n"
         ";; Review the migration audit report and set :site :url before publishing.\n"
         (with-out-str
           (pprint/pprint {:site    site
                           :content content
                           :search  {:provider :pagefind}})))))

(defn format-giscus-map
  "Render `:giscus-markers` as a Markdown checklist for migrating pre-existing
  giscus discussions to `data-mapping=\"specific\"` + `data-strict=\"1\"` (DESIGN.md §6.8)."
  [markers]
  (str "# giscus Strict-Mode Discussion Migration Checklist\n\n"
       "For each pre-existing GitHub Discussion, perform **both** steps before switching\n"
       "to `data-mapping=\"specific\"` with `data-strict=\"1\"` (DESIGN.md §6.8, §7.4):\n\n"
       "1. Retitle the discussion to the bare permalink (`term`).\n"
       "2. Append the exact HTML comment marker line (`<!-- sha1: ... -->`) to the discussion **body**.\n\n"
       (if (empty? markers)
         "_No articles with permalinks found._\n"
         (str "| File | Title | Discussion Title (`data-term`) | Body Marker |\n"
              "|---|---|---|---|\n"
              (str/join "\n"
                        (for [{:keys [file title term marker]} markers]
                          (str "| `" file "` | " (str/replace (str title) "|" "\\|")
                               " | `" term "` | `" marker "` |")))
              "\n"))))

(defn- copy-files!
  [files dst-root]
  (doseq [[src rel] files
          :let [dst (fs/path dst-root rel)]]
    (fs/create-dirs (fs/parent dst))
    (fs/copy src dst {:replace-existing true})))

;; ---------------------------------------------------------------------------
;; Report printing

(defn- path-str [p]
  (str/join " " (map str p)))

(defn- print-report!
  [{:keys [docs-root to-dir copied-files renamed-files copied-static permalinks giscus-markers
           plugins theme-keys front-matter-notes unsupported-containers
           config-written? ledger-written? giscus-map-path dry-run?]}]
  (println (str "clogem-press migrate" (when dry-run? " [dry-run]") ": "
                (str/replace (str docs-root) "\\" "/")
                " → "
                (str/replace (str to-dir) "\\" "/")))
  (println (format "  content files : %d%s"
                   (count copied-files) (if dry-run? " (would copy to content/)" " copied to content/")))
  (when (seq renamed-files)
    (doseq [{:keys [from to]} renamed-files]
      (println (format "  renamed       : %s → %s%s"
                       from to (if dry-run? " (would rename)" "")))))
  (println (format "  static files  : %d%s"
                   (count copied-static)
                   (cond
                     (zero? (count copied-static)) ""
                     dry-run? " (would copy .vuepress/public/ to public/)"
                     :else " copied from .vuepress/public/ to public/")))
  (println (format "  permalinks    : %d%s"
                   (count permalinks)
                   (cond
                     ledger-written? " (wrote permalinks.edn)"
                     dry-run? " (would write permalinks.edn if absent)"
                     :else " (kept existing permalinks.edn)")))
  (println (format "  site.edn      : %s"
                   (cond
                     config-written? "wrote starter site.edn"
                     dry-run? "not written (--dry-run)"
                     :else "kept existing site.edn")))
  (when (seq plugins)
    (println "\nPlugins detected in .vuepress/ config:")
    (doseq [{:keys [plugin status note]} plugins]
      (println (format "  - [%s] %s — %s" (name status) plugin note))))
  (let [{:keys [dropped deferred implicit mapped]} theme-keys]
    (when (or (seq dropped) (seq deferred) (seq implicit) (seq mapped))
      (println "\nvdoing themeConfig keys audit:")
      (when (seq dropped)
        (println "  Dropped (removed in clogem-press):")
        (doseq [{:keys [key]} dropped]
          (println (str "    - " key))))
      (when (seq deferred)
        (println "  Deferred past v1:")
        (doseq [{:keys [key note]} deferred]
          (println (str "    - " key (when note (str " — " note))))))
      (when (seq implicit)
        (println "  Implicit (handled automatically):")
        (doseq [{:keys [key note]} implicit]
          (println (str "    - " key (when note (str " — clogem-press " note))))))
      (when (seq mapped)
        (println "  Mapped to site.edn:")
        (doseq [{:keys [key target note]} mapped]
          (println (str "    - " key " → " (path-str target)
                        (when note (str " (" note ")"))))))))
  (when (seq front-matter-notes)
    (println "\nFront-matter audit notes:")
    (doseq [{:keys [file key status note]} front-matter-notes]
      (println (format "  - [%s] %s (%s): %s" (name status) file (name key) note))))
  (when (seq unsupported-containers)
    (println "\nUnsupported custom containers:")
    (doseq [{:keys [file line name]} unsupported-containers]
      (println (format "  - %s:%d ::: %s" file line name))))
  (when (seq giscus-markers)
    (println "\ngiscus strict-mode discussion body markers (DESIGN.md §6.8, §7.4):")
    (println "  Retitle each existing discussion to its term AND append the sha1 comment to its body:")
    (doseq [{:keys [file term marker]} giscus-markers]
      (println (format "  - %s | %s | %s" file term marker)))
    (when (and giscus-map-path (not dry-run?))
      (println (str "  wrote giscus checklist → " (str/replace (str giscus-map-path) "\\" "/"))))))

;; ---------------------------------------------------------------------------
;; Entrypoint

(defn run!
  "Import a VuePress/vdoing site from `:from` into `:to`.

  Options:
    :from         (required) path to vdoing repo root (containing `docs/`) or docs root itself
    :to           target clogem-press site directory (default: current working directory)
    :dry-run      when true, scan and print the full audit report without writing any files
    :write-config when true, write/overwrite starter `site.edn`; when nil, write only if absent;
                  when false, never write `site.edn`
    :giscus-map   optional file path to write the giscus strict-mode migration checklist"
  [{:keys [from to dry-run write-config giscus-map] :as _opts}]
  (when (str/blank? (str from))
    (fail! "--from <dir> is required."
           "Pass the path to your existing VuePress/vdoing repository or its docs/ directory."))
  (let [from-dir (fs/normalize (fs/absolutize (fs/path from)))]
    (when-not (fs/directory? from-dir)
      (fail! (str "source directory does not exist or is not a directory: " from-dir)))
    (let [docs-sub  (fs/path from-dir "docs")
          docs-root (if (fs/directory? docs-sub) docs-sub from-dir)
          to-dir    (fs/normalize (fs/absolutize (fs/path (or (u/blank->nil (str to)) "."))))
          content-dir (fs/path to-dir "content")]
      (when (and (fs/exists? to-dir) (not (fs/directory? to-dir)))
        (fail! (str "target path exists and is not a directory: " to-dir)))
      (when (or (same-or-inside? from-dir to-dir)
                (same-or-inside? docs-root to-dir)
                (same-or-inside? content-dir docs-root))
        (fail! (str "target directory " to-dir " must not be the same as or inside source directory " from-dir ".")
               "Choose a separate target directory with --to <dir> to avoid a recursive copy."))
      (let [dry-run?      (boolean dry-run)
            raw-files     (walk-files docs-root skipped-dirs)
            {:keys [files renamed-files]} (plan-content-files raw-files)
            content-files files
            vp-public     (fs/path docs-root ".vuepress" "public")
            static-files  (if (fs/directory? vp-public)
                            (walk-files vp-public #{".git"})
                            [])
            config-files  (js-config-files docs-root)
            site-meta     (extract-site-meta config-files)
            plugins       (audit-plugins config-files)
            theme-keys    (audit-theme-keys config-files)
            md-audit      (analyse-markdown-files content-files)
            permalinks    (:permalinks md-audit)
            giscus-markers (:giscus-markers md-audit)
            site-edn-path (fs/path to-dir "site.edn")
            ledger-path   (fs/path to-dir "permalinks.edn")
            write-cfg?    (and (not dry-run?)
                               (not (false? write-config))
                               (or (true? write-config)
                                   (not (fs/exists? site-edn-path))))
            write-ledger? (and (not dry-run?)
                               (not (fs/exists? ledger-path)))
            giscus-dest   (when-let [gm (u/blank->nil (str giscus-map))]
                            (fs/normalize (fs/absolutize (fs/path gm))))]
        (when-not dry-run?
          (fs/create-dirs to-dir)
          (fs/create-dirs content-dir)
          (copy-files! content-files content-dir)
          (when (seq static-files)
            (let [pub-dir (fs/path to-dir "public")]
              (fs/create-dirs pub-dir)
              (copy-files! static-files pub-dir)))
          (when write-ledger?
            (model/write-ledger! {:clogem/site-dir (str to-dir)
                                  :content {:permalinks-file "permalinks.edn"}}
                                 {:version 1
                                  :permalinks permalinks
                                  :tombstones {}}))
          (when write-cfg?
            (u/write-source! site-edn-path (starter-site-edn site-meta (boolean (seq static-files)))))
          (when giscus-dest
            (when-let [par (fs/parent giscus-dest)]
              (fs/create-dirs par))
            (spit (fs/file giscus-dest) (format-giscus-map giscus-markers))))
        (let [result {:copied-files           (mapv second content-files)
                      :renamed-files          renamed-files
                      :copied-static          (mapv second static-files)
                      :permalinks             permalinks
                      :giscus-markers         giscus-markers
                      :plugins                plugins
                      :theme-keys             theme-keys
                      :front-matter-notes     (:front-matter-notes md-audit)
                      :unsupported-containers (:unsupported-containers md-audit)
                      :config-written?        (boolean write-cfg?)
                      :dry-run?               dry-run?}]
          (print-report! (assoc result
                                :docs-root docs-root
                                :to-dir to-dir
                                :ledger-written? (boolean write-ledger?)
                                :giscus-map-path giscus-dest))
          result)))))

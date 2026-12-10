;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.render
  "Page-map assembly and export (DESIGN.md §5.2 step 5).

  A site is a map from URL path to a thunk returning hiccup — stasis's shape,
  and the reason the whole pipeline stays testable as pure data. Export walks
  that map, renders each entry, and writes `<uri>index.html`.

  The exporter **copies** assets, never symlinks. v2.1 (V15) established that
  this is a house rule rather than a platform constraint —
  `actions/upload-pages-artifact` tars with `--dereference`, so a symlink would
  be materialized rather than rejected. It is still the right default: a
  dereferenced symlink ships its target's full bytes against the 1 GB published
  site cap, which is how a 58 MB tool binary ends up in a deploy by accident."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [clogem.assets :as assets]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.gitlog :as gitlog]
            [clogem.highlight :as highlight]
            [clogem.i18n :as i18n]
            [clogem.markdown :as markdown]
            [clogem.math :as math]
            [clogem.model :as model]
            [clogem.pages :as pages]
            [clogem.plugins :as plugins]
            [clogem.search :as search]
            [clogem.seo :as seo]
            [clogem.static-pages :as static-pages]
            [clogem.theme-ops :as theme-ops]
            [clogem.theme.catalogue :as catalogue]
            [clogem.theme.home :as home]
            [clogem.theme.indexes :as indexes]
            [clogem.theme.layout :as layout]
            [clogem.theme.page :as page]
            [clogem.theme.parity :as parity]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Link context

(defn link-context
  "What `clogem.markdown/rewrite-href` needs to resolve a link: the article
  table, a path index for `.md` links, and the reader's language."
  [{:keys [cfg articles] :as _model} model lang from-path]
  {:cfg cfg
   :articles articles
   :lang lang
   :from-path from-path
   ;; the containers' default titles come from the page's language (§6.4 rule 2)
   :strings (:strings model)
   :dev? (:clogem/dev? cfg)
   :by-rel-path (:by-rel-path model)
   :url-for (fn [group l]
              (u/url-encode-path (model/variant-url cfg group (model/best-variant group l))))})

(defn- rel-path-index
  "Index every variant's path — both its full repo-relative path and its bare
  filename — so a relative `.md` link resolves the way an author expects."
  [model]
  (reduce
   (fn [idx [_pl g]]
     (reduce (fn [idx [_lang v]]
               (let [rel  (u/lower (str (:rel-path v)))
                     base (u/lower (str (fs/file-name (:path v))))]
                 (-> idx
                     (assoc rel g)
                     (assoc (str "./" base) g)
                     (update base #(or % g)))))
             idx (:variants g)))
   {} (:articles model)))

;; ---------------------------------------------------------------------------
;; Files outside the numbered tree: index.md and @pages/
;;
;; Resolved and parsed during analyse (`pages/site-files`, D.2.1 fix A); a
;; model built some other way gets them resolved here, as a fallback.

(def localized-file
  "See `clogem.pages/localized-file`."
  pages/localized-file)

(defn- site-file
  "The cached {:path :own? :front-matter :body} `lang` reads for `rel`, or nil."
  [model rel lang]
  (get-in model [:site-files [rel lang]]))

(defn- content-rel
  "A site file's path as a diagnostic names it: relative to the content
  directory, `/`-separated."
  [cfg p]
  (cond-> (str (fs/relativize (config/content-dir cfg) (fs/path (str p))))
    (= "\\" java.io.File/separator) (str/replace "\\" "/")))

(defn index-paths
  "{kind → site-relative root path} for every enabled index: the `@pages/`
  file's `permalink:` when it has one, else the default. An unsafe one
  (`u/unsafe-permalink?`) never reaches here — `pages/site-files` reports
  and drops it — but falls back to the default too, as a backstop."
  [model]
  (let [cfg (:cfg model)]
    (into {}
          (for [{:keys [kind default-path] :as k} (pages/enabled-kinds cfg)
                :let [pl (u/blank->nil
                          (str (get-in (site-file model (pages/file-rel k) (config/default-lang cfg))
                                       [:front-matter :permalink])))]]
            [kind (u/clean-url (if (and pl (not (u/unsafe-permalink? pl))) pl default-path))]))))

;; ---------------------------------------------------------------------------
;; Page map

(defn seo-info
  "What a page's `<head>` and the sitemap say about it (D-P3-2): its own URI,
  its language and — on a page that has one — its equivalence set
  ({lang → uri} over every language copy, itself included) with the
  `x-default` URI, which `:seo :x-default :primary` makes `primary`.
  `alt-for` nil means no set: a pagination page past the first is
  self-canonical only, because page N of a list holds different articles in
  each language."
  [cfg lang self alt-for primary]
  (cond-> {:lang lang :canonical self}
    alt-for (assoc :alternates (into (array-map)
                                     (keep (fn [l] (when-let [u (alt-for l)] [l u])))
                                     (config/lang-keys cfg))
                   ;; `:seo :x-default`; :primary, the only value config
                   ;; accepts, is the bare identity URL `primary`
                   :x-default (case (get-in cfg [:seo :x-default] :primary)
                                :primary primary))))

(defn- with-seo
  "Attach the page's `seo-info` to its render thunk, where the sitemap reads
  it back (`page-seo`); a stub carries `:clogem/stub` instead."
  [f m]
  (with-meta f m))

(defn page-seo
  "The `seo-info` a page-map thunk carries, or nil (a redirect stub)."
  [f]
  (:clogem/seo (meta f)))

(defn- paginate
  "[[page-number ids] …] over `ids`, `per-page` at a time; at least one page."
  [ids per-page]
  (map-indexed (fn [i chunk] [(inc i) chunk])
               (or (seq (partition-all per-page ids)) [[]])))

(defn- index-pages
  "Every `/categories/…`, `/tags/…` and `/archives/` URI, per language, for the
  enabled kinds (D-P2-3). Slugs are `util/slug` of the raw key — lower-cased,
  whitespace and Windows-illegal characters collapsed to `-`, a reserved
  device name suffixed with `_` (§11.2 item 5); the URI keeps Unicode
  verbatim (that is the directory written) and hrefs percent-encode it."
  [model ctx-for]
  (let [{:keys [cfg]} model
        paths    (:index-paths model)
        per-page (max 1 (long (or (get-in cfg [:theme :per-page]) 10)))]
    (apply concat
           (for [lang (config/lang-keys cfg)
                 {:keys [kind title-key] :as k} (pages/enabled-kinds cfg)
                 :let [root  (get paths kind)
                       {file* :path own? :own? :as sf} (site-file model (pages/file-rel k) lang)
                       ;; the page's own language decides the title (§6.4 rule 2):
                       ;; a user-written `title:` counts only from that language's
                       ;; own @pages file (or the site default's, on the default
                       ;; language); everywhere else the theme string is used
                       title (or (when own?
                                   (some-> sf :front-matter :title u/blank->nil))
                                 (i18n/tr (ctx-for lang {}) title-key))
                       ;; a user-authored body renders above the list (D-P2-6) —
                       ;; only from the language's OWN file (§6.4 rule 2)
                       body  (fn []
                               (when (and file* own?)
                                 (let [b (:body sf)]
                                   (when-not (str/blank? b)
                                     (markdown/render b (link-context model model lang (str file*)))))))
                       base  {:kind kind :page-kind kind :title title
                              :root-uri (model/site-url cfg lang root)
                              :href-for (fn [k] (model/site-url cfg lang (str root (u/slug k) "/")))
                              ;; Task E2: the @pages file's `pageClass`, on every
                              ;; page of this index; warned about from its first
                              ;; page, in its own language (`own-file`)
                              :page-fm (or (:front-matter sf) {})}
                       own-file (when (and file* own?) (content-rel cfg file*))
                       index (get model kind)
                       ;; the file whose `permalink:` put this index where it is
                       src   (let [d (site-file model (pages/file-rel k) (config/default-lang cfg))]
                               (when (u/blank->nil (str (get-in d [:front-matter :permalink])))
                                 (some-> (:path d) str)))
                       m     (fn [seo] (cond-> {:clogem/seo seo} src (assoc :clogem/source src)))]]
             (concat
              (if (= kind :archives)
                (let [seo (seo-info cfg lang (model/site-url cfg lang root)
                                    (fn [l] (model/site-url cfg l root))
                                    (model/site-url cfg (config/default-lang cfg) root))]
                  [[(model/site-url cfg lang root)
                    (with-seo
                      (fn []
                        (indexes/archives
                         (ctx-for lang (assoc base
                                              :seo seo
                                              :alt-url (fn [l] (model/site-url cfg l root))
                                              :page-body (body)
                                              :page-file own-file
                                              :archives index))))
                      (m seo))]])
                ;; the overview: the bar, then EVERY article paginated below
                ;; it (DESIGN.md §1, as vdoing's /categories/ and /tags/ do) —
                ;; a site whose articles carry no tags still lists them
                (let [pages (paginate (:posts model) per-page)
                      total (count pages)]
                  (for [[n page-ids] pages
                        :let [seo (seo-info cfg lang (model/paged-url cfg lang root n)
                                            (when (= 1 n) #(model/paged-url cfg % root 1))
                                            (model/paged-url cfg (config/default-lang cfg) root 1))]]
                    [(model/paged-url cfg lang root n)
                     (with-seo
                     (fn []
                       (indexes/overview
                        (ctx-for lang (assoc base
                                             :seo seo
                                             :index index :ids page-ids
                                             :page n :total total
                                             :page-url (fn [n] (model/paged-url cfg lang root n))
                                             :alt-url (fn [l] (model/paged-url cfg l root n))
                                             :page-file (when (= 1 n) own-file)
                                             :page-body (when (= 1 n) (body))))))
                     (m seo))])))
              ;; one filtered list per category/tag, paginated
              (when (not= kind :archives)
                (for [[k ids] index
                      :let [sub   (str root (u/slug k) "/")
                            pages (paginate ids per-page)
                            total (count pages)]
                      [n page-ids] pages
                      :let [seo (seo-info cfg lang (model/paged-url cfg lang sub n)
                                          (when (= 1 n) #(model/paged-url cfg % sub 1))
                                          (model/paged-url cfg (config/default-lang cfg) sub 1))]]
                  [(model/paged-url cfg lang sub n)
                   (with-seo
                   (fn []
                     (indexes/filtered
                      (ctx-for lang (assoc base
                                           :seo seo
                                           :index index :current k :ids page-ids
                                           :page n :total total
                                           :page-url (fn [n] (model/paged-url cfg lang sub n))
                                           :alt-url (fn [l] (model/paged-url cfg l sub n))))))
                   (m seo))])))))))

(defn- home-front-matter
  "The homepage options for `lang`: its own `index.<lang>.md` when it has
  one, else the site-default `index.md` — list options are site-wide unless
  a language overrides them. The BODY, by contrast, comes only from the
  language's own file (§6.4 rule 2: chrome language ≡ content language)."
  [model lang]
  (let [{f :path own? :own? :as sf} (site-file model "index" lang)]
    {:fm   (or (:front-matter sf) {})
     :body (when (and own? sf (not (str/blank? (:body sf)))) (:body sf))
     :path (some-> f str)
     :own? (boolean (and f own?))}))

(defn- home-pages
  "Each language's home and its /page/N/ continuations (D-P2-5): the list is
  sticky ++ (posts minus sticky); `postList: detailed` paginates by
  [:theme :per-page], `simple` caps at `simplePostListLength`, `none` shows
  the body only."
  [model ctx-for]
  (let [{:keys [cfg]} model
        per-page (max 1 (long (or (get-in cfg [:theme :per-page]) 10)))
        ids      (home/home-ids model)
        plan     (into {}
                       (for [lang (config/lang-keys cfg)
                             :let [{:keys [fm body path own?]} (home-front-matter model lang)
                                   mode (home/post-list-mode fm)
                                   pages (if (= mode :detailed) (paginate ids per-page) [[1 ids]])]]
                         [lang {:fm fm :body body :path path :own? own? :pages pages}]))
        page-uri (fn [l n]
                   ;; the same page under `l` when it has one, else `l`'s home
                   (if (<= n (count (get-in plan [l :pages])))
                     (model/paged-url cfg l "/" n)
                     (model/home-url cfg l)))]
    (for [lang (config/lang-keys cfg)
          :let [{:keys [fm body path own? pages]} (get plan lang)
                total (count pages)]
          [n page-ids] pages
          :let [seo (seo-info cfg lang (model/paged-url cfg lang "/" n)
                              (when (= 1 n) #(model/home-url cfg %))
                              (model/home-url cfg (config/default-lang cfg)))]]
      [(model/paged-url cfg lang "/" n)
       (with-seo
       (fn []
         (let [lc  (link-context model model lang path)
               ctx (ctx-for lang {:page-kind :home
                                  :seo seo
                                  :home-fm fm
                                  ;; P4-E1a: names the file in a front-matter
                                  ;; warning, from its own language only
                                  :home-path (when own? path)
                                  ;; P4-E1a.1 item 5: inherited from the
                                  ;; site-default language's `index.md`
                                  :home-fm-lang (when (and path (not own?)) (config/default-lang cfg))
                                  ;; Task E2: `pageClass`, warned about from the
                                  ;; first page of the file's own language
                                  :page-fm fm
                                  :page-file (when (and own? (= 1 n)) (content-rel cfg path))
                                  :body (when body (markdown/render body lc))
                                  :ids page-ids :page n :total total
                                  :page-url (fn [n] (model/paged-url cfg lang "/" n))
                                  :alt-url (fn [l] (page-uri l n))
                                  :rewrite-href (fn [h] (markdown/rewrite-href lc h))
                                  :excerpt (fn [group vl]
                                             (let [v (get-in group [:variants vl])]
                                               (markdown/excerpt
                                                (:body v)
                                                (link-context model model lang (:rel-path v)))))})]
           (home/home ctx)))
       {:clogem/seo seo :clogem/source path})])))

(defn- resolve-target
  "A front matter `prev:`/`next:` value: a permalink or a relative `.md`
  path → the group it names, or nil (with a warning) when it names nothing."
  [model from-path v]
  (let [s (str v)]
    (or (get-in model [:articles (u/clean-url s)])
        (get-in model [:by-rel-path (u/lower s)])
        (get-in model [:by-rel-path (u/lower (str "./" s))])
        (do (diag/warn! from-path (str "front matter prev/next names an unknown page: " s))
            nil))))

(defn- neighbour
  "The prev or next link of an article page: front matter `false` hides it,
  `true` is `model/neighbours`' and a permalink or `.md` path overrides the
  model's order; without one, `:theme :prev-links` / `:next-links` false
  (vdoing's prevLinks / nextLinks, release 0.3.0) hides it, else
  `model/neighbours`. The page's own value wins whenever it is set, as in
  vdoing's PageNav.vue. The target is the reader's own variant when the
  neighbour has one (model/best-variant)."
  [model lang variant _group k pl]
  (let [fm-v (get-in variant [:front-matter k])
        on?  (not (false? (get-in model [:cfg :theme (if (= :prev k) :prev-links :next-links)])))
        g    (cond
               (false? fm-v) nil
               (true? fm-v)  (get-in model [:articles pl])
               (some? fm-v)  (resolve-target model (:rel-path variant) fm-v)
               on?           (get-in model [:articles pl]))]
    (when g
      (let [vl (model/best-variant g lang)]
        {:href  (model/variant-url (:cfg model) g vl)
         :title (get-in g [:variants vl :title])
         :lang  vl}))))

(defn- catalogue-node
  "The directory node a Catalogue page renders, or nil — with a warning —
  when the page names no directory or an unknown pageComponent, in which
  case the page falls back to its body (D-P2-8)."
  [model group from-path]
  (when-let [pc (:page-component group)]
    (let [nm (u/lower (str (:name pc)))]
      (cond
        (not= "catalogue" nm)
        (do (diag/warn! from-path (str "unknown pageComponent `" (:name pc)
                                       "`; rendering the markdown body instead.")
                        "Only `Catalogue` is supported (DESIGN.md §1.1).")
            nil)

        (nil? (model/catalogue-dir-key pc))
        (do (diag/warn! from-path "pageComponent Catalogue has no data.path (or data.key); rendering the body instead.")
            nil)

        :else
        (or (model/find-dir (:tree model) (model/catalogue-dir-key pc))
            (do (diag/warn! from-path
                            (str "pageComponent Catalogue path `" (model/catalogue-path pc)
                                 "` is not a directory in the content tree; rendering the body instead.")
                            "Use the numbered directory names exactly, e.g. `01.Guide/10.Basics`.")
                nil))))))

(defn toc-depth
  "The TOC depth of an article page: front matter `sidebarDepth` when it is an
  integer 0–5 (or a digit string — YAML authors quote things), else
  `[:theme :sidebar-depth]`. Anything else is a warning naming the file, not
  a silent fallback."
  [cfg variant]
  (let [v       (get-in variant [:front-matter :sidebarDepth])
        default (get-in cfg [:theme :sidebar-depth])
        n       (cond
                  (integer? v) v
                  (and (string? v) (re-matches #"\s*\d+\s*" v)) (parse-long (str/trim v))
                  :else nil)]
    (cond
      (nil? v)          default
      (and n (<= 0 n 5)) n
      :else (do (diag/warn! (:rel-path variant)
                            (str "front matter sidebarDepth: " (pr-str v)
                                 " is not an integer from 0 to 5; using " default "."))
                default))))

(declare jobs)

(defn- model-needs-tables-js?
  "True when either site-wide `(config/table-opts cfg)` or any page's
  `tables:` front matter resolves `:sticky-columns` to `>= 2`."
  [cfg model]
  (boolean
   (or (>= (:sticky-columns (config/table-opts cfg)) 2)
       (some #(>= (:sticky-columns (config/resolve-page-tables cfg (:front-matter %))) 2)
             (concat (for [g (vals (:articles model))
                           v (vals (:variants g))]
                       v)
                     (vals (:site-files model)))))))

(defn- prepare
  "The model as the pages and the pre-pass read it: the site files (a model
  built without `analyse` — a test calling model/build-model directly —
  resolves them here), loaded plugin registry (`plugins/ensure-loaded`), the
  path index for `.md` links, the UI strings, the index paths and which
  languages have a feed. Idempotent, so `render-site` can prepare once for the
  pre-pass and `page-map` reuse it."
  [model]
  (if (:clogem/prepared? model)
    (if (contains? (:cfg model) :clogem/plugins)
      model
      (assoc model :cfg (plugins/ensure-loaded (:cfg model))))
    (let [cfg   (plugins/ensure-loaded (:cfg model))
          model (cond-> (assoc model :cfg cfg)
                  (not (contains? model :site-files)) (assoc :site-files (pages/site-files cfg)))
          cfg   (cond-> cfg
                  (model-needs-tables-js? cfg model) (assoc :clogem/tables-js? true))]
      (assoc model
             :cfg cfg
             :by-rel-path (rel-path-index model)
             :strings (i18n/load-strings cfg)
             :index-paths (index-paths model)
             ;; which languages have an Atom feed, for autodiscovery (D-P3-3)
             :feed-langs (set (seo/feed-langs model))
             :clogem/prepared? true))))

(defn pre-parse
  "Phase 4 C (§11.3 item 10): every Markdown body a highlighted build
  renders, parsed ONCE, up front, `n` at a time — before the Chroma session
  exists, since whether the site has any code at all (`highlight/has-code?`
  over these ASTs) decides whether Chroma is fetched. Returns

    {:variants {source path → [ast diagnostics]}   ; article variants
     :sources  [[source path ast] …]}              ; every body, sorted by path

  `:sources` holds the article variants and the site files a page renders
  as a body (`index*.md`, `@pages/*`, each language's OWN file). An article
  page reuses its AST and re-emits the parse's diagnostics into its own
  sink, so a build reports what it did when each page parsed itself; a
  site file's are left to the page that renders it. A body whose parse
  throws — anything, `Throwable` included — is left out: its page parses it
  again and fails naming its URI, as it always has."
  [model n]
  (let [model   (prepare model)
        plugs?  (plugins/active? (:cfg model))
        attempt (fn [f] (try (f) (catch Throwable _ nil)))
        vs      (for [[_ group] (sort-by key (:articles model))
                      [lang v]  (sort-by key (:variants group))
                      ;; the page reports an unknown pageComponent, once
                      :when (not (diag/quietly (catalogue-node model group (:rel-path v))))]
                  [lang v])
        sfs     (->> (:site-files model)
                     (keep (fn [[[_ lang] {:keys [path own? body]}]]
                             (when (and path own? (not (str/blank? body))) [lang (str path) body])))
                     distinct
                     (sort-by second))
        parsed  (highlight/parallel-map
                 n
                 (fn [[kind lang x]]
                   (attempt
                    #(case kind
                       :variant (if plugs?
                                  (let [[[ast pbundle] ds]
                                        (diag/collecting
                                         (plugins/collect-page
                                          (fn []
                                            (markdown/parse (:body x)
                                                            (link-context model model lang (:rel-path x))))))]
                                    [ast ds pbundle])
                                  (diag/collecting
                                   (markdown/parse (:body x) (link-context model model lang (:rel-path x)))))
                       :site    (let [[path body] x]
                                  [(diag/quietly (markdown/parse body (link-context model model lang path)))]))))
                 (concat (for [[lang v] vs] [:variant lang v])
                         (for [[lang path body] sfs] [:site lang [path body]])))
        [pv ps] (split-at (count vs) parsed)]
    {:variants (into {}
                     (keep (fn [[[_ v] [ast ds pbundle]]]
                             (when ast
                               [(:path v) (if pbundle [ast ds pbundle] [ast ds])])))
                     (map vector vs pv))
     ;; named as a diagnostic names them: relative to content/
     :sources  (->> (concat (keep (fn [[[_ v] [ast]]] (when ast [(str (:rel-path v)) ast])) (map vector vs pv))
                            (keep (fn [[[_ path] [ast]]]
                                    (when ast [(content-rel (:cfg model) path) ast]))
                                  (map vector sfs ps)))
                    (sort-by first)
                    vec)}))

(defn- highlight-pre-pass!
  "With the session `hl`: every (lexer, code) pair of every parsed body
  highlighted in a few batched Chroma runs (`highlight/warm!`) before any
  page renders; then, SEQUENTIALLY and in path order, a warning for each
  unknown code language at the first file that uses it — the same file on
  every build, however the pages are scheduled."
  [hl {:keys [sources]}]
  (when hl
    (highlight/warm! hl (mapcat (fn [[_ ast]] (highlight/pairs hl ast)) sources))
    (doseq [[path ast] sources
            n (highlight/code-nodes ast)]
      (highlight/warn-unknown! hl path (highlight/effective-lang hl n)))))

(declare static-files)

(defn- static-404
  "The static directory's own root `404.html` (case-folded; an exact
  `404.html` first, P4-E2.2), as [source-path rel-path], or nil. It then
  replaces the generated page (Task E2)."
  [cfg]
  (let [fs (filter (fn [[_ rel]] (= parity/not-found-file (u/lower (str rel)))) (static-files cfg))]
    (or (some (fn [[_ rel :as f]] (when (= parity/not-found-file (str rel)) f)) fs) (first fs))))

(defn- static-404? [cfg] (boolean (static-404 cfg)))

(defn warn-static-404-case!
  "P4-E2.1: a static `404.HTML` (any case but `404.html`) still replaces the
  generated page, but the hosts look for `404.html`: say so, once."
  [cfg]
  (when-let [[src rel] (static-404 cfg)]
    (when (not= parity/not-found-file (str rel))
      (diag/warn! nil (str (config/site-rel cfg src) " replaces the generated 404 page, but GitHub Pages "
                           "and other hosts look for `404.html`, so the site has no 404 page.")
                  "Rename it to `404.html`."))))

(def ^:private ^:dynamic *defer-plugin-injection?*
  "Bound to true inside `render-pages-with-plugins` so `render-site` collects
  every page's plugin bundle first, materializes all plugin assets once for the
  whole site, and injects fingerprinted `?v=<sha8>` URLs in phase 2. When false
  (standalone `(page-map model)` thunk invocations), each page materializes and
  injects its own bundle directly."
  false)

(defn- ast-has-raw-code?
  [ast]
  (boolean
   (some (fn [n]
           (and (= :html-block (:type n))
                (str/includes?
                 (str (or (:text n) (apply str (map :text (:content n)))))
                 "class=\"clogem-code")))
         (tree-seq #(seq (:content %)) :content ast))))

(defn- wrap-plugin-pages
  [cfg pages]
  (if-not (plugins/active? cfg)
    pages
    (into (empty pages)
          (map (fn [[uri f]]
                 (let [m     (meta f)
                       stub? (:clogem/stub m)
                       pctx  {:cfg    cfg
                              :uri    uri
                              :lang   (get-in m [:clogem/seo :lang])
                              :source (:clogem/source m)}]
                   [uri
                    (if stub?
                      f
                      (with-meta
                        (fn []
                          (if *defer-plugin-injection?*
                            (plugins/apply-page-transforms cfg cfg pctx (f))
                            (let [[doc bundle]
                                  (plugins/collect-page
                                   #(plugins/apply-page-transforms cfg cfg pctx (f)))]
                              (if (plugins/empty-bundle? bundle)
                                doc
                                (let [mat (plugins/materialize-assets (:assets bundle))]
                                  (plugins/inject-page-bundle cfg doc bundle (:versions mat)))))))
                        m))])))
          pages)))

(defn page-map
  "{uri → (fn [] hiccup)} for every emitted document.

  Which URIs exist follows §6.3 and D-P2-3:
    - the primary variant at the bare identity URL (or a redirect stub there
      when :prefix-default? is true — D-10, redirected not broken)
    - every non-primary variant under /<lang>/
    - one home per language
    - the enabled index pages per language, bare for the site-default
      language and under /<lang>/ otherwise, in BOTH :prefix-default? modes"
  [model]
  (let [model   (prepare model)
        ;; the theme assets' `?v=` fingerprints (D-P4-7), computed once per
        ;; page map rather than once per asset URL; `render-site` passes the
        ;; snapshot of the bytes it writes, and a page map built another way
        ;; (`doctor`, a test) takes one here
        model   (cond-> model
                  (not (get-in model [:cfg :clogem/asset-versions]))
                  (assoc-in [:cfg :clogem/asset-versions] (assets/versions (assets/files (:cfg model)))))
        {:keys [cfg articles]} model
        {strings :strings paths :index-paths} model
        ;; the pre-pass's ASTs, when `render-site` ran one (highlighting on)
        parsed  (get-in model [:clogem/parsed :variants])
        prefix-all? (get-in cfg [:i18n :prefix-default?])
        ;; D-P3-10: the search UI strings a language needs, worked out once
        ;; per language rather than once per page (it reads the site's i18n
        ;; file to see whether it overrides any)
        search-ui (into {}
                        (for [l (config/lang-keys cfg)]
                          [l (delay (when (search/enabled? cfg)
                                      (search/ui-translations
                                       {:cfg cfg :lang l :strings strings
                                        :dev? (:clogem/dev? cfg)})))]))
        ;; Task G: the cross-language merge data, also once per language —
        ;; it reads the whole model to see which languages have an index
        search-merge (into {}
                           (for [l (config/lang-keys cfg)]
                             [l (delay (search/merge-data
                                        {:cfg cfg :lang l :strings strings :model model
                                         :dev? (:clogem/dev? cfg)}))]))
        ctx-for (fn [lang m]
                  (merge {:cfg cfg :lang lang :strings strings :model model
                          :dev? (:clogem/dev? cfg)
                          :index-paths paths
                          :search-ui (some-> (get search-ui lang) deref)
                          :search-merge (some-> (get search-merge lang) deref)}
                         m))]
    (wrap-plugin-pages
     cfg
     (into
      {}
      (concat
       ;; articles — and catalogue pages, which are articles whose primary
       ;; variant carries `pageComponent: {name: Catalogue}` (D-P2-8)
       (for [[_pl group] articles
             [lang variant] (:variants group)
             :let [seo (seo-info cfg lang (model/variant-url cfg group lang)
                                 #(when (contains? (:variants group) %)
                                    (model/variant-url cfg group %))
                                 (model/identity-url cfg group))]]
         [(model/variant-url cfg group lang)
          (with-seo
          (fn []
            (let [[prev-pl next-pl] (model/neighbours model group)
                  lc  (link-context model model lang (:rel-path variant))
                  ctx (ctx-for lang {:group group :variant variant
                                     :seo seo
                                     :page-kind :article
                                     :rewrite-href (fn [h] (markdown/rewrite-href lc h))
                                     :prev (neighbour model lang variant group :prev prev-pl)
                                     :next (neighbour model lang variant group :next next-pl)})
                  node (catalogue-node model group (:rel-path variant))]
              (if node
                (catalogue/catalogue (assoc ctx :page-kind :catalogue :node node
                                            :page-component (:page-component group)))
                ;; parse ONCE: the body hiccup and the TOC come from the same
                ;; AST, so TOC ids and heading anchors agree by construction
                (let [cached (get parsed (:path variant))
                      [ast ds pbundle]
                      (if (and cached
                               (not (and (:clogem/highlight cfg)
                                         (ast-has-raw-code? (first cached)))))
                        cached
                        [(markdown/parse (:body variant) lc)])
                      _     (when pbundle (plugins/replay-bundle! pbundle))
                      _     (diag/emit-all! ds)
                      depth (toc-depth cfg variant)
                      body-ast (markdown/drop-leading-h1 ast)
                      has-math? (and (math/enabled? cfg)
                                     (or (math/ast-has-math? body-ast)
                                         (and (layout/article-langs? ctx)
                                              (boolean
                                               (some (fn [[l v2]]
                                                       (let [[a2] (or (get parsed (:path v2))
                                                                      [(diag/quietly
                                                                        (markdown/parse
                                                                         (:body v2)
                                                                         (link-context model model l (:rel-path v2))))])]
                                                         (math/ast-has-math? (markdown/drop-leading-h1 a2))))
                                                     (:variants group))))))]
                  (page/article (assoc ctx :toc (markdown/toc ast depth)
                                       ;; from the AST: the copy button's script
                                       ;; goes only where there is code
                                       :has-code? (highlight/has-code? cfg [ast])
                                       :has-math? has-math?)
                                ;; the theme renders the title; the body's own
                                ;; `# Title` would be a second <h1>
                                (markdown/->hiccup body-ast lc))))))
          {:clogem/seo seo :clogem/source (:path variant)})])

       ;; redirect stubs at the bare identity URL when every variant is prefixed
       (when prefix-all?
         (for [[_pl group] articles]
           [(model/identity-url cfg group)
            (with-seo
              (fn [] (page/redirect-stub cfg (model/variant-url cfg group (:primary group))))
              {:clogem/stub true
               :clogem/source (get-in group [:variants (:primary group) :path])})]))

       ;; homes, paginated: /, /page/2/, … per language
       (home-pages model ctx-for)

       ;; index pages
       (index-pages model ctx-for)

       ;; Task E2: the 404 page, at the output root whatever the base
       ;; (`page-file`), unless the static directory ships its own
       (when-not (static-404? cfg)
         [[(str (config/base-path cfg) parity/not-found-file)
           (with-meta
             (fn [] (parity/not-found (ctx-for (config/default-lang cfg) {})))
             {:clogem/file parity/not-found-file})]]))))))

(defn check-code-languages!
  "`doctor`: the unknown code languages `build` would warn about, when a
  Chroma binary is already here (`highlight/check-languages!`)."
  [model]
  (when (highlight/enabled? (:cfg model))
    (highlight/check-languages! (:cfg model) (:sources (pre-parse model (highlight/jobs))))))

(defn check-pages!
  "Render every page to hiccup and throw the result away — what `doctor`
  runs so that render-time findings (dead links, unresolved catalogue paths,
  unknown containers, bad card-list YAML) land in its report without a
  build. Returns the page count."
  [model]
  (theme-ops/with-namespace-overrides (:cfg model)
    (let [pm (page-map model)]
      (doseq [[_ f] pm] (f))
      (count pm))))

;; ---------------------------------------------------------------------------
;; Export

(def doctype
  ;; hiccup.page is not one of babashka's built-in hiccup namespaces (only
  ;; hiccup2.core and hiccup.util are), so the doctype is a literal.
  "<!DOCTYPE html>\n")

(defn uri->file
  "Map an emitted URI to the file that must hold it, **stripping the site base**.

  `dist/` *is* the deploy root: a project site's output directory is served at
  `https://host/<base>/`. So `:base` belongs in every emitted *link* — that is
  what makes the deployed HTML correct — and in no part of the *file layout*.
  Baking it in doubles it in the served URL (`/project/project/pages/…`) and
  leaves the site root a 404.

  The asymmetry is what hid this: assets are copied to `dist/clogem/…` by
  *path*, so they were already laid out correctly, while pages were laid out by
  *URI*. And the only base ever exercised was `/`, which is exactly the base
  under which stripping and not stripping produce identical output."
  [base out uri]
  (let [b     (u/clean-url (or base "/"))
        b-bare (str/replace b #"/$" "")          ; "" for "/", "/project" for "/project/"
        s     (str uri)
        rel   (cond
                (str/starts-with? s b) (subs s (count b))
                (= s b-bare)           ""
                :else
                (do (diag/warn!
                     s (str "emitted URI does not begin with the site base " b
                            "; writing it at the output root.")
                     "Every URL in the page map should be built from clogem.config/base-path.")
                    s))
        rel   (-> rel (str/replace #"^/+" "") (str/replace #"/+$" ""))]
    (if (str/blank? rel)
      (fs/path out "index.html")
      (fs/path out rel "index.html"))))

(defn page-file
  "The output file of the page-map entry `uri` → `f`: `uri->file`, unless
  its thunk names its own file — `:clogem/file`, relative to the output
  root whatever the base (the 404 page, Task E2)."
  [base out uri f]
  (if-let [file (:clogem/file (meta f))]
    (fs/path out file)
    (uri->file base out uri)))

(def jobs-env
  "The environment variable that bounds the render pool (D-P4-11)."
  "CLOGEM_JOBS")

(defn jobs
  "How many pages render at once: `CLOGEM_JOBS` when it is a positive
  integer, else the number of available processors. `CLOGEM_JOBS=1` renders
  on the calling thread, page by page, exactly as 0.2.0 did. A value that
  is not a positive integer is a warning, not an error."
  []
  (let [raw (u/blank->nil (str (System/getenv jobs-env)))
        n   (some-> raw str/trim parse-long)]
    (cond
      (nil? raw) (.availableProcessors (Runtime/getRuntime))
      (and n (pos? n)) n
      :else (do (diag/warn! nil (str jobs-env " is " (pr-str raw) ", which is not a positive integer; "
                                     "using the number of processors."))
                (.availableProcessors (Runtime/getRuntime))))))

(def utf8-probe-boundaries
  "Common HTTP server encoding-sniffer read sizes (in bytes):
  4000 (`websocket-sharp`), 4096 (4 KiB), and 8192 (8 KiB).
  When a BOM-less UTF-8 `.html` file has a UTF-8 continuation byte (`10xxxxxx`)
  at byte index `K`, the first `K` bytes (`0 .. K-1`) end mid-codepoint; servers
  that probe `K` bytes with strict UTF-8 decoding fall back to the OS legacy
  codepage (e.g. `charset=gb2312` on Chinese Windows)."
  [4000 4096 8192])

(defn- utf8-continuation-at?
  [^bytes bs ^long idx]
  (and (< idx (alength bs))
       (= 0x80 (bit-and (long (aget bs idx)) 0xC0))))

(defn align-utf8-probe-bytes
  "Encode `html` as UTF-8 `^bytes`, returning `bs` unchanged when none of
  `utf8-probe-boundaries` (`[4000 4096 8192]`) lands on a UTF-8 continuation
  byte (`0x80..0xBF`). When a probe boundary splits a multi-byte character and
  `</head>` occurs before byte 4000, insert the smallest `n` (`1..12`) ASCII
  spaces immediately before `</head>` so every boundary in `[4000 4096 8192]`
  falls on a character boundary."
  ^bytes [^String html]
  (let [bs (.getBytes html "UTF-8")]
    (if-not (some #(utf8-continuation-at? bs %) utf8-probe-boundaries)
      bs
      (if-let [head-idx (str/index-of html "</head>")]
        (let [head-byte-idx (alength (.getBytes (subs html 0 head-idx) "UTF-8"))]
          (if (>= head-byte-idx 4000)
            bs
            (let [clean-shift? (fn [bounds ^long n]
                                 (not-any? (fn [^long b]
                                             (and (>= b (+ head-byte-idx n))
                                                  (utf8-continuation-at? bs (- b n))))
                                           bounds))
                  n            (or (first (filter #(clean-shift? utf8-probe-boundaries %) (range 1 13)))
                                   (first (filter #(clean-shift? utf8-probe-boundaries %) (range 13 65)))
                                   (first (filter #(clean-shift? [4000] %) (range 1 5))))]
              (if n
                (.getBytes (str (subs html 0 head-idx)
                                (apply str (repeat n " "))
                                (subs html head-idx))
                           "UTF-8")
                bs))))
        bs))))

(defn- render-page
  "One page's bytes, rendered under its own diagnostic sink: [bytes ds]."
  [render-fn]
  (diag/collecting
   (align-utf8-probe-bytes (str doctype (h/html (render-fn))))))

(defn- render-failure
  "An exception while rendering `uri`, as a build failure naming the page.
  The cause is kept; so is its ex-data, under a guaranteed exit status."
  [uri ^Throwable t]
  (ex-info (str "could not render " uri ": " (or (ex-message t) (.getName (class t))))
           (merge (ex-data t) {:babashka/exit 1 :clogem/uri uri})
           t))

(defn render-pages
  "Render every page of a page map to bytes, in memory: a vector of
  [uri bytes] sorted by URI, and the pages' diagnostics in the deterministic
  order `diag/sorted` gives them, whatever order the pages finished in.

  At most `n` pages (default `jobs`) render at once, on a bounded set of
  worker threads that take the next page from a shared counter. Each worker
  runs with the caller's dynamic bindings (`bound-fn`), and each page with
  its own diagnostic sink, so the sinks never race. The first page that
  throws — anything, `Throwable` included — stops the rest and is raised,
  naming its URI; nothing has been written by then.

  **Thread safety.** Everything a page render reads must be safe to share
  between threads: the model and config are immutable values, and the
  per-language search UI strings are `delay`s. Any cache a later change adds
  to the render path (Phase 4 adds a Chroma highlighting cache) must be a
  `ConcurrentHashMap`, an atom updated with pure functions, or otherwise
  thread-safe — or it must be filled before rendering starts."
  ([pages] (render-pages pages (jobs)))
  ([pages n]
   (let [entries (vec (sort-by key pages))
         total   (count entries)
         results (object-array total)
         n       (max 1 (min (long n) total))]
     (if (<= n 1)
       (dotimes [i total]
         (let [[uri f] (nth entries i)]
           (aset results i (try (render-page f)
                                (catch Throwable t (throw (render-failure uri t)))))))
       (let [next-i  (java.util.concurrent.atomic.AtomicLong. 0)
             failure (atom nil)
             work    (bound-fn []
                       (loop []
                         (let [i (.getAndIncrement next-i)]
                           (when (and (< i total) (nil? @failure))
                             (let [[uri f] (nth entries i)]
                               (try (aset results i (render-page f))
                                    (catch Throwable t
                                      (swap! failure #(or % (render-failure uri t))))))
                             (recur)))))
             workers (doall (repeatedly n #(future (work))))]
         (doseq [w workers] @w)
         (when-let [e @failure] (throw e))))
     [(mapv (fn [i] [(key (nth entries i)) (first (aget results i))]) (range total))
      (diag/sorted (mapcat #(second (aget results %)) (range total)))])))

(defn- plugin-asset-what
  [rel]
  {:label (str "the plugin asset clogem/plugins/" rel)
   :noun  "a plugin asset"})

(defn- render-pages-with-plugins
  "Two-phase parallel page rendering when active plugins exist:
    1. Collect `[doc-hiccup page-bundle]` and diagnostics for every page in
       parallel across `n` workers (`*defer-plugin-injection?*` bound to true);
    2. Materialize the deduplicated union of `:assets` across all pages once
       (`plugins/materialize-assets`), rewriting plugin CSS `url(...)`
       references and producing the `?v=<sha8>` version table;
    3. Inject each page's `<link>`, `<head>`, and `<script>` tags with exact
       `?v=<sha8>` URLs and serialize to UTF-8 probe-aligned HTML bytes.
  Returns `[rendered-pairs sorted-diagnostics plugin-asset-outputs]`."
  [cfg out pages n]
  (let [entries     (vec (sort-by key pages))
        total       (count entries)
        phase1      (object-array total)
        w           (max 1 (min (long n) (max 1 total)))
        collect-one (fn [f]
                      (diag/collecting
                       (if (:clogem/stub (meta f))
                         [(f) (plugins/empty-page-bundle)]
                         (plugins/collect-page f))))]
    (binding [*defer-plugin-injection?* true]
      (if (<= w 1)
        (dotimes [i total]
          (let [[uri f] (nth entries i)]
            (aset phase1 i (try (collect-one f)
                                (catch Throwable t (throw (render-failure uri t)))))))
        (let [next-i  (java.util.concurrent.atomic.AtomicLong. 0)
              failure (atom nil)
              work    (bound-fn []
                        (loop []
                          (let [i (.getAndIncrement next-i)]
                            (when (and (< i total) (nil? @failure))
                              (let [[uri f] (nth entries i)]
                                (try (aset phase1 i (collect-one f))
                                     (catch Throwable t
                                       (swap! failure #(or % (render-failure uri t))))))
                              (recur)))))
              workers (doall (repeatedly w #(future (work))))]
          (doseq [wk workers] @wk)
          (when-let [e @failure] (throw e)))))
    (let [bundles    (map (fn [i] (second (first (aget phase1 i)))) (range total))
          merged     (plugins/merge-page-bundles bundles)
          all-assets (:assets merged)
          mat        (if (seq all-assets)
                       (plugins/materialize-assets all-assets)
                       {:files {} :versions {}})
          versions   (:versions mat)
          encode-one (fn [i]
                       (let [[uri _]     (nth entries i)
                             [[doc b] _] (aget phase1 i)]
                         (try
                           [uri (align-utf8-probe-bytes
                                 (str doctype
                                      (h/html (plugins/inject-page-bundle cfg doc b versions))))]
                           (catch Throwable t
                             (throw (render-failure uri t))))))
          rendered   (highlight/parallel-map w encode-one (range total))
          ds         (diag/sorted (mapcat #(second (aget phase1 %)) (range total)))
          plug-outs  (vec
                      (for [[rel bs] (:files mat)]
                        {:file  (fs/path out "clogem" "plugins" rel)
                         :bytes bs
                         :what  (plugin-asset-what rel)}))]
      [rendered ds plug-outs])))

(defn copy-tree!
  "Copy a directory tree, never symlink (see the ns docstring). `skip?`, given
  a path relative to `from`, leaves that file out. Returns the files written."
  ([from to] (copy-tree! from to (constantly false)))
  ([from to skip?]
   (when (fs/directory? from)
     (fs/create-dirs to)
     (vec
      (for [p (fs/glob from "**")
            :let [rel     (fs/relativize from p)
                  rel-str (cond-> (str rel)
                            (= "\\" java.io.File/separator) (str/replace "\\" "/"))]
            :when (and (fs/regular-file? p) (not (skip? rel-str)))]
        (let [target (fs/path to rel)]
          (fs/create-dirs (fs/parent target))
          (fs/copy p target {:replace-existing true})
          target))))))

(defn theme-resource-dir
  "See `clogem.assets/theme-resource-dir`."
  []
  (assets/theme-resource-dir))

(def ^:private io-failure-phrases
  "What a java.nio.file exception whose message is only the path means. By
  class NAME: bb cannot resolve most of these classes."
  {"java.nio.file.AccessDeniedException" "access denied"
   "java.nio.file.NoSuchFileException"   "no such file"
   "java.nio.file.NotDirectoryException" "not a directory"})

(defn io-failure-reason
  "Why reading `p` failed, from `t`: its message, unless that is blank or
  only the path (a java.nio.file exception's usual message), in which case
  a phrase for its class and the class's simple name — \"access denied
  (AccessDeniedException)\", not \"<p>\" again."
  [p ^Throwable t]
  (let [msg  (ex-message t)
        cls  (.getName (class t))
        simple (subs cls (inc (str/last-index-of cls ".")))]
    (if (or (str/blank? msg) (= (str/trim msg) (str p)))
      (if-let [phrase (io-failure-phrases cls)]
        (str phrase " (" simple ")")
        simple)
      msg)))

(defn- read-asset
  "The bytes of the site asset `p`, read now, while rendering: an unreadable
  file fails the build before a single output is written (D-P4-11)."
  ^bytes [p]
  (try (fs/read-all-bytes p)
       (catch Throwable t
         (throw (ex-info (str "could not read site asset " p ": " (io-failure-reason p t))
                         {:babashka/exit 1 :clogem/file (str p)}
                         t)))))

(defn- site-rel
  "`config/site-rel`: `p` relative to the site directory, as its author
  would name it, when it is inside it."
  [cfg p]
  (config/site-rel cfg p))

(defn- theme-file-what [rel] {:label (str "the theme file clogem/" rel)})

(defn- under?
  "Is `p` the directory `dir` or inside it?"
  [dir p]
  (or (= (str dir) (str p)) (str/starts-with? (str p) (str dir java.io.File/separator))))

(defn- in-git?
  "Is `p`, inside the directory `dir`, under a `.git` segment of it?"
  [dir p]
  (and (under? dir p) (boolean (some #(= ".git" (str %)) (fs/components (fs/relativize dir p))))))

(defn- copied-tree
  "What the build copies from `dir` — the site's `assets/` or the static
  directory — as {:files [[source-path rel] …] :skipped [[path why] …]},
  the files sorted. A `dir` that is itself a link is walked at its real
  path when that is inside the site, and copies nothing otherwise (P4-F.1
  item 3: `fs/glob` does not walk a linked root, so it used to copy
  nothing, silently). A linked file is copied only when its real path is
  inside the site or `dir`: a link to anything else — a file outside the
  site, a directory (never descended), a missing target — is skipped, and
  `:skipped` names it (item 2: its target's bytes used to be published).
  Nor is a link into a `.git` of the site or of `dir` followed, and nothing
  is copied from a `dir` whose real path is inside a `.git` of the site,
  however a link in its path reaches it: `.git/config` can hold a
  remote's credentials (P4-F.2 item 2).
  `hidden?` lists dotfiles; `keep?` filters the paths relative to `dir`."
  [cfg dir {:keys [hidden? keep?] :or {keep? (constantly true)}}]
  (when (fs/directory? dir)
    (let [site (fs/real-path (config/site-dir cfg))
          root (fs/real-path dir)]
      (cond
        (and (fs/sym-link? dir) (not (under? site root)))
        {:skipped [[dir (str "is a link to " root ", outside the site; nothing is copied from it")]]}
        ;; a link anywhere in the path counts, not only the last name's;
        ;; on Windows GetFileAttributes strips a trailing `.` or `..`, so check the final name too
        (in-git? site root)
        {:skipped [[dir (str (if (and (not (#{"." ".."} (str (fs/file-name dir))))
                                      (fs/sym-link? dir))
                               "is a link to " "resolves to ")
                             root
                             ", inside a .git directory; nothing is copied from it")]]}
        :else
        (reduce
         (fn [acc p]
           (let [rel (fs/relativize root p)
                 src (fs/path dir rel)]
             (cond
               (not (keep? rel)) acc
               (not (fs/sym-link? p))
               (cond-> acc (fs/regular-file? p {:nofollow-links true}) (update :files conj [src rel]))
               :else
               (let [target (try (fs/real-path p) (catch Exception _ nil))
                     why    (cond
                              (nil? target)               "is a link whose target does not exist"
                              (fs/directory? target)      (str "is a link to the directory " target ", which is not followed")
                              (not (or (under? site target) (under? root target)))
                              (str "is a link to " target ", outside the site")
                              (or (in-git? site target) (in-git? root target))
                              (str "is a link to " target ", inside a .git directory")
                              (not (fs/regular-file? target)) (str "is a link to " target ", which is not a file"))]
                 (if why
                   (update acc :skipped conj [src (str why "; it is not copied")])
                   (update acc :files conj [src rel]))))))
         {:files [] :skipped []}
         (sort (map str (fs/glob root "**" {:hidden (boolean hidden?)}))))))))

(defn- assets-tree
  "`copied-tree` for the site's `assets/`: never editor or OS junk
  (`u/junk-file?`, P4-F.2 item 3; `main` copied it). Dotfiles are not
  listed at all."
  [cfg]
  (copied-tree cfg (config/assets-dir cfg) {:keep? #(not (u/junk-file? %))}))

(defn- site-assets
  "[[source-path output-file] …] for the site's own `assets/` tree, sorted."
  [cfg]
  (let [out (config/out-dir cfg)]
    (for [[p rel] (:files (assets-tree cfg))]
      [p (fs/path out "assets" rel)])))

(defn- site-asset-what [cfg p] {:label (str "the site asset " (site-rel cfg p))})

(defn asset-outputs
  "The theme's and the site's assets as outputs ({:file :bytes :what}): the
  theme's from `clogem.assets/files` — the exact bytes their `?v=`
  fingerprints hash — and the site's own `assets/` tree, copied (never
  linked). Every file is READ here, during the render, so an unreadable
  asset fails the build before `dist/` is touched. `:what` names the
  output in a collision error (`output-collisions`)."
  [cfg theme-files]
  (let [out (config/out-dir cfg)]
    (vec
     (concat
      (for [[rel bytes] theme-files]
        {:file (fs/path out "clogem" rel) :bytes bytes :what (theme-file-what rel)})
      (for [[p file] (site-assets cfg)]
        {:file file :bytes (read-asset p) :what (site-asset-what cfg p) :site-asset? true})))))

(defn- static-tree
  "`copied-tree` for the static directory (§11.3 item 15): every regular
  file, dotfiles included (`.nojekyll`, `.well-known/`, Codeberg's
  `.domains`), never under a `.git` segment, and never editor or OS junk
  (`u/junk-file?`: `.CNAME.swp`, `CNAME~`, `.DS_Store`, P4-F.1 item 4)."
  [cfg]
  (when-let [dir (config/static-dir cfg)]
    (copied-tree cfg dir {:hidden? true
                          :keep?   (fn [rel]
                                     (and (not-any? #(= ".git" (str %)) (fs/components rel))
                                          (not (u/junk-file? rel))))})))

(defn- static-files
  "[[source-path rel-path] …] for the static directory's files, sorted."
  [cfg]
  (:files (static-tree cfg)))

(defn warn-skipped-links!
  "Warn, once per link, about every linked file or directory the build
  does not copy from the site's `assets/` or the static directory
  (`copied-tree`). Run with the collision check, in `build` and `doctor`."
  [cfg]
  (doseq [[p why] (concat (:skipped (assets-tree cfg)) (:skipped (static-tree cfg)))]
    (diag/warn! nil (str (site-rel cfg p) " " why "."))))

(defn- static-what [cfg p]
  (let [src (site-rel cfg p)]
    {:label (str "the static file " src) :source src :noun "a static file"}))

(defn static-outputs
  "The static directory's files as outputs ({:file :bytes :what :static?}),
  each READ here, during the render, at the same path below the output
  directory's root as below the static directory — `--base` changes
  nothing on disk (`uri->file`)."
  [cfg]
  (let [out (config/out-dir cfg)]
    (vec (for [[p rel] (static-files cfg)]
           {:file (fs/path out rel) :bytes (read-asset p) :what (static-what cfg p) :static? true}))))

(defn- normal-abs [p] (fs/normalize (fs/absolutize p)))

(defn- inside? [out p]
  (str/starts-with? (str p) (str out java.io.File/separator)))

(defn- html-file? [p]
  (boolean (re-find #"(?i)\.html$" (str (fs/file-name p)))))

(defn- prune-empty-dirs!
  "Remove `d` and then each of its parents while they are empty directories
  strictly inside `out` (normalized and absolute). A directory a concurrent
  build has just put a file in is left alone."
  [out d]
  (loop [d d]
    (when (and d (not= (str d) (str out))
               (inside? out d)
               (fs/directory? d {:nofollow-links true})
               (empty? (fs/list-dir d))
               (try (fs/delete d) true
                    (catch java.io.IOException _ false)))
      (recur (fs/parent d)))))

(def ^:private temp-marker
  "What names a temp file of `write-atomically!` (§11.3 item 11)."
  ".clogem-tmp-")

(defn sweep-stale-html!
  "Delete the `.html` files under `out` that this build did not write — the
  pages of articles since deleted or moved — so neither `bb serve` nor
  Pagefind sees them in a reused `dist/` (DESIGN.md §11.2 item 46). Only
  `.html` files, only inside `out`, never through a link below `out`: `out`
  itself may be a link (`dist -> /var/www/site`), resolved once just as
  `sweep-temp-files!` does, while a symlinked directory below it is never
  descended and a symlink is never deleted. `<out>/pagefind/` is left to
  `search/run!`, which replaces it whole. Directories emptied by the sweep
  are removed. Returns the files deleted, under the resolved root.

  `<out>/clogem/` is the generator's own directory (§11.3 item 12): every
  file in it is one this build wrote, so anything else there — a deleted
  `overrides/custom.css`, a theme file since dropped — is swept too,
  whatever its extension, under the same guards. A temp file
  (`.clogem-tmp-…`) is left to `sweep-temp-files!`, which knows whether its
  build is still running.

  Defense-in-depth on case-insensitive filesystems: before deleting any
  non-matching candidate whose lowercased path matches a written file,
  `Files/isSameFile` verifies it is not the very file just written."
  [out written]
  (let [orig-out        (normal-abs out)
        ;; resolve the root link only; links below it are never followed
        real-out        (if (fs/directory? orig-out) (fs/real-path orig-out) orig-out)
        rebase          (fn [w]
                          (let [w (normal-abs w)]
                            (if (and (not= (str orig-out) (str real-out)) (inside? orig-out w))
                              (normal-abs (fs/path real-out (fs/relativize orig-out w)))
                              w)))
        rebased-written (mapv rebase written)
        keep?           (into #{} (map str) rebased-written)
        keep-by-lower   (group-by #(u/lower (str %)) rebased-written)
        same-as-kept?   (fn [f]
                          (boolean
                           (some (fn [k]
                                   (and (fs/exists? k {:nofollow-links true})
                                        (try (java.nio.file.Files/isSameFile f k)
                                             (catch Exception _ false))))
                                 (get keep-by-lower (u/lower (str f))))))
        bundle          (fs/path real-out search/output-subdir)
        theme           (fs/path real-out "clogem")
        static-mount    (fs/path real-out static-pages/static-mount-subdir)
        stale           (when (fs/directory? real-out {:nofollow-links true})
                          (->> (fs/glob real-out "**" {:follow-links false :hidden true})
                               (map normal-abs)
                               (filter #(and (or (html-file? %)
                                                 (and (or (inside? theme %) (inside? static-mount %))
                                                      (not (str/includes? (str (fs/file-name %)) temp-marker))))
                                             (fs/regular-file? % {:nofollow-links true})
                                             (inside? real-out %)
                                             (not (inside? bundle %))
                                             (not (keep? (str %)))
                                             (not (same-as-kept? %))))
                               vec))]
    (doseq [f stale]
      (fs/delete f)
      (prune-empty-dirs! real-out (fs/parent f)))
    (or stale [])))

(defn- xml-char?
  "Is `cp` a character XML 1.0 allows in text? Tab, LF, CR, and
  U+0020–U+D7FF, U+E000–U+FFFD, U+10000–U+10FFFF: no other C0 control,
  no surrogate, not U+FFFE or U+FFFF."
  [^long cp]
  (or (= cp 0x9) (= cp 0xA) (= cp 0xD)
      (<= 0x20 cp 0xD7FF) (<= 0xE000 cp 0xFFFD) (<= 0x10000 cp 0x10FFFF)))

(def ^:private named-refs
  {"lt" "<" "gt" ">" "quot" "\"" "apos" "'" "amp" "&"})

(defn- decode-ref
  "One character reference → its text, or the reference unchanged when it
  names no character an XML document may contain: clojure.data.xml writes
  text as it is, so a raw ESC or U+FFFE makes `feed.xml` not well-formed
  (`&#0;` and surrogates stay literal for the same reason)."
  [[whole named dec hex]]
  (if named
    (named-refs named)
    (let [cp (if dec (parse-long dec) (Long/parseLong hex 16))]
      (if (xml-char? cp) (String. (Character/toChars cp)) whole))))

(defn- strip-tags
  "Plain text of an HTML string: aria-hidden elements dropped whole, block
  tags → a space, inline tags dropped, the five entities hiccup escapes and
  every numeric character reference (`&#34;`, `&#x27;` — what Chroma and
  `highlight/escape-html` emit) decoded, whitespace collapsed (a feed
  `summary` is type=\"text\"). References are decoded in ONE pass, so
  `&#38;amp;` is the text `&amp;` and `&amp;#34;` the text `&#34;` — each
  is decoded once — and one that names a character XML forbids stays as
  written (`decode-ref`); such a character already raw is dropped."
  [html]
  (-> (str html)
      ;; an aria-hidden element is decoration — the heading anchor's `#` —
      ;; and says nothing a reader of the text would miss
      (str/replace #"(?is)<([a-z][a-z0-9]*)\b[^>]*\baria-hidden=\"true\"[^>]*>.*?</\1\s*>" "")
      ;; a block boundary is a word boundary; an inline tag is not — `<strong>`
      ;; inside a CJK sentence must not split it with a space
      (str/replace #"(?i)</?(?:p|div|li|ul|ol|h[1-6]|br|blockquote|pre|tr|td|th|table|dt|dd|hr)\b[^>]*>" " ")
      (str/replace #"<[^>]*>" "")
      ;; a raw character XML forbids — the markdown parser decodes `&#27;`
      ;; in prose to a raw ESC — is dropped: emitting it failed the build
      ;; (0.2.0 too) rather than writing a feed no reader could parse
      (str/replace #"[\x00-\x08\x0B\x0C\x0E-\x1F\uFFFE\uFFFF]" "")
      (str/replace #"&(?:(lt|gt|quot|apos|amp)|#([0-9]{1,7})|#[xX]([0-9a-fA-F]{1,6}));" decode-ref)
      (str/replace #"\s+" " ")
      str/trim))

(defn feed-summary
  "The plain text of a variant's `<!-- more -->` excerpt, or nil (D-P3-3)."
  [model group lang]
  (let [v (get-in group [:variants lang])]
    (some-> (markdown/excerpt (:body v) (link-context model model lang (:rel-path v)))
            h/html str strip-tags u/blank->nil)))

(defn- file-for
  "The output file for a base-inclusive FILE uri (`/zh-Hans/feed.xml`)."
  [cfg uri]
  (let [b (config/base-path cfg)
        s (str uri)
        rel (if (str/starts-with? s b) (subs s (count b)) (str/replace s #"^/+" ""))]
    (fs/path (config/out-dir cfg) rel)))

(defn- seo-plan
  "The files `seo-outputs` produces, each {:uri :file :what :content (fn [] s)}
  — what they are is known without producing any of them."
  [cfg model pages]
  (let [url?  (config/site-url-root cfg)
        model (cond-> model
                (not (contains? model :site-files)) (assoc :site-files (pages/site-files cfg)))
        model (assoc model :by-rel-path (rel-path-index model) :strings (i18n/load-strings cfg))
        out   (fn [uri label content]
                {:uri uri :file (file-for cfg uri) :what {:label label} :content content})
        user-robots (fs/path (config/assets-dir cfg) "robots.txt")]
    (vec
     (concat
      (for [l (seo/feed-langs model)
            :let [uri (seo/feed-uri cfg l)]]
        (out uri (str "the Atom feed " uri)
             #(seo/emit-xml (seo/feed-xml model l (fn [g vl] (feed-summary model g vl))))))
      (when (and url? (get-in cfg [:seo :sitemap] true))
        [(out (seo/sitemap-uri cfg) (str "the generated " (seo/sitemap-uri cfg))
              #(seo/emit-xml (seo/sitemap-xml cfg (keep (comp page-seo val) pages))))])
      (when (= "/" (config/base-path cfg))
        (cond
          (fs/regular-file? user-robots)
          [(assoc-in (out "/robots.txt" (str "/robots.txt (copied from the site asset " (site-rel cfg user-robots) ")")
                          #(slurp (fs/file user-robots)))
                     [:what :asset] (site-rel cfg user-robots))]
          url?
          [(out "/robots.txt" "the generated /robots.txt" #(seo/robots-txt cfg))]))))))

(defn seo-outputs
  "Atom feeds, sitemap.xml and robots.txt (D-P3-3, D-P3-4), as outputs
  ({:file :bytes :uri :what}). Feeds and the sitemap need an absolute URL, so
  neither is produced when `:site :url` is blank (D-P3-1). robots.txt counts
  only at the host root, so it is produced only when the base is `/`: a
  site's own `<assets>/robots.txt` is copied there — URL or not, since it
  needs none — and otherwise one is generated when there is a URL."
  [cfg model pages]
  (mapv (fn [{:keys [content] :as o}]
          (-> o (dissoc :content) (assoc :bytes (.getBytes (str (content)) "UTF-8"))))
        (seo-plan cfg model pages)))

;; ---------------------------------------------------------------------------
;; Writing (D-P4-11)
;;
;; A build renders EVERYTHING into memory first — pages, theme assets, the
;; site's own assets (read, not just listed), feeds, the sitemap — and only
;; then touches `dist/`. An exception half-way through rendering used to leave
;; a mixed tree: 150 new pages and 86 old ones, the new site title on some,
;; a deleted variant's page still served, and the old feed.xml, sitemap.xml
;; and pagefind/. Now a render or read failure leaves `dist/` exactly as it
;; was. Before the first write, every output is checked to lie inside `out`
;; and not to be blocked by a directory. Each file is then written atomically
;; (a temp file in the same directory, renamed over the target) and only when
;; its bytes changed, so a rebuild with no source change writes nothing at
;; all. An I/O failure WHILE writing (disk full, an unwritable directory) can
;; still leave some files updated: there is no transaction over a directory.

(def ^:private temp-max-age-ms
  "A temp file older than this is abandoned whoever wrote it: no build holds
  one for more than the milliseconds a single write takes."
  (* 10 60 1000))

(def ^:dynamic *windows?*
  "Is this Windows, where a rename over a file another process holds open
  can be refused (see `move-into-place!`)?"
  (str/starts-with? (str/lower-case (str (System/getProperty "os.name"))) "windows"))

(def ^:private windows-backoff-ms
  "The pauses between retries of a refused rename on Windows: ~2.5 s in all."
  [5 10 20 40 80 160 320 640 1280])

(defn- temp-path
  "A fresh temp file name in `dir`: `.clogem-tmp-<pid>-<nanoTime>`. It does
  not embed the target's name, so it never runs past the 255-byte filename
  limit a long (or CJK) asset name already comes close to; the PID tells a
  later sweep whether the build that made it is still running."
  [dir]
  (fs/path dir (str temp-marker (.pid (java.lang.ProcessHandle/current)) "-" (System/nanoTime))))

(defn exact-entry?
  "Is `f`'s file name, exactly, one of `names` (its directory's entries)? On a
  case-insensitive file system (macOS, Windows) `logo.png` also resolves to an
  existing `Logo.PNG`; only the directory listing tells the two apart."
  [names f]
  (contains? names (str (fs/file-name f))))

(defn- entry-names
  "The set of entry names of directory `d`, listed once per `cache`."
  [cache d]
  (let [k (str d)]
    (or (get @cache k)
        (let [names (if (fs/directory? d)
                      (into #{} (map #(str (fs/file-name %))) (fs/list-dir d))
                      #{})]
          (swap! cache assoc k names)
          names))))

(defn- same-bytes?
  "Does `f` already hold exactly `bytes`, under exactly its name? A link is
  never \"the same\": the rename replaces the link itself rather than writing
  through it. Neither is a file whose name differs only by case — the rename
  then corrects it, as 0.2.0's write did."
  [cache f ^bytes bytes]
  (and (exact-entry? (entry-names cache (fs/parent f)) f)
       (fs/regular-file? f {:nofollow-links true})
       (= (alength bytes) (fs/size f))
       (java.util.Arrays/equals bytes ^bytes (fs/read-all-bytes f))))

(defn- exception-class-name
  "The class name of `e`. bb cannot resolve AccessDeniedException or
  FileSystemException, so they are recognised by name."
  [^Throwable e]
  (.getName (class e)))

(defn- refused?
  "Was a write or rename refused, rather than failed? AccessDenied anywhere;
  on Windows also the bare FileSystemException a sharing violation raises
  while another process (`bb dev`'s server, an antivirus) holds the file
  open without FILE_SHARE_DELETE."
  [e]
  (let [n (exception-class-name e)]
    (or (= n "java.nio.file.AccessDeniedException")
        (and *windows?* (= n "java.nio.file.FileSystemException")))))

(defn- atomic-move!
  [tmp f]
  (java.nio.file.Files/move (fs/path tmp) (fs/path f)
                            (into-array java.nio.file.CopyOption
                                        [java.nio.file.StandardCopyOption/REPLACE_EXISTING
                                         java.nio.file.StandardCopyOption/ATOMIC_MOVE])))

(defn- pause! [ms] (Thread/sleep (long ms)))

(defn- write-bytes!
  "Write `bytes` to `f` (created or truncated) with the default permissions —
  never createTempFile's 0600, which a web server running as another user
  could not read."
  [f ^bytes bytes]
  (java.nio.file.Files/write (fs/path f) bytes
                             ^"[Ljava.nio.file.OpenOption;"
                             (into-array java.nio.file.OpenOption [])))

(defn- move-into-place!
  "Rename `tmp` over `f`. On Windows a refused rename is retried with
  backoff. A rename still refused falls back to writing `bytes` into `f` in
  place — 0.2.0's write, not atomic but never worse than it. Any other
  failure (disk full, a read-only file system) is rethrown, the target
  untouched."
  [tmp f bytes]
  (loop [pauses (if *windows?* windows-backoff-ms [])]
    (let [r (try (atomic-move! tmp f) :moved
                 (catch java.io.IOException e
                   (if (refused? e) e (throw e))))]
      (when-not (= :moved r)
        (if-let [[ms & more] (seq pauses)]
          (do (pause! ms) (recur more))
          (write-bytes! f bytes))))))

(defn- write-atomically!
  "Write `bytes` to `f` through a temp file in the same directory and an
  atomic rename, so a reader (or a killed build) never sees half a file. A
  temp file that vanishes under the write (its directory pruned by a
  concurrent build's sweep) is retried once with a fresh one; a temp file the
  OS refuses to create falls back to an in-place write, as a refused rename
  does."
  [f ^bytes bytes]
  (let [dir (fs/parent f)]
    (loop [retry? true]
      (fs/create-dirs dir)
      (let [tmp (temp-path dir)
            r   (try
                  (if (= :refused (try (write-bytes! tmp bytes) :ok
                                       (catch java.io.IOException e
                                         (if (refused? e) :refused (throw e)))))
                    (write-bytes! f bytes)
                    (move-into-place! tmp f bytes))
                  :done
                  (catch java.nio.file.NoSuchFileException e
                    (if retry? :retry (throw e)))
                  (finally
                    ;; never let the cleanup mask the real exception
                    (try (fs/delete-if-exists tmp) (catch Throwable _ nil))))]
        (when (= :retry r) (recur false))))))

(defn- temp-pid
  "The PID a temp file's name embeds, or nil for a pre-PID (legacy) name."
  [p]
  (some->> (re-find #"\.clogem-tmp-(\d+)-\d+$" (str (fs/file-name p))) second parse-long))

(defn- abandoned?
  "Is temp file `p` left over from a build that is no longer writing it — its
  PID is not alive, or it is older than any write takes? A concurrent build's
  in-flight temp file is neither."
  [p now]
  (let [pid (temp-pid p)]
    (or (> (- now (.toMillis (fs/last-modified-time p {:nofollow-links true}))) temp-max-age-ms)
        (and (some? pid)
             (not (.isPresent (java.lang.ProcessHandle/of (long pid))))))))

(defn sweep-temp-files!
  "Remove the temp files killed builds abandoned anywhere under `out` — in a
  directory this build still writes, or one it no longer does (a deleted
  article's `pages/<x>/`), which the pruning then removes when it is left
  empty. Only regular files whose name carries the temp marker, only inside
  `out`, never under `<out>/pagefind/`, never through a link below `out`,
  and never a live build's (`abandoned?`). `out` itself may be a link
  (`dist -> /var/www/site`): the root is resolved, once, and everything
  below it is walked without following links. Returns the files deleted,
  under the resolved root."
  [out]
  (let [out    (normal-abs out)
        ;; the root link only; links below it are never followed
        out    (if (fs/directory? out) (fs/real-path out) out)
        bundle (fs/path out search/output-subdir)
        now    (System/currentTimeMillis)]
    (when (fs/directory? out {:nofollow-links true})
      (vec
       (for [p (fs/glob out "**" {:follow-links false :hidden true})
             :let [p (normal-abs p)]
             :when (and (str/includes? (str (fs/file-name p)) temp-marker)
                        (inside? out p)
                        (not (inside? bundle p))
                        (try (and (fs/regular-file? p {:nofollow-links true})
                                  (abandoned? p now)
                                  (fs/delete-if-exists p))
                             ;; gone already, or not ours to delete
                             (catch java.io.IOException _ false)))]
         (do (prune-empty-dirs! out (fs/parent p))
             p))))))

(defn- out-rel
  "`p` (inside `out`) as `dist/assets/demo.txt`: the output directory's own
  name, then the path below it."
  [out p]
  (str/replace (str (fs/file-name out) "/" (fs/relativize out p)) "\\" "/"))

(defn- what-label [out {:keys [file what]}]
  (or (:label what) (out-rel out (normal-abs file))))

(def ^:private build-dirs
  "The top-level directories of `<out>` the build fills itself: no static
  file may land in one, search on or off (§11.3 item 15)."
  {"clogem"   ["which holds the theme's own files" nil]
   "_static"  ["which holds hash-routed :static-pages bundles" nil]
   "assets"   ["which holds the site's assets"
               "Move it into the assets directory (:content :assets-dir) instead, which the build copies to assets/."]
   "pagefind" ["which the search step replaces whole" nil]})

(defn- static-reserved
  "Why the static output `o` lands on a path the build owns, or nil: in
  `build-dirs`, on `config/out-marker`, on a name carrying `temp-marker`
  (at any depth, as `sweep-temp-files!` matches it), or on a top-level
  `.pagefind-…` name (`search/work-dir-name?`), as [why hint]. Case-folded."
  [out o]
  (let [segs  (map (comp u/lower str) (iterator-seq (.iterator ^java.nio.file.Path (fs/relativize out (normal-abs (:file o))))))
        top   (first segs)]
    (cond
      (contains? build-dirs top)
      (let [[why hint] (get build-dirs top)]
        (if (next segs)
          [(str "inside " top "/, " why) hint]
          ;; a top-level FILE named clogem, assets or pagefind (P4-F.1 item 7)
          [(str "where the build's own directory " top "/ goes, " why)]))
      (= top (u/lower config/out-marker))
      [(str "on " config/out-marker ", the file that marks the output directory as the build's")]
      (some #(str/includes? % (u/lower temp-marker)) segs)
      [(str "on a name containing " temp-marker ", which the build gives its temp files and deletes")]
      (search/work-dir-name? top)
      [(str "on a " search/work-dir-prefix "… name, which the search step uses for its own directories")])))

(defn output-collisions
  "Every output of this build that another output of this same build would
  have to contain: `/assets/demo.txt/` writes `<out>/assets/demo.txt/index.html`
  while the site asset `assets/demo.txt` writes `<out>/assets/demo.txt` —
  one path cannot be both a file and a directory, and whichever is written
  second either throws mid-write or buries the other. `outputs` are
  {:file :what} (`:what` {:label :noun :source}); a `:reserved?` one is a
  directory some other step owns whole (`<out>/pagefind/`), never itself
  written. Each output's ancestors inside `out` are looked up, one map lookup
  each, in the set of this build's own outputs: what is already on disk is
  `check-outputs!`'s business. Returns [{:inner :outer :file}] — `:inner`
  the output that would go inside `:outer`, `:file` the path both claim.

  A `:static?` output (§11.3 item 15) also collides, as `:kind`:

    :reserved  — with a path the build owns (`static-reserved`; `:outer` nil);
    :duplicate — with another output at the same path, a page's
                 `index.html`, `feed.xml`, `robots.txt` or a site asset.

  Paths are case-folded (macOS, Windows) for any pair that includes a static
  file and for `:duplicate` pairs where neither side is a site asset (so two
  pages differing only in case, such as `/pages/Abc/` and `/pages/abc/`, are
  refused while two case-differing site assets still build as before)."
  [out outputs]
  (let [out      (normal-abs out)
        written  (remove :reserved? outputs)
        k        #(str (normal-abs (:file %)))
        by-file  (into {} (map (fn [o] [(k o) o])) outputs)
        statics  (filter :static? written)
        reserved (into {} (keep (fn [o] (when-let [why (static-reserved out o)] [(k o) why]))) statics)
        folded   #(u/lower (k %))
        static-by-lower (into {} (map (fn [o] [(folded o) o])) statics)
        all-by-lower    (into {} (map (fn [o] [(u/lower (k o)) o])) outputs)
        lookup   (fn [o a]
                   (let [s (str a)]
                     (or (get by-file s)
                         (get static-by-lower (u/lower s))
                         (when (:static? o) (get all-by-lower (u/lower s))))))
        nested   (for [o written
                       :let [hit (loop [a (fs/parent (normal-abs (:file o)))]
                                   (when (and a (inside? out a))
                                     (if-let [h (lookup o a)]
                                       [a h]
                                       (recur (fs/parent a)))))]
                       :when hit
                       ;; a static file on a reserved path is reported as that
                       :when (not-any? #(and (:static? %) (contains? reserved (k %))) [o (second hit)])]
                   {:inner o :outer (second hit) :file (first hit)})
        ;; a static file where a page's directory goes is one error, not
        ;; one per page below it (P4-F.1 item 7): the shallowest is named
        firsts   (->> (filter #(:static? (:outer %)) nested)
                      (group-by #(k (:outer %)))
                      (map (fn [[_ cs]] (first (sort-by (juxt #(count (k (:inner %))) #(k (:inner %))) cs))))
                      set)
        nested   (filter #(or (not (:static? (:outer %))) (contains? firsts %)) nested)
        dups     (for [[_ os] (group-by folded written)
                       :when (next os)
                       [i a] (map-indexed vector os)
                       b     (drop (inc i) os)
                       :when (or (:static? a) (:static? b)
                                 (not (or (:site-asset? a) (:site-asset? b))))
                       :let  [[inner outer] (if (:static? b) [b a] [a b])]
                       :when (not (and (:static? inner) (contains? reserved (k inner))))]
                   {:kind :duplicate :inner inner :outer outer :file (normal-abs (:file inner))})]
    (vec (concat
          (for [o statics :let [why (get reserved (k o))] :when why]
            {:kind :reserved :inner o :file (normal-abs (:file o)) :why why})
          nested
          dups))))

(defn collision-message
  "What `output-collisions` found, in words naming both outputs and where
  each comes from."
  [out {:keys [inner outer file kind why]}]
  (let [out    (normal-abs out)
        page   (some #(when (= "a page" (get-in % [:what :noun])) %) [inner outer])
        static (some #(when (:static? %) %) [inner outer])]
    (case kind
      :reserved
      (str (what-label out inner) " would be written to " (out-rel out file) ", " (first why) ". "
           (or (second why) (str "Rename or move " (get-in inner [:what :source]) ".")))
      :duplicate
      (let [sourced-page (or (some #(when (and (= "a page" (get-in % [:what :noun]))
                                               (get-in % [:what :source])) %)
                                   [inner outer])
                             page)]
        (str (when (= "a page" (get-in inner [:what :noun])) "the page ")
             (what-label out inner) " and "
             (when (= "a page" (get-in outer [:what :noun])) "the page ")
             (what-label out outer) " would both be written to "
             (out-rel out file) ". "
             (cond
               static
               (cond
                 (not= "robots.txt" (u/lower (str (fs/relativize out (normal-abs (:file outer))))))
                 (str "Rename or move " (get-in inner [:what :source]) ".")
                 ;; P4-F.1 item 7: the owner may already ship their own
                 (get-in outer [:what :asset])
                 (str "Your " (get-in outer [:what :asset]) " already ships as /robots.txt: delete "
                      (get-in inner [:what :source]) ", or merge it into " (get-in outer [:what :asset]) ".")
                 :else
                 (str "To ship your own robots.txt, move " (get-in inner [:what :source])
                      " into the assets directory: a robots.txt there replaces the generated one."))
               sourced-page
               (str "Choose another permalink for " (get-in sourced-page [:what :uri]) ".")
               :else
               "Rename one of them.")))
      (str (what-label out inner) " would put " (get-in inner [:what :noun] "a file")
           " inside " (what-label out outer)
           (if (:reserved? outer)
             ", which is replaced whole on every build"
             (str ": " (out-rel out file) " cannot be both a file and a directory"))
           ". "
           (cond
             static (str "Rename or move " (get-in static [:what :source]) ".")
             page   (str "Choose another permalink for " (get-in page [:what :uri]) ".")
             :else  "Rename one of them.")))))

(defn- check-outputs!
  "Throw, before anything is swept or written, if two of this build's own
  outputs collide (`output-collisions`: one would have to be a directory
  holding the other), if an output would land
  outside `out` (a `..` that slipped past analysis), where a directory now
  stands (an earlier build's `assets/docs/` where `assets/docs` is now a
  file: a rename would move the file INTO it), or below a file where a
  directory now belongs (the reverse: an earlier build's file `assets/docs`
  where `assets/docs/readme.txt` now needs a directory — `create-dirs`
  would throw mid-write and leave `dist/` mixed). A symlinked directory
  inside `out` still counts as a directory. Each ancestor is checked once."
  [out outputs]
  (when-let [cs (seq (output-collisions out outputs))]
    (throw (ex-info (str "cannot build: " (str/join "\n" (map #(collision-message out %) cs)))
                    {:babashka/exit 1 :clogem/file (str (:file (first cs)))})))
  (let [checked (volatile! #{})]
    (doseq [{:keys [file]} (remove :reserved? outputs)
            :let [f (normal-abs file)]]
      (when-not (inside? out f)
        (throw (ex-info (str "refusing to write " file ": it is outside the output directory " out)
                        {:babashka/exit 1 :clogem/file (str file)})))
      (when (fs/directory? f {:nofollow-links true})
        (throw (ex-info (str "cannot write " f ": a directory is in the way (left by an earlier build?). "
                             "Remove " f " or run `bb clean`, then build again.")
                        {:babashka/exit 1 :clogem/file (str f)})))
      (loop [a (fs/parent f)]
        (when (and a (inside? out a) (not (contains? @checked (str a))))
          (when (and (fs/exists? a {:nofollow-links true}) (not (fs/directory? a)))
            (throw (ex-info (str "cannot write " f ": " a
                                 (if (and (fs/sym-link? a) (not (fs/exists? a)))
                                   " is a broken symlink where a directory now belongs "
                                   " is a file where a directory now belongs ")
                                 "(left by an earlier build?). Remove " a " or run `bb clean`, then build again.")
                            {:babashka/exit 1 :clogem/file (str a)})))
          (vswap! checked conj (str a))
          (recur (fs/parent a)))))))

(defn- invalidate-cache!
  "Drop cached directory listings for `parent-dir` and any cached path at or
  below `renamed-dir` after a case-only directory rename."
  [cache parent-dir renamed-dir]
  (let [pk (u/lower (str parent-dir))
        rk (u/lower (str renamed-dir))
        rp (str rk java.io.File/separator)]
    (swap! cache (fn [m]
                   (reduce-kv (fn [acc k v]
                                (let [lk (u/lower k)]
                                  (if (or (= lk pk) (= lk rk) (str/starts-with? lk rp))
                                    acc
                                    (assoc acc k v))))
                              {} m)))))

(defn- fix-dir-case!
  "On a case-insensitive filesystem (macOS, Windows), rename any existing
  ancestor directory of `outputs` inside `out` whose on-disk casing differs
  from what this build writes (e.g. `pages/Abc` → `pages/abc` after a
  case-only permalink change). Walks unique parent directory prefixes
  shallowest-first using a portable two-step rename
  (`actual` → `.clogem-case-<pid>-<nano>` → `expected`). Only renames when
  the OS treats `actual` and `expected` as the same directory
  (`Files/isSameFile`), so case-sensitive filesystems are untouched and
  symlinks are never moved. Transient I/O failures (e.g. a directory briefly
  locked on Windows) are caught cleanly; `sweep-stale-html!`'s
  `Files/isSameFile` guard still protects the page."
  [out outputs cache]
  (let [orig-out (normal-abs out)]
    (when (fs/directory? orig-out)
      (let [real-out (fs/real-path orig-out)
            rebase   (fn [p]
                       (let [p (normal-abs p)]
                         (if (and (not= (str orig-out) (str real-out)) (inside? orig-out p))
                           (normal-abs (fs/path real-out (fs/relativize orig-out p)))
                           p)))
            prefixes (->> outputs
                          (keep (fn [{:keys [file]}]
                                  (let [f (rebase file)
                                        d (fs/parent f)]
                                    (when (and d (inside? real-out d))
                                      (mapv str (iterator-seq (.iterator ^java.nio.file.Path (fs/relativize real-out d))))))))
                          (mapcat (fn [segs]
                                    (for [i (range 1 (inc (count segs)))]
                                      (subvec segs 0 i))))
                          distinct
                          (sort-by (juxt count identity)))
            casings  (reduce (fn [acc segs]
                               (let [parent-segs (pop segs)
                                     seg         (peek segs)]
                                 (update acc [parent-segs (u/lower seg)] (fnil conj #{}) seg)))
                             {} prefixes)
            pid      (.pid (java.lang.ProcessHandle/current))]
        (doseq [segs prefixes
                :let [parent-segs  (pop segs)
                      expected-seg (peek segs)]
                :when (= 1 (count (get casings [parent-segs (u/lower expected-seg)])))
                :let [parent-dir (if (seq parent-segs)
                                   (apply fs/path real-out parent-segs)
                                   real-out)]
                :when (fs/directory? parent-dir {:nofollow-links true})
                :let [entries (entry-names cache parent-dir)]
                :when (not (contains? entries expected-seg))
                :let [expected-lc (u/lower expected-seg)
                      actual      (some #(when (and (= (u/lower %) expected-lc)
                                                    (fs/directory? (fs/path parent-dir %) {:nofollow-links true}))
                                           %)
                                        entries)]
                :when actual
                :let [src (fs/path parent-dir actual)
                      dst (fs/path parent-dir expected-seg)]
                :when (try (java.nio.file.Files/isSameFile src dst)
                           (catch Exception _ false))]
          (let [tmp (fs/path parent-dir (str ".clogem-case-" pid "-" (System/nanoTime)))]
            (try
              (fs/move src tmp)
              (try
                (fs/move tmp dst)
                (invalidate-cache! cache parent-dir src)
                (catch java.io.IOException _
                  (try (fs/move tmp src) (catch java.io.IOException _ nil))))
              (catch java.io.IOException _ nil))))))))

(defn write-outputs!
  "Write each output whose bytes differ from what is on disk, atomically,
  into `out`, after checking every output (`check-outputs!`, with the
  `reserved` directories other steps own), sweeping abandoned temp files,
  and fixing case-only directory renames (`fix-dir-case!`).
  Returns {:written n :unchanged n :files [every output file]}."
  [out outputs & [reserved]]
  (let [out   (normal-abs out)
        files (mapv :file outputs)
        cache (atom {})]
    (check-outputs! out (concat outputs reserved))
    ;; P4-D.3 item 1: what makes it a directory `bb clean` may delete —
    ;; once the outputs are known to fit, before the first is written
    (config/mark-out-dir! out)
    (sweep-temp-files! out)
    (fix-dir-case! out outputs cache)
    (reduce (fn [acc {:keys [file bytes]}]
              (if (same-bytes? cache file bytes)
                (update acc :unchanged inc)
                (do (write-atomically! file bytes)
                    (update acc :written inc))))
            {:written 0 :unchanged 0 :files files}
            outputs)))

(defn- page-what
  "A page output's `:what`: its URI and, when known, the file it comes from
  (`:clogem/source` on its page-map thunk)."
  [cfg uri f]
  (let [src (some->> (:clogem/source (meta f)) (site-rel cfg))]
    {:uri uri :noun "a page" :source src
     :label (str uri (when src (str " (from " src ")")))}))

(defn- reserved-outputs
  "The directories under `out` that another step replaces whole: Pagefind's
  `pagefind/`, when search is on (D-P3-8)."
  [cfg]
  (when (search/enabled? cfg)
    [{:file (fs/path (config/out-dir cfg) search/output-subdir) :reserved? true
      :what {:label (str "the search index " search/output-subdir "/")}}]))

(defn planned-outputs
  "Every file a build of `model` would write, as {:file :what}, plus its
  `reserved-outputs` — the pages (from the page map, none rendered), the
  theme's and the site's assets (listed, not read), the feeds, the sitemap,
  robots.txt (none produced) and the static directory's files (§11.3 item
  15)."
  [model]
  (theme-ops/with-namespace-overrides (:cfg model)
    (let [model (prepare model)
          cfg   (:cfg model)
          out   (config/out-dir cfg)
          base  (config/base-path cfg)
          pages (page-map model)]
      (vec (concat
            (for [[uri f] pages]
              {:file (page-file base out uri f) :what (page-what cfg uri f)})
            (for [rel (keys (assets/files cfg))]
              {:file (fs/path out "clogem" rel) :what (theme-file-what rel)})
            (for [[p file] (site-assets cfg)]
              {:file file :what (site-asset-what cfg p) :site-asset? true})
            (map #(dissoc % :content) (seo-plan cfg model pages))
            ;; §11.3 item 15: listed, not read
            (for [[p rel] (static-files cfg)]
              {:file (fs/path out rel) :what (static-what cfg p) :static? true})
            (static-pages/planned-outputs cfg)
            (reserved-outputs cfg))))))

(defn warn-missing-logo!
  "Task E2: warn when a site-path `:theme :logo` names no file this build
  writes (`plan`, `planned-outputs`) — the site's `assets/`, the static
  directory, a theme file. The image is still linked. An `https://` logo
  is not checked."
  [cfg out plan]
  (let [logo (get-in cfg [:theme :logo])]
    (when (and (string? logo) (str/starts-with? logo "/"))
      (let [base  (config/base-path cfg)
            path  (u/percent-decode (str/replace logo #"[?#].*$" ""))
            path  (if (and (not= "/" base) (str/starts-with? path base)) (subs path (count base)) path)
            file  (str (normal-abs (fs/path out (str/replace path #"^/+" ""))))
            files (into #{} (comp (remove :reserved?) (map #(str (normal-abs (:file %))))) plan)]
        (when-not (contains? files file)
          (diag/warn! nil (str ":theme :logo " (pr-str logo) " names no file the build writes; "
                               "the navbar links it all the same.")
                      (str "Put the image in the assets directory (its " (get-in cfg [:content :assets-dir])
                           "/logo.svg is :logo \"/assets/logo.svg\") or the static directory, "
                           "or use an https:// URL.")))))))

(defn check-output-collisions!
  "Report, as errors, the outputs of `model` that would collide
  (`output-collisions`) — what `doctor` and the build's analysis run, so a
  permalink such as `/assets/demo.txt/` or `/robots.txt/` is a content error
  before anything is rendered. The page map's own diagnostics are not
  repeated here; the links the copy skips, a static 404 page named in
  another case and a missing logo are warned about. Returns the
  collisions."
  [model]
  (let [out    (config/out-dir (:cfg model))
        [plan] (diag/collecting (planned-outputs model))
        cs     (output-collisions out plan)]
    (warn-skipped-links! (:cfg model))
    (warn-static-404-case! (:cfg model))
    (warn-missing-logo! (:cfg model) out plan)
    (doseq [{:keys [inner outer] :as c} cs]
      (diag/error! (or (get-in inner [:what :source]) (get-in outer [:what :source]))
                   (collision-message out c)))
    cs))

(defn render-site
  "Render the whole site into memory: every page, the theme's and the site's
  assets (their bytes read here), the feeds, the sitemap, robots.txt and
  the static directory's files (§11.3 item 15).
  Writes nothing, so any failure here — a page that throws, an asset that
  cannot be read — leaves `dist/` untouched. The pages' diagnostics are
  emitted (in `diag/sorted` order) to the caller's sink. Returns
  {:outputs [{:file :bytes}] :pages n :articles n :variants n :out dir}."
  [cfg model]
  (theme-ops/with-namespace-overrides cfg
    (let [cfg         (cond
                        (contains? cfg :clogem/plugins) cfg
                        (contains? (:cfg model) :clogem/plugins)
                        (merge cfg (select-keys (:cfg model) [:clogem/plugins :clogem/claimed-fences]))
                        :else (plugins/ensure-loaded cfg))
          out         (config/out-dir cfg)
          ;; §11.3 item 10: Chroma is fetched, verified and listed before a
          ;; page renders — in `build` a failure stops here, before anything
          ;; is written; highlight.css is one of the theme files
          ;; CLOGEM_JOBS read (and a bad value warned about) once per build
          n           (jobs)
          model       (prepare (assoc model :cfg cfg))
          ;; whether the site has code or math is read from the parsed bodies,
          ;; so they are parsed first when highlighting or math is enabled
          parsed      (when (or (highlight/enabled? cfg) (math/enabled? cfg))
                        (pre-parse model n))
          asts        (map second (:sources parsed))
          hl          (highlight/session cfg (highlight/has-code? cfg asts))
          _           (highlight-pre-pass! hl parsed)
          mth         (math/session cfg (math/has-math? asts))
          ;; Task E2: each file's last commit date, from one `git log` pass,
          ;; only under :theme :last-updated true (`clogem.gitlog`)
          git-dates   (gitlog/dates cfg)
          cfg         (cond-> (:cfg model)
                        git-dates (assoc :clogem/git-dates git-dates)
                        hl        (assoc :clogem/highlight hl)
                        mth       (assoc :clogem/math mth))
          theme-files (assets/files cfg)
          ;; the fingerprints every page's asset URLs carry are those of the
          ;; very bytes asset-outputs writes (D-P4-7)
          cfg         (assoc cfg :clogem/asset-versions (assets/versions theme-files))
          model       (cond-> (assoc model :cfg cfg) parsed (assoc :clogem/parsed parsed))
          pages       (page-map model)
          base        (config/base-path cfg)
          [rendered ds plug-outs]
          (if (plugins/active? cfg)
            (render-pages-with-plugins cfg out pages n)
            (let [[r d] (render-pages pages n)]
              [r d []]))
          _           (diag/emit-all! ds)
          page-outs   (mapv (fn [[uri bytes]]
                              {:file (page-file base out uri (get pages uri)) :bytes bytes
                               :what (page-what cfg uri (get pages uri))})
                            rendered)]
      {:outputs  (vec (concat page-outs
                              (asset-outputs cfg theme-files)
                              plug-outs
                              (seo-outputs cfg model pages)
                              (static-outputs cfg)
                              (static-pages/outputs cfg)))
       :reserved (reserved-outputs cfg)
       :pages    (count page-outs)
       :articles (count (:articles model))
       :variants (reduce + (map #(count (:variants %)) (vals (:articles model))))
       :out      (str out)})))

(defn write-site!
  "Write what `render-site` produced into the output directory, then sweep
  the `.html` files no longer produced (§11.2 item 46). Besides those it
  deletes only the temp files killed builds abandoned (`sweep-temp-files!`)
  and the directories either sweep leaves empty — `CNAME`, `.nojekyll`, a
  verification file the site owner or a CI step put there all stay.
  Returns the render summary plus {:written :unchanged :stale :stale-theme}:
  stale pages, and stale files under `<out>/clogem/`, which is the
  generator's own (`sweep-stale-html!`).

  Any existing directory the config accepts is written into, as in 0.2.0,
  and marked (`config/mark-out-dir!`); the sweep runs only in one that was
  marked BEFORE this build (P4-D.4 item 3), so the first build into a
  directory of the author's own — or one 0.2.0 built — deletes nothing,
  and the next sweeps only what a clogem build wrote there since."
  [{:keys [outputs reserved out] :as rendered}]
  (fs/create-dirs out)
  (let [orig-out (normal-abs out)
        real-out (if (fs/directory? orig-out) (fs/real-path orig-out) orig-out)
        theme    (fs/path real-out "clogem")
        marked?  (config/out-owned? out)
        {:keys [written unchanged files]} (write-outputs! out outputs reserved)
        stale    (if marked? (sweep-stale-html! out files) [])
        pages    (count (filter html-file? stale))
        stheme   (count (filter #(and (not (html-file? %)) (inside? theme %)) stale))]
    (-> rendered
        (dissoc :outputs :reserved)
        (assoc :written written :unchanged unchanged :stale pages
               :stale-theme stheme))))

(defn build!
  "Render, then export: `render-site`, then `write-site!`. Returns a summary
  map. A render or read failure raises before a single file is written; an
  I/O failure while writing can leave some files updated."
  [cfg model]
  (write-site! (render-site cfg model)))

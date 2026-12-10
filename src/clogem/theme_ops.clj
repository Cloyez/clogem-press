;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.theme-ops
  "Theme eject, override inventory, and runtime override lifecycle (`bb theme`,
  DESIGN.md §5.3 & §8).

  A site customizes the theme along a ladder:

    1. `site.edn` options
    2. `overrides/custom.css` (additive stylesheet loaded after `theme.css`)
    3. `i18n/<lang>.edn` (UI string overrides, deep-merged automatically)
    4. `:theme :html-modules`
    5. Ejected assets (`overrides/css/theme.css`, `overrides/js/mode.js`,
       `overrides/icons.svg`, ...) and ejected Clojure templates
       (`overrides/clogem/theme/<name>.clj`), which shadow the built-ins.

  This namespace intentionally does not require `clogem.assets`, `clogem.render`,
  `clogem.dev`, `clogem.cli`, or `clogem.theme.*` at load time so any of them
  can depend on `clogem.theme-ops` without a circular dependency."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.sprite :as sprite]
            [clogem.util :as u])
  (:import [java.nio.file Path]
           [java.security MessageDigest]
           [java.util Arrays]))

;; ---------------------------------------------------------------------------
;; Inventory of ejectable targets

(def theme-namespaces
  "Ejectable `clogem.theme.*` namespaces in strict topological dependency order
  so loading or restoring overrides propagates cleanly.

  Dependency edges among theme namespaces:
    icons     <- identity, modules, layout, parity
    identity  <- modules, layout, page, home, indexes
    modules   <- layout, page, home, catalogue
    layout    <- parity, page, home, indexes, catalogue
    parity    <- page, home, catalogue"
  ["icons" "identity" "modules" "layout" "parity" "page" "home" "indexes" "catalogue"])

(def ^:private theme-namespace-set
  (set theme-namespaces))

(defn theme-ns-symbol
  "Convert short theme namespace name (e.g. \"layout\") to its symbol
  (`clogem.theme.layout`)."
  [ns-name]
  (symbol (str "clogem.theme." ns-name)))

(def ^:private theme-ns-syms
  (mapv theme-ns-symbol theme-namespaces))

(def ^:private theme-deps
  "Direct dependencies between `clogem.theme.*` namespaces, used to refresh
  downstream built-in namespaces when an upstream namespace (notably `icons`,
  which defines the `icon` macro) is overridden or restored."
  {'clogem.theme.icons     #{}
   'clogem.theme.identity  #{'clogem.theme.icons}
   'clogem.theme.modules   #{'clogem.theme.icons 'clogem.theme.identity}
   'clogem.theme.layout    #{'clogem.theme.icons 'clogem.theme.identity 'clogem.theme.modules}
   'clogem.theme.parity    #{'clogem.theme.icons 'clogem.theme.layout}
   'clogem.theme.page      #{'clogem.theme.identity 'clogem.theme.layout 'clogem.theme.modules 'clogem.theme.parity}
   'clogem.theme.home      #{'clogem.theme.identity 'clogem.theme.layout 'clogem.theme.modules 'clogem.theme.parity}
   'clogem.theme.indexes   #{'clogem.theme.identity 'clogem.theme.layout}
   'clogem.theme.catalogue #{'clogem.theme.layout 'clogem.theme.modules 'clogem.theme.parity}})

(def ^:private static-asset-subdirs
  "Built-in theme resource subdirectories whose files can be ejected into
  `<site>/overrides/`. `i18n/` is excluded (site overrides live in
  `<site>/i18n/<lang>.edn`), and `icons/` is excluded (the built sprite is
  ejected as `icons.svg`)."
  ["css" "js" "fonts"])

(def ^:private sprite-asset
  "Generated icon sprite path under `<out>/clogem/` and `<site>/overrides/`."
  "icons.svg")

(def ^:private alias-hints
  "Common conceptual names a site owner may try to eject, mapped to a helpful
  message naming the real namespace or asset target."
  {"sidebar"
   "sidebar is rendered by layout (clogem.theme.layout); run: bb theme eject layout"
   "navbar"
   "navbar is rendered by layout (clogem.theme.layout); run: bb theme eject layout"
   "nav"
   "nav is rendered by layout (clogem.theme.layout); run: bb theme eject layout (or js/nav.js for navbar behavior)"
   "toc"
   "toc is rendered by layout (clogem.theme.layout); run: bb theme eject layout (or js/toc.js for scroll-spy behavior)"
   "header"
   "header is rendered by layout (clogem.theme.layout); run: bb theme eject layout"
   "footer"
   "footer is rendered by layout (clogem.theme.layout) and identity (clogem.theme.identity); run: bb theme eject layout"
   "article"
   "article pages are rendered by page (clogem.theme.page); run: bb theme eject page"
   "post"
   "post pages are rendered by page (clogem.theme.page); run: bb theme eject page"
   "blogger"
   "blogger card is rendered by identity (clogem.theme.identity); run: bb theme eject identity"
   "banner"
   "home banner is rendered by identity (clogem.theme.identity) and home (clogem.theme.home); run: bb theme eject identity"
   "social"
   "social icons are rendered by identity (clogem.theme.identity); run: bb theme eject identity"
   "categories"
   "categories index is rendered by indexes (clogem.theme.indexes); run: bb theme eject indexes"
   "tags"
   "tags index is rendered by indexes (clogem.theme.indexes); run: bb theme eject indexes"
   "archives"
   "archives index is rendered by indexes (clogem.theme.indexes); run: bb theme eject indexes"
   "custom.css"
   "overrides/custom.css is additive (loaded after theme.css) and does not need ejecting; create <site>/overrides/custom.css directly, or run: bb theme eject css/theme.css to replace the built-in stylesheet"
   "overrides/custom.css"
   "overrides/custom.css is additive (loaded after theme.css) and does not need ejecting; create <site>/overrides/custom.css directly, or run: bb theme eject css/theme.css to replace the built-in stylesheet"})

(defn- unix-rel
  "Format path `p` with `/` separators across all platforms."
  [p]
  (str/replace (str p) "\\" "/"))

(defn theme-resource-dir
  "Locate the built-in theme's static resources directory on the classpath."
  []
  (some-> (io/resource "clogem/theme/resources/css/theme.css")
          .toURI fs/path fs/parent fs/parent))

(defn ejectable-assets
  "Sorted vector of every ejectable theme asset relative path (forward slashes),
  covering `css/`, `js/`, `fonts/`, and the generated `icons.svg` sprite.
  Never includes `i18n/*.edn`."
  []
  (let [static (when-let [root (theme-resource-dir)]
                 (for [sub  static-asset-subdirs
                       :let [dir (fs/path root sub)]
                       :when (fs/directory? dir)
                       p    (fs/glob dir "**")
                       :when (fs/regular-file? p)]
                   (unix-rel (fs/relativize root p))))]
    (vec (sort (distinct (conj (vec static) sprite-asset))))))

;; ---------------------------------------------------------------------------
;; Reading built-in target bytes

(defn builtin-asset-bytes
  "Return the built-in `^bytes` for ejectable asset `rel`, or nil if `rel` is
  not an ejectable theme asset. For `icons.svg`, builds the sprite for `cfg`'s
  brands in use (or UI icons only when `cfg` is nil)."
  ([rel] (builtin-asset-bytes nil rel))
  ([cfg rel]
   (cond
     (= sprite-asset rel)
     (.getBytes ^String (sprite/sprite (sprite/brands-in-use cfg)) "UTF-8")

     (contains? (set (ejectable-assets)) rel)
     (when-let [root (theme-resource-dir)]
       (let [f (fs/path root rel)]
         (when (fs/regular-file? f)
           (fs/read-all-bytes f))))

     :else nil)))

(defn builtin-namespace-bytes
  "Return the built-in source `^bytes` for theme namespace `ns-name` (e.g.
  \"layout\"), or nil if `ns-name` is not in `theme-namespaces`."
  [ns-name]
  (when (contains? theme-namespace-set ns-name)
    (let [res-path (str "clogem/theme/" ns-name ".clj")]
      (if-let [url (io/resource res-path)]
        (with-open [in (.openStream url)]
          (.readAllBytes in))
        (when-let [res-dir (theme-resource-dir)]
          (let [f (fs/path (fs/parent res-dir) (str ns-name ".clj"))]
            (when (fs/regular-file? f)
              (fs/read-all-bytes f))))))))

;; ---------------------------------------------------------------------------
;; Runtime override path resolution & safety

(defn overrides-dir
  "Return `<site>/overrides` as a Path, or nil when `cfg` has no `:clogem/site-dir`."
  [cfg]
  (when (:clogem/site-dir cfg)
    (fs/path (config/site-dir cfg) "overrides")))

(defn- has-git-segment?
  "True when any path segment in `p` (a Path or `/`-separated string) is `.git`
  (case-insensitive, matching Windows/macOS filesystems)."
  [p]
  (let [segs (if (instance? Path p)
               (map str (iterator-seq (.iterator ^Path p)))
               (str/split (str p) #"/"))]
    (boolean (some #(= ".git" (u/lower %)) segs))))

(defn- safe-rel-path?
  "Lexical gate for relative override paths: rejects empty strings, absolute
  paths, backslashes, drive/stream colons, NUL bytes, `.`/`..` traversal
  segments, and `.git` segments before touching the filesystem."
  [rel-path]
  (let [s (when (string? rel-path) rel-path)]
    (and (some? s)
         (not (str/blank? s))
         (not (str/starts-with? s "/"))
         (not (re-find #"[\\:\x00]" s))
         (let [segs (str/split s #"/" -1)]
           (and (every? #(and (not (str/blank? %))
                              (not (#{"." ".."} %)))
                        segs)
                (not (has-git-segment? s)))))))

(defn- path-within-site?
  "True when real path `target-real` stays inside `site-real` (or equals it if
  `allow-eq?` is true) and does not traverse into any `.git` segment."
  [^Path site-real ^Path target-real allow-eq?]
  (and (.startsWith target-real site-real)
       (or allow-eq? (not= target-real site-real))
       (let [rel (.relativize site-real target-real)]
         (not (has-git-segment? rel)))))

(defn safe-override-file
  "Resolve `<site>/overrides/<rel-path>`. Returns the canonical `Path` when it
  exists as a regular file whose real path stays inside `(fs/real-path
  (config/site-dir cfg))` and outside any `.git` directory; otherwise nil."
  [cfg rel-path]
  (when-let [odir (overrides-dir cfg)]
    (when (safe-rel-path? rel-path)
      (let [cand (fs/path odir rel-path)]
        (when (fs/regular-file? cand)
          (try
            (let [site-real (fs/real-path (config/site-dir cfg))
                  cand-real (fs/real-path cand)]
              (when (and (fs/regular-file? cand-real)
                         (path-within-site? site-real cand-real false))
                cand-real))
            (catch java.io.IOException _ nil)))))))

(defn asset-override-bytes
  "Return the `^bytes` of `<site>/overrides/<rel>` when it exists and passes
  `safe-override-file`, else nil. Shadows built-in theme assets such as
  `css/theme.css`, `js/mode.js`, and `icons.svg` (`overrides/custom.css` stays
  additive in `clogem.assets`)."
  [cfg rel]
  (when-let [f (safe-override-file cfg rel)]
    (fs/read-all-bytes f)))

(defn namespace-override-files
  "Ordered vector of `[ns-sym path]` for every `<site>/overrides/clogem/theme/<name>.clj`
  matching `theme-namespaces`, in strict dependency order."
  [cfg]
  (if-let [odir (overrides-dir cfg)]
    (let [theme-dir (fs/path odir "clogem" "theme")]
      (if-not (fs/directory? theme-dir)
        []
        (into []
              (keep (fn [n]
                      (when-let [f (safe-override-file cfg (str "clogem/theme/" n ".clj"))]
                        [(theme-ns-symbol n) f])))
              theme-namespaces)))
    []))

;; ---------------------------------------------------------------------------
;; Dynamic namespace override lifecycle

(def ^:private active-overrides
  "Map of currently overridden `ns-sym -> {:path str :hash str}`."
  (atom {}))

(def ^:private override-lock
  "Serializes namespace override load/restore transitions."
  (Object.))

(def ^:dynamic *override-depth*
  "Nesting counter for `with-namespace-overrides` so inner scopes do not
  prematurely restore built-in namespaces while an outer scope is active."
  0)

(defn active-namespace-overrides
  "Snapshot of currently active namespace overrides (`{ns-sym {:path :hash}}`)."
  []
  @active-overrides)

(defn- sha256-bytes
  [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (->> (.digest md bs)
         (map #(format "%02x" (bit-and % 0xff)))
         (apply str))))

(defn- apply-namespace-overrides!
  "Synchronize live `clogem.theme.*` namespaces with `desired` (`{ns-sym {:path :hash}}`).
  Walks `theme-ns-syms` in strict dependency order, loading desired overrides
  via `load-file`, restoring removed overrides via `(require ns :reload)`, and
  refreshing any loaded downstream built-in namespace whose upstream dependency
  changed (so macros such as `icons/icon` stay coherent)."
  [desired]
  (locking override-lock
    (let [prev @active-overrides]
      (if (and (empty? desired) (empty? prev))
        {:loaded [] :restored []}
        (let [loaded   (volatile! [])
              restored (volatile! [])
              touched  (atom #{})]
          (doseq [ns-sym theme-ns-syms]
            (let [want (get desired ns-sym)
                  had  (get prev ns-sym)
                  deps (get theme-deps ns-sym #{})]
              (cond
                want
                (do
                  ;; Record BEFORE load-file so a partially evaluated or failed
                  ;; override is still tracked and cleanly restored on cleanup.
                  (swap! active-overrides assoc ns-sym (assoc want :dirty? true))
                  (load-file (:path want))
                  (swap! active-overrides assoc ns-sym want)
                  (vswap! loaded conj ns-sym)
                  (swap! touched conj ns-sym))

                had
                (do
                  (require ns-sym :reload)
                  (swap! active-overrides dissoc ns-sym)
                  (vswap! restored conj ns-sym)
                  (swap! touched conj ns-sym))

                (and (some @touched deps) (find-ns ns-sym))
                (do
                  (require ns-sym :reload)
                  (swap! touched conj ns-sym)))))
          {:loaded   @loaded
           :restored @restored})))))

(defn sync-namespace-overrides!
  "Load all namespace overrides present in `cfg` (in dependency order) and
  restore any previously overridden namespaces no longer present in `cfg`.
  Fast O(1) no-op when `cfg` has no namespace overrides and none are active.

  Returns `{:loaded [...] :restored [...]}`."
  [cfg]
  (let [entries (namespace-override-files cfg)
        desired (into {}
                      (map (fn [[ns-sym p]]
                             (let [bs (fs/read-all-bytes p)]
                               [ns-sym {:path (str p) :hash (sha256-bytes bs)}])))
                      entries)]
    (apply-namespace-overrides! desired)))

(defn restore-builtin-namespaces!
  "Reload any currently overridden theme namespaces from the built-in classpath
  (refreshing loaded downstream dependents) and clear active override tracking.
  Returns the vector of restored namespace symbols."
  []
  (:restored (apply-namespace-overrides! {})))

(defmacro with-namespace-overrides
  "Evaluate `body` with `cfg`'s namespace overrides synced, cleanly restoring
  built-in theme namespaces in `finally` when exiting the outermost scope."
  [cfg & body]
  `(let [cfg#    ~cfg
         outer?# (zero? *override-depth*)]
     (sync-namespace-overrides! cfg#)
     (binding [*override-depth* (inc *override-depth*)]
       (try
         ~@body
         (finally
           (when outer?#
             (restore-builtin-namespaces!)))))))

;; ---------------------------------------------------------------------------
;; Target resolution & error helpers

(defn- fail!
  ([msg] (fail! msg nil))
  ([msg hint]
   (throw (ex-info (str "clogem-press: theme: " msg
                        (when hint (str "\n  hint: " hint)))
                   {:babashka/exit 1}))))

(defn- i18n-target?
  "True when `s` refers to theme i18n EDN files rather than an overrides target."
  [s]
  (let [norm (u/lower (str/replace s "\\" "/"))]
    (boolean
     (or (= norm "i18n")
         (str/starts-with? norm "i18n/")
         (str/includes? norm "/i18n/")))))

(defn- normalize-ns-candidate
  "Extract the bare namespace name when `s` is written as `layout`,
  `layout.clj`, `clogem.theme.layout`, `clogem/theme/layout.clj`, or
  `theme/layout.clj`; otherwise nil."
  [s]
  (let [norm (-> s (str/replace "\\" "/") (str/replace #"^\./+" ""))]
    (cond
      (contains? theme-namespace-set norm)
      norm

      (str/starts-with? norm "clogem.theme.")
      (let [n (subs norm (count "clogem.theme."))]
        (when (contains? theme-namespace-set n) n))

      (re-matches #"(?:clogem/)?theme/([a-z0-9_-]+)\.clj" norm)
      (let [[_ n] (re-matches #"(?:clogem/)?theme/([a-z0-9_-]+)\.clj" norm)]
        (when (contains? theme-namespace-set n) n))

      (re-matches #"([a-z0-9_-]+)\.clj" norm)
      (let [[_ n] (re-matches #"([a-z0-9_-]+)\.clj" norm)]
        (when (contains? theme-namespace-set n) n))

      :else nil)))

(defn- alias-key
  "Normalize `s` for looking up friendly alias hints (e.g. `theme/sidebar.clj`
  -> `sidebar`)."
  [s]
  (let [norm (-> s (str/replace "\\" "/") (str/replace #"^\./+" "") u/lower)]
    (or (when (contains? alias-hints norm) norm)
        (let [stripped (-> norm
                           (str/replace #"^(?:clogem/)?theme/" "")
                           (str/replace #"\.clj$" ""))]
          (when (contains? alias-hints stripped) stripped)))))

(defn resolve-target
  "Resolve user-supplied `raw-target` to `{:kind :namespace|:asset :target str :dest-rel str}`.
  Throws `{:babashka/exit 1}` with a helpful hint on i18n targets, aliases,
  bare asset filenames, or unknown targets."
  [raw-target]
  (let [trimmed (some-> raw-target str str/trim u/blank->nil)]
    (when-not trimmed
      (fail! "eject requires a target name (e.g. `bb theme eject layout` or `bb theme eject css/theme.css`)."
             "Run `bb theme list` to see all ejectable namespaces and assets."))
    (when (i18n-target? trimmed)
      (fail! (str (pr-str trimmed) " is not an overrides/ target — UI strings belong in <site>/i18n/<lang>.edn.")
             "Create `<site>/i18n/<lang>.edn` (for example `i18n/en.edn`) with only the keys you want to change; clogem-press deep-merges it over the built-in theme strings automatically."))
    (let [assets    (ejectable-assets)
          asset-set (set assets)
          norm      (-> trimmed (str/replace "\\" "/") (str/replace #"^\./+" ""))]
      (cond
        (normalize-ns-candidate trimmed)
        (let [n (normalize-ns-candidate trimmed)]
          {:kind     :namespace
           :target   n
           :dest-rel (str "clogem/theme/" n ".clj")})

        (contains? asset-set norm)
        {:kind     :asset
         :target   norm
         :dest-rel norm}

        (alias-key trimmed)
        (fail! (str "cannot eject " (pr-str trimmed) ".")
               (get alias-hints (alias-key trimmed)))

        :else
        (let [by-basename (filterv #(= (u/lower norm)
                                       (u/lower (str (fs/file-name %))))
                                   assets)]
          (if (seq by-basename)
            (fail! (str "unknown theme target " (pr-str trimmed) ".")
                   (str "Did you mean " (str/join " or " by-basename)
                        "? Run: bb theme eject " (first by-basename)))
            (let [all-targets (concat theme-namespaces assets)
                  guess       (u/closest norm all-targets 3)]
              (fail! (str "unknown theme target " (pr-str trimmed) ".")
                     (str (when guess (str "Did you mean `" guess "`? "))
                          "Run `bb theme list` to see all ejectable targets.")))))))))

;; ---------------------------------------------------------------------------
;; Subcommand implementations

(defn list-targets
  "Compute ejectable namespaces and assets for `cfg`, marking each overridden
  entry currently present under `<site>/overrides/`."
  [cfg]
  (let [ns-items
        (mapv (fn [n]
                (let [rel (str "clogem/theme/" n ".clj")]
                  {:name        n
                   :namespace   (theme-ns-symbol n)
                   :rel         rel
                   :overridden? (boolean (safe-override-file cfg rel))}))
              theme-namespaces)
        asset-items
        (mapv (fn [rel]
                {:rel         rel
                 :overridden? (boolean (safe-override-file cfg rel))})
              (ejectable-assets))]
    {:namespaces ns-items
     :assets     asset-items}))

(defn- print-list!
  [{:keys [namespaces assets]}]
  (println "Theme namespaces (overrides/clogem/theme/<name>.clj):")
  (doseq [{:keys [name namespace overridden?]} namespaces]
    (println (format "  %-12s %-26s%s"
                     name (str namespace) (if overridden? " [overridden]" ""))))
  (println)
  (println "Theme assets (overrides/<path>):")
  (doseq [{:keys [rel overridden?]} assets]
    (println (format "  %-39s%s"
                     rel (if overridden? " [overridden]" ""))))
  (println)
  (println "Note: overrides/custom.css is additive (loaded after theme.css; create it directly).")
  (println "Note: i18n string overrides live in <site>/i18n/<lang>.edn (deep-merged automatically)."))

(defn- verify-eject-destination!
  "Ensure writing to `dest` inside `<site>/overrides/` cannot escape the site
  directory or write into `.git` through an existing symlink."
  [cfg dest]
  (let [site-dir (config/site-dir cfg)]
    (when (fs/exists? site-dir)
      (let [site-real (fs/real-path site-dir)
            ;; Walk upward to the closest existing ancestor of `dest`
            existing  (loop [p (fs/absolutize dest)]
                        (cond
                          (nil? p) nil
                          (fs/exists? p {:nofollow-links true}) p
                          :else (recur (fs/parent p))))]
        (when existing
          (let [anc-real (try (fs/real-path existing)
                              (catch java.io.IOException _ nil))]
            (when (or (nil? anc-real)
                      (not (path-within-site? site-real anc-real true)))
              (fail! (str "refusing to write outside the site directory: " dest)
                     "Ensure `overrides/` and its subdirectories do not symlink outside the site or into `.git`."))))))))

(defn eject-target!
  "Copy built-in target `target` into `<site>/overrides/`. Refuses to overwrite
  an existing file unless `:force true`. Respects `:dry-run true`."
  [cfg target {:keys [force dry-run]}]
  (let [{:keys [kind target dest-rel]} (resolve-target target)
        odir     (or (overrides-dir cfg)
                     (fail! "no site directory configured."))
        dest     (fs/path odir dest-rel)
        exists?  (fs/exists? dest {:nofollow-links true})
        dry-run? (boolean dry-run)
        force?   (boolean force)]
    (verify-eject-destination! cfg dest)
    (when (and exists? (fs/directory? dest {:nofollow-links true}))
      (fail! (str dest " exists and is a directory; refusing to overwrite.")))
    (when (and exists? (not force?))
      (fail! (str "override already exists: " dest)
             "Pass --force to overwrite it."))
    (let [^bytes bs (case kind
                      :namespace (builtin-namespace-bytes target)
                      :asset     (builtin-asset-bytes cfg target))]
      (when-not bs
        (fail! (str "could not read built-in bytes for " (pr-str target) ".")))
      (let [shown (unix-rel (fs/relativize (config/site-dir cfg) dest))]
        (if dry-run?
          (println (format "clogem-press: [dry-run] would eject %s → %s (%d bytes)"
                           target shown (alength bs)))
          (do
            (fs/create-dirs (fs/parent dest))
            ;; Replace any existing symlink safely rather than writing through it.
            (when (fs/sym-link? dest)
              (fs/delete dest))
            (fs/write-bytes dest bs)
            (println (format "clogem-press: ejected %s → %s (%d bytes)"
                             target shown (alength bs)))))
        {:target   target
         :dest     (str dest)
         :dest-rel dest-rel
         :kind     kind
         :bytes    (alength bs)
         :dry-run? dry-run?}))))

(defn- bytes-equal?
  [^bytes a ^bytes b]
  (and (some? a) (some? b) (Arrays/equals a b)))

(defn override-status
  "Inspect `<site>/overrides/` and compare every active override against the
  current built-in bytes (also reporting additive `custom.css`)."
  [cfg]
  (let [odir      (overrides-dir cfg)
        asset-set (set (ejectable-assets))
        items
        (if (and odir (fs/directory? odir))
          (let [site-real (try (fs/real-path (config/site-dir cfg)) (catch java.io.IOException _ nil))
                odir-real (try (fs/real-path odir) (catch java.io.IOException _ nil))]
            (if-not (and site-real odir-real (path-within-site? site-real odir-real true))
              []
              (->> (fs/glob odir-real "**" {:hidden true})
                   (filter #(fs/regular-file? %))
                   (keep (fn [p]
                           (let [rel (unix-rel (fs/relativize odir-real p))]
                             (when (and (not (u/junk-file? p))
                                        (not (has-git-segment? rel)))
                               (when-let [safe-p (safe-override-file cfg rel)]
                                 [rel safe-p])))))
                   (sort-by first)
                   (mapv (fn [[rel p]]
                           (let [^bytes cur (fs/read-all-bytes p)]
                             (cond
                               (= "custom.css" rel)
                               {:rel    rel
                                :path   (str p)
                                :kind   :custom-css
                                :target "custom.css"
                                :status :additive}

                               (re-matches #"clogem/theme/([a-z0-9_-]+)\.clj" rel)
                               (let [[_ n] (re-matches #"clogem/theme/([a-z0-9_-]+)\.clj" rel)]
                                 (if (contains? theme-namespace-set n)
                                   (let [^bytes builtin (builtin-namespace-bytes n)]
                                     {:rel       rel
                                      :path      (str p)
                                      :kind      :namespace
                                      :target    n
                                      :namespace (theme-ns-symbol n)
                                      :status    (if (bytes-equal? cur builtin) :unchanged :modified)})
                                   {:rel    rel
                                    :path   (str p)
                                    :kind   :other
                                    :target rel
                                    :status :unknown}))

                               (contains? asset-set rel)
                               (let [^bytes builtin (builtin-asset-bytes cfg rel)]
                                 {:rel    rel
                                  :path   (str p)
                                  :kind   :asset
                                  :target rel
                                  :status (if (bytes-equal? cur builtin) :unchanged :modified)})

                               :else
                               {:rel    rel
                                :path   (str p)
                                :kind   :other
                                :target rel
                                :status :unknown})))))))
          [])]
    {:overrides items}))

(defn- print-status!
  [cfg {:keys [overrides]}]
  (if (empty? overrides)
    (println (str "clogem-press: no active overrides in " (overrides-dir cfg)))
    (do
      (println (str "Active overrides in " (overrides-dir cfg) ":"))
      (doseq [{:keys [rel kind status]} overrides]
        (println (format "  %-36s %-10s [%s]" rel (name kind) (name status)))))))

;; ---------------------------------------------------------------------------
;; CLI entry point

(defn- load-site-cfg
  [{:keys [cfg site-dir config-file]}]
  (or cfg
      (let [[loaded _ds] (diag/collecting
                          (config/load-config (or site-dir ".")
                                              (or config-file "site.edn")
                                              nil))]
        loaded)))

(def ^:private usage-hint
  "Available subcommands: `list`, `eject <target>`, `status`.")

(defn run!
  "Entry point for `bb theme <subcommand>`.

  Subcommands (first positional argument in `:args`, or `:cmd`):
    list             — list all ejectable theme namespaces and assets
    eject <target>   — copy a theme namespace or asset into `<site>/overrides/`
    status           — show active overrides and whether they match built-ins

  Options:
    :site-dir    site directory (default \".\")
    :config-file config filename inside `:site-dir` (default \"site.edn\")
    :cfg         optional pre-loaded config map
    :args        positional arguments vector (e.g. [\"eject\" \"layout\"])
    :cmd         optional explicit subcommand (string or keyword)
    :target      optional explicit target for `eject`
    :force       overwrite existing override file on `eject`
    :dry-run     report what `eject` would write without writing"
  [{:keys [args cmd target force dry-run] :as opts}]
  (let [pos       (vec (or args []))
        raw-cmd   (or cmd (first pos))
        sub       (when (some? raw-cmd)
                    (u/blank->nil
                     (u/lower (str/trim (if (keyword? raw-cmd) (name raw-cmd) (str raw-cmd))))))
        rest-args (if (some? cmd) pos (vec (rest pos)))
        tgt       (or target (first rest-args))]
    (when-not sub
      (fail! "missing subcommand." usage-hint))
    (case sub
      "list"
      (let [cfg (load-site-cfg opts)
            res (list-targets cfg)]
        (print-list! res)
        res)

      "eject"
      (let [cfg (load-site-cfg opts)]
        (eject-target! cfg tgt {:force force :dry-run dry-run}))

      "status"
      (let [cfg (load-site-cfg opts)
            res (override-status cfg)]
        (print-status! cfg res)
        res)

      (fail! (str "unknown subcommand " (pr-str raw-cmd) ".")
             usage-hint))))

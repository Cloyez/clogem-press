;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.static-pages
  "Third-party static HTML / CV bundle integration (`:static-pages` in `site.edn`).

  Supports two non-conflicting routing modes under the same site domain:
    1. `:mode :subpath` — e.g. `:prefix \"cv~/\"` or `\"cv/\"` -> exported to
       `<out>/cv~/...` and linked at `<base>cv~/`.
    2. `:mode :hash`    — e.g. `:prefix \"#/\"` or `\"#/cv/\"` -> exported to
       `<out>/_static/<id>/...`, linked at `<base>#/` (or `<base>#/cv/`), and
       mounted seamlessly full-viewport by `js/static-pages.js` without colliding
       with Markdown heading anchors (`#heading-slug` has no `/` after `#`).

  When `:rewrite-paths` is true (default), root-relative URLs (`/css/...`,
  `/assets/...`, `url(/img/...)`, `<base href=\"/\">`) and canonical self-origin
  URLs baked by external static generators (e.g. Jekyll `https://user.github.io//assets/...`)
  whose top-level target exists inside the bundle are rewritten to the bundle's
  mounted base path. Binary files are always copied byte-for-byte (never symlinked)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.i18n :as i18n]
            [clogem.pages :as pages]
            [clogem.search :as search]
            [clogem.util :as u])
  (:import [java.io File]
           [java.nio.file Path]))

;; ---------------------------------------------------------------------------
;; Constants & low-level path predicates

(def static-mount-subdir
  "Directory under `<out>` holding exported bundles for `:mode :hash` entries."
  "_static")

(def ^:private id-re
  #"^[A-Za-z0-9][A-Za-z0-9_-]*$")

(def ^:private windows-reserved-seg-re
  #"(?i)^(conin\$|conout\$|con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?$")

(def ^:private valid-positions
  #{:navbar :blogger :both :none})

(def ^:private reserved-first-segments
  "Framework-owned top-level names in `<out>`, lower-cased."
  #{"clogem" "_static" "pagefind" "assets"
    "404.html" "sitemap.xml" "robots.txt" "feed.xml"
    ".nojekyll" ".clogem-output"})

(defn- unix-rel
  [p]
  (str/replace (str p) "\\" "/"))

(defn- normal-abs
  [p]
  (fs/normalize (fs/absolutize p)))

(defn- same-or-under-ci?
  "Case-folded containment check on normalized absolute path strings."
  [parent child]
  (let [p (u/lower (str parent))
        c (u/lower (str child))]
    (or (= p c)
        (str/starts-with? c (str p (u/lower File/separator))))))

(defn- overlaps-ci?
  "True when `a` and `b` are the same path or either sits inside the other."
  [a b]
  (or (same-or-under-ci? a b)
      (same-or-under-ci? b a)))

(defn- strictly-within-real?
  "True when real path `target` sits strictly below `site-real` and has no
  `.git` path component."
  [^Path site-real ^Path target]
  (and (.startsWith target site-real)
       (not= target site-real)
       (let [rel (.relativize site-real target)]
         (not-any? #(= ".git" (u/lower (str %)))
                   (iterator-seq (.iterator rel))))))

(defn- localized-value?
  "True when `v` is a string or a map of keyword -> string."
  [v]
  (or (string? v)
      (and (map? v)
           (every? (fn [[k s]] (and (keyword? k) (string? s))) v))))

(defn- valid-tooltip?
  "True when `v` is a legal `:tooltip` setting on a `:static-pages` entry:
  `nil`, `false`, `true`, `:prefix`, a non-blank string, or a localized map."
  [v]
  (or (nil? v)
      (boolean? v)
      (= :prefix v)
      (and (string? v) (not (str/blank? v)))
      (and (map? v)
           (seq v)
           (every? (fn [[k s]] (and (keyword? k) (string? s))) v))))

(defn- prefix-tooltip
  "Clean public route prefix string for `pfx` under `cfg` (e.g. `\"#/\"`,
  `\"#/cv/\"`, or `\"/academic~/\"` / `\"/blog/academic~/\"`)."
  [cfg {:keys [mode prefix]}]
  (case mode
    :hash    prefix
    :subpath (str (config/base-path cfg) prefix)))

;; ---------------------------------------------------------------------------
;; Prefix normalization & reserved-segment discovery

(defn- parse-hash-prefix
  "Validate and normalize a `#/...` hash prefix.
  Returns `{:ok {:mode :hash :prefix \"#/...\"}}` or `{:error \"...\"}`."
  [raw]
  (cond
    (not (str/starts-with? raw "#/"))
    {:error (str "hash prefix " (pr-str raw) " must start with \"#/\" (e.g. \"#/\" or \"#/cv/\") "
                 "so it does not collide with Markdown heading anchors.")}

    (re-find #"[\s?#\\\x00-\x1F\x7F]" (subs raw 2))
    {:error (str "hash prefix " (pr-str raw) " must not contain whitespace, `?`, extra `#`, backslashes, or control characters.")}

    :else
    (let [tail (subs raw 2)]
      (if (str/blank? tail)
        {:ok {:mode :hash :prefix "#/"}}
        (let [trimmed (str/replace tail #"/$" "")
              segs    (str/split trimmed #"/" -1)]
          (cond
            (some str/blank? segs)
            {:error (str "hash prefix " (pr-str raw) " must not contain empty path segments (`//`).")}

            (some #{"." ".."} segs)
            {:error (str "hash prefix " (pr-str raw) " must not contain `.` or `..` segments.")}

            :else
            {:ok {:mode :hash :prefix (str "#/" (str/join "/" segs) "/")}}))))))

(defn- parse-subpath-prefix
  "Validate and normalize a subpath prefix (e.g. `\"cv~/\"`, `\"/cv~/\"`, `\"resume\"`).
  Returns `{:ok {:mode :subpath :prefix \"cv~/\" :segments [...] :first-seg \"cv~\"}}`
  or `{:error \"...\"}`."
  [raw]
  (cond
    (re-find #"[\s?#\\<>:\"|?*\x00-\x1F\x7F]" raw)
    {:error (str "subpath prefix " (pr-str raw)
                 " contains illegal URL or Windows path characters (`\\`, `?`, `#`, whitespace, or `<>:\"|?*`).")}

    :else
    (let [stripped (-> raw (str/replace #"^/" "") (str/replace #"/$" ""))]
      (if (str/blank? stripped)
        {:error (str "subpath prefix " (pr-str raw) " cannot be empty or the site root \"/\".")}
        (let [segs (str/split stripped #"/" -1)]
          (cond
            (some str/blank? segs)
            {:error (str "subpath prefix " (pr-str raw) " must not contain empty path segments (`//`).")}

            (some #{"." ".."} segs)
            {:error (str "subpath prefix " (pr-str raw) " must not contain `.` or `..` traversal segments.")}

            (some #(= ".git" (u/lower %)) segs)
            {:error (str "subpath prefix " (pr-str raw) " must not use `.git`.")}

            (some #(or (str/ends-with? % ".")
                       (re-matches windows-reserved-seg-re %))
                  segs)
            {:error (str "subpath prefix " (pr-str raw) " uses a Windows-reserved device or trailing-dot directory name.")}

            :else
            {:ok {:mode      :subpath
                  :prefix    (str (str/join "/" segs) "/")
                  :segments  segs
                  :first-seg (u/lower (first segs))}}))))))

(defn- parse-prefix
  [raw]
  (cond
    (not (and (string? raw) (not (str/blank? raw))))
    {:error (str ":prefix is " (pr-str raw) ", but it must be a non-blank string such as \"#/\" or \"cv/\".")}

    (not= raw (str/trim raw))
    {:error (str ":prefix " (pr-str raw) " must not have leading or trailing whitespace.")}

    (str/starts-with? raw "#")
    (parse-hash-prefix raw)

    :else
    (parse-subpath-prefix raw)))

(defn- first-url-segment
  "First lower-cased segment of a clean URL path `/foo/bar/` -> `\"foo\"`, or nil."
  [u]
  (some-> (str u)
          u/clean-url
          (str/replace #"^/+|/+$" "")
          (str/split #"/" 2)
          first
          u/blank->nil
          u/lower))

(defn- enabled-index-first-segments
  "Map of `{first-seg-lc -> kind}` for all enabled index pages (`categories`,
  `tags`, `archives`, or custom `@pages/*` front-matter `permalink:`)."
  [cfg model]
  (let [sfs (or (:site-files model)
                (try (diag/quietly (pages/site-files cfg))
                     (catch Throwable _ nil)))]
    (into {}
          (for [{:keys [kind default-path] :as k} (pages/enabled-kinds cfg)
                :let [fm-pl (u/blank->nil
                             (str (get-in sfs [[(pages/file-rel k) (config/default-lang cfg)]
                                               :front-matter :permalink])))
                      root  (u/clean-url (if (and fm-pl (not (u/unsafe-permalink? fm-pl)))
                                           fm-pl
                                           default-path))
                      seg   (first-url-segment root)]
                :when seg]
            [seg kind]))))

(defn- check-subpath-collisions
  "Return an error message string if subpath entry collides with framework
  reserved dirs/files, active languages, enabled index paths, or article
  permalinks; nil when clean."
  [cfg model {:keys [prefix first-seg]}]
  (let [assets-seg    (first-url-segment (or (get-in cfg [:content :assets-dir]) "assets"))
        permalink-seg (first-url-segment (or (get-in cfg [:content :permalink-prefix]) "/pages/"))
        lang-segs     (into #{} (map (comp u/lower name)) (config/lang-keys cfg))
        idx-segs      (enabled-index-first-segments cfg model)
        sub-clean     (u/lower (u/clean-url prefix))]
    (cond
      (or (contains? reserved-first-segments first-seg)
          (search/work-dir-name? first-seg))
      (str ":prefix " (pr-str prefix) " collides with framework reserved path `" first-seg "`.")

      (and assets-seg (= first-seg assets-seg))
      (str ":prefix " (pr-str prefix) " collides with the site's assets directory `" assets-seg "/`.")

      (and permalink-seg (= first-seg permalink-seg))
      (str ":prefix " (pr-str prefix) " collides with `:content :permalink-prefix` (`/" permalink-seg "/`).")

      (contains? lang-segs first-seg)
      (str ":prefix " (pr-str prefix) " collides with active language URL prefix `/" first-seg "/`.")

      (contains? idx-segs first-seg)
      (str ":prefix " (pr-str prefix) " collides with enabled " (name (get idx-segs first-seg))
           " index path `/" first-seg "/`.")

      (some? (:articles model))
      (some (fn [[pl _group]]
              (let [pl-lc (u/lower (u/clean-url pl))]
                (when (and (not= "/" pl-lc)
                           (or (str/starts-with? pl-lc sub-clean)
                               (str/starts-with? sub-clean pl-lc)))
                  (str ":prefix " (pr-str prefix) " collides with article permalink `" pl "`."))))
            (:articles model))

      :else nil)))

;; ---------------------------------------------------------------------------
;; Source path safety (:dir / :file)

(defn- lexical-rel-path?
  "True when `s` is a clean relative path inside `site-dir` with no drive/colon,
  leading slash, backslash, NUL, empty segment, `.` / `..`, or `.git`."
  [s]
  (and (string? s)
       (not (str/blank? s))
       (not (str/starts-with? s "/"))
       (not (re-find #"[\\:\x00]" s))
       (let [segs (str/split s #"/" -1)]
         (every? #(and (not (str/blank? %))
                       (not (#{"." ".."} %))
                       (not= ".git" (u/lower %)))
                 segs))))

(defn- numbered-dir-segment?
  [seg]
  (when-let [i (and (string? seg) (str/index-of seg "."))]
    (some? (re-find #"^\s*[+-]?\d+" (subs seg 0 i)))))

(defn- flat-content-conflict
  "When `content-dir` equals `site-dir` (flattened layout), return a reason
  string if `cand` (inside `root-dir`) overlaps a numbered content folder,
  `_posts/`, `@pages/`, `index*.md`, `site.edn`, `langs.edn`, or `permalinks.edn`."
  [cfg root-dir cand real?]
  (when (and (same-or-under-ci? root-dir cand)
             (not= (u/lower (str root-dir)) (u/lower (str cand))))
    (let [rel-segs  (mapv str (fs/components (fs/relativize root-dir cand)))
          first-seg (first rel-segs)
          first-lc  (some-> first-seg u/lower)
          resolve-f (fn [f]
                      (if real?
                        (when (fs/exists? f)
                          (try (fs/real-path f) (catch Exception _ nil)))
                        (normal-abs f)))
          cfg-f     (resolve-f (or (:clogem/config-file cfg) (fs/path root-dir "site.edn")))
          langs-f   (resolve-f (config/langs-file cfg))
          perm-f    (resolve-f (config/permalinks-file cfg))]
      (cond
        (numbered-dir-segment? first-seg)
        (str "numbered content directory `" first-seg "/`")

        (= "_posts" first-lc)
        "`_posts/`"

        (= "@pages" first-lc)
        "`@pages/`"

        (and (= 1 (count rel-segs))
             first-lc
             (re-matches #"index(?:\.[^.]+)?\.md" first-lc))
        (str "homepage file `" first-seg "`")

        (or (and (= 1 (count rel-segs)) (= "site.edn" first-lc))
            (and cfg-f (overlaps-ci? cand cfg-f)))
        "`site.edn`"

        (or (and (= 1 (count rel-segs)) (= "langs.edn" first-lc))
            (and langs-f (overlaps-ci? cand langs-f)))
        "`langs.edn`"

        (or (and (= 1 (count rel-segs)) (= "permalinks.edn" first-lc))
            (and perm-f (overlaps-ci? cand perm-f)))
        "`permalinks.edn`"

        :else nil))))

(defn- validate-source
  "Validate `:dir` / `:file` on entry `item` against `cfg`.
  Returns `{:ok {:source-kind :dir|:file :source-rel s :source-path Path :real-path Path}}`
  or `{:error msg}`."
  [cfg item]
  (let [has-dir?  (contains? item :dir)
        has-file? (contains? item :file)
        dir-v     (:dir item)
        file-v    (:file item)]
    (cond
      (and (some? dir-v) (some? file-v))
      {:error "specify exactly one of `:dir` or `:file`, not both."}

      (and (nil? dir-v) (nil? file-v))
      {:error (if (or has-dir? has-file?)
                "`:dir` / `:file` cannot be nil; specify a relative path inside the site directory."
                "missing source: specify either `:dir` (directory with `index.html`) or `:file` (single HTML file).")}

      :else
      (let [kind     (if (some? dir-v) :dir :file)
            raw-rel  (if (= :dir kind) dir-v file-v)]
        (if-not (lexical-rel-path? raw-rel)
          {:error (str (pr-str kind) " " (pr-str raw-rel)
                       " must be a safe relative path inside the site directory (no `..`, leading `/`, `\\`, `:`, or `.git`).")}
          (let [site-dir    (normal-abs (config/site-dir cfg))
                cand        (normal-abs (fs/path site-dir raw-rel))
                content-d   (normal-abs (config/content-dir cfg))
                flat?       (= (u/lower (str content-d)) (u/lower (str site-dir)))
                flat-why    (when flat? (flat-content-conflict cfg site-dir cand false))
                overrides-d (normal-abs (fs/path site-dir "overrides"))
                git-d       (normal-abs (fs/path site-dir ".git"))
                out-d       (normal-abs (config/out-dir cfg))]
            (cond
              (not (same-or-under-ci? site-dir cand))
              {:error (str (pr-str kind) " " (pr-str raw-rel) " resolves outside the site directory.")}

              (= (u/lower (str site-dir)) (u/lower (str cand)))
              {:error (str (pr-str kind) " " (pr-str raw-rel) " cannot be the site directory itself.")}

              (and (not flat?) (overlaps-ci? cand content-d))
              {:error (str (pr-str kind) " " (pr-str raw-rel) " overlaps the content directory.")}

              flat-why
              {:error (str (pr-str kind) " " (pr-str raw-rel) " overlaps " flat-why ".")}

              (overlaps-ci? cand overrides-d)
              {:error (str (pr-str kind) " " (pr-str raw-rel) " overlaps the `overrides/` directory.")}

              (overlaps-ci? cand git-d)
              {:error (str (pr-str kind) " " (pr-str raw-rel) " overlaps `.git/`.")}

              (overlaps-ci? cand out-d)
              {:error (str (pr-str kind) " " (pr-str raw-rel) " overlaps the build output directory `" (config/site-rel cfg out-d) "`.")}

              (not (fs/exists? cand))
              {:error (str (pr-str kind) " " (pr-str raw-rel) " does not exist.")}

              :else
              (let [site-real (try (fs/real-path site-dir) (catch Exception _ nil))
                    cand-real (try (fs/real-path cand) (catch Exception _ nil))
                    forb-dirs (if flat?
                                [overrides-d git-d out-d]
                                [content-d overrides-d git-d out-d])
                    real-why  (when (and flat? site-real cand-real)
                                (flat-content-conflict cfg site-real cand-real true))]
                (cond
                  (or (nil? site-real) (nil? cand-real)
                      (not (strictly-within-real? site-real cand-real)))
                  {:error (str (pr-str kind) " " (pr-str raw-rel)
                               " resolves outside the site directory or into `.git` via a symbolic link.")}

                  (some (fn [forb]
                          (when (fs/exists? forb)
                            (when-let [forb-real (try (fs/real-path forb) (catch Exception _ nil))]
                              (overlaps-ci? cand-real forb-real))))
                        forb-dirs)
                  {:error (str (pr-str kind) " " (pr-str raw-rel)
                               " resolves into a reserved site directory (`content/`, `overrides/`, `.git/`, or `:build :out`).")}

                  real-why
                  {:error (str (pr-str kind) " " (pr-str raw-rel)
                               " resolves into " real-why ".")}

                  (= :dir kind)
                  (if-not (fs/directory? cand-real)
                    {:error (str ":dir " (pr-str raw-rel) " exists, but is not a directory.")}
                    (let [idx      (fs/path cand "index.html")
                          idx-real (when (fs/exists? idx)
                                     (try (fs/real-path idx) (catch Exception _ nil)))]
                      (cond
                        (not (fs/exists? idx))
                        {:error (str ":dir " (pr-str raw-rel) " does not contain an `index.html` file.")}

                        (or (nil? idx-real)
                            (not (fs/regular-file? idx-real))
                            (not (strictly-within-real? site-real idx-real)))
                        {:error (str ":dir " (pr-str raw-rel) "/index.html is not a valid regular file inside the site directory.")}

                        :else
                        {:ok {:source-kind :dir
                              :source-rel  raw-rel
                              :source-path cand
                              :real-path   cand-real}})))

                  :else
                  (if-not (fs/regular-file? cand-real)
                    {:error (str ":file " (pr-str raw-rel) " exists, but is not a regular file.")}
                    {:ok {:source-kind :file
                          :source-rel  raw-rel
                          :source-path cand
                          :real-path   cand-real}}))))))))))

;; ---------------------------------------------------------------------------
;; Entry normalization & validation

(defn- derive-id
  [prefix idx used-ids]
  (let [stem (-> (str prefix)
                 (str/replace #"^#+" "")
                 (str/replace #"[^A-Za-z0-9_-]+" "-")
                 (str/replace #"^-+|-+$" ""))
        base (if (and (not (str/blank? stem)) (re-matches id-re stem))
               stem
               (str "page-" (inc idx)))]
    (if-not (contains? used-ids (u/lower base))
      base
      (loop [n (inc idx)]
        (let [cand (str base "-" n)]
          (if-not (contains? used-ids (u/lower cand))
            cand
            (recur (inc n))))))))

(defn- analyze-entries
  "Core validator returning `{:entries [...] :errors [msg ...]}`."
  [cfg model]
  (let [raw (:static-pages cfg)]
    (cond
      (nil? raw)
      {:entries [] :errors []}

      (not (vector? raw))
      {:entries []
       :errors  [(str ":static-pages is " (pr-str raw) ", but it must be a vector of maps.")]}

      :else
      (reduce-kv
       (fn [{:keys [entries errors used-ids hash-prefixes subpaths]} idx item]
         (let [where (str ":static-pages[" idx "]")]
           (if-not (map? item)
             {:entries       entries
              :errors        (conj errors (str where " is " (pr-str item) ", but each entry must be a map."))
              :used-ids      used-ids
              :hash-prefixes hash-prefixes
              :subpaths      subpaths}
             (let [errs       (volatile! [])
                   add-err!   #(vswap! errs conj (str where ": " %))
                   ;; 1. :id
                   raw-id     (:id item)
                   explicit?  (contains? item :id)
                   _          (when (and explicit?
                                         (not (and (string? raw-id) (re-matches id-re raw-id))))
                                (add-err! (str ":id is " (pr-str raw-id)
                                               ", but it must be an alphanumeric slug matching `[A-Za-z0-9][A-Za-z0-9_-]*`.")))
                   ;; 2. :prefix
                   pfx-res    (parse-prefix (:prefix item))
                   _          (when-let [e (:error pfx-res)] (add-err! e))
                   pfx        (:ok pfx-res)
                   ;; 3. Source (:dir / :file)
                   src-res    (validate-source cfg item)
                   _          (when-let [e (:error src-res)] (add-err! e))
                   src        (:ok src-res)
                   ;; 4. Optional fields
                   rw         (if (contains? item :rewrite-paths) (:rewrite-paths item) true)
                   _          (when-not (boolean? rw)
                                (add-err! (str ":rewrite-paths is " (pr-str rw) ", but it must be true or false.")))
                   lbl        (:label item)
                   _          (when (and (some? lbl) (not (localized-value? lbl)))
                                (add-err! (str ":label is " (pr-str lbl)
                                               ", but it must be a string or a language map (e.g. {:en \"CV\" :zh-Hans \"简历\"}).")))
                   aria       (:aria-label item)
                   _          (when (and (some? aria) (not (localized-value? aria)))
                                (add-err! (str ":aria-label is " (pr-str aria)
                                               ", but it must be a string or a language map.")))
                   tt         (:tooltip item)
                   _          (when-not (valid-tooltip? tt)
                                (add-err! (str ":tooltip is " (pr-str tt)
                                               ", but it must be nil, true, false, :prefix, a non-blank string, or a language map.")))
                   pos        (if (some? (:position item))
                                (:position item)
                                (if (some? lbl) :navbar :none))
                   _          (when-not (contains? valid-positions pos)
                                (add-err! (str ":position is " (pr-str pos)
                                               ", but it must be one of :navbar, :blogger, :both, :none.")))
                   new-tab    (if (contains? item :new-tab) (:new-tab item) false)
                   _          (when-not (boolean? new-tab)
                                (add-err! (str ":new-tab is " (pr-str new-tab) ", but it must be true or false.")))
                   ;; 5. Uniqueness & route collisions
                   entry-id   (if (and explicit? (string? raw-id) (re-matches id-re raw-id))
                                raw-id
                                (derive-id (or (:prefix pfx) "") idx used-ids))
                   id-lc      (u/lower entry-id)
                   _          (when (and explicit? (contains? used-ids id-lc))
                                (add-err! (str "duplicate :id " (pr-str entry-id) ".")))
                   _          (when pfx
                                (case (:mode pfx)
                                  :hash
                                  (when (contains? hash-prefixes (:prefix pfx))
                                    (add-err! (str "duplicate hash :prefix " (pr-str (:prefix pfx)) ".")))

                                  :subpath
                                  (do
                                    (when-let [ce (check-subpath-collisions cfg model pfx)]
                                      (add-err! ce))
                                    (let [u-lc (u/lower (u/clean-url (:prefix pfx)))]
                                      (when-let [hit (some (fn [prev]
                                                             (when (or (str/starts-with? u-lc prev)
                                                                       (str/starts-with? prev u-lc))
                                                               prev))
                                                           subpaths)]
                                        (add-err! (str "subpath :prefix " (pr-str (:prefix pfx))
                                                       " overlaps earlier :static-pages subpath `" hit "`.")))))))
                   item-errs  @errs]
               (if (seq item-errs)
                 {:entries       entries
                  :errors        (into errors item-errs)
                  :used-ids      (cond-> used-ids (and explicit? (string? raw-id)) (conj id-lc))
                  :hash-prefixes hash-prefixes
                  :subpaths      subpaths}
                 (let [norm-tt    (cond
                                    (or (nil? tt) (false? tt)) nil
                                    (or (true? tt) (= :prefix tt)) (prefix-tooltip cfg pfx)
                                    (string? tt) (str/trim tt)
                                    :else tt)
                       norm-entry (merge (cond-> {:id            entry-id
                                                  :index         idx
                                                  :rewrite-paths rw
                                                  :label         lbl
                                                  :aria-label    aria
                                                  :position      pos
                                                  :new-tab       new-tab}
                                           (some? norm-tt) (assoc :tooltip norm-tt))
                                         pfx
                                         src)]
                   {:entries       (conj entries norm-entry)
                    :errors        errors
                    :used-ids      (conj used-ids id-lc)
                    :hash-prefixes (cond-> hash-prefixes (= :hash (:mode pfx)) (conj (:prefix pfx)))
                    :subpaths      (cond-> subpaths (= :subpath (:mode pfx))
                                           (conj (u/lower (u/clean-url (:prefix pfx)))))}))))))
       {:entries [] :errors [] :used-ids #{} :hash-prefixes #{} :subpaths #{}}
       raw))))

(defn check!
  "Validate `:static-pages` against `cfg` and `model`, emitting `diag/error!`
  for every violation. Called from `clogem.cli/analyse` so `bb doctor`,
  `bb build`, `bb dev`, and `bb release` enforce identical rules."
  [cfg & [model]]
  (let [cfg-file (:clogem/config-file cfg)
        {:keys [entries errors]} (analyze-entries cfg model)]
    (doseq [msg errors]
      (diag/error! cfg-file msg))
    entries))

(defn entries
  "Return the vector of valid normalized `:static-pages` entries for `cfg`
  without emitting diagnostics."
  [cfg]
  (:entries (analyze-entries cfg nil)))

(defn any-entries?
  "Does `cfg` have at least one valid `:static-pages` entry?"
  [cfg]
  (boolean (seq (entries cfg))))

(defn hash-entries
  "Vector of valid `:mode :hash` entries in `cfg`."
  [cfg]
  (filterv #(= :hash (:mode %)) (entries cfg)))

(defn hash-entries?
  "Does `cfg` have at least one `:mode :hash` entry (so `js/static-pages.js` ships)?"
  [cfg]
  (boolean (seq (hash-entries cfg))))

(defn navbar-entries
  "Entries configured to show a jump link in the top-right navbar."
  [cfg]
  (filterv #(contains? #{:navbar :both} (:position %)) (entries cfg)))

(defn blogger-entries
  "Entries configured to show a jump link in the Blogger card."
  [cfg]
  (filterv #(contains? #{:blogger :both} (:position %)) (entries cfg)))

;; ---------------------------------------------------------------------------
;; URLs, labels, and watcher targets

(defn- encoded-base
  "The site's base path, percent-encoded (keeping `/` and `~`), ending in `/`."
  [cfg]
  (u/url-encode-path (config/base-path cfg)))

(defn mount-base
  "The base-inclusive URL directory where `entry`'s static files are served:
    - subpath `\"cv~/\"` -> `\"<base>cv~/\"` (e.g. `\"/cv~/\"`)
    - hash `\"#/\"`      -> `\"<base>_static/<id>/\"` (e.g. `\"/_static/cv/\"`)"
  [cfg {:keys [mode prefix id]}]
  (let [b (encoded-base cfg)]
    (case mode
      :subpath (str b (u/url-encode-path prefix))
      :hash    (str b static-mount-subdir "/" id "/"))))

(defn public-href
  "The base-inclusive public href a jump button links to for `entry`:
    - subpath `\"cv~/\"` -> `\"<base>cv~/\"` (preserving `~` unencoded!)
    - hash `\"#/\"`      -> `\"<base>#/\"`"
  [cfg {:keys [mode prefix]}]
  (let [b (encoded-base cfg)]
    (case mode
      :subpath (str b (u/url-encode-path prefix))
      :hash    (str b prefix))))

(defn entry-label
  "Resolve `entry`'s `:label` in `ctx` (`{:cfg :lang}`), or nil when absent/blank."
  [ctx {:keys [label]}]
  (when (some? label)
    (u/blank->nil (str/trim (str (i18n/resolve-str ctx label))))))

(defn entry-aria-label
  "Resolve `entry`'s `:aria-label` in `ctx`, or nil when absent/blank."
  [ctx {:keys [aria-label]}]
  (when (some? aria-label)
    (u/blank->nil (str/trim (str (i18n/resolve-str ctx aria-label))))))

(defn entry-tooltip
  "Resolve `entry`'s `:tooltip` in `ctx` (`{:cfg :lang}`), or nil when
  disabled (`nil` / `false`) or blank."
  [{:keys [cfg] :as ctx} {:keys [tooltip] :as entry}]
  (cond
    (or (nil? tooltip) (false? tooltip))
    nil

    (or (true? tooltip) (= :prefix tooltip))
    (prefix-tooltip cfg entry)

    :else
    (u/blank->nil (str/trim (str (i18n/resolve-str ctx tooltip))))))

(defn hash-mount-descriptors
  "Data descriptors for `js/static-pages.js` (`data-mounts` JSON array) in `ctx`."
  [{:keys [cfg] :as ctx}]
  (let [home (encoded-base cfg)]
    (mapv (fn [e]
            {"id"     (:id e)
             "prefix" (:prefix e)
             "src"    (mount-base cfg e)
             "label"  (or (entry-label ctx e) (:id e))
             "home"   home})
          (hash-entries cfg))))

(defn watch-targets
  "Filesystem paths `bb dev` should watch for live rebuilds when `:static-pages`
  is configured. Includes lexically safe `:dir`/`:file` paths inside `site-dir`
  even before `entries` checks `index.html`, so creating/fixing files triggers
  a rebuild. Returns `{:dirs [Path ...] :files [Path ...]}`."
  [cfg]
  (let [raw (:static-pages cfg)]
    (if-not (vector? raw)
      {:dirs [] :files []}
      (let [site-dir    (normal-abs (config/site-dir cfg))
            content-d   (normal-abs (config/content-dir cfg))
            flat?       (= (u/lower (str content-d)) (u/lower (str site-dir)))
            overrides-d (normal-abs (fs/path site-dir "overrides"))
            git-d       (normal-abs (fs/path site-dir ".git"))
            out-d       (normal-abs (config/out-dir cfg))
            forb-dirs   (if flat?
                          [overrides-d git-d out-d]
                          [content-d overrides-d git-d out-d])
            safe-cand   (fn [rel]
                          (when (lexical-rel-path? rel)
                            (let [c (normal-abs (fs/path site-dir rel))]
                              (when (and (same-or-under-ci? site-dir c)
                                         (not= (u/lower (str site-dir)) (u/lower (str c)))
                                         (not-any? #(overlaps-ci? c %) forb-dirs)
                                         (not (and flat? (flat-content-conflict cfg site-dir c false))))
                                c))))]
        (reduce (fn [acc item]
                  (if-not (map? item)
                    acc
                    (cond
                      (and (some? (:dir item)) (nil? (:file item)))
                      (if-let [p (safe-cand (:dir item))]
                        (update acc :dirs conj p)
                        acc)

                      (and (some? (:file item)) (nil? (:dir item)))
                      (if-let [p (safe-cand (:file item))]
                        (update acc :files conj p)
                        acc)

                      :else acc)))
                {:dirs [] :files []}
                raw)))))

;; ---------------------------------------------------------------------------
;; Bundle file discovery & Smart Asset Path Rewriting

(defn- collect-bundle-files
  "Walk a validated entry's source and return
  `{:files [[source-path out-rel-str] ...] :top-entries #{\"assets\" ...}}`.
  Skips `.git`, OS/editor junk (`u/junk-file?`), and symlinks escaping `site-dir`."
  [cfg {:keys [source-kind source-path real-path]}]
  (case source-kind
    :file
    {:files       [[real-path "index.html"]]
     :top-entries #{"index.html"}}

    :dir
    (let [site-real (fs/real-path (config/site-dir cfg))
          files     (reduce
                     (fn [acc p]
                       (let [rel     (fs/relativize real-path p)
                             rel-str (unix-rel rel)
                             segs    (str/split rel-str #"/")]
                         (cond
                           (or (some #(= ".git" (u/lower %)) segs)
                               (u/junk-file? rel-str))
                           acc

                           (not (fs/sym-link? p))
                           (if (fs/regular-file? p {:nofollow-links true})
                             (conj acc [(fs/path source-path rel) rel-str])
                             acc)

                           :else
                           (let [target (try (fs/real-path p) (catch Exception _ nil))]
                             (if (and target
                                      (fs/regular-file? target)
                                      (strictly-within-real? site-real target))
                               (conj acc [target rel-str])
                               acc)))))
                     []
                     (sort (map str (fs/glob real-path "**" {:hidden true}))))
          tops      (into #{}
                          (map (fn [[_ rel-str]] (first (str/split rel-str #"/" 2))))
                          files)]
      {:files       files
       :top-entries tops})))

(def ^:private canonical-origin-patterns
  "Patterns to detect a static generator's baked-in root origin (e.g. Jekyll's
  `url: https://user.github.io` producing `<link rel=\"canonical\" href=\"https://user.github.io//\">`)
  from the bundle's root `index.html`."
  [#"(?is)<link\b[^>]*\brel=(['\"])canonical\1[^>]*\bhref=(['\"])(https?://[^/'\"?#\s]+)//?\2"
   #"(?is)<link\b[^>]*\bhref=(['\"])(https?://[^/'\"?#\s]+)//?\1[^>]*\brel=(['\"])canonical\3"
   #"(?is)<meta\b[^>]*\bproperty=(['\"])og:url\1[^>]*\bcontent=(['\"])(https?://[^/'\"?#\s]+)//?\2"])

(defn- detect-baked-origin
  "Inspect root `index.html` text for a self-canonical origin pointing to `/`
  (different from `cfg`'s own `:site :url`), returning e.g.
  `\"https://nisimon48.github.io\"` or nil."
  [cfg index-html-text]
  (when (string? index-html-text)
    (let [site-origin (some-> (config/site-url-root cfg) u/lower (str/replace #"/+$" ""))
          found       (or (some-> (re-find (nth canonical-origin-patterns 0) index-html-text) (nth 3))
                          (some-> (re-find (nth canonical-origin-patterns 1) index-html-text) (nth 2))
                          (some-> (re-find (nth canonical-origin-patterns 2) index-html-text) (nth 3)))]
      (when (and found (not= (u/lower found) site-origin))
        found))))

(defn- rewrite-single-url
  "Rewrite `url` to `mbase` (`mount-base`) when `url` is a root-relative path
  `/...` (not `//...`) — or starts with `baked-origin` — and its first path
  segment either is empty (`\"/\"`, `\"/#section\"`, `\"/?q\"`) or matches an
  actual top-level file/directory in `top-entries`. Idempotent if `url` already
  begins with `mbase`."
  [url mbase top-entries baked-origin]
  (let [u (str url)]
    (cond
      ;; Already mounted under mbase or protocol-relative //cdn...
      (or (str/blank? u)
          (str/starts-with? u mbase)
          (str/starts-with? u "//"))
      u

      ;; Root-relative /...
      (str/starts-with? u "/")
      (let [after (subs u 1)
            seg   (first (str/split after #"[/?#]" 2))]
        (if (or (str/blank? seg) (contains? top-entries seg))
          (str mbase after)
          u))

      ;; Baked-in origin from static site generator (e.g. https://user.github.io//assets/...)
      (and baked-origin
           (or (= (u/lower u) (u/lower baked-origin))
               (str/starts-with? (u/lower u) (str (u/lower baked-origin) "/"))))
      (let [rest-u (subs u (count baked-origin))
            after  (str/replace rest-u #"^/+" "")
            seg    (first (str/split after #"[/?#]" 2))]
        (if (or (str/blank? seg) (contains? top-entries seg))
          (str mbase after)
          u))

      :else u)))

(def ^:private css-url-re
  #"(?i)url\(\s*(['\"]?)([^'\")\s]+)\1\s*\)")

(def ^:private css-import-re
  #"(?i)(@import\s+)(['\"])([^'\"]+)\2")

(defn rewrite-css-text
  "Rewrite root-relative `url(/...)` and `@import \"/...\"` inside CSS text
  when the referenced first path segment exists in `top-entries`."
  [css mbase top-entries & [baked-origin]]
  (-> (str css)
      (str/replace css-url-re
                   (fn [[whole q u]]
                     (let [u' (rewrite-single-url u mbase top-entries baked-origin)]
                       (if (= u u') whole (str "url(" q u' q ")")))))
      (str/replace css-import-re
                   (fn [[whole pre q u]]
                     (let [u' (rewrite-single-url u mbase top-entries baked-origin)]
                       (if (= u u') whole (str pre q u' q)))))))

(def ^:private base-tag-re
  #"(?i)(<base\b[^>]*?\bhref=)(['\"])([^'\"]*)\2")

(def ^:private html-attr-re
  #"(?i)(\b(?:href|src|poster|action|data-src)\s*=\s*)(['\"])([^'\"]*)\2")

(def ^:private html-srcset-re
  #"(?i)(\bsrcset\s*=\s*)(['\"])([^'\"]+)\2")

(defn- rewrite-srcset-value
  [srcset mbase top-entries baked-origin]
  (->> (str/split srcset #",")
       (map (fn [part]
              (let [trimmed (str/trim part)]
                (if (str/blank? trimmed)
                  part
                  (let [[u desc] (str/split trimmed #"\s+" 2)
                        u'       (rewrite-single-url u mbase top-entries baked-origin)]
                    (if (= u u')
                      part
                      (str u' (when desc (str " " desc)))))))))
       (str/join ", ")))

(defn rewrite-html-text
  "Rewrite `<base href=\"/\">`, HTML resource/navigation attributes (`href`,
  `src`, `poster`, `action`, `data-src`), `srcset`, and inline CSS `url(...)`
  inside HTML text."
  [html mbase top-entries & [baked-origin]]
  (-> (str html)
      (str/replace base-tag-re
                   (fn [[whole pre q u]]
                     (let [trimmed (str/trim u)]
                       (if (or (= "/" trimmed)
                               (and baked-origin
                                    (or (= (u/lower trimmed) (u/lower baked-origin))
                                        (= (u/lower trimmed) (str (u/lower baked-origin) "/")))))
                         (str pre q mbase q)
                         whole))))
      (str/replace html-attr-re
                   (fn [[whole pre q u]]
                     (let [u' (rewrite-single-url u mbase top-entries baked-origin)]
                       (if (= u u') whole (str pre q u' q)))))
      (str/replace html-srcset-re
                   (fn [[whole pre q v]]
                     (let [v' (rewrite-srcset-value v mbase top-entries baked-origin)]
                       (if (= v v') whole (str pre q v' q)))))
      (rewrite-css-text mbase top-entries baked-origin)))

(defn- file-ext-lc
  [rel-str]
  (when-let [i (str/last-index-of rel-str ".")]
    (u/lower (subs rel-str (inc i)))))

(defn- entry-dest-dir
  "Destination directory under `out` for `entry`."
  [out {:keys [mode prefix id]}]
  (case mode
    :subpath (fs/path out (str/replace prefix #"/+$" ""))
    :hash    (fs/path out static-mount-subdir id)))

(defn- static-page-what
  [cfg entry src-path]
  (let [src (config/site-rel cfg src-path)]
    {:label  (str "the static page file " src " (:static-pages " (pr-str (:id entry)) ")")
     :source src
     :noun   "a static page file"}))

(defn planned-outputs
  "List `{:file :what :static-page? true}` for every file `:static-pages` would
  write into `(config/out-dir cfg)` without reading file contents."
  [cfg]
  (let [out (config/out-dir cfg)]
    (vec
     (for [entry (entries cfg)
           :let  [dest-root (entry-dest-dir out entry)
                  {:keys [files]} (collect-bundle-files cfg entry)]
           [src rel-str] files]
       {:file         (fs/path dest-root rel-str)
        :what         (static-page-what cfg entry src)
        :static-page? true}))))

(defn outputs
  "Read and (when `:rewrite-paths` is true) path-rewrite every file across all
  configured `:static-pages` entries into memory, returning
  `[{:file Path :bytes ^bytes :what map :static-page? true} ...]`."
  [cfg]
  (let [out (config/out-dir cfg)]
    (vec
     (mapcat
      (fn [{:keys [rewrite-paths] :as entry}]
        (let [dest-root (entry-dest-dir out entry)
              mbase     (mount-base cfg entry)
              {:keys [files top-entries]} (collect-bundle-files cfg entry)
              baked-origin
              (when rewrite-paths
                (when-let [[idx-src _] (some #(when (= "index.html" (second %)) %) files)]
                  (try (detect-baked-origin cfg (String. ^bytes (fs/read-all-bytes idx-src) "UTF-8"))
                       (catch Exception _ nil))))]
          (for [[src rel-str] files
                :let [raw-bytes (fs/read-all-bytes src)
                      ext       (file-ext-lc rel-str)
                      out-bytes (cond
                                  (not rewrite-paths)
                                  raw-bytes

                                  (contains? #{"html" "htm"} ext)
                                  (.getBytes ^String
                                             (rewrite-html-text (String. ^bytes raw-bytes "UTF-8")
                                                                mbase top-entries baked-origin)
                                             "UTF-8")

                                  (= "css" ext)
                                  (.getBytes ^String
                                             (rewrite-css-text (String. ^bytes raw-bytes "UTF-8")
                                                               mbase top-entries baked-origin)
                                             "UTF-8")

                                  :else
                                  raw-bytes)]]
            {:file         (fs/path dest-root rel-str)
             :bytes        out-bytes
             :what         (static-page-what cfg entry src)
             :static-page? true})))
      (entries cfg)))))

(defn export!
  "Export all configured `:static-pages` bundles directly into `out` (copying
  bytes, never symlinking) and return the vector of written file `Path`s.
  During `render/render-site` + `render/write-site!`, `outputs` is integrated
  directly into the atomic write & stale-sweep pipeline; `export!` provides a
  standalone entry point."
  [cfg out]
  (let [cfg' (assoc-in cfg [:build :out] (str out))
        outs (outputs cfg')]
    (mapv (fn [{:keys [file ^bytes bytes]}]
            (fs/create-dirs (fs/parent file))
            (when (fs/sym-link? file)
              (fs/delete file))
            (fs/write-bytes file bytes)
            file)
          outs)))

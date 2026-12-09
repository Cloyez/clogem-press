;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.publish
  "Local site release (`bb release`): build the site cleanly into an isolated
  staging directory, strip internal build metadata, and publish it to a local
  target directory by clearing existing entries and copying the fresh output.

  Target resolution accepts `--to <dir>` or the `CLOGEM_RELEASE_DIR`
  environment variable — never `site.edn`, preserving the security boundary
  that a site config file cannot direct deletion or overwrites outside the
  site. Safety checks (`target-refusal`) run before any staging directory is
  created or any build runs."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.search :as search]
            [clogem.util :as u])
  (:import [java.nio.file CopyOption Files LinkOption StandardCopyOption]
           [java.nio.file.attribute BasicFileAttributes]))

;; ---------------------------------------------------------------------------
;; Environment & retry tuning

(def target-env
  "Environment variable fallback for the release target directory when `--to`
  is not passed on the command line."
  "CLOGEM_RELEASE_DIR")

(def ^:dynamic *env*
  "The environment variables this namespace reads, as a map, or nil for the
  process's own. Tests bind it so the ambient `CLOGEM_RELEASE_DIR` cannot leak
  into a test run."
  nil)

(defn getenv
  "Read environment variable `k` (via `*env*` when bound), trimmed, or nil
  when absent or blank."
  [k]
  (let [v (if *env* (get *env* k) (System/getenv k))]
    (when (some? v)
      (some-> (str v) str/trim u/blank->nil))))

(def ^:dynamic *retry-backoff-ms*
  "Pauses in milliseconds between retries when a delete, directory creation,
  or copy hits a transient filesystem lock (such as antivirus, cloud-sync
  clients like OneDrive, or a local preview server holding a file briefly)."
  [25 50 100 200 400 800])

(defn- pause! [ms] (Thread/sleep (long ms)))

(defn- exception-class-name
  "Class name of `e`. Babashka cannot resolve every `java.nio.file.*`
  exception class (notably `AccessDeniedException`), so they are matched by
  name."
  [^Throwable e]
  (.getName (class e)))

(defn- retryable-io?
  "Is `e` a transient I/O error worth retrying briefly?"
  [e]
  (and (instance? java.io.IOException e)
       (not= "java.nio.file.NoSuchFileException" (exception-class-name e))))

(defn- with-io-retry
  "Run thunk `f` (operating on `path` for `action`), retrying briefly on
  transient I/O locks (`*retry-backoff-ms*`). On persistent failure, throws an
  exit-1 `ex-info` naming `path` and the underlying error."
  [action path f]
  (loop [pauses *retry-backoff-ms*]
    (let [res (try
                [::ok (f)]
                (catch java.io.IOException e
                  [::err e]))]
      (if (= ::ok (first res))
        (second res)
        (let [^Throwable e (second res)]
          (if (and (retryable-io? e) (seq pauses))
            (do (pause! (first pauses))
                (recur (rest pauses)))
            (throw (ex-info
                    (str "clogem-press: release: could not " action " " path
                         (when-let [m (u/blank->nil (ex-message e))]
                           (str " (" m ")"))
                         ".\n  hint: Close any program, preview server, or sync tool locking that path and try again.")
                    {:babashka/exit 1
                     :clogem/path   (str path)
                     :clogem/action action}
                    e))))))))

;; ---------------------------------------------------------------------------
;; Path normalization & comparison

(defn- norm-cmp
  "String form of `p` for equality and containment checks. Case-folded on
  Windows, where non-existent trailing path segments keep caller casing."
  [p]
  (let [s (str p)]
    (if (fs/windows?) (u/lower s) s)))

(defn- path=
  [a b]
  (= (norm-cmp a) (norm-cmp b)))

(defn- within?
  "Is `p` equal to `dir` or inside it?"
  [dir p]
  (let [d      (norm-cmp dir)
        s      (norm-cmp p)
        prefix (str (str/replace d #"[/\\]+$" "") java.io.File/separator)]
    (or (= d s) (str/starts-with? s prefix))))

(defn real-path
  "Return `p` as an absolute, normalized Path with every symlink and Windows
  directory junction along its existing prefix resolved (using `fs/real-path`,
  because `File.getCanonicalPath` does not follow symlinks on Windows).
  Non-existent trailing segments are preserved on top of the resolved nearest
  existing ancestor."
  [p]
  (let [raw-abs (fs/absolutize (fs/path p))]
    (if (fs/exists? raw-abs)
      (fs/real-path raw-abs)
      (let [abs (fs/normalize raw-abs)]
        (loop [cur  abs
               tail ()]
          (cond
            (fs/exists? cur)
            (let [base (fs/real-path cur)]
              (if (seq tail)
                (apply fs/path base tail)
                base))

            (nil? (fs/parent cur))
            (if (seq tail)
              (apply fs/path cur tail)
              cur)

            :else
            (recur (fs/parent cur) (cons (str (fs/file-name cur)) tail))))))))

(defn- entry-attrs
  "Read `BasicFileAttributes` for `p` without following symlinks, or nil if
  `p` does not exist."
  [p]
  (try
    (Files/readAttributes (fs/path p)
                          BasicFileAttributes
                          (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))
    (catch java.nio.file.NoSuchFileException _ nil)))

(defn- reparse-redirect?
  "True if `p` (a direct child of already-resolved `parent-real`, known to
  have `isDirectory && isOther`) resolves outside its in-place path — e.g. a
  Windows NTFS junction, volume mount point, or broken junction. Regular
  cloud-synced folders (such as OneDrive) resolve in place and return false."
  [parent-real p]
  (let [expected (fs/path parent-real (fs/file-name p))]
    (try
      (not (path= (fs/real-path p) expected))
      (catch java.io.IOException _ true))))

(defn- real-subdir?
  "True if `entry` (a direct child of already-resolved `parent-real`) is a
  real subdirectory safe to recurse into — never a symlink, Windows junction,
  mount point, or file."
  [parent-real entry]
  (when-let [attrs (entry-attrs entry)]
    (and (not (.isSymbolicLink attrs))
         (.isDirectory attrs)
         (not (and (.isOther attrs) (reparse-redirect? parent-real entry))))))

;; ---------------------------------------------------------------------------
;; Target resolution & safety validation

(defn resolve-target
  "Resolve the release target directory from `:to` (CLI) or
  `CLOGEM_RELEASE_DIR` (environment). Returns `{:raw <string> :source <:cli|:env>}`
  or throws an exit-1 `ex-info` when neither is non-blank."
  [opts]
  (let [raw-to (:to opts)
        _      (when (boolean? raw-to)
                 (throw (ex-info
                         (str "clogem-press: release: `--to` requires a directory path.\n"
                              "  hint: Pass `--to <dir>` or set " target-env " in the environment.")
                         {:babashka/exit 1})))
        cli-to (when (some? raw-to)
                 (some-> (str raw-to) str/trim u/blank->nil))
        env-to (when-not cli-to (getenv target-env))]
    (cond
      cli-to {:raw cli-to :source :cli}
      env-to {:raw env-to :source :env}
      :else
      (throw (ex-info
              (str "clogem-press: release: no target directory given.\n"
                   "  hint: Pass `--to <dir>` or set " target-env " in the environment.")
              {:babashka/exit 1})))))

(defn- has-git-segment?
  "True if any path component of `p` is `.git` (case-folded)."
  [p]
  (boolean
   (some #(= ".git" (u/lower (str %)))
         (iterator-seq (.iterator ^java.nio.file.Path (fs/path p))))))

(defn- find-existing-ancestor
  "Return the nearest existing ancestor of `p` (including broken symlinks or
  junctions), or nil."
  [p]
  (loop [cur (fs/parent p)]
    (when cur
      (if (or (fs/exists? cur) (fs/exists? cur {:nofollow-links true}))
        cur
        (recur (fs/parent cur))))))

(defn- find-nested-git
  "Find the first `.git` entry (file, directory, or symlink) inside `dir`,
  walking only real subdirectories (never following symlinks or Windows
  junctions). Returns its relative Path under `dir`, or nil."
  [dir]
  (when (fs/directory? dir)
    (let [root (real-path dir)]
      (loop [queue (clojure.lang.PersistentQueue/EMPTY)
             cur   root]
        (when cur
          (let [entries (try (vec (fs/list-dir cur))
                             (catch java.io.IOException _ []))]
            (if-let [git-entry (first (filter #(= ".git" (u/lower (str (fs/file-name %)))) entries))]
              (fs/relativize root git-entry)
              (let [q' (into queue (filter #(real-subdir? cur %) entries))]
                (when (seq q')
                  (recur (pop q') (peek q')))))))))))

(defn- protected-dirs
  "The site's own source directories as `[{:label :path}]`, each resolved via
  `real-path`."
  [cfg site]
  (let [named   (for [[label k] [["the content directory" [:content :dir]]
                                 ["the assets directory"  [:content :assets-dir]]
                                 ["the i18n directory"    [:i18n :strings-dir]]]
                      :let [v (u/blank->nil (str (get-in cfg k)))]
                      :when v]
                  {:label label :path (real-path (fs/path site v))})
        static  (when (and (:clogem/site-dir cfg) (get-in cfg [:content :static-dir]))
                  (when-let [sd (config/static-dir cfg)]
                    [{:label "the static directory" :path (real-path sd)}]))
        pl-dir  (when (and (:clogem/site-dir cfg)
                           (u/blank->nil (str (get-in cfg [:content :permalinks-file]))))
                  (when-let [parent (fs/parent (real-path (config/permalinks-file cfg)))]
                    (when (and (within? site parent) (not (path= site parent)))
                      [{:label "the permalinks directory" :path parent}])))
        cfg-dir (when-let [cf (:clogem/config-file cfg)]
                  (when-let [parent (fs/parent (real-path cf))]
                    (when (and (within? site parent) (not (path= site parent)))
                      [{:label "the site config directory" :path parent}])))]
    (concat named
            static
            pl-dir
            cfg-dir
            [{:label "the overrides directory" :path (real-path (fs/path site "overrides"))}
             {:label "the site's .git"         :path (real-path (fs/path site ".git"))}])))

(defn target-refusal
  "Return a human-readable reason why `target` is refused as a release
  destination for site config `cfg`, or nil when it is safe to publish into."
  [cfg target]
  (let [raw (when (some? target) (some-> (str target) str/trim u/blank->nil))]
    (if-not raw
      "target directory is blank"
      (let [given (fs/normalize (fs/absolutize (fs/path raw)))]
        (cond
          (and (fs/exists? given {:nofollow-links true}) (not (fs/exists? given)))
          (if (fs/sym-link? given)
            (str "is a broken symbolic link to " (fs/read-link given))
            (str "is a broken link or reparse point (" given ")"))

          (and (fs/exists? given) (not (fs/directory? given)))
          (str "is " given ", which is a file, not a directory")

          (and (not (fs/exists? given))
               (when-let [anc (find-existing-ancestor given)]
                 (not (fs/directory? anc))))
          (let [anc (find-existing-ancestor given)]
            (if (and (fs/exists? anc {:nofollow-links true}) (not (fs/exists? anc)))
              (str "passes through a broken link (" anc ")")
              (str "is under " anc ", which is not a directory")))

          :else
          (let [resolved (real-path given)
                site     (real-path (or (and cfg (:clogem/site-dir cfg)) "."))
                cfg-file (when-let [cf (and cfg (:clogem/config-file cfg))]
                           (real-path cf))
                cfg-name (if cfg-file (str (fs/file-name cfg-file)) "site.edn")]
            (or
             (when (and (fs/exists? resolved) (not (fs/directory? resolved)))
               (str "is " resolved ", which is not a directory"))

             (when (nil? (fs/parent resolved))
               (str "is a filesystem root (" resolved ")"))

             (when (or (has-git-segment? resolved) (has-git-segment? given))
               (str "is " resolved ", which is or sits inside a .git directory"))

             (cond
               (path= resolved site)   (str "is the site directory itself (" site ")")
               (within? resolved site) (str "contains the site directory (" site ")"))

             (when cfg
               (some (fn [{:keys [label path]}]
                       (when-not (path= path site)
                         (cond
                           (path= resolved path)   (str "is " label " (" path ")")
                           (within? resolved path) (str "contains " label " (" path ")")
                           (within? path resolved) (str "is inside " label " (" path ")"))))
                     (protected-dirs cfg site)))

             (when cfg
               (let [pl (when (and (:clogem/site-dir cfg)
                                   (u/blank->nil (str (get-in cfg [:content :permalinks-file]))))
                          (real-path (config/permalinks-file cfg)))]
                 (or (when (and pl (within? resolved pl))
                       (str "contains the site's permalinks file (" pl ")"))
                     (when (and cfg-file (within? resolved cfg-file))
                       (str "contains the site config file (" cfg-file ")")))))

             (when (fs/exists? resolved)
               (some (fn [fname]
                       (when (fs/exists? (fs/path resolved fname) {:nofollow-links true})
                         (str "is " resolved ", which contains " fname " (another site's directory)")))
                     (distinct ["site.edn" cfg-name])))

             (when (fs/exists? resolved)
               (if (fs/exists? (fs/path resolved ".git") {:nofollow-links true})
                 (str "is " resolved ", which contains a .git entry (a git repository)")
                 (when-let [rel-git (find-nested-git resolved)]
                   (str "is " resolved ", which contains a nested .git entry (" rel-git ") (a git repository)")))))))))))

(defn validate-target!
  "Validate `target` against `cfg` via `target-refusal`. Throws exit-1
  `ex-info` if refused; otherwise returns the resolved `Path`."
  [cfg target]
  (if-let [why (target-refusal cfg target)]
    (throw (ex-info
            (str "clogem-press: release: refusing target " (pr-str (str target)) " — " why ".\n"
                 "  hint: Choose a dedicated publish directory outside the site's source trees and git repositories.")
            {:babashka/exit 1
             :clogem/target (str target)
             :clogem/reason why}))
    (real-path target)))

;; ---------------------------------------------------------------------------
;; Safe delete, metadata strip & copy

(defn- list-dir-safe
  [dir]
  (with-io-retry "read directory" dir
    #(vec (fs/list-dir dir))))

(defn- delete-single!
  "Delete one path `p` (file, symlink, junction, or empty directory) with
  transient-lock retry."
  [p]
  (with-io-retry "delete" p
    #(Files/deleteIfExists (fs/path p))))

(defn- safe-delete-entry!
  "Delete `entry` (a direct child of already-resolved `parent-real`). Never
  follows symlinks or Windows directory junctions/mount points."
  [parent-real entry]
  (when-let [attrs (entry-attrs entry)]
    (if (or (.isSymbolicLink attrs)
            (not (.isDirectory attrs))
            (and (.isOther attrs) (reparse-redirect? parent-real entry)))
      (delete-single! entry)
      (let [entry-real (fs/path parent-real (fs/file-name entry))]
        (doseq [child (list-dir-safe entry-real)]
          (safe-delete-entry! entry-real child))
        (delete-single! entry-real)))))

(defn- clear-dir!
  "Remove all direct entries inside existing directory `dir` without deleting
  `dir` itself and without ever following symlinks or Windows directory
  junctions. Returns the number of direct entries removed."
  [dir]
  (let [root    (real-path dir)
        entries (list-dir-safe root)]
    (doseq [entry entries]
      (safe-delete-entry! root entry))
    (count entries)))

(defn- safe-delete-tree!
  "Delete temporary directory `dir` and all its contents without following
  symlinks or junctions."
  [dir]
  (when (fs/exists? dir {:nofollow-links true})
    (let [p (fs/normalize (fs/absolutize (fs/path dir)))]
      (when-let [parent (fs/parent p)]
        (let [parent-real (real-path parent)]
          (safe-delete-entry! parent-real (fs/path parent-real (fs/file-name p))))))))

(defn- build-metadata-entry?
  "True if top-level entry `p` inside the staging directory is internal
  clogem-press build metadata that should not be published."
  [p]
  (let [n (str (fs/file-name p))]
    (or (= (u/lower n) (u/lower config/out-marker))
        (search/work-dir-name? n))))

(defn- strip-build-metadata!
  "Remove `.clogem-output` and any `.pagefind-*` work directories from the
  top level of `staging` before publishing."
  [staging]
  (let [root (real-path staging)]
    (doseq [entry (list-dir-safe root)
            :when (build-metadata-entry? entry)]
      (safe-delete-entry! root entry))))

(defn- walk-staged
  "Walk `root` without following symlinks or junctions and return
  `{:dirs [rel-paths] :files [rel-paths]}` in deterministic sorted order.
  Symlinks are never included."
  [root]
  (let [root (real-path root)]
    (loop [queue [root]
           dirs  []
           files []]
      (if-let [cur (first queue)]
        (let [entries    (sort-by #(str (fs/file-name %)) (list-dir-safe cur))
              next-dirs  (transient [])
              next-files (transient [])]
          (doseq [e entries
                  :let [attrs (entry-attrs e)]
                  :when (and attrs (not (.isSymbolicLink attrs)))]
            (cond
              (.isDirectory attrs)
              (when-not (and (.isOther attrs) (reparse-redirect? cur e))
                (conj! next-dirs e))

              (.isRegularFile attrs)
              (conj! next-files (fs/relativize root e))))
          (let [ds (persistent! next-dirs)
                fs (persistent! next-files)]
            (recur (into (subvec queue 1) ds)
                   (into dirs (map #(fs/relativize root %) ds))
                   (into files fs))))
        {:dirs dirs :files files}))))

(defn- copy-tree!
  "Ensure `target` exists and copy every directory and regular file from
  `staged` (`{:dirs :files}` under `staging`) into `target`. Never creates or
  follows symlinks."
  [staging target {:keys [dirs files]}]
  (with-io-retry "create directory" target
    #(fs/create-dirs target))
  (let [staging-real (real-path staging)
        target-real  (real-path target)]
    (doseq [rel-dir dirs
            :let [dst-dir (fs/path target-real rel-dir)]]
      (with-io-retry "create directory" dst-dir
        #(fs/create-dirs dst-dir)))
    (doseq [rel-file files
            :let [src (fs/path staging-real rel-file)
                  dst (fs/path target-real rel-file)]]
      (with-io-retry "copy to" dst
        #(do
           (when-let [parent (fs/parent dst)]
             (fs/create-dirs parent))
           (Files/copy src dst
                       (into-array CopyOption
                                   [StandardCopyOption/REPLACE_EXISTING
                                    LinkOption/NOFOLLOW_LINKS])))))))

;; ---------------------------------------------------------------------------
;; Release pipeline

(defn- load-cfg-quiet
  "Load site config quietly (without printing diagnostics — `cli/build` will
  report them once) using a placeholder out directory so `site.edn`'s
  `:build :out` does not interfere with release target validation."
  [opts]
  (let [site-dir    (or (:site-dir opts) ".")
        config-file (or (:config-file opts) (:config opts) "site.edn")
        placeholder (str (fs/path (fs/temp-dir) (str "clogem-release-check-" (u/random-hex 8))))
        [cfg _]     (diag/collecting
                     (config/load-config site-dir config-file
                                         (cond-> {:build {:out placeholder}}
                                           (:base opts)         (assoc-in [:site :base] (:base opts))
                                           (:no-write opts)     (assoc-in [:content :write-front-matter] false)
                                           (:no-search opts)    (assoc-in [:search :provider] :none)
                                           (:no-highlight opts) (assoc-in [:highlight :provider] :none))))]
    cfg))

(defn- build-opts
  "Build options forwarded to `clogem.cli/build` with `:out` aimed at
  `staging`. Only keys defined in `cli/build`'s spec are passed so unknown
  option warnings never fire."
  [opts staging]
  (let [config-file (or (:config-file opts) (:config opts))]
    (cond-> {:out (str staging)}
      (:site-dir opts)     (assoc :site-dir (:site-dir opts))
      config-file          (assoc :config-file config-file)
      (:base opts)         (assoc :base (:base opts))
      (:no-write opts)     (assoc :no-write true)
      (:no-search opts)    (assoc :no-search true)
      (:no-highlight opts) (assoc :no-highlight true))))

(defn release!
  "Build the site into a clean temporary staging directory, strip internal
  build metadata, and publish it to the resolved target directory (`--to` or
  `CLOGEM_RELEASE_DIR`).

  Validates the target directory before creating staging or running the build.
  If the build fails, the target directory is never created, cleared, or
  modified. With `:dry-run true`, builds and validates into staging, reports
  counts, and leaves the target untouched.

  Returns `{:target <path> :released <n> :cleared <m> :dry-run? <bool> :build <map>}`."
  [opts]
  (let [{:keys [raw]} (resolve-target opts)
        site-dir      (str (fs/normalize (fs/absolutize (or (:site-dir opts) "."))))
        ;; Fast site-independent target check before touching site.edn
        _             (validate-target! {:clogem/site-dir site-dir} raw)
        cfg           (load-cfg-quiet opts)
        ;; Full target check against all configured site directories
        target        (validate-target! cfg raw)
        dry-run?      (boolean (:dry-run opts))
        staging       (fs/create-temp-dir {:prefix "clogem-release-"})]
    (try
      (let [build-result (cli/build (build-opts opts staging))
            _            (strip-build-metadata! staging)
            staged       (walk-staged staging)
            released     (count (:files staged))]
        (if dry-run?
          (let [existing (if (fs/exists? target) (count (list-dir-safe target)) 0)]
            (println (format "clogem-press: dry-run: would release %d file(s) (would clear %d existing item(s)) → %s"
                             released existing (str target)))
            {:target   (str target)
             :released released
             :cleared  existing
             :dry-run? true
             :build    build-result})
          (let [cleared (if (fs/exists? target) (clear-dir! target) 0)]
            (copy-tree! staging target staged)
            (println (format "clogem-press: released %d file(s) (cleared %d existing item(s)) → %s"
                             released cleared (str target)))
            {:target   (str target)
             :released released
             :cleared  cleared
             :dry-run? false
             :build    build-result})))
      (finally
        (try (safe-delete-tree! staging)
             (catch Throwable _ nil))))))

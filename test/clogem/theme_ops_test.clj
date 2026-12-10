;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.theme-ops-test
  "Unit and integration tests for theme eject, override inventory, runtime
  override safety & namespace lifecycle (`clogem.theme-ops`), plus schema
  verification of `.github/workflows/pages.yml` and `release.yml`."
  (:require [babashka.fs :as fs]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.theme.icons :as theme-icons]
            [clogem.theme.parity :as theme-parity]
            [clogem.theme-ops :as theme-ops])
  (:import [java.util Arrays]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private base-site-edn
  {:site      {:title "Theme Ops Test Site" :url "https://example.test"}
   :search    {:provider :none}
   :highlight {:provider :none}
   :content   {:write-front-matter false}})

(defn- with-temp-dir
  [prefix f]
  (let [d (fs/create-temp-dir {:prefix prefix})]
    (try
      (f d)
      (finally
        (when (fs/exists? d {:nofollow-links true})
          (fs/delete-tree d))))))

(defn- make-site!
  ([dir] (make-site! dir base-site-edn))
  ([dir site-edn]
   (fs/create-dirs (fs/path dir "content"))
   (spit (fs/file dir "site.edn") (pr-str site-edn))
   dir))

(defn- with-site
  ([f] (with-site base-site-edn f))
  ([site-edn f]
   (with-temp-dir "clogem-theme-ops-"
     (fn [root]
       (let [site (fs/path root "site")]
         (fs/create-dirs site)
         (make-site! site site-edn)
         (let [[cfg _] (diag/collecting (config/load-config (str site) "site.edn" nil))]
           (try
             (f root site cfg)
             (finally
               (theme-ops/restore-builtin-namespaces!)))))))))

(defn- captured
  "Execute `f` capturing stdout and stderr together. Returns `[val-or-ex output]`."
  [f]
  (let [w (java.io.StringWriter.)]
    (binding [*out* w *err* w]
      (let [v (try (f) (catch clojure.lang.ExceptionInfo e e))]
        [v (str w)]))))

(defn- ex-exit [v] (when (instance? clojure.lang.ExceptionInfo v) (:babashka/exit (ex-data v))))
(defn- ex-msg  [v] (when (instance? Throwable v) (ex-message v)))

(defn- bytes= [^bytes a ^bytes b]
  (and (some? a) (some? b) (Arrays/equals a b)))

(defn- try-sym-link!
  [link target]
  (try
    (fs/create-sym-link link target)
    true
    (catch java.io.IOException _ false)))

;; ---------------------------------------------------------------------------
;; Inventory & `list`

(deftest list-returns-all-namespaces-and-assets-and-flags-overrides
  (with-site
    (fn [_root site _cfg]
      (testing "initial list has all 9 namespaces + built-in assets, none overridden, no i18n"
        (let [[res out] (captured #(theme-ops/run! {:args ["list"] :site-dir (str site)}))
              ns-names  (mapv :name (:namespaces res))
              asset-set (set (map :rel (:assets res)))]
          (is (= 9 (count (:namespaces res))))
          (is (= ["icons" "identity" "modules" "layout" "parity"
                  "page" "home" "indexes" "catalogue"]
                 ns-names))
          (is (contains? asset-set "css/theme.css"))
          (is (contains? asset-set "css/identity.css"))
          (is (contains? asset-set "css/search-all.css"))
          (is (contains? asset-set "js/mode.js"))
          (is (contains? asset-set "js/nav.js"))
          (is (contains? asset-set "icons.svg"))
          (is (not-any? #(str/starts-with? % "i18n/") asset-set)
              "i18n/*.edn must never be listed as overrides/ targets")
          (is (every? (complement :overridden?) (:namespaces res)))
          (is (every? (complement :overridden?) (:assets res)))
          (is (not (str/includes? out "[overridden]")))))

      (testing "list flags overridden namespaces and assets accurately"
        (captured #(theme-ops/run! {:args ["eject" "layout"] :site-dir (str site)}))
        (captured #(theme-ops/run! {:args ["eject" "css/theme.css"] :site-dir (str site)}))
        (let [[res out] (captured #(theme-ops/run! {:cmd :list :site-dir (str site)}))
              by-ns     (into {} (map (juxt :name :overridden?)) (:namespaces res))
              by-asset  (into {} (map (juxt :rel :overridden?)) (:assets res))]
          (is (true? (get by-ns "layout")))
          (is (false? (get by-ns "page")))
          (is (true? (get by-asset "css/theme.css")))
          (is (false? (get by-asset "js/mode.js")))
          (is (re-find #"layout\s+clogem\.theme\.layout\s+\[overridden\]" out))
          (is (re-find #"css/theme\.css\s+\[overridden\]" out)))))))

;; ---------------------------------------------------------------------------
;; `eject` assets

(deftest eject-assets-bytes-force-and-dry-run
  (with-site
    (assoc-in base-site-edn [:theme :social :icons]
              [{:icon :github :title "GitHub" :link "https://github.com/example"}])
    (fn [_root site cfg]
      (testing "--dry-run reports destination without creating directories or files"
        (let [[res out] (captured #(theme-ops/run! {:args     ["eject" "css/theme.css"]
                                                    :site-dir (str site)
                                                    :dry-run  true}))]
          (is (true? (:dry-run? res)))
          (is (= :asset (:kind res)))
          (is (= "css/theme.css" (:target res)))
          (is (str/includes? out "[dry-run]"))
          (is (str/includes? out "overrides/css/theme.css"))
          (is (not (fs/exists? (fs/path site "overrides"))))))

      (testing "eject copies exact built-in bytes for css/theme.css, js/mode.js, and icons.svg"
        (doseq [rel ["css/theme.css" "js/mode.js" "icons.svg"]]
          (let [[res _out] (captured #(theme-ops/run! {:args ["eject" rel] :site-dir (str site)}))
                dest       (fs/path site "overrides" rel)
                expected   (theme-ops/builtin-asset-bytes cfg rel)]
            (is (= :asset (:kind res)))
            (is (= rel (:target res)))
            (is (false? (:dry-run? res)))
            (is (fs/regular-file? dest))
            (is (bytes= expected (fs/read-all-bytes dest))
                (str rel " ejected bytes must match built-in bytes"))))
        (let [sprite-text (slurp (fs/file site "overrides" "icons.svg"))]
          (is (str/includes? sprite-text "<symbol id=\"sun\""))
          (is (str/includes? sprite-text "<symbol id=\"brand-github\"")
              "ejected icons.svg includes the site's brands-in-use")))

      (testing "refuses overwrite without --force, overwrites with --force"
        (let [dest (fs/path site "overrides" "css" "theme.css")]
          (spit (fs/file dest) "/* custom user edit */\n")
          (let [[ex _] (captured #(theme-ops/run! {:args ["eject" "css/theme.css"] :site-dir (str site)}))]
            (is (= 1 (ex-exit ex)))
            (is (str/includes? (ex-msg ex) "theme.css"))
            (is (str/includes? (ex-msg ex) "--force"))
            (is (= "/* custom user edit */\n" (slurp (fs/file dest)))))

          (let [[res _] (captured #(theme-ops/run! {:cmd      "eject"
                                                    :target   "css\\theme.css"
                                                    :force    true
                                                    :site-dir (str site)}))]
            (is (= "css/theme.css" (:target res)))
            (is (bytes= (theme-ops/builtin-asset-bytes cfg "css/theme.css")
                        (fs/read-all-bytes dest)))))))))

;; ---------------------------------------------------------------------------
;; `eject` namespaces

(deftest eject-namespaces-copies-builtin-source
  (with-site
    (fn [_root site _cfg]
      (doseq [[input canonical] [["layout" "layout"]
                                 ["page" "page"]
                                 ["clogem.theme.icons" "icons"]
                                 ["clogem/theme/home.clj" "home"]]]
        (let [[res _] (captured #(theme-ops/run! {:args ["eject" input] :site-dir (str site)}))
              dest    (fs/path site "overrides" "clogem" "theme" (str canonical ".clj"))]
          (is (= :namespace (:kind res)))
          (is (= canonical (:target res)))
          (is (false? (:dry-run? res)))
          (is (fs/regular-file? dest))
          (is (bytes= (theme-ops/builtin-namespace-bytes canonical)
                      (fs/read-all-bytes dest))
              (str canonical " ejected source must match built-in source")))))))

;; ---------------------------------------------------------------------------
;; Helpful errors, alias hints, and i18n guidance

(deftest helpful-errors-for-bad-commands-aliases-i18n-and-unknown-targets
  (with-site
    (fn [_root site _cfg]
      (testing "missing or unknown subcommand prints usage listing list, eject, status"
        (doseq [opts [{:args [] :site-dir (str site)}
                      {:args ["nope"] :site-dir (str site)}]]
          (let [[ex _] (captured #(theme-ops/run! opts))]
            (is (= 1 (ex-exit ex)))
            (is (str/includes? (ex-msg ex) "list"))
            (is (str/includes? (ex-msg ex) "eject"))
            (is (str/includes? (ex-msg ex) "status")))))

      (testing "eject without target fails cleanly"
        (let [[ex _] (captured #(theme-ops/run! {:args ["eject"] :site-dir (str site)}))]
          (is (= 1 (ex-exit ex)))
          (is (str/includes? (ex-msg ex) "bb theme list"))))

      (testing "friendly alias hints for sidebar, navbar, toc, custom.css, and bare asset filename"
        (doseq [alias-name ["sidebar" "navbar" "toc" "theme/sidebar.clj"]]
          (let [[ex _] (captured #(theme-ops/run! {:args ["eject" alias-name] :site-dir (str site)}))]
            (is (= 1 (ex-exit ex)))
            (is (str/includes? (ex-msg ex) "layout"))
            (is (str/includes? (ex-msg ex) "clogem.theme.layout"))
            (is (str/includes? (ex-msg ex) "bb theme eject layout"))))
        (let [[ex _] (captured #(theme-ops/run! {:args ["eject" "custom.css"] :site-dir (str site)}))]
          (is (= 1 (ex-exit ex)))
          (is (str/includes? (ex-msg ex) "additive")))
        (let [[ex _] (captured #(theme-ops/run! {:args ["eject" "theme.css"] :site-dir (str site)}))]
          (is (= 1 (ex-exit ex)))
          (is (str/includes? (ex-msg ex) "css/theme.css"))))

      (testing "i18n targets point user to <site>/i18n/<lang>.edn"
        (doseq [bad ["i18n/en.edn" "i18n" "resources/i18n/zh-Hans.edn"]]
          (let [[ex _] (captured #(theme-ops/run! {:args ["eject" bad] :site-dir (str site)}))]
            (is (= 1 (ex-exit ex)))
            (is (str/includes? (ex-msg ex) "i18n/<lang>.edn"))
            (is (str/includes? (ex-msg ex) "deep-merges")))))

      (testing "unknown target suggests close match and points to bb theme list"
        (let [[ex _] (captured #(theme-ops/run! {:args ["eject" "layot"] :site-dir (str site)}))]
          (is (= 1 (ex-exit ex)))
          (is (str/includes? (ex-msg ex) "layout"))
          (is (str/includes? (ex-msg ex) "bb theme list")))
        (let [[ex _] (captured #(theme-ops/run! {:args ["eject" "completely-unknown-xyz"] :site-dir (str site)}))]
          (is (= 1 (ex-exit ex)))
          (is (str/includes? (ex-msg ex) "completely-unknown-xyz"))
          (is (str/includes? (ex-msg ex) "bb theme list")))))))

;; ---------------------------------------------------------------------------
;; Runtime asset overrides & path containment safety

(deftest asset-override-bytes-and-symlink-safety
  (with-site
    (fn [root site cfg]
      (testing "returns nil when absent or when cfg has no site-dir"
        (is (nil? (theme-ops/asset-override-bytes {} "css/theme.css")))
        (is (nil? (theme-ops/asset-override-bytes cfg "css/theme.css")))
        (is (nil? (theme-ops/safe-override-file cfg "../site.edn")))
        (is (nil? (theme-ops/safe-override-file cfg "css/../css/theme.css")))
        (is (nil? (theme-ops/safe-override-file cfg "/etc/passwd")))
        (is (nil? (theme-ops/safe-override-file cfg "css\\theme.css"))))

      (testing "reads overridden bytes when regular file exists under overrides/"
        (let [f (fs/path site "overrides" "css" "theme.css")]
          (fs/create-dirs (fs/parent f))
          (spit (fs/file f) "body { color: rebeccapurple; }\n")
          (is (= "body { color: rebeccapurple; }\n"
                 (String. ^bytes (theme-ops/asset-override-bytes cfg "css/theme.css") "UTF-8")))))

      (testing "refuses directory at override path"
        (let [d (fs/path site "overrides" "js" "mode.js")]
          (fs/create-dirs d)
          (is (nil? (theme-ops/safe-override-file cfg "js/mode.js")))
          (is (nil? (theme-ops/asset-override-bytes cfg "js/mode.js")))))

      (testing "refuses symlink escaping outside site and symlink into .git"
        (let [outside (fs/path root "secret.txt")
              escape  (fs/path site "overrides" "js" "nav.js")
              git-cfg (fs/path site ".git" "config")
              git-lnk (fs/path site "overrides" "js" "toc.js")
              in-site (fs/path site "shared-snippet.js")
              ok-lnk  (fs/path site "overrides" "js" "lang.js")]
          (spit (fs/file outside) "TOP-SECRET")
          (fs/create-dirs (fs/parent git-cfg))
          (spit (fs/file git-cfg) "[core]\n")
          (spit (fs/file in-site) "console.log('ok');")
          (fs/create-dirs (fs/parent escape))
          (when (try-sym-link! escape outside)
            (is (nil? (theme-ops/safe-override-file cfg "js/nav.js"))
                "symlink pointing outside site directory must be refused")
            (is (nil? (theme-ops/asset-override-bytes cfg "js/nav.js"))))
          (when (try-sym-link! git-lnk git-cfg)
            (is (nil? (theme-ops/safe-override-file cfg "js/toc.js"))
                "symlink pointing into .git must be refused"))
          (when (try-sym-link! ok-lnk in-site)
            (is (some? (theme-ops/safe-override-file cfg "js/lang.js"))
                "symlink staying inside site directory (outside .git) is allowed")
            (is (= "console.log('ok');"
                   (String. ^bytes (theme-ops/asset-override-bytes cfg "js/lang.js") "UTF-8")))))))))

;; ---------------------------------------------------------------------------
;; Dynamic namespace override lifecycle

(deftest namespace-override-files-follow-strict-dependency-order
  (with-site
    (fn [_root site cfg]
      (doseq [n ["catalogue" "parity" "icons" "layout"]]
        (captured #(theme-ops/run! {:args ["eject" n] :site-dir (str site)})))
      (is (= ['clogem.theme.icons
              'clogem.theme.layout
              'clogem.theme.parity
              'clogem.theme.catalogue]
             (mapv first (theme-ops/namespace-override-files cfg)))))))

(deftest with-namespace-overrides-applies-and-cleanly-restores-builtins
  (with-site
    (fn [_root site cfg]
      (testing "no-op fast path when no overrides exist"
        (is (= {:loaded [] :restored []} (theme-ops/sync-namespace-overrides! cfg)))
        (is (empty? (theme-ops/active-namespace-overrides))))

      (testing "mutated icons override takes effect inside with-namespace-overrides and restores afterward"
        (is (= "icons.svg" theme-icons/sprite-file))
        (captured #(theme-ops/run! {:args ["eject" "icons"] :site-dir (str site)}))
        (let [ejected (fs/path site "overrides" "clogem" "theme" "icons.clj")
              orig    (slurp (fs/file ejected))
              mutated (str/replace orig "\"icons.svg\"" "\"custom-ejected-icons.svg\"")]
          (is (not= orig mutated))
          (spit (fs/file ejected) mutated)

          (let [seen (theme-ops/with-namespace-overrides cfg
                       (let [outer-val theme-icons/sprite-file
                             ;; Nested with-namespace-overrides must not prematurely restore
                             inner-val (theme-ops/with-namespace-overrides cfg
                                         theme-icons/sprite-file)
                             after-inner theme-icons/sprite-file]
                         {:outer outer-val :inner inner-val :after-inner after-inner}))]
            (is (= {:outer       "custom-ejected-icons.svg"
                    :inner       "custom-ejected-icons.svg"
                    :after-inner "custom-ejected-icons.svg"}
                   seen)))

          ;; After exiting with-namespace-overrides, built-in is cleanly restored
          (is (= "icons.svg" theme-icons/sprite-file))
          (is (empty? (theme-ops/active-namespace-overrides)))))

      (testing "exception inside with-namespace-overrides still restores built-in namespace"
        (is (thrown-with-msg?
             clojure.lang.ExceptionInfo
             #"boom"
             (theme-ops/with-namespace-overrides cfg
               (is (= "custom-ejected-icons.svg" theme-icons/sprite-file))
               (throw (ex-info "boom" {})))))
        (is (= "icons.svg" theme-icons/sprite-file))
        (is (empty? (theme-ops/active-namespace-overrides))))

      (testing "sync-namespace-overrides! picks up live edits and restores when override is removed"
        (let [ejected (fs/path site "overrides" "clogem" "theme" "icons.clj")]
          (is (= {:loaded ['clogem.theme.icons] :restored []}
                 (theme-ops/sync-namespace-overrides! cfg)))
          (is (= "custom-ejected-icons.svg" theme-icons/sprite-file))

          ;; Edit the file on disk (simulating `bb dev` live reload)
          (spit (fs/file ejected)
                (str/replace (slurp (fs/file ejected))
                             "\"custom-ejected-icons.svg\""
                             "\"live-edited-icons.svg\""))
          (is (= {:loaded ['clogem.theme.icons] :restored []}
                 (theme-ops/sync-namespace-overrides! cfg)))
          (is (= "live-edited-icons.svg" theme-icons/sprite-file))

          ;; Remove the override file -> sync restores built-in cleanly
          (fs/delete ejected)
          (is (= {:loaded [] :restored ['clogem.theme.icons]}
                 (theme-ops/sync-namespace-overrides! cfg)))
          (is (= "icons.svg" theme-icons/sprite-file))
          (is (empty? (theme-ops/active-namespace-overrides)))))

      (testing "parity override works and restores cleanly too"
        (let [orig-res (theme-parity/edit-href {:url "https://github.com/o/r" :branch "main" :dir "docs"}
                                               "content/a.md")]
          (captured #(theme-ops/run! {:args ["eject" "parity"] :site-dir (str site)}))
          (let [ejected (fs/path site "overrides" "clogem" "theme" "parity.clj")]
            (spit (fs/file ejected)
                  (str (slurp (fs/file ejected))
                       "\n(defn edit-href [_edit _rel] \"https://override.example/custom-edit\")\n"))
            (theme-ops/with-namespace-overrides cfg
              (is (= "https://override.example/custom-edit"
                     (theme-parity/edit-href {:url "https://github.com/o/r" :branch "main" :dir "docs"}
                                             "content/a.md"))))
            (is (= orig-res
                   (theme-parity/edit-href {:url "https://github.com/o/r" :branch "main" :dir "docs"}
                                           "content/a.md")))))))))

;; ---------------------------------------------------------------------------
;; `status`

(deftest status-reports-unchanged-modified-additive-and-unknown
  (with-site
    (fn [_root site _cfg]
      (testing "empty site reports no active overrides"
        (let [[res out] (captured #(theme-ops/run! {:args ["status"] :site-dir (str site)}))]
          (is (= [] (:overrides res)))
          (is (str/includes? out "no active overrides"))))

      (testing "freshly ejected files report :unchanged"
        (captured #(theme-ops/run! {:args ["eject" "css/theme.css"] :site-dir (str site)}))
        (captured #(theme-ops/run! {:args ["eject" "icons.svg"] :site-dir (str site)}))
        (captured #(theme-ops/run! {:args ["eject" "layout"] :site-dir (str site)}))
        (let [[res out] (captured #(theme-ops/run! {:args ["status"] :site-dir (str site)}))
              by-rel    (into {} (map (juxt :rel :status)) (:overrides res))]
          (is (= :unchanged (get by-rel "css/theme.css")))
          (is (= :unchanged (get by-rel "icons.svg")))
          (is (= :unchanged (get by-rel "clogem/theme/layout.clj")))
          (is (str/includes? out "[unchanged]"))))

      (testing "edited files flip to :modified; custom.css is :additive; extra files are :unknown"
        (spit (fs/file site "overrides" "css" "theme.css") "/* changed */\n" :append true)
        (spit (fs/file site "overrides" "clogem" "theme" "layout.clj") "\n;; edited\n" :append true)
        (spit (fs/file site "overrides" "custom.css") ":root { --accent: teal; }\n")
        (spit (fs/file site "overrides" "notes.txt") "ignore me\n")
        (let [[res out] (captured #(theme-ops/run! {:cmd :status :site-dir (str site)}))
              by-rel    (into {} (map (juxt :rel identity)) (:overrides res))]
          (is (= :modified  (get-in by-rel ["css/theme.css" :status])))
          (is (= :unchanged (get-in by-rel ["icons.svg" :status])))
          (is (= :modified  (get-in by-rel ["clogem/theme/layout.clj" :status])))
          (is (= :additive  (get-in by-rel ["custom.css" :status])))
          (is (= :custom-css (get-in by-rel ["custom.css" :kind])))
          (is (= :unknown   (get-in by-rel ["notes.txt" :status])))
          (is (str/includes? out "[modified]"))
          (is (str/includes? out "[unchanged]"))
          (is (str/includes? out "[additive]")))))))

;; ---------------------------------------------------------------------------
;; Release & Pages workflows schema verification

(defn- repo-file [rel]
  (let [p (fs/path (fs/parent (fs/parent (fs/parent (fs/parent (theme-ops/theme-resource-dir))))) rel)]
    (when (fs/regular-file? p) p)))

(deftest pages-and-release-workflows-are-valid-and-sha-pinned
  (let [pages-f   (repo-file ".github/workflows/pages.yml")
        release-f (repo-file ".github/workflows/release.yml")]
    (is (some? pages-f) "pages.yml must exist")
    (is (some? release-f) "release.yml must exist")
    (when (and pages-f release-f)
      (let [pages-wf   (yaml/parse-string (slurp (fs/file pages-f)))
            release-wf (yaml/parse-string (slurp (fs/file release-f)))
            wf-on      (fn [wf] (or (:on wf) (get wf true))) ; YAML 1.1 parses bare `on:` as boolean `true`
            all-uses   (fn [wf]
                         (for [[_ job] (:jobs wf)
                               step    (:steps job)
                               :let    [u (:uses step)]
                               :when   u]
                           u))]
        (testing "pages.yml triggers, permissions, concurrency, and SHA-pinned actions"
          (is (= ["main"] (get-in (wf-on pages-wf) [:push :branches])))
          (is (= #{"docs/**" "src/**" "bb.edn" ".github/workflows/pages.yml"}
                 (set (get-in (wf-on pages-wf) [:push :paths]))))
          (is (contains? (wf-on pages-wf) :workflow_dispatch))
          (is (= {:contents "read" :pages "write" :id-token "write"} (:permissions pages-wf)))
          (is (= {:group "pages" :cancel-in-progress false} (:concurrency pages-wf)))
          (is (every? #(re-matches #"[A-Za-z0-9_-]+/[A-Za-z0-9_-]+@[0-9a-f]{40}" %)
                      (all-uses pages-wf))
              "every action in pages.yml must be pinned to a 40-char commit SHA"))

        (testing "release.yml triggers, permissions, SHA-pinned actions, and starter asset packaging"
          (is (= ["v[0-9]+.[0-9]+.[0-9]+"] (get-in (wf-on release-wf) [:push :tags])))
          (is (contains? (get-in (wf-on release-wf) [:workflow_dispatch :inputs]) :tag))
          (is (= {:contents "write"} (:permissions release-wf)))
          (is (every? #(re-matches #"[A-Za-z0-9_-]+/[A-Za-z0-9_-]+@[0-9a-f]{40}" %)
                      (all-uses release-wf))
              "every action in release.yml must be pinned to a 40-char commit SHA")
          (let [steps       (get-in release-wf [:jobs :release :steps])
                all-runs    (str/join "\n" (keep :run steps))
                release-run (some #(when (= "Create GitHub Release" (:name %)) (:run %)) steps)]
            (is (str/includes? all-runs "--tool katex"))
            (is (str/includes? all-runs "CLOGEM_KATEX="))
            (is (str/includes? all-runs "bb doctor --site-dir starter"))
            (is (str/includes? all-runs "bb build --site-dir starter --no-write"))
            (is (str/includes? all-runs "bb scripts/package_starter.clj"))
            (is (some? release-run))
            (is (str/includes? (str release-run) "gh release create \"$TAG\""))
            (is (str/includes? (str release-run) "gh release upload \"$TAG\" --clobber"))
            (doseq [asset ["release-assets/clogem-starter.zip"
                           "release-assets/clogem-starter-${TAG}.zip"
                           "release-assets/clogem-starter-${TAG}.tar.gz"
                           "release-assets/SHA256SUMS.txt"]]
              (is (= 2 (count (re-seq (re-pattern (java.util.regex.Pattern/quote asset)) (str release-run))))
                  (str asset " must be attached on both initial release creation and idempotent upload")))))))))

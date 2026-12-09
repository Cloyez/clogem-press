;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.publish-test
  "Unit and integration tests for local release (`clogem.publish` / `bb release`)."
  (:require [babashka.cli :as bcli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.publish :as publish]
            [clogem.search :as search]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private base-site-edn
  {:site      {:title "Publish Test Site" :url "https://example.test"}
   :search    {:provider :none}
   :highlight {:provider :none}
   :content   {:write-front-matter false}})

(def ^:private sample-article
  "---\ntitle: Hello Release\ndate: \"2026-03-01 00:00:00\"\npermalink: /pages/rel001/\n---\n\n# Hello\n\nRelease body text.\n")

(defn- with-temp-dir
  [prefix f]
  (let [d (fs/create-temp-dir {:prefix prefix})]
    (try (f d)
         (finally
           (when (fs/exists? d {:nofollow-links true})
             (fs/delete-tree d))))))

(defn- make-site!
  "Create a minimal self-contained clogem-press site under `dir`."
  ([dir] (make-site! dir base-site-edn))
  ([dir site-edn]
   (fs/create-dirs (fs/path dir "content" "01.Guide"))
   (fs/create-dirs (fs/path dir "assets"))
   (spit (fs/file dir "site.edn") (pr-str site-edn))
   (spit (fs/file dir "content" "01.Guide" "01.hello.md") sample-article)
   (spit (fs/file dir "assets" "note.txt") "asset-payload")
   dir))

(defn- with-site
  ([f] (with-site base-site-edn f))
  ([site-edn f]
   (with-temp-dir "clogem-pubsite-"
     (fn [root]
       (let [site (fs/path root "site")]
         (fs/create-dirs site)
         (make-site! site site-edn)
         (binding [publish/*env* {}
                   search/*env*  {}]
           (f root site)))))))

(defn- captured
  "Run `f` capturing stdout and stderr together. Returns `[val-or-ex output]`."
  [f]
  (let [w (java.io.StringWriter.)]
    (binding [*out* w *err* w]
      (let [v (try (f) (catch clojure.lang.ExceptionInfo e e))]
        [v (str w)]))))

(defn- parse-release
  [args]
  (bcli/parse-opts (vec args) (:org.babashka/cli (meta #'cli/release))))

(defn- run-release
  [site & args]
  (captured #(cli/release (assoc (parse-release args) :site-dir (str site)))))

(defn- ex-exit [v] (when (instance? clojure.lang.ExceptionInfo v) (:babashka/exit (ex-data v))))
(defn- ex-msg  [v] (when (instance? Throwable v) (ex-message v)))

(defn- tree-snapshot
  "Map of relative `/`-separated file paths to contents under `dir` (regular
  files only, never following symlinks)."
  [dir]
  (if-not (fs/directory? dir)
    nil
    (let [root (publish/real-path dir)]
      (into (sorted-map)
            (for [p (fs/glob root "**" {:hidden true :follow-links false})
                  :when (fs/regular-file? p {:nofollow-links true})]
              [(str/replace (str (fs/relativize root p)) "\\" "/")
               (slurp (fs/file p))])))))

(defn- try-sym-link!
  "Attempt to create a symlink `link -> target`. Returns true if created,
  false if the OS denies unprivileged symlink creation."
  [link target]
  (try
    (fs/create-sym-link link target)
    true
    (catch java.io.IOException _ false)))

;; ---------------------------------------------------------------------------
;; Target resolution (--to and CLOGEM_RELEASE_DIR)

(deftest missing-target-is-refused
  (with-site
    (fn [_ site]
      (testing "neither --to nor CLOGEM_RELEASE_DIR"
        (let [[v _] (run-release site "--no-write")]
          (is (= 1 (ex-exit v)))
          (is (str/includes? (ex-msg v) "--to"))
          (is (str/includes? (ex-msg v) "CLOGEM_RELEASE_DIR"))))
      (testing "blank --to and whitespace CLOGEM_RELEASE_DIR"
        (binding [publish/*env* {"CLOGEM_RELEASE_DIR" "   "}]
          (let [[v _] (run-release site "--to" "  " "--no-write")]
            (is (= 1 (ex-exit v)))
            (is (str/includes? (ex-msg v) "--to")))))
      (testing "site.edn :build :out never substitutes for a release target"
        (spit (fs/file site "site.edn")
              (pr-str (assoc base-site-edn :build {:out "dist"})))
        (let [[v _] (run-release site "--no-write")]
          (is (= 1 (ex-exit v)))
          (is (str/includes? (ex-msg v) "CLOGEM_RELEASE_DIR")))))))

(deftest env-var-and-cli-precedence
  (with-site
    (fn [root site]
      (let [env-target (fs/path root "env-out")
            cli-target (fs/path root "cli-out")]
        (testing "CLOGEM_RELEASE_DIR works when --to is omitted"
          (binding [publish/*env* {"CLOGEM_RELEASE_DIR" (str env-target)}]
            (let [[v out] (run-release site "--no-write")]
              (is (map? v) (str out (ex-msg v)))
              (is (false? (:dry-run? v)))
              (is (pos? (:released v)))
              (is (= 0 (:cleared v)))
              (is (fs/exists? (fs/path env-target "index.html"))))))
        (testing "--to overrides CLOGEM_RELEASE_DIR"
          (binding [publish/*env* {"CLOGEM_RELEASE_DIR" (str env-target)}]
            (let [[v out] (run-release site "--to" (str cli-target) "--no-write")]
              (is (map? v) (str out (ex-msg v)))
              (is (= (str (publish/real-path cli-target)) (:target v)))
              (is (fs/exists? (fs/path cli-target "index.html"))))))))))

;; ---------------------------------------------------------------------------
;; Creating, clearing, overwriting, and stripping build metadata

(deftest creates-nonexistent-nested-target-and-releases-clean-site
  (with-site
    (fn [root site]
      (let [target (fs/path root "nested" "deep" "published")
            [v out] (run-release site "--to" (str target) "--no-write")]
        (is (map? v) (str out (ex-msg v)))
        (is (= (str (publish/real-path target)) (:target v)))
        (is (pos? (:released v)))
        (is (= 0 (:cleared v)))
        (is (false? (:dry-run? v)))
        (is (map? (:build v)))
        (is (fs/exists? (fs/path target "index.html")))
        (is (fs/exists? (fs/path target "pages" "rel001" "index.html")))
        (is (fs/exists? (fs/path target "clogem" "css" "theme.css")))
        (is (= "asset-payload" (slurp (fs/file target "assets" "note.txt"))))
        (is (not (fs/exists? (fs/path target config/out-marker)))
            ".clogem-output must never be copied into target")
        (is (re-find #"clogem-press: released \d+ file\(s\) \(cleared 0 existing item\(s\)\) → " out))))))

(deftest clears-existing-files-and-subdirs-and-overwrites-freshly
  (with-site
    (fn [root site]
      (let [target (fs/path root "existing-blog")]
        (fs/create-dirs (fs/path target "stale-dir" "nested"))
        (spit (fs/file target "stale-root.html") "old root")
        (spit (fs/file target ".stale-hidden") "old hidden")
        (spit (fs/file target "stale-dir" "nested" "old.html") "old nested")
        (spit (fs/file target "index.html") "VERY OLD INDEX")
        (let [[v out] (run-release site "--to" (str target) "--no-write")]
          (is (map? v) (str out (ex-msg v)))
          (is (= 4 (:cleared v)) "4 direct items cleared: stale-dir, stale-root.html, .stale-hidden, index.html")
          (is (pos? (:released v)))
          (is (not (fs/exists? (fs/path target "stale-root.html"))))
          (is (not (fs/exists? (fs/path target ".stale-hidden"))))
          (is (not (fs/exists? (fs/path target "stale-dir"))))
          (is (not= "VERY OLD INDEX" (slurp (fs/file target "index.html"))))
          (is (str/includes? (slurp (fs/file target "pages" "rel001" "index.html")) "Hello Release"))
          (is (not (fs/exists? (fs/path target config/out-marker))))
          (is (re-find #"clogem-press: released \d+ file\(s\) \(cleared 4 existing item\(s\)\) → " out)))))))

(deftest strips-build-metadata-including-pagefind-work-dirs
  (with-site
    (fn [root site]
      (let [target     (fs/path root "clean-pub")
            real-build cli/build]
        (with-redefs [cli/build (fn [bopts]
                                  (let [res (real-build bopts)
                                        out (:out bopts)]
                                    ;; Simulate leftover pagefind work dirs & a real pagefind bundle
                                    (fs/create-dirs (fs/path out ".pagefind-staging-1-2-3"))
                                    (spit (fs/file out ".pagefind-staging-1-2-3" "tmp.js") "tmp")
                                    (fs/create-dirs (fs/path out ".pagefind-prev-1-2-3"))
                                    (spit (fs/file out ".pagefind-prev-1-2-3" "old.js") "old")
                                    (fs/create-dirs (fs/path out ".pagefind-old-1-2-3"))
                                    (spit (fs/file out ".pagefind-old-1-2-3" "ret.js") "ret")
                                    (fs/create-dirs (fs/path out "pagefind"))
                                    (spit (fs/file out "pagefind" "pagefind.js") "live-bundle")
                                    res))]
          (let [[v out] (run-release site "--to" (str target) "--no-write")]
            (is (map? v) (str out (ex-msg v)))
            (is (not (fs/exists? (fs/path target config/out-marker))))
            (is (not (fs/exists? (fs/path target ".pagefind-staging-1-2-3"))))
            (is (not (fs/exists? (fs/path target ".pagefind-prev-1-2-3"))))
            (is (not (fs/exists? (fs/path target ".pagefind-old-1-2-3"))))
            (is (= "live-bundle" (slurp (fs/file target "pagefind" "pagefind.js")))
                "live pagefind/ index bundle IS preserved")))))))

;; ---------------------------------------------------------------------------
;; Failed build leaves target untouched & cleans up staging

(deftest failed-build-leaves-target-untouched
  (with-site
    (fn [root site]
      (let [target (fs/path root "live-blog")
            new-target (fs/path root "never-created")]
        (fs/create-dirs (fs/path target "sub"))
        (spit (fs/file target "index.html") "existing-production-index")
        (spit (fs/file target "sub" "keep.txt") "keep-me")
        (let [before (tree-snapshot target)]
          ;; Break YAML front matter in content
          (spit (fs/file site "content" "01.Guide" "02.broken.md")
                "---\ntitle: [unterminated\n---\n\nBroken YAML\n")
          (testing "existing target is completely untouched on content error"
            (let [[v _] (run-release site "--to" (str target) "--no-write")]
              (is (= 1 (ex-exit v)))
              (is (= before (tree-snapshot target)))))
          (testing "nonexistent target is not created on content error"
            (let [[v _] (run-release site "--to" (str new-target) "--no-write")]
              (is (= 1 (ex-exit v)))
              (is (not (fs/exists? new-target))))))))))

;; ---------------------------------------------------------------------------
;; --dry-run

(deftest dry-run-builds-and-reports-without-modifying-target
  (with-site
    (fn [root site]
      (testing "dry-run on nonexistent target does not create it"
        (let [target (fs/path root "dry-nonexistent")
              [v out] (run-release site "--to" (str target) "--dry-run" "--no-write")]
          (is (map? v) (str out (ex-msg v)))
          (is (true? (:dry-run? v)))
          (is (pos? (:released v)))
          (is (= 0 (:cleared v)))
          (is (not (fs/exists? target)))
          (is (str/includes? out "dry-run"))))
      (testing "dry-run on existing target leaves every file untouched"
        (let [target (fs/path root "dry-existing")]
          (fs/create-dirs (fs/path target "old"))
          (spit (fs/file target "old" "a.txt") "keep-a")
          (spit (fs/file target "root.html") "keep-root")
          (let [before  (tree-snapshot target)
                [v out] (run-release site "--to" (str target) "--dry-run" "--no-write")]
            (is (map? v) (str out (ex-msg v)))
            (is (true? (:dry-run? v)))
            (is (pos? (:released v)))
            (is (= 2 (:cleared v)))
            (is (= before (tree-snapshot target)))
            (is (re-find #"dry-run: would release \d+ file\(s\) \(would clear 2 existing item\(s\)\) → " out))))))))

;; ---------------------------------------------------------------------------
;; Forwarded build flags (--base, --no-write, --config-file, --no-search, --no-highlight)

(deftest forwarded-build-flags-work
  (with-site
    (assoc base-site-edn :content {:write-front-matter true})
    (fn [root site]
      ;; Write an article missing permalink & date so auto-fill WOULD touch it unless --no-write is forwarded
      (let [bare-md (fs/path site "content" "01.Guide" "02.bare.md")
            bare-src "---\ntitle: Bare Article\n---\n\nNeeds auto-fill.\n"]
        (spit (fs/file bare-md) bare-src)
        (testing "--no-write prevents mutating source files and --base rewrites emitted URLs"
          (let [target  (fs/path root "sub-release")
                [v out] (run-release site "--to" (str target) "--base" "/my-blog/" "--no-write" "--no-search" "--no-highlight")]
            (is (map? v) (str out (ex-msg v)))
            (is (= bare-src (slurp (fs/file bare-md))) "--no-write left source untouched")
            (is (not (fs/exists? (fs/path site "permalinks.edn"))) "--no-write wrote no ledger")
            (is (str/includes? (slurp (fs/file target "index.html")) "/my-blog/clogem/css/theme.css")
                "--base forwarded to build")))
        (testing "--config-file is forwarded properly"
          (spit (fs/file site "alt.edn")
                (pr-str (assoc-in base-site-edn [:site :title] "Alternate Config Title")))
          (let [target  (fs/path root "alt-release")
                [v out] (run-release site "--config-file" "alt.edn" "--to" (str target) "--no-write")]
            (is (map? v) (str out (ex-msg v)))
            (is (str/includes? (slurp (fs/file target "index.html")) "Alternate Config Title"))))))))

;; ---------------------------------------------------------------------------
;; Safety refusals (all must fail fast BEFORE building)

(deftest safety-refusals-fail-fast-before-building
  (with-site
    (assoc base-site-edn
           :content {:dir "content"
                     :assets-dir "assets"
                     :static-dir "public"
                     :permalinks-file "meta/permalinks.edn"
                     :write-front-matter false})
    (fn [root site]
      (fs/create-dirs (fs/path site "i18n"))
      (fs/create-dirs (fs/path site "overrides"))
      (fs/create-dirs (fs/path site "public"))
      (fs/create-dirs (fs/path site "meta"))
      (let [other-site  (fs/create-dirs (fs/path root "other-site"))
            git-dir     (fs/create-dirs (fs/path root "git-repo"))
            git-wt      (fs/create-dirs (fs/path root "git-worktree"))
            git-nested  (fs/create-dirs (fs/path root "has-nested-git"))
            plain-file  (fs/path root "not-a-dir.txt")
            fs-root     (.getRoot ^java.nio.file.Path (publish/real-path root))
            build-calls (atom 0)]
        (spit (fs/file other-site "site.edn") "{}")
        (fs/create-dirs (fs/path git-dir ".git"))
        (spit (fs/file git-wt ".git") "gitdir: ../.git/worktrees/wt\n")
        (fs/create-dirs (fs/path git-nested "sub" "repo" ".git"))
        (spit (fs/file plain-file) "file-content")
        (with-redefs [cli/build (fn [& _] (swap! build-calls inc) (throw (ex-info "should not build" {})))]
          (doseq [[label target pattern]
                  [["filesystem root"            fs-root                                   #"filesystem root"]
                   ["site-dir itself"            site                                      #"site directory itself"]
                   ["ancestor of site-dir"       root                                      #"contains the site directory"]
                   ["content/"                   (fs/path site "content")                  #"content directory"]
                   ["inside content/"            (fs/path site "content" "sub")            #"content directory"]
                   ["assets/"                    (fs/path site "assets")                   #"assets directory"]
                   ["inside assets/"             (fs/path site "assets" "img")             #"assets directory"]
                   ["i18n/"                      (fs/path site "i18n")                     #"i18n directory"]
                   ["overrides/"                 (fs/path site "overrides")                #"overrides directory"]
                   ["static-dir (public/)"       (fs/path site "public")                   #"static directory"]
                   ["inside static-dir"          (fs/path site "public" "deep")            #"static directory"]
                   ["permalinks-file subdir"     (fs/path site "meta")                     #"permalinks"]
                   ["dir containing site.edn"    other-site                                #"site\.edn"]
                   ["dir IS .git"                (fs/path git-dir ".git")                  #"\.git"]
                   ["inside .git"                (fs/path git-dir ".git" "hooks")          #"\.git"]
                   ["dir containing .git dir"    git-dir                                   #"\.git"]
                   ["dir containing .git file"   git-wt                                    #"\.git"]
                   ["dir with nested .git"       git-nested                                #"nested \.git"]
                   ["target is a regular file"   plain-file                                #"file, not a directory"]
                   ["target under regular file"  (fs/path plain-file "child")              #"not a directory"]]]
            (testing label
              (let [[v _] (run-release site "--to" (str target) "--no-write")]
                (is (= 1 (ex-exit v)) (str label ": expected exit 1, got " (pr-str v)))
                (is (re-find pattern (str (ex-msg v)))
                    (str label ": expected " pattern " in " (ex-msg v))))))
          (testing "symlink targets pointing to protected locations or files are refused"
            (let [sym-to-content (fs/path root "sym-content")
                  sym-to-file    (fs/path root "sym-file")
                  broken-sym     (fs/path root "broken-sym")]
              (when (try-sym-link! sym-to-content (fs/path site "content"))
                (let [[v1 _] (run-release site "--to" (str sym-to-content) "--no-write")
                      [v2 _] (run-release site "--to" (str (fs/path sym-to-content "nonexistent-sub")) "--no-write")]
                  (is (= 1 (ex-exit v1)))
                  (is (re-find #"content directory" (str (ex-msg v1))))
                  (is (= 1 (ex-exit v2)))
                  (is (re-find #"content directory" (str (ex-msg v2))))))
              (when (try-sym-link! sym-to-file plain-file)
                (let [[v _] (run-release site "--to" (str sym-to-file) "--no-write")]
                  (is (= 1 (ex-exit v)))
                  (is (re-find #"file, not a directory" (str (ex-msg v))))))
              (when (try-sym-link! broken-sym (fs/path root "does-not-exist"))
                (let [[v _] (run-release site "--to" (str broken-sym) "--no-write")]
                  (is (= 1 (ex-exit v)))
                  (is (re-find #"broken symbolic link" (str (ex-msg v))))))))
          (is (zero? @build-calls) "build must NEVER run when target is refused"))))))

;; ---------------------------------------------------------------------------
;; Symlink & Windows junction safety when clearing target

(deftest clearing-target-removes-symlinks-without-touching-external-targets
  (with-site
    (fn [root site]
      (let [ext-dir  (fs/create-dirs (fs/path root "external-precious"))
            ext-file (fs/path root "external-precious.txt")
            target   (fs/create-dirs (fs/path root "target-with-links"))]
        (spit (fs/file ext-dir "keep.txt") "do-not-delete-dir-contents")
        (spit (fs/file ext-file) "do-not-delete-file")
        (spit (fs/file target "old.html") "old")
        (fs/create-dirs (fs/path target "nested"))
        (let [sym-file-ok (try-sym-link! (fs/path target "link-file.txt") ext-file)
              sym-dir-ok  (try-sym-link! (fs/path target "link-dir") ext-dir)
              nested-ok   (try-sym-link! (fs/path target "nested" "nested-link-dir") ext-dir)
              junc-ok     (when (fs/windows?)
                            (let [j (fs/path target "win-junction")
                                  r (p/shell {:out :string :err :string :continue true}
                                             "cmd" "/c" "mklink" "/J" (str j) (str ext-dir))]
                              (zero? (:exit r))))]
          (let [[v out] (run-release site "--to" (str target) "--no-write")]
            (is (map? v) (str out (ex-msg v)))
            (is (fs/exists? (fs/path target "index.html")))
            (when sym-file-ok
              (is (not (fs/exists? (fs/path target "link-file.txt") {:nofollow-links true}))))
            (when sym-dir-ok
              (is (not (fs/exists? (fs/path target "link-dir") {:nofollow-links true}))))
            (when nested-ok
              (is (not (fs/exists? (fs/path target "nested") {:nofollow-links true}))))
            (when junc-ok
              (is (not (fs/exists? (fs/path target "win-junction") {:nofollow-links true}))))
            ;; External targets MUST remain 100% intact!
            (is (= "do-not-delete-file" (slurp (fs/file ext-file))))
            (is (= "do-not-delete-dir-contents" (slurp (fs/file ext-dir "keep.txt"))))))))))

(deftest broken-symlink-and-symlink-to-external-git-inside-target-are-handled-safely
  (with-site
    (fn [root site]
      (let [ext-git (fs/create-dirs (fs/path root "ext-repo"))
            target  (fs/create-dirs (fs/path root "target-mixed"))]
        (fs/create-dirs (fs/path ext-git ".git"))
        (spit (fs/file ext-git ".git" "HEAD") "ref: refs/heads/main\n")
        (spit (fs/file ext-git "README.md") "keep-repo")
        (let [broken-ok (try-sym-link! (fs/path target "dangling-link") (fs/path root "nowhere"))
              git-ok    (try-sym-link! (fs/path target "link-to-repo") ext-git)
              [v out]   (run-release site "--to" (str target) "--no-write")]
          (is (map? v) (str out (ex-msg v)))
          (when broken-ok
            (is (not (fs/exists? (fs/path target "dangling-link") {:nofollow-links true}))))
          (when git-ok
            (is (not (fs/exists? (fs/path target "link-to-repo") {:nofollow-links true})))
            (is (= "keep-repo" (slurp (fs/file ext-git "README.md"))))
            (is (fs/exists? (fs/path ext-git ".git" "HEAD")))))))))

(deftest static-files-idempotent-rerelease-and-staging-cleanup
  (with-site
    (assoc base-site-edn
           :content {:dir "docs"
                     :assets-dir "assets"
                     :static-dir "public"
                     :write-front-matter false})
    (fn [root site]
      ;; Move content into custom :content :dir ("docs") and add static files
      (fs/move (fs/path site "content") (fs/path site "docs"))
      (fs/create-dirs (fs/path site "public"))
      (spit (fs/file site "public" "CNAME") "blog.example.test\n")
      (spit (fs/file site "public" ".nojekyll") "")
      (testing "custom :content :dir is refused (and case-insensitively on Windows)"
        (let [[v1 _] (run-release site "--to" (str (fs/path site "docs")) "--no-write")]
          (is (= 1 (ex-exit v1)))
          (is (re-find #"content directory" (str (ex-msg v1)))))
        (when (fs/windows?)
          (let [[v2 _] (run-release site "--to" (str (fs/path site "OVERRIDES")) "--no-write")]
            (is (= 1 (ex-exit v2)))
            (is (re-find #"overrides directory" (str (ex-msg v2)))))))
      (testing "repeated release publishes static files cleanly and cleans up staging"
        (let [target    (fs/path root "published")
              stagings  (atom [])
              real-mk   fs/create-temp-dir]
          (with-redefs [fs/create-temp-dir (fn [opts]
                                             (let [d (real-mk opts)]
                                               (swap! stagings conj d)
                                               d))]
            (let [[v1 out1] (run-release site "--to" (str target) "--no-write")]
              (is (map? v1) (str out1 (ex-msg v1)))
              (is (= "blog.example.test\n" (slurp (fs/file target "CNAME"))))
              (is (fs/exists? (fs/path target ".nojekyll")))
              (is (not (fs/exists? (fs/path target config/out-marker)))))
            ;; Re-releasing over the previously released target clears and replaces cleanly
            (let [[v2 out2] (run-release site "--to" (str target) "--no-write")]
              (is (map? v2) (str out2 (ex-msg v2)))
              (is (pos? (:cleared v2)))
              (is (= "blog.example.test\n" (slurp (fs/file target "CNAME")))))
            (is (= 2 (count @stagings)))
            (doseq [s @stagings]
              (is (not (fs/exists? s {:nofollow-links true}))
                  (str "staging dir must be cleaned up: " s)))))))))

(deftest symlink-target-pointing-to-valid-directory-publishes-cleanly
  (with-site
    (fn [root site]
      (let [real-target (fs/create-dirs (fs/path root "real-blog"))
            link-target (fs/path root "blog-link")]
        (spit (fs/file real-target "old.txt") "stale")
        (when (try-sym-link! link-target real-target)
          (let [[v out] (run-release site "--to" (str link-target) "--no-write")]
            (is (map? v) (str out (ex-msg v)))
            (is (= (str (publish/real-path real-target)) (:target v)))
            (is (= 1 (:cleared v)))
            (is (fs/sym-link? link-target) "the symlink to target itself stays intact")
            (is (not (fs/exists? (fs/path real-target "old.txt"))))
            (is (fs/exists? (fs/path real-target "index.html")))))))))

;; ---------------------------------------------------------------------------
;; Transient I/O lock retries (Windows / OneDrive resilience)

(deftest transient-io-locks-are-retried-and-persistent-locks-fail-cleanly
  (let [pauses (atom [])]
    (binding [publish/*retry-backoff-ms* [1 2 3]]
      (with-redefs [publish/pause! (fn [ms] (swap! pauses conj ms))]
        (testing "succeeds when transient lock clears on retry"
          (reset! pauses [])
          (let [attempts (atom 0)
                res (#'publish/with-io-retry "delete" "C:\\fake\\locked.html"
                      #(if (< (swap! attempts inc) 3)
                         (throw (java.io.IOException. "being used by another process"))
                         :ok))]
            (is (= :ok res))
            (is (= 3 @attempts))
            (is (= [1 2] @pauses))))
        (testing "throws exit 1 naming locked path when retries are exhausted"
          (reset! pauses [])
          (let [e (try
                    (#'publish/with-io-retry "delete" "D:\\sync\\locked.html"
                      #(throw (java.io.IOException. "Access is denied")))
                    nil
                    (catch clojure.lang.ExceptionInfo ex ex))]
            (is (= 1 (ex-exit e)))
            (is (= [1 2 3] @pauses))
            (is (str/includes? (ex-msg e) "D:\\sync\\locked.html"))
            (is (str/includes? (ex-msg e) "Access is denied"))))))))

;; ---------------------------------------------------------------------------
;; CLI integration (--help, unknown options, missing --to value, bb task)

(def ^:private internal-reference
  #"\b(?:P\d+-)?[A-F]\d*[a-z]?\.\d+\b|(?i)\bround \d|\bitem \d|§\s*\d")

(deftest cli-help-and-unknown-options
  (testing "--help prints clean usage without internal references and does not require --to"
    (let [help (cli/help-text #'cli/release)]
      (is (str/includes? help "Usage: bb release [options]"))
      (is (str/includes? help "--to"))
      (is (str/includes? help "--dry-run"))
      (is (str/includes? help "--no-write"))
      (is (str/includes? help "--base"))
      (is (not (re-find internal-reference help)) help))
    (with-site
      (fn [_ site]
        (let [[v out] (run-release site "--help")]
          (is (nil? v))
          (is (str/includes? out "Usage: bb release [options]")))
        (let [[v out] (run-release site "-h")]
          (is (nil? v))
          (is (str/includes? out "Usage: bb release [options]"))))))
  (testing "unknown options warn cleanly on stderr while release still succeeds"
    (with-site
      (fn [root site]
        (let [target  (fs/path root "warn-out")
              [v out] (run-release site "--to" (str target) "--no-write" "--bogus-flag")]
          (is (map? v) (str out (ex-msg v)))
          (is (str/includes? out "clogem-press: bb release: unknown option --bogus-flag (ignored)"))
          (is (fs/exists? (fs/path target "index.html")))))))
  (testing "missing value for --to fails cleanly via option-error"
    (let [e (try (parse-release ["--to"])
                 nil
                 (catch clojure.lang.ExceptionInfo ex ex))]
      (is (= 1 (ex-exit e)))
      (is (str/includes? (ex-msg e) "--to")))))

(deftest bb-edn-release-task-end-to-end
  (with-site
    (fn [root site]
      (let [bb     (or (-> (java.lang.ProcessHandle/current) .info .command (.orElse nil)) "bb")
            bb-edn (str (fs/absolutize "bb.edn"))
            target (fs/path root "bb-released")]
        (testing "bb release --help exits 0"
          (let [r (p/shell {:dir (str site) :out :string :err :string :continue true}
                           bb "--config" bb-edn "release" "--help")]
            (is (zero? (:exit r)) (str (:out r) (:err r)))
            (is (str/includes? (:out r) "Usage: bb release [options]"))))
        (testing "bb release --to <target> --no-write --no-search --no-highlight publishes site"
          (let [r (p/shell {:dir (str site) :out :string :err :string :continue true}
                           bb "--config" bb-edn "release" "--to" (str target)
                           "--no-write" "--no-search" "--no-highlight")]
            (is (zero? (:exit r)) (str (:out r) (:err r)))
            (is (fs/exists? (fs/path target "index.html")))
            (is (not (fs/exists? (fs/path target config/out-marker))))
            (is (re-find #"clogem-press: released \d+ file\(s\)" (:out r)))))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.write-test
  "Build robustness and speed (Phase 4 Task A, D-P4-11) and cache-busting
  (D-P4-7), end to end over a copy of `test/examples/demo-site`.

  The robustness case is the pre-flight's reproduction: a good build, then an
  edited article, a deleted zh-Hant variant, a new article and a renamed site
  title, with one page in the middle of the render throwing. 0.2.0 left a
  mixed dist/ — 150 new pages and 86 old, the new title on some pages only,
  the deleted variant still served, the old feed and sitemap — and exited
  non-zero. Now dist/ (and the ledger) must be byte-for-byte what the good
  build left."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.assets :as assets]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.fake-tools :as fake]
            [clogem.render :as render]
            [clogem.search :as search]
            [clogem.theme-ops :as theme-ops]
            [clogem.theme.page :as page]
            [clogem.util :as u]))

(def demo "test/examples/demo-site")

(defn- with-demo-copy
  "Copy the demo site to a temp directory and call (f dir out) with
  `search/*env*` empty (so CI's CLOGEM_PAGEFIND is not used) and search off."
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-write"})]
    (try
      (fs/copy-tree demo dir)
      ;; a local `bb build` of the demo leaves dist/ (gitignored) behind;
      ;; the copy starts without any build output
      (doseq [d (fs/list-dir dir)
              :when (str/starts-with? (str (fs/file-name d)) "dist")]
        (fs/delete-tree d))
      (binding [diag/*sink* (atom [])
                search/*env* {}]
        (f dir (fs/path dir "dist")))
      (finally (fs/delete-tree dir)))))

(defn- build!
  "`cli/build` with search off; returns what it printed."
  [dir & [extra]]
  (with-out-str (cli/build (merge {:site-dir (str dir) :no-search true} extra))))

(defn- tree-hash
  "{relative path → sha256} of every regular file under `dir` (links are
  recorded as links), so two snapshots compare equal iff the trees do."
  [dir]
  (into (sorted-map)
        (for [p (fs/glob dir "**" {:hidden true :follow-links false})
              :when (or (fs/regular-file? p {:nofollow-links true}) (fs/sym-link? p))]
          [(str (fs/relativize dir p))
           (if (fs/sym-link? p)
             (str "link → " (fs/read-link p))
             (search/sha256-hex p))])))

(defn- age!
  "Set `p`'s mtime an hour back: older than any live build's temp file."
  [p]
  (fs/set-last-modified-time p (java.nio.file.attribute.FileTime/fromMillis
                                (- (System/currentTimeMillis) (* 60 60 1000)))))

(defn- written-counts
  "[written unchanged] from a build's summary line."
  [printed]
  (when-let [[_ w u] (re-find #"→ \S+ \((\d+) written, (\d+) unchanged\)" printed)]
    [(parse-long w) (parse-long u)]))

(deftest a-render-failure-leaves-dist-and-the-ledger-untouched
  (with-demo-copy
    (fn [dir out]
      (build! dir)
      (spit (fs/file out "CNAME") "docs.example")
      (spit (fs/file out ".nojekyll") "")
      (let [before        (tree-hash out)
            ledger        (fs/path dir "permalinks.edn")
            ledger-before (slurp (fs/file ledger))
            content       (fs/path dir "content")]
        (is (< 200 (count (filter #(str/ends-with? % "index.html") (keys before)))))
        ;; the pre-flight's edits: one edited article, one deleted zh-Hant
        ;; variant, one new article, a renamed site title
        (spit (fs/file content "01.Guide" "10.Basics" "01.getting-started.md") "\n\nAn edit.\n" :append true)
        (fs/delete (fs/path content "01.Guide" "10.Basics" "02.conventions.zh-Hant.md"))
        (spit (fs/file content "01.Guide" "10.Basics" "05.brand-new.md")
              "---\ntitle: Brand new\n---\n\nNew.\n")
        (spit (fs/file dir "site.edn")
              (str/replace (slurp (fs/file dir "site.edn")) "\"clogem-press demo\"" "\"Renamed demo\""))
        ;; … and the article rendered somewhere in the middle throws
        (let [calls (atom 0)
              real  page/article
              e     (with-redefs [page/article (fn [& args]
                                                 (if (= 6 (swap! calls inc))
                                                   (throw (AssertionError. "boom"))
                                                   (apply real args)))]
                      (try (build! dir) nil
                           (catch clojure.lang.ExceptionInfo e e)))]
          (is (some? e) "the build fails")
          (is (= 1 (:babashka/exit (ex-data e))) "non-zero exit, even for an Error rather than an Exception")
          (is (re-find #"could not render /\S*: boom" (str (ex-message e))) (ex-message e))
          (is (<= 6 @calls) "the sixth article page threw"))
        (is (= before (tree-hash out)) "dist/ is exactly what the good build left")
        (is (= ledger-before (slurp (fs/file ledger))) "and so is the ledger")
        (testing "with the fault gone, the same edits build, and the deleted variant's page goes"
          (let [printed (build! dir)]
            (is (re-find #"removed 1 stale page from" printed) printed)
            (is (not (fs/exists? (fs/path out "zh-Hant" "pages" "643259" "index.html"))))
            (is (str/includes? (slurp (fs/file out "index.html")) "Renamed demo"))
            (is (= "docs.example" (slurp (fs/file out "CNAME"))) "a file the build did not write stays")
            (is (fs/exists? (fs/path out ".nojekyll")))))))))

(deftest a-rebuild-with-no-change-writes-nothing
  (with-demo-copy
    (fn [dir out]
      (let [first-run (build! dir {:no-write true})
            [w u]     (written-counts first-run)]
        (is (pos? w) first-run)
        (is (zero? u) first-run)
        (spit (fs/file out "CNAME") "docs.example")
        (spit (fs/file out ".nojekyll") "")
        (let [mtimes   (into {} (for [p (fs/glob out "**")] [(str p) (fs/last-modified-time p)]))
              second-run (build! dir {:no-write true})]
          (is (re-find #"^clogem-press: \d+ pages \(\d+ articles, \d+ variants\) → \S+ \(0 written, \d+ unchanged\)$"
                       (last (str/split-lines second-run)))
              "the summary line keeps its 0.2.0 start and adds the counts")
          (is (= [0 w] (written-counts second-run)) second-run)
          (is (= mtimes (into {} (for [p (fs/glob out "**")] [(str p) (fs/last-modified-time p)])))
              "not a single file was touched")
          (is (= "docs.example" (slurp (fs/file out "CNAME"))))
          (is (fs/exists? (fs/path out ".nojekyll"))))
        (testing "a temp file a killed build left behind is cleared; a changed file is rewritten"
          (spit (fs/file out "index.html.clogem-tmp-123") "half")
          (spit (fs/file out ".index.html.clogem-tmp-456") "half")
          ;; legacy names carry no PID: only their age marks them abandoned
          (doseq [f ["index.html.clogem-tmp-123" ".index.html.clogem-tmp-456"]]
            (age! (fs/path out f)))
          (spit (fs/file out "index.html") "tampered")
          (let [[w2 _] (written-counts (build! dir {:no-write true}))]
            (is (= 1 w2))
            (is (str/starts-with? (slurp (fs/file out "index.html")) "<!DOCTYPE html>"))
            (is (not (fs/exists? (fs/path out "index.html.clogem-tmp-123"))))
            (is (not (fs/exists? (fs/path out ".index.html.clogem-tmp-456"))))))))))

(defn- render-with-jobs
  "The site at `dir` rendered in memory with `n` render workers:
  [{file → bytes} ds]."
  [dir n]
  (let [cfg (first (diag/collecting
                    (config/load-config (str dir) nil {:content {:write-front-matter false}})))
        [m _] (diag/collecting (cli/analyse cfg))
        [r ds] (with-redefs [render/jobs (constantly n)]
                 (diag/collecting (render/render-site cfg m)))]
    [(into (sorted-map) (for [{:keys [file bytes source]} (:outputs r)]
                          [(str file) (vec (or bytes (fs/read-all-bytes source)))]))
     ds]))

(deftest one-worker-and-many-render-the-same-bytes-and-diagnostics
  (with-demo-copy
    (fn [dir _]
      ;; render-time findings in several files, so the order is tested
      (doseq [[f body] [["01.Guide/10.Basics/07.dead.md" "Links to [nowhere](./missing.md).\n\n::: nonsense\nx\n:::\n"]
                        ["01.Guide/20.Advanced/08.dead.md" "See [gone](../nope.md) and [also](./nope2.md).\n"]
                        ["_posts/2026-09-01-dead.md" "::: unknownbox\ny\n:::\n"]]]
        (spit (fs/file dir "content" f)
              (str "---\ntitle: " (fs/file-name f) "\npermalink: /pages/" (format "%06x" (bit-and (hash f) 0xffffff)) "/\n---\n\n" body)))
      (let [[one ds1]  (render-with-jobs dir 1)
            [many dsn] (render-with-jobs dir 4)]
        (is (< 200 (count one)))
        (is (= (keys one) (keys many)))
        (is (= [] (remove #(= (get one %) (get many %)) (keys one))) "byte-identical")
        (is (<= 3 (count ds1)) (pr-str ds1))
        (is (= ds1 dsn) "the same diagnostics, in the same order")
        (is (= ds1 (diag/sorted ds1)) "sorted: severity, file, line, message")))))

(deftest jobs-defaults-and-overrides
  (when-not (System/getenv render/jobs-env)
    (is (= (.availableProcessors (Runtime/getRuntime)) (render/jobs))))
  (testing "render-pages: an exception names its page, and nothing else is lost"
    (let [pages {"/a/" (fn [] [:p "a"]) "/b/" (fn [] (throw (ex-info "nope" {:x 1}))) "/c/" (fn [] [:p "c"])}]
      (doseq [n [1 3]]
        (let [e (try (render/render-pages pages n) nil (catch clojure.lang.ExceptionInfo e e))]
          (is (= "could not render /b/: nope" (ex-message e)) n)
          (is (= {:x 1 :babashka/exit 1 :clogem/uri "/b/"} (ex-data e)) n)))))
  (testing "pages come back sorted by URI with their diagnostics"
    (let [pages (into {} (for [i (range 20)]
                           [(format "/p%02d/" i) (fn [] (diag/warn! (format "f%02d.md" (- 19 i)) "w") [:p i])]))
          [rs ds] (render/render-pages pages 4)]
      (is (= (sort (keys pages)) (map first rs)))
      (is (= (map #(format "f%02d.md" %) (range 20)) (map :path ds))))))

;; ---------------------------------------------------------------------------
;; Cache-busting (D-P4-7)

(defn- version-refs
  "Every `<path>?v=<v>` in the HTML and CSS under `out`, as [file path v]:
  `href`/`src` attributes and CSS `url()`s alike."
  [out]
  (for [f (concat (fs/glob out "**.html") (fs/glob out "**.css"))
        :let [s (slurp (fs/file f))]
        [_ p1 v1 p2 v2] (re-seq #"(?:href|src)=\"([^\"?]+)\?v=([^\"&#]+)\"|url\(\"?([^\"?)]+)\?v=([^\")]+)\"?\)" s)
        :let [path (or p1 p2) v (or v1 v2)]
        :when path]
    [f path v]))

(defn- ref-file
  "The file under `out` that `path`, referenced from file `f`, names: an
  absolute path from the out root, a relative one from `f`'s directory."
  [out f path]
  (if (str/starts-with? path "/")
    (fs/path out (str/replace path #"^/" ""))
    (fs/normalize (fs/path (fs/parent f) path))))

(defn- check-fingerprints!
  "Every `?v=` under `out` names the bytes of its file; returns the refs."
  [out]
  (let [refs (version-refs out)]
    (doseq [[f path v] refs
            :let [file (ref-file out f path)
                  rel  (str/replace (str (fs/relativize out file)) "\\" "/")]]
      (if (str/starts-with? rel "pagefind/")
        (is (= "1.5.2" v) path)
        (is (= (subs (search/sha256-hex file) 0 8) v) (str f ": " path))))
    (is (every? (fn [[f path]]
                  (if (str/starts-with? path "/")
                    (re-find #"^/(clogem|pagefind)/" path)
                    (str/starts-with? (str/replace (str (fs/relativize out (ref-file out f path))) "\\" "/")
                                      "clogem/")))
                refs)
        "only theme and Pagefind URLs are versioned")
    refs))

(deftest every-fingerprint-names-the-bytes-of-its-file
  (with-demo-copy
    (fn [dir out]
      (binding [search/*env* {"CLOGEM_PAGEFIND" (fake/fake-pagefind! (fs/path dir "bin"))}]
        (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
      ;; the Pagefind UI files are written by Pagefind, not by this build,
      ;; and carry its pinned version instead
      (let [refs (check-fingerprints! out)]
        (is (seq refs))
        (testing "and the theme files the head links all carry one"
          (let [h (slurp (fs/file out "pages" "643259" "index.html"))]
            (is (empty? (re-seq #"(?:href|src)=\"/clogem/[^\"?]+\"" h)))
            (is (str/includes? h "bundle-path=\"/pagefind/\"") "the bundle directory itself is not versioned")))
        (is (not-any? #(str/ends-with? (str (first %)) ".css") refs)
            "the demo ships no stylesheet with url()s: :fonts :system"))
      (testing "with the Tamil font self-hosted, the stylesheet's url()s are checked too"
        (let [f   (fs/file dir "site.edn")
              edn (clojure.edn/read-string (slurp f))]
          (spit f (pr-str (assoc-in edn [:theme :fonts :tamil] :self-hosted))))
        (with-out-str (cli/build {:site-dir (str dir) :no-write true :no-search true}))
        (let [css-refs (filter #(str/ends-with? (str (first %)) ".css") (check-fingerprints! out))]
          (is (= #{"noto-sans-tamil-400.woff2" "noto-sans-tamil-700.woff2"} (set (map second css-refs)))
              (pr-str css-refs)))))))

(deftest our-css-versions-its-own-url-references
  (let [cfg (first (diag/collecting (config/load-config demo nil {:theme {:fonts {:tamil :self-hosted}}})))
        fs* (assets/files cfg)
        css (String. ^bytes (get fs* "fonts/tamil.css") "UTF-8")]
    (doseq [w ["noto-sans-tamil-400.woff2" "noto-sans-tamil-700.woff2"]]
      (is (str/includes? css (str "url(\"" w "?v=" (assets/fingerprint (get fs* (str "fonts/" w))) "\")")) w))
    (is (= (assets/version (assoc cfg :clogem/asset-versions (assets/versions fs*)) "fonts/tamil.css")
           (assets/fingerprint (.getBytes css "UTF-8")))
        "the stylesheet's own fingerprint is of its rewritten bytes")
    (is (= "a{b:url(data:x)} c{d:url(\"/abs.png\")} e{f:url(x.png?v=1)}"
           (#'assets/rewrite-css "a{b:url(data:x)} c{d:url(\"/abs.png\")} e{f:url(x.png?v=1)}" "fonts" (constantly "zz")))
        "data:, absolute and already-versioned URLs are left alone")))

(deftest css-url-versions-do-not-depend-on-the-path-separator
  ;; Windows stringifies a path with `\`; the keys are `/`-separated (F6)
  (let [real fs/normalize
        vs   {"fonts/a.woff2" "11111111" "b.png" "22222222"}]
    (with-redefs [fs/normalize (fn [p] (str/replace (str (real p)) "/" "\\"))]
      (is (= "x{src:url(\"a.woff2?v=11111111\")} y{u:url(../b.png?v=22222222)}"
             (#'assets/rewrite-css "x{src:url(\"a.woff2\")} y{u:url(../b.png)}" "fonts" vs))))))

(deftest the-version-is-stripped-back-to-the-0-2-0-bytes
  (testing "assets/strip-versions undoes exactly what this build adds"
    (is (= "<link href=\"/clogem/css/theme.css\" /><script src=\"/pagefind/pagefind-component-ui.js\">"
           (assets/strip-versions
            "<link href=\"/clogem/css/theme.css?v=0123abcd\" /><script src=\"/pagefind/pagefind-component-ui.js?v=1.5.2\">")))))

;; ---------------------------------------------------------------------------
;; Byte-identity with 0.2.0, modulo `?v=` (opt-in)

(def ^:private reference-rev-env
  "Set to a git revision (e.g. 03249b7, release 0.2.0) to compare the demo's
  `dist/` against that revision's, with every `?v=` stripped. Opt-in: the
  comparison holds only until a later change alters the output on purpose,
  and CI's shallow checkout has no history to compare against."
  "CLOGEM_COMPARE_REV")

(defn- build-demo-at!
  "Build the demo with the generator at `gen-dir` into `out` (search off,
  read-only), as a subprocess so the two generators never share a JVM."
  [gen-dir out]
  (let [demo-dir (let [p (fs/path gen-dir "test" "examples" "demo-site")]
                   (if (fs/exists? p) p (fs/path gen-dir "examples" "demo-site")))]
    (p/shell {:dir (str demo-dir) :out :string :err :string}
             (str (or (some-> (java.lang.ProcessHandle/current) .info .command (.orElse nil)) "bb"))
             "--config" (str (fs/path gen-dir "bb.edn"))
             "build" "--no-write" "--no-search" "--out" (str out))))

(deftest stripping-versions-gives-the-reference-build
  (if-let [rev (System/getenv reference-rev-env)]
    (let [tmp (fs/create-temp-dir {:prefix "clogem-ref"})
          wt  (fs/path tmp "ref")]
      (try
        (p/shell {:out :string :err :string} "git" "worktree" "add" "--detach" (str wt) rev)
        (build-demo-at! wt (fs/path tmp "ref-dist"))
        (build-demo-at! (fs/absolutize ".") (fs/path tmp "new-dist"))
        (let [a (fs/path tmp "ref-dist") b (fs/path tmp "new-dist")
              ra (set (map #(str (fs/relativize a %)) (filter fs/regular-file? (fs/glob a "**"))))
              rb (set (map #(str (fs/relativize b %)) (filter fs/regular-file? (fs/glob b "**"))))
              diffs (for [r (sort ra)
                          :let [x (fs/read-all-bytes (fs/path a r))
                                y (fs/read-all-bytes (fs/path b r))]
                          :when (not (if (re-find #"\.(html|css)$" r)
                                       (= (String. ^bytes x "UTF-8")
                                          (assets/strip-versions (String. ^bytes y "UTF-8")))
                                       (java.util.Arrays/equals ^bytes x ^bytes y)))]
                      r)]
          (println (format "stripping-versions-gives-the-reference-build: %d files compared against %s"
                           (count ra) rev))
          (is (= ra rb) "the same files")
          (is (empty? diffs) (pr-str (take 5 diffs))))
        (finally
          (p/shell {:out :string :err :string :continue true} "git" "worktree" "remove" "--force" (str wt))
          (fs/delete-tree tmp))))
    (println (str "stripping-versions-gives-the-reference-build: skipped — " reference-rev-env " is not set"))))

;; ---------------------------------------------------------------------------
;; Fix round P4-A.1: the write path

(defn- write!
  "Write `outputs` ({:file :bytes}) into `out` the way a build does."
  [out outputs]
  (render/write-site! {:outputs (vec outputs) :out (str out)}))

(defn- out-of [file s] {:file file :bytes (.getBytes ^String s "UTF-8")})

(defn- temp-files
  "Every file under `dir` whose name carries the temp marker."
  [dir]
  (for [p (fs/glob dir "**" {:hidden true :follow-links false})
        :when (str/includes? (str (fs/file-name p)) ".clogem-tmp-")]
    (str p)))

(defn- dead-pid
  "The PID of a process that has already exited."
  []
  (let [proc (p/process (if (fs/windows?) ["cmd" "/c" "exit" "0"] ["true"]))]
    @proc
    (.pid ^Process (:proc proc))))

(defn- with-temp-dir [f]
  (let [d (fs/create-temp-dir {:prefix "clogem-wp"})]
    (try (binding [diag/*sink* (atom [])] (f d))
         (finally (fs/delete-tree d)))))

(deftest an-unreadable-site-asset-leaves-dist-untouched
  (with-demo-copy
    (fn [dir out]
      (build! dir)
      (let [before        (tree-hash out)
            ledger        (fs/path dir "permalinks.edn")
            ledger-before (slurp (fs/file ledger))
            boom          (fs/path dir "assets" "zz-boom.bin")
            real          fs/read-all-bytes]
        (spit (fs/file boom) "unreadable")
        (spit (fs/file dir "site.edn")
              (str/replace (slurp (fs/file dir "site.edn")) "\"clogem-press demo\"" "\"Renamed demo\""))
        ;; a new article: a build that got as far as the ledger would add it
        (spit (fs/file dir "content" "01.Guide" "10.Basics" "05.brand-new.md")
              "---\ntitle: Brand new\n---\n\nNew.\n")
        (let [e (with-redefs [fs/read-all-bytes
                              (fn [p & more]
                                (if (= "zz-boom.bin" (str (fs/file-name p)))
                                  (throw (java.io.IOException. "Permission denied"))
                                  (apply real p more)))]
                  (try (build! dir) nil (catch Exception e e)))]
          (is (some? e) "the build fails")
          (is (= 1 (:babashka/exit (ex-data e))))
          (is (re-find #"zz-boom\.bin" (str (ex-message e))) (ex-message e)))
        (is (= before (tree-hash out)) "dist/ is exactly what the good build left")
        (is (= ledger-before (slurp (fs/file ledger))) "and so is the ledger")))))

(deftest long-file-names-write-and-leave-no-temp-file
  (with-temp-dir
    (fn [d]
      (let [out   (fs/path d "out")
            names (concat (for [n [230 240 255]]
                            (str (apply str (repeat (- n 4) "a")) ".png"))
                          [(str (apply str (repeat 76 "图")) ".png")])]
        (is (= [230 240 255 232] (map #(alength (.getBytes ^String % "UTF-8")) names)))
        (let [{:keys [written]} (write! out (for [n names] (out-of (fs/path out "assets" n) n)))]
          (is (= 4 written)))
        (doseq [n names]
          (is (= n (slurp (fs/file out "assets" n))) (str (count n) " chars")))
        (is (empty? (temp-files out)))))))

(deftest a-directory-where-a-file-now-belongs-fails-the-build
  (with-temp-dir
    (fn [d]
      (let [out    (fs/path d "out")
            blocker (fs/path out "assets" "docs")
            readme (fs/path blocker "readme.txt")]
        (fs/create-dirs blocker)
        (spit (fs/file readme) "kept")
        ;; an earlier build's output directory (P4-D.3 item 1)
        (config/mark-out-dir! out)
        (dotimes [_ 2]
          (let [e (try (write! out [(out-of (fs/path out "a.txt") "a")
                                    (out-of blocker "now a file")])
                       nil
                       (catch clojure.lang.ExceptionInfo e e))]
            (is (some? e) "it fails rather than reporting the file written")
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (str (ex-message e)) (str (fs/path "assets" "docs"))) (ex-message e))
            (is (re-find #"clean" (str (ex-message e))) (ex-message e))))
        (is (empty? (temp-files out)) "no temp file is left behind, however often it runs")
        (is (= "kept" (slurp (fs/file readme))))
        (is (= ["readme.txt"] (map #(str (fs/file-name %)) (fs/list-dir blocker))))
        (is (not (fs/exists? (fs/path out "a.txt"))) "checked before anything is written")))))

(deftest abandoned-temp-files-are-swept-live-ones-kept
  (with-temp-dir
    (fn [d]
      (let [out   (fs/path d "out")
            gone  (fs/path out "pages" "gone")
            dead  (dead-pid)
            live  (.pid (java.lang.ProcessHandle/current))
            plant (fn [p & [old?]]
                    (fs/create-dirs (fs/parent p))
                    (spit (fs/file p) "half")
                    (when old? (age! p))
                    p)]
        (write! out [(out-of (fs/path out "index.html") "home")
                     (out-of (fs/path gone "index.html") "a deleted article")])
        (let [abandoned-old  (plant (fs/path gone (str ".clogem-tmp-" dead "-1")) true)
              abandoned-dead (plant (fs/path out "assets" (str ".clogem-tmp-" dead "-2")))
              legacy-old     (plant (fs/path out ".index.html.clogem-tmp-99") true)
              live-fresh     (plant (fs/path out (str ".clogem-tmp-" live "-3")))
              legacy-fresh   (plant (fs/path out ".x.clogem-tmp-98"))
              elsewhere      (fs/path d "elsewhere")
              linked         (plant (fs/path elsewhere (str ".clogem-tmp-" dead "-4")) true)]
          (spit (fs/file out "CNAME") "docs.example")
          (spit (fs/file out ".nojekyll") "")
          (fs/create-sym-link (fs/path out "linked") elsewhere)
          ;; the next build no longer writes pages/gone/
          (write! out [(out-of (fs/path out "index.html") "home")])
          (is (not (fs/exists? abandoned-old)) "old, dead PID, in a directory no longer written")
          (is (not (fs/exists? gone)) "and that directory goes with the stale page")
          (is (not (fs/exists? abandoned-dead)) "fresh but its build is dead")
          (is (not (fs/exists? legacy-old)) "a legacy name, old")
          (is (fs/exists? live-fresh) "a live build's in-flight temp file stays")
          (is (fs/exists? legacy-fresh) "a fresh legacy name stays: it could still be in flight")
          (is (fs/exists? linked) "never through a link")
          (is (= "docs.example" (slurp (fs/file out "CNAME"))))
          (is (fs/exists? (fs/path out ".nojekyll"))))))))

(deftest concurrent-writes-into-one-out-dir-never-throw
  ;; `bb dev` and `bb build` into one dist/: each build's sweep used to
  ;; delete the other's in-flight temp files (NoSuchFileException). Two
  ;; writers, each writing 20 times over, keep their sweeps and writes
  ;; interleaved; three such runs.
  (dotimes [run 3]
    (with-temp-dir
      (fn [d]
        (let [out     (fs/path d "out")
              outputs (fn [tag r]
                        (for [i (range 40)]
                          (out-of (fs/path out (str "d" (mod i 4)) (str "f" i ".txt"))
                                  (str tag r (apply str (repeat 500 (str i)))))))
              worker  (fn [tag]
                        (future
                          (try (binding [diag/*sink* (atom [])]
                                 (dotimes [r 20] (write! out (outputs tag r))))
                               nil
                               (catch Throwable t t))))]
          (is (= [nil nil] (mapv deref [(worker "a") (worker "b")])) (str "run " run))
          (is (empty? (temp-files out))))))))

(deftest the-exact-name-of-a-directory-entry-decides-same-bytes
  (is (render/exact-entry? #{"logo.png"} (fs/path "x" "logo.png")))
  (is (not (render/exact-entry? #{"Logo.PNG"} (fs/path "x" "logo.png")))
      "a case-insensitive file system's match on Logo.PNG is not logo.png")
  (is (not (render/exact-entry? #{} (fs/path "x" "logo.png")))))

(defn- case-insensitive-fs?
  "Does the file system under `d` resolve a name in another case?"
  [d]
  (let [f (fs/path d "CaseProbe")]
    (spit (fs/file f) "")
    (try (fs/exists? (fs/path d "caseprobe"))
         (finally (fs/delete f)))))

(deftest a-case-only-rename-is-written-on-a-case-insensitive-fs
  (with-temp-dir
    (fn [d]
      (if-not (case-insensitive-fs? d)
        (println "a-case-only-rename-is-written-on-a-case-insensitive-fs: skipped — this file system is case-sensitive")
        (let [out (fs/path d "out")]
          (write! out [(out-of (fs/path out "assets" "Logo.PNG") "png")])
          (write! out [(out-of (fs/path out "assets" "logo.png") "png")])
          (is (= ["logo.png"] (map #(str (fs/file-name %)) (fs/list-dir (fs/path out "assets"))))))))))

(deftest an-output-outside-the-out-dir-is-refused
  (with-temp-dir
    (fn [d]
      (let [out     (fs/path d "site" "dist")
            outside (fs/path d "escaped" "index.html")
            planted (fs/path d "escaped" (str ".clogem-tmp-" (dead-pid) "-1"))]
        (fs/create-dirs (fs/parent planted))
        (spit (fs/file planted) "not ours")
        (age! planted)
        (let [e (try (write! out [(out-of (fs/path out "index.html") "home")
                                  (out-of (fs/path out ".." ".." "escaped" "index.html") "escaped")])
                     nil
                     (catch clojure.lang.ExceptionInfo e e))]
          (is (some? e))
          (is (= 1 (:babashka/exit (ex-data e))))
          (is (re-find #"outside the output directory" (str (ex-message e))) (ex-message e)))
        (is (not (fs/exists? outside)))
        (is (not (fs/exists? (fs/path out "index.html"))) "refused before anything is written")
        (is (fs/exists? planted) "a temp-looking file outside out is never swept")))))

(deftest a-dot-dot-permalink-is-an-error-naming-its-file
  (with-demo-copy
    (fn [dir out]
      ;; where `/../../escaped/` lands: two levels above dist/, not above
      ;; the site (that path could never be written, so the check below
      ;; could never fail — and the `finally` deleted the wrong directory)
      (let [escaped (fs/normalize (fs/path out ".." ".." "escaped"))
            rel     "01.Guide/10.Basics/06.escape.md"]
        (when (fs/exists? escaped)
          (throw (ex-info (str escaped " exists before the test") {})))
        (try
          (spit (fs/file dir "content" rel)
                "---\ntitle: Escape\npermalink: /../../escaped/\n---\n\nOut.\n")
          (let [errs (try (:errors (cli/doctor {:site-dir (str dir)}))
                          (catch clojure.lang.ExceptionInfo e (:clogem/errors (ex-data e))))]
            (is (some #(and (re-find #"06\.escape\.md" (str (:path %)))
                            (re-find #"permalink" (str (:message %))))
                      errs)
                (pr-str (map (juxt :path :message) errs))))
          (doseq [no-write [true false]]
            (let [e (try (build! dir {:no-write no-write}) nil
                         (catch clojure.lang.ExceptionInfo e e))]
              (is (some? e) (str "no-write=" no-write))
              (is (re-find #"06\.escape\.md" (str (ex-message e))) (ex-message e))))
          (is (not (fs/exists? escaped)) "nothing is written outside out")
          (finally (fs/delete-tree escaped)))))))

;; ---------------------------------------------------------------------------
;; Fix round P4-A.2

(defn- source-hash
  "`tree-hash` of the site directory without its build output: every source
  file, and anything a build wrote outside `dist/`."
  [dir]
  (into (sorted-map) (remove #(str/starts-with? (key %) "dist")) (tree-hash dir)))

(defn- unsafe-permalink-is-refused
  "Build the demo, `mutate!` it, then check that doctor and both kinds of
  build report an error whose source matches `source-re`, that no source
  file changes and nothing is written outside dist/ (`outside`, relative to
  dist/, must not exist), and that dist/index.html is unchanged."
  [mutate! source-re outside]
  (with-demo-copy
    (fn [dir out]
      (build! dir)
      (mutate! dir)
      (let [escaped (fs/normalize (apply fs/path out outside))
            home    (slurp (fs/file out "index.html"))
            before  (source-hash dir)]
        (when (fs/exists? escaped)
          (throw (ex-info (str escaped " exists before the test") {})))
        (try
          (let [errs (try (:errors (cli/doctor {:site-dir (str dir)}))
                          (catch clojure.lang.ExceptionInfo e (:clogem/errors (ex-data e))))]
            (is (some #(and (re-find source-re (str (:path %)))
                            (re-find #"permalink .* has a `\.` or `\.\.` segment" (str (:message %))))
                      errs)
                (pr-str (map (juxt :path :message) errs))))
          (doseq [no-write [true false]]
            (let [e (try (build! dir {:no-write no-write}) nil
                         (catch clojure.lang.ExceptionInfo e e))]
              (is (some? e) (str "no-write=" no-write))
              (is (= 1 (:babashka/exit (ex-data e))))
              (is (re-find source-re (str (ex-message e))) (ex-message e))))
          (is (not (fs/exists? escaped)) "nothing is written outside out")
          (is (= before (source-hash dir)) "no source file changes, nothing lands beside dist/")
          (is (= home (slurp (fs/file out "index.html"))) "the home page is not overwritten")
          (finally (fs/delete-tree escaped)))))))

(deftest an-unsafe-pages-permalink-is-an-error-naming-its-file
  (doseq [pl ["/tags/../" "/../../escaped-tags/" "/./tags/"]]
    (testing pl
      (unsafe-permalink-is-refused
       (fn [dir]
         (let [f (fs/file dir "content" "@pages" "tagsPage.md")]
           (spit f (str/replace (slurp f) "permalink: /tags/" (str "permalink: " pl)))))
       #"@pages/tagsPage\.md"
       [".." ".." "escaped-tags"]))))

(deftest an-unsafe-ledger-key-is-an-error-naming-permalinks-edn
  (unsafe-permalink-is-refused
   (fn [dir]
     (let [ledger (fs/file dir "permalinks.edn")
           f      (fs/file dir "content" "01.Guide" "10.Basics" "01.getting-started.md")]
       (spit ledger (str/replace (slurp ledger) "\"/pages/3ce486/\"" "\"/../../escaped/\""))
       (spit f (str/replace (slurp f) "permalink: /pages/3ce486/\n" ""))))
   #"permalinks\.edn"
   [".." ".." "escaped"])
  (testing "the key is quoted"
    (with-demo-copy
      (fn [dir _]
        (spit (fs/file dir "permalinks.edn")
              (str/replace (slurp (fs/file dir "permalinks.edn")) "\"/pages/3ce486/\"" "\"/pages/../x/\""))
        (let [[_ ds] (diag/collecting (cli/analyse (config/load-config (str dir))))]
          (is (some #(and (= "permalinks.edn" (:path %))
                          (str/includes? (:message %) "\"/pages/../x/\""))
                    (diag/errors ds))
              (pr-str (map (juxt :path :message) (diag/errors ds)))))))))

(deftest unsafe-permalinks-are-recognised
  (doseq [pl ["/../x/" "/a/../" "/./a/" "a/." "/a\\b/" ".." "/a/b/.."]]
    (is (u/unsafe-permalink? pl) pl))
  (doseq [pl ["/pages/1a2b3c/" "/tags/" "//a//b" "/a.b/" "/..a/" "/a../" "/"]]
    (is (not (u/unsafe-permalink? pl)) pl)))

(deftest the-temp-sweep-runs-in-a-symlinked-out-dir
  ;; `dist -> /var/www/site`: the sweep's nofollow check on the root itself
  ;; was false, so abandoned temp files there survived for ever
  (with-temp-dir
    (fn [d]
      (let [real   (fs/path d "www" "site")
            out    (fs/path d "dist")
            behind (fs/path d "behind")
            dead   (dead-pid)
            live   (.pid (java.lang.ProcessHandle/current))
            plant  (fn [p & [old?]]
                     (fs/create-dirs (fs/parent p))
                     (spit (fs/file p) "half")
                     (when old? (age! p))
                     p)]
        (fs/create-dirs real)
        (fs/create-sym-link out real)
        ;; an earlier build's output directory (P4-D.3 item 1)
        (config/mark-out-dir! out)
        ;; pages/gone/ holds only a temp file: the stale-HTML sweep has the
        ;; same blind spot for a linked out (DESIGN §11.3, Phase 5)
        (write! out [(out-of (fs/path out "index.html") "home")])
        (let [old-one  (plant (fs/path real "pages" "gone" (str ".clogem-tmp-" dead "-1")) true)
              dead-one (plant (fs/path real "assets" (str ".clogem-tmp-" dead "-2")))
              live-one (plant (fs/path real (str ".clogem-tmp-" live "-3")))
              linked   (plant (fs/path behind (str ".clogem-tmp-" dead "-4")) true)]
          (fs/create-sym-link (fs/path real "linked") behind)
          (write! out [(out-of (fs/path out "index.html") "home")])
          (is (not (fs/exists? old-one)) "an old one under the real directory is swept")
          (is (not (fs/exists? (fs/path real "pages" "gone"))) "and its emptied directory pruned")
          (is (not (fs/exists? dead-one)) "a dead build's is swept")
          (is (fs/exists? live-one) "a live build's stays")
          (is (fs/exists? linked) "a link below out is still never followed")
          (is (fs/sym-link? out) "out is still the link")
          (is (= "home" (slurp (fs/file real "index.html")))))))))

(deftest a-file-where-a-directory-now-belongs-fails-the-build
  (with-temp-dir
    (fn [d]
      (let [out     (fs/path d "out")
            blocker (fs/path out "assets" "docs")]
        (fs/create-dirs (fs/parent blocker))
        (spit (fs/file blocker) "an earlier build's file")
        ;; an earlier build's output directory (P4-D.3 item 1)
        (config/mark-out-dir! out)
        (dotimes [_ 2]
          (let [e (try (write! out [(out-of (fs/path out "a.txt") "a")
                                    (out-of (fs/path blocker "readme.txt") "now in a directory")
                                    (out-of (fs/path out "z" "b.txt") "b")])
                       nil
                       (catch clojure.lang.ExceptionInfo e e))]
            (is (some? e) "a clear error, not a raw FileAlreadyExistsException")
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (str (ex-message e)) (str (fs/path "assets" "docs"))) (ex-message e))
            (is (re-find #"is a file where a directory now belongs" (str (ex-message e))) (ex-message e))
            (is (re-find #"clean" (str (ex-message e))) (ex-message e)))
          (is (= "an earlier build's file" (slurp (fs/file blocker))) "the blocker is unchanged")
          (is (empty? (temp-files out)) "no temp file is left")
          (is (= #{"assets" config/out-marker} (set (map #(str (fs/file-name %)) (fs/list-dir out))))
              "checked before anything is written")
          (is (= ["docs"] (map #(str (fs/file-name %)) (fs/list-dir (fs/path out "assets"))))))
        (testing "a symlinked directory below out is still a directory"
          (let [elsewhere (fs/path d "elsewhere")]
            (fs/create-dirs elsewhere)
            (fs/create-sym-link (fs/path out "linked") elsewhere)
            (write! out [(out-of (fs/path out "linked" "x.txt") "x")])
            (is (= "x" (slurp (fs/file elsewhere "x.txt")))))))))
  (testing "end to end: dist/ is unchanged"
    (with-demo-copy
      (fn [dir out]
        (build! dir)
        (let [blocker (fs/path out "assets" "docs")]
          (spit (fs/file blocker) "an earlier build's file")
          (fs/create-dirs (fs/path dir "assets" "docs"))
          (spit (fs/file dir "assets" "docs" "readme.txt") "read me")
          (let [before (tree-hash out)
                e      (try (build! dir) nil (catch clojure.lang.ExceptionInfo e e))]
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (str (ex-message e)) (str (fs/path "assets" "docs"))) (ex-message e))
            (is (re-find #"clean" (str (ex-message e))) (ex-message e))
            (is (= before (tree-hash out)) "dist/ is exactly what it was")))))))

(deftest an-unreadable-asset-names-why-not-the-path-twice
  (with-temp-dir
    (fn [d]
      (let [p    (fs/path d "assets" "x.bin")
            real fs/read-all-bytes]
        (fs/create-dirs (fs/parent p))
        (spit (fs/file p) "x")
        (let [e (with-redefs [fs/read-all-bytes
                              (fn [q & more]
                                (if (= (str p) (str q))
                                  (throw (java.io.IOException. (str q)))
                                  (apply real q more)))]
                  (try (#'render/read-asset p) nil (catch clojure.lang.ExceptionInfo e e)))]
          (is (= (str "could not read site asset " p ": IOException") (ex-message e)))
          (is (not (str/includes? (ex-message e) (str p ": " p)))))
        (testing "a blank message"
          (is (= "IOException" (render/io-failure-reason p (java.io.IOException. " ")))))
        (testing "a java.nio.file exception names its meaning and its class"
          (let [missing (fs/path d "missing.bin")
                t (try (fs/read-all-bytes missing) nil (catch Throwable t t))]
            (is (= "no such file (NoSuchFileException)" (render/io-failure-reason missing t)))))
        (testing "any other message is kept"
          (is (= "Permission denied" (render/io-failure-reason p (java.io.IOException. "Permission denied")))))))))

;; ---------------------------------------------------------------------------
;; Fix round P4-A.3: outputs of one build that collide

(defn- set-permalink!
  "Give the demo's getting-started article the permalink `pl`."
  [dir pl]
  (let [f (fs/file dir "content" "01.Guide" "10.Basics" "01.getting-started.md")]
    (spit f (str/replace (slurp f) #"(?m)^permalink: .*$" (str "permalink: " pl)))))

(defn- write-path-error
  "Render the site at `dir` and hand it straight to `write-site!` — past the
  analysis gate, as a model that slipped through it would be. The
  ExceptionInfo it throws, or nil."
  [dir]
  (let [cfg (first (diag/collecting (config/load-config (str dir))))
        [m] (diag/collecting (cli/analyse cfg))]
    (try (render/write-site! (first (diag/collecting (render/render-site cfg m)))) nil
         (catch clojure.lang.ExceptionInfo e e))))

(defn- output-collision-is-refused
  "With the getting-started article at permalink `pl`, which collides with
  the output `outer-re` names: doctor reports it, the build refuses it
  before writing a thing — over a good build's dist/ and into an empty one —
  and so does the write path on its own, naming both outputs every time."
  [pl outer-re]
  (let [names-both? (fn [msg]
                      (and (str/includes? (str msg) (str pl " (from content/01.Guide/10.Basics/01.getting-started.md)"))
                           (re-find outer-re (str msg))))]
    (with-demo-copy
      (fn [dir out]
        (build! dir)
        (set-permalink! dir pl)
        (let [before (tree-hash out)]
          (testing "doctor"
            (let [errs (try (:errors (cli/doctor {:site-dir (str dir)}))
                            (catch clojure.lang.ExceptionInfo e (:clogem/errors (ex-data e))))]
              (is (some #(names-both? (:message %)) errs)
                  (pr-str (map (juxt :path :message) errs)))))
          (testing "build, over a good build's dist/"
            (doseq [no-write [true false]]
              (let [e (try (build! dir {:no-write no-write}) nil
                           (catch clojure.lang.ExceptionInfo e e))]
                (is (some? e) "a clear error, not a raw FileSystemException")
                (is (= 1 (:babashka/exit (ex-data e))))
                (is (names-both? (ex-message e)) (ex-message e))))
            (is (= before (tree-hash out)) "dist/ is exactly what the good build left"))
          (testing "the write path, past analysis"
            (let [e (write-path-error dir)]
              (is (some? e))
              (is (= 1 (:babashka/exit (ex-data e))))
              (is (names-both? (ex-message e)) (ex-message e)))
            (is (= before (tree-hash out))))
          (testing "into an empty dist/"
            (fs/delete-tree out)
            (let [e (try (build! dir) nil (catch clojure.lang.ExceptionInfo e e))]
              (is (some? e))
              (is (names-both? (ex-message e)) (ex-message e)))
            (let [e (write-path-error dir)]
              (is (some? e))
              (is (names-both? (ex-message e)) (ex-message e)))
            (is (empty? (when (fs/exists? out) (tree-hash out))) "nothing is written")))))))

(deftest a-page-inside-a-site-asset-is-refused-before-anything-is-written
  ;; 0.2.0 buried assets/demo.txt under a directory and exited 0; 53bce0b
  ;; threw a raw FileSystemException with 232 of 240 files written
  (output-collision-is-refused "/assets/demo.txt/" #"inside the site asset assets/demo\.txt"))

(deftest a-page-inside-the-generated-robots-txt-is-refused
  (output-collision-is-refused "/robots.txt/" #"inside the generated /robots\.txt"))

(deftest a-page-inside-pagefind-is-refused-when-search-is-on
  (with-temp-dir
    (fn [d]
      (let [out (fs/path d "out")
            cs  (render/output-collisions
                 out
                 [{:file (fs/path out "pagefind" "x" "index.html")
                   :what {:uri "/pagefind/x/" :noun "a page" :label "/pagefind/x/ (from content/x.md)"}}
                  {:file (fs/path out "pagefind") :reserved? true
                   :what {:label "the search index pagefind/"}}])]
        (is (= 1 (count cs)))
        (is (re-find #"^/pagefind/x/ \(from content/x\.md\) would put a page inside the search index pagefind/, which is replaced whole"
                     (render/collision-message out (first cs))))))))

(deftest outputs-that-do-not-nest-do-not-collide
  (with-temp-dir
    (fn [d]
      (let [out (fs/path d "out")]
        (is (empty? (render/output-collisions
                     out
                     [{:file (fs/path out "assets" "demo.txt")}
                      {:file (fs/path out "assets" "demo.txt.d" "index.html")}
                      {:file (fs/path out "assets" "index.html")}
                      {:file (fs/path out "index.html")}])))))))

(deftest an-unused-language-variants-unsafe-pages-permalink-is-a-warning
  (with-demo-copy
    (fn [dir _]
      (spit (fs/file dir "content" "@pages" "tagsPage.zh-Hans.md")
            "---\ntagsPage: true\ntitle: 标签\npermalink: /./tags/\narticle: false\n---\n")
      (let [{:keys [errors warnings]} (cli/doctor {:site-dir (str dir)})]
        (is (empty? errors) (pr-str (map :message errors)))
        (is (some #(and (re-find #"tagsPage\.zh-Hans\.md" (str (:path %)))
                        (re-find #"\"/\./tags/\".* unused" (str (:message %))))
                  warnings)
            (pr-str (map (juxt :path :message) warnings))))
      (build! dir)
      (is (fs/exists? (fs/path dir "dist" "zh-Hans" "tags" "index.html"))
          "the index keeps the path the default language's file gives it"))))

(deftest a-broken-symlink-where-a-directory-belongs-says-so
  (with-temp-dir
    (fn [d]
      (let [out  (fs/path d "out")
            link (fs/path out "assets" "docs")]
        (fs/create-dirs (fs/parent link))
        (fs/create-sym-link link (fs/path d "nowhere"))
        ;; an earlier build's output directory (P4-D.3 item 1)
        (config/mark-out-dir! out)
        (let [e (try (write! out [(out-of (fs/path link "readme.txt") "x")]) nil
                     (catch clojure.lang.ExceptionInfo e e))]
          (is (= 1 (:babashka/exit (ex-data e))))
          (is (re-find #"is a broken symlink where a directory now belongs" (str (ex-message e)))
              (ex-message e)))
        (is (fs/sym-link? link) "the link is left as it was")))))

;; ---------------------------------------------------------------------------
;; Phase 5 known limitations (§11.3) & theme namespace overrides

(defn- make-mini-site!
  "Write a minimal site at `site` with `{rel-path content}` under `content/`."
  [site files & [site-edn]]
  (fs/create-dirs (fs/path site "content"))
  (spit (fs/file site "site.edn")
        (pr-str (merge {:site {:title "Mini" :url "https://mini.example"}
                        :search {:provider :none}
                        :highlight {:provider :none}
                        :content {:write-front-matter false}}
                       site-edn)))
  (doseq [[rel content] files
          :let [p (fs/path site "content" rel)]]
    (fs/create-dirs (fs/parent p))
    (spit (fs/file p) content))
  site)

(deftest the-stale-sweep-runs-in-a-symlinked-out-dir
  (with-temp-dir
    (fn [d]
      (let [site    (make-mini-site!
                     (fs/path d "site")
                     {"01.Guide/01.keep.md" "---\ntitle: Keep\npermalink: /pages/keep01/\n---\n\nKept body.\n"
                      "01.Guide/02.drop.md" "---\ntitle: Drop\npermalink: /pages/drop01/\n---\n\nDropped body.\n"})
            real    (fs/path d "www" "site")
            out     (fs/path d "dist")
            outside (fs/path d "outside")]
        (fs/create-dirs real)
        (fs/create-dirs outside)
        (fs/create-sym-link out real)
        (build! site {:out (str out)})
        (is (fs/exists? (fs/path real "pages" "keep01" "index.html")))
        (is (fs/exists? (fs/path real "pages" "drop01" "index.html")))
        ;; Remove one article and plant a stale theme file, a non-HTML file,
        ;; and symlinks below `out` pointing outside.
        (fs/delete (fs/path site "content" "01.Guide" "02.drop.md"))
        (spit (fs/file real "clogem" "stale-theme.txt") "from an earlier theme")
        (spit (fs/file real "CNAME") "mini.example")
        (spit (fs/file outside "secret.html") "<p>outside html</p>")
        (spit (fs/file outside "secret.css") "body{}")
        (fs/create-sym-link (fs/path real "linked") outside)
        (fs/create-sym-link (fs/path real "link.html") (fs/path outside "secret.html"))
        (fs/create-sym-link (fs/path real "clogem" "linked.css") (fs/path outside "secret.css"))
        (let [printed (build! site {:out (str out)})]
          (is (re-find #"removed 1 stale page from" printed) printed))
        (is (not (fs/exists? (fs/path real "pages" "drop01" "index.html")))
            "stale HTML under symlinked out is deleted")
        (is (not (fs/exists? (fs/path real "pages" "drop01")))
            "and its emptied directory is pruned")
        (is (not (fs/exists? (fs/path real "clogem" "stale-theme.txt")))
            "stale theme files under clogem/ are deleted")
        (is (fs/exists? (fs/path real "pages" "keep01" "index.html")) "kept pages stay")
        (is (fs/exists? (fs/path real "index.html")))
        (is (fs/exists? (fs/path real "clogem" "css" "theme.css")))
        (is (= "mini.example" (slurp (fs/file real "CNAME"))) "non-HTML files outside clogem/ stay")
        (is (fs/sym-link? out) "out itself remains a symlink")
        (is (fs/sym-link? (fs/path real "linked")) "a symlinked dir below out is never descended")
        (is (fs/sym-link? (fs/path real "link.html")) "a symlinked .html below out is never deleted")
        (is (fs/sym-link? (fs/path real "clogem" "linked.css")) "a symlink inside clogem/ is never followed or deleted")
        (is (= "<p>outside html</p>" (slurp (fs/file outside "secret.html"))))
        (is (= "body{}" (slurp (fs/file outside "secret.css"))))))))

(deftest case-only-permalink-rename-preserves-the-page-and-fixes-case
  (with-temp-dir
    (fn [d]
      (let [site (make-mini-site!
                  (fs/path d "site")
                  {"01.Guide/01.item.md" "---\ntitle: Item\npermalink: /pages/Abc/\n---\n\nOriginal body text.\n"})
            out  (fs/path d "dist")]
        (build! site {:out (str out)})
        (is (fs/exists? (fs/path out "pages" "Abc" "index.html")))
        (is (= ["Abc"] (mapv #(str (fs/file-name %)) (fs/list-dir (fs/path out "pages")))))
        ;; Case-only permalink change + updated content into the same out dir
        (spit (fs/file site "content" "01.Guide" "01.item.md")
              "---\ntitle: Item\npermalink: /pages/abc/\n---\n\nUpdated body text.\n")
        (build! site {:out (str out)})
        (let [page (fs/path out "pages" "abc" "index.html")]
          (is (fs/regular-file? page) "the renamed page survives the stale-HTML sweep")
          (is (str/includes? (slurp (fs/file page)) "Updated body text.")
              "and carries the new content")
          (is (= ["abc"] (mapv #(str (fs/file-name %)) (fs/list-dir (fs/path out "pages"))))
              "directory entry on disk has exact casing \"abc\", not \"Abc\""))
        (testing "multi-level case-only permalink rename"
          (spit (fs/file site "content" "01.Guide" "01.item.md")
                "---\ntitle: Item\npermalink: /Docs/Sub/Xyz/\n---\n\nUpper multi-level.\n")
          (build! site {:out (str out)})
          (is (= ["Sub"] (mapv #(str (fs/file-name %)) (fs/list-dir (fs/path out "Docs")))))
          (spit (fs/file site "content" "01.Guide" "01.item.md")
                "---\ntitle: Item\npermalink: /docs/sub/xyz/\n---\n\nLower multi-level.\n")
          (build! site {:out (str out)})
          (let [top-names (set (map #(str (fs/file-name %)) (fs/list-dir out)))]
            (is (contains? top-names "docs"))
            (is (not (contains? top-names "Docs"))))
          (is (= ["sub"] (mapv #(str (fs/file-name %)) (fs/list-dir (fs/path out "docs")))))
          (is (= ["xyz"] (mapv #(str (fs/file-name %)) (fs/list-dir (fs/path out "docs" "sub")))))
          (is (str/includes? (slurp (fs/file out "docs" "sub" "xyz" "index.html"))
                             "Lower multi-level.")))
        (testing "two pages whose permalinks differ only by case are flagged as a :duplicate collision"
          (let [cs (render/output-collisions
                    out
                    [{:file (fs/path out "pages" "Abc" "index.html")
                      :what {:uri "/pages/Abc/" :noun "a page" :label "/pages/Abc/ (from content/a.md)"}}
                     {:file (fs/path out "pages" "abc" "index.html")
                      :what {:uri "/pages/abc/" :noun "a page" :label "/pages/abc/ (from content/b.md)"}}])]
            (is (= 1 (count cs)))
            (is (= :duplicate (:kind (first cs))))
            (let [msg (render/collision-message out (first cs))]
              (is (str/includes? msg "/pages/Abc/"))
              (is (str/includes? msg "/pages/abc/")))))
        (when (case-insensitive-fs? d)
          (testing "defense-in-depth: sweep-stale-html! never deletes a page when Files/isSameFile matches"
            (let [belt-out (fs/path d "belt-out")
                  actual   (fs/path belt-out "pages" "Abc" "index.html")
                  kept     (fs/path belt-out "pages" "abc" "index.html")]
              (fs/create-dirs (fs/parent actual))
              (spit (fs/file actual) "<html>safe</html>")
              (is (empty? (#'render/sweep-stale-html! belt-out [kept])))
              (is (= "<html>safe</html>" (slurp (fs/file actual)))))))))))

(deftest build-applies-theme-namespace-overrides-and-restores-builtins
  (with-temp-dir
    (fn [d]
      (let [site-a (make-mini-site!
                    (fs/path d "site-a")
                    {"01.Guide/01.a.md" "---\ntitle: A\npermalink: /pages/a00001/\n---\n\nAlpha.\n"})
            site-b (make-mini-site!
                    (fs/path d "site-b")
                    {"01.Guide/01.b.md" "---\ntitle: B\npermalink: /pages/b00001/\n---\n\nBeta.\n"})
            out-a  (fs/path d "out-a")
            out-b  (fs/path d "out-b")]
        (try
          (with-out-str (theme-ops/run! {:args ["eject" "layout"] :site-dir (str site-a)}))
          (let [override (fs/file site-a "overrides" "clogem" "theme" "layout.clj")
                src      (slurp override)]
            (is (str/includes? src "[:body {:class") "ejected layout.clj contains [:body {:class")
            (spit override (str/replace-first src "[:body {:class" "[:body {:data-ejected-override \"yes\" :class")))
          (build! site-a {:out (str out-a)})
          (is (str/includes? (slurp (fs/file out-a "pages" "a00001" "index.html"))
                             "data-ejected-override=\"yes\"")
              "render/build applies <site>/overrides/clogem/theme/*.clj")
          (build! site-b {:out (str out-b)})
          (is (not (str/includes? (slurp (fs/file out-b "pages" "b00001" "index.html"))
                                  "data-ejected-override=\"yes\""))
              "built-in namespaces are restored after the build finishes")
          (finally
            (theme-ops/restore-builtin-namespaces!)))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.starter-test
  "Offline unit and integration tests for `scripts/package_starter.clj` and
  `clogem-starter` packaging/initialization contracts."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.io ByteArrayOutputStream]
           [java.nio.charset StandardCharsets]
           [java.util Arrays]
           [java.util.zip ZipEntry ZipInputStream ZipOutputStream]))

(load-file "scripts/package_starter.clj")

(defn- pkg-var [sym]
  (or (resolve (symbol "package-starter" (name sym)))
      (throw (ex-info (str "Could not resolve package-starter/" (name sym)) {}))))

(defn- package-starter! [opts] ((pkg-var 'package-starter!) opts))
(defn- package-main! [& args] (apply (pkg-var '-main) args))
(defn- validate-pin-args! [opts] ((pkg-var 'validate-pin-args!) opts))
(defn- stamp-bootstrap-text [src pins] ((pkg-var 'stamp-bootstrap-text) src pins))
(defn- stamp-publish-workflow-text [src pins] ((pkg-var 'stamp-publish-workflow-text) src pins))
(defn- write-tar-gz-java! [stage-dir root-name out-path]
  ((pkg-var 'write-tar-gz-java!) stage-dir root-name out-path))
(defn- sha256-hex [f] ((pkg-var 'sha256-hex) f))

(def ^:private sample-tag "v0.4.0")
(def ^:private sample-sha "0123456789abcdef0123456789abcdef01234567")

(defn- with-temp-dir
  [prefix f]
  (let [d (fs/create-temp-dir {:prefix prefix})]
    (try
      (f d)
      (finally
        (when (fs/exists? d {:nofollow-links true})
          (fs/delete-tree d))))))

(defn- write-files!
  [root files]
  (doseq [[rel content] files
          :let [dest (fs/path root rel)]]
    (fs/create-dirs (fs/parent dest))
    (spit (fs/file dest) content)))

(defn- read-zip-entries
  "Read all entries from `zip-path` as `{entry-name {:dir? bool :text string-or-nil}}`
  along with raw entry names in archive order."
  [zip-path]
  (with-open [fis (io/input-stream (fs/file zip-path))
              zis (ZipInputStream. fis StandardCharsets/UTF_8)]
    (loop [names []
           by-nm {}]
      (if-let [ze (.getNextEntry zis)]
        (let [nm   (.getName ze)
              dir? (.isDirectory ze)
              text (when-not dir?
                     (let [baos (ByteArrayOutputStream.)]
                       (io/copy zis baos)
                       (String. (.toByteArray baos) StandardCharsets/UTF_8)))]
          (.closeEntry zis)
          (recur (conj names nm)
                 (assoc by-nm nm {:dir? dir? :text text})))
        {:names   names
         :entries by-nm}))))

(defn- unzip-to!
  "Extract `zip-path` into `dest-dir` using `java.util.zip.ZipInputStream`."
  [zip-path dest-dir]
  (let [root (fs/normalize (fs/absolutize dest-dir))]
    (fs/create-dirs root)
    (with-open [fis (io/input-stream (fs/file zip-path))
                zis (ZipInputStream. fis StandardCharsets/UTF_8)]
      (loop []
        (when-let [ze (.getNextEntry zis)]
          (let [out (fs/normalize (fs/path root (.getName ze)))]
            (when-not (str/starts-with? (str out) (str root))
              (throw (ex-info (str "Zip entry escapes target dir: " (.getName ze)) {})))
            (if (.isDirectory ze)
              (fs/create-dirs out)
              (do (fs/create-dirs (fs/parent out))
                  (with-open [fos (io/output-stream (fs/file out))]
                    (io/copy zis fos)))))
          (.closeEntry zis)
          (recur))))))

(defn- write-fake-engine-zip!
  "Write a minimal GitHub-shaped engine archive `<repo>-<sha>/...` to `zip-path`."
  [zip-path sha]
  (let [prefix (str "clogem-press-" sha "/")
        files  {(str prefix "bb.edn")
                "{:paths [\"src\"] :deps {} :tasks {doctor {:task (println \"ok\")}}}\n"
                (str prefix "src/clogem/version.edn")
                "{:version \"0.4.0\"}\n"}]
    (fs/create-dirs (fs/parent zip-path))
    (with-open [fos (io/output-stream (fs/file zip-path))
                zos (ZipOutputStream. fos StandardCharsets/UTF_8)]
      (doseq [[nm txt] files]
        (.putNextEntry zos (ZipEntry. ^String nm))
        (.write zos (.getBytes ^String txt StandardCharsets/UTF_8))
        (.closeEntry zos)))))

(def ^:private synthetic-starter-files
  {"bb.edn"
   "{:tasks {init {:doc \"Initialize site\"}}}\n"

   ".gitignore"
   "/dist/\n/.clogem/\n"

   "site.edn"
   "{:site {:title \"My Blog\" :url \"https://example.github.io\" :base \"/\"}}\n"

   "scripts/bootstrap.clj"
   (str ";; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).\n"
        "(ns bootstrap)\n\n"
        "(def engine-repo \"Cloyez/clogem-press\")\n"
        "(def engine-tag  \"main\")\n"
        "(def engine-sha  \"main\")\n")

   ".github/workflows/publish.yml"
   (str "name: Publish\n"
        "on:\n"
        "  push:\n"
        "    branches: [main]\n"
        "jobs:\n"
        "  deploy:\n"
        "    runs-on: ubuntu-24.04\n"
        "    steps:\n"
        "      - uses: actions/checkout@v4\n"
        "        with:\n"
        "          ref: main\n"
        "      - uses: actions/checkout@v4\n"
        "        with:\n"
        "          repository: Cloyez/clogem-press\n"
        "          ref: main\n"
        "          path: generator\n"
        "          persist-credentials: false\n")

   "content/index.md"
   "---\nhome: true\ntitle: Welcome\n---\n\nHello starter!\n"

   "content/01.Guide/10.quick-usage.md"
   "---\ntitle: Quick Usage\n---\n\nRun `bb dev`.\n"

   ;; Artifacts & OS cruft that MUST be excluded when packaging:
   "dist/index.html"        "<html>stale build</html>\n"
   ".clogem/engine-dir"     "/tmp/local-engine\n"
   ".git/HEAD"              "ref: refs/heads/main\n"
   ".DS_Store"              "macos-cruft"
   "content/Thumbs.db"      "windows-cruft"})

;; ---------------------------------------------------------------------------
;; Pin validation & surgical text stamping

(deftest validate-and-stamp-helpers-enforce-release-pin-contracts
  (testing "tag and 40-char lowercase SHA validation"
    (is (= {:tag sample-tag :sha sample-sha}
           (validate-pin-args! {:tag sample-tag :sha sample-sha})))
    (doseq [bad-tag ["" "0.4.0" "v0.4" "v0.4.0-rc1" "main" "v1.2.x"]]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid --tag"
                            (validate-pin-args! {:tag bad-tag :sha sample-sha}))
          (str "must reject tag: " bad-tag)))
    (doseq [bad-sha ["" "main" "0123456789abcdef"
                     "0123456789ABCDEF0123456789ABCDEF01234567"
                     "g123456789abcdef0123456789abcdef01234567"]]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"invalid --sha"
                            (validate-pin-args! {:tag sample-tag :sha bad-sha}))
          (str "must reject sha: " bad-sha))))

  (testing "bootstrap.clj stamping handles flexible whitespace and asserts both defs match"
    (let [stamped (stamp-bootstrap-text
                   "(def   engine-tag \"main\")\r\n(def engine-sha    \"main\")\r\n"
                   {:tag sample-tag :sha sample-sha})]
      (is (= (str "(def   engine-tag \"" sample-tag "\")\n"
                  "(def engine-sha    \"" sample-sha "\")\n")
             stamped)))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"missing.*engine-tag"
                          (stamp-bootstrap-text "(def engine-sha \"main\")\n"
                                                {:tag sample-tag :sha sample-sha})))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"missing.*engine-sha"
                          (stamp-bootstrap-text "(def engine-tag \"main\")\n"
                                                {:tag sample-tag :sha sample-sha}))))

  (testing "publish.yml stamping only rewrites Cloyez/clogem-press checkout ref and asserts match"
    (let [wf-a (get synthetic-starter-files ".github/workflows/publish.yml")
          out-a (stamp-publish-workflow-text wf-a {:sha sample-sha})]
      (is (str/includes? out-a "branches: [main]"))
      ;; The site's own checkout stays on `ref: main`; only Cloyez/clogem-press is pinned
      (is (re-find #"(?m)uses: actions/checkout@v4\n\s+with:\n\s+ref: main\n" out-a))
      (is (re-find (re-pattern (str "(?m)repository: Cloyez/clogem-press\\n\\s+ref: " sample-sha "\\n"))
                   out-a)))
    ;; Also supports `ref: main` listed before `repository: Cloyez/clogem-press`
    (let [wf-b  (str "      - uses: actions/checkout@v4\n"
                     "        with:\n"
                     "          path: generator\n"
                     "          ref: main\n"
                     "          repository: Cloyez/clogem-press\n")
          out-b (stamp-publish-workflow-text wf-b {:sha sample-sha})]
      (is (str/includes? out-b (str "ref: " sample-sha))))
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"missing `ref: main`"
                          (stamp-publish-workflow-text
                           "      - uses: actions/checkout@v4\n        with:\n          ref: main\n"
                           {:sha sample-sha})))))

;; ---------------------------------------------------------------------------
;; Synthetic starter end-to-end packaging

(deftest package-starter-synthetic-fixture-creates-pinned-archives-without-leaks
  (with-temp-dir "clogem-starter-pkg-"
    (fn [tmp]
      (let [starter-dir (fs/path tmp "starter-src")
            out-dir     (fs/path tmp "release-assets")]
        (write-files! starter-dir synthetic-starter-files)
        (let [res          (package-starter! {:starter-dir (str starter-dir)
                                              :out-dir     (str out-dir)
                                              :tag         sample-tag
                                              :sha         sample-sha})
              zip-file     (fs/path out-dir "clogem-starter.zip")
              ver-zip-file (fs/path out-dir (str "clogem-starter-" sample-tag ".zip"))
              tar-gz-file  (fs/path out-dir (str "clogem-starter-" sample-tag ".tar.gz"))
              sums-file    (fs/path out-dir "SHA256SUMS.txt")]
          (is (= sample-tag (:tag res)))
          (is (= sample-sha (:sha res)))
          (is (fs/regular-file? zip-file))
          (is (fs/regular-file? ver-zip-file))
          (is (fs/regular-file? tar-gz-file))
          (is (fs/regular-file? sums-file))

          (testing "clogem-starter.zip and clogem-starter-<tag>.zip are byte-identical"
            (is (Arrays/equals ^bytes (fs/read-all-bytes zip-file)
                               ^bytes (fs/read-all-bytes ver-zip-file))))

          (testing "SHA256SUMS.txt lists verified sha256 digests for all three archives"
            (let [lines (str/split-lines (str/trim (slurp (fs/file sums-file))))]
              (is (= [(str (sha256-hex zip-file) "  clogem-starter.zip")
                      (str (sha256-hex ver-zip-file) "  clogem-starter-" sample-tag ".zip")
                      (str (sha256-hex tar-gz-file) "  clogem-starter-" sample-tag ".tar.gz")]
                     lines))))

          (testing "zip entries use forward slashes under clogem-starter/, exclude build/git cruft, and carry stamped pins"
            (let [{:keys [names entries]} (read-zip-entries zip-file)]
              (is (seq names))
              (is (every? #(and (str/starts-with? % "clogem-starter/")
                                (not (str/includes? % "\\")))
                          names))
              (doseq [expected ["clogem-starter/bb.edn"
                                "clogem-starter/.gitignore"
                                "clogem-starter/site.edn"
                                "clogem-starter/scripts/bootstrap.clj"
                                "clogem-starter/.github/workflows/publish.yml"
                                "clogem-starter/content/index.md"
                                "clogem-starter/content/01.Guide/10.quick-usage.md"]]
                (is (contains? entries expected) (str "missing zip entry: " expected)))
              (doseq [forbidden ["dist/" ".clogem/" ".git/" ".DS_Store" "Thumbs.db"]]
                (is (not-any? #(str/includes? % forbidden) names)
                    (str "forbidden artifact leaked into zip: " forbidden)))
              (let [boot-txt (get-in entries ["clogem-starter/scripts/bootstrap.clj" :text])
                    pub-txt  (get-in entries ["clogem-starter/.github/workflows/publish.yml" :text])]
                (is (str/includes? boot-txt (str "(def engine-tag  \"" sample-tag "\")")))
                (is (str/includes? boot-txt (str "(def engine-sha  \"" sample-sha "\")")))
                (is (not (str/includes? boot-txt "\"main\"")))
                (is (str/includes? pub-txt (str "ref: " sample-sha)))
                (is (str/includes? pub-txt "branches: [main]")))))

          (when-let [tar-bin (some-> (fs/which "tar") str)]
            (testing "generated .tar.gz and pure-Java USTAR fallback both unpack cleanly via tar"
              (let [untar-a (fs/path tmp "untar-native")
                    java-gz (fs/path tmp "java-fallback.tar.gz")
                    untar-b (fs/path tmp "untar-java")
                    stage-b (fs/path tmp "stage-java")]
                (fs/create-dirs untar-a)
                (let [r1 (p/shell {:in (fs/file tar-gz-file) :out :string :err :string :continue true}
                                  tar-bin "-xzf" "-" "-C" (str untar-a))]
                  (is (zero? (:exit r1)) (:err r1))
                  (is (str/includes? (slurp (fs/file untar-a "clogem-starter" "scripts" "bootstrap.clj"))
                                     sample-sha))
                  (is (not (fs/exists? (fs/path untar-a "clogem-starter" "dist"))))
                  (is (not (fs/exists? (fs/path untar-a "clogem-starter" ".clogem")))))
                ;; Verify pure-Java USTAR writer produces a standard tar.gz readable by OS `tar`
                (unzip-to! zip-file stage-b)
                (write-tar-gz-java! stage-b "clogem-starter" java-gz)
                (fs/create-dirs untar-b)
                (let [r2 (p/shell {:in (fs/file java-gz) :out :string :err :string :continue true}
                                  tar-bin "-xzf" "-" "-C" (str untar-b))]
                  (is (zero? (:exit r2)) (:err r2))
                  (is (str/includes? (slurp (fs/file untar-b "clogem-starter" ".github" "workflows" "publish.yml"))
                                     (str "ref: " sample-sha)))))))

          (testing "CLI -main entrypoint parses flags and writes output cleanly"
            (let [cli-out (fs/path tmp "cli-out")
                  printed (with-out-str
                            (package-main! "--starter-dir" (str starter-dir)
                                           "--out-dir" (str cli-out)
                                           "--tag" "v1.2.3"
                                           "--sha" sample-sha))]
              (is (str/includes? printed "clogem-starter-v1.2.3.zip"))
              (is (fs/regular-file? (fs/path cli-out "clogem-starter-v1.2.3.zip")))
              (is (fs/regular-file? (fs/path cli-out "SHA256SUMS.txt"))))))))))

;; ---------------------------------------------------------------------------
;; Real `starter/` packaging & offline `bb init` integration (when present)

(deftest real-starter-packaging-and-offline-bb-init-when-present
  (when (and (fs/exists? "starter/scripts/bootstrap.clj")
             (fs/exists? "starter/.github/workflows/publish.yml"))
    (with-temp-dir "clogem-real-starter-"
      (fn [tmp]
        (let [out-dir  (fs/path tmp "assets")
              _        (package-starter! {:starter-dir "starter"
                                          :out-dir     (str out-dir)
                                          :tag         sample-tag
                                          :sha         sample-sha})
              zip-file (fs/path out-dir "clogem-starter.zip")
              {:keys [names entries]} (read-zip-entries zip-file)]
          (is (fs/regular-file? zip-file))
          (is (fs/regular-file? (fs/path out-dir (str "clogem-starter-" sample-tag ".zip"))))
          (is (fs/regular-file? (fs/path out-dir "SHA256SUMS.txt")))
          (doseq [forbidden ["dist/" ".clogem/" ".git/" ".DS_Store" "Thumbs.db"]]
            (is (not-any? #(str/includes? % forbidden) names)))
          (let [boot-txt (get-in entries ["clogem-starter/scripts/bootstrap.clj" :text])
                pub-txt  (get-in entries ["clogem-starter/.github/workflows/publish.yml" :text])]
            (is (str/includes? (str boot-txt) (str "\"" sample-tag "\"")))
            (is (str/includes? (str boot-txt) (str "\"" sample-sha "\"")))
            (is (str/includes? (str pub-txt) (str "ref: " sample-sha))))

          (when (fs/exists? "starter/bb.edn")
            (testing "offline `bb init` via CLOGEM_ENGINE_ARCHIVE unpacks engine, configures site.edn, and sets git origin"
              (let [work-dir      (fs/path tmp "work")
                    _             (unzip-to! zip-file work-dir)
                    site-dir      (fs/path work-dir "clogem-starter")
                    fake-zip      (fs/path tmp "fake-engine.zip")
                    custom-engine (fs/path tmp "custom-engine")
                    bb-exe        (or (some-> (fs/which "bb") str) "bb")]
                (write-fake-engine-zip! fake-zip sample-sha)
                (let [res (p/shell {:dir       (str site-dir)
                                    :out       :string
                                    :err       :string
                                    :continue  true
                                    :extra-env {"CLOGEM_ENGINE_ARCHIVE" (str fake-zip)
                                                "GIT_AUTHOR_NAME"       "Starter Test"
                                                "GIT_AUTHOR_EMAIL"      "starter@example.invalid"
                                                "GIT_COMMITTER_NAME"    "Starter Test"
                                                "GIT_COMMITTER_EMAIL"   "starter@example.invalid"}}
                                   bb-exe "init"
                                   "--yes"
                                   "--engine-dir" (str custom-engine)
                                   "--title" "Starter Test"
                                   "--url" "https://alice.github.io/notes"
                                   "--remote" "https://github.com/alice/notes.git")]
                  (is (zero? (:exit res)) (str "bb init failed:\n" (:out res) "\n" (:err res)))
                  (is (fs/regular-file? (fs/path custom-engine "bb.edn"))
                      "custom engine directory must contain unpacked bb.edn")
                  (let [recorded-f (fs/path site-dir ".clogem" "engine-dir")]
                    (is (fs/regular-file? recorded-f) ".clogem/engine-dir must be recorded")
                    (when (fs/regular-file? recorded-f)
                      (let [recorded (str/trim (slurp (fs/file recorded-f)))]
                        (is (= (str (fs/normalize (fs/absolutize custom-engine)))
                               (str (fs/normalize (fs/absolutize (fs/path site-dir recorded)))))))))
                  (let [site-edn-str (slurp (fs/file site-dir "site.edn"))
                        site-cfg     (edn/read-string site-edn-str)
                        title-val    (get-in site-cfg [:site :title])
                        repo-val     (or (get-in site-cfg [:theme :repo])
                                         (get-in site-cfg [:content :edit-link :repo])
                                         (get-in site-cfg [:site :repo]))]
                    (is (or (= "Starter Test" title-val)
                            (and (map? title-val) (= "Starter Test" (:en title-val))))
                        (str "unexpected :site :title -> " (pr-str title-val)))
                    (is (= "https://alice.github.io" (get-in site-cfg [:site :url])))
                    (is (= "/notes/" (get-in site-cfg [:site :base])))
                    (is (= "alice/notes" repo-val)
                        (str "expected :repo \"alice/notes\" in site.edn, got: " site-edn-str)))
                  (when (fs/which "git")
                    (is (fs/directory? (fs/path site-dir ".git")))
                    (let [rem (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                                       "git" "remote" "get-url" "origin")]
                      (is (zero? (:exit rem)) (:err rem))
                      (is (= "https://github.com/alice/notes.git" (str/trim (:out rem)))))))))))))))

(deftest starter-bb-init-flat-flattens-content-idempotently-and-passes-doctor-and-build
  (when (and (fs/exists? "starter/scripts/bootstrap.clj")
             (fs/exists? "starter/bb.edn")
             (fs/exists? "starter/site.edn"))
    (with-temp-dir "clogem-starter-flat-"
      (fn [tmp]
        (let [site-dir   (fs/path tmp "flat-site")
              engine-dir (str (fs/normalize (fs/absolutize ".")))
              bb-exe     (or (some-> (fs/which "bb") str) "bb")]
          (fs/copy-tree "starter" site-dir)
          ;; Seed a `"content/..."` entry in `:allocated` to verify ledger normalization too
          (when (fs/regular-file? (fs/path site-dir "permalinks.edn"))
            (let [orig (slurp (fs/file site-dir "permalinks.edn"))
                  m    (edn/read-string orig)]
              (spit (fs/file site-dir "permalinks.edn")
                    (pr-str (assoc m :allocated {"content/01.Guide/10.welcome.md" "/pages/a10c01/"})))))

          (testing "collision pre-flight refuses safely without overwriting existing root files"
            (let [clash (fs/path site-dir "index.md")]
              (spit (fs/file clash) "USER ROOT FILE\n")
              (let [bad (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                                 bb-exe "init" "--yes" "--no-git" "--flat" "--engine-dir" engine-dir)]
                (is (not (zero? (:exit bad))) "must refuse when destination already exists at root")
                (is (= "USER ROOT FILE\n" (slurp (fs/file clash))))
                (is (fs/regular-file? (fs/path site-dir "content" "index.md")
                                      {:nofollow-links true})))
              (fs/delete clash)))

          (testing "`bb init --flat` moves content/* to root, updates site.edn + permalinks.edn, and is idempotent"
            (let [r1 (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                              bb-exe "init" "--yes" "--no-git" "--flat"
                              "--engine-dir" engine-dir
                              "--title" "Flat Starter"
                              "--url" "https://alice.github.io")]
              (is (zero? (:exit r1)) (str "bb init --flat failed:\n" (:out r1) "\n" (:err r1)))
              (is (not (fs/exists? (fs/path site-dir "content"))))
              (is (fs/regular-file? (fs/path site-dir "index.md")))
              (is (fs/directory? (fs/path site-dir "01.Guide")))
              (is (fs/directory? (fs/path site-dir "_posts")))
              (is (fs/directory? (fs/path site-dir "@pages")))
              (let [site-txt (slurp (fs/file site-dir "site.edn"))
                    site-cfg (edn/read-string site-txt)
                    perm-cfg (edn/read-string (slurp (fs/file site-dir "permalinks.edn")))]
                (is (str/includes? site-txt ";; Starter configuration")
                    "surgical EDN update must preserve site.edn comments")
                (is (= "." (get-in site-cfg [:content :dir])))
                (is (= {"01.Guide/10.welcome.md" "/pages/a10c01/"}
                       (:allocated perm-cfg)))

                ;; Running `bb init --flat` a second time is idempotent
                (let [r2 (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                                  bb-exe "init" "--yes" "--no-git" "--flat" "--engine-dir" engine-dir)]
                  (is (zero? (:exit r2)) (str "second bb init --flat failed:\n" (:out r2) "\n" (:err r2)))
                  (is (= site-txt (slurp (fs/file site-dir "site.edn"))))))))

          (testing "flattened starter passes `bb doctor` (0 warnings, 0 errors) and `bb build`"
            (let [doc-res (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                                   bb-exe "doctor")]
              (is (zero? (:exit doc-res)) (str (:out doc-res) "\n" (:err doc-res)))
              (is (str/includes? (:out doc-res) "0 warning(s), 0 error(s)")
                  (str "unexpected doctor output:\n" (:out doc-res) "\n" (:err doc-res))))
            (let [bld-res (p/shell {:dir (str site-dir) :out :string :err :string :continue true}
                                   bb-exe "build" "--no-write" "--no-search" "--no-highlight")]
              (is (zero? (:exit bld-res)) (str (:out bld-res) "\n" (:err bld-res)))
              (is (fs/regular-file? (fs/path site-dir "dist" "index.html"))))))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.scaffold-test
  "Tests for surgical front-matter editing (`set-keys`, `remove-keys`,
  `update-list-key`), content scaffolding (`bb new` / `scaffold/new!`), and
  batch front-matter editing (`bb edit-fm` / `scaffold/edit-fm!`)."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.diag :as diag]
            [clogem.frontmatter :as fm]
            [clogem.scaffold :as scaffold]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Test helpers

(defn- with-temp-site
  "Create a temporary site directory with a minimal valid site.edn and run
  `(f site-dir)`, cleaning up afterward."
  ([f] (with-temp-site {} f))
  ([site-edn-overrides f]
   (let [dir (fs/create-temp-dir {:prefix "clogem-scaffold-test-"})
         cfg (u/deep-merge {:site {:title "Test Site" :url "https://example.test"}
                            :langs {:default  :en
                                    :priority [:en :zh-Hant :zh-Hans :fr :de :es :pt :it :ms :ta]}}
                           site-edn-overrides)]
     (try
       (fs/create-dirs (fs/path dir "content"))
       (spit (fs/file dir "site.edn") (pr-str cfg))
       (f dir)
       (finally
         (fs/delete-tree dir))))))

(defn- thrown-exit-1
  "Invoke thunk `f`, assert it throws `ExceptionInfo` with `:babashka/exit 1`,
  and return the thrown exception."
  [f]
  (try
    (f)
    (is false "expected ExceptionInfo with :babashka/exit 1, but no exception was thrown")
    nil
    (catch clojure.lang.ExceptionInfo e
      (is (= 1 (:babashka/exit (ex-data e)))
          (str "expected :babashka/exit 1, got " (pr-str (ex-data e))))
      e)))

(defn- quietly-out
  "Run thunk `f` capturing stdout and suppressing diagnostic output on stderr."
  [f]
  (let [res (atom nil)
        err (java.io.StringWriter.)
        out (binding [diag/*sink* (atom [])
                      *err*       err]
              (with-out-str
                (reset! res (f))))]
    {:result @res :out out :err (str err)}))

;; ---------------------------------------------------------------------------
;; Part 1: Surgical YAML front-matter editing

(deftest surgical-yaml-set-keys-preserves-everything-else
  (testing "updating one scalar key preserves comments, blank lines, odd spacing, flow maps, key order, and body"
    (let [raw (str "---\n"
                   "# top comment\n"
                   "title: Original Title\n"
                   "sticky:   3\n"
                   "\n"
                   "# section comment\n"
                   "custom: {a: 1, b: [2, 3]}\n"
                   "tags:\n"
                   "  - alpha\n"
                   "  - beta\n"
                   "---\n"
                   "\n"
                   "# Body Heading\n\nSome text --- not a fence.\n")
          out (scaffold/set-keys raw [[:title "Updated: Title"]])]
      (is (= (str "---\n"
                  "# top comment\n"
                  "title: \"Updated: Title\"\n"
                  "sticky:   3\n"
                  "\n"
                  "# section comment\n"
                  "custom: {a: 1, b: [2, 3]}\n"
                  "tags:\n"
                  "  - alpha\n"
                  "  - beta\n"
                  "---\n"
                  "\n"
                  "# Body Heading\n\nSome text --- not a fence.\n")
             out))))

  (testing "replacing a multi-line indented list key in place"
    (let [raw (str "---\n"
                   "title: Keep\n"
                   "tags:\n"
                   "  - old-1\n"
                   "  - old-2\n"
                   "\n"
                   "# comment after tags\n"
                   "permalink: /pages/112233/\n"
                   "---\n\nBody\n")
          out (scaffold/set-keys raw [[:tags ["new-a" "new-b"]]])]
      (is (= (str "---\n"
                  "title: Keep\n"
                  "tags:\n"
                  "  - new-a\n"
                  "  - new-b\n"
                  "\n"
                  "# comment after tags\n"
                  "permalink: /pages/112233/\n"
                  "---\n\nBody\n")
             out))))

  (testing "replacing a column-0 list (`- item` without indent) and stopping before column-0 comment"
    (let [raw (str "---\n"
                   "tags:\n"
                   "- one\n"
                   "- two\n"
                   "# keep comment\n"
                   "title: Keep\n"
                   "---\n\nBody\n")
          out (scaffold/set-keys raw [[:tags []]])]
      (is (= (str "---\n"
                  "tags: []\n"
                  "# keep comment\n"
                  "title: Keep\n"
                  "---\n\nBody\n")
             out))))

  (testing "replacing a multi-line block scalar with internal blank lines and indented # lines"
    (let [raw (str "---\n"
                   "summary: |\n"
                   "  Paragraph one.\n"
                   "  # indented hash is content\n"
                   "\n"
                   "  Paragraph two.\n"
                   "\n"
                   "# column-0 comment\n"
                   "title: Keep\n"
                   "---\n\nBody\n")
          out (scaffold/set-keys raw [[:summary "Short summary"]])]
      (is (= (str "---\n"
                  "summary: Short summary\n"
                  "\n"
                  "# column-0 comment\n"
                  "title: Keep\n"
                  "---\n\nBody\n")
             out))))

  (testing "adding missing keys appends before closing fence"
    (let [raw "---\ntitle: Hello\n---\n\nBody\n"
          out (scaffold/set-keys raw [[:draft true] [:sticky 2]])]
      (is (= "---\ntitle: Hello\ndraft: true\nsticky: 2\n---\n\nBody\n" out))))

  (testing "does not confuse prefix-similar keys (tag vs tags) or indented nested keys"
    (let [raw (str "---\n"
                   "pageComponent:\n"
                   "  title: Nested\n"
                   "tags:\n"
                   "  - a\n"
                   "title: Top\n"
                   "---\n\nBody\n")
          out (scaffold/set-keys raw [[:title "New Top"] [:tag "single"]])]
      (is (= (str "---\n"
                  "pageComponent:\n"
                  "  title: Nested\n"
                  "tags:\n"
                  "  - a\n"
                  "title: New Top\n"
                  "tag: single\n"
                  "---\n\nBody\n")
             out)))))

(deftest surgical-yaml-bom-and-crlf-preserved
  (testing "UTF-8 BOM and CRLF line endings survive byte-for-byte with zero bare LF"
    (let [bom "\uFEFF"
          raw (str bom "---\r\n"
                   "# keep\r\n"
                   "title: Old\r\n"
                   "tags:\r\n"
                   "  - a\r\n"
                   "---\r\n\r\n"
                   "Body line 1\r\nBody line 2\r\n")
          out (scaffold/set-keys raw [[:title "New"] [:draft false]])]
      (is (str/starts-with? out bom))
      (is (not (re-find #"(?<!\r)\n" out)) "zero bare LF introduced")
      (is (= (str bom "---\r\n"
                  "# keep\r\n"
                  "title: New\r\n"
                  "tags:\r\n"
                  "  - a\r\n"
                  "draft: false\r\n"
                  "---\r\n\r\n"
                  "Body line 1\r\nBody line 2\r\n")
             out)))))

(deftest surgical-yaml-remove-keys
  (testing "removes exact key span (including multi-line values) without touching other lines"
    (let [raw (str "---\n"
                   "title: Keep\n"
                   "# keep this comment\n"
                   "tags:\n"
                   "  - a\n"
                   "  - b\n"
                   "draft: true\n"
                   "---\n\nBody\n")
          out (scaffold/remove-keys raw [:tags :absent])]
      (is (= (str "---\n"
                  "title: Keep\n"
                  "# keep this comment\n"
                  "draft: true\n"
                  "---\n\nBody\n")
             out))))

  (testing "no-op when all keys are absent returns identical string"
    (let [raw "---\ntitle: Keep\n---\n\nBody\n"]
      (is (= raw (scaffold/remove-keys raw [:missing])))))

  (testing "removing the only key leaves a valid empty front-matter block"
    (let [raw "---\ntitle: Only\n---\n\nBody\n"
          out (scaffold/remove-keys raw [:title])
          parts (fm/split-file out)]
      (is (:has-fm? parts))
      (is (= {} (fm/parse-fm (:fm-text parts) "test")))
      (is (= "\nBody\n" (:body parts))))))

(deftest surgical-edn-set-and-remove-keys
  (testing "EDN set-keys replaces existing values in place and appends new keys before closing brace"
    (let [raw (str "---\n"
                   "{:title \"EDN page\"\n"
                   " ;; keep this comment\n"
                   " :date #inst \"2026-08-01T09:30:00Z\"\n"
                   " :nested {:a 1 :b [\"x\" \"y\"]}\n"
                   " :tags [\"old\"]}\n"
                   "---\n\n# Body\n")
          out (scaffold/set-keys raw [[:tags ["a" "b"]] [:draft true]])]
      (is (= (str "---\n"
                  "{:title \"EDN page\"\n"
                  " ;; keep this comment\n"
                  " :date #inst \"2026-08-01T09:30:00Z\"\n"
                  " :nested {:a 1 :b [\"x\" \"y\"]}\n"
                  " :tags [\"a\" \"b\"]\n"
                  " :draft true}\n"
                  "---\n\n# Body\n")
             out))
      (is (= {:title "EDN page"
              :date "2026-08-01T09:30:00Z"
              :nested {:a 1 :b ["x" "y"]}
              :tags ["a" "b"]
              :draft true}
             (fm/parse-fm (:fm-text (fm/split-file out)) "edn.md")))))

  (testing "EDN remove-keys handles middle, first, last, comment-preceded, and multi-line values"
    (let [raw (str "---\n"
                   "{:title \"EDN\"\n"
                   " ;; keep comment\n"
                   " :tags [\"a\"\n"
                   "        \"b\"]\n"
                   " :sticky 1}\n"
                   "---\n\nBody\n")
          out1 (scaffold/remove-keys raw [:tags])]
      (is (str/includes? out1 ";; keep comment"))
      (is (= {:title "EDN" :sticky 1}
             (fm/parse-fm (:fm-text (fm/split-file out1)) "edn.md")))
      ;; Removing :sticky when preceded by a comment must not let `;` eat `}`!
      (let [out2 (scaffold/remove-keys out1 [:sticky])]
        (is (str/includes? out2 ";; keep comment"))
        (is (= {:title "EDN"}
               (fm/parse-fm (:fm-text (fm/split-file out2)) "edn.md"))))))

  (testing "EDN single-line map and removing the only key"
    (let [raw "---\n{:title \"A\" :draft true}\n---\n\nBody\n"
          out1 (scaffold/remove-keys raw [:draft])
          out2 (scaffold/remove-keys out1 [:title])
          out3 (scaffold/set-keys out2 [[:title "Back"]])]
      (is (= "---\n{:title \"A\"}\n---\n\nBody\n" out1))
      (is (= "---\n{}\n---\n\nBody\n" out2))
      (is (= "---\n{:title \"Back\"}\n---\n\nBody\n" out3)))))

(deftest surgical-no-front-matter
  (testing "set-keys prepends fresh YAML block preserving BOM & CRLF"
    (let [raw "\uFEFF# Heading\r\n\r\nParagraph.\r\n"
          out (scaffold/set-keys raw [[:title "Heading"] [:draft true]])]
      (is (str/starts-with? out "\uFEFF---\r\n"))
      (is (not (re-find #"(?<!\r)\n" out)))
      (is (= "\uFEFF---\r\ntitle: Heading\r\ndraft: true\r\n---\r\n\r\n# Heading\r\n\r\nParagraph.\r\n"
             out))))

  (testing "remove-keys is a no-op when no front matter exists"
    (let [raw "# Plain markdown\n"]
      (is (= raw (scaffold/remove-keys raw [:title :draft]))))))

(deftest surgical-update-list-key
  (testing "adds, removes, deduplicates, preserves order, and is idempotent"
    (let [raw (str "---\n"
                   "# keep\n"
                   "title: Note\n"
                   "tags:\n"
                   "  - clojure\n"
                   "  - legacy\n"
                   "---\n\nBody\n")
          out1 (scaffold/update-list-key raw :tags ["babashka" "clojure" "babashka"] ["legacy"])
          out2 (scaffold/update-list-key out1 :tags ["clojure"] ["nonexistent"])]
      (is (= (str "---\n"
                  "# keep\n"
                  "title: Note\n"
                  "tags:\n"
                  "  - clojure\n"
                  "  - babashka\n"
                  "---\n\nBody\n")
             out1))
      (is (= out1 out2) "second pass with no net change is byte-for-byte identical")))

  (testing "removing all items produces clean empty list `tags: []`"
    (let [raw "---\ntitle: Note\ntags:\n  - only\n---\n\nBody\n"
          out (scaffold/update-list-key raw :tags [] ["only"])]
      (is (= "---\ntitle: Note\ntags: []\n---\n\nBody\n" out))
      (is (= out (scaffold/update-list-key out :tags [] ["only"]))
          "idempotent when already empty")))

  (testing "normalizes scalar string and vdoing empty placeholder"
    (let [scalar-raw "---\ntitle: A\ntags: solo\n---\n"
          vdoing-raw "---\ntitle: A\ntags:\n  - \n---\n"]
      (is (= scalar-raw (scaffold/update-list-key scalar-raw :tags ["solo"] [])))
      (is (= "---\ntitle: A\ntags:\n  - solo\n  - extra\n---\n"
             (scaffold/update-list-key scalar-raw :tags ["extra"] [])))
      (is (= "---\ntitle: A\ntags:\n  - fresh\n---\n"
             (scaffold/update-list-key vdoing-raw :tags ["fresh"] [])))))

  (testing "works on EDN front matter and absent key"
    (let [edn-raw "---\n{:title \"E\"\n :tags [\"a\"]}\n---\n\nBody\n"
          out     (scaffold/update-list-key edn-raw :tags ["b"] ["a"])]
      (is (= "---\n{:title \"E\"\n :tags [\"b\"]}\n---\n\nBody\n" out)))
    (let [no-key "---\ntitle: A\n---\n\nBody\n"]
      (is (= no-key (scaffold/update-list-key no-key :tags [] ["x"]))
          "removing from absent key is a no-op")
      (is (= "---\ntitle: A\ntags:\n  - x\n---\n\nBody\n"
             (scaffold/update-list-key no-key :tags ["x"] [])))))

  (testing "refuses to edit malformed front matter"
    (thrown-exit-1 #(scaffold/set-keys "---\n- not-a-map\n---\nbody\n" [[:title "X"]]))
    (thrown-exit-1 #(scaffold/remove-keys "---\n{:unclosed 1\n---\nbody\n" [:unclosed]))))

;; ---------------------------------------------------------------------------
;; Part 2: `bb new` (`scaffold/new!`)

(deftest new-tree-article-ordering-categories-and-ledger
  (with-temp-site
    (fn [site]
      (let [r1 (:result (quietly-out
                         #(scaffold/new! {:site-dir (str site)
                                          :dir      "01.Guide"
                                          :title    "Getting Started"})))
            r2 (:result (quietly-out
                         #(scaffold/new! {:site-dir (str site)
                                          :dir      "01.Guide"
                                          :args     ["Next" "Steps"]})))
            r3 (:result (quietly-out
                         #(scaffold/new! {:site-dir (str site)
                                          :dir      "01.Guide"
                                          :order    15
                                          :title    "In Between"})))
            r4 (:result (quietly-out
                         #(scaffold/new! {:site-dir (str site)
                                          :dir      "01.Guide/10.Basics"
                                          :title    "Nested Topic"
                                          :tags     "clojure, babashka"})))]
        (is (= "01.Guide/10.getting-started.md" (:rel-path r1)))
        (is (= "01.Guide/20.next-steps.md" (:rel-path r2)))
        (is (= "01.Guide/15.in-between.md" (:rel-path r3)))
        (is (= "01.Guide/10.Basics/10.nested-topic.md" (:rel-path r4)))
        (is (re-matches #"/pages/[0-9a-f]{6}/" (:permalink r1)))
        (is (= 4 (count (distinct (map :permalink [r1 r2 r3 r4]))))
            "all four minted permalinks are unique")

        ;; Verify front matter and body of r1 and r4
        (let [f1 (fm/read-file (:path r1))
              f4 (fm/read-file (:path r4))]
          (is (= "Getting Started" (get-in f1 [:front-matter :title])))
          (is (= ["Guide"] (get-in f1 [:front-matter :categories])))
          (is (= [] (get-in f1 [:front-matter :tags])))
          (is (= (:permalink r1) (get-in f1 [:front-matter :permalink])))
          (is (= "\n# Getting Started\n\n" (:body f1)))
          (is (= ["Guide" "Basics"] (get-in f4 [:front-matter :categories])))
          (is (= ["clojure" "babashka"] (get-in f4 [:front-matter :tags]))))

        ;; Verify permalinks.edn ledger records all four new articles
        (let [ledger (edn/read-string (slurp (fs/file site "permalinks.edn")))]
          (doseq [r [r1 r2 r3 r4]]
            (is (contains? (:permalinks ledger) (:permalink r)))
            (is (= [(:rel-path r)] (get-in ledger [:permalinks (:permalink r) :paths])))))))))

(deftest new-tree-article-order-rollover-and-non-default-lang
  (with-temp-site
    (fn [site]
      (let [guide (fs/path site "content" "01.Guide")]
        (fs/create-dirs guide)
        (spit (fs/file guide "90.ninety.md") "---\ntitle: Ninety\npermalink: /pages/909090/\n---\n")
        (let [r (:result (quietly-out
                          #(scaffold/new! {:site-dir (str site)
                                           :dir      "01.Guide"
                                           :title    "中文指南"
                                           :lang     :zh-Hans})))]
          (is (= "01.Guide/100.中文指南.zh-Hans.md" (:rel-path r)))
          (is (= :zh-Hans (:lang r)))
          (let [f (fm/read-file (:path r))]
            (is (= "zh-Hans" (get-in f [:front-matter :lang]))
                "lone non-default-language article sets explicit lang: so doctor stays quiet")))))))

(deftest new-post-mode
  (with-temp-site
    {:content {:category-text "Journal"}}
    (fn [site]
      (let [r (:result (quietly-out
                        #(scaffold/new! {:site-dir (str site)
                                         :post     true
                                         :title    "Hello World"
                                         :date     "2026-08-15 09:30:00"
                                         :tags     ["news" "release"]})))
            f (fm/read-file (:path r))
            ledger (edn/read-string (slurp (fs/file site "permalinks.edn")))]
        (is (= "_posts/2026-08-15-hello-world.md" (:rel-path r)))
        (is (re-matches #"/pages/[0-9a-f]{6}/" (:permalink r)))
        (is (= "Hello World" (get-in f [:front-matter :title])))
        (is (= "2026-08-15 09:30:00" (get-in f [:front-matter :date])))
        (is (= ["Journal"] (get-in f [:front-matter :categories])))
        (is (= ["news" "release"] (get-in f [:front-matter :tags])))
        (is (= "\n# Hello World\n\n" (:body f)))
        (is (= "_posts||2026-08-15-hello-world"
               (get-in ledger [:permalinks (:permalink r) :key])))))))

(deftest new-variant-of-mode
  (with-temp-site
    (fn [site]
      (let [src (:result (quietly-out
                          #(scaffold/new! {:site-dir (str site)
                                           :dir      "01.Guide"
                                           :title    "Intro"
                                           :date     "2026-05-01 10:00:00"
                                           :tags     ["basics"]})))
            ledger-before (slurp (fs/file site "permalinks.edn"))
            zh  (:result (quietly-out
                          #(scaffold/new! {:site-dir   (str site)
                                           :variant-of "01.Guide/10.intro.md"
                                           :lang       "zh-Hans"
                                           :title      "简介"})))
            zf  (fm/read-file (:path zh))]
        (is (= "01.Guide/10.intro.zh-Hans.md" (:rel-path zh)))
        (is (= (:permalink src) (:permalink zh)) "inherits exact permalink")
        (is (= "简介" (get-in zf [:front-matter :title])))
        (is (= "2026-05-01 10:00:00" (get-in zf [:front-matter :date])))
        (is (= ["Guide"] (get-in zf [:front-matter :categories])))
        (is (= ["basics"] (get-in zf [:front-matter :tags])))
        (is (nil? (get-in zf [:front-matter :lang])) "variant relies on filename suffix, no redundant lang:")
        (is (= ledger-before (slurp (fs/file site "permalinks.edn")))
            "variant reusing an existing permalink does not rewrite permalinks.edn")

        (testing "creating default-lang variant from a suffixed source strips suffix to bare .md"
          (let [ms-src (fs/path site "content" "01.Guide" "20.solo.ms.md")]
            (spit (fs/file ms-src)
                  (str "---\ntitle: Panduan\ndate: \"2026-05-02 00:00:00\"\n"
                       "permalink: /pages/abcdef/\ncategories:\n  - Guide\ntags: []\n---\n\n# Panduan\n"))
            (let [en-var (:result (quietly-out
                                   #(scaffold/new! {:site-dir   (str site)
                                                    :variant-of "01.Guide/20.solo.ms.md"
                                                    :lang       :en})))]
              (is (= "01.Guide/20.solo.md" (:rel-path en-var)))
              (is (= "/pages/abcdef/" (:permalink en-var)))
              (is (= "Panduan" (:title en-var)) "falls back to source title when --title omitted"))))

        (testing "rejects unknown lang, missing lang, same lang, and source without permalink"
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/new! {:site-dir   (str site)
                                                  :variant-of "01.Guide/10.intro.md"
                                                  :lang       "ja"}))))
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/new! {:site-dir   (str site)
                                                  :variant-of "01.Guide/10.intro.md"}))))
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/new! {:site-dir   (str site)
                                                  :variant-of "01.Guide/10.intro.md"
                                                  :lang       "en"}))))
          (let [no-pl (fs/path site "content" "01.Guide" "30.no-pl.md")]
            (spit (fs/file no-pl) "---\ntitle: No Permalink\n---\n\nBody\n")
            (let [e (thrown-exit-1 #(quietly-out
                                     (fn [] (scaffold/new! {:site-dir   (str site)
                                                            :variant-of "01.Guide/30.no-pl.md"
                                                            :lang       "zh-Hans"}))))]
              (is (str/includes? (ex-message e) "bb fm-fix")))))))))

(deftest new-safety-and-dry-run
  (with-temp-site
    (fn [site]
      (testing "--dry-run touches no files and no permalinks.edn"
        (let [{:keys [result out]} (quietly-out
                                    #(scaffold/new! {:site-dir (str site)
                                                     :dir      "01.Guide"
                                                     :title    "Dry Run Page"
                                                     :dry-run  true}))]
          (is (true? (:dry-run? result)))
          (is (= "01.Guide/10.dry-run-page.md" (:rel-path result)))
          (is (str/includes? out "dry-run"))
          (is (not (fs/exists? (:path result))))
          (is (not (fs/exists? (fs/path site "content" "01.Guide"))))
          (is (not (fs/exists? (fs/path site "permalinks.edn"))))))

      (testing "refuses overwrite of existing file"
        (quietly-out #(scaffold/new! {:site-dir (str site) :dir "01.Guide" :order 10 :title "Dup"}))
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :dir "01.Guide" :order 10 :title "Dup"})))))

      (testing "refuses path traversal in --dir and --variant-of"
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :dir "../outside" :title "Escape"}))))
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :dir "01.Guide/../../outside" :title "Escape"}))))
        (spit (fs/file site "outside.md") "---\ntitle: Out\npermalink: /pages/111111/\n---\n")
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir   (str site)
                                                :variant-of (str (fs/path site "outside.md"))
                                                :lang       "zh-Hans"})))))

      (testing "refuses conflicting or missing mode flags"
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :post true :dir "01.Guide" :title "Both"}))))
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :post true :variant-of "01.Guide/10.dup.md" :lang "zh-Hans"}))))
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :title "No Mode"})))))

      (testing "refuses permalink collision with existing ledger or scanned content/"
        (let [existing-pl "/pages/aaaaaa/"]
          (spit (fs/file site "permalinks.edn")
                (pr-str {:version 1 :permalinks {existing-pl {:key "/01.Guide|1|x" :langs ["en"] :paths ["01.Guide/01.x.md"]}} :tombstones {}}))
          (let [calls (atom 0)]
            (with-redefs [u/random-hex (fn [_]
                                         (if (= 1 (swap! calls inc))
                                           "aaaaaa"
                                           "bbbbbb"))]
              (let [r (:result (quietly-out
                                #(scaffold/new! {:site-dir (str site)
                                                 :dir      "01.Guide"
                                                 :title    "No Collision"})))]
                (is (= "/pages/bbbbbb/" (:permalink r)))))))))))

(deftest new-output-passes-doctor-cleanly
  (with-temp-site
    (fn [site]
      (quietly-out #(scaffold/new! {:site-dir (str site) :dir "01.Guide" :title "Overview"}))
      (quietly-out #(scaffold/new! {:site-dir (str site) :variant-of "01.Guide/10.overview.md" :lang "zh-Hans" :title "概览"}))
      (quietly-out #(scaffold/new! {:site-dir (str site) :dir "01.Guide" :title "Standalone ZH" :lang "zh-Hans"}))
      (quietly-out #(scaffold/new! {:site-dir (str site) :post true :title "Launch Post"}))
      (let [{:keys [result]} (quietly-out #(cli/doctor {:site-dir (str site)}))]
        (is (empty? (:errors result)) (str "unexpected doctor errors: " (pr-str (:errors result))))
        (is (empty? (:warnings result)) (str "unexpected doctor warnings: " (pr-str (:warnings result))))))))

;; ---------------------------------------------------------------------------
;; Part 3: `bb edit-fm` (`scaffold/edit-fm!`)

(deftest edit-fm-batch-glob-and-surgical-preservation
  (with-temp-site
    (fn [site]
      (let [guide (fs/path site "content" "01.Guide")
            sub   (fs/path guide "10.Sub")
            f1    (fs/path guide "10.first.md")
            f2    (fs/path sub "20.second.md")
            f3    (fs/path site "content" "02.Other" "10.untouched.md")]
        (fs/create-dirs sub)
        (fs/create-dirs (fs/parent f3))
        (spit (fs/file f1)
              (str "---\n"
                   "# keep comment 1\n"
                   "title: First\n"
                   "legacy: remove-me\n"
                   "tags:\n"
                   "  - clojure\n"
                   "  - old\n"
                   "categories:\n"
                   "  - Guide\n"
                   "---\n\nBody 1\n"))
        (spit (fs/file f2)
              (str "---\n"
                   "# keep comment 2\n"
                   "title: Second\n"
                   "tags:\n"
                   "  - babashka\n"
                   "categories:\n"
                   "  - Guide\n"
                   "  - Sub\n"
                   "---\n\nBody 2\n"))
        (spit (fs/file f3)
              "---\ntitle: Other\n---\n\nBody 3\n")

        (let [writes (atom {})
              {:keys [result out]}
              (binding [u/*source-writes* writes]
                (quietly-out
                 #(scaffold/edit-fm! {:site-dir        (str site)
                                      :set             ["draft=true" "sticky=42" "note=a=b"]
                                      :unset           ["legacy"]
                                      :add-tag         ["docs" "clojure"]
                                      :remove-tag      ["old"]
                                      :add-category    ["Featured"]
                                      :remove-category ["Sub"]
                                      :args            ["01.Guide/**/*.md"]})))]
          (is (= 2 (:matched result)))
          (is (= 2 (:updated result)))
          (is (false? (:dry-run? result)))
          (is (= ["01.Guide/10.Sub/20.second.md" "01.Guide/10.first.md"] (sort (:files result))))
          (is (str/includes? out "updated 2 of 2 file(s)"))
          (is (= 2 (count @writes)))

          ;; Verify comments and formatting survived and values updated
          (let [raw1 (slurp (fs/file f1))
                fm1  (:front-matter (fm/read-file f1))
                raw2 (slurp (fs/file f2))
                fm2  (:front-matter (fm/read-file f2))]
            (is (str/includes? raw1 "# keep comment 1"))
            (is (= true (:draft fm1)))
            (is (= 42 (:sticky fm1)))
            (is (= "a=b" (:note fm1)))
            (is (not (contains? fm1 :legacy)))
            (is (= ["clojure" "docs"] (:tags fm1)))
            (is (= ["Guide" "Featured"] (:categories fm1)))

            (is (str/includes? raw2 "# keep comment 2"))
            (is (= true (:draft fm2)))
            (is (= 42 (:sticky fm2)))
            (is (= ["babashka" "docs" "clojure"] (:tags fm2)))
            (is (= ["Guide" "Featured"] (:categories fm2))))

          ;; Unmatched file untouched
          (is (= "---\ntitle: Other\n---\n\nBody 3\n" (slurp (fs/file f3))))

          ;; Running the exact same edit-fm again writes 0 files (idempotent!)
          (let [writes2 (atom {})
                res2    (:result
                         (binding [u/*source-writes* writes2]
                           (quietly-out
                            #(scaffold/edit-fm! {:site-dir        (str site)
                                                 :set             ["draft=true" "sticky=42" "note=a=b"]
                                                 :unset           ["legacy"]
                                                 :add-tag         ["docs" "clojure"]
                                                 :remove-tag      ["old"]
                                                 :add-category    ["Featured"]
                                                 :remove-category ["Sub"]
                                                 :args            ["01.Guide/**/*.md"]}))))]
            (is (= 2 (:matched res2)))
            (is (= 0 (:updated res2)))
            (is (empty? (:files res2)))
            (is (empty? @writes2) "untouched files are never written")))))))

(deftest edit-fm-dry-run-and-error-handling
  (with-temp-site
    (fn [site]
      (let [f1 (fs/path site "content" "01.Guide" "10.a.md")
            orig "---\n# comment\ntitle: Original\ntags:\n  - x\n---\n\nBody\n"]
        (fs/create-dirs (fs/parent f1))
        (spit (fs/file f1) orig)

        (testing "--dry-run reports changes and leaves file byte-for-byte identical"
          (let [{:keys [result out]} (quietly-out
                                      #(scaffold/edit-fm! {:site-dir (str site)
                                                           :set      "draft=false"
                                                           :add-tag  "y"
                                                           :dry-run  true
                                                           :args     ["01.Guide/10.a.md"]}))]
            (is (true? (:dry-run? result)))
            (is (= 1 (:matched result)))
            (is (= 1 (:updated result)))
            (is (= ["01.Guide/10.a.md"] (:files result)))
            (is (str/includes? out "draft"))
            (is (str/includes? out "tags"))
            (is (= orig (slurp (fs/file f1))))))

        (testing "refuses missing operations"
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :args     ["01.Guide/10.a.md"]})))))

        (testing "refuses malformed --set entries"
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "no-equals-sign"
                                                      :args     ["01.Guide/10.a.md"]}))))
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "=value-only"
                                                      :args     ["01.Guide/10.a.md"]})))))

        (testing "refuses empty glob match, missing file, and non-markdown file"
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "draft=true"
                                                      :args     ["99.Missing/**/*.md"]}))))
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "draft=true"
                                                      :args     ["01.Guide/does-not-exist.md"]}))))
          (spit (fs/file site "content" "01.Guide" "note.txt") "plain text\n")
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "draft=true"
                                                      :args     ["01.Guide/note.txt"]})))))

        (testing "atomic failure: if one file in batch has malformed front matter, zero files are modified"
          (let [bad (fs/path site "content" "01.Guide" "20.bad.md")
                bad-raw "---\n- not a map\n---\n\nBody\n"]
            (spit (fs/file bad) bad-raw)
            (thrown-exit-1 #(quietly-out
                             (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                        :set      "draft=true"
                                                        :args     ["01.Guide/*.md"]}))))
            (is (= orig (slurp (fs/file f1))) "good file remains untouched on batch error")
            (is (= bad-raw (slurp (fs/file bad))))))))))

(deftest edit-fm-edn-no-fm-and-path-forms
  (with-temp-site
    (fn [site]
      (let [guide  (fs/path site "content" "01.Guide")
            edn-f  (fs/path guide "10.edn-doc.md")
            nofm-f (fs/path guide "20.plain.md")]
        (fs/create-dirs guide)
        (spit (fs/file edn-f)
              "---\r\n{:title \"EDN\"\r\n ;; keep\r\n :tags [\"a\"]}\r\n---\r\n\r\n# EDN\r\n")
        (spit (fs/file nofm-f) "# Plain\n\nBody\n")

        ;; Windows-style backslash glob + explicit duplicate spelling
        (let [{:keys [result]}
              (quietly-out
               #(scaffold/edit-fm! {:site-dir (str site)
                                    :set      ["draft=true" "sticky=-5"]
                                    :add-tag  "clojure"
                                    :args     ["01.Guide\\**\\*.md"
                                               "content/01.Guide/10.edn-doc.md"]}))]
          (is (= 2 (:matched result)) "duplicate paths are deduplicated")
          (is (= 2 (:updated result)))
          (let [edn-raw (slurp (fs/file edn-f))
                edn-fm  (:front-matter (fm/read-file edn-f))
                nofm-fm (:front-matter (fm/read-file nofm-f))]
            (is (not (re-find #"(?<!\r)\n" edn-raw)) "EDN CRLF preserved")
            (is (str/includes? edn-raw ";; keep"))
            (is (= {:title "EDN" :tags ["a" "clojure"] :draft true :sticky -5} edn-fm))
            (is (= {:draft true :sticky -5 :tags ["clojure"]} nofm-fm))))))))

(deftest new-post-variant-and-scanned-content-collision-and-bad-config
  (with-temp-site
    (fn [site]
      ;; Un-ledgered file in content/ owning /pages/111111/ + tombstone owning /pages/222222/
      (let [gdir (fs/path site "content" "01.Guide")]
        (fs/create-dirs gdir)
        (spit (fs/file gdir "10.existing.md")
              "---\ntitle: Existing\ndate: \"2026-01-01 00:00:00\"\npermalink: /pages/111111/\ncategories:\n  - Guide\ntags: []\n---\n")
        (spit (fs/file site "permalinks.edn")
              (pr-str {:version 1
                       :permalinks {}
                       :tombstones {"/pages/222222/" {:retired "2026-01-01"}}}))
        (let [seq-hex (atom ["111111" "222222" "333333"])]
          (with-redefs [u/random-hex (fn [_]
                                       (let [v (first @seq-hex)]
                                         (swap! seq-hex rest)
                                         v))]
            (let [post (:result (quietly-out
                                 #(scaffold/new! {:site-dir (str site)
                                                  :post     true
                                                  :title    "Fresh Post"
                                                  :date     "2026-09-01 08:00:00"})))
                  pvar (:result (quietly-out
                                 #(scaffold/new! {:site-dir   (str site)
                                                  :variant-of "content/_posts/2026-09-01-fresh-post.md"
                                                  :lang       "zh-Hans"
                                                  :title      "新文章"})))
                  ledger (edn/read-string (slurp (fs/file site "permalinks.edn")))]
              (is (= "/pages/333333/" (:permalink post))
                  "skips both un-ledgered content/ permalink and tombstoned permalink")
              (is (= "_posts/2026-09-01-fresh-post.zh-Hans.md" (:rel-path pvar)))
              (is (= "/pages/333333/" (:permalink pvar)))
              (is (contains? (:tombstones ledger) "/pages/222222/")
                  "existing tombstones survive ledger update")))))))

  (testing "fatal site.edn config error aborts new! and edit-fm! cleanly"
    (with-temp-site
      {:langs {:default :klingon}}
      (fn [site]
        (thrown-exit-1 #(quietly-out
                         (fn [] (scaffold/new! {:site-dir (str site) :dir "01.Guide" :title "Fail"}))))
        (let [f (fs/path site "content" "01.Guide" "10.a.md")]
          (fs/create-dirs (fs/parent f))
          (spit (fs/file f) "---\ntitle: A\n---\n")
          (thrown-exit-1 #(quietly-out
                           (fn [] (scaffold/edit-fm! {:site-dir (str site)
                                                      :set      "draft=true"
                                                      :args     ["01.Guide/10.a.md"]})))))))))


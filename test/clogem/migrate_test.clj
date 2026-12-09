;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.migrate-test
  "Phase 5 migration tool (`clogem.migrate`): byte-for-byte front-matter and
  legacy 16-char permalink preservation, `.vuepress/public/` copy, canonical
  `permalinks.edn` generation, giscus strict-mode SHA-1 markers, config/plugin/
  vdoing-key/front-matter/container audit, dry-run, and safety refusals."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.i18n :as i18n]
            [clogem.migrate :as migrate]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Helpers

(defn- with-tmp
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-migrate"})]
    (try (f dir)
         (finally (fs/delete-tree dir)))))

(defn- write-files!
  [root files]
  (doseq [[rel content] files
          :let [p (fs/path root rel)]]
    (fs/create-dirs (fs/parent p))
    (if (bytes? content)
      (fs/write-bytes p content)
      (spit (fs/file p) content))))

(defn- run-captured
  [opts]
  (let [res (atom nil)
        out (with-out-str (reset! res (migrate/run! opts)))]
    [@res out]))

(defn- fail-ex
  [opts]
  (try (with-out-str (migrate/run! opts))
       nil
       (catch clojure.lang.ExceptionInfo e e)))

;; ---------------------------------------------------------------------------
;; Fixtures

(def ^:private legacy-article-crlf
  (str "---\r\n"
       "# hand-written comment preserved verbatim\r\n"
       "title: Legacy Vdoing Post\r\n"
       "date: 2021-04-12 08:15:00\r\n"
       "permalink: /pages/49934f4419901b95/\r\n"
       "categories:\r\n"
       "  - Guide\r\n"
       "tags:\r\n"
       "  - vdoing\r\n"
       "---\r\n\r\n"
       "Body with *markdown* and `legacy` formatting.\r\n\r\n"
       "::: tip Supported\r\n"
       "Keep me.\r\n"
       ":::\r\n\r\n"
       "::: left\r\n"
       "Left aligned.\r\n"
       ":::\r\n"))

(def ^:private audit-article
  (str "---\n"
       "title: Audited Article\n"
       "date: 2022-06-01 10:00:00\n"
       "permalink: /pages/a1b2c3/\n"
       "navbar: false\n"
       "search: false\n"
       "sidebar: 'auto'\n"
       "---\n\n"
       "Intro paragraph.\n\n"
       "::: tabs\n"
       "@tab First\n"
       "Inside tabs\n"
       ":::\n\n"
       "::: demo-block\n"
       "Demo content\n"
       ":::\n\n"
       "```markdown\n"
       "::: fake-inside-backticks\n"
       "not a real container\n"
       ":::\n"
       "```\n\n"
       "~~~\n"
       "::: fake-inside-tildes\n"
       "also inside a fenced code block\n"
       "~~~\n\n"
       "::: warning Valid Warning\n"
       "Supported.\n"
       ":::\n\n"
       "::: cardList 2\n"
       "```yaml\n"
       "- name: One\n"
       "```\n"
       ":::\n\n"
       "::: cardImgList 2\n"
       "```yaml\n"
       "- name: Two\n"
       "```\n"
       ":::\n"))

(def ^:private sample-config-js
  (str "module.exports = {\n"
       "  title: 'My Vdoing Notes',\n"
       "  description: 'Knowledge base migrated from vdoing',\n"
       "  base: '/notes/',\n"
       "  theme: 'vdoing',\n"
       "  // commented-out plugin must NOT be flagged:\n"
       "  // plugins: ['vuepress-plugin-flowchart'],\n"
       "  /* 'vuepress-plugin-mathjax' */\n"
       "  themeConfig: {\n"
       "    pageStyle: 'card',\n"
       "    sidebarOpen: false,\n"
       "    docsRepo: 'user/repo',\n"
       "    searchMaxSuggestions: 10,\n"
       "    displayAllHeaders: true,\n"
       "    navbar: false,\n"
       "    algolia: { apiKey: 'abc', indexName: 'docs' },\n"
       "    sidebar: { mode: 'structuring', collapsable: false },\n"
       "    smoothScroll: true,\n"
       "    nav: [{ text: 'Home', link: '/', target: '_blank', rel: 'noopener' }],\n"
       "  },\n"
       "  plugins: [\n"
       "    'baidu-autopush',\n"
       "    ['vuepress-plugin-tabs'],\n"
       "    ['one-click-copy', { copySelector: [] }],\n"
       "    ['@vuepress/last-updated'],\n"
       "    'vuepress-plugin-zooming',\n"
       "    '@vssue/vuepress-plugin-vssue',\n"
       "  ],\n"
       "};\n"))

(def ^:private sample-plugins-sub-js
  (str "module.exports = [\n"
       "  'vuepress-plugin-baidu-tongji',\n"
       "  'vuepress-plugin-fulltext-search',\n"
       "  'vuepress-plugin-mermaidjs',\n"
       "];\n"))

;; ---------------------------------------------------------------------------
;; Tests

(deftest preserves-markdown-bytes-public-assets-ledger-and-starter-config
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "vdoing-repo")
            dst (fs/path tmp "clogem-site")
            png-bytes (byte-array [137 80 78 71 13 10 26 10 1 2 3])]
        (write-files!
         src
         {"docs/.vuepress/config.js"                 sample-config-js
          "docs/.vuepress/config/plugins.js"         sample-plugins-sub-js
          "docs/.vuepress/public/img/banner.png"     png-bytes
          "docs/.vuepress/public/CNAME"              "notes.example\n"
          "docs/.vuepress/public/.DS_Store"          "junk"
          "docs/01.Guide/01.legacy.md"               legacy-article-crlf
          "docs/01.Guide/02.audited.md"              audit-article
          "docs/_posts/2020-05-01-old.md"            "---\ntitle: Old Post\ndate: 2020-05-01 12:00:00\npermalink: /pages/0123456789abcdef/\n---\n\nOld.\n"
          "docs/00.Catalogue/01.Guide.md"            "---\ntitle: Guide\npermalink: /pages/cat001/\narticle: false\npageComponent:\n  name: Catalogue\n  data:\n    path: 01.Guide\n---\n"
          "docs/@pages/categoriesPage.md"            "---\ncategoriesPage: true\ntitle: Categories\npermalink: /categories/\narticle: false\n---\n"
          "docs/index.md"                            "---\nhome: true\ntitle: Home\n---\n\nWelcome.\n"
          ;; ignored dirs & OS junk under docs/
          "docs/node_modules/pkg/index.md"           "# ignore me\n"
          "docs/.git/HEAD"                           "ref: refs/heads/main\n"
          "docs/dist/index.html"                     "<html/>\n"
          "docs/.DS_Store"                           "junk"})
        (let [[res out] (run-captured {:from (str src) :to (str dst)})]
          (testing "content files copied verbatim with ignored dirs and junk excluded"
            (is (= ["00.Catalogue/01.Guide.md"
                    "01.Guide/01.legacy.md"
                    "01.Guide/02.audited.md"
                    "@pages/categoriesPage.md"
                    "_posts/2020-05-01-old.md"
                    "index.md"]
                   (:copied-files res)))
            (is (every? #(not (str/includes? % "\\")) (:copied-files res))
                "all reported paths normalized with `/` on Windows")
            (is (= (vec (.getBytes legacy-article-crlf "UTF-8"))
                   (vec (fs/read-all-bytes (fs/path dst "content" "01.Guide" "01.legacy.md"))))
                "legacy 16-char permalink, CRLF, comments and front matter preserved byte-for-byte")
            (is (not (fs/exists? (fs/path dst "content" ".vuepress"))))
            (is (not (fs/exists? (fs/path dst "content" "node_modules"))))
            (is (not (fs/exists? (fs/path dst "content" ".git"))))
            (is (not (fs/exists? (fs/path dst "content" "dist"))))
            (is (not (fs/exists? (fs/path dst "content" ".DS_Store")))))

          (testing ".vuepress/public/ copied to public/ and wired into starter site.edn"
            (is (= ["CNAME" "img/banner.png"] (:copied-static res)))
            (is (= (vec png-bytes)
                   (vec (fs/read-all-bytes (fs/path dst "public" "img" "banner.png")))))
            (is (not (fs/exists? (fs/path dst "public" ".DS_Store"))))
            (is (true? (:config-written? res)))
            (let [site-edn (edn/read-string (slurp (fs/file dst "site.edn")))]
              (is (= "My Vdoing Notes" (get-in site-edn [:site :title])))
              (is (= "Knowledge base migrated from vdoing" (get-in site-edn [:site :description])))
              (is (= "/notes/" (get-in site-edn [:site :base])))
              (is (= "public" (get-in site-edn [:content :static-dir]))))
            (testing "starter site.edn loads cleanly through config/load-config"
              (let [[_ ds] (diag/collecting (config/load-config (str dst)))]
                (is (empty? (diag/errors ds)) (pr-str ds))
                (is (empty? (diag/warnings ds)) (pr-str ds)))))

          (testing "permalinks.edn matches clogem-press canonical ledger schema"
            (let [ledger (edn/read-string (slurp (fs/file dst "permalinks.edn")))]
              (is (= 1 (:version ledger)))
              (is (= {} (:tombstones ledger)))
              (is (= #{"/pages/49934f4419901b95/"
                       "/pages/a1b2c3/"
                       "/pages/0123456789abcdef/"
                       "/pages/cat001/"}
                     (set (keys (:permalinks ledger)))))
              (is (= {:key "/01.Guide|1|legacy"
                      :langs ["en"]
                      :paths ["01.Guide/01.legacy.md"]}
                     (get-in ledger [:permalinks "/pages/49934f4419901b95/"])))
              (is (= {:key "_posts||2020-05-01-old"
                      :langs ["en"]
                      :paths ["_posts/2020-05-01-old.md"]}
                     (get-in ledger [:permalinks "/pages/0123456789abcdef/"])))
              (is (= (:permalinks ledger) (:permalinks res)))))

          (testing "giscus strict-mode SHA-1 markers use bare permalink (no :base)"
            (let [markers (:giscus-markers res)
                  by-file (into {} (map (juxt :file identity)) markers)
                  legacy  (get by-file "01.Guide/01.legacy.md")
                  want-sha (u/sha1-hex "/pages/49934f4419901b95/")]
              ;; Catalogue, @pages/, and home are excluded from giscus threads
              (is (= ["01.Guide/01.legacy.md"
                      "01.Guide/02.audited.md"
                      "_posts/2020-05-01-old.md"]
                     (mapv :file markers)))
              (is (= "/pages/49934f4419901b95/" (:term legacy)))
              (is (= want-sha (:sha1 legacy)))
              (is (= (str "<!-- sha1: " want-sha " -->") (:marker legacy)))
              (is (str/includes? out (:marker legacy)))))

          (testing "end-to-end: migrated site builds with legacy 16-char permalink and public/ files"
            (binding [diag/*sink* (atom []) *err* (java.io.StringWriter.)]
              (with-out-str
                (cli/build {:site-dir (str dst)
                            :out (str (fs/path dst "dist"))
                            :no-write true
                            :no-search true
                            :no-highlight true})))
            (is (fs/regular-file? (fs/path dst "dist" "pages" "49934f4419901b95" "index.html")))
            (is (fs/regular-file? (fs/path dst "dist" "img" "banner.png")))))))))

(deftest audits-plugins-vdoing-keys-front-matter-and-containers
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "docs-direct")
            dst (fs/path tmp "out-site")]
        ;; Direct docs root (no `docs/` subdirectory)
        (write-files!
         src
         {".vuepress/config.js"         sample-config-js
          ".vuepress/config/plugins.js" sample-plugins-sub-js
          "01.Guide/01.audit.md"        audit-article
          "01.Guide/02.auto.md"         "---\ntitle: Unquoted Auto\npermalink: /pages/auto01/\nsidebar: auto\n---\n\nPlain.\n"})
        (let [[res out] (run-captured {:from (str src) :to (str dst)})
              plugin-ids (set (map :plugin (:plugins res)))
              tk         (:theme-keys res)
              dropped    (set (map :key (:dropped tk)))
              deferred   (set (map :key (:deferred tk)))
              implicit   (set (map :key (:implicit tk)))
              mapped     (into {} (map (juxt :key :target)) (:mapped tk))]
          (testing "plugins detected across config.js and config/plugins.js; commented plugins ignored"
            (is (contains? plugin-ids "baidu-autopush"))
            (is (contains? plugin-ids "baidu-tongji"))
            (is (contains? plugin-ids "tabs"))
            (is (contains? plugin-ids "zooming"))
            (is (contains? plugin-ids "one-click-copy"))
            (is (contains? plugin-ids "last-updated"))
            (is (contains? plugin-ids "fulltext-search"))
            (is (contains? plugin-ids "algolia"))
            (is (contains? plugin-ids "vssue"))
            (is (contains? plugin-ids "mermaid"))
            (is (not (contains? plugin-ids "flowchart")) "commented-out // plugin ignored")
            (is (not (contains? plugin-ids "mathjax")) "commented-out /* */ plugin ignored"))

          (testing "vdoing themeConfig keys classified directly from config/vdoing-keys"
            (is (= #{"searchMaxSuggestions" "displayAllHeaders" "target" "rel"} dropped))
            (is (= #{"navbar" "algolia"} deferred))
            (is (= #{"sidebar" "smoothScroll"} implicit))
            (is (= [:theme :page-style] (get mapped "pageStyle")))
            (is (= [:theme :sidebar-collapsed] (get mapped "sidebarOpen")))
            (is (= [:content :edit-link :repo] (get mapped "docsRepo")))
            (is (= [:nav] (get mapped "nav"))))

          (testing "deferred and removed front-matter keys flagged"
            (let [fm-notes (:front-matter-notes res)]
              (is (= [["01.Guide/01.audit.md" :navbar :deferred]
                      ["01.Guide/01.audit.md" :search :deferred]
                      ["01.Guide/01.audit.md" :sidebar :removed]
                      ["01.Guide/02.auto.md"  :sidebar :removed]]
                     (mapv (juxt :file :key :status) fm-notes)))))

          (testing "unsupported custom containers flagged while fenced code blocks & supported containers ignored"
            (let [cs (:unsupported-containers res)]
              (is (= ["tabs" "demo-block"] (mapv :name cs)))
              (is (every? #(= "01.Guide/01.audit.md" (:file %)) cs))
              (is (every? pos-int? (map :line cs)))))

          (testing "starter site.edn omits :static-dir when .vuepress/public is absent"
            (let [site-edn (edn/read-string (slurp (fs/file dst "site.edn")))]
              (is (nil? (get-in site-edn [:content :static-dir])))))

          (testing "report prints key sections"
            (is (str/includes? out "Plugins detected"))
            (is (str/includes? out "vdoing themeConfig keys audit"))
            (is (str/includes? out "Front-matter audit notes"))
            (is (str/includes? out "Unsupported custom containers"))))))))

(deftest giscus-map-writes-checklist-and-deduplicates-shared-permalinks
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "src")
            dst (fs/path tmp "dst")
            gmap (fs/path tmp "out" "giscus-checklist.md")]
        (write-files!
         src
         {"docs/01.Guide/01.intro.md"         "---\ntitle: Intro\npermalink: /pages/shared01/\n---\n\nEN.\n"
          "docs/01.Guide/01.intro.zh-Hans.md" "---\ntitle: 简介\npermalink: /pages/shared01/\n---\n\nZH.\n"
          "docs/01.Guide/02.quiet.md"         "---\ntitle: No Comments\npermalink: /pages/quiet01/\ncomment: false\n---\n\nQuiet.\n"})
        (let [[res _] (run-captured {:from (str src) :to (str dst) :giscus-map (str gmap)})
              want-sha (u/sha1-hex "/pages/shared01/")]
          (is (= 1 (count (:giscus-markers res))) "shared permalink emits one discussion marker; comment: false skipped")
          (is (= (str "<!-- sha1: " want-sha " -->") (:marker (first (:giscus-markers res)))))
          (is (fs/regular-file? gmap))
          (let [text (slurp (fs/file gmap))]
            (is (str/includes? text "/pages/shared01/"))
            (is (str/includes? text (str "<!-- sha1: " want-sha " -->")))))))))

(deftest dry-run-writes-nothing-and-preserves-full-audit
  (with-tmp
    (fn [tmp]
      (let [src  (fs/path tmp "src")
            dst  (fs/path tmp "dst-never-created")
            gmap (fs/path tmp "giscus-never-created.md")]
        (write-files!
         src
         {"docs/.vuepress/config.js"          sample-config-js
          "docs/.vuepress/public/favicon.ico" "ico"
          "docs/01.Guide/01.a.md"             audit-article})
        (let [[res out] (run-captured {:from (str src)
                                       :to (str dst)
                                       :dry-run true
                                       :write-config true
                                       :giscus-map (str gmap)})]
          (is (true? (:dry-run? res)))
          (is (false? (:config-written? res)))
          (is (= ["01.Guide/01.a.md"] (:copied-files res)))
          (is (= ["favicon.ico"] (:copied-static res)))
          (is (= 1 (count (:giscus-markers res))))
          (is (seq (:plugins res)))
          (is (seq (:unsupported-containers res)))
          (is (str/includes? out "[dry-run]"))
          (is (not (fs/exists? dst)) "dry-run must not create target directory")
          (is (not (fs/exists? gmap)) "dry-run must not write --giscus-map"))))))

(deftest respects-existing-site-edn-and-permalinks-edn-unless-write-config
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "src")
            dst (fs/path tmp "dst")]
        (write-files!
         src
         {"docs/.vuepress/config.js" "module.exports = { title: 'New Title' };\n"
          "docs/01.Guide/01.a.md"    "---\ntitle: A\npermalink: /pages/aaa111/\n---\n\nHi.\n"})
        (write-files!
         dst
         {"site.edn"       "{:site {:title \"Existing\"}}\n"
          "permalinks.edn" "{:version 1 :permalinks {} :tombstones {\"/pages/old/\" {:reason \"gone\"}}}\n"})
        (let [[res1 _] (run-captured {:from (str src) :to (str dst)})]
          (is (false? (:config-written? res1)))
          (is (= "{:site {:title \"Existing\"}}\n" (slurp (fs/file dst "site.edn"))))
          (is (str/includes? (slurp (fs/file dst "permalinks.edn")) "/pages/old/")
              "existing permalinks.edn is not overwritten"))
        (let [[res2 _] (run-captured {:from (str src) :to (str dst) :write-config true})]
          (is (true? (:config-written? res2)))
          (is (= "New Title" (get-in (edn/read-string (slurp (fs/file dst "site.edn"))) [:site :title]))))))))

(deftest refuses-missing-source-and-recursive-targets
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "vdoing")
            f   (fs/path tmp "plain-file.txt")]
        (write-files! src {"docs/01.Guide/01.a.md" "---\ntitle: A\n---\n"})
        (spit (fs/file f) "hello")
        (testing "missing :from"
          (let [e (fail-ex {:to (str (fs/path tmp "out"))})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "--from"))))
        (testing "non-existent :from"
          (let [e (fail-ex {:from (str (fs/path tmp "nope")) :to (str (fs/path tmp "out"))})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))))
        (testing ":from is a regular file"
          (let [e (fail-ex {:from (str f) :to (str (fs/path tmp "out"))})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))))
        (testing ":to equals :from"
          (let [e (fail-ex {:from (str src) :to (str src)})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "must not be the same as or inside"))))
        (testing ":to inside :from"
          (let [e (fail-ex {:from (str src) :to (str (fs/path src "docs" "nested"))})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "must not be the same as or inside"))))))))

(deftest nav-labels-do-not-trigger-false-positive-plugins
  (with-tmp
    (fn [tmp]
      (let [src (fs/path tmp "src")
            dst (fs/path tmp "dst")]
        (write-files!
         src
         {"docs/.vuepress/config.js"
          (str "module.exports = {\n"
               "  title: 'Clean Site',\n"
               "  themeConfig: {\n"
               "    nav: [\n"
               "      { text: 'Search', link: '/search/' },\n"
               "      { text: 'Tabs', link: '/tabs/' },\n"
               "      { text: 'Feed', link: '/feed/' },\n"
               "      { text: 'Sitemap', link: '/sitemap/' },\n"
               "    ],\n"
               "  },\n"
               "};\n")
          "docs/01.Guide/01.a.md" "---\ntitle: A\npermalink: /pages/clean1/\n---\n\nBody.\n"})
        (let [[res _] (run-captured {:from (str src) :to (str dst)})]
          (is (= [] (:plugins res))))))))

(deftest root-readme-maps-to-index-md-respects-index-precedence-and-flags-nested-readme
  (with-tmp
    (fn [tmp]
      (testing "root docs/README(.<lang>).md maps to content/index(.<lang>).md when index*.md is absent"
        (let [src (fs/path tmp "vdoing-readme")
              dst (fs/path tmp "clogem-readme")]
          (write-files!
           src
           {"docs/README.md"         "---\nhome: true\nheroText: Vdoing Home\ntagline: Migrated cleanly\n---\n\nWelcome home.\n"
            "docs/README.zh-Hans.md" "---\nhome: true\nheroText: Vdoing 首页\ntagline: 迁移成功\n---\n\n欢迎。\n"
            "docs/01.Guide/README.md" "---\ntitle: Guide Intro\n---\n\nUnnumbered nested README.\n"
            "docs/01.Guide/01.first.md" "---\ntitle: First Step\ndate: 2023-01-01 00:00:00\npermalink: /pages/f11111/\n---\n\nStep 1.\n"})
          (let [[dry-res dry-out] (run-captured {:from (str src) :to (str dst) :dry-run true})]
            (is (= [{:from "README.md" :to "index.md"}
                    {:from "README.zh-Hans.md" :to "index.zh-Hans.md"}]
                   (:renamed-files dry-res)))
            (is (str/includes? dry-out "README.md → index.md (would rename)") dry-out)
            (is (not (fs/exists? dst))))
          (let [[res out] (run-captured {:from (str src) :to (str dst)})]
            (is (= [{:from "README.md" :to "index.md"}
                    {:from "README.zh-Hans.md" :to "index.zh-Hans.md"}]
                   (:renamed-files res)))
            (is (= ["01.Guide/01.first.md"
                    "01.Guide/README.md"
                    "index.md"
                    "index.zh-Hans.md"]
                   (:copied-files res)))
            (is (fs/regular-file? (fs/path dst "content" "index.md")))
            (is (fs/regular-file? (fs/path dst "content" "index.zh-Hans.md")))
            (is (not (fs/exists? (fs/path dst "content" "README.md"))))
            (is (str/includes? out "README.md → index.md") out)
            (testing "nested 01.Guide/README.md is flagged in :front-matter-notes"
              (let [notes (:front-matter-notes res)]
                (is (= 1 (count notes)) (pr-str notes))
                (is (= "01.Guide/README.md" (:file (first notes))))
                (is (= :skipped (:status (first notes))))
                (is (re-find #"README\.md" (:note (first notes))))
                (is (re-find #"00\.intro\.md|Catalogue" (:note (first notes))))))
            (testing "migrated root README.md renders as homepage in build"
              (binding [diag/*sink* (atom []) *err* (java.io.StringWriter.)]
                (with-out-str
                  (cli/build {:site-dir (str dst)
                              :out (str (fs/path dst "dist"))
                              :no-write true
                              :no-search true
                              :no-highlight true})))
              (is (str/includes? (slurp (fs/file dst "dist" "index.html")) "Vdoing Home"))
              (is (str/includes? (slurp (fs/file dst "dist" "zh-Hans" "index.html")) "Vdoing 首页"))))))

      (testing "existing docs/index.md takes precedence over docs/README.md"
        (let [src (fs/path tmp "vdoing-both")
              dst (fs/path tmp "clogem-both")]
          (write-files!
           src
           {"docs/index.md"  "---\nhome: true\nheroText: Explicit Index\n---\n"
            "docs/README.md" "# Repo README inside docs\n"
            "docs/01.Guide/01.a.md" "---\ntitle: A\ndate: 2023-01-01 00:00:00\npermalink: /pages/b22222/\n---\n\nHi.\n"})
          (let [[res _] (run-captured {:from (str src) :to (str dst)})]
            (is (= [] (:renamed-files res)))
            (is (= ["01.Guide/01.a.md" "README.md" "index.md"] (:copied-files res)))
            (is (str/includes? (slurp (fs/file dst "content" "index.md")) "Explicit Index"))
            (is (str/includes? (slurp (fs/file dst "content" "README.md")) "Repo README inside docs"))))))))

(deftest author-href-compatibility-in-config-i18n-and-front-matter
  (with-tmp
    (fn [tmp]
      (let [[cfg ds] (diag/collecting
                      (do (write-files!
                           tmp
                           {"site.edn" (pr-str {:site {:title "Evan's Blog"
                                                       :url "https://evan.example"
                                                       :author {:name "Evan Xu"
                                                                :href "https://github.com/xugaoyi"}}
                                                :search {:provider :none}
                                                :highlight {:provider :none}})
                            "content/01.Guide/01.a.md"
                            "---\ntitle: Site Author Post\ndate: 2023-05-01 10:00:00\npermalink: /pages/au0001/\n---\n\nBody.\n"
                            "content/01.Guide/02.b.md"
                            (str "---\ntitle: FM Author Post\ndate: 2023-05-02 10:00:00\npermalink: /pages/au0002/\n"
                                 "author:\n  name: Jane Coder\n  href: https://github.com/janecoder\n---\n\nBody.\n")})
                          (config/load-config (str tmp))))
            ctx {:cfg cfg :lang :en}]
        (testing "config accepts :href and \"href\" in :site :author with zero warnings"
          (is (empty? (diag/errors ds)) (pr-str ds))
          (is (empty? (diag/warnings ds)) (pr-str ds)))
        (testing "string-keyed {\"name\" ... \"href\" ...} in :site :author is also warning-free"
          (let [dir2 (fs/path tmp "str-author")]
            (write-files! dir2 {"site.edn" (pr-str {:site {:author {"name" "Evan Xu"
                                                                    "href" "https://github.com/xugaoyi"}}})})
            (let [[_ ds2] (diag/collecting (config/load-config (str dir2)))]
              (is (empty? (diag/errors ds2)) (pr-str ds2))
              (is (empty? (diag/warnings ds2)) (pr-str ds2)))))
        (testing "i18n/resolve-author resolves :href and \"href\", with :link taking precedence"
          (is (= {:name "Evan Xu" :link "https://github.com/xugaoyi"}
                 (i18n/resolve-author ctx {:name "Evan Xu" :href "https://github.com/xugaoyi"})))
          (is (= {:name "Evan Xu" :link "https://github.com/xugaoyi"}
                 (i18n/resolve-author ctx {"name" "Evan Xu" "href" "https://github.com/xugaoyi"})))
          (is (= {:name "Evan Xu" :link "https://preferred.example"}
                 (i18n/resolve-author ctx {:name "Evan Xu"
                                           :link "https://preferred.example"
                                           :href "https://fallback.example"}))))
        (testing "rendered article pages emit <a href=...> for both site :author :href and front-matter author.href"
          (binding [diag/*sink* (atom []) *err* (java.io.StringWriter.)]
            (with-out-str
              (cli/build {:site-dir (str tmp)
                          :out (str (fs/path tmp "dist"))
                          :no-write true
                          :no-search true
                          :no-highlight true})))
          (let [html1 (slurp (fs/file tmp "dist" "pages" "au0001" "index.html"))
                html2 (slurp (fs/file tmp "dist" "pages" "au0002" "index.html"))]
            (is (str/includes? html1 "<a href=\"https://github.com/xugaoyi\">Evan Xu</a>"))
            (is (str/includes? html2 "<a href=\"https://github.com/janecoder\">Jane Coder</a>"))))))))



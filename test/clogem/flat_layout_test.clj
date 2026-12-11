;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.flat-layout-test
  "First-class flattened directory layout (`:content {:dir \".\"}`) tests across
  all 4 site morphologies (`kb-blog`, `kb-only`, `blog-only`, `docs-site`),
  scaffolding (`bb new`), `dev` watcher anti-loop exclusions (`watch-specs`,
  `watched-event?`, `dir-to-watch?`, `tree-files`, `poll-watch!`), `:static-pages`
  containment, and direct dogfooding of the repository's own `docs/` tree."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.scaffold :as scaffold]
            [clogem.static-pages :as static-pages]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Helpers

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

(defn- quiet
  [f]
  (binding [*out* (java.io.StringWriter.)
            *err* (java.io.StringWriter.)]
    (f)))

(defn- base-flat-edn
  [extra]
  (u/deep-merge
   {:site       {:title "Flat Site"
                 :url   "https://alice.example"
                 :base  "/"}
    :langs      {:default  :en
                 :enabled  [:en :zh-Hans]}
    :content    {:dir          "."
                 :static-dir   "public"
                 :edit-link    {:repo   "alice/notes"
                                :branch "main"}
                 :history-link true}
    :theme      {:preset        :nord-ink
                 :presets       [:default :nord-ink]
                 :custom-themes [{:id     :nord-ink
                                  :css    "themes/nord-ink.css"
                                  :swatch "#5e81ac"
                                  :label  "Nord Ink"}]}
    :static-pages [{:id       "cv"
                    :dir      "static-pages/cv"
                    :prefix   "cv~/"
                    :label    "CV"
                    :position :navbar}]
    :search     {:provider :none}
    :highlight  {:provider :none}}
   extra))

(def ^:private shared-infra-files
  {"README.md"
   "# Repository README\n\nThis top-level README must NEVER be scanned as a site article.\n"

   "CHANGELOG.md"
   "# Changelog\n\n## 0.4.0\n- Flattened layout support.\n"

   "public/CNAME"
   "alice.example\n"

   "public/.nojekyll"
   ""

   "assets/logo.svg"
   "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"></svg>\n"

   "overrides/custom.css"
   ":root { --clogem-flat-test: 1; }\n"

   "themes/nord-ink.css"
   "[data-theme=\"nord-ink\"] { --accentColor: #5e81ac; }\n"

   "static-pages/cv/index.html"
   "<!doctype html><html><head><title>CV</title></head><body><h1>Curriculum Vitae</h1></body></html>\n"

   "scripts/helper.clj"
   "(println \"helper\")\n"})

(def ^:private index-pages-files
  {"@pages/categoriesPage.md"
   "---\ncategoriesPage: true\ntitle: Categories\npermalink: /categories/\narticle: false\n---\n"
   "@pages/tagsPage.md"
   "---\ntagsPage: true\ntitle: Tags\npermalink: /tags/\narticle: false\n---\n"
   "@pages/archivesPage.md"
   "---\narchivesPage: true\ntitle: Archives\npermalink: /archives/\narticle: false\n---\n"})

(def ^:private catalogue-and-guide-files
  {"00.Catalogue/10.guide.md"
   (str "---\n"
        "pageComponent:\n"
        "  name: Catalogue\n"
        "  data:\n"
        "    path: 01.Guide\n"
        "    description: Guide catalogue\n"
        "title: Guide\n"
        "date: \"2026-03-01 10:00:00\"\n"
        "permalink: /guide/\n"
        "article: false\n"
        "---\n")

   "01.Guide/10.intro.md"
   (str "---\n"
        "title: Flat Intro\n"
        "date: \"2026-03-02 10:00:00\"\n"
        "permalink: /pages/f10001/\n"
        "categories:\n"
        "  - Guide\n"
        "tags:\n"
        "  - flat\n"
        "---\n\n"
        "## Welcome\n\nFlattened knowledge-base note.\n")

   "01.Guide/10.intro.zh-Hans.md"
   (str "---\n"
        "title: 扁平目录简介\n"
        "date: \"2026-03-02 10:00:00\"\n"
        "permalink: /pages/f10001/\n"
        "categories:\n"
        "  - Guide\n"
        "tags:\n"
        "  - flat\n"
        "---\n\n"
        "## 欢迎\n\n扁平化目录结构文章。\n")})

(def ^:private post-files
  {"_posts/2026-03-05-flat-release.md"
   (str "---\n"
        "title: Flat Release Notes\n"
        "date: \"2026-03-05 12:00:00\"\n"
        "permalink: /pages/p10001/\n"
        "categories:\n"
        "  - Notes\n"
        "tags:\n"
        "  - news\n"
        "---\n\n"
        "A dated blog post sitting directly under `<site>/_posts/`.\n")})

;; ---------------------------------------------------------------------------
;; 1. All 4 site morphologies in flattened `:content {:dir "."}` layout

(deftest flat-layout-works-across-all-four-site-morphologies
  (let [morphologies
        [{:id       :kb-blog
          :cfg      (base-flat-edn {:content {:category true :tag true :archive true}})
          :files    (merge shared-infra-files
                           index-pages-files
                           catalogue-and-guide-files
                           post-files
                           {"index.md"
                            "---\nhome: true\ntitle: Home\n---\n\nKB + Blog home.\n"})
          :articles 3
          :check-pl "/pages/f10001/"
          :edit-rel "01.Guide/10.intro.md"}

         {:id       :kb-only
          :cfg      (base-flat-edn {:content {:category true :tag true :archive true}})
          :files    (merge shared-infra-files
                           index-pages-files
                           catalogue-and-guide-files
                           {"index.md"
                            "---\nhome: true\ntitle: KB Home\npostList: none\n---\n\nKB-only home.\n"})
          :articles 2
          :check-pl "/pages/f10001/"
          :edit-rel "01.Guide/10.intro.md"}

         {:id       :blog-only
          :cfg      (base-flat-edn {:content {:category true :tag true :archive true}})
          :files    (merge shared-infra-files
                           index-pages-files
                           post-files
                           {"index.md"
                            "---\nhome: true\ntitle: Blog Home\npostList: detailed\n---\n"})
          :articles 1
          :check-pl "/pages/p10001/"
          :edit-rel "_posts/2026-03-05-flat-release.md"}

         {:id       :docs-site
          :cfg      (base-flat-edn {:content {:category false
                                              :tag      false
                                              :archive  false
                                              :edit-link {:repo   "alice/monorepo"
                                                          :branch "main"
                                                          :dir    "docs"}}})
          :files    (merge shared-infra-files
                           {"index.md"
                            "---\nhome: true\ntitle: Docs Home\npostList: none\nhideRightBar: true\n---\n\nDocs landing.\n"
                            "01.Docs/10.overview.md"
                            (str "---\n"
                                 "title: Docs Overview\n"
                                 "date: \"2026-03-03 09:00:00\"\n"
                                 "permalink: /pages/d10001/\n"
                                 "---\n\n"
                                 "## Overview\n\nDocumentation page.\n")})
          :articles 1
          :check-pl "/pages/d10001/"
          :edit-rel "docs/01.Docs/10.overview.md"
          :repo     "alice/monorepo"}]]

    (doseq [{:keys [id cfg files articles check-pl edit-rel repo]
             :or   {repo "alice/notes"}} morphologies]
      (testing (str "flattened morphology " (name id))
        (with-temp-dir (str "clogem-flat-" (name id) "-")
          (fn [dir]
            (write-files! dir files)
            (spit (fs/file dir "site.edn") (pr-str cfg))
            (let [[loaded ds] (diag/collecting (config/load-config (str dir)))]
              (is (empty? ds) (str "load-config diagnostics for " id ": " (pr-str ds)))
              (is (true? (config/flat-content? loaded)))
              (is (= "." (config/site-rel loaded (config/content-dir loaded)))))

            ;; First build writes permalinks.edn cleanly; doctor must then pass with 0 warnings, 0 errors
            (let [res (quiet #(cli/build {:site-dir     (str dir)
                                          :no-search    true
                                          :no-highlight true}))
                  doc (quiet #(cli/doctor {:site-dir (str dir)}))]
              (is (= articles (:articles res)) (str "expected exact article count for " id " (README.md/CHANGELOG.md/static-pages/scripts ignored)"))
              (is (empty? (:warnings doc)) (pr-str (:warnings doc)))
              (is (empty? (:errors doc)) (pr-str (:errors doc)))
              (is (not (fs/exists? (fs/path dir "content"))) "build must never create a content/ directory in flat mode")
              (is (fs/regular-file? (fs/path dir "dist" "CNAME")))
              (is (fs/regular-file? (fs/path dir "dist" "assets" "logo.svg")))
              (is (fs/regular-file? (fs/path dir "dist" "clogem" "overrides" "custom.css")))
              (is (fs/regular-file? (fs/path dir "dist" "clogem" "themes" "nord-ink.css")))
              (is (fs/regular-file? (fs/path dir "dist" "cv~" "index.html")))

              ;; Verify edit-link and history-link URLs carry no bogus `content/` segment
              (let [pl-segs   (remove str/blank? (str/split check-pl #"/"))
                    html-path (apply fs/path dir "dist" (concat pl-segs ["index.html"]))
                    html      (slurp (fs/file html-path))
                    exp-edit  (str "https://github.com/" repo "/edit/main/" edit-rel)
                    exp-hist  (str "https://github.com/" repo "/commits/main/" edit-rel)]
                (is (str/includes? html exp-edit)
                    (str "expected edit link " exp-edit " in " html-path))
                (is (str/includes? html exp-hist)
                    (str "expected history link " exp-hist " in " html-path))
                (is (not (str/includes? html "/content/"))
                    "rendered HTML must not contain bogus /content/ edit/history paths")))))))))

(deftest static-pages-in-flat-mode-protects-content-and-config-files
  (with-temp-dir "clogem-flat-sp-guard-"
    (fn [dir]
      (write-files! dir
                    (merge shared-infra-files
                           catalogue-and-guide-files
                           post-files
                           index-pages-files
                           {"index.md"           "---\nhome: true\n---\n"
                            "langs.edn"          "[:en :zh-Hans]\n"
                            "permalinks.edn"     "{:version 1 :permalinks {} :tombstones {}}\n"
                            "01.Guide/index.html" "<html>bad</html>\n"
                            "_posts/index.html"   "<html>bad</html>\n"
                            "@pages/index.html"   "<html>bad</html>\n"}))
      (doseq [[bad-item label] [[{:dir "01.Guide" :prefix "g~/"} "01.Guide"]
                                [{:dir "_posts" :prefix "p~/"} "_posts"]
                                [{:dir "@pages" :prefix "a~/"} "@pages"]
                                [{:file "index.md" :prefix "i~/"} "index.md"]
                                [{:file "site.edn" :prefix "s~/"} "site.edn"]
                                [{:file "langs.edn" :prefix "l~/"} "langs.edn"]
                                [{:file "permalinks.edn" :prefix "m~/"} "permalinks.edn"]]]
        (spit (fs/file dir "site.edn")
              (pr-str (assoc (base-flat-edn {}) :static-pages [bad-item])))
        (let [[cfg _]  (diag/collecting (config/load-config (str dir)))
              [_ sds]  (diag/collecting (static-pages/check! cfg))]
          (is (seq (diag/errors sds))
              (str ":static-pages must reject flat-mode overlap with " label)))))))

;; ---------------------------------------------------------------------------
;; 2. `bb new` (`scaffold/new!`) inside a flat `:content {:dir "."}` site

(deftest bb-new-creates-articles-posts-and-variants-directly-at-flat-root
  (with-temp-dir "clogem-flat-new-"
    (fn [dir]
      (write-files! dir
                    (merge index-pages-files
                           catalogue-and-guide-files
                           {"index.md" "---\nhome: true\ntitle: Flat\n---\n"}))
      (spit (fs/file dir "site.edn")
            (pr-str {:site    {:title "Flat New" :url "https://alice.example"}
                     :langs   {:default :en :enabled [:en :zh-Hans]}
                     :content {:dir "."}}))
      (quiet #(scaffold/new! {:site-dir (str dir)
                              :dir      "01.Guide"
                              :title    "New Note"}))
      (quiet #(scaffold/new! {:site-dir (str dir)
                              :post     true
                              :date     "2026-04-01"
                              :title    "Flat Post"}))
      (quiet #(scaffold/new! {:site-dir   (str dir)
                              :variant-of "01.Guide/20.new-note.md"
                              :lang       "zh-Hans"
                              :title      "新笔记"}))

      (is (not (fs/exists? (fs/path dir "content")))
          "scaffold/new! must not create a content/ wrapper folder")
      (is (fs/regular-file? (fs/path dir "01.Guide" "20.new-note.md")))
      (is (fs/regular-file? (fs/path dir "01.Guide" "20.new-note.zh-Hans.md")))
      (is (fs/regular-file? (fs/path dir "_posts" "2026-04-01-flat-post.md")))

      (let [doc (quiet #(cli/doctor {:site-dir (str dir)}))]
        (is (empty? (:warnings doc)) (pr-str (:warnings doc)))
        (is (empty? (:errors doc)) (pr-str (:errors doc)))))))

;; ---------------------------------------------------------------------------
;; 3. `dev` watcher (`watch-specs`, `watched-event?`, `tree-files`, `poll-watch!`)

(deftest dev-watcher-ignores-out-dir-and-permalinks-edn-while-detecting-flat-content-edits
  (with-temp-dir "clogem-flat-watch-"
    (fn [dir]
      (write-files! dir
                    (merge shared-infra-files
                           index-pages-files
                           catalogue-and-guide-files
                           post-files
                           {"index.md"                  "---\nhome: true\ntitle: Home\n---\n"
                            ".git/HEAD"                 "ref: refs/heads/main\n"
                            "node_modules/pkg/index.js" "module.exports = {};\n"
                            ".clogem/engine-dir"        "/tmp/engine\n"}))
      (spit (fs/file dir "site.edn")
            (pr-str (base-flat-edn {})))
      ;; Run a build so `dist/` and `permalinks.edn` exist inside `dir`
      (quiet #(cli/build {:site-dir     (str dir)
                          :no-search    true
                          :no-highlight true}))
      (let [[cfg _] (diag/collecting (config/load-config (str dir)))
            specs   (dev/watch-specs cfg)
            norm-s  #(str (fs/normalize (fs/absolutize %)))]
        (testing "watched-event? and dir-to-watch? reject dist/, permalinks.edn, .git/, node_modules/, and .clogem/"
          (doseq [ignored [(fs/path dir "dist")
                           (fs/path dir "dist" "index.html")
                           (fs/path dir "dist" "pages" "f10001" "index.html")
                           (fs/path dir "permalinks.edn")
                           (fs/path dir ".git" "HEAD")
                           (fs/path dir "node_modules" "pkg" "index.js")
                           (fs/path dir ".clogem" "engine-dir")]]
            (is (not (dev/watched-event? specs (str ignored)))
                (str "watched-event? must ignore " ignored)))
          (is (not (dev/dir-to-watch? specs (str (fs/path dir "dist")))))
          (is (not (dev/dir-to-watch? specs (str (fs/path dir "dist" "pages"))))))

        (testing "watched-event? and dir-to-watch? accept flat articles, index.md, posts, site.edn, public/, and overrides/"
          (doseq [watched [(fs/path dir "01.Guide" "10.intro.md")
                           (fs/path dir "index.md")
                           (fs/path dir "_posts" "2026-03-05-flat-release.md")
                           (fs/path dir "site.edn")
                           (fs/path dir "public" "CNAME")
                           (fs/path dir "overrides" "custom.css")]]
            (is (dev/watched-event? specs (str watched))
                (str "watched-event? must detect " watched)))
          (is (dev/dir-to-watch? specs (str (fs/path dir "01.Guide")))))

        (testing "tree-files (1-arg and 2-arg with cfg) excludes dist/, permalinks.edn, .git/, node_modules/, and .clogem/"
          (doseq [tf [(set (map norm-s (dev/tree-files dir)))
                      (set (map norm-s (dev/tree-files dir cfg)))]]
            (is (contains? tf (norm-s (fs/path dir "01.Guide" "10.intro.md"))))
            (is (contains? tf (norm-s (fs/path dir "index.md"))))
            (is (not (contains? tf (norm-s (fs/path dir "permalinks.edn")))))
            (is (not-any? #(str/starts-with? % (str (norm-s (fs/path dir "dist")) java.io.File/separator)) tf))
            (is (not-any? #(str/starts-with? % (str (norm-s (fs/path dir ".git")) java.io.File/separator)) tf))
            (is (not-any? #(str/starts-with? % (str (norm-s (fs/path dir "node_modules")) java.io.File/separator)) tf))
            (is (not-any? #(str/starts-with? % (str (norm-s (fs/path dir ".clogem")) java.io.File/separator)) tf))))

        (testing "poll-watch! ignores writes inside dist/ and permalinks.edn while firing on flat Markdown edits"
          (let [seen     (atom [])
                stopping (atom false)
                ready    (promise)
                excl     (set (keep :exclude specs))
                excl-set (reduce into #{} excl)
                fut      (future
                           (dev/poll-watch! #(dev/watched-paths cfg)
                                            30
                                            #(swap! seen into %)
                                            {:stop?       #(deref stopping)
                                             :site-fn     #(config/site-dir cfg)
                                             :exclude-fn  (constantly excl-set)
                                             :on-baseline #(deliver ready true)}))]
            (try
              (is (true? (deref ready 2000 false)))
              ;; Simulate build output & ledger writes that would otherwise cause an infinite rebuild loop
              (Thread/sleep 50)
              (spit (fs/file dir "dist" "index.html") "<html>rebuilt</html>\n")
              (spit (fs/file dir "permalinks.edn") "{:version 1 :permalinks {} :tombstones {}}\n")
              (Thread/sleep 120)
              (is (empty? @seen) (str "poll-watch! must ignore dist/ and permalinks.edn: " (pr-str @seen)))

              ;; Now edit real flat content files
              (spit (fs/file dir "01.Guide" "10.intro.md")
                    (str (slurp (fs/file dir "01.Guide" "10.intro.md")) "\nUpdated paragraph.\n"))
              (spit (fs/file dir "index.md")
                    "---\nhome: true\ntitle: Updated Home\n---\n")
              (let [deadline (+ (System/currentTimeMillis) 2000)]
                (loop []
                  (when (and (< (count (distinct @seen)) 2)
                             (< (System/currentTimeMillis) deadline))
                    (Thread/sleep 25)
                    (recur))))
              (let [seen-norm (set (map norm-s @seen))]
                (is (contains? seen-norm (norm-s (fs/path dir "01.Guide" "10.intro.md"))))
                (is (contains? seen-norm (norm-s (fs/path dir "index.md")))))
              (finally
                (reset! stopping true)
                (deref fut 1000 nil)))))))))

;; ---------------------------------------------------------------------------
;; 4. Real repository `docs/` direct check (dogfooding flattened layout)

(deftest real-repository-docs-passes-doctor-directly-with-zero-warnings-or-errors
  (when (fs/regular-file? "docs/site.edn")
    (let [[cfg cds] (diag/collecting (config/load-config "docs"))]
      (is (empty? cds) (pr-str cds))
      (is (true? (config/flat-content? cfg)))
      (is (= "." (config/site-rel cfg (config/content-dir cfg))))
      (let [doc (quiet #(cli/doctor {:site-dir "docs"}))]
        (is (empty? (:warnings doc)) (pr-str (:warnings doc)))
        (is (empty? (:errors doc)) (pr-str (:errors doc)))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.morphology-theme-test
  "Four-morphology theme & CSS regression tests (`docs-site`, `kb-only`,
  `blog-only`, `kb-blog`): empty `<main>` & `.clogem-features` layout on
  `postList: none` homes, automatic right-bar omission when all sections are
  empty, suppression of unlinked categories/tags in `article-info` when
  `:category false` / `:tag false`, `Catalogue` header/grid & unnumbered book
  directories, and 3-level nested `:nav` dropdowns."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.css-palette :as cp]
            [clogem.diag :as diag]
            [clogem.render :as render]))

(def ^:private theme-css "src/clogem/theme/resources/css/theme.css")

(def ^:private one-lang
  "Disable every default locale except :en so temp-dir builds finish in < 1s,
  regardless of how many locales config/defaults defines."
  {:langs {:default :en
           :priority [:en]
           :locales (assoc (zipmap (keys (get-in config/defaults [:langs :locales]))
                                   (repeat nil))
                           :en {:label "English" :html-lang "en"})}})

(defn- deep-merge [a b]
  (merge-with #(if (and (map? %1) (map? %2)) (deep-merge %1 %2) %2) a b))

(defn- build-temp
  "Materialize `edn` and `files` {rel-under-content text} in a temp dir, run
  analyse + collision check + build!, and return {:pages {rel html} :warnings
  [...] :errors [...] :model model}, cleaning up the temp dir afterwards."
  [edn files]
  (let [dir (fs/create-temp-dir {:prefix "clogem-morph"})]
    (try
      (spit (fs/file dir "site.edn")
            (pr-str (deep-merge
                     (merge one-lang
                            {:site {:title "Morph" :url "https://morph.example"}
                             :search {:provider :none}
                             :highlight {:provider :none}})
                     edn)))
      (doseq [[rel content] files
              :let [target (fs/path dir "content" rel)]]
        (fs/create-dirs (fs/parent target))
        (spit (fs/file target) content))
      (let [model-atom (atom nil)
            [_ ds] (diag/collecting
                    (let [cfg (config/load-config (str dir) nil {:content {:write-front-matter false}})
                          m   (cli/analyse cfg)]
                      (reset! model-atom m)
                      (when (empty? (diag/errors @diag/*sink*))
                        (render/check-output-collisions! m)
                        (render/build! cfg m))))
            dist (fs/path dir "dist")]
        {:pages    (if (fs/exists? dist)
                     (into (sorted-map)
                           (for [p (fs/glob dist "**.html")]
                             [(str/replace (str (fs/relativize dist p)) "\\" "/")
                              (slurp (fs/file p))]))
                     {})
         :warnings (mapv :message (diag/warnings ds))
         :errors   (mapv :message (diag/errors ds))
         :model    @model-atom})
      (finally (fs/delete-tree dir)))))

;; ---------------------------------------------------------------------------
;; 1. CSS rules & palette invariants for 4-mode theme fixes

(deftest theme-css-four-mode-rules-and-palette
  (let [css   (slurp theme-css)
        rules (cp/parse css)]
    (testing "palette contrast passes across all modes and styles"
      (is (= [] (cp/failures css))))
    (testing "Fix 1A: empty <main> is hidden in CSS while preserving DOM <main>"
      (is (= {"display" "none"}
             (cp/rule rules "html[class] .clogem-main:empty")))
      (is (= {"background" "none" "border" "0" "border-radius" "0" "box-shadow" "none" "padding" "0"}
             (cp/rule rules "html[class] .clogem-main.clogem-main--posts"))))
    (testing "Fix 1A & 1B: 3-column widescreen features grid, 320px-safe min(), icon sizing & full-card click"
      (is (= "repeat(auto-fit, minmax(min(11.5rem, 100%), 1fr))"
             ((cp/rule rules ".clogem-features") "grid-template-columns")))
      (is (= "repeat(3, minmax(0, 1fr))"
             ((cp/rule rules ".clogem-features:has(> :nth-child(4))" ["(min-width: 64rem)"])
              "grid-template-columns")))
      (is (= {"margin-top" "0"} (cp/rule rules ".clogem-features:first-child")))
      (is (= {"margin-bottom" "0"} (cp/rule rules ".clogem-features:last-child")))
      (is (= "relative" ((cp/rule rules ".clogem-feature") "position")))
      (is (= "4rem" ((cp/rule rules ".clogem-feature img") "height")))
      (is (= "contain" ((cp/rule rules ".clogem-feature img") "object-fit")))
      (let [after (cp/rule rules ".clogem-feature h3 a::after")]
        (is (= "absolute" (after "position")))
        (is (= "0" (after "inset"))))
      (is (not-any? #(and (some (fn [s] (str/includes? s ".clogem-feature a")) (:selectors %))
                          (some (fn [[p v]] (and (= p "text-decoration") (= v "underline"))) (:decls %)))
                    rules)
          "feature card links are navigation cards, not underlined prose links"))
    (testing "Fix 3A & 3B: side-by-side Catalogue header icon & 320px-safe Catalogue grid"
      (let [hdr-grid (cp/rule rules ".clogem-catalogue__header:has(> .clogem-catalogue__img)")
            img      (cp/rule rules ".clogem-catalogue__img")
            img-sm   (cp/rule rules ".clogem-catalogue__img" ["(max-width: 50rem)"])]
        (is (= "grid" (hdr-grid "display")))
        (is (= "auto minmax(0, 1fr)" (hdr-grid "grid-template-columns")))
        (is (= "4rem" (img "width")))
        (is (= "4rem" (img "height")))
        (is (= "1 / span 2" (img "grid-row")))
        (is (= "3rem" (img-sm "width")))
        (is (= "3rem" (img-sm "height"))))
      (is (= "repeat(auto-fit, minmax(min(16rem, 100%), 1fr))"
             ((cp/rule rules ".clogem-catalogue__grid") "grid-template-columns"))))
    (testing "Fix 4A: 3-level nested :nav dropdown uses position: static and scopes caret rotation"
      (is (= "absolute" ((cp/rule rules ".clogem-navbar__menu") "position")))
      (is (= "static" ((cp/rule rules ".clogem-navbar__menu .clogem-navbar__menu") "position")))
      (is (= "static" ((cp/rule rules ".clogem-navbar__menu" ["(max-width: 50rem)"]) "position")))
      (is (= {"transform" "rotate(180deg)"}
             (cp/rule rules ".clogem-navbar__item details[open] > summary > .clogem-navbar__caret"))))))

;; ---------------------------------------------------------------------------
;; 2. docs-site morphology

(def ^:private docs-cfg
  {:site {:title "Acme Docs" :description "Official docs"}
   :content {:category false :tag false :archive false}})

(def ^:private docs-articles
  {"01.Guide/01.intro.md"
   (str "---\ntitle: Introduction\ndate: 2026-03-01 00:00:00\npermalink: /pages/d00001/\n"
        "author: Alice\ntags:\n  - setup\n  - cli\n---\n\n# Introduction\n\n## Install\n\nRun it.\n")
   "01.Guide/02.bare.md"
   "---\ntitle: Bare Page\npermalink: /pages/d00002/\n---\n\n# Bare Page\n\nNo author or date.\n"})

(def ^:private six-features-yaml
  (apply str
         "features:\n"
         (for [i (range 1 7)]
           (str "  - title: Feature " i "\n"
                "    details: Detail text " i "\n"
                "    link: /pages/d00001/\n"
                "    imgUrl: /assets/f" i ".png\n"))))

(deftest docs-site-morphology
  (testing "postList: none with features + Markdown body (no hideRightBar: true)"
    (let [{:keys [pages warnings errors]}
          (build-temp docs-cfg
                      (assoc docs-articles
                             "index.md"
                             (str "---\nhome: true\npostList: none\nheroText: Acme Docs\n"
                                  "tagline: Fast static docs\nactionText: Start\nactionLink: /pages/d00001/\n"
                                  six-features-yaml
                                  "---\n\n## Quick Start\n\nInstall in seconds.\n")))
          home  (pages "index.html")
          intro (pages "pages/d00001/index.html")
          bare  (pages "pages/d00002/index.html")]
      (is (= [] errors))
      (is (= [] warnings))
      (is (not-any? #(re-find #"^(categories|tags|archives)/" (key %)) pages)
          "no category, tag, or archive index pages emitted")
      (is (not (str/includes? home "clogem-home-right"))
          "empty right-bar is omitted automatically without hideRightBar: true")
      (is (not (str/includes? home "clogem-updates"))
          "postList: none suppresses recent updates")
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--single\">")
          "collapses cleanly to centered single-column shell")
      (is (= 6 (count (re-seq #"class=\"clogem-feature\"" home))))
      (is (str/includes? home "<div class=\"clogem-content\"><div><h2 id=\"quick-start\">"))
      (testing "articles hide unlinked categories and tags when :category false :tag false"
        (is (str/includes? intro "clogem-meta__author"))
        (is (str/includes? intro "clogem-meta__date"))
        (is (not (str/includes? intro "clogem-meta__cats")))
        (is (not (str/includes? intro "clogem-meta__tags")))
        (is (not (str/includes? bare "<p class=\"clogem-meta\""))
            "when author, date, cats and tags are all absent, no empty <p class=\"clogem-meta\"> is emitted"))))

  (testing "postList: none with features only (no Markdown body)"
    (let [{:keys [pages warnings errors]}
          (build-temp docs-cfg
                      (assoc docs-articles
                             "index.md"
                             (str "---\nhome: true\npostList: none\nheroText: Acme Docs\n"
                                  six-features-yaml
                                  "---\n")))
          home (pages "index.html")]
      (is (= [] errors))
      (is (= [] warnings))
      (is (not (str/includes? home "clogem-home-right")))
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--single\">"))
      (is (str/includes? home "<main class=\"clogem-main\"><div class=\"clogem-features\">")
          ".clogem-features is :first-child and :last-child of <main>")))

  (testing "postList: none hero-only (no features, no Markdown body) emits empty <main> for :empty CSS"
    (let [{:keys [pages warnings errors]}
          (build-temp docs-cfg
                      (assoc docs-articles
                             "index.md"
                             (str "---\nhome: true\npostList: none\nheroText: Acme Docs\n"
                                  "tagline: Pure hero landing\nactionText: Read\nactionLink: /pages/d00001/\n"
                                  "---\n")))
          home (pages "index.html")]
      (is (= [] errors))
      (is (= [] warnings))
      (is (not (str/includes? home "clogem-home-right")))
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--single\"><main class=\"clogem-main\"></main></div>")
          "<main class=\"clogem-main\"></main> stays in DOM for page-style contract and has zero inner whitespace so :empty matches")))

  (testing "postList: none with a blogger card still shows right-bar blogger without recent updates"
    (let [{:keys [pages warnings errors]}
          (build-temp (deep-merge docs-cfg {:theme {:blogger {:name "Docs Team"}}})
                      (assoc docs-articles
                             "index.md"
                             "---\nhome: true\npostList: none\nheroText: Acme Docs\n---\n"))
          home (pages "index.html")]
      (is (= [] errors))
      (is (= [] warnings))
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--home\">"))
      (is (str/includes? home "clogem-home-right"))
      (is (str/includes? home "clogem-blogger"))
      (is (not (str/includes? home "clogem-updates"))))))

;; ---------------------------------------------------------------------------
;; 3. kb-only morphology

(deftest kb-only-morphology
  (let [{:keys [pages warnings errors]}
        (build-temp
         {:site {:title "Engineering KB"}
          :content {:category false :tag false :archive true}}
         {"index.md"
          "---\nhome: true\npostList: simple\nsimplePostListLength: 5\nheroText: Engineering KB\n---\n"
          "00.Catalogues/01.notes.md"
          (str "---\ntitle: Notes Catalogue\npermalink: /pages/cat001/\narticle: false\nsidebar: false\n"
               "pageComponent:\n  name: Catalogue\n  data:\n    path: 01.Notes\n"
               "    imgUrl: /assets/notes.png\n    description: Structured engineering notes\n---\n")
          "00.Catalogues/02.book.md"
          (str "---\ntitle: Clojure Book\npermalink: /pages/cat002/\narticle: false\nsidebar: false\n"
               "pageComponent:\n  name: Catalogue\n  data:\n    key: 《Clojure笔记》\n"
               "    imgUrl: /assets/book.png\n    description: Unnumbered book directory via data.key\n---\n")
          "01.Notes/01.overview.md"
          "---\ntitle: Notes Overview\ndate: 2026-02-10 00:00:00\npermalink: /pages/kb0001/\ntags: [kb]\n---\n\n# Notes Overview\n\nDirect leaf.\n"
          "01.Notes/10.Deep/01.topic.md"
          "---\ntitle: Deep Topic\ndate: 2026-02-11 00:00:00\npermalink: /pages/kb0002/\ntags: [kb]\n---\n\n# Deep Topic\n\n## Details\n\nSubdir leaf.\n"
          "《Clojure笔记》/01.chapter1.md"
          "---\ntitle: Chapter 1\ndate: 2026-02-12 00:00:00\npermalink: /pages/kb0003/\n---\n\n# Chapter 1\n\nDirect book chapter.\n"
          "《Clojure笔记》/10.Part2/01.chapter2.md"
          "---\ntitle: Chapter 2\ndate: 2026-02-13 00:00:00\npermalink: /pages/kb0004/\n---\n\n# Chapter 2\n\nPart 2 chapter.\n"})
        home      (pages "index.html")
        cat-notes (pages "pages/cat001/index.html")
        cat-book  (pages "pages/cat002/index.html")
        deep-art  (pages "pages/kb0002/index.html")
        book-art  (pages "pages/kb0004/index.html")]
    (is (= [] errors))
    (is (= [] warnings))
    (testing "archives exist while categories and tags indexes are disabled"
      (is (contains? pages "archives/index.html"))
      (is (not-any? #(re-find #"^(categories|tags)/" (key %)) pages)))
    (testing "simple home with no blogger/cats/tags/module collapses right-bar to .clogem-shell--single"
      (is (not (str/includes? home "clogem-home-right")))
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--single\">"))
      (is (str/includes? home "clogem-list--simple"))
      (is (str/includes? home "/pages/kb0004/")))
    (testing "Catalogue pages render imgUrl, direct leaves, and subdirectories for both numbered data.path and unnumbered data.key"
      (is (str/includes? cat-notes "<img alt=\"\" class=\"clogem-catalogue__img\" src=\"/assets/notes.png\" />"))
      (is (str/includes? cat-notes "Structured engineering notes"))
      (is (str/includes? cat-notes "/pages/kb0001/") "direct leaf under 01.Notes")
      (is (str/includes? cat-notes "/pages/kb0002/") "subdir leaf under 01.Notes/10.Deep")
      (is (str/includes? cat-book "<img alt=\"\" class=\"clogem-catalogue__img\" src=\"/assets/book.png\" />"))
      (is (str/includes? cat-book "Unnumbered book directory via data.key"))
      (is (str/includes? cat-book "/pages/kb0003/") "direct leaf under unnumbered book dir")
      (is (str/includes? cat-book "/pages/kb0004/") "subdir leaf under unnumbered book dir"))
    (testing "breadcrumbs link top-level directory back to Catalogue while article-info hides disabled cats/tags"
      (is (re-find #"<nav [^>]*class=\"clogem-breadcrumbs\">.*?<a href=\"/pages/cat001/\">Notes</a>" deep-art))
      (is (re-find #"<nav [^>]*class=\"clogem-breadcrumbs\">.*?<a href=\"/pages/cat002/\">《Clojure笔记》</a>" book-art))
      (is (not (str/includes? deep-art "clogem-meta__cats")))
      (is (not (str/includes? deep-art "clogem-meta__tags"))))))

;; ---------------------------------------------------------------------------
;; 4. blog-only morphology

(deftest blog-only-morphology
  (let [{:keys [pages warnings errors model]}
        (build-temp
         {:site {:title "Pure Blog"}
          :theme {:blogger {:name "Ada" :slogan "Notes on code"}}}
         {"index.md"
          "---\nhome: true\npostList: detailed\n---\n"
          "_posts/2026-01-10-first.md"
          "---\ntitle: First Post\ndate: 2026-01-10 00:00:00\npermalink: /pages/bl0001/\ntags: [clojure]\n---\n\nIntro 1.\n\n<!-- more -->\n\n## Body 1\n\nMore.\n"
          "_posts/2026-02-15-second.md"
          "---\ntitle: Second Post\ndate: 2026-02-15 00:00:00\npermalink: /pages/bl0002/\ntags: [clojure, web]\n---\n\nIntro 2.\n\n<!-- more -->\n\n## Alpha\n\nText.\n\n## Beta\n\nText.\n"
          "_posts/2026-03-20-third.md"
          "---\ntitle: Third Post\ndate: 2026-03-20 00:00:00\npermalink: /pages/bl0003/\ntags: [release]\n---\n\nIntro 3.\n\n<!-- more -->\n\n## Gamma\n\nText.\n"})
        home   (pages "index.html")
        firstp (pages "pages/bl0001/index.html")
        midp   (pages "pages/bl0002/index.html")
        thirdp (pages "pages/bl0003/index.html")]
    (is (= [] errors))
    (is (= [] warnings))
    (is (empty? (:sidebar model)) "zero numbered directories → empty sidebar")
    (testing "detailed homepage with blogger, updates, categories, and tags"
      (is (str/includes? home "<div class=\"clogem-shell clogem-shell--home\">"))
      (is (str/includes? home "<main class=\"clogem-main clogem-main--posts\">"))
      (is (str/includes? home "clogem-home-right"))
      (is (str/includes? home "clogem-blogger"))
      (is (str/includes? home "clogem-updates"))
      (is (str/includes? home "clogem-home-cats"))
      (is (str/includes? home "clogem-home-tags")))
    (testing "posts render in .clogem-shell--single.clogem-shell--toc with date-sorted prev/next"
      (is (not (str/includes? midp "clogem-sidebar")))
      (is (str/includes? midp "<div class=\"clogem-shell clogem-shell--single clogem-shell--toc\">"))
      (is (str/includes? midp "href=\"/pages/bl0003/\" lang=\"en\" rel=\"prev\"") "prev is newer post")
      (is (str/includes? midp "href=\"/pages/bl0001/\" lang=\"en\" rel=\"next\"") "next is older post")
      (is (not (str/includes? thirdp "rel=\"prev\"")) "newest post has no prev")
      (is (not (str/includes? firstp "rel=\"next\"")) "oldest post has no next"))))

;; ---------------------------------------------------------------------------
;; 5. kb-blog morphology (3-level nested :nav + _posts/ + sticky + numbered tree)

(deftest kb-blog-morphology
  (let [{:keys [pages warnings errors]}
        (build-temp
         {:site {:title "Hybrid KB & Blog"}
          :nav [{:text "Home" :link "/"}
                {:text "Docs"
                 :items [{:text "Guide Group"
                          :items [{:text "Getting Started" :link "/pages/hy0001/"}
                                  {:text "Advanced" :link "/pages/hy0002/"}]}
                         {:text "Archives" :link "/archives/"}]}]}
         {"index.md"
          "---\nhome: true\npostList: detailed\n---\n"
          "01.Guide/01.start.md"
          "---\ntitle: Getting Started\ndate: 2026-02-01 00:00:00\npermalink: /pages/hy0001/\ntags: [guide]\n---\n\n# Getting Started\n\n## Step 1\n\nGo.\n"
          "01.Guide/02.advanced.md"
          "---\ntitle: Advanced\ndate: 2026-02-02 00:00:00\npermalink: /pages/hy0002/\ntags: [guide]\n---\n\n# Advanced\n\n## Deep Dive\n\nMore.\n"
          "_posts/2026-01-05-pinned.md"
          "---\ntitle: Pinned Announcement\ndate: 2026-01-05 00:00:00\npermalink: /pages/hy0003/\nsticky: 1\ntags: [news]\n---\n\nPinned.\n\n<!-- more -->\n\nDetails.\n"
          "_posts/2026-03-10-latest.md"
          "---\ntitle: Latest Update\ndate: 2026-03-10 00:00:00\npermalink: /pages/hy0004/\ntags: [news]\n---\n\nLatest.\n\n<!-- more -->\n\nDetails.\n"})
        home  (pages "index.html")
        guide (pages "pages/hy0001/index.html")]
    (is (= [] errors))
    (is (= [] warnings))
    (testing "3-level nested :nav dropdown markup renders nested .clogem-navbar__menu lists"
      (is (re-find #"(?s)<li class=\"clogem-navbar__item has-items\"><details><summary><span>Docs</span>.*?<ul class=\"clogem-navbar__menu\"><li class=\"clogem-navbar__item has-items\"><details[^>]*><summary><span>Guide Group</span>.*?<ul class=\"clogem-navbar__menu\"><li class=\"clogem-navbar__item\"><a href=\"/pages/hy0001/\">Getting Started</a></li>"
                   home)))
    (testing "sticky post leads the homepage list once, ahead of newer unpinned posts"
      (is (str/includes? home "clogem-sticky"))
      (let [cards (second (re-find #"(?s)<div class=\"clogem-post-list\">(.*?)</div></main><aside" home))]
        (is (some? cards))
        (is (= 1 (count (re-seq #"Pinned Announcement" (str cards)))) "sticky article never duplicated")
        (is (< (str/index-of (str cards) "Pinned Announcement")
               (str/index-of (str cards) "Latest Update")))))
    (testing "numbered tree article renders sidebar and tree-order prev/next"
      (is (str/includes? guide "<aside class=\"clogem-sidebar\" id=\"clogem-sidebar\">"))
      (is (str/includes? guide "href=\"/pages/hy0002/\" lang=\"en\" rel=\"next\"")))))

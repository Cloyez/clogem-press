;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.doctor-phase5-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.assets :as assets]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.model :as model]
            [clogem.scan :as scan]))

(defn- make-site
  "Create a temporary site directory with `site-edn` and `files` (`{rel-path content}`),
  invoke `(f dir)`, and delete the temp dir afterwards."
  [site-edn files f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-p5-"})]
    (spit (fs/file dir "site.edn") (pr-str site-edn))
    (doseq [[rel content] files
            :let [p (fs/path dir rel)]]
      (fs/create-dirs (fs/parent p))
      (spit (fs/file p) content))
    (try (f dir)
         (finally (fs/delete-tree dir)))))

(defn- analyse-site
  "Load config, scan, parse front matter, read ledger, and build model in `dir`,
  returning `[model ds]`."
  [dir & [{:keys [doctor?]}]]
  (diag/collecting
   (let [cfg     (config/load-config (str dir))
         entries (scan/scan cfg)
         loaded  (model/load-entries cfg entries)
         ledger  (model/read-ledger cfg)
         m       (model/build-model cfg loaded ledger)]
     (when doctor?
       (model/doctor-checks! m))
     m)))

(defn- md
  "Build a markdown file string with YAML front matter."
  [fm body]
  (str "---\n"
       (str/join "\n" (map (fn [[k v]] (str (name k) ": " v)) fm))
       "\n---\n\n" body "\n"))

;; ---------------------------------------------------------------------------
;; diag/infos helper

(deftest diag-infos-filters-info-level
  (let [[_ ds] (diag/collecting
                (diag/info! "a.md" "note")
                (diag/warn! "b.md" "warn")
                (diag/error! "c.md" "err")
                (diag/info! "d.md" "note 2"))]
    (is (= ["note" "note 2"] (mapv :message (diag/infos ds))))
    (is (= ["warn"] (mapv :message (diag/warnings ds))))
    (is (= ["err"] (mapv :message (diag/errors ds))))))

;; ---------------------------------------------------------------------------
;; Case-only permalink collisions (build-model error)

(deftest permalink-case-only-collision-is-an-error
  (testing "distinct permalinks differing only in case fail analyse/build"
    (make-site
     {}
     {"content/01.Guide/10.alpha.md"
      (md {:title "Alpha" :date "2026-01-01" :permalink "/pages/Abc/"} "Hello")
      "content/01.Guide/20.beta.md"
      (md {:title "Beta" :date "2026-01-02" :permalink "/pages/abc/"} "World")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir)
             es (diag/errors ds)]
         (is (= 1 (count es)) (pr-str es))
         (is (str/includes? (:message (first es)) "/pages/Abc/"))
         (is (str/includes? (:message (first es)) "/pages/abc/"))
         (is (str/includes? (:message (first es)) "case-insensitive"))
         (is (str/includes? (str (:path (first es)) " " (:hint (first es))) "10.alpha.md"))
         (is (str/includes? (str (:path (first es)) " " (:hint (first es))) "20.beta.md"))))))

  (testing "multilingual variants sharing the exact same mixed-case permalink do not collide"
    (make-site
     {}
     {"content/01.Guide/10.alpha.md"
      (md {:title "Alpha" :date "2026-01-01" :permalink "/pages/Abc/"} "Hello")
      "content/01.Guide/10.alpha.ms.md"
      (md {:title "Alfa" :date "2026-01-01" :permalink "/pages/Abc/"} "Halo")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir)]
         (is (empty? (diag/errors ds)) (pr-str ds))))))

  (testing "catalogue and article permalinks differing only in case also collide"
    (make-site
     {}
     {"content/00.Catalogue/10.guide.md"
      (md {:title "Guide" :permalink "/Guide/" :article false
           :pageComponent "\n  name: Catalogue\n  data:\n    path: 01.Guide"} "")
      "content/01.Guide/10.page.md"
      (md {:title "Page" :date "2026-01-01" :permalink "/guide/"} "Body")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir)
             es (diag/errors ds)]
         (is (= 1 (count es)) (pr-str es))
         (is (str/includes? (:message (first es)) "/Guide/"))
         (is (str/includes? (:message (first es)) "/guide/")))))))

;; ---------------------------------------------------------------------------
;; Doctor advisory lint 1: zh-Hans lacking zh-Hant sibling (diag/info!)

(deftest doctor-zh-hans-without-zh-hant-info
  (testing "emits info (not warn/error) when both zh-Hans and zh-Hant are configured and sibling is missing"
    (make-site
     {:langs {:default :en
              :priority [:en :zh-Hans :zh-Hant]
              :locales {:en {:label "EN" :html-lang "en"}
                        :zh-Hans {:label "简" :html-lang "zh-Hans"}
                        :zh-Hant {:label "繁" :html-lang "zh-Hant"}}}}
     {"content/01.Guide/10.intro.md"
      (md {:title "Intro" :date "2026-01-01" :permalink "/pages/aa0001/"} "En")
      "content/01.Guide/10.intro.zh-Hans.md"
      (md {:title "简介" :date "2026-01-01" :permalink "/pages/aa0001/"} "简")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             infos  (diag/infos ds)]
         (is (empty? (diag/errors ds)))
         (is (empty? (diag/warnings ds)) (pr-str ds))
         (is (= 1 (count infos)) (pr-str infos))
         (is (= "01.Guide/10.intro.zh-Hans.md" (:path (first infos))))
         (is (= "zh-Hans article has no zh-Hant sibling" (:message (first infos))))))))

  (testing "silent when zh-Hant sibling exists"
    (make-site
     {:langs {:default :en
              :priority [:en :zh-Hans :zh-Hant]
              :locales {:en {:label "EN" :html-lang "en"}
                        :zh-Hans {:label "简" :html-lang "zh-Hans"}
                        :zh-Hant {:label "繁" :html-lang "zh-Hant"}}}}
     {"content/01.Guide/10.intro.md"
      (md {:title "Intro" :date "2026-01-01" :permalink "/pages/aa0001/"} "En")
      "content/01.Guide/10.intro.zh-Hans.md"
      (md {:title "简介" :date "2026-01-01" :permalink "/pages/aa0001/"} "简")
      "content/01.Guide/10.intro.zh-Hant.md"
      (md {:title "簡介" :date "2026-01-01" :permalink "/pages/aa0001/"} "繁")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})]
         (is (not-any? #(str/includes? (:message %) "zh-Hant") (diag/infos ds)))))))

  (testing "silent when zh-Hant is not in configured locales"
    (make-site
     {:langs {:default :en
              :priority [:en :zh-Hans]
              :locales {:en {:label "EN" :html-lang "en"}
                        :zh-Hans {:label "简" :html-lang "zh-Hans"}
                        :zh-Hant nil
                        :ms nil
                        :ta nil}}}
     {"content/01.Guide/10.intro.md"
      (md {:title "Intro" :date "2026-01-01" :permalink "/pages/aa0001/"} "En")
      "content/01.Guide/10.intro.zh-Hans.md"
      (md {:title "简介" :date "2026-01-01" :permalink "/pages/aa0001/"} "简")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})]
         (is (not-any? #(str/includes? (:message %) "zh-Hant") (diag/infos ds))))))))

;; ---------------------------------------------------------------------------
;; Doctor advisory lint 2: Exhausted numbering gaps (diag/info!)

(deftest doctor-exhausted-numbering-gaps-info
  (testing "emits once per directory for tight adjacent numbers (01. + 02. + 03.)"
    (make-site
     {}
     {"content/10.Guide/01.first.md"  (md {:title "A" :date "2026-01-01" :permalink "/pages/g00001/"} "A")
      "content/10.Guide/02.second.md" (md {:title "B" :date "2026-01-02" :permalink "/pages/g00002/"} "B")
      "content/10.Guide/03.third.md"  (md {:title "C" :date "2026-01-03" :permalink "/pages/g00003/"} "C")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             gap-infos (filter #(str/includes? (:message %) "numbering gap exhausted") (diag/infos ds))]
         (is (empty? (diag/errors ds)))
         (is (empty? (diag/warnings ds)) (pr-str ds))
         (is (= 1 (count gap-infos)) (pr-str gap-infos))
         (is (= "10.Guide/" (:path (first gap-infos))))
         (is (= "numbering gap exhausted between 01 and 02" (:message (first gap-infos))))
         (is (str/includes? (:hint (first gap-infos)) "10."))))))

  (testing "silent when gaps are left (10. + 20.) and multilingual variants share a number"
    (make-site
     {}
     {"content/10.Guide/10.first.md"         (md {:title "A" :date "2026-01-01" :permalink "/pages/g00001/"} "A")
      "content/10.Guide/10.first.ms.md"      (md {:title "A" :date "2026-01-01" :permalink "/pages/g00001/"} "A")
      "content/10.Guide/20.second.md"        (md {:title "B" :date "2026-01-02" :permalink "/pages/g00002/"} "B")
      "content/_posts/01.post-a.md"          (md {:title "P1" :date "2026-01-01" :permalink "/pages/p00001/"} "P")
      "content/_posts/02.post-b.md"          (md {:title "P2" :date "2026-01-02" :permalink "/pages/p00002/"} "P")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             gap-infos (filter #(str/includes? (:message %) "numbering gap exhausted") (diag/infos ds))]
         (is (empty? (diag/errors ds)))
         (is (empty? gap-infos) (pr-str gap-infos))))))

  (testing "detects adjacent top-level directories and mixed sibling dir + article numbers"
    (make-site
     {}
     {"content/01.Guide/10.Sub/10.leaf.md" (md {:title "L" :date "2026-01-01" :permalink "/pages/m00001/"} "L")
      "content/01.Guide/11.page.md"        (md {:title "P" :date "2026-01-02" :permalink "/pages/m00002/"} "P")
      "content/02.Notes/10.note.md"        (md {:title "N" :date "2026-01-03" :permalink "/pages/m00003/"} "N")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             by-path (into {} (map (juxt :path :message)
                                   (filter #(str/includes? (:message %) "numbering gap exhausted")
                                           (diag/infos ds))))]
         (is (= {"content/"  "numbering gap exhausted between 01 and 02"
                 "01.Guide/" "numbering gap exhausted between 10 and 11"}
                by-path)))))))

;; ---------------------------------------------------------------------------
;; Doctor advisory lint 3: Lone suffixed file without explicit lang: (diag/info!)

(deftest doctor-lone-suffixed-file-without-lang-info
  (testing "emits info for standalone suffixed non-default file with no explicit lang:"
    (make-site
     {}
     {"content/10.Guide/10.only.ms.md"
      (md {:title "Sahaja" :date "2026-01-01" :permalink "/pages/ms0001/"} "Halo")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             lone-infos (filter #(str/includes? (:message %) "single-language") (diag/infos ds))]
         (is (empty? (diag/errors ds)))
         (is (empty? (diag/warnings ds)) (pr-str ds))
         (is (= 1 (count lone-infos)) (pr-str lone-infos))
         (is (= "10.Guide/10.only.ms.md" (:path (first lone-infos))))
         (is (str/includes? (:message (first lone-infos)) "single-language ms file"))
         (is (str/includes? (:hint (first lone-infos)) "lang: ms"))))))

  (testing "silent when explicit lang: front matter is present"
    (make-site
     {}
     {"content/10.Guide/10.only.ms.md"
      (md {:title "Sahaja" :date "2026-01-01" :lang "ms" :permalink "/pages/ms0001/"} "Halo")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             lone-infos (filter #(str/includes? (:message %) "single-language") (diag/infos ds))]
         (is (empty? lone-infos) (pr-str lone-infos))))))

  (testing "silent when sibling variant exists"
    (make-site
     {}
     {"content/10.Guide/10.only.md"
      (md {:title "Only" :date "2026-01-01" :permalink "/pages/ms0001/"} "Hi")
      "content/10.Guide/10.only.ms.md"
      (md {:title "Sahaja" :date "2026-01-01" :permalink "/pages/ms0001/"} "Halo")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             lone-infos (filter #(str/includes? (:message %) "single-language") (diag/infos ds))]
         (is (empty? lone-infos) (pr-str lone-infos))))))

  (testing "does not double-report an orphan translation near-match already warned by analyse"
    (make-site
     {}
     {"content/10.Guide/10.getting-started.md"
      (md {:title "Start" :date "2026-01-01" :permalink "/pages/ms0001/"} "Hi")
      "content/10.Guide/20.getting-startd.ms.md"
      (md {:title "Mula" :date "2026-01-01" :permalink "/pages/ms0002/"} "Halo")}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})]
         (is (= 1 (count (diag/warnings ds))) (pr-str ds))
         (is (empty? (filter #(str/includes? (:message %) "single-language") (diag/infos ds)))))))))

;; ---------------------------------------------------------------------------
;; Doctor ledger check 4: Dangling / cyclic tombstones (diag/warn!)

(deftest doctor-dangling-and-cyclic-tombstones-warn
  (testing "warns on dangling :redirect, :to, and :replaced-by targets; quiet on live/plain/external tombstones"
    (make-site
     {}
     {"content/10.Guide/10.live.md"
      (md {:title "Live" :date "2026-01-01" :permalink "/pages/live01/"} "Here")
      "permalinks.edn"
      (pr-str {:version 1
               :permalinks {"/pages/live01/" {:key "10.Guide/10.live"
                                              :langs ["en"]
                                              :paths ["10.Guide/10.live.md"]}}
               :tombstones {"/pages/deleted/"    {:retired "2026-01-01" :reason "deleted"}
                            "/pages/good-redir/" {:retired "2026-01-01" :redirect "/pages/live01/"}
                            "/pages/ext-redir/"  {:retired "2026-01-01" :to "https://example.com/moved"}
                            "/pages/dead-r/"     {:retired "2026-01-01" :redirect "/pages/missing1/"}
                            "/pages/dead-t/"     {:retired "2026-01-01" :to "/pages/missing2/"}
                            "/pages/dead-rep/"   {:retired "2026-01-01" :replaced-by "/pages/missing3/"}}})}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             ws (diag/warnings ds)
             ms (mapv :message ws)]
         (is (empty? (diag/errors ds)))
         (is (= 3 (count ws)) (pr-str ws))
         (is (some #(and (str/includes? % "/pages/dead-r/") (str/includes? % "/pages/missing1/")) ms))
         (is (some #(and (str/includes? % "/pages/dead-t/") (str/includes? % "/pages/missing2/")) ms))
         (is (some #(and (str/includes? % "/pages/dead-rep/") (str/includes? % "/pages/missing3/")) ms))))))

  (testing "warns on self-redirect and multi-node tombstone cycles"
    (make-site
     {}
     {"content/10.Guide/10.live.md"
      (md {:title "Live" :date "2026-01-01" :permalink "/pages/live01/"} "Here")
      "permalinks.edn"
      (pr-str {:version 1
               :permalinks {"/pages/live01/" {:key "10.Guide/10.live"
                                              :langs ["en"]
                                              :paths ["10.Guide/10.live.md"]}}
               :tombstones {"/pages/self/" {:retired "2026-01-01" :to "/pages/self/"}
                            "/pages/cyc1/" {:retired "2026-01-01" :redirect "/pages/cyc2/"}
                            "/pages/cyc2/" {:retired "2026-01-01" :redirect "/pages/cyc1/"}}})}
     (fn [dir]
       (let [[_ ds] (analyse-site dir {:doctor? true})
             ws (diag/warnings ds)
             ms (mapv :message ws)]
         (is (empty? (diag/errors ds)))
         (is (= 3 (count ws)) (pr-str ws))
         (is (some #(and (str/includes? % "/pages/self/") (str/includes? % "points to itself")) ms))
         (is (some #(and (str/includes? % "/pages/cyc1/") (str/includes? % "/pages/cyc2/") (str/includes? % "cycle")) ms))
         (is (some #(and (str/includes? % "/pages/cyc2/") (str/includes? % "/pages/cyc1/") (str/includes? % "cycle")) ms)))))))

;; ---------------------------------------------------------------------------
;; Asset overrides in clogem.assets + full build

(deftest asset-override-replaces-theme-css-without-creating-overrides-dir
  (let [custom-theme-css "/* ejected theme */\nbody { background: #123456; }\n"
        custom-sprite    "<svg xmlns=\"http://www.w3.org/2000/svg\"><symbol id=\"custom\"/></svg>\n"
        custom-mode-js   "/* overridden mode.js */\nwindow.__customMode = true;\n"
        additive-css     "/* additive */\nmain { color: #abcdef; }\n"]
    (testing "overrides/css/theme.css replaces dist/clogem/css/theme.css with updated fingerprint and does NOT create dist/clogem/overrides/"
      (make-site
       {:site {:title "Override Test"}
        :search {:provider :none}}
       {"content/10.Guide/10.hello.md"
        (md {:title "Hello" :date "2026-01-01" :permalink "/pages/ov0001/"} "Hi")
        "overrides/css/theme.css" custom-theme-css
        "overrides/icons.svg"     custom-sprite
        "overrides/js/mode.js"    custom-mode-js}
       (fn [dir]
         (let [cfg (config/load-config (str dir))
               fs-map (assets/files cfg)
               expected-hash (assets/fingerprint (.getBytes custom-theme-css "UTF-8"))]
           (is (= custom-theme-css (String. ^bytes (get fs-map "css/theme.css") "UTF-8")))
           (is (= custom-sprite (String. ^bytes (get fs-map "icons.svg") "UTF-8")))
           (is (= custom-mode-js (String. ^bytes (get fs-map "js/mode.js") "UTF-8")))
           (is (not (contains? fs-map "overrides/custom.css")))
           (is (= expected-hash (assets/version cfg "css/theme.css")))
           (cli/build {:site-dir (str dir) :no-search true :no-write true})
           (let [out (fs/path dir "dist")
                 written-css (slurp (fs/file out "clogem" "css" "theme.css"))
                 written-svg (slurp (fs/file out "clogem" "icons.svg"))
                 written-js  (slurp (fs/file out "clogem" "js" "mode.js"))
                 html        (slurp (fs/file out "pages" "ov0001" "index.html"))]
             (is (= custom-theme-css written-css))
             (is (= custom-sprite written-svg))
             (is (= custom-mode-js written-js))
             (is (not (fs/exists? (fs/path out "clogem" "overrides")))
                 "dist/clogem/overrides/ must NOT be created when overrides/custom.css is absent")
             (is (str/includes? html (str "/clogem/css/theme.css?v=" expected-hash))))))))

    (testing "overrides/css/theme.css coexists cleanly with additive overrides/custom.css"
      (make-site
       {:site {:title "Coexist Test"}
        :search {:provider :none}}
       {"content/10.Guide/10.hello.md"
        (md {:title "Hello" :date "2026-01-01" :permalink "/pages/ov0002/"} "Hi")
        "overrides/css/theme.css" custom-theme-css
        "overrides/custom.css"    additive-css}
       (fn [dir]
         (cli/build {:site-dir (str dir) :no-search true :no-write true})
         (let [out  (fs/path dir "dist")
               html (slurp (fs/file out "pages" "ov0002" "index.html"))]
           (is (= custom-theme-css (slurp (fs/file out "clogem" "css" "theme.css"))))
           (is (= additive-css (slurp (fs/file out "clogem" "overrides" "custom.css"))))
           (is (str/includes? html "/clogem/css/theme.css?v="))
           (is (str/includes? html "/clogem/overrides/custom.css?v="))))))

    (testing "overrides/css/theme.css still gets relative url() rewritten against overridden non-CSS assets"
      (make-site
       {}
       {"overrides/icons.svg"     custom-sprite
        "overrides/css/theme.css" "a { background: url(../icons.svg#custom); }\n"}
       (fn [dir]
         (let [cfg      (config/load-config (str dir))
               fs-map   (assets/files cfg)
               svg-hash (assets/fingerprint (.getBytes custom-sprite "UTF-8"))
               css-str  (String. ^bytes (get fs-map "css/theme.css") "UTF-8")]
           (is (str/includes? css-str (str "url(../icons.svg?v=" svg-hash "#custom)")))))))

    (testing "overrides/css/highlight.css shadows generated css/highlight.css when highlighting is active"
      (let [custom-hl "/* custom highlight */\n.chroma { color: red; }\n"]
        (make-site
         {}
         {"overrides/css/highlight.css" custom-hl}
         (fn [dir]
           (let [cfg (assoc (config/load-config (str dir)) :clogem/highlight ::active)
                 fs-map (assets/files cfg)]
             (is (= custom-hl (String. ^bytes (get fs-map "css/highlight.css") "UTF-8")))
             (is (not (contains? fs-map "overrides/custom.css"))))))))

    (testing "assets/files works when cfg has no :clogem/site-dir"
      (let [fs-map (assets/files config/defaults)]
        (is (contains? fs-map "css/theme.css"))
        (is (contains? fs-map "icons.svg"))
        (is (not (contains? fs-map "overrides/custom.css")))))))

;; ---------------------------------------------------------------------------
;; dev/reload-kind classification for overrides/

(deftest dev-reload-kind-classifies-overrides
  (let [sheets #{"css/theme.css"}
        sheets-with-custom #{"css/theme.css" "overrides/custom.css"}]
    (testing "editing ejected overrides/css/theme.css hot-swaps CSS when linked stylesheets stay the same"
      (is (= "css" (dev/reload-kind ["/site/overrides/css/theme.css"] sheets sheets true)))
      (is (= "css" (dev/reload-kind ["/site/overrides/css/identity.css"] sheets sheets true))))

    (testing "editing additive overrides/custom.css hot-swaps CSS; adding/removing triggers full reload"
      (is (= "css" (dev/reload-kind ["/site/overrides/custom.css"] sheets-with-custom sheets-with-custom true)))
      (is (= "reload" (dev/reload-kind ["/site/overrides/custom.css"] sheets sheets-with-custom true)))
      (is (= "reload" (dev/reload-kind ["/site/overrides/custom.css"] sheets-with-custom sheets true))))

    (testing "editing or deleting overrides/clogem/theme/*.clj, overrides/js/*.js, overrides/icons.svg triggers full reload"
      (doseq [p ["/site/overrides/clogem/theme/layout.clj"
                 "/site/overrides/js/mode.js"
                 "/site/overrides/icons.svg"]]
        (is (= "reload" (dev/reload-kind [p] sheets sheets true)) p)))))

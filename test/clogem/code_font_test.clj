;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.code-font-test
  "Unit and integration tests for default `Cascadia Code` / `Cascadia Mono`
  monospace CSS inheritance across locales and presets, plus configurable
  `:code-font` under `:theme` and `:highlight` (`clogem.code-font`)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.assets :as assets]
            [clogem.cli :as cli]
            [clogem.code-font :as code-font]
            [clogem.config :as config]
            [clogem.css-palette :as cp]
            [clogem.diag :as diag]
            [clogem.themes :as themes]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private en-code-article
  "---\ntitle: Code Font Study\ndate: \"2026-04-01 00:00:00\"\npermalink: /pages/cf0001/\ncategories:\n  - Guide\ntags:\n  - Fonts\n---\n\n## Sample\n\n```clojure\n(defn greet [who]\n  (str \"Hello, \" who))\n```\n")

(def ^:private zh-code-article
  "---\ntitle: 代码字体测试\ndate: \"2026-04-01 00:00:00\"\npermalink: /pages/cf0001/\ncategories:\n  - Guide\ntags:\n  - Fonts\n---\n\n## 示例\n\n```clojure\n(defn 问候 [名字]\n  (str \"你好，\" 名字))\n```\n")

(def ^:private base-site-edn
  {:site      {:title {:en "Code Font Lab" :zh-Hans "代码字体实验室"}
               :url   "https://codefont.example"}
   :langs     {:default :en :enabled [:en :zh-Hans :zh-Hant :ta]}
   :content   {:write-front-matter false}
   :search    {:provider :none}
   :highlight {:provider :none}})

;; Minimal valid WOFF2 header stub bytes for local font bundling & sha256 tests
(def ^:private fake-woff2-regular-bytes
  (.getBytes "wOF2-FiraCode-Regular-400-stub" "UTF-8"))

(def ^:private fake-woff2-bold-bytes
  (.getBytes "wOF2-FiraCode-Bold-700-stub" "UTF-8"))

(defn- with-temp-site
  [edn extra-files f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-code-font-test-"})]
    (try
      (spit (fs/file dir "site.edn") (pr-str edn))
      (fs/create-dirs (fs/path dir "content" "01.Guide"))
      (spit (fs/file dir "content" "01.Guide" "10.code.md") en-code-article)
      (spit (fs/file dir "content" "01.Guide" "10.code.zh-Hans.md") zh-code-article)
      (doseq [[rel content] extra-files
              :let [p (fs/path dir rel)]]
        (fs/create-dirs (fs/parent p))
        (if (bytes? content)
          (fs/write-bytes p content)
          (spit (fs/file p) (str content))))
      (f dir (fs/path dir "dist"))
      (finally
        (when (fs/exists? dir {:nofollow-links true})
          (fs/delete-tree dir))))))

(defn- run-build!
  [dir out & [opts]]
  (let [sink (atom [])
        err  (java.io.StringWriter.)]
    (binding [diag/*sink* sink *err* err]
      [(with-out-str
         (cli/build (merge {:site-dir     (str dir)
                            :out          (str out)
                            :no-write     true
                            :no-search    true
                            :no-highlight true}
                           opts)))
       @sink
       (str err)])))

(defn- doctor-errors
  [dir]
  (binding [*err* (java.io.StringWriter.)]
    (try
      (with-out-str (cli/doctor {:site-dir (str dir)}))
      []
      (catch clojure.lang.ExceptionInfo e
        (mapv #(str (:message %) (when-let [h (:hint %)] (str " " h)))
              (:clogem/errors (ex-data e)))))))

(defn- try-sym-link!
  [link target]
  (try
    (fs/create-sym-link link target)
    true
    (catch Exception _ false)))

;; ---------------------------------------------------------------------------
;; 1. Default build & CSS contract

(deftest default-build-ships-zero-code-font-files-and-theme-css-protects-inner-spans
  (let [theme-css  (slurp "src/clogem/theme/resources/css/theme.css")
        themes-css (slurp "src/clogem/theme/resources/css/themes.css")
        rules      (cp/parse theme-css)
        all-rules  (cp/parse (str theme-css "\n" themes-css))
        font-mono  ((cp/palette rules :light) "--fontMono")]
    (testing "theme.css defines --fontMono with Cascadia Code / Cascadia Mono, targets code *, kbd *, samp *, and prevents 1-char table first-column squeezing"
      (is (= "\"Cascadia Code\", \"Cascadia Mono\", ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, \"Liberation Mono\", \"Source Han Sans SC\", \"Source Han Sans TC\", \"Noto Sans Mono CJK SC\", monospace"
             font-mono))
      (is (= "var(--codeFont, var(--fontMono))"
             ((cp/rule rules "code, pre, kbd, samp, code *, kbd *, samp *") "font-family")))
      (is (= "nowrap" ((cp/rule rules "th") "white-space")))
      (is (= "7em" ((cp/rule rules "td") "min-width")))
      (is (= "9.75em" ((cp/rule rules "th:first-child, td:first-child") "min-width"))))

    (testing "no built-in theme preset overrides --fontMono or --codeFont, or resets code/pre font-family"
      (doseq [tid (remove #{"default"} themes/builtin-ids)
              mode [:light :dark :read]]
        (let [el  (update (cp/html-state mode :card) :attrs assoc "data-theme" tid)
              pal (cp/computed all-rules el (:env (get cp/modes mode)))]
          (is (= font-mono (pal "--fontMono")) (str tid " " mode))
          (is (nil? (pal "--codeFont")) (str tid " " mode))))
      (let [preset-code-ff (for [r (cp/parse themes-css)
                                 :when (some #(re-find #"\b(?:code|pre|kbd|samp)\b" %) (:selectors r))
                                 [p v] (:decls r)
                                 :when (= "font-family" p)]
                             [(:selectors r) v])]
        (is (empty? preset-code-ff) (pr-str preset-code-ff)))))

  (testing "unconfigured default site emits 0 css/code-font.css, 0 fonts/code/*, and 0 extra <link> tags"
    (with-temp-site base-site-edn {}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)
              html   (slurp (fs/file out "index.html"))]
          (is (empty? ds) (pr-str ds))
          (is (not (fs/exists? (fs/path out "clogem" "css" "code-font.css"))))
          (is (not (fs/exists? (fs/path out "clogem" "fonts" "code"))))
          (is (not (str/includes? html "code-font.css")))
          (is (not (str/includes? html "<style"))))))))

;; ---------------------------------------------------------------------------
;; 2. Plain string :code-font, :highlight fallback, :theme precedence & check-keys!

(deftest string-code-font-and-precedence-between-theme-and-highlight
  (testing "plain font name under :theme {:code-font \"Fira Code\"} quotes automatically with var(--fontMono)"
    (let [theme-css (slurp "src/clogem/theme/resources/css/theme.css")]
      (with-temp-site (assoc-in base-site-edn [:theme :code-font] "Fira Code") {}
        (fn [dir out]
          (let [[_ ds] (run-build! dir out)
                css-f  (fs/path out "clogem" "css" "code-font.css")
                css    (slurp (fs/file css-f))
                html   (slurp (fs/file out "pages" "cf0001" "index.html"))]
            (is (empty? ds) (pr-str ds))
            (is (fs/regular-file? css-f))
            (is (= "\"Fira Code\", var(--fontMono)"
                   ((cp/rule css ":root") "--codeFont")))
            (is (str/starts-with? ((cp/palette (str theme-css "\n" css) :light) "--codeFont")
                                  "\"Fira Code\", \"Cascadia Code\", \"Cascadia Mono\""))
            (is (re-find #"<link href=\"/clogem/css/code-font\.css\?v=[0-9a-f]{8}\" rel=\"stylesheet\" />" html))
            (is (not (str/includes? html "<style"))))))))

  (testing "plain font name under :highlight {:code-font \"JetBrains Mono\"} works with 0 warnings"
    (with-temp-site (assoc-in base-site-edn [:highlight :code-font] "JetBrains Mono") {}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)
              css    (slurp (fs/file out "clogem" "css" "code-font.css"))]
          (is (empty? ds) (pr-str ds))
          (is (= "\"JetBrains Mono\", var(--fontMono)"
                 ((cp/rule css ":root") "--codeFont")))))))

  (testing "full CSS font stack string is preserved verbatim and :theme :code-font beats :highlight :code-font"
    (let [edn (-> base-site-edn
                  (assoc-in [:theme :code-font] "\"Fira Code\", \"JetBrains Mono\", monospace")
                  (assoc-in [:highlight :code-font] "Cascadia Mono"))]
      (with-temp-site edn {}
        (fn [dir out]
          (let [[_ ds] (run-build! dir out)
                css    (slurp (fs/file out "clogem" "css" "code-font.css"))]
            (is (empty? ds) (pr-str ds))
            (is (= "\"Fira Code\", \"JetBrains Mono\", monospace"
                   ((cp/palette css :light) "--codeFont"))))))))

  (testing "config/check-keys! accepts all valid :code-font map and :src vector shapes with 0 warnings, and warns on typos"
    (let [[_ ok-ds] (diag/collecting
                     (config/check-keys!
                      {:theme     {:code-font {:family     "Fira Code"
                                               :src        [{:path   "assets/fonts/FiraCode-Regular.woff2"
                                                             :weight "400"
                                                             :style  "normal"
                                                             :format "woff2"}
                                                            {:url    "https://cdn.example/FiraCode-Bold.woff2"
                                                             :weight "700"}]
                                               :stylesheet "https://cdn.example/fira.css"
                                               :ligatures  true
                                               :weight     "400"
                                               :style      "normal"
                                               :fallback   "var(--fontMono)"}}
                       :highlight {:code-font {:family "JetBrains Mono"
                                               :src    {:path "fonts/JB.woff2" :weight "400"}}}}))
          [_ bad-ds] (diag/collecting
                      (config/check-keys!
                       {:theme {:code-font {:family "Fira Code"
                                            :ligaturs true
                                            :src [{:path "a.woff2" :weigth "400"}]}}}))]
      (is (empty? ok-ds) (pr-str ok-ds))
      (is (= 2 (count (diag/warnings bad-ds))) (pr-str bad-ds))
      (is (some #(str/includes? (:message %) ":theme :code-font :ligaturs") bad-ds))
      (is (some #(str/includes? (:message %) ":theme :code-font :src 0 :weigth") bad-ds)))))

;; ---------------------------------------------------------------------------
;; 3. Local relative .woff2 bundling, multi-weight vector, ligatures & :site :base

(deftest local-woff2-bundling-fingerprinting-ligatures-and-base-path
  (let [edn (-> base-site-edn
                (assoc-in [:site :base] "/docs/")
                (assoc :theme {:preset    :monograph
                               :code-font {:family    "Fira Code"
                                           :src       [{:path   "assets/fonts/FiraCode-Regular.woff2"
                                                        :weight "400"}
                                                       {:path   "fonts/FiraCode-Bold.woff2"
                                                        :weight "700"
                                                        :style  "italic"}]
                                           :ligatures true}}))]
    (with-temp-site edn
      {"assets/fonts/FiraCode-Regular.woff2" fake-woff2-regular-bytes
       "fonts/FiraCode-Bold.woff2"           fake-woff2-bold-bytes
       "overrides/custom.css"                ":root { --customMarker: 1; }\n"}
      (fn [dir out]
        (let [[_ ds]   (run-build! dir out)
              reg-out  (fs/path out "clogem" "fonts" "code" "0-FiraCode-Regular.woff2")
              bold-out (fs/path out "clogem" "fonts" "code" "1-FiraCode-Bold.woff2")
              css-out  (fs/path out "clogem" "css" "code-font.css")
              reg-v    (assets/fingerprint fake-woff2-regular-bytes)
              bold-v   (assets/fingerprint fake-woff2-bold-bytes)
              css-bs   (fs/read-all-bytes css-out)
              css-v    (assets/fingerprint css-bs)
              css      (String. ^bytes css-bs "UTF-8")
              html     (slurp (fs/file out "zh-Hans" "pages" "cf0001" "index.html"))]
          (is (empty? ds) (pr-str ds))
          (is (fs/regular-file? reg-out))
          (is (fs/regular-file? bold-out))
          (is (= (seq fake-woff2-regular-bytes) (seq (fs/read-all-bytes reg-out))))
          (is (= (seq fake-woff2-bold-bytes) (seq (fs/read-all-bytes bold-out))))

          (testing "generated css/code-font.css fingerprints relative font URLs and emits --codeFont + ligatures"
            (is (str/includes? css (str "src: url(\"../fonts/code/0-FiraCode-Regular.woff2?v=" reg-v "\") format(\"woff2\");")))
            (is (str/includes? css "font-weight: 400;"))
            (is (str/includes? css (str "src: url(\"../fonts/code/1-FiraCode-Bold.woff2?v=" bold-v "\") format(\"woff2\");")))
            (is (str/includes? css "font-weight: 700;"))
            (is (str/includes? css "font-style: italic;"))
            (is (str/includes? css "font-display: swap;"))
            (is (= "\"Fira Code\", var(--fontMono)"
                   ((cp/rule css ":root") "--codeFont")))
            (is (str/includes? css "font-variant-ligatures: contextual;"))
            (is (str/includes? css "font-feature-settings: \"calt\" 1;")))

          (testing "<head> links base-prefixed fingerprinted code-font.css after theme.css & themes.css and before overrides/custom.css"
            (let [theme-pos  (str/index-of html "/docs/clogem/css/theme.css?v=")
                  themes-pos (str/index-of html "/docs/clogem/css/themes.css?v=")
                  cf-href    (str "/docs/clogem/css/code-font.css?v=" css-v)
                  cf-pos     (str/index-of html cf-href)
                  cust-pos   (str/index-of html "/docs/clogem/overrides/custom.css?v=")]
              (is (some? theme-pos))
              (is (some? themes-pos))
              (is (some? cf-pos) html)
              (is (some? cust-pos))
              (is (< theme-pos themes-pos cf-pos cust-pos))
              (is (not (str/includes? html "<style")))))))))

  (testing ":ligatures false disables contextual ligatures"
    (with-temp-site (assoc-in base-site-edn [:theme :code-font]
                              {:family "Fira Code" :ligatures false})
      {}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)
              css    (slurp (fs/file out "clogem" "css" "code-font.css"))]
          (is (empty? ds) (pr-str ds))
          (is (str/includes? css "font-variant-ligatures: none;"))
          (is (str/includes? css "font-feature-settings: \"calt\" 0;")))))))

;; ---------------------------------------------------------------------------
;; 4. External CDN :stylesheet + remote CDN :src URLs

(deftest cdn-stylesheet-and-remote-src-urls
  (let [cdn-css "https://cdn.jsdelivr.net/npm/firacode@6.2.0/distr/fira_code.css"
        cdn-vf  "https://cdn.jsdelivr.net/npm/firacode@6.2.0/distr/woff2/FiraCode-VF.woff2"
        edn     (-> base-site-edn
                    (assoc-in [:site :base] "/docs/")
                    (assoc-in [:theme :code-font]
                              {:family     "Fira Code"
                               :stylesheet [cdn-css "/assets/fonts/extra.css"]
                               :src        cdn-vf
                               :weight     "300 700"
                               :fallback   "\"JetBrains Mono\", monospace"}))]
    (with-temp-site edn {}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)
              css    (slurp (fs/file out "clogem" "css" "code-font.css"))
              html   (slurp (fs/file out "index.html"))]
          (is (empty? ds) (pr-str ds))
          (is (not (fs/exists? (fs/path out "clogem" "fonts" "code")))
              "remote :src exports 0 local font files")
          (is (str/includes? css (str "src: url(\"" cdn-vf "\") format(\"woff2\");")))
          (is (str/includes? css "font-weight: 300 700;"))
          (is (= "\"Fira Code\", \"JetBrains Mono\", monospace"
                 ((cp/palette css :light) "--codeFont")))
          (let [ss1-pos (str/index-of html (str "href=\"" cdn-css "\""))
                ss2-pos (str/index-of html "href=\"/docs/assets/fonts/extra.css\"")
                cf-pos  (str/index-of html "/docs/clogem/css/code-font.css?v=")]
            (is (some? ss1-pos) html)
            (is (some? ss2-pos) html)
            (is (some? cf-pos) html)
            (is (< ss1-pos ss2-pos cf-pos)
                "external :stylesheet links precede generated css/code-font.css")))))))

;; ---------------------------------------------------------------------------
;; 5. Validation errors (doctor & build): missing files, traversal, CSS injection

(deftest invalid-code-font-configs-fail-doctor-and-build
  (testing "missing local font file fails doctor and build without writing dist/"
    (with-temp-site (assoc-in base-site-edn [:theme :code-font]
                              {:family "Fira Code"
                               :src    "assets/fonts/Missing.woff2"})
      {}
      (fn [dir out]
        (let [errs (doctor-errors dir)]
          (is (= 1 (count errs)) (pr-str errs))
          (is (str/includes? (first errs) "Missing.woff2") (first errs))
          (is (str/includes? (first errs) "does not exist") (first errs))
          (is (thrown? clojure.lang.ExceptionInfo (run-build! dir out)))
          (is (not (fs/exists? out)))))))

  (testing "path traversal, leading /, .git overlap, and non-font extensions are rejected"
    (doseq [bad-src ["../outside.woff2"
                     "assets/../../outside.woff2"
                     "/etc/passwd.woff2"
                     ".git/objects/font.woff2"
                     "site.edn"]]
      (with-temp-site (assoc-in base-site-edn [:theme :code-font]
                                {:family "Fira Code" :src bad-src})
        {}
        (fn [dir _out]
          (let [errs (doctor-errors dir)]
            (is (seq errs) (str "expected error for " (pr-str bad-src))))))))

  (testing "symlink escaping site-dir is rejected"
    (let [outside (fs/create-temp-file {:prefix "outside-font-" :suffix ".woff2"})]
      (try
        (fs/write-bytes outside fake-woff2-regular-bytes)
        (with-temp-site (assoc-in base-site-edn [:theme :code-font]
                                  {:family "Fira Code" :src "assets/fonts/escape.woff2"})
          {}
          (fn [dir _out]
            (fs/create-dirs (fs/path dir "assets" "fonts"))
            (when (try-sym-link! (fs/path dir "assets" "fonts" "escape.woff2") outside)
              (let [errs (doctor-errors dir)]
                (is (some #(str/includes? % "symbolic link") errs) (pr-str errs))))))
        (finally
          (fs/delete-if-exists outside)))))

  (testing "CSS-injection characters in string :code-font, :family, :fallback, :stylesheet, :weight, or :style are rejected"
    (doseq [bad-cf ["   "
                    "Fira Code; } body { background: red"
                    "Fira Code\" } * { display: none } /*"
                    "Fira Code\nbody { color: red }"
                    "</style><script>alert(1)</script>"
                    "\"Fira Code"
                    {:family "Fira\"; } body { color: red; --x: \""}
                    {:family "Fira; color: red"}
                    {:family "Fira</style>"}
                    {:family "Fira Code" :fallback "monospace; } body { color: red"}
                    {:family "Fira Code" :stylesheet "http://insecure.example/fira.css"}
                    {:family "Fira Code" :stylesheet "javascript:alert(1)"}
                    {:family "Fira Code" :ligatures "yes"}
                    {:family "Fira Code" :weight "400; color: red"}
                    {:family "Fira Code" :style "normal; color: red"}]]
      (with-temp-site (assoc-in base-site-edn [:theme :code-font] bad-cf) {}
        (fn [dir _out]
          (let [errs (doctor-errors dir)]
            (is (seq errs) (str "expected error for " (pr-str bad-cf)))))))))

(deftest watch-files-tracks-safe-local-font-paths-only
  (with-temp-site
    (assoc-in base-site-edn [:theme :code-font]
              {:family "Fira Code"
               :src    ["fonts/FiraCode-Regular.woff2"
                        {:path "../outside.woff2" :weight "400"}
                        {:url "https://cdn.example/FiraCode-Bold.woff2" :weight "700"}]})
    {}
    (fn [dir _out]
      (let [[cfg _] (diag/collecting (config/load-config (str dir)))
            watched (mapv str (code-font/watch-files cfg))]
        (is (= [(str (fs/normalize (fs/absolutize (fs/path dir "fonts" "FiraCode-Regular.woff2"))))]
               watched))))))

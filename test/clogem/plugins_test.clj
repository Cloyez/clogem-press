;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.plugins-test
  "Unit and end-to-end integration tests for Plugin API v1 (`clogem.plugins`),
  pipeline wiring (`cli`, `containers`, `markdown`, `highlight`, `render`, `dev`),
  multi-file WASM/font `:dir-source` bundling under `:site :base`, SHA-256
  verified cache helpers, and official `plugins/{tabs,diagrams,zoom}`."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [org.httpkit.server :as hk]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.fake-tools :as fake]
            [clogem.plugins :as plugins]
            [clogem.render :as render]
            [clogem.tools :as tools]))

;; ---------------------------------------------------------------------------
;; Helpers & self-contained fixtures

(defn- with-temp-dir
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-plugins-test"})]
    (try (f dir)
         (finally (fake/delete-tree! dir)))))

(defn- write-files!
  [root file-map]
  (doseq [[rel content] file-map
          :let [dest (fs/path root rel)]]
    (fs/create-dirs (fs/parent dest))
    (if (bytes? content)
      (fs/write-bytes dest content)
      (spit (fs/file dest) (str content)))))

(defn- make-fake-katex-dir!
  [root]
  (let [kdir (fs/path root "fake-katex")]
    (write-files!
     kdir
     {"katex.min.js"                   "window.katex={render:function(){}};\n"
      "katex.min.css"                  "@font-face{src:url(fonts/KaTeX_Main-Regular.woff2)}\n"
      "fonts/KaTeX_Main-Regular.woff2" (.getBytes "FAKE-WOFF2" "UTF-8")})
    kdir))

(defn- make-zip-bytes
  "Build an in-memory `.zip` byte array from `{rel-path bytes-or-string}`."
  [entries]
  (let [baos (java.io.ByteArrayOutputStream.)]
    (with-open [zos (java.util.zip.ZipOutputStream. baos)]
      (doseq [[rel v] entries
              :let [bs (if (bytes? v) v (.getBytes (str v) "UTF-8"))]]
        (.putNextEntry zos (java.util.zip.ZipEntry. (str rel)))
        (.write zos ^bytes bs)
        (.closeEntry zos)))
    (.toByteArray baos)))

(defn- sha256-bytes
  [^bytes bs]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md bs)))))

(defn- copy-official-plugins!
  "Copy `plugins/{tabs,diagrams,zoom,tikz}` into `<site-dir>/plugins/` so relative
  `:path \"plugins/tabs\"` entries work inside isolated temp sites without any
  host-specific absolute path."
  [site-dir]
  (doseq [nm ["tabs" "diagrams" "zoom" "tikz"]
          :let [src (fs/path "plugins" nm)]
          :when (fs/directory? src)]
    (fs/copy-tree src (fs/path site-dir "plugins" nm) {:replace-existing true})))

(defn- official-plugins-present?
  []
  (and (fs/directory? (fs/path "plugins" "tabs"))
       (fs/directory? (fs/path "plugins" "diagrams"))
       (fs/directory? (fs/path "plugins" "zoom"))))

;; Simulated third-party standalone author plugin registered in memory (`:ns`)
(defn- install-acme-callout-ns!
  []
  (let [ns-sym 'acme.clogem.callout
        n      (create-ns ns-sym)]
    (binding [*ns* n]
      (clojure.core/refer-clojure)
      (require '[clojure.string :as str]
               '[hiccup2.core :as h]))
    (intern n 'plugin
            {:id                 :acme/callout
             :api-version        1
             :min-clogem-version "0.3.0"
             :default-opts       {:default-title "Callout"
                                  :badge         "ACME"}
             :validate-opts
             (fn [opts]
               (cond-> []
                 (not (string? (:default-title opts)))
                 (conj {:level   :error
                        :message ":default-title must be a string."
                        :hint    "Pass :opts {:default-title \"Note\"}."})
                 (:deprecated-flag opts)
                 (conj {:level   :warning
                        :message ":deprecated-flag is deprecated and ignored."})))
             :containers
             {"callout"
              (fn [{:keys [args body opts render-markdown]}]
                (let [title (or (not-empty (str/trim (str args))) (:default-title opts))]
                  {:html   (str (h/html
                                 [:aside.acme-callout {:data-badge (:badge opts)}
                                  [:div.acme-callout__title title]
                                  [:div.acme-callout__body (h/raw (render-markdown body))]]))
                   :assets [{:path "callout.css" :content ".acme-callout{border-left:3px solid var(--accent)}"}]
                   :styles ["callout.css"]}))}
             :code-fences
             {"acme-box"
              (fn [{:keys [code info]}]
                {:hiccup  [:div.acme-box {:data-info info} (str/trim code)]
                 :assets  [{:path "box.js" :content "window.__acmeBox=true;"}]
                 :scripts ["box.js"]})}
             :ast-renderers
             {:blockquote
              (fn [next-renderer {:keys [ctx node]}]
                [:div.acme-quote-wrap (next-renderer ctx node)])}
             :page-transform
             (fn [{:keys [hiccup]}]
               (let [s (pr-str hiccup)]
                 (if (str/includes? s "data-acme-stamp")
                   {:hiccup hiccup
                    :head   [[:meta {:name "x-acme-stamped" :content "1"}]]}
                   {:hiccup hiccup})))})))

;; ---------------------------------------------------------------------------
;; 1. Plugin loading modes, third-party author hooks, `:enabled false`, & errors

(deftest plugin-loading-modes-and-third-party-hooks
  (install-acme-callout-ns!)

  (testing "simulated third-party :ns plugin exercises all 4 hooks + per-page zero overhead"
    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"site.edn"
          (pr-str {:site      {:title "ACME Site"}
                   :search    {:provider :none}
                   :highlight {:provider :none}
                   :plugins   [{:ns   'acme.clogem.callout
                                :opts {:default-title "Heads Up"
                                       :badge         "PRO"}}]})
          "content/01.Guide/01.rich.md"
          (str "---\ntitle: Rich\ndate: \"2026-02-01\"\npermalink: /pages/rich01/\n---\n\n"
               "::: callout Custom Alert\n"
               "> Quoted inside callout\n\n"
               "```acme-box demo=1\nhello box\n```\n"
               ":::\n\n"
               "<div data-acme-stamp=\"yes\">stamped</div>\n")
          "content/01.Guide/02.plain.md"
          "---\ntitle: Plain\ndate: \"2026-02-02\"\npermalink: /pages/pln002/\n---\n\nJust normal text.\n"})
        (binding [diag/*sink* (atom [])
                  *err*       (java.io.StringWriter.)]
          (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
        (let [dist       (fs/path dir "dist")
              rich-html  (slurp (fs/file dist "pages" "rich01" "index.html"))
              plain-html (slurp (fs/file dist "pages" "pln002" "index.html"))]
          (is (fs/regular-file? (fs/path dist "clogem" "plugins" "acme-callout" "callout.css")))
          (is (fs/regular-file? (fs/path dist "clogem" "plugins" "acme-callout" "box.js")))
          (is (str/includes? rich-html "class=\"acme-callout\""))
          (is (str/includes? rich-html "data-badge=\"PRO\""))
          (is (str/includes? rich-html "Custom Alert"))
          (is (str/includes? rich-html "class=\"acme-quote-wrap\""))
          (is (str/includes? rich-html "class=\"acme-box\""))
          (is (str/includes? rich-html "name=\"x-acme-stamped\""))
          (is (re-find #"/clogem/plugins/acme-callout/callout\.css\?v=[0-9a-f]{8}" rich-html))
          (is (re-find #"/clogem/plugins/acme-callout/box\.js\?v=[0-9a-f]{8}" rich-html))
          ;; Zero-overhead invariant on unused sibling page
          (is (not (str/includes? plain-html "acme-callout")))
          (is (not (str/includes? plain-html "x-acme-stamped")))))))

  (testing "local :path directory, local :path .clj file, classpath :ns, and dev watch-paths"
    (with-temp-dir
      (fn [dir]
        ;; Create a standalone local plugin directory + single-file plugin
        (write-files!
         dir
         {"local-plugins/ alpha-dir/deps.edn" "{:paths [\"src\" \"resources\"]}"})
        ;; Clean directory name without space:
        (fs/delete-tree (fs/path dir "local-plugins"))
        (write-files!
         dir
         {"local-plugins/pdir/deps.edn"
          "{:paths [\"src\" \"resources\"]}\n"
          "local-plugins/pdir/resources/local_pdir/pdir.css"
          ".pdir-note { color: var(--accent); }\n"
          "local-plugins/pdir/src/local_pdir/core.clj"
          (str "(ns local-pdir.core)\n"
               "(def plugin\n"
               "  {:id :local/pdir\n"
               "   :api-version 1\n"
               "   :containers {\"pdir\" (fn [{:keys [body]}] {:html (str \"<div class='pdir-note'>\" body \"</div>\")\n"
               "                                               :assets [{:path \"pdir.css\" :resource \"local_pdir/pdir.css\"}]\n"
               "                                               :styles [\"pdir.css\"]})}})\n")
          "local-plugins/single_plugin.clj"
          (str "(ns local-single.plugin)\n"
               "(defn plugin []\n"
               "  {:id :local/single\n"
               "   :api-version 1\n"
               "   :code-fences {\"single-fence\" (fn [{:keys [code]}] [:pre.single-fence code])}})\n")})
        ;; 1. Load via :path directory, :path .clj file, and :ns
        (spit (fs/file dir "site.edn")
              (pr-str {:site    {:title "Modes"}
                       :plugins [{:path "local-plugins/pdir"}
                                 {:path "local-plugins/single_plugin.clj"}
                                 {:ns   'acme.clogem.callout}
                                 {:path "local-plugins/disabled-missing"
                                  :enabled false}]}))
        (let [[cfg ds] (diag/collecting (config/load-config (str dir)))
              [reg lds] (diag/collecting (plugins/load-plugins cfg))
              wp        (plugins/watch-paths cfg)
              wpaths    (set (map str (dev/watched-paths cfg)))
              wspecs    (dev/watch-specs cfg)]
          (is (empty? (diag/errors ds)))
          (is (empty? (diag/errors lds)) (pr-str lds))
          (is (= ["local-pdir" "local-single" "acme-callout"]
                 (mapv :slug (:plugins reg))))
          (is (= #{"single-fence" "acme-box"} (plugins/claimed-fences reg)))
          ;; Now that local-pdir.core is on classpath, loading it by `:ns` also works!
          (let [[reg2 lds2] (diag/collecting
                             (plugins/load-plugins (assoc cfg :plugins [{:ns 'local-pdir.core}])))]
            (is (empty? (diag/errors lds2)))
            (is (= ["local-pdir"] (mapv :slug (:plugins reg2)))))
          ;; Verify bb dev watches local :path directory and :path .clj file (and skips :enabled false)
          (is (= 1 (count (:dirs wp))))
          (is (= 1 (count (:files wp))))
          (is (contains? wpaths (str (fs/normalize (fs/absolutize (fs/path dir "local-plugins" "pdir"))))))
          (is (contains? wpaths (str (fs/normalize (fs/absolutize (fs/path dir "local-plugins" "single_plugin.clj"))))))
          (is (some #(and (:recursive? %)
                          (str/ends-with? (:path %) "pdir"))
                    wspecs))
          (is (some #(and (not (:recursive? %))
                          (some (fn [f] (str/ends-with? f "single_plugin.clj")) (:only %)))
                    wspecs)))))

    (when (official-plugins-present?)
      (testing "official plugins/tabs loads via directory :path, .clj file :path, and classpath :ns"
        (with-temp-dir
          (fn [dir]
            (copy-official-plugins! dir)
            (doseq [entry [{:path "plugins/tabs"}
                           {:path "plugins/tabs/src/clogem_plugin/tabs.clj"}
                           {:ns   'clogem-plugin.tabs}]]
              (spit (fs/file dir "site.edn") (pr-str {:plugins [entry]}))
              (let [[cfg _]   (diag/collecting (config/load-config (str dir)))
                    [reg lds] (diag/collecting (plugins/load-plugins cfg))]
                (is (empty? (diag/errors lds)) (pr-str entry lds))
                (is (= ["tabs"] (mapv :slug (:plugins reg))) (pr-str entry))
                (is (plugins/container? reg "tabs") (pr-str entry)))))))))

  (testing ":enabled false completely disables a plugin (0 assets, 0 tags, 0 fence claims)"
    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"site.edn"
          (pr-str {:site      {:title "Disabled"}
                   :search    {:provider :none}
                   :highlight {:provider :none}
                   :plugins   [{:ns      'acme.clogem.callout
                                :enabled false}]})
          "content/01.Guide/01.page.md"
          "---\ntitle: P\ndate: \"2026-02-01\"\npermalink: /pages/dis001/\n---\n\n```acme-box\nplain code\n```\n"})
        (let [[cfg _] (diag/collecting (config/load-config (str dir)))
              cfg'    (plugins/ensure-loaded cfg)]
          (is (not (plugins/active? cfg')))
          (is (empty? (plugins/claimed-fences cfg'))))
        (binding [diag/*sink* (atom [])
                  *err*       (java.io.StringWriter.)]
          (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
        (let [dist (fs/path dir "dist")
              html (slurp (fs/file dist "pages" "dis001" "index.html"))]
          (is (not (fs/exists? (fs/path dist "clogem" "plugins"))))
          (is (not (str/includes? html "/clogem/plugins/")))
          (is (str/includes? html "language-acme-box")))))))

(deftest plugin-validation-errors-and-warnings-in-doctor-and-build
  (install-acme-callout-ns!)
  ;; Register helper error-case plugin namespaces in memory
  (let [mk-ns! (fn [sym desc]
                 (let [n (create-ns sym)]
                   (intern n 'plugin desc)))]
    (mk-ns! 'bad.plugin.api-v2
            {:id :bad/api-v2 :api-version 2})
    (mk-ns! 'bad.plugin.min-ver
            {:id :bad/min-ver :api-version 1 :min-clogem-version "99.0.0"}))

  (doseq [[label plugins-vec expected-re]
          [["invalid :api-version 2"
            [{:ns 'bad.plugin.api-v2}]
            #"unsupported `:api-version` 2"]
           ["unmet :min-clogem-version 99.0.0"
            [{:ns 'bad.plugin.min-ver}]
            #"requires clogem-press >= 99\.0\.0"]
           ["duplicate plugin :id"
            [{:ns 'acme.clogem.callout} {:ns 'acme.clogem.callout}]
            #"duplicate plugin `:acme/callout`"]
           ["missing :path"
            [{:path "plugins/does-not-exist"}]
            #"plugin :path \"plugins/does-not-exist\" does not exist"]
           ["unknown :ns"
            [{:ns 'unknown.nonexistent.plugin}]
            #"could not load plugin namespace `unknown\.nonexistent\.plugin`"]
           [":validate-opts error"
            [{:ns 'acme.clogem.callout :opts {:default-title 42}}]
            #"plugin :acme/callout: :default-title must be a string"]]]
    (testing (str "doctor and build reject " label)
      (with-temp-dir
        (fn [dir]
          (write-files!
           dir
           {"site.edn"
            (pr-str {:site      {:title "Validation"}
                     :search    {:provider :none}
                     :highlight {:provider :none}
                     :plugins   plugins-vec})
            "content/01.Guide/01.a.md"
            "---\ntitle: A\ndate: \"2026-02-01\"\npermalink: /pages/val001/\n---\n\nHello.\n"})
          ;; 1. bb doctor reports the exact error and exits 1
          (let [doc-ex (try
                         (binding [*err* (java.io.StringWriter.)]
                           (with-out-str (cli/doctor {:site-dir (str dir)})))
                         nil
                         (catch clojure.lang.ExceptionInfo e e))
                errs   (:clogem/errors (ex-data doc-ex))]
            (is (some? doc-ex) label)
            (is (= 1 (:babashka/exit (ex-data doc-ex))) label)
            (is (some #(re-find expected-re (:message %)) errs)
                (str label " -> " (pr-str (map :message errs)))))
          ;; 2. bb build aborts before writing dist/
          (let [bld-ex (try
                         (binding [*err* (java.io.StringWriter.)]
                           (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
                         nil
                         (catch clojure.lang.ExceptionInfo e e))]
            (is (some? bld-ex) label)
            (is (not (fs/exists? (fs/path dir "dist")))
                (str label " must write nothing to dist/ when plugin validation fails")))))))

  (testing ":validate-opts warning is reported once without failing doctor or build"
    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"site.edn"
          (pr-str {:site      {:title "Warn"}
                   :url       "https://example.org"
                   :site-url  nil
                   :search    {:provider :none}
                   :highlight {:provider :none}
                   :plugins   [{:ns   'acme.clogem.callout
                                :opts {:deprecated-flag true}}]})
          "content/01.Guide/01.a.md"
          "---\ntitle: A\ndate: \"2026-02-01\"\npermalink: /pages/wrn001/\n---\n\nHello.\n"})
        (spit (fs/file dir "site.edn")
              (pr-str {:site      {:title "Warn" :url "https://example.org"}
                       :search    {:provider :none}
                       :highlight {:provider :none}
                       :plugins   [{:ns   'acme.clogem.callout
                                    :opts {:deprecated-flag true}}]}))
        (let [res (binding [*err* (java.io.StringWriter.)]
                    (let [w (atom nil)]
                      (with-out-str (reset! w (cli/doctor {:site-dir (str dir)})))
                      @w))]
          (is (empty? (:errors res)))
          (is (= 1 (count (filter #(str/includes? (:message %) ":deprecated-flag is deprecated")
                                  (:warnings res))))))))))

;; ---------------------------------------------------------------------------
;; 2. Multi-file WASM / Font `:dir-source`, `:site {:base "/docs/"}`, & caching

(deftest multi-file-wasm-font-dir-source-and-base-path
  (with-temp-dir
    (fn [dir]
      (let [bundle-dir (fs/path dir "wasm-bundle")
            wasm-bytes (byte-array [0x00 0x61 0x73 0x6d 0x01 0x00 0x00 0x00])
            dump-bytes (.getBytes "CORE-DUMP-BINARY-IMAGE" "UTF-8")
            font-bytes (.getBytes "WOFF2-CMR10-FONT-BYTES" "UTF-8")
            js-bytes   (.getBytes "const wasmUrl = new URL('./tex.wasm', document.currentScript.src);\n" "UTF-8")
            css-str    "@font-face { font-family: 'CMR10'; src: url(fonts/cmr10.woff2) format('woff2'); }\n.tex-svg { display: block; }\n"
            ns-sym     'acme.clogem.tex-wasm
            pns        (create-ns ns-sym)]
        (write-files!
         bundle-dir
         {"engine.js"         js-bytes
          "engine.css"        css-str
          "tex.wasm"          wasm-bytes
          "core.dump"         dump-bytes
          "fonts/cmr10.woff2" font-bytes})
        (intern pns 'plugin
                {:id          :acme/tex-wasm
                 :api-version 1
                 :code-fences
                 {"tikz"
                  (fn [{:keys [code opts]}]
                    {:hiccup  [:div.tex-svg {:data-src (str/trim code)}]
                     :assets  [{:dir-source (:bundle-dir opts)}]
                     :styles  ["engine.css"]
                     :scripts ["engine.js"]})}})

        (write-files!
         dir
         {"site.edn"
          (pr-str {:site      {:title "WASM Docs" :base "/docs/" :url "https://example.org"}
                   :search    {:provider :none}
                   :highlight {:provider :none}
                   :plugins   [{:ns   ns-sym
                                :opts {:bundle-dir (str bundle-dir)}}]})
          "overrides/custom.css"
          ".tex-svg { border: 1px solid red; }\n"
          "content/01.Guide/01.diagram.md"
          "---\ntitle: TikZ Page\ndate: \"2026-02-01\"\npermalink: /pages/wasm01/\n---\n\n```tikz\n\\draw (0,0) -- (1,1);\n```\n"
          "content/01.Guide/02.plain.md"
          "---\ntitle: Text Page\ndate: \"2026-02-02\"\npermalink: /pages/text02/\n---\n\nNo WASM or TikZ on this page.\n"})

        (let [[cfg ds] (diag/collecting (config/load-config (str dir)))
              _        (is (empty? (diag/errors ds)))
              [model ads] (diag/collecting (cli/analyse cfg))
              _        (is (empty? (diag/errors ads)))
              dist     (fs/path dir "dist")]
          ;; 1. Standalone `(render/page-map model)` thunk injects versioned tags in memory
          (let [pm        (render/page-map model)
                wasm-hic  ((get pm "/docs/pages/wasm01/"))
                plain-hic ((get pm "/docs/pages/text02/"))
                wasm-mem  (str (h/html wasm-hic))
                plain-mem (str (h/html plain-hic))]
            (is (re-find #"/docs/clogem/plugins/acme-tex-wasm/engine\.css\?v=[0-9a-f]{8}" wasm-mem))
            (is (re-find #"/docs/clogem/plugins/acme-tex-wasm/engine\.js\?v=[0-9a-f]{8}" wasm-mem))
            (is (not (str/includes? plain-mem "acme-tex-wasm")))
            (is (not (fs/exists? dist)) "page-map writes 0 files to disk"))

          ;; 2. `render/render-site` is 100% pure in memory — writes 0 files before `write-site!`
          (let [[rendered rds] (diag/collecting (render/render-site cfg model))]
            (is (empty? (diag/errors rds)))
            (is (not (fs/exists? dist)) "render-site MUST NOT write any files to disk before write-site!")

            ;; 3. `render/write-site!` writes all 5 plugin files atomically under <out>/clogem/plugins/<slug>/
            (render/write-site! rendered)
            (let [p-out     (fs/path dist "clogem" "plugins" "acme-tex-wasm")
                  font-fp   (plugins/fingerprint font-bytes)
                  out-css   (slurp (fs/file p-out "engine.css"))
                  css-fp    (plugins/fingerprint (.getBytes out-css "UTF-8"))
                  js-fp     (plugins/fingerprint js-bytes)
                  wasm-html (slurp (fs/file dist "pages" "wasm01" "index.html"))
                  text-html (slurp (fs/file dist "pages" "text02" "index.html"))
                  css-href  (str "/docs/clogem/plugins/acme-tex-wasm/engine.css?v=" css-fp)
                  js-href   (str "/docs/clogem/plugins/acme-tex-wasm/engine.js?v=" js-fp)
                  cust-idx  (str/index-of wasm-html "/docs/clogem/overrides/custom.css?v=")
                  plug-idx  (str/index-of wasm-html css-href)]
              (doseq [rel ["engine.js" "engine.css" "tex.wasm" "core.dump" "fonts/cmr10.woff2"]]
                (is (fs/regular-file? (fs/path p-out rel) {:nofollow-links true}) rel))
              (is (java.util.Arrays/equals wasm-bytes ^bytes (fs/read-all-bytes (fs/path p-out "tex.wasm"))))
              (is (java.util.Arrays/equals dump-bytes ^bytes (fs/read-all-bytes (fs/path p-out "core.dump"))))
              (is (java.util.Arrays/equals font-bytes ^bytes (fs/read-all-bytes (fs/path p-out "fonts" "cmr10.woff2"))))
              (is (java.util.Arrays/equals js-bytes ^bytes (fs/read-all-bytes (fs/path p-out "engine.js"))))
              (is (str/includes? out-css (str "url(fonts/cmr10.woff2?v=" font-fp ")"))
                  "engine.css rewrites relative font url(...) with fingerprint while keeping sibling filenames on disk")
              (is (some? plug-idx) wasm-html)
              (is (some? cust-idx) wasm-html)
              (is (< plug-idx cust-idx)
                  "plugin stylesheet MUST sit before overrides/custom.css so site overrides win the cascade")
              (is (str/includes? wasm-html js-href))
              (is (not (str/includes? text-html "acme-tex-wasm"))
                  "sibling page without tikz emits 0 plugin tags"))))))))

(deftest ensure-cached-file-and-archive-sha256-verification
  (with-temp-dir
    (fn [dir]
      (let [js-bytes  (.getBytes "window.__verifiedEngine = 1;\n" "UTF-8")
            js-sha    (sha256-bytes js-bytes)
            zip-bytes (make-zip-bytes {"engine.js"  "console.log('zip');\n"
                                       "tex.wasm"   (byte-array [0 97 115 109])
                                       "fonts/a.woff2" "FONT"})
            zip-sha   (sha256-bytes zip-bytes)
            hits      (atom {:js 0 :zip 0})
            srv       (hk/run-server
                       (fn [{:keys [uri]}]
                         (case uri
                           "/engine.min.js" (do (swap! hits update :js inc)
                                                {:status 200 :body (io/input-stream js-bytes)})
                           "/bundle.zip"    (do (swap! hits update :zip inc)
                                                {:status 200 :body (io/input-stream zip-bytes)})
                           {:status 404 :body "not found"}))
                       {:ip "127.0.0.1" :port 0 :legacy-return-value? false})]
        (try
          (let [port (hk/server-port srv)
                cfg  {:clogem/site-dir (str dir)
                      :tools           {:cache-dir ".tool-cache"}}]
            (binding [tools/*env* {}]
              ;; 1. Single file fetch + SHA-256 verify + cache reuse
              (let [p1 (binding [*err* (java.io.StringWriter.)]
                         (plugins/ensure-cached-file!
                          cfg :acme/engine
                          {:url      (str "http://127.0.0.1:" port "/engine.min.js")
                           :sha256   js-sha
                           :filename "engine.min.js"
                           :version  "1.0.0"}))
                    p2 (plugins/ensure-cached-file!
                        cfg :acme/engine
                        {:url      (str "http://127.0.0.1:" port "/engine.min.js")
                         :sha256   js-sha
                         :filename "engine.min.js"
                         :version  "1.0.0"})]
                (is (= p1 p2))
                (is (= 1 (:js @hits)) "second call hits verified local cache with 0 network requests")
                (is (java.util.Arrays/equals js-bytes ^bytes (fs/read-all-bytes (fs/path p1)))))

              ;; 2. Bad SHA-256 is rejected and bad download deleted
              (is (thrown-with-msg?
                   clojure.lang.ExceptionInfo
                   #"sha256 mismatch"
                   (binding [*err* (java.io.StringWriter.)]
                     (plugins/ensure-cached-file!
                      cfg :acme/bad
                      {:url      (str "http://127.0.0.1:" port "/engine.min.js")
                       :sha256   (apply str (repeat 64 "0"))
                       :filename "engine.min.js"
                       :version  "1.0.0"}))))

              ;; 3. Multi-file archive fetch + unpack + .clogem-verified.edn stamp + cache hit
              (let [d1 (binding [*err* (java.io.StringWriter.)]
                         (plugins/ensure-cached-archive!
                          cfg :acme/bundle
                          {:url     (str "http://127.0.0.1:" port "/bundle.zip")
                           :sha256  zip-sha
                           :archive :zip
                           :version "2.0.0"}))
                    d2 (plugins/ensure-cached-archive!
                        cfg :acme/bundle
                        {:url     (str "http://127.0.0.1:" port "/bundle.zip")
                         :sha256  zip-sha
                         :archive :zip
                         :version "2.0.0"})]
                (is (= d1 d2))
                (is (= 1 (:zip @hits)))
                (is (fs/regular-file? (fs/path d1 "tex.wasm")))
                (is (fs/regular-file? (fs/path d1 "fonts" "a.woff2"))))))
          (finally
            (hk/server-stop! srv)))))))

;; ---------------------------------------------------------------------------
;; 3. Official `plugins/{tabs,diagrams,zoom}` integration tests (100% offline)

(deftest official-tabs-diagrams-zoom-integration
  (if-not (official-plugins-present?)
    (is true "plugins/{tabs,diagrams,zoom} workspace not present; skipping local monorepo integration check")
    (with-temp-dir
      (fn [dir]
        (copy-official-plugins! dir)
        (let [kdir       (make-fake-katex-dir! dir)
              chroma-bin (fake/fake-chroma! (fs/path dir "fake-chroma"))
              mock-mmd   (fs/path dir "mock-mermaid.min.js")]
          (spit (fs/file mock-mmd) "window.mermaid={initialize:function(){},render:function(){}};\n")
          (write-files!
           dir
           {"assets/logo.svg"
            "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"></svg>\n"
            "assets/photo.png"
            "FAKE-PNG"
            "site.edn"
            (pr-str {:site      {:title "Official Plugins" :url "https://example.org"}
                     :theme     {:logo "/assets/logo.svg"}
                     :search    {:provider :none}
                     :highlight {:provider :chroma}
                     :tools     {:chroma {:path chroma-bin}}
                     :markdown  {:math {:provider :katex}}
                     :plugins   [{:path "plugins/tabs"
                                  :opts {:style              :pills
                                         :remember-selection true}}
                                 {:path "plugins/diagrams"
                                  :opts {:theme        :neutral
                                         :mermaid-path "mock-mermaid.min.js"}}
                                 {:path "plugins/zoom"
                                  :opts {:margin  40
                                         :exclude ".no-zoom, a img"}}]})

            ;; Page 1: Tabs (with `@tab:active`, `@tab` literal inside code block, and nested `$E=mc^2$` math!)
            "content/01.Guide/01.tabs-page.md"
            (str "---\ntitle: Tabs Page\ndate: \"2026-02-01\"\npermalink: /pages/tab001/\n---\n\n"
                 "::: tabs os\n"
                 "@tab macOS\n"
                 "Run brew:\n\n"
                 "```bash\n"
                 "# literal @tab Windows inside fenced code must NOT split!\n"
                 "@tab NotATab\n"
                 "brew install bb\n"
                 "```\n\n"
                 "@tab:active Windows\n"
                 "Mass-energy equivalence inside tab: $E=mc^2$.\n"
                 ":::\n")

            ;; Page 2: Diagrams (`mermaid`, `flowchart`, `sequence`, fence theme=forest, inline init theme, + Clojure block)
            "content/01.Guide/02.diagrams-page.md"
            (str "---\ntitle: Diagrams Page\ndate: \"2026-02-02\"\npermalink: /pages/dgm002/\n---\n\n"
                 "```mermaid theme=forest\n"
                 "graph LR\n  A --> B\n"
                 "```\n\n"
                 "```flowchart\n"
                 "Start --> Stop\n"
                 "```\n\n"
                 "```sequence\n"
                 "Alice->>Bob: Hello\n"
                 "```\n\n"
                 "```mermaid\n"
                 "%%{init: {'theme': 'dark'}}%%\n"
                 "graph TD\n  X --> Y\n"
                 "```\n\n"
                 "```clojure\n"
                 "(defn greet [x] x)\n"
                 "```\n")

            ;; Page 3: Zoom (content image triggers zoom)
            "content/01.Guide/03.zoom-page.md"
            (str "---\ntitle: Zoom Page\ndate: \"2026-02-03\"\npermalink: /pages/zom003/\n---\n\n"
                 "![Architecture](/assets/photo.png)\n")

            ;; Page 4: Pure text (still has navbar logo chrome, so zoom MUST ignore chrome images and emit 0 bytes!)
            "content/01.Guide/04.plain-page.md"
            (str "---\ntitle: Plain Text\ndate: \"2026-02-04\"\npermalink: /pages/txt004/\n---\n\n"
                 "Pure text article with zero tabs, zero diagrams, zero math, and zero content images.\n")})

          ;; Run doctor and build — verify 0 unknown-language warnings from Chroma!
          (let [err-buf (java.io.StringWriter.)]
            (binding [tools/*env* {"CLOGEM_KATEX" (str kdir)}
                      *err*       err-buf]
              (let [doc-res (let [r (atom nil)]
                              (with-out-str (reset! r (cli/doctor {:site-dir (str dir)})))
                              @r)]
                (is (empty? (:errors doc-res)))
                (is (not-any? #(str/includes? (:message %) "unknown code language")
                              (:warnings doc-res))
                    (pr-str (:warnings doc-res))))
              (with-out-str (cli/build {:site-dir (str dir) :no-write true}))
              (is (not (str/includes? (str err-buf) "unknown code language"))
                  (str err-buf))))

          (let [dist      (fs/path dir "dist")
                tabs-html (slurp (fs/file dist "pages" "tab001" "index.html"))
                dgm-html  (slurp (fs/file dist "pages" "dgm002" "index.html"))
                zoom-html (slurp (fs/file dist "pages" "zom003" "index.html"))
                txt-html  (slurp (fs/file dist "pages" "txt004" "index.html"))]

            (testing "tabs page: pills style, remember-selection, @tab:active, literal @tab inside code preserved, nested math loads KaTeX"
              (is (str/includes? tabs-html "clogem-tabs clogem-tabs--pills"))
              (is (str/includes? tabs-html "data-tabs-style=\"pills\""))
              (is (str/includes? tabs-html "data-remember=\"true\""))
              (is (str/includes? tabs-html "data-tab-group=\"os\""))
              (is (= 2 (count (re-seq #"class=\"clogem-tabs__panel\"" tabs-html)))
                  "literal @tab inside ```bash block must not create a 3rd panel")
              (is (str/includes? tabs-html "data-tab-label=\"Windows\""))
              (is (re-find #"data-tab-active=\"true\"[^>]*data-tab-index=\"1\"|data-tab-index=\"1\"[^>]*data-tab-active=\"true\""
                           tabs-html))
              (is (str/includes? tabs-html "class=\"clogem-tabs__fallback-label\""))
              ;; Nested `$E=mc^2$` inside tab rendered `.clogem-math-inline` AND triggered KaTeX on this page!
              (is (str/includes? tabs-html "class=\"clogem-math-inline\""))
              (is (re-find #"/clogem/vendor/katex/katex\.min\.js\?v=[0-9a-f]{8}" tabs-html))
              (is (re-find #"/clogem/plugins/tabs/tabs\.css\?v=[0-9a-f]{8}" tabs-html))
              (is (re-find #"/clogem/plugins/tabs/tabs\.js\?v=[0-9a-f]{8}" tabs-html))
              ;; Zero diagrams or zoom on tabs page
              (is (not (str/includes? tabs-html "/clogem/plugins/diagrams/")))
              (is (not (str/includes? tabs-html "/clogem/plugins/zoom/"))))

            (testing "diagrams page: mermaid/flowchart/sequence intercepted, theme=forest, inline init theme, Chroma highlights Clojure"
              (is (= 4 (count (re-seq #"class=\"clogem-diagram\"" dgm-html))))
              (is (str/includes? dgm-html "data-diagram-theme=\"forest\""))
              (is (str/includes? dgm-html "data-inline-theme=\"dark\""))
              (is (str/includes? dgm-html "flowchart TD\nStart --&gt; Stop"))
              (is (str/includes? dgm-html "sequenceDiagram\nAlice-&gt;&gt;Bob: Hello"))
              ;; Clojure block on same page still highlighted by Chroma
              (is (str/includes? dgm-html "<span class=\"k\">defn</span>"))
              (let [cfg-json (second (re-find #"<script id=\"clogem-plugin-diagrams-config\" type=\"application/json\">(.*?)</script>"
                                              dgm-html))
                    parsed   (json/parse-string cfg-json)]
                (is (= {"theme" "neutral" "securityLevel" "strict"} parsed)))
              (is (re-find #"/clogem/plugins/diagrams/mermaid\.min\.js\?v=[0-9a-f]{8}" dgm-html))
              (is (re-find #"/clogem/plugins/diagrams/diagrams\.js\?v=[0-9a-f]{8}" dgm-html))
              (is (not (str/includes? dgm-html "/clogem/plugins/tabs/")))
              (is (not (str/includes? dgm-html "/clogem/plugins/zoom/"))))

            (testing "zoom page: emits medium-zoom + custom JSON config"
              (is (re-find #"/clogem/plugins/zoom/zoom\.css\?v=[0-9a-f]{8}" zoom-html))
              (is (re-find #"/clogem/plugins/zoom/medium-zoom\.min\.js\?v=[0-9a-f]{8}" zoom-html))
              (is (re-find #"/clogem/plugins/zoom/zoom-init\.js\?v=[0-9a-f]{8}" zoom-html))
              (let [cfg-json (second (re-find #"<script id=\"clogem-plugin-zoom-config\" type=\"application/json\">(.*?)</script>"
                                              zoom-html))
                    parsed   (json/parse-string cfg-json)]
                (is (= 40 (get parsed "margin")))
                (is (= ".no-zoom, a img" (get parsed "exclude")))))

            (testing "plain text page: 0 bytes from tabs, diagrams, zoom, or KaTeX despite navbar logo chrome"
              (is (str/includes? txt-html "clogem-navbar__logo"))
              (is (not (str/includes? txt-html "/clogem/plugins/")))
              (is (not (str/includes? txt-html "clogem-plugin-")))
              (is (not (str/includes? txt-html "katex")))))

          ;; Custom `:fences ["mmd"]` option test for `:diagrams`
        (testing "diagrams custom :fences [\"mmd\"] claims only mmd"
          (with-temp-dir
            (fn [dir2]
              (copy-official-plugins! dir2)
              (let [mock-mmd2 (fs/path dir2 "mock-mermaid.min.js")]
                (spit (fs/file mock-mmd2) "window.mermaid={};\n")
                (write-files!
                 dir2
                 {"site.edn"
                  (pr-str {:site      {:title "Custom Fences"}
                           :search    {:provider :none}
                           :highlight {:provider :none}
                           :plugins   [{:path "plugins/diagrams"
                                        :opts {:fences       ["mmd"]
                                               :mermaid-path "mock-mermaid.min.js"}}]})
                  "content/01.Guide/01.mmd.md"
                  (str "---\ntitle: MMD\ndate: \"2026-02-01\"\npermalink: /pages/mmd001/\n---\n\n"
                       "```mmd\ngraph TD\n  A-->B\n```\n\n"
                       "```mermaid\ngraph TD\n  C-->D\n```\n")})
                (binding [diag/*sink* (atom [])]
                  (with-out-str (cli/build {:site-dir (str dir2) :no-write true})))
                (let [html (slurp (fs/file dir2 "dist" "pages" "mmd001" "index.html"))]
                  (is (= 1 (count (re-seq #"class=\"clogem-diagram\"" html))))
                  (is (str/includes? html "data-diagram-fence=\"mmd\""))
                  (is (str/includes? html "language-mermaid"))))))))))))

;; ---------------------------------------------------------------------------
;; 4. Official `plugins/tikz` integration & `bb doctor` validation tests

(deftest official-tikz-plugin-integration
  (if-not (fs/directory? (fs/path "plugins" "tikz"))
    (is true "plugins/tikz workspace not present; skipping local monorepo integration check")
    (do
      (testing "plugins/deps.edn aggregate classpath exposes tikz/src and tikz/resources"
        (let [agg (read-string (slurp (fs/file "plugins" "deps.edn")))]
          (is (some #{"tikz/src"} (:paths agg)))
          (is (some #{"tikz/resources"} (:paths agg)))))

      (testing "bb doctor catches invalid :tikz :opts and warns on unknown option keys"
        (with-temp-dir
          (fn [dir]
            (copy-official-plugins! dir)
            (write-files!
             dir
             {"site.edn"
              (pr-str {:site    {:title "Bad TikZ Opts"}
                       :search  {:provider :none}
                       :plugins [{:path "plugins/tikz"
                                  :opts {:fences      []
                                         :invert-dark "yes"
                                         :copy-button 1
                                         :bundle-path ""
                                         :url         "ftp://invalid.example/tikz.zip"
                                         :sha256      "not-a-64-hex"
                                         :version     "../bad"
                                         :archive     :rar
                                         :extra-key   true}}]})
              "content/01.Guide/01.doc.md"
              "---\ntitle: Doc\ndate: \"2026-02-01\"\npermalink: /pages/doc001/\n---\n\nHello.\n"})
            (let [ex-d      (try
                              (binding [*err* (java.io.StringWriter.)]
                                (with-out-str (cli/doctor {:site-dir (str dir)}))
                                nil)
                              (catch clojure.lang.ExceptionInfo e
                                (ex-data e)))
                  err-msgs  (mapv :message (:clogem/errors ex-d))
                  warn-msgs (mapv :message (:clogem/warnings ex-d))]
              (is (= 1 (:babashka/exit ex-d)))
              (is (= 8 (count err-msgs)) (pr-str err-msgs))
              (is (some #(str/includes? % ":fences") err-msgs))
              (is (some #(str/includes? % ":invert-dark") err-msgs))
              (is (some #(str/includes? % ":copy-button") err-msgs))
              (is (some #(str/includes? % ":bundle-path") err-msgs))
              (is (some #(str/includes? % ":url") err-msgs))
              (is (some #(str/includes? % ":sha256") err-msgs))
              (is (some #(str/includes? % ":version") err-msgs))
              (is (some #(str/includes? % ":archive") err-msgs))
              (is (some #(str/includes? % ":extra-key") warn-msgs))))))

      (testing "offline multi-file bundle under :site {:base \"/docs/\"} + 0-byte plain page + CLOGEM_TIKZJAX override"
        (with-temp-dir
          (fn [dir]
            (copy-official-plugins! dir)
            (let [chroma-bin (fake/fake-chroma! (fs/path dir "fake-chroma"))
                  bundle-dir (fs/path dir "mock-tikz-bundle")]
              (write-files!
               bundle-dir
               {"tikzjax-cjk.js"  "window.TikzJaxCJK={renderTikzBlock:function(){}};\n"
                "fonts.css"       "@font-face{font-family:cmr10;src:url(fonts/cmr10.ttf) format('truetype')}\n"
                "tex.wasm"        (.getBytes "FAKE-WASM" "UTF-8")
                "core.dump"       (.getBytes "FAKE-DUMP" "UTF-8")
                "fonts/cmr10.ttf" (.getBytes "FAKE-TTF" "UTF-8")})
              (write-files!
               dir
               {"site.edn"
                (pr-str {:site      {:title "TikZ Docs"
                                     :url   "https://example.org"
                                     :base  "/docs/"}
                         :search    {:provider :none}
                         :highlight {:provider :chroma}
                         :tools     {:chroma {:path chroma-bin}}
                         :plugins   [{:path "plugins/tikz"
                                      :opts {:fences ["tikz" "chemfig"]}}]})
                "content/01.Guide/01.tikz-page.md"
                (str "---\ntitle: TikZ CJK Page\ndate: \"2026-02-01\"\npermalink: /pages/tkz001/\n---\n\n"
                     "```tikz\n"
                     "% safe closing tag inside comment: </script>\n"
                     "\\begin{tikzpicture}\n"
                     "  \\node[draw] (a) {中文节点 $x(t)$};\n"
                     "\\end{tikzpicture}\n"
                     "```\n\n"
                     "```chemfig invert=false copy=false\n"
                     "\\chemfig{H-O-H}\n"
                     "```\n")
                "content/01.Guide/02.plain-page.md"
                (str "---\ntitle: Plain Article\ndate: \"2026-02-02\"\npermalink: /pages/pln002/\n---\n\n"
                     "Ordinary article without any TikZ or Chemfig code fences.\n")})

              (let [err-buf (java.io.StringWriter.)]
                (binding [tools/*env* {"CLOGEM_TIKZJAX" (str bundle-dir)}
                          *err*       err-buf]
                  (let [doc-res (let [r (atom nil)]
                                  (with-out-str (reset! r (cli/doctor {:site-dir (str dir)})))
                                  @r)]
                    (is (empty? (:errors doc-res)) (pr-str (:errors doc-res)))
                    (is (not-any? #(str/includes? (:message %) "unknown code language")
                                  (:warnings doc-res))))
                  (with-out-str (cli/build {:site-dir (str dir) :no-write true}))
                  (is (not (str/includes? (str err-buf) "unknown code language")))))

              (let [dist        (fs/path dir "dist")
                    plug-out    (fs/path dist "clogem" "plugins" "tikz")
                    tikz-html   (slurp (fs/file dist "pages" "tkz001" "index.html"))
                    plain-html  (slurp (fs/file dist "pages" "pln002" "index.html"))
                    emitted-css (slurp (fs/file plug-out "fonts.css"))]
                ;; All multi-file WASM / dump / nested font assets emitted under <out>/clogem/plugins/tikz/
                (is (fs/regular-file? (fs/path plug-out "tikzjax-cjk.js")))
                (is (fs/regular-file? (fs/path plug-out "fonts.css")))
                (is (fs/regular-file? (fs/path plug-out "tex.wasm")))
                (is (fs/regular-file? (fs/path plug-out "core.dump")))
                (is (fs/regular-file? (fs/path plug-out "fonts" "cmr10.ttf")))
                (is (fs/regular-file? (fs/path plug-out "tikz.css")))
                (is (fs/regular-file? (fs/path plug-out "tikz-init.js")))
                ;; CSS url(fonts/cmr10.ttf) automatically received ?v=<8hex> fingerprint
                (is (re-find #"url\(fonts/cmr10\.ttf\?v=[0-9a-f]{8}\)" emitted-css))
                ;; :base "/docs/" properly prefixed on all <link> and <script> URLs
                (is (re-find #"/docs/clogem/plugins/tikz/fonts\.css\?v=[0-9a-f]{8}" tikz-html))
                (is (re-find #"/docs/clogem/plugins/tikz/tikz\.css\?v=[0-9a-f]{8}" tikz-html))
                (is (re-find #"/docs/clogem/plugins/tikz/tikzjax-cjk\.js\?v=[0-9a-f]{8}" tikz-html))
                (is (re-find #"/docs/clogem/plugins/tikz/tikz-init\.js\?v=[0-9a-f]{8}" tikz-html))
                ;; Shorthand normalization & per-fence attributes
                (is (= 2 (count (re-seq #"class=\"clogem-tikz\"" tikz-html))))
                (is (str/includes? tikz-html "\\begin{document}"))
                (is (str/includes? tikz-html "\\usepackage{chemfig}"))
                (is (str/includes? tikz-html "中文节点"))
                (is (str/includes? tikz-html "data-tikz-invert=\"false\""))
                (is (str/includes? tikz-html "data-tikz-copy=\"false\""))
                ;; Zero-overhead invariant on sibling plain page
                (is (not (str/includes? plain-html "/clogem/plugins/tikz/")))
                (is (not (str/includes? plain-html "clogem-plugin-tikz-config")))
                (is (not (str/includes? plain-html "clogem-tikz")))))))))))

;; ---------------------------------------------------------------------------
;; 7. Auto-loading `<site-dir>/bb.edn` & `deps.edn` under `bb --config`

(deftest site-bb-edn-and-deps-edn-auto-loading
  (testing "a site with its own bb.edn :deps (:local/root) and :ns plugin builds cleanly in-process and under `bb --config`"
    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"vendor/site-bb-plug/deps.edn"
          (pr-str {:paths ["src" "resources"]})
          "vendor/site-bb-plug/resources/site_bb_plug/pill.css"
          ".site-bb-pill{display:inline-block;padding:0.1rem 0.4rem}"
          "vendor/site-bb-plug/src/site_bb_plug/core.clj"
          (str "(ns site-bb-plug.core\n"
               "  (:require [clojure.java.io :as io]\n"
               "            [clojure.string :as str]\n"
               "            [hiccup2.core :as h]))\n\n"
               "(def plugin\n"
               "  {:id :site-bb-pill\n"
               "   :api-version 1\n"
               "   :default-opts {:prefix \"PILL\"}\n"
               "   :code-fences\n"
               "   {\"pill\"\n"
               "    (fn [{:keys [code opts]}]\n"
               "      {:hiccup [:span.site-bb-pill (str (:prefix opts) \": \" (str/trim code))]\n"
               "       :assets [{:path \"pill.css\" :content (slurp (io/resource \"site_bb_plug/pill.css\"))}]\n"
               "       :styles [\"pill.css\"]})}})\n")
          "bb.edn"
          (pr-str {:deps {'io.example/site-bb-plug {:local/root "vendor/site-bb-plug"}}})
          "site.edn"
          (pr-str {:site      {:title "Site With bb.edn"}
                   :langs     {:enabled [:en]}
                   :search    {:provider :none}
                   :highlight {:provider :none}
                   :plugins   [{:ns 'site-bb-plug.core :opts {:prefix "BB"}}]})
          "content/01.Guide/01.demo.md"
          (str "---\ntitle: Demo\ndate: \"2026-03-01\"\npermalink: /pages/bbp001/\n---\n\n"
               "```pill\nworks via site bb.edn\n```\n")})

        ;; 1. In-process `cli/doctor` + `cli/build`
        (let [doc-res (let [r (atom nil)]
                        (with-out-str (reset! r (cli/doctor {:site-dir (str dir)})))
                        @r)]
          (is (empty? (:errors doc-res)) (pr-str (:errors doc-res))))
        (with-out-str (cli/build {:site-dir (str dir) :no-write true}))
        (let [html (slurp (fs/file dir "dist" "pages" "bbp001" "index.html"))]
          (is (str/includes? html "<span class=\"site-bb-pill\">BB: works via site bb.edn</span>"))
          (is (re-find #"/clogem/plugins/site-bb-pill/pill\.css\?v=[0-9a-f]{8}" html)))

        ;; 2. Subprocess `cd <site-dir> && bb --config <generator>/bb.edn build`
        (when (and (System/getProperty "babashka.version") (fs/which "bb"))
          (let [gen-bb (str (fs/normalize (fs/absolutize "bb.edn")))
                sub-out (fs/path dir "dist-sub")
                res    (p/shell {:dir (str dir) :out :string :err :string :continue true}
                                "bb" "--config" gen-bb "build"
                                "--no-write" "--no-search" "--no-highlight"
                                "--out" (str sub-out))]
            (is (zero? (:exit res)) (str "STDOUT:\n" (:out res) "\nSTDERR:\n" (:err res)))
            (let [html (slurp (fs/file sub-out "pages" "bbp001" "index.html"))]
              (is (str/includes? html "<span class=\"site-bb-pill\">BB: works via site bb.edn</span>"))))))))

  (testing "fallback to <site-dir>/deps.edn :paths and clean diag/error! on malformed or missing site bb.edn :deps"
    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"deps.edn"
          (pr-str {:paths ["site-plugins/src"]})
          "site-plugins/src/site_deps_paths/core.clj"
          (str "(ns site-deps-paths.core)\n"
               "(def plugin {:id :site-deps-paths :api-version 1})\n")
          "site.edn"
          (pr-str {:plugins [{:ns 'site-deps-paths.core}]})})
        (let [[cfg ds] (diag/collecting (config/load-config (str dir)))
              [reg ds2] (diag/collecting (plugins/load-plugins cfg))]
          (is (empty? (diag/errors (concat ds ds2))) (pr-str ds ds2))
          (is (= 1 (count (:plugins reg))))
          (is (= "site-deps-paths" (-> reg :plugins first :slug))))))

    (with-temp-dir
      (fn [dir]
        (write-files!
         dir
         {"bb.edn"   "{:deps {bad/missing {:local/root \"vendor/does-not-exist\"}}}"
          "site.edn" (pr-str {:plugins [{:ns 'bad.missing.ns}]})})
        (let [[cfg _]  (diag/collecting (config/load-config (str dir)))
              [_ ds]   (diag/collecting (plugins/load-plugins cfg))
              messages (mapv :message (diag/errors ds))]
          (is (some #(str/includes? % "failed to resolve `:deps`") messages)
              (pr-str messages)))))))

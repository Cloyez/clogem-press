;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.math
  "Built-in self-hosted math support via prebuilt KaTeX (`:markdown :math`).

  Zero-overhead invariants:
  - Under `:provider :none` (the default), inline `$...$` parsing is disabled,
    `$$...$$` renders back as plain text, KaTeX is never fetched, and zero
    math CSS/JS bytes ship.
  - Under `:provider :katex`, if no rendered page on the site contains math,
    KaTeX is neither fetched nor written to `<out>/clogem/vendor/katex/`.
  - On sites with math, only pages that actually contain `.clogem-math-inline`
    or `.clogem-math-block` (or multi-variant articles where at least one
    variant contains math) emit KaTeX `<link>`, `<script>`, and
    `#clogem-math-data` tags."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.diag :as diag]
            [clogem.tools :as tools]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Configuration predicates & macros

(defn enabled?
  "Is built-in KaTeX math rendering enabled in `cfg`?"
  [cfg]
  (= :katex (get-in cfg [:markdown :math :provider])))

(defn inline-enabled?
  "Are `$...$` inline math delimiters active?"
  [cfg]
  (and (enabled? cfg)
       (not (false? (get-in cfg [:markdown :math :inline] true)))))

(defn latex-delimiters?
  "Are `\\(...\\)` and `\\[...\\]` LaTeX math delimiters active?"
  [cfg]
  (and (enabled? cfg)
       (true? (get-in cfg [:markdown :math :latex-delimiters]))))

(defn code-block?
  "Are ```` ```math ```` fenced code blocks treated as display math?"
  [cfg]
  (and (enabled? cfg)
       (not (false? (get-in cfg [:markdown :math :code-block] true)))))

(def physics-macros
  "Curated physics, Dirac bra-ket, vector calculus, and operator macros merged
  when `:markdown :math :physics-macros` is `true` (user `:macros` win)."
  {"\\dd"        "\\mathrm{d}"
   "\\dv"        "\\frac{\\mathrm{d}#1}{\\mathrm{d}#2}"
   "\\pdv"       "\\frac{\\partial #1}{\\partial #2}"
   "\\grad"      "\\boldsymbol{\\nabla}"
   "\\divg"      "\\boldsymbol{\\nabla}\\cdot"
   "\\curl"      "\\boldsymbol{\\nabla}\\times"
   "\\laplacian" "\\nabla^2"
   "\\bra"       "\\left\\langle #1 \\right|"
   "\\ket"       "\\left| #1 \\right\\rangle"
   "\\braket"    "\\left\\langle #1 \\middle| #2 \\right\\rangle"
   "\\ketbra"    "\\left| #1 \\right\\rangle\\!\\left\\langle #2 \\right|"
   "\\mel"       "\\left\\langle #1 \\middle| #2 \\middle| #3 \\right\\rangle"
   "\\expval"    "\\left\\langle #1 \\right\\rangle"
   "\\vb"        "\\mathbf{#1}"
   "\\vu"        "\\hat{\\mathbf{#1}}"
   "\\abs"       "\\left| #1 \\right|"
   "\\norm"      "\\left\\lVert #1 \\right\\rVert"
   "\\eval"      "\\left. #1 \\right|"
   "\\order"     "\\mathcal{O}\\left(#1\\right)"
   "\\Tr"        "\\operatorname{Tr}"
   "\\tr"        "\\operatorname{tr}"
   "\\erf"       "\\operatorname{erf}"
   "\\Res"       "\\operatorname{Res}"
   "\\Re"        "\\operatorname{Re}"
   "\\Im"        "\\operatorname{Im}"})

(defn- normalize-macro-entry
  [[k v]]
  (let [s (cond
            (and (keyword? k) (nil? (namespace k))) (str/trim (name k))
            (string? k) (str/trim k)
            :else nil)]
    (when (and s (not (str/blank? s)) (string? v))
      [(if (str/starts-with? s "\\") s (str "\\" s)) v])))

(defn effective-macros
  "Merged macro map `{tex-macro-str -> expansion-str}` for KaTeX."
  [cfg]
  (let [phys? (true? (get-in cfg [:markdown :math :physics-macros]))
        user  (into {}
                    (keep normalize-macro-entry)
                    (get-in cfg [:markdown :math :macros]))]
    (into (sorted-map)
          (merge (when phys? physics-macros) user))))

(defn equation-numbering
  "Normalized equation-numbering mode string: `\"none\"`, `\"ams\"`, or `\"all\"`."
  [cfg]
  (let [v (get-in cfg [:markdown :math :equation-numbering])]
    (if (contains? #{:none :ams :all} v)
      (name v)
      "none")))

(defn client-config
  "JSON-serializable payload emitted in `<script id=\"clogem-math-data\">`."
  [cfg]
  (sorted-map :equationNumbering (equation-numbering cfg)
              :macros            (effective-macros cfg)))

;; ---------------------------------------------------------------------------
;; Per-AST & per-page math detection

(def ^:private math-node-types
  #{:formula :block-formula :block-formula-inline})

(defn- raw-html-has-math?
  [s]
  (and (string? s)
       (or (str/includes? s "clogem-math-inline")
           (str/includes? s "clogem-math-block"))))

(defn ast-has-math?
  "Does parsed AST `ast` contain any math formula node (or raw HTML math span)?"
  [ast]
  (boolean
   (when ast
     (some (fn [n]
             (or (contains? math-node-types (:type n))
                 (and (#{:html-block :html-inline} (:type n))
                      (raw-html-has-math?
                       (or (:text n) (apply str (map :text (:content n))))))))
           (tree-seq #(seq (:content %)) :content ast)))))

(defn has-math?
  "Does any AST in `asts` contain math?"
  [asts]
  (boolean (some ast-has-math? asts)))

(defn- chrome-element?
  "Skip large non-content chrome trees (navbar, sidebar, footer) when scanning
  non-article page hiccup."
  [tag]
  (when (keyword? tag)
    (let [n (name tag)]
      (or (str/starts-with? n "header.clogem-navbar")
          (str/starts-with? n "aside#clogem-sidebar")
          (str/starts-with? n "aside.clogem-sidebar")
          (str/starts-with? n "footer.clogem-footer")))))

(defn hiccup-has-math?
  "Does rendered page body hiccup `content` contain `.clogem-math-inline` or
  `.clogem-math-block`?"
  [content]
  (letfn [(walk-node [x]
            (cond
              (vector? x)
              (let [tag (first x)]
                (if (chrome-element? tag)
                  false
                  (let [tag-s (if (keyword? tag) (name tag) "")
                        attrs (when (map? (second x)) (second x))
                        cls   (str tag-s " " (:class attrs))]
                    (or (str/includes? cls "clogem-math-inline")
                        (str/includes? cls "clogem-math-block")
                        (boolean (some walk-node (if attrs (drop 2 x) (rest x))))))))

              (sequential? x)
              (boolean (some walk-node x))

              (= "hiccup.util.RawString" (some-> x class .getName))
              (raw-html-has-math? (str x))

              :else false))]
    (walk-node content)))

;; ---------------------------------------------------------------------------
;; KaTeX bundle loading & session

(def vendor-prefix "vendor/katex/")
(def katex-css     "vendor/katex/katex.min.css")
(def katex-js      "vendor/katex/katex.min.js")
(def math-css      "css/math.css")
(def math-js       "js/math.js")

(defonce ^:private bundle-cache (java.util.concurrent.ConcurrentHashMap.))

(defn- read-vendor-files
  "Read `katex.min.js`, `katex.min.css`, and `fonts/*.woff2` from `dir` into
  `{asset-rel-path -> ^bytes}`."
  [dir]
  (let [js-p  (fs/path dir "katex.min.js")
        css-p (fs/path dir "katex.min.css")
        fdir  (fs/path dir "fonts")
        sig   [(str dir)
               (str (fs/last-modified-time js-p))
               (str (fs/last-modified-time css-p))]]
    (or (.get ^java.util.concurrent.ConcurrentHashMap bundle-cache sig)
        (let [fonts (when (fs/directory? fdir)
                      (for [p (sort (map fs/path (fs/list-dir fdir)))
                            :let [nm (str (fs/file-name p))]
                            :when (and (fs/regular-file? p)
                                       (str/ends-with? (str/lower-case nm) ".woff2"))]
                        [(str vendor-prefix "fonts/" nm) (fs/read-all-bytes p)]))
              m     (into (sorted-map)
                          (concat [[katex-js  (fs/read-all-bytes js-p)]
                                   [katex-css (fs/read-all-bytes css-p)]]
                                  fonts))]
          (.put ^java.util.concurrent.ConcurrentHashMap bundle-cache sig m)
          m))))

(defonce ^:private dev-failures (atom #{}))

(defn- soft?
  [cfg]
  (boolean (or (:clogem/dev-loop? cfg) (:clogem/dev? cfg))))

(defn session
  "Build-time KaTeX session `{:dir :version :files}`, or nil when `:provider`
  is `:none` or `site-has-math?` is false."
  [cfg site-has-math?]
  (when (and (enabled? cfg) site-has-math?)
    (let [pin [(tools/version tools/katex cfg)
               (get-in cfg [:tools :katex])
               (tools/getenv "CLOGEM_KATEX")]]
      (when-not (and (soft? cfg) (contains? @dev-failures pin))
        (try
          (let [dir (tools/ensure-bundle! tools/katex cfg)]
            {:dir     dir
             :version (tools/version tools/katex cfg)
             :files   (read-vendor-files dir)})
          (catch Exception e
            (when (u/cancelled-ex? e) (throw e))
            (if (soft? cfg)
              (do (when-not (contains? @dev-failures pin)
                    (swap! dev-failures conj pin)
                    (diag/warn! nil (str (str/replace (str (ex-message e)) #"^clogem-press: " "")
                                         "\n         Math renders as plain TeX until `bb dev` is restarted.")))
                  nil)
              (throw (if (instance? clojure.lang.ExceptionInfo e)
                       e
                       (ex-info (str "clogem-press: math: could not load KaTeX: "
                                     (or (ex-message e) (.getName (class e))))
                                {:babashka/exit 1 :clogem/tool-error :katex}
                                e))))))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.code-font
  "Configurable monospace code font stack, `@font-face` bundling, external font
  stylesheets, and OpenType ligature rules (`:theme {:code-font ...}` or
  `:highlight {:code-font ...}` in `site.edn`, with `:theme :code-font` taking
  precedence when both are set).

  When unconfigured (`nil`, the default), emits 0 extra CSS/font files and 0
  extra `<link>` tags."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.util :as u])
  (:import [java.io File]
           [java.nio.file Path]))

;; ---------------------------------------------------------------------------
;; Low-level CSS & path safety checks

(def ^:private generic-families
  #{"monospace" "ui-monospace" "sans-serif" "serif" "system-ui" "cursive" "fantasy"})

(def ^:private ext->format
  {".woff2" "woff2"
   ".woff"  "woff"
   ".ttf"   "truetype"
   ".otf"   "opentype"})

(def ^:private explicit-formats
  {"woff2"            "woff2"
   "woff"             "woff"
   "truetype"         "truetype"
   "ttf"              "truetype"
   "opentype"         "opentype"
   "otf"              "opentype"
   "woff2-variations" "woff2-variations"})

(def ^:private weight-re
  #"(?i)^(?:normal|bold|[1-9][0-9]{0,2}|1000)(?:\s+(?:[1-9][0-9]{0,2}|1000))?$")

(def ^:private style-re
  #"(?i)^(?:normal|italic|oblique(?:\s+-?[0-9]+(?:\.[0-9]+)?deg(?:\s+-?[0-9]+(?:\.[0-9]+)?deg)?)?)$")

(defn- has-css-injection?
  "True when `s` contains characters or tokens that could break out of a CSS
  declaration, at-rule, or HTML `<style>`/`<link>` context."
  [s]
  (or (boolean (re-find #"[;{}<>\\\r\n\u0000]" s))
      (str/includes? s "/*")
      (str/includes? s "*/")))

(defn- balanced-delims?
  "True when quotes (`\"` / `'`) and parentheses (`(` / `)`) in `s` are balanced."
  [^String s]
  (loop [i 0 quote-ch nil depth 0]
    (if (>= i (.length s))
      (and (nil? quote-ch) (zero? depth))
      (let [c (.charAt s i)]
        (cond
          quote-ch
          (recur (inc i) (if (= c quote-ch) nil quote-ch) depth)

          (or (= c \") (= c \'))
          (recur (inc i) c depth)

          (= c \()
          (recur (inc i) nil (inc depth))

          (= c \))
          (if (pos? depth)
            (recur (inc i) nil (dec depth))
            false)

          :else
          (recur (inc i) nil depth))))))

(defn- valid-font-stack?
  "True when `s` is a safe, non-blank CSS `font-family` stack."
  [s]
  (and (string? s)
       (let [t (str/trim s)]
         (and (not (str/blank? t))
              (not (has-css-injection? t))
              (not (re-find #"(?i)(?:\burl\s*\(|@)" t))
              (balanced-delims? t)))))

(defn- normalize-font-stack
  "Normalize a validated font-family string `s` into a complete `--codeFont`
  CSS value, automatically quoting a bare font name and appending
  `var(--fontMono)` when no fallback list is present."
  [s]
  (let [t (str/trim s)]
    (cond
      (re-matches #"^(?:\"[^\"]+\"|'[^']+')$" t)
      (str t ", var(--fontMono)")

      (or (str/includes? t ",")
          (str/includes? t "\"")
          (str/includes? t "'")
          (str/includes? t "("))
      t

      (contains? generic-families (u/lower t))
      t

      :else
      (str "\"" t "\", var(--fontMono)"))))

(defn- valid-family-name?
  "True when `s` is a safe single unquoted font-family name for `@font-face`
  and `--codeFont`."
  [s]
  (and (string? s)
       (let [t (str/trim s)]
         (and (not (str/blank? t))
              (not (has-css-injection? t))
              (not (re-find #"[\"']" t))))))

(defn- parse-weight
  "Validate `:weight`, returning a normalized CSS `font-weight` string or nil."
  [w]
  (cond
    (nil? w)
    "400"

    (and (integer? w) (<= 1 w 1000))
    (str w)

    (and (string? w) (re-matches weight-re (str/trim w)))
    (str/replace (str/trim w) #"\s+" " ")

    :else
    nil))

(defn- parse-style
  "Validate `:style`, returning a normalized CSS `font-style` string or nil."
  [st]
  (cond
    (nil? st)
    "normal"

    (and (keyword? st) (nil? (namespace st)))
    (parse-style (name st))

    (and (string? st) (re-matches style-re (str/trim st)))
    (u/lower (str/replace (str/trim st) #"\s+" " "))

    :else
    nil))

(defn- infer-format
  "Infer `@font-face` format string from file path or URL `s`, ignoring query/hash."
  [s]
  (let [clean (u/lower (first (str/split (str s) #"[?#]" 2)))]
    (some (fn [[ext fmt]]
            (when (str/ends-with? clean ext) fmt))
          ext->format)))

(defn- parse-format
  "Validate optional explicit `:format`, returning normalized string, nil (when
  absent), or `::bad`."
  [fmt]
  (cond
    (nil? fmt) nil
    (and (keyword? fmt) (nil? (namespace fmt)))
    (get explicit-formats (u/lower (name fmt)) ::bad)
    (string? fmt)
    (get explicit-formats (u/lower (str/trim fmt)) ::bad)
    :else ::bad))

(defn- normal-abs
  [p]
  (fs/normalize (fs/absolutize p)))

(defn- same-or-under-ci?
  [parent child]
  (let [p (u/lower (str parent))
        c (u/lower (str child))]
    (or (= p c)
        (str/starts-with? c (str p (u/lower File/separator))))))

(defn- overlaps-ci?
  [a b]
  (or (same-or-under-ci? a b)
      (same-or-under-ci? b a)))

(defn- strictly-within-real?
  [^Path site-real ^Path target]
  (and (.startsWith target site-real)
       (not= target site-real)
       (let [rel (.relativize site-real target)]
         (not-any? #(= ".git" (u/lower (str %)))
                   (iterator-seq (.iterator rel))))))

(defn- lexical-font-rel?
  "True when `s` is a safe relative path inside `site-dir` with no traversal."
  [s]
  (and (string? s)
       (not (str/blank? s))
       (not (str/starts-with? s "/"))
       (not (re-find #"[\\:\x00]" s))
       (let [segs (str/split s #"/" -1)]
         (every? #(and (not (str/blank? %))
                       (not (#{"." ".."} %))
                       (not= ".git" (u/lower %)))
                 segs))))

(defn- validate-stylesheet-url
  "Validate a single `:stylesheet` URL (`https://...` or site-root `/...`)."
  [raw]
  (if-not (and (string? raw) (not (str/blank? raw)))
    {:error (str "stylesheet entry " (pr-str raw)
                 " must be a non-blank https:// URL or site-root /... path.")
     :hint  "For example: \"https://cdn.jsdelivr.net/npm/firacode@6.2.0/distr/fira_code.css\"."}
    (let [s (str/trim raw)]
      (cond
        (or (has-css-injection? s) (re-find #"[\s\"']" s))
        {:error (str "stylesheet URL " (pr-str raw)
                     " contains invalid characters (whitespace, quotes, or CSS/HTML delimiters).")
         :hint  "Write a clean https:// URL or site-root /... stylesheet path."}

        (re-matches #"(?i)^https://[^/?#\s\"'<>\\;{}]+(?:[/?#][^\s\"'<>\\;{}]*)?$" s)
        {:ok s}

        (re-find #"(?i)^http://" s)
        {:error (str "stylesheet URL " (pr-str raw)
                     " uses http://, which browsers block as mixed content on HTTPS pages.")
         :hint  "Use an https:// URL, or self-host the font file via :src."}

        (and (str/starts-with? s "/")
             (not (str/starts-with? s "//"))
             (let [path-only (first (str/split s #"[?#]" 2))
                   segs      (remove str/blank? (str/split path-only #"/"))]
               (and (seq segs)
                    (not-any? #{"." ".."} segs))))
        {:ok s}

        :else
        {:error (str "stylesheet URL " (pr-str raw)
                     " must be an external https:// URL or a site-root /... path.")
         :hint  "To bundle a local font file (.woff2, .woff, .ttf, .otf), pass its relative path under :src."}))))

(defn- validate-remote-font-url
  "Validate a remote `https://...` or `http://...` font URL in `:src`."
  [raw explicit-fmt]
  (let [s (str/trim (str raw))]
    (cond
      (or (has-css-injection? s)
          (not (re-matches #"(?i)^https?://[^/?#\s\"'<>()\\;{}]+(?:[/?#][^\s\"'<>()\\;{}]*)?$" s)))
      {:error (str "remote font URL " (pr-str raw)
                   " is not a valid http(s):// font URL.")
       :hint  "Ensure the URL has no spaces, quotes, parentheses, or `;` / `{` / `}` characters."}

      (= ::bad explicit-fmt)
      {:error (str ":format on " (pr-str raw)
                   " is invalid; supported formats are \"woff2\", \"woff\", \"truetype\", and \"opentype\".")}

      :else
      {:ok {:remote? true
            :css-url s
            :format  (or explicit-fmt (infer-format s))}})))

(defn- validate-local-font-path
  "Validate a local relative font file path inside `(config/site-dir cfg)`."
  [cfg idx raw explicit-fmt]
  (cond
    (not (and (string? raw) (not (str/blank? raw))))
    {:error (str "font path " (pr-str raw)
                 " must be a non-blank relative file path inside the site directory.")
     :hint  "For example: \"assets/fonts/FiraCode-Regular.woff2\"."}

    (re-find #"^[A-Za-z][A-Za-z0-9+.-]*:" (str/trim raw))
    {:error (str "font source " (pr-str raw)
                 " uses an unsupported URI scheme (expected a relative file path or http(s):// URL).")
     :hint  "Use a relative path inside the site directory or an https:// font URL."}

    (not (lexical-font-rel? (str/trim raw)))
    {:error (str "font path " (pr-str raw)
                 " must be a safe relative path inside the site directory (no `..` path traversal, leading `/`, `\\`, `:`, or `.git`).")
     :hint  "Place font files inside the site directory, e.g. \"assets/fonts/FiraCode-Regular.woff2\"."}

    (= ::bad explicit-fmt)
    {:error (str ":format on " (pr-str raw)
                 " is invalid; supported formats are \"woff2\", \"woff\", \"truetype\", and \"opentype\".")}

    (nil? (or explicit-fmt (infer-format (str/trim raw))))
    {:error (str "font path " (pr-str raw)
                 " does not have a recognized font extension (.woff2, .woff, .ttf, or .otf).")
     :hint  "Use a .woff2 (recommended), .woff, .ttf, or .otf font file, or specify :format explicitly."}

    (nil? (:clogem/site-dir cfg))
    {:error (str "font path " (pr-str raw)
                 " cannot be resolved without a configured site directory.")}

    :else
    (let [rel      (str/trim raw)
          site-dir (normal-abs (config/site-dir cfg))
          cand     (normal-abs (fs/path site-dir rel))
          git-d    (normal-abs (fs/path site-dir ".git"))
          out-d    (normal-abs (config/out-dir cfg))]
      (cond
        (not (same-or-under-ci? site-dir cand))
        {:error (str "font path " (pr-str raw) " resolves outside the site directory.")
         :hint  "Keep all local font files inside the site directory."}

        (overlaps-ci? cand git-d)
        {:error (str "font path " (pr-str raw) " overlaps `.git/`.")}

        (overlaps-ci? cand out-d)
        {:error (str "font path " (pr-str raw)
                     " overlaps the build output directory `" (config/site-rel cfg out-d) "`.")}

        (not (fs/exists? cand))
        {:error (str "local font file " (pr-str raw) " does not exist.")
         :hint  (str "Place the font file at `" rel "` inside the site directory, or update :code-font :src in site.edn.")}

        :else
        (let [site-real (try (fs/real-path site-dir) (catch Exception _ nil))
              cand-real (try (fs/real-path cand) (catch Exception _ nil))
              out-real  (when (fs/exists? out-d)
                          (try (fs/real-path out-d) (catch Exception _ nil)))]
          (cond
            (or (nil? site-real) (nil? cand-real)
                (not (strictly-within-real? site-real cand-real)))
            {:error (str "font path " (pr-str raw)
                         " resolves outside the site directory or into `.git` via a symbolic link.")
             :hint  "Copy the font file directly into the site directory (e.g. `assets/fonts/`)."}

            (and out-real (overlaps-ci? cand-real out-real))
            {:error (str "font path " (pr-str raw) " resolves into the build output directory.")}

            (not (fs/regular-file? cand-real))
            {:error (str "font path " (pr-str raw) " exists, but is not a regular file.")}

            :else
            (let [safe-name (str/replace (str (fs/file-name cand-real)) #"[^A-Za-z0-9._-]+" "-")
                  asset-rel (str "fonts/code/" idx "-" safe-name)]
              {:ok {:remote?     false
                    :rel         rel
                    :asset-rel   asset-rel
                    :css-url     (str "../" asset-rel)
                    :source-path cand-real
                    :format      (or explicit-fmt (infer-format rel))}})))))))

;; ---------------------------------------------------------------------------
;; Specification parser

(defn- analyze-src-entry
  [cfg where idx family default-weight default-style entry]
  (cond
    (string? entry)
    (let [s   (str/trim entry)
          res (if (re-find #"(?i)^https?://" s)
                (validate-remote-font-url s nil)
                (validate-local-font-path cfg idx entry nil))]
      (if-let [err (:error res)]
        {:errors [[(str where ": " err) (:hint res)]]}
        {:face (merge (:ok res)
                      {:family family
                       :weight default-weight
                       :style  default-style})}))

    (map? entry)
    (let [errs     (volatile! [])
          add-err! (fn [m & [h]] (vswap! errs conj [(str where ": " m) h]))
          has-path (some? (:path entry))
          has-url  (some? (:url entry))
          w        (if (contains? entry :weight) (parse-weight (:weight entry)) default-weight)
          st       (if (contains? entry :style) (parse-style (:style entry)) default-style)
          fmt      (parse-format (:format entry))
          _        (when (nil? w)
                     (add-err! (str ":weight is " (pr-str (:weight entry))
                                    ", but it must be a CSS font-weight such as \"400\", \"700\", or \"300 700\".")))
          _        (when (nil? st)
                     (add-err! (str ":style is " (pr-str (:style entry))
                                    ", but it must be \"normal\", \"italic\", or \"oblique\".")))
          src-res  (cond
                     (and has-path has-url)
                     {:error "specify either :path (local font file) or :url (remote http(s):// URL), not both."}

                     (and (not has-path) (not has-url))
                     {:error "missing font source: specify :path (local font file) or :url (remote http(s):// URL)."
                      :hint  "For example: {:path \"assets/fonts/FiraCode-Regular.woff2\" :weight \"400\"}."}

                     has-url
                     (if (string? (:url entry))
                       (validate-remote-font-url (:url entry) fmt)
                       {:error (str ":url is " (pr-str (:url entry)) ", but it must be an http(s):// URL string.")})

                     :else
                     (if (and (string? (:path entry))
                              (re-find #"(?i)^https?://" (str/trim (:path entry))))
                       {:error (str ":path " (pr-str (:path entry)) " looks like a remote URL; use :url for http(s):// font URLs.")
                        :hint  (str "Write {:url " (pr-str (str/trim (:path entry))) " ...} instead.")}
                       (validate-local-font-path cfg idx (:path entry) fmt)))
          _        (when-let [e (:error src-res)]
                     (add-err! e (:hint src-res)))]
      (if (seq @errs)
        {:errors @errs}
        {:face (merge (:ok src-res)
                      {:family family
                       :weight w
                       :style  st})}))

    :else
    {:errors [[(str where " is " (pr-str entry)
                    ", but each :src entry must be a path/URL string or a {:path|:url ...} map.")
               "For example: \"assets/fonts/FiraCode-VF.woff2\" or {:path \"assets/fonts/FiraCode-Regular.woff2\" :weight \"400\"}."]]}))

(defn- analyze-one
  "Validate a single `:code-font` value at `path-label` (e.g. `\":theme :code-font\"`).
  Returns `{:spec {...-or-nil} :errors [[msg hint] ...]}`."
  [cfg path-label raw]
  (cond
    (nil? raw)
    {:spec nil :errors []}

    (string? raw)
    (if (valid-font-stack? raw)
      {:spec   {:code-font   (normalize-font-stack raw)
                :faces       []
                :stylesheets []
                :ligatures   nil}
       :errors []}
      {:spec   nil
       :errors [[(str path-label " is " (pr-str raw)
                      ", which is not a valid CSS font-family name or stack.")
                 "Provide a non-blank font name such as \"Fira Code\" or a CSS stack without `;`, `{`, `}`, `</`, backslashes, or newlines."]]})

    (map? raw)
    (let [errs       (volatile! [])
          add-err!   (fn [m & [h]] (vswap! errs conj [(str path-label " " m) h]))
          raw-family (:family raw)
          family-ok? (valid-family-name? raw-family)
          family     (when family-ok? (str/trim raw-family))
          _          (cond
                       (nil? raw-family)
                       (add-err! "is missing required `:family` (e.g. :family \"Fira Code\")."
                                 "Every :code-font map requires a non-blank :family name.")

                       (not family-ok?)
                       (add-err! (str ":family is " (pr-str raw-family)
                                      ", which is not a valid unquoted font-family name.")
                                 "Write :family without inner quotes or CSS delimiters, e.g. :family \"Fira Code\"."))
          raw-fb     (:fallback raw)
          fallback   (cond
                       (nil? raw-fb) "var(--fontMono)"
                       (valid-font-stack? raw-fb) (normalize-font-stack raw-fb)
                       :else
                       (do (add-err! (str ":fallback is " (pr-str raw-fb)
                                          ", which is not a valid CSS font-family fallback stack.")
                                     "Omit :fallback to use var(--fontMono), or write a valid stack such as \"monospace\".")
                           "var(--fontMono)"))
          raw-lig    (:ligatures raw)
          ligatures  (cond
                       (nil? raw-lig) nil
                       (boolean? raw-lig) raw-lig
                       :else
                       (do (add-err! (str ":ligatures is " (pr-str raw-lig)
                                          ", but it must be true or false.")
                                     "Set :ligatures to true (contextual ligatures), false (disable ligatures), or omit it.")
                           nil))
          def-weight (parse-weight (:weight raw))
          _          (when (nil? def-weight)
                       (add-err! (str ":weight is " (pr-str (:weight raw))
                                      ", but it must be a CSS font-weight such as \"400\", \"700\", or \"300 700\".")))
          def-style  (parse-style (:style raw))
          _          (when (nil? def-style)
                       (add-err! (str ":style is " (pr-str (:style raw))
                                      ", but it must be \"normal\", \"italic\", or \"oblique\".")))
          raw-ss     (:stylesheet raw)
          ss-list    (cond
                       (nil? raw-ss) []
                       (string? raw-ss) [raw-ss]
                       (vector? raw-ss) raw-ss
                       :else
                       (do (add-err! (str ":stylesheet is " (pr-str raw-ss)
                                          ", but it must be a URL string or a vector of URL strings.")
                                     "For example: :stylesheet \"https://cdn.jsdelivr.net/npm/firacode@6.2.0/distr/fira_code.css\".")
                           []))
          stylesheets (reduce-kv
                       (fn [acc i u]
                         (let [res (validate-stylesheet-url u)]
                           (if-let [e (:error res)]
                             (do (vswap! errs conj [(str path-label " :stylesheet"
                                                         (when (vector? raw-ss) (str "[" i "]"))
                                                         ": " e)
                                                    (:hint res)])
                                 acc)
                             (conj acc (:ok res)))))
                       []
                       (vec ss-list))
          raw-src    (:src raw)
          src-items  (cond
                       (nil? raw-src) []
                       (or (string? raw-src) (map? raw-src)) [raw-src]
                       (vector? raw-src) raw-src
                       :else
                       (do (add-err! (str ":src is " (pr-str raw-src)
                                          ", but it must be a path/URL string, a {:path|:url ...} map, or a vector of them.")
                                     "For example: :src \"assets/fonts/FiraCode-VF.woff2\".")
                           []))
          faces      (reduce-kv
                      (fn [acc idx item]
                        (let [where (str path-label " :src" (when (vector? raw-src) (str "[" idx "]")))
                              res   (analyze-src-entry cfg where idx
                                                       (or family "CodeFont")
                                                       (or def-weight "400")
                                                       (or def-style "normal")
                                                       item)]
                          (if (seq (:errors res))
                            (do (vswap! errs into (:errors res))
                                acc)
                            (conj acc (:face res)))))
                      []
                      (vec src-items))]
      (if (seq @errs)
        {:spec nil :errors @errs}
        {:spec   {:code-font   (str "\"" family "\", " fallback)
                  :faces       faces
                  :stylesheets stylesheets
                  :ligatures   ligatures}
         :errors []}))

    :else
    {:spec   nil
     :errors [[(str path-label " is " (pr-str raw)
                    ", but it must be a font-family string or a {:family ...} map.")
               "For example: :code-font \"Fira Code\" or :code-font {:family \"Fira Code\" :src \"assets/fonts/FiraCode-VF.woff2\" :ligatures true}."]]}))

(defn analyze
  "Analyze `:theme :code-font` and `:highlight :code-font` (with `:theme
  :code-font` taking precedence when both are non-nil) without emitting
  diagnostics. Returns `{:spec <normalized-or-nil> :errors [[msg hint] ...]}`."
  [cfg]
  (let [th-raw (get-in cfg [:theme :code-font])
        hl-raw (get-in cfg [:highlight :code-font])
        th-res (when (some? th-raw) (analyze-one cfg ":theme :code-font" th-raw))
        hl-res (when (some? hl-raw) (analyze-one cfg ":highlight :code-font" hl-raw))
        errors (into (vec (:errors th-res)) (:errors hl-res))
        active (if (some? th-raw) (:spec th-res) (:spec hl-res))]
    {:spec   active
     :errors errors}))

;; ---------------------------------------------------------------------------
;; CSS rendering & public integration API

(defn- render-face
  [{:keys [family css-url format weight style]}]
  (str "@font-face {\n"
       "  font-family: \"" family "\";\n"
       "  src: url(\"" css-url "\")" (when format (str " format(\"" format "\")")) ";\n"
       "  font-weight: " weight ";\n"
       "  font-style: " style ";\n"
       "  font-display: swap;\n"
       "}\n"))

(defn render-css
  "Render `css/code-font.css` text for a normalized `spec`, or nil when `spec`
  is nil."
  [spec]
  (when spec
    (let [{:keys [code-font faces ligatures]} spec]
      (str (apply str (map render-face faces))
           ":root {\n"
           "  --codeFont: " code-font ";\n"
           "}\n"
           (when (some? ligatures)
             (str "html[class] code, html[class] pre, html[class] kbd, html[class] samp, code, pre, kbd, samp {\n"
                  "  font-variant-ligatures: " (if ligatures "contextual" "none") ";\n"
                  "  font-feature-settings: \"calt\" " (if ligatures "1" "0") ";\n"
                  "}\n"))))))

(defn check!
  "Validate `:theme :code-font` and `:highlight :code-font` on `cfg`, emitting
  `diag/error!` for every violation. Wired into `clogem.cli/analyse`."
  [cfg]
  (let [cfg-file (:clogem/config-file cfg)
        res      (analyze cfg)]
    (doseq [[msg hint] (:errors res)]
      (if hint
        (diag/error! cfg-file msg hint)
        (diag/error! cfg-file msg)))
    res))

(defn stylesheets
  "Ordered vector of external / site-root `:stylesheet` URLs configured by the
  active `:code-font` spec, or `[]` when unconfigured."
  [cfg]
  (or (:stylesheets (:spec (analyze cfg))) []))

(defn font-files
  "Vector of `{:asset-rel \"fonts/code/<idx>-<filename>\" :source-path <Path>}`
  for every valid local font file in the active `:code-font` `:src`, or `[]`
  when unconfigured."
  [cfg]
  (->> (get-in (analyze cfg) [:spec :faces])
       (remove :remote?)
       (mapv #(select-keys % [:asset-rel :source-path]))))

(defn css-bytes
  "UTF-8 `^bytes` for `css/code-font.css` when `:code-font` is active and valid,
  or `nil` when unconfigured (so default builds emit 0 extra CSS files)."
  [cfg]
  (when-let [s (render-css (:spec (analyze cfg)))]
    (.getBytes ^String s "UTF-8")))

(defn watch-files
  "Safe local font filesystem `Path`s `bb dev` should watch for live edits, even
  before a missing font file is created."
  [cfg]
  (if-not (:clogem/site-dir cfg)
    []
    (let [raw      (if (some? (get-in cfg [:theme :code-font]))
                     (get-in cfg [:theme :code-font])
                     (get-in cfg [:highlight :code-font]))
          raw-src  (when (map? raw) (:src raw))
          items    (cond
                     (or (string? raw-src) (map? raw-src)) [raw-src]
                     (vector? raw-src) raw-src
                     :else [])
          site-dir (normal-abs (config/site-dir cfg))
          git-d    (normal-abs (fs/path site-dir ".git"))
          out-d    (normal-abs (config/out-dir cfg))]
      (vec
       (distinct
        (keep (fn [item]
                (let [rel (cond
                            (string? item) (str/trim item)
                            (and (map? item) (string? (:path item))) (str/trim (:path item))
                            :else nil)]
                  (when (and rel
                             (not (re-find #"(?i)^https?://" rel))
                             (lexical-font-rel? rel))
                    (let [c (normal-abs (fs/path site-dir rel))]
                      (when (and (same-or-under-ci? site-dir c)
                                 (not= (u/lower (str site-dir)) (u/lower (str c)))
                                 (not (overlaps-ci? c git-d))
                                 (not (overlaps-ci? c out-d)))
                        c)))))
              items))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.config
  "Load, deep-merge and validate `site.edn` (DESIGN.md §5.6).

  Precedence, lowest to highest: built-in defaults < site.edn < CLI overrides.

  The generator is invoked from the *site's* directory with its own bb.edn
  (`bb --config ../generator/bb.edn build`), so site paths resolve against the
  working directory while theme resources resolve off the classpath."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clogem.diag :as diag]
            [clogem.sprite :as sprite]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Generator identity

(defn generator-version
  "This generator's own version. Baked into src/clogem/version.edn at release;
  DESIGN.md D-14 makes it the thing site.edn's :generator :min-version floor is
  asserted against."
  []
  (or (some-> (io/resource "clogem/version.edn") slurp edn/read-string :version)
      "0.0.0-unknown"))

;; ---------------------------------------------------------------------------
;; Defaults

(def default-locales
  "The ten built-in languages of DESIGN.md §6. `:giscus` is mandatory rather than
  decorative: giscus routes `data-lang` into the widget's iframe URL, so an
  unroutable value 404s the widget rather than falling back (§6.8, V12). Neither
  `ms` nor `ta` is in giscus's availableLanguages, so both MUST map to `en`.

  `:og` is the Open Graph locale (D-P3-2). ogp.me specifies `language_TERRITORY`
  and Facebook's locale list has no script-subtag forms, so zh-Hans and zh-Hant
  map to the territories whose script they use, not to `zh_Hans`/`zh_Hant`."
  {:en      {:label "English"       :html-lang "en"      :giscus "en"    :dir :ltr :og "en_US"}
   :zh-Hant {:label "繁體中文"       :html-lang "zh-Hant" :giscus "zh-TW" :dir :ltr :og "zh_TW"}
   :zh-Hans {:label "简体中文"       :html-lang "zh-Hans" :giscus "zh-CN" :dir :ltr :og "zh_CN"}
   :fr      {:label "Français"      :html-lang "fr"      :giscus "fr"    :dir :ltr :og "fr_FR"}
   :de      {:label "Deutsch"       :html-lang "de"      :giscus "de"    :dir :ltr :og "de_DE"}
   :es      {:label "Español"       :html-lang "es"      :giscus "es"    :dir :ltr :og "es_ES"}
   :pt      {:label "Português"     :html-lang "pt"      :giscus "pt"    :dir :ltr :og "pt_PT"}
   :it      {:label "Italiano"      :html-lang "it"      :giscus "it"    :dir :ltr :og "it_IT"}
   :ms      {:label "Bahasa Melayu" :html-lang "ms"      :giscus "en"    :dir :ltr :og "ms_MY"}
   :ta      {:label "தமிழ்"          :html-lang "ta"      :giscus "en"    :dir :ltr :og "ta_IN"}})

(def og-locale-re
  "ogp.me's `og:locale` shape, `language_TERRITORY` (D-P3-2)."
  #"[a-z]{2}_[A-Z]{2}")

(def default-fallback
  "The §5.6 / §6.5 fallback chain after the requested language (D-P3-7)."
  [:site-default :en])

(def giscus-available-languages
  "The `data-lang` values giscus routes, verified on 2026-10-01 from
  lib/i18n.tsx and its live routes (DESIGN.md Appendix A item 11):
  `availableLanguages` plus `gsw`, `zh-Hans` and `zh-Hant`, which the widget
  also serves. `ms` and `ta` are not among them — both 404. A `:giscus` value
  outside this set is a build error, because the failure it causes — a 404'd
  iframe and no comment widget at all — is invisible until someone loads the
  page."
  #{"ar" "be" "bg" "ca" "cs" "da" "de" "en" "eo" "es" "eu" "fa" "fr" "gr" "hbs"
    "he" "hu" "id" "it" "ja" "kh" "ko" "nl" "pl" "pt" "ro" "ru" "th" "tr" "uk"
    "uz" "vi" "zh-CN" "zh-TW" "zh-HK" "gsw" "zh-Hans" "zh-Hant"})

(def giscus-repo-re
  "`:comments :repo`: a GitHub `owner/name`, as giscus's data-repo takes it."
  #"[A-Za-z0-9-]+/[A-Za-z0-9._-]+")

(def highlight-defaults
  "§11.3 item 10: highlighting is on by default. A test runner may switch
  the provider in `defaults` off; this map keeps the shipped values."
  {:provider :chroma :line-numbers true :copy-button true
   :style "github" :dark-style "github-dark"
   :wrap-lines false :default-lang nil :code-font nil
   :sticky-line-numbers false})

(def table-defaults
  "Default Markdown table layout options."
  {:overflow       :scroll
   :sticky-columns 0})

(def table-overflows
  "Allowed `:overflow` modes under `:markdown :tables` / `:theme :tables`."
  #{:scroll :fit})

(def max-sticky-columns
  "Maximum supported `:sticky-columns` count."
  16)

(def markdown-defaults
  "Built-in `:markdown` options — 100% backward-compatible with CommonMark +
  GFM defaults when unconfigured."
  {:autolinks         true
   :github-alerts     true
   :subscript         false
   :superscript       false
   :highlight         false
   :smart-punctuation false
   :breaks            false
   :indent-first-line false
   :tables            table-defaults
   :math              {:provider           :none
                       :inline             true
                       :latex-delimiters   false
                       :code-block         true
                       :equation-numbering :none
                       :macros             {}
                       :physics-macros     false}})

(def defaults
  {:site    {:title "clogem-press site" :url "" :base "/"}
   :generator {}
   :langs   {:default  :en
             :priority [:en :zh-Hant :zh-Hans :fr :de :es :pt :it :ms :ta]
             :locales  default-locales}
   :i18n    {:strings-dir "i18n"
             :prefix-default? false
             :fallback default-fallback
             :missing-key :warn
             :category-labels {}
             :show-fallback-notice true
             ;; §6.4 rule 4, D-11, D-P3-14: what a stored language
             ;; preference does on a bare URL — :banner | :redirect | :ignore
             :preference :banner}
   :content {:dir "content"
             :category true :tag true :archive true
             :category-text "Notes"
             :extend-frontmatter {}
             :permalink-prefix "/pages/"
             :permalink-length 6
             :write-front-matter true
             :permalinks-file "permalinks.edn"
             :assets-dir "assets"}
   :theme   {:default-mode :auto :page-style :card
             :sidebar-open true          ; true → every sidebar group open; false → only the active trail
             :sidebar-depth 2            ; TOC depth: h2–h3 (front matter `sidebarDepth` overrides)
             :per-page 10                ; homepage / category / tag pagination
             :fonts {:tamil :system}     ; :system | :self-hosted (§6.9, D-P3-12)
             :code-font nil              ; optional monospace code font (string or {:family :src :stylesheet :ligatures ...})
             ;; P4-B2b: the page chrome (`check-page-chrome!`)
             :sidebar-collapsed false :right-menu-bar true :page-button true
             :content-bg-style nil :back-to-top true
             ;; P4-E1a (`check-identity!`): scalars only — a map default
             ;; would make 0.2.0's `:footer "x"` a check-shapes! error
             :title-badge true :body-bg-img-opacity 0.5 :body-bg-img-interval 15
             ;; Release 0.3.0 (`check-page-chrome!`): vdoing's prevLinks and
             ;; nextLinks, on by default as in vdoing
             :prev-links true :next-links true}
   :nav     []
   :static-pages []
   :markdown markdown-defaults
   :search   {:provider :none}           ; :none | :pagefind (§6.7, D-P3-8)
   :highlight highlight-defaults          ; :provider :chroma | :none (§11.3 item 10)
   :comments {:provider :none}
   :analytics {:provider :none}
   :seo     {:sitemap true :hreflang true :x-default :primary :feeds true}
   :build   {:out "dist"}
   ;; D-P3-8: the per-platform hashes for the default version live in the
   ;; tool's descriptor (`clogem.tools`), so a site that pins another
   ;; version does not inherit hashes that cannot match it. The build runs
   ;; Pagefind, Chroma and KaTeX; the fswatcher pod is fetchable (`bb
   ;; fetch-tool --tool fswatcher`) and loaded by `bb dev`.
   :tools   {:pagefind  {:version "1.5.2"}
             :chroma    {:version "2.27.0"}
             :fswatcher {:version "0.0.7"}
             :katex     {:version "0.16.21"}}})

;; ---------------------------------------------------------------------------
;; Loading

(defn read-edn-file
  [f]
  (when (fs/exists? f)
    (try
      (edn/read-string (slurp (fs/file f)))
      (catch Exception e
        (throw (ex-info (str "could not parse " f ": " (ex-message e))
                        {:babashka/exit 1} e))))))

(defn- normalize-locale-entry
  "Fill defaults and validate `:label` for a single active locale `[k v]`."
  [k v]
  (let [v (merge {:dir :ltr :label (name k) :html-lang (name k)} v)
        l (:label v)]
    (if (and (string? l) (not (str/blank? l)))
      v
      (let [use (get-in default-locales [k :label] (name k))]
        (diag/warn! nil (str ":langs :locales " k " :label is " (pr-str l)
                             ", which is not a language's name; using "
                             (pr-str use) ".")
                    "Set :label to the language's own name, as in \"English\" or \"简体中文\".")
        (assoc v :label use)))))

(defn- normalize-langs
  "Canonicalize `:locales` keys, honor `:enabled` subset + display/priority
  order when configured (via `langs.edn` or `:langs :enabled`), and make
  `:priority` total.

  A locale key may be written in any case in site.edn; the canonical spelling is
  whatever the site wrote, and that is what `<html lang>` and filename matching
  use (§6.1: compare lowercased, emit the configured spelling)."
  ([langs] (normalize-langs langs nil))
  ([{:keys [default priority locales] :as langs}
    {:keys [has-enabled? raw-enabled explicit-default explicit-priority langs-file]}]
   (let [;; deep-merge lets an explicit nil win, so `{:locales {:ms nil}}`
         ;; REMOVES a default locale in legacy configs
         avail-raw      (into {} (remove (fn [[_ v]] (nil? v))) locales)
         ;; lowercased code → canonical key; user-added keys override defaults if case differs
         avail-by-lower (into (into {}
                                    (map (fn [k] [(u/lower (name k)) k]))
                                    (filter #(contains? avail-raw %) (keys default-locales)))
                              (map (fn [k] [(u/lower (name k)) k]))
                              (remove #(contains? default-locales %) (keys avail-raw)))
         avail-names    (sort (map name (keys avail-raw)))
         fallback-all   (fn []
                          (let [locs  (into {} (map (fn [[k v]] [k (normalize-locale-entry k v)])) avail-raw)
                                known (set (keys locs))
                                prio  (vec (concat (filterv known priority)
                                                   (remove (set priority) (keys locs))))
                                decl  (if (some? explicit-default) explicit-default default)]
                            (assoc (dissoc langs :enabled)
                                   :file              (or langs-file "langs.edn")
                                   :locales           locs
                                   :priority          prio
                                   ;; Repair so downstream code always has a usable default, but keep
                                   ;; what was declared so validate! can report the mismatch rather than
                                   ;; silently substituting a language the site never asked for.
                                   :default-declared  decl
                                   :default           (if (known decl) decl (first prio))
                                   ;; lowercased tag → canonical keyword, the lookup the scanner uses
                                   :by-lower          (into {} (map (fn [k] [(u/lower (name k)) k])) known)
                                   :disabled-by-lower {})))]
     (if-not has-enabled?
       (fallback-all)
       (cond
         (not (vector? raw-enabled))
         (do (diag/error! nil (str ":langs :enabled is " (pr-str raw-enabled)
                                   ", but it must be a non-empty vector of language codes, e.g. [:en :zh-Hant].")
                          (str "Available locales: " (pr-str (mapv keyword avail-names))
                               ". Using all configured locales so the rest of the report is readable, "
                               "but the build will not run."))
             (fallback-all))

         (empty? raw-enabled)
         (do (diag/error! nil ":langs :enabled is [], but at least one language must be enabled, e.g. [:en :zh-Hant]."
                          (str "Available locales: " (pr-str (mapv keyword avail-names))
                               ". Using all configured locales so the rest of the report is readable, "
                               "but the build will not run."))
             (fallback-all))

         :else
         (let [resolved (reduce (fn [acc x]
                                  (if (or (and (keyword? x) (nil? (namespace x)))
                                          (and (string? x) (not (str/blank? x))))
                                    (let [s (if (keyword? x) (name x) (str/trim x))]
                                      (if-let [canon (get avail-by-lower (u/lower s))]
                                        (conj acc canon)
                                        (let [near (u/closest s avail-names)]
                                          (diag/error! nil (str ":langs :enabled names unknown language " (pr-str x)
                                                                ", which is not in :langs :locales.")
                                                       (str (when near (str "Did you mean " (keyword near) "? "))
                                                            "Available locales: "
                                                            (str/join ", " (map #(str ":" %) avail-names))
                                                            ". To add a custom language, define it under :langs :locales first."))
                                          acc)))
                                    (do (diag/error! nil (str ":langs :enabled contains " (pr-str x)
                                                              ", which is not a language code (expected a keyword like :en or string like \"en\").")
                                                     "Write language codes as keywords, e.g. [:en :zh-Hant].")
                                        acc)))
                                []
                                raw-enabled)
               enabled  (vec (distinct resolved))]
           (if (empty? enabled)
             (fallback-all)
             (let [enabled-set       (set enabled)
                   locs              (into {}
                                           (map (fn [k] [k (normalize-locale-entry k (get avail-raw k))]))
                                           enabled)
                   enabled-by-lower  (into {} (map (fn [k] [(u/lower (name k)) k])) enabled)
                   disabled-keys     (remove enabled-set (keys avail-raw))
                   disabled-by-lower (into {} (map (fn [k] [(u/lower (name k)) k])) disabled-keys)
                   prio              (if (and (some? explicit-priority) (sequential? explicit-priority))
                                       (let [hits (vec (distinct
                                                        (keep (fn [x]
                                                                (cond
                                                                  (contains? enabled-set x) x
                                                                  (and (keyword? x) (nil? (namespace x)))
                                                                  (get enabled-by-lower (u/lower (name x)))
                                                                  (and (string? x) (not (str/blank? x)))
                                                                  (get enabled-by-lower (u/lower (str/trim x)))
                                                                  :else nil))
                                                              explicit-priority)))]
                                         (vec (concat hits (remove (set hits) enabled))))
                                       enabled)
                   decl              (if (some? explicit-default)
                                       (cond
                                         (and (keyword? explicit-default) (nil? (namespace explicit-default)))
                                         (or (get enabled-by-lower (u/lower (name explicit-default))) explicit-default)
                                         (and (string? explicit-default) (not (str/blank? explicit-default)))
                                         (or (get enabled-by-lower (u/lower (str/trim explicit-default))) explicit-default)
                                         :else explicit-default)
                                       (first enabled))]
               (assoc langs
                      :file              (or langs-file "langs.edn")
                      :enabled           enabled
                      :locales           locs
                      :priority          prio
                      :default-declared  decl
                      :default           (if (contains? enabled-set decl) decl (first prio))
                      :by-lower          enabled-by-lower
                      :disabled-by-lower disabled-by-lower)))))))))

(def ^:private theme-int-rules
  "Typed `:theme` integers: [key valid? what-it-must-be]. Render reads both
  as numbers, so a string or keyword used to surface as a raw
  ClassCastException — for `:sidebar-depth`, half-way through writing dist/."
  [[:per-page      #(and (integer? %) (pos? %))    "a positive integer"]
   [:sidebar-depth #(and (integer? %) (<= 0 % 5))  "an integer from 0 to 5"]])

(defn- check-theme!
  "Repair-then-report, like :langs :default: a bad value is a config error AND
  is replaced by its default, so `doctor` can keep going under the repaired
  config. An explicit nil (deep-merge lets it win) means \"use the default\"
  and is not an error — it is how a site un-sets an inherited value."
  [cfg]
  (reduce (fn [cfg [k ok? what]]
            (let [v       (get-in cfg [:theme k])
                  default (get-in defaults [:theme k])]
              (cond
                (nil? v) (assoc-in cfg [:theme k] default)
                (ok? v)  cfg
                :else
                (do (diag/error! nil (str ":theme " k " is " (pr-str v) ", but it must be " what ".")
                                 (str "Using " default " so the rest of the report is readable, "
                                      "but the build will not run."))
                    (assoc-in cfg [:theme k] default)))))
          cfg theme-int-rules))

(defn- check-floor!
  "D-14: the compatibility floor, hard-failed. A floor that is not a
  `MAJOR.MINOR.PATCH(-pre)?` string is itself a config error, repaired to
  \"no floor\" — `\"abc\"` and the number `0.1` used to pass silently."
  [{:keys [generator] :as cfg}]
  (let [floor (:min-version generator)]
    (cond
      (nil? floor) cfg

      (not (and (string? floor) (re-matches u/version-re floor)))
      (do (diag/error! nil (str ":generator :min-version is " (pr-str floor)
                                ", which is not a version string like \"0.1.1\".")
                       (if (and (string? floor) (re-matches u/version-re (subs floor (min 1 (count floor))))
                                (#{\v \V} (first floor)))
                         (str "Drop the leading v: write " (pr-str (subs floor 1))
                              " — the floor is a version, not a tag name (D-14).")
                         "Write the floor as a quoted MAJOR.MINOR.PATCH string (D-14)."))
          (update cfg :generator dissoc :min-version))

      :else
      (let [have (generator-version)]
        (when-not (u/version>= have floor)
          (diag/error! nil (str "this generator is " have " but site.edn requires :generator "
                                ":min-version " floor ".")
                       (str "Bump the `ref:` in publish.yml — that is the authoritative pin "
                            "(DESIGN.md D-14); site.edn carries the floor, not the pin.")))
        cfg))))

(defn- base-path*
  "`base-path`, usable before it is defined."
  [cfg]
  (u/clean-url (u/percent-decode (or (get-in cfg [:site :base]) "/"))))

(defn- check-fallback!
  "D-P3-7: `:i18n :fallback` is a vector of configured language keywords or
  `:site-default`. A bad value is a config error repaired to the default.

  Only a chain the SITE wrote is validated. The built-in default names `:en`,
  which a site may have removed from :locales; that is not the site's
  mistake, and the default is kept as it is rather than filtered — 0.1.1's
  chain, under which a config map's `:en` value (`:title {:ta … :en …}`)
  still beats its first value for a language that has none of its own.
  When `:langs :enabled` omits a language, any disabled language in a
  site-authored `:fallback` chain is silently ignored."
  [cfg]
  (let [v         (get-in cfg [:i18n :fallback])
        known     (set (keys (get-in cfg [:langs :locales])))
        disabled  (get-in cfg [:langs :disabled-by-lower])
        disabled? #(and (keyword? %) (nil? (namespace %))
                        (= % (get disabled (u/lower (name %)))))
        ok?       #(or (= :site-default %) (contains? known %) (disabled? %))]
    (cond
      (nil? v)
      (assoc-in cfg [:i18n :fallback] default-fallback)

      (= v default-fallback)
      cfg

      (and (vector? v) (every? ok? v))
      (if (some disabled? v)
        (let [filtered (vec (remove disabled? v))]
          (assoc-in cfg [:i18n :fallback] (if (seq filtered) filtered default-fallback)))
        cfg)

      :else
      (do (diag/error! nil (str ":i18n :fallback is " (pr-str v)
                                ", but it must be a vector of configured language keywords "
                                "or :site-default, e.g. [:site-default :en].")
                       (str "Configured languages: " (pr-str (vec (keys (get-in cfg [:langs :locales]))))
                            ". Using the default so the rest of the report is readable, "
                            "but the build will not run."))
          (assoc-in cfg [:i18n :fallback] default-fallback)))))

(defn- check-site-url!
  "D-P3-1: `:site :url` is the ORIGIN every absolute URL is built on. Blank
  is legal (analyse warns once). Without a scheme every canonical comes out
  relative, so that is an error. A path that repeats `:base` —
  `https://u.github.io/repo` with `:base \"/repo/\"` — doubles the base in
  every URL, so it is a warning naming the fix. A trailing slash is fine."
  [cfg]
  (let [url (some-> (get-in cfg [:site :url]) str str/trim u/blank->nil)]
    (when url
      (let [[_ scheme host path] (re-matches #"(?i)([a-z][a-z0-9+.-]*)://([^/?#\s]+)([^?#]*)?.*" url)
            path (str/replace (str path) #"/+$" "")
            base (str/replace (base-path* cfg) #"/+$" "")]
        (cond
          (not host)
          (diag/error! nil (str ":site :url is " (pr-str url) ", which has no scheme and host.")
                       (str "Write the site's origin with its scheme, e.g. \"https://example.github.io\" "
                            "— without one every canonical, hreflang and feed URL comes out relative."))

          (and (seq base) (seq path) (= (u/lower path) (u/lower base)))
          (diag/warn! nil (str ":site :url " (pr-str url) " repeats the base path " base
                               ", so every absolute URL would carry it twice.")
                      (str "Drop the path: write " (pr-str (str scheme "://" host))
                           " — :site :base already supplies " (base-path* cfg) "."))

          :else nil)))
    cfg))

(defn- check-x-default!
  "`:seo :x-default` says where the hreflang `x-default` points. `:primary`
  — the bare identity URL, the article's own primary language (D-P3-2) — is
  the only value so far; anything else is a config error repaired to it, so
  a future option has a home rather than a silently ignored key."
  [cfg]
  (let [v (get-in cfg [:seo :x-default])]
    (if (or (nil? v) (= :primary v))
      (assoc-in cfg [:seo :x-default] :primary)
      (do (diag/error! nil (str ":seo :x-default is " (pr-str v) ", but the only supported value is :primary.")
                       (str ":primary points x-default at the bare identity URL (DESIGN.md D-P3-2). "
                            "Using it so the rest of the report is readable, but the build will not run."))
          (assoc-in cfg [:seo :x-default] :primary)))))

(defn- check-enum!
  "A keyword option with a closed set of values: anything else is a config
  error repaired to the default, so `doctor` can keep going."
  [cfg path allowed why]
  (let [v (get-in cfg path)
        default (get-in defaults path)]
    (cond
      (nil? v) (assoc-in cfg path default)
      (contains? allowed v) cfg
      :else
      (do (diag/error! nil (str (str/join " " path) " is " (pr-str v) ", but it must be one of "
                                (str/join ", " (map pr-str (sort allowed))) ".")
                       (str why " Using " (pr-str default) " so the rest of the report is readable, "
                            "but the build will not run."))
          (assoc-in cfg path default)))))

(def fatal-tool-ids
  "The tools whose `:version` / `:sha256` pin is validated as an ERROR: the
  ones a build actually runs. Any other pinned tool's bad pin is a warning,
  and the config is repaired to the built-in pin — 0.2.0 accepted any
  `:tools :chroma` (its own DESIGN §5.6 sketched one with a single
  `:sha256` string), so a pin nothing reads must not start failing builds.
  The task that makes a build run a tool adds its id here: Chroma in C
  (§11.3 item 10), KaTeX in Stage 1 (`:markdown :math`). The fswatcher pod
  stays out (Task D): only `bb dev` runs it, and a pod it cannot fetch,
  verify or load only means watching by polling."
  #{:pagefind :chroma :katex})

(defn- unused-tool-hint
  "B2's hint for a bad pin of a tool not in `fatal-tool-ids`: why it is only
  a warning, and what is used instead."
  [id hint]
  (str (when hint (str hint " "))
       (if (= :fswatcher id)
         "Only `bb dev` runs the fswatcher pod, and it falls back to polling when it cannot, so the built-in pin is used."
         (str "It has no effect in " (generator-version) " (nothing runs "
              (name id) " yet), so the built-in pin is used."))))

(defn- check-cross-language!
  "Task G (§11.3 item 17, D-P4-17): `:search :cross-language`, the opt-in
  \"Search all languages\" checkbox. Only `true` turns it on; nil and
  `false` are off, and anything else is ONE warning repaired to false —
  0.2.0 accepted the key as planned and ignored it, so nothing that built
  before may start failing. `true` under `:provider :none` says nothing:
  `--no-search` sets that provider, and a site that always wants the
  checkbox should not have to unset the key to build without search."
  [cfg]
  (let [v (get-in cfg [:search :cross-language])]
    (if (or (nil? v) (boolean? v))
      cfg
      (do (diag/warn! nil (str ":search :cross-language is " (pr-str v)
                               ", but it must be true or false; cross-language search is off.")
                      "Set it to true for a \"Search all languages\" checkbox (DESIGN.md §6.7, config.example.edn).")
          (assoc-in cfg [:search :cross-language] false)))))

(defn- check-search!
  "D-P3-8 / D-P3-12: the search provider, the Pagefind pin, the Tamil
  font option, and Task G's `:search :cross-language`."
  [cfg]
  (let [cfg (-> cfg
                (check-enum! [:search :provider] #{:none :pagefind}
                             "Pagefind is the only search provider (DESIGN.md §6.7).")
                (check-cross-language!)
                (check-enum! [:theme :fonts :tamil] #{:system :self-hosted}
                             ":self-hosted serves a subset Noto Sans Tamil from the site (DESIGN.md §6.9)."))
        tool-pins {:pagefind  ["1.5.2"  "x86_64-unknown-linux-musl" "aeb1…" "the release's .sha256 file"]
                   :chroma    ["2.27.0" "linux-amd64"               "91e1…" "the release's checksums.txt"]
                   :fswatcher ["0.0.7"  "linux-amd64"               "f94c…" "your own sha256 of the zip"]}]
    ;; every pinned tool is validated alike (Phase 4 Task A); only a tool in
    ;; `fatal-tool-ids` turns a bad pin into an error
    (reduce
     (fn [cfg [id [eg-version eg-plat eg-hash source]]]
       (let [{:keys [version sha256]} (get-in cfg [:tools id])
             fatal? (contains? fatal-tool-ids id)
             report! (fn [msg hint]
                       (if fatal?
                         (diag/error! nil msg hint)
                         (diag/warn! nil msg (unused-tool-hint id hint))))
             bad-version? (not (and (string? version) (re-matches u/version-re version)))
             bad-sha256?  (and (some? sha256)
                               (not (and (map? sha256)
                                         (every? (fn [[k v]] (and (string? k) (string? v)
                                                                  (re-matches #"(?i)[0-9a-f]{64}" v)))
                                                 sha256))))]
         (when bad-version?
           (report! (str ":tools " id " :version is " (pr-str version)
                         ", which is not a version string like \"" eg-version "\".")
                    nil))
         (when bad-sha256?
           (report! (str ":tools " id " :sha256 must map each platform to its hex sha256, e.g. "
                         "{\"" eg-plat "\" \"" eg-hash "\"}.")
                    (str "One hash cannot cover several release assets (DESIGN.md §11.2, D-P3-8); "
                         "copy each from " source ".")))
         ;; the pin is one unit: a custom version with its hashes dropped
         ;; has no hash to verify against, and the built-in hashes only
         ;; cover the built-in version — so either half bad resets both,
         ;; keeping every other key (:style, :url, :path …)
         (if (and (or bad-version? bad-sha256?) (not fatal?))
           (update-in cfg [:tools id] #(-> % (assoc :version (get-in defaults [:tools id :version]))
                                           (dissoc :sha256)))
           cfg)))
     cfg tool-pins)))

(defn- check-katex-tool!
  "Validate `:tools :katex {:version :sha256 :path :url}`. Because KaTeX ships
  as a single platform-independent tarball (`katex.tar.gz`), `:sha256` may be
  either a 64-hex string (normalized to `{\"any\" <hex>}`) or a map
  `{\"any\" <hex>}`."
  [cfg]
  (let [kt (get-in cfg [:tools :katex])
        default-ver (get-in defaults [:tools :katex :version])]
    (if-not (map? kt)
      (assoc-in cfg [:tools :katex] {:version default-ver})
      (let [{:keys [version sha256]} kt
            version (if (nil? version) default-ver version)
            bad-ver? (not (and (string? version) (re-matches u/version-re version)))
            hex?     #(and (string? %) (boolean (re-matches #"(?i)[0-9a-f]{64}" %)))
            norm-sha (cond
                       (nil? sha256) nil
                       (hex? sha256) {"any" (u/lower sha256)}
                       (and (map? sha256)
                            (seq sha256)
                            (every? (fn [[k v]] (and (string? k) (hex? v))) sha256))
                       (into {} (map (fn [[k v]] [k (u/lower v)])) sha256)
                       :else ::bad)]
        (when bad-ver?
          (diag/error! nil (str ":tools :katex :version is " (pr-str version)
                                ", which is not a version string like \"" default-ver "\".")
                       nil))
        (when (= ::bad norm-sha)
          (diag/error! nil (str ":tools :katex :sha256 is " (pr-str sha256)
                                ", but it must be a 64-character hex sha256 string (or {\"any\" \"<hex>\"}).")
                       "Compute the sha256 of katex.tar.gz from the official KaTeX release."))
        (cond-> (assoc-in cfg [:tools :katex :version] (if bad-ver? default-ver version))
          (map? norm-sha)   (assoc-in [:tools :katex :sha256] norm-sha)
          (= ::bad norm-sha) (update-in [:tools :katex] dissoc :sha256))))))

(defn- normalize-default-lang
  [v]
  (cond
    (nil? v) nil
    (and (keyword? v) (nil? (namespace v)))
    (let [s (str/trim (name v))]
      (if (and (not (str/blank? s)) (re-matches #"[^\s{}:]+" s)) s ::bad))
    (string? v)
    (let [s (str/trim v)]
      (if (and (not (str/blank? s)) (re-matches #"[^\s{}:]+" s)) s ::bad))
    :else ::bad))

(defn- check-highlight!
  "§11.3 item 10: `:highlight`. Every bad value is a WARNING, repaired to
  the default — highlighting is cosmetic, and 0.2.0 accepted (and ignored)
  any `:highlight` — except that `:provider` must be :chroma or :none to
  mean anything. A style is checked here for shape only (a Chroma style
  name; nothing path-like reaches `--style`); whether the binary has it is
  checked when the build runs it (`clogem.highlight/session`)."
  [cfg]
  (let [hl (get cfg :highlight)
        ;; a BAD value falls back to the shipped default, not to `defaults`
        ;; (which a test runner may have switched off): the warning says
        ;; what a real build does
        repair (fn [cfg k msg]
                 (let [default (get highlight-defaults k)]
                   (diag/warn! nil (str ":highlight " k " is " (pr-str (get-in cfg [:highlight k])) ", " msg
                                        "; using " (pr-str default) ".")
                               "See config.example.edn (DESIGN.md §11.3 item 10).")
                   (assoc-in cfg [:highlight k] default)))]
    (if-not (map? hl)
      (assoc cfg :highlight (:highlight defaults))
      (let [cfg (reduce (fn [cfg [k ok? msg]]
                          (let [v (get-in cfg [:highlight k])]
                            (cond (nil? v) (assoc-in cfg [:highlight k] (get-in defaults [:highlight k]))
                                  (ok? v)  cfg
                                  :else    (repair cfg k msg))))
                        cfg
                        [[:provider     #{:chroma :none}  "but it must be :chroma or :none"]
                         [:line-numbers boolean?          "but it must be true or false"]
                         [:copy-button  boolean?          "but it must be true or false"]
                         [:wrap-lines   boolean?          "but it must be true or false"]
                         [:style        #(and (string? %) (re-matches #"[A-Za-z0-9][A-Za-z0-9_-]*" %))
                          "which is not a Chroma style name such as \"github\""]
                         [:dark-style   #(and (string? %) (re-matches #"[A-Za-z0-9][A-Za-z0-9_-]*" %))
                          "which is not a Chroma style name such as \"github-dark\""]])
            dl  (normalize-default-lang (get-in cfg [:highlight :default-lang]))]
        (if (= ::bad dl)
          (repair cfg :default-lang "but it must be nil or a non-blank fence language such as \"clojure\"")
          (assoc-in cfg [:highlight :default-lang] dl))))))

(def smart-quote-styles
  "Allowed `:quotes` styles under `:markdown :smart-punctuation`."
  #{:english :guillemets :german :none})

(def ^:private tex-macro-re
  "Valid KaTeX macro name: `\\` followed by ASCII letters or a single control symbol."
  #"\\(?:[A-Za-z]+|[^A-Za-z\s])")

(defn- check-markdown-bool!
  [cfg path]
  (let [v       (get-in cfg path)
        default (get-in markdown-defaults (vec (rest path)))]
    (cond
      (nil? v)     (assoc-in cfg path default)
      (boolean? v) cfg
      :else
      (do (diag/error! nil (str (str/join " " path) " is " (pr-str v) ", but it must be true or false.")
                       (str "Using " (pr-str default) " so the rest of the report is readable, "
                            "but the build will not run."))
          (assoc-in cfg path default)))))

(defn- check-smart-punctuation!
  [cfg]
  (let [v (get-in cfg [:markdown :smart-punctuation])]
    (cond
      (or (nil? v) (false? v))
      (assoc-in cfg [:markdown :smart-punctuation] false)

      (true? v)
      (assoc-in cfg [:markdown :smart-punctuation] {:quotes :english :dashes true})

      (map? v)
      (let [q (:quotes v)
            d (:dashes v)
            q* (cond
                 (nil? q) :english
                 (contains? smart-quote-styles q) q
                 :else
                 (do (diag/error! nil (str ":markdown :smart-punctuation :quotes is " (pr-str q)
                                           ", but it must be one of "
                                           (str/join ", " (map pr-str (sort smart-quote-styles))) ".")
                                  "Using :english so the rest of the report is readable, but the build will not run.")
                     :english))
            d* (cond
                 (nil? d) true
                 (boolean? d) d
                 :else
                 (do (diag/error! nil (str ":markdown :smart-punctuation :dashes is " (pr-str d)
                                           ", but it must be true or false.")
                                  "Using true so the rest of the report is readable, but the build will not run.")
                     true))]
        (assoc-in cfg [:markdown :smart-punctuation] {:quotes q* :dashes d*}))

      :else
      (do (diag/error! nil (str ":markdown :smart-punctuation is " (pr-str v)
                                ", but it must be true, false, or a map {:quotes :english|:guillemets|:german|:none, :dashes boolean}.")
                       "Using false so the rest of the report is readable, but the build will not run.")
          (assoc-in cfg [:markdown :smart-punctuation] false)))))

(defn- normalize-macro-key
  [k]
  (let [raw (cond
              (and (keyword? k) (nil? (namespace k))) (str/trim (name k))
              (string? k) (str/trim k)
              :else nil)
        s   (when (and raw (not (str/blank? raw)))
              (if (str/starts-with? raw "\\") raw (str "\\" raw)))]
    (when (and s (re-matches tex-macro-re s)) s)))

(defn- check-math-macros!
  [cfg]
  (let [m (get-in cfg [:markdown :math :macros])]
    (if (nil? m)
      (assoc-in cfg [:markdown :math :macros] {})
      (let [norm (reduce (fn [acc [k v]]
                           (let [nk (normalize-macro-key k)]
                             (if (and nk (string? v))
                               (assoc acc nk v)
                               (do (diag/error! nil (str ":markdown :math :macros entry " (pr-str k) " -> " (pr-str v)
                                                         " is invalid; keys must be TeX macro names (e.g. \"\\\\RR\") "
                                                         "and values must be strings.")
                                                "Write macros as {\"\\\\RR\" \"\\\\mathbb{R}\"}.")
                                   acc))))
                         {}
                         (sort-by (comp str first) m))]
        (assoc-in cfg [:markdown :math :macros] norm)))))

(defn- check-tables!
  "Validate `:markdown :tables` and optional `:theme :tables` alias."
  [cfg]
  (let [valid-sc? #(and (integer? %) (<= 0 % max-sticky-columns))
        cfg       (cond-> cfg
                    (nil? (get-in cfg [:markdown :tables]))
                    (assoc-in [:markdown :tables] table-defaults))
        md-ov     (get-in cfg [:markdown :tables :overflow])
        cfg       (cond
                    (nil? md-ov) (assoc-in cfg [:markdown :tables :overflow] :scroll)
                    (contains? table-overflows md-ov) cfg
                    :else
                    (do (diag/error! nil (str ":markdown :tables :overflow is " (pr-str md-ov)
                                              ", but it must be one of :fit, :scroll.")
                                     "Using :scroll so the rest of the report is readable, but the build will not run.")
                        (assoc-in cfg [:markdown :tables :overflow] :scroll)))
        md-sc     (get-in cfg [:markdown :tables :sticky-columns])
        cfg       (cond
                    (nil? md-sc) (assoc-in cfg [:markdown :tables :sticky-columns] 0)
                    (valid-sc? md-sc) cfg
                    :else
                    (do (diag/error! nil (str ":markdown :tables :sticky-columns is " (pr-str md-sc)
                                              ", but it must be an integer from 0 to " max-sticky-columns ".")
                                     "Using 0 so the rest of the report is readable, but the build will not run.")
                        (assoc-in cfg [:markdown :tables :sticky-columns] 0)))
        th-t      (get-in cfg [:theme :tables])]
    (cond
      (nil? th-t)
      cfg

      (not (map? th-t))
      (do (diag/error! nil (str ":theme :tables is " (pr-str th-t)
                                ", but it must be a map, e.g. {:overflow :scroll, :sticky-columns 0}.")
                       "Using the default so the rest of the report is readable, but the build will not run.")
          (update cfg :theme dissoc :tables))

      :else
      (let [ov      (:overflow th-t)
            sc      (:sticky-columns th-t)
            bad-ov? (and (some? ov) (not (contains? table-overflows ov)))
            bad-sc? (and (some? sc) (not (valid-sc? sc)))]
        (when bad-ov?
          (diag/error! nil (str ":theme :tables :overflow is " (pr-str ov)
                                ", but it must be one of :fit, :scroll.")
                       "Ignoring :theme :tables :overflow so the rest of the report is readable, but the build will not run."))
        (when bad-sc?
          (diag/error! nil (str ":theme :tables :sticky-columns is " (pr-str sc)
                                ", but it must be an integer from 0 to " max-sticky-columns ".")
                       "Ignoring :theme :tables :sticky-columns so the rest of the report is readable, but the build will not run."))
        (assoc-in cfg [:theme :tables]
                  (cond-> th-t
                    bad-ov? (dissoc :overflow)
                    bad-sc? (dissoc :sticky-columns)))))))

(defn- check-sticky-line-numbers!
  "Validate `:highlight :sticky-line-numbers` and optional `:theme :sticky-line-numbers`."
  [cfg]
  (let [hl-v (get-in cfg [:highlight :sticky-line-numbers])
        cfg  (cond
               (nil? hl-v)     (assoc-in cfg [:highlight :sticky-line-numbers] false)
               (boolean? hl-v) cfg
               :else
               (do (diag/error! nil (str ":highlight :sticky-line-numbers is " (pr-str hl-v)
                                         ", but it must be true or false.")
                                "Using false so the rest of the report is readable, but the build will not run.")
                   (assoc-in cfg [:highlight :sticky-line-numbers] false)))
        th-v (get-in cfg [:theme :sticky-line-numbers])]
    (cond
      (nil? th-v)     cfg
      (boolean? th-v) cfg
      :else
      (do (diag/error! nil (str ":theme :sticky-line-numbers is " (pr-str th-v)
                                ", but it must be true or false.")
                       "Ignoring :theme :sticky-line-numbers so the rest of the report is readable, but the build will not run.")
          (update cfg :theme dissoc :sticky-line-numbers)))))

(defn- check-markdown!
  "Validate and normalize `:markdown` options and nested `:tables` / `:math` config."
  [cfg]
  (let [cfg (cond-> cfg
              (nil? (:markdown cfg)) (assoc :markdown markdown-defaults))
        cfg (cond-> cfg
              (nil? (get-in cfg [:markdown :math])) (assoc-in [:markdown :math] (:math markdown-defaults)))]
    (-> (reduce check-markdown-bool! cfg
                [[:markdown :autolinks]
                 [:markdown :github-alerts]
                 [:markdown :subscript]
                 [:markdown :superscript]
                 [:markdown :highlight]
                 [:markdown :breaks]
                 [:markdown :indent-first-line]
                 [:markdown :math :inline]
                 [:markdown :math :latex-delimiters]
                 [:markdown :math :code-block]
                 [:markdown :math :physics-macros]])
        check-smart-punctuation!
        check-tables!
        (check-enum! [:markdown :math :provider] #{:none :katex}
                     "KaTeX (:katex) is the built-in math provider; use :none to turn math off.")
        (check-enum! [:markdown :math :equation-numbering] #{:none :ams :all}
                     "Equation numbering must be :none, :ams, or :all.")
        check-math-macros!)))

(defn- check-plugins-shape!
  "Top-level `:plugins`: permissive vector-or-nil check here so `:plugins [...]`
  is accepted cleanly; `clogem.plugins/check!` validates individual entries."
  [cfg]
  (let [p (:plugins cfg)]
    (if (or (nil? p) (vector? p))
      cfg
      (do (diag/error! nil (str ":plugins is " (pr-str p) ", but it must be a vector of plugin entries.")
                       "Write :plugins as a vector, e.g. [:tabs :mermaid], or omit it.")
          (assoc cfg :plugins [])))))

(def comments-keys
  "The `:comments` keys the generator reads (D-P3-15). `:mapping` is
  accepted too: §5.6 used to sketch `:mapping :permalink`, and real site.edn
  files carry it, but the mapping is not configurable — every thread is
  keyed on the article's permalink."
  #{:provider :repo :repo-id :category :category-id :mapping})

;; ---------------------------------------------------------------------------
;; Known keys (Phase 4 Task A, part of D-P4-16)

(def known-keys
  "Every config key the generator knows, as {path → {key status}}: `path` is
  the vector of keys leading to a map in site.edn (`[]` is the top level),
  and `status` is

    :ok      — read by this generator;
    :planned — documented (DESIGN.md §5.6, §8 Phase 4) but not implemented
               yet: accepted, with a warning that it has no effect.

  A path segment `:*` matches any key — `[:langs :locales :*]` is every
  locale's map. A map whose path has NO entry here holds user data rather
  than options (`:langs :locales` itself, `:i18n :category-labels`,
  `:content :extend-frontmatter`, an htmlModules slot's per-language map,
  a `:sha256` map) and its keys are not checked.

  An unknown key is a WARNING, never an error (`check-keys!`): it names the
  path and suggests the nearest known key. **A change that makes the
  generator read a new key adds it here** — as `:ok`, or flips a `:planned`
  entry to `:ok` — or every site that sets it gets a warning saying it is
  ignored. The vdoing spellings live in `vdoing-keys`."
  {[]                     {:site :ok :generator :ok :langs :ok :i18n :ok :content :ok
                           :theme :ok :nav :ok :static-pages :ok :search :ok :comments :ok
                           :analytics :ok :seo :ok :build :ok :tools :ok
                           ;; Phase 4 Task C (§11.3 item 10)
                           :highlight :ok
                           ;; Stage 1 Markdown & Math + Stage 2 Plugins
                           :markdown :ok :plugins :ok}
   [:site]                {:title :ok :description :ok :url :ok :base :ok :author :ok}
   ;; `:site :author` is checked by `check-author!`: only its {:name :link}
   ;; shape holds options; a per-language map holds user data
   [:generator]           {:repo :ok :min-version :ok}
   [:langs]               {:default :ok :priority :ok :locales :ok :enabled :ok :file :ok}
   [:langs :locales :*]   {:label :ok :html-lang :ok :giscus :ok :dir :ok :og :ok}
   [:i18n]                {:strings-dir :ok :prefix-default? :ok :fallback :ok :missing-key :ok
                           :category-labels :ok :show-fallback-notice :ok :preference :ok}
   [:content]             {:dir :ok :assets-dir :ok :category :ok :tag :ok :archive :ok
                           :category-text :ok :extend-frontmatter :ok :permalink-prefix :ok
                           :permalink-length :ok :write-front-matter :ok :permalinks-file :ok
                           ;; Phase 4 Task E2: `check-article-parity!`
                           :edit-link :ok :history-link :ok
                           ;; Phase 4 Task F (§11.3 item 15): `check-static-dir!`
                           :static-dir :ok}
   [:theme]               {:default-mode :ok :page-style :ok :sidebar-open :ok :sidebar-depth :ok
                           :per-page :ok :fonts :ok :code-font :ok :tables :ok :sticky-line-numbers :ok
                           ;; Multi-theme preset & custom-themes system (`clogem.themes`)
                           :preset :ok :presets :ok :custom-themes :ok
                           ;; Phase 4 Task E1b (check-html-modules!)
                           :html-modules :ok
                           ;; Phase 4 Task E1 (`check-identity!`)
                           :blogger :ok :social :ok :footer :ok :banner-bg :ok
                           :body-bg-img :ok :body-bg-img-opacity :ok :body-bg-img-interval :ok
                           :title-badge :ok :title-badge-icons :ok
                           ;; Phase 4 Tasks B1, E2 (DESIGN.md §5.6 sketches several)
                           :update-bar :ok :right-menu-bar :ok :page-button :ok
                           :content-bg-style :ok :last-updated :ok
                           :sidebar-collapsed :ok :back-to-top :ok :logo :ok
                           :repo :ok :repo-label :ok
                           ;; Release 0.3.0: vdoing's prevLinks / nextLinks
                           :prev-links :ok :next-links :ok}
   [:theme :fonts]        {:tamil :ok}
   [:theme :code-font]    {:family :ok :src :ok :stylesheet :ok :ligatures :ok
                           :weight :ok :style :ok :fallback :ok}
   [:theme :code-font :src :*] {:path :ok :url :ok :weight :ok :style :ok :format :ok}
   [:theme :tables]       {:overflow :ok :sticky-columns :ok}
   ;; Multi-theme custom themes (`check-items!`); `:label` and `:desc` may be
   ;; strings or per-language user maps and are not walked
   [:theme :custom-themes :*] {:id :ok :label :ok :desc :ok :swatch :ok :surface :ok :css :ok}
   ;; Phase 4 Task E1: `:name`, `:slogan`, `:title` and `:copyright-info`
   ;; may be per-language user maps, and are not walked; `:icons` is a
   ;; vector, walked item by item (`check-items!`)
   [:theme :blogger]      {:avatar :ok :name :ok :slogan :ok}
   [:theme :social]       {:icons :ok}
   [:theme :social :icons :*] {:icon :ok :title :ok :link :ok :svg :ok}
   [:theme :footer]       {:create-year :ok :end-year :ok :copyright-info :ok :powered-by :ok}
   ;; Phase 4 Task E2 (§11.3 item 16, D-P4-13): `check-article-parity!`
   [:content :edit-link]    {:repo :ok :branch :ok :dir :ok}
   [:content :history-link] {:repo :ok :branch :ok :dir :ok}
   [:theme :update-bar]   {:show-to-article :ok :more-article :ok}
   ;; Phase 4 Task E1b (D-P4-13): the slots; a slot's per-language map is
   ;; user data, not walked (no `:*` entry)
   [:theme :html-modules] {:head-extra :ok :home-sidebar-b :ok :sidebar-t :ok :sidebar-b :ok
                           :page-t :ok :page-b :ok :page-t-show-mode :ok :page-b-show-mode :ok
                           :window-lb :ok :window-rb :ok}
   [:highlight]           {:provider :ok :line-numbers :ok :copy-button :ok :style :ok :dark-style :ok
                           :wrap-lines :ok :default-lang :ok :code-font :ok :sticky-line-numbers :ok}
   [:highlight :code-font] {:family :ok :src :ok :stylesheet :ok :ligatures :ok
                            :weight :ok :style :ok :fallback :ok}
   [:highlight :code-font :src :*] {:path :ok :url :ok :weight :ok :style :ok :format :ok}
   [:markdown]            {:autolinks :ok :github-alerts :ok :subscript :ok :superscript :ok
                           :highlight :ok :smart-punctuation :ok :breaks :ok :indent-first-line :ok
                           :tables :ok :math :ok}
   [:markdown :tables]    {:overflow :ok :sticky-columns :ok}
   [:markdown :smart-punctuation] {:quotes :ok :dashes :ok}
   [:markdown :math]      {:provider :ok :inline :ok :latex-delimiters :ok :code-block :ok
                           :equation-numbering :ok :macros :ok :physics-macros :ok}
   [:search]              {:provider :ok
                           ;; Phase 4 Task G (§11.3 item 17, D-P4-17)
                           :cross-language :ok}
   [:comments]            (zipmap comments-keys (repeat :ok))
   ;; the provider's own keys, as §5.6 sketches them (D-13), and Task F's
   ;; (§11.3 item 14): `check-analytics!`
   [:analytics]           {:provider :ok :id :ok :domain :ok :src :ok :website-id :ok
                           :init :ok :consent-default :ok :respect-dnt :ok}
   ;; Plausible's `plausible.init` options, kebab-cased; the VALUE of
   ;; `:custom-properties` is the site's own data and is not walked
   [:analytics :init]     {:endpoint :ok :hash-based-routing :ok :outbound-links :ok :file-downloads :ok
                           :form-submissions :ok :auto-capture-pageviews :ok :custom-properties :ok
                           :logging :ok}
   [:analytics :init :file-downloads] {:file-extensions :ok}
   [:seo]                 {:sitemap :ok :hreflang :ok :x-default :ok :feeds :ok :indexnow :ok
                           ;; Phase 4 Task F (§11.3 item 15): `check-verification!`
                           :verification :ok}
   [:seo :verification]   {:google :ok :bing :ok}
   [:seo :indexnow]       {:enabled :ok :key :ok}
   [:build]               {:out :ok}
   [:tools]               {:cache-dir :ok :pagefind :ok :chroma :ok :fswatcher :ok :katex :ok}
   [:tools :pagefind]     {:version :ok :sha256 :ok :path :ok :url :ok}
   [:tools :chroma]       {:version :ok :sha256 :ok :path :ok :url :ok}
   [:tools :fswatcher]    {:version :ok :sha256 :ok :path :ok :url :ok}
   [:tools :katex]        {:version :ok :sha256 :ok :path :ok :url :ok}
   ;; one `:nav` item, at `:nav 0`, `:nav 1 :items 0`, … (`check-items!`);
   ;; `:text` and `:aria-label` (release 0.3.0, vdoing's `ariaLabel`) are
   ;; per-language user maps and are not walked
   [:nav :*]              {:text :ok :link :ok :items :ok :aria-label :ok}
   ;; one `:static-pages` item (`check-items!`); `:label`, `:aria-label` and
   ;; `:tooltip` may be strings or per-language user maps and are not walked
   [:static-pages :*]     {:id :ok :dir :ok :file :ok :prefix :ok :rewrite-paths :ok
                           :label :ok :aria-label :ok :tooltip :ok :position :ok :new-tab :ok}})

(def author-keys
  "The keys of `:site :author`'s named shape, as `i18n/resolve-author` reads
  them: keywords or strings (`:href` / `\"href\"` is vdoing's alias for `:link`)."
  #{:name :link :href "name" "link" "href"})

(def retired-keys
  "Keys a design revision removed, as {path → [message hint]}: their own
  warning, in place of the nearest-key suggestion. Still only warnings."
  {[:generator :ref]
   [(str ":generator :ref was removed in design v2.1 (D-14); the generator version is pinned only by "
         "publish.yml's `ref:`. It is ignored.")
    "Delete it; to require a minimum generator, set :generator :min-version."]
   [:tools :chroma :style]
   [(str ":tools :chroma :style belongs under :highlight :style (DESIGN.md §5.6, corrected in §11.3 "
         "item 10). It is ignored.")
    "Move it to :highlight {:style …}."]
   [:tools :chroma :dark-style]
   [(str ":tools :chroma :dark-style belongs under :highlight :dark-style (DESIGN.md §5.6, corrected in "
         "§11.3 item 10). It is ignored.")
    "Move it to :highlight {:dark-style …}."]})

(def vdoing-keys
  "vdoing's `themeConfig` spellings (camelCase, and a few that live in
  another section here) → [the clogem-press path, its status, an optional
  note, an optional hint]. Status is `known-keys`' :ok or :planned, or

    :dropped  — an option Phase 4 removed (DESIGN.md §8);
    :deferred — one deferred past v1 (DESIGN.md §8's deferred list);
    :implicit — what clogem-press always does, so there is nothing to set:
                its note completes \"clogem-press …\" (what it always
                does), and its hint is the warning's.

  Consulted only for a key that is not known where it was written, so a
  site migrated from vdoing gets the spelling to use. Every key vdoing's
  `themeConfig` declares (vdoing/types/index.ts) is here."
  {"pageStyle"               [[:theme :page-style] :ok]
   "defaultMode"             [[:theme :default-mode] :ok]
   ;; vdoing's sidebarOpen says whether the sidebar PANEL starts open
   ;; (Layout.vue `created()`: `sidebarOpen === false` closes it); clogem's
   ;; :sidebar-open opens every group, which is vdoing's
   ;; `sidebar.collapsable` inverted (D-P4-16)
   "sidebarOpen"             [[:theme :sidebar-collapsed] :ok
                              "with the opposite sense: sidebarOpen false is :sidebar-collapsed true"]
   "sidebarDepth"            [[:theme :sidebar-depth] :ok]
   "categoryText"            [[:content :category-text] :ok]
   "extendFrontmatter"       [[:content :extend-frontmatter] :ok]
   "category"                [[:content :category] :ok]
   "tag"                     [[:content :tag] :ok]
   "archive"                 [[:content :archive] :ok]
   "author"                  [[:site :author] :ok]
   "nav"                     [[:nav] :ok]
   "search"                  [[:search :provider] :ok]
   "htmlModules"             [[:theme :html-modules] :ok]
   ;; P4-E1b: vdoing's slot names (types/index.ts), inside htmlModules
   "homeSidebarB"            [[:theme :html-modules :home-sidebar-b] :ok]
   "sidebarT"                [[:theme :html-modules :sidebar-t] :ok]
   "sidebarB"                [[:theme :html-modules :sidebar-b] :ok]
   "pageT"                   [[:theme :html-modules :page-t] :ok]
   "pageB"                   [[:theme :html-modules :page-b] :ok]
   "pageTshowMode"           [[:theme :html-modules :page-t-show-mode] :ok]
   "pageBshowMode"           [[:theme :html-modules :page-b-show-mode] :ok]
   "windowLB"                [[:theme :html-modules :window-lb] :ok]
   "windowRB"                [[:theme :html-modules :window-rb] :ok]
   "bodyBgImg"               [[:theme :body-bg-img] :ok]
   "bodyBgImgOpacity"        [[:theme :body-bg-img-opacity] :ok]
   "bodyBgImgInterval"       [[:theme :body-bg-img-interval] :ok]
   "bannerBg"                [[:theme :banner-bg] :ok
                              "or the home page's front matter `bannerBg:`, as in vdoing"]
   "titleBadge"              [[:theme :title-badge] :ok]
   "titleBadgeIcons"         [[:theme :title-badge-icons] :ok]
   "blogger"                 [[:theme :blogger] :ok]
   "social"                  [[:theme :social] :ok]
   "footer"                  [[:theme :footer] :ok]
   ;; P4-E1a: inside those maps; the lookup is by name, at any path
   "createYear"              [[:theme :footer :create-year] :ok]
   "copyrightInfo"           [[:theme :footer :copyright-info] :ok]
   "iconClass"               [[:icon] :ok "a :theme :social :icons entry's icon, e.g. :github"]
   "iconfontCssFile"         [nil :implicit "draws social icons from its own sprite"
                              (str "Remove it, and name each link's icon with :icon — a vendored brand "
                                   "such as :github, or a UI icon such as :mail (config.example.edn).")]
   "updateBar"               [[:theme :update-bar] :ok]
   "rightMenuBar"            [[:theme :right-menu-bar] :ok]
   "pageButton"              [[:theme :page-button] :ok]
   "contentBgStyle"          [[:theme :content-bg-style] :ok]
   "lastUpdated"             [[:theme :last-updated] :ok]
   "logo"                    [[:theme :logo] :ok]
   "repoLabel"               [[:theme :repo-label] :ok]
   "repo"                    [[:theme :repo] :ok]
   ;; Release 0.3.0: vdoing's PageNav.vue reads both from themeConfig
   "prevLinks"               [[:theme :prev-links] :ok]
   "nextLinks"               [[:theme :next-links] :ok]
   ;; Release 0.3.0: a nav item's (DropdownLink.vue); by name, at any path
   "ariaLabel"               [[:aria-label] :ok "a :nav item's label for screen readers"]
   "editLinks"               [[:content :edit-link] :ok "a map {:repo :branch :dir}; absent is off"]
   "editLinkText"            [nil :implicit "labels the edit link with the i18n string :page/edit"
                              "Remove it; to change the label, set :page/edit in i18n/<lang>.edn."]
   "docsRepo"                [[:content :edit-link :repo] :ok]
   "docsDir"                 [[:content :edit-link :dir] :ok]
   "docsBranch"              [[:content :edit-link :branch] :ok]
   ;; vdoing nests these in `updateBar` (types/index.ts), which
   ;; `check-keys!` walks as :theme :update-bar (Task E2)
   "showToArticle"           [[:theme :update-bar :show-to-article] :ok]
   "moreArticle"             [[:theme :update-bar :more-article] :ok]
   "algolia"                 [nil :deferred "search is Pagefind's (:search :provider :pagefind)"]
   ;; Release 0.3.0: the site-wide navbar switch (Layout.vue), deferred
   ;; with front matter `navbar: false`
   "navbar"                  [nil :deferred "every page shows the navbar"]
   "searchMaxSuggestions"    [nil :dropped]
   "displayAllHeaders"       [nil :dropped]
   "sidebarHoverTriggerOpen" [nil :dropped]
   ;; Release 0.3.0: a nav item's `target` and `rel`, declared by VuePress's
   ;; default-theme types but read by vdoing nowhere (its NavLink sets both
   ;; itself); clogem-press's nav links open in the same tab
   "target"                  [nil :dropped]
   "rel"                     [nil :dropped]
   "sidebar"                 [nil :implicit
                              "always generates the structured sidebar from the numbered directory tree (vdoing's 'structuring' mode)"
                              (str "Remove it. Custom sidebar arrays and sidebar: 'auto' are not supported "
                                   "(DESIGN.md §8). vdoing's `collapsable: false` corresponds to :theme :sidebar-open true.")]
   ;; vdoing reads it from themeConfig (vdoing/index.js); clogem-press has
   ;; no key for it (P4-B2b)
   "smoothScroll"            [nil :implicit
                              "always scrolls smoothly unless the reader asks for reduced motion"
                              "Remove it. In-page jumps are smooth unless the reader's system asks for reduced motion."]
   ;; Release 0.3.0: the default theme's search box, language menu and
   ;; header-link keys, which clogem-press's i18n strings and :langs cover
   "searchPlaceholder"       [nil :implicit
                              "takes the search box's placeholder from the i18n string :search/placeholder"
                              "Remove it; to change the placeholder, set :search/placeholder in i18n/<lang>.edn."]
   "locales"                 [nil :implicit
                              "sets each language under :langs :locales, and its words in i18n/<lang>.edn"
                              (str "Remove it; give each language its :label under :langs :locales, and its "
                                   "words in i18n/<lang>.edn (config.example.edn).")]
   "label"                   [nil :implicit
                              "names each language with :langs :locales <lang> :label"
                              "Remove it; set :label under :langs :locales <lang>."]
   "selectText"              [nil :implicit
                              "labels the language menu with the i18n string :nav/language"
                              "Remove it; to change the label, set :nav/language in i18n/<lang>.edn."]
   "activeHeaderLinks"       [nil :implicit
                              "always marks the heading being read in the table of contents"
                              "Remove it. The table of contents marks the heading being read (js/toc.js)."]})

(defn a-or-an
  "`word` with its indefinite article: \"an analytics\", \"a locale\"."
  [word]
  (str (if (re-find #"(?i)^[aeiou]" (str word)) "an " "a ") word))

(defn- path-str
  [path]
  (str/join " " (map #(if (keyword? %) (str %) (pr-str %)) path)))

(defn- entry-for
  "The `known-keys` entry for `path`, honouring `:*` segments, or nil."
  [path]
  (or (get known-keys path)
      (some (fn [[p m]]
              (when (and (= (count p) (count path))
                         (every? true? (map #(or (= :* %1) (= %1 %2)) p path)))
                m))
            known-keys)))

(defn- section-label
  [path]
  (cond
    (empty? path)                 "top-level"
    (= :nav (first path))         "nav item"
    (= :static-pages (first path)) "static-pages item"
    (= [:theme :social :icons] (vec (take 3 path))) "social link"
    (= [:theme :custom-themes] (vec (take 2 path))) "custom theme"
    (or (= [:theme :code-font :src] (vec (take 3 path)))
        (= [:highlight :code-font :src] (vec (take 3 path)))) "code-font :src entry"
    (= [:langs :locales] (vec (take 2 path))) "locale"
    :else (str/join " " (map #(if (keyword? %) (name %) (str %)) path))))

(defn- key-name [k] (if (keyword? k) (name k) (str k)))

(defn- warn-unknown!
  [path k known]
  (let [kn  (key-name k)
        p   (path-str (conj path k))
        [target status note hint] (get vdoing-keys kn)
        retired (get retired-keys (conj path k))
        nearest (when-not (or status retired)
                  (some->> (keys known)
                           (map (fn [c] [(u/damerau-levenshtein (u/lower kn) (u/lower (key-name c))) (str c) c]))
                           (filter #(<= (first %) 2))
                           sort first last))]
    (cond
      retired
      (diag/warn! nil (first retired) (second retired))

      (#{:ok :planned} status)
      (diag/warn! nil (str p " is vdoing's spelling; clogem-press reads " (path-str target)
                           (when note (str " (" note ")"))
                           (when (= :planned status)
                             (str " — planned, not implemented in " (generator-version)))
                           ". It is ignored.")
                  (str "Write " (path-str target) " instead (DESIGN.md §5.6)."))

      (= :dropped status)
      (diag/warn! nil (str p " is a vdoing option clogem-press does not have "
                           "(dropped in Phase 4, DESIGN.md §8)" (when note (str "; " note))
                           "; it is ignored."))

      (= :deferred status)
      (diag/warn! nil (str p " is a vdoing option clogem-press defers past v1 (DESIGN.md §8)"
                           (when note (str "; " note)) "."))

      (= :implicit status)
      (diag/warn! nil (str p " is not needed: clogem-press " note "; it is ignored.") hint)

      :else
      (diag/warn! nil (str p " is not " (a-or-an (section-label path)) " option and is ignored.")
                  (str (when nearest (str "Did you mean " nearest "? "))
                       "The options are "
                       (str/join ", " (map str (sort-by str (keep (fn [[k st]] (when (= :ok st) k)) known))))
                       " (config.example.edn).")))))

(defn- check-author!
  "`:site :author` holds options only in its named shape — {:name … :link …}
  (or `:href`), keyword or string keys, as `i18n/resolve-author` reads it. A
  per-language map ({:en \"Jane\" :zh-Hans \"简\"}) is user data, and a string
  is never checked."
  [m path]
  (when (and (map? m) (or (contains? m :name) (contains? m "name")))
    (doseq [k (sort-by str (keys m))
            :when (not (contains? author-keys k))]
      (warn-unknown! path k {:name :ok :link :ok :href :ok}))))

(defn- check-items!
  "Walk a vector of option maps against the `known-keys` entry `entry` at
  `path 0`, `path 1`, …, recursing into the key `recurse` when there is
  one — `:nav` items (`[:nav :*]`, at `:nav 1 :items 0` too) and P4-E1a's
  social links (`[:theme :social :icons :*]`). Never into a per-language
  map such as `:text` or `:title`."
  [items path entry recurse]
  (when (sequential? items)
    (doseq [[i item] (map-indexed vector items)
            :let [p (conj path i)]
            :when (map? item)]
      (let [known (get known-keys entry)]
        (doseq [k (sort-by str (keys item))
                :when (not (contains? known k))]
          (warn-unknown! p k known)))
      (when recurse
        (check-items! (get item recurse) (conj p recurse) entry recurse)))))

(defn check-keys!
  "Warn about every key of `m` (a site.edn as read, before defaults are
  merged in) that `known-keys` does not know, or knows as :planned. Never an
  error: a key 0.2.0 ignored silently must not start failing a build.
  Returns nil."
  ([m] (check-keys! m []))
  ([m path]
   (cond
     (= [:plugins] path)      nil
     (= [:nav] path)          (check-items! m path [:nav :*] :items)
     (= [:static-pages] path) (check-items! m path [:static-pages :*] nil)
     (= [:theme :social :icons] path) (check-items! m path [:theme :social :icons :*] nil)
     (= [:theme :custom-themes] path) (check-items! m path [:theme :custom-themes :*] nil)
     (or (= [:theme :code-font :src] path)
         (= [:highlight :code-font :src] path))
     (cond
       (map? m)        (check-items! [m] path (conj path :*) nil)
       (sequential? m) (check-items! m path (conj path :*) nil)
       :else           nil)
     (= [:site :author] path) (check-author! m path)
     (map? m)
     (if-let [known (entry-for path)]
       (doseq [k (sort-by str (keys m))
               :let [v (get m k)]]
         (case (get known k)
           :ok      (check-keys! v (conj path k))
           :planned (diag/warn! nil (str (path-str (conj path k)) " is planned, not implemented in "
                                         (generator-version) "; it has no effect.")
                                "DESIGN.md §8 Phase 4 lists what is coming.")
           (warn-unknown! path k known)))
       ;; a map of user-named entries whose VALUES are options (locales)
       (when (entry-for (conj path :*))
         (doseq [k (sort-by str (keys m))]
           (check-keys! (get m k) (conj path k))))))
   nil))

(defn- check-comments-keys!
  "A `:mapping` other than :permalink is a warning: it asks for a thread
  mapping the generator does not do. `:mapping :permalink` is accepted
  quietly: it describes exactly what happens. (An unknown `:comments` key
  is `check-keys!`'s.)"
  [cfg]
  (let [c (:comments cfg)]
    (when (and (map? c) (contains? c :mapping) (not= :permalink (:mapping c)))
      (diag/warn! nil (str ":comments :mapping is " (pr-str (:mapping c))
                           ", but threads are always mapped by the article's permalink; it is ignored.")
                  (str "Every variant of an article opens one thread, keyed on /pages/xxxxxx/ "
                       "(DESIGN.md D-P3-15). Remove :mapping, or write :permalink."))))
  cfg)

(def theme-modes
  "`:theme :default-mode` values: the four colour modes of §1.2, each a
  `.theme-mode-*` block in theme.css, on `<html>` since Phase 4 B1 (:light
  is also the :root palette)."
  #{:auto :light :dark :read})

(def page-styles
  "`:theme :page-style` values (vdoing's `pageStyle`). Phase 4 B2 styles
  them; B1 stamps the class `theme-style-*` on `<html>`."
  #{:card :line})

(defn- check-page-style!
  "`:theme :page-style` outside `page-styles` is a WARNING, repaired to
  :card: 0.2.0 accepted any value and stamped it as a class, so a site that
  set one must not start failing."
  [cfg]
  (let [v (get-in cfg [:theme :page-style])]
    (cond
      (nil? v) (assoc-in cfg [:theme :page-style] (get-in defaults [:theme :page-style]))
      (contains? page-styles v) cfg
      :else
      (do (diag/warn! nil (str ":theme :page-style is " (pr-str v) ", but it must be one of "
                               (str/join ", " (map pr-str (sort page-styles))) "; using :card.")
                      "It names vdoing's page style: :card (content on cards) or :line (DESIGN.md §1.2).")
          (assoc-in cfg [:theme :page-style] :card)))))

(def page-chrome-keys
  "P4-B2b: the page chrome's `:theme` keys, as [key valid? what-it-must-be
  vdoing's-key]; their defaults are in `defaults`. Release 0.3.0 adds
  vdoing's prevLinks and nextLinks (`render/neighbour` reads them)."
  [[:sidebar-collapsed boolean? "true or false" "sidebarOpen, inverted"]
   [:right-menu-bar    boolean? "true or false" "rightMenuBar"]
   [:page-button       boolean? "true or false" "pageButton"]
   [:content-bg-style  #(and (integer? %) (<= 1 % 6)) "nil or an integer from 1 to 6" "contentBgStyle"]
   [:back-to-top       boolean? "true or false" nil]
   ;; Release 0.3.0: the previous and next links, site-wide
   [:prev-links        boolean? "true or false" "prevLinks"]
   [:next-links        boolean? "true or false" "nextLinks"]])

(defn- check-page-chrome!
  "`page-chrome-keys`: nil is the default, silently; anything else that is
  not valid is a WARNING, repaired to the default — a site that set one of
  these while they were planned must not start failing."
  [cfg]
  (reduce (fn [cfg [k ok? what vdoing]]
            (let [v       (get-in cfg [:theme k])
                  default (get-in defaults [:theme k])]
              (cond
                (nil? v) (assoc-in cfg [:theme k] default)
                (ok? v)  cfg
                :else
                (do (diag/warn! nil (str ":theme " k " is " (pr-str v) ", but it must be " what
                                         "; using " (pr-str default) ".")
                                (str "See config.example.edn" (when vdoing (str " (vdoing's " vdoing ")")) "."))
                    (assoc-in cfg [:theme k] default)))))
          cfg page-chrome-keys))

;; ---------------------------------------------------------------------------
;; Phase 4 Task E1: the blog identity (DESIGN.md §11.3 item 13, D-P4-13)

(defn image-value
  "An image the owner configures — `:blogger :avatar`, `:body-bg-img`, a
  string `:title-badge-icons` entry, a social link's `:svg`, a `heroImage`
  — as the build emits it, or nil: an `https:` URL or a `data:image/…`
  URI as written, or a site path, given a leading `/` when it has none
  (D-P4-6's `\"assets/x.svg\"`). The renderer prefixes a site path with
  the base. `http:` (mixed content), `//host/…`, `javascript:` and every
  other scheme are nil, as is a path holding whitespace, `#`, quotes,
  brackets or `;` (CSS such as `#ccc` is no file name; write `%20`), and
  a bare word with neither `/` nor `.` (`dark-blue`, P4-E1a.1 item 8b).
  Whether the file exists is not checked."
  [v]
  (when (string? v)
    (let [s (str/trim v)]
      (cond
        (str/blank? s)                                       nil
        (re-matches #"(?i)https://[^/?#\s]+(?:[/?#]\S*)?" s) s
        (re-find #"(?i)^data:image/" s)                      s
        (str/starts-with? s "//")                            nil
        (re-find #"^[A-Za-z][A-Za-z0-9+.-]*:" s)             nil
        ;; a path, not CSS or markup: `#ccc` or `url(x)` is no file name
        (not (re-matches #"[^\s()<>\"';\\#]+" s))          nil
        ;; a bare word is no path either: `dark-blue`, `transparent`, `star`
        (not (re-find #"[/.]" s))                            nil
        (str/starts-with? s "/")                             s
        :else                                                (str "/" s)))))

(defn site-path?
  "Is `v` (an `image-value` or a social `:link`) a site path, which the
  renderer base-prefixes, rather than a URL?"
  [v]
  (and (string? v) (str/starts-with? v "/") (not (str/starts-with? v "//"))))

(defn- scheme?
  "Does `s` start with a URL scheme, such as `javascript:` or `mailto:`?
  Such a value is not a bare word (P4-E1a.2 item 2)."
  [s]
  (boolean (re-find #"^\s*[A-Za-z][A-Za-z0-9+.-]*:" s)))

(defn- image-why
  "Why `v` is not an `image-value`, completing \"… is <v>, …\"."
  [v]
  (cond
    (and (string? v) (re-find #"(?i)^\s*http:" v))
    "an http: URL — on an https page that is mixed content, which the browser blocks"
    (and (string? v) (not (re-find #"[/.]" v)) (not (str/blank? v)) (not (scheme? v)))
    "a bare word, not a file — a site path has a / or a ., such as /assets/me.png"
    :else
    "which is not an https: URL, a data:image/… URI or a site path such as /assets/me.png"))

(defn link-value
  "A social link's `:link` as the build emits it, or nil: an http(s) URL or
  a `mailto:` address as written, or a site path, given a leading `/`."
  [v]
  (when (string? v)
    (let [s (str/trim v)]
      (cond
        (str/blank? s)                                        nil
        (re-matches #"(?i)https?://[^/?#\s]+(?:[/?#]\S*)?" s) s
        (re-matches #"(?i)mailto:\S+" s)                      s
        (str/starts-with? s "//")                             nil
        (re-find #"^[A-Za-z][A-Za-z0-9+.-]*:" s)              nil
        (str/starts-with? s "/")                              s
        :else                                                 (str "/" s)))))

(defn- per-lang-str?
  "A config string: a non-blank string, or a per-language map of strings (§5.6)."
  [v]
  (or (and (string? v) (not (str/blank? v)))
      (and (map? v) (seq v) (every? string? (vals v)))))

(defn banner-bg
  "A banner background — `:theme :banner-bg`, or the home's front matter
  `bannerBg:` — as [kind value], or nil when it is none of these:
  [:auto] (`\"auto\"`, `:auto`), [:none], [:image src] for an
  `image-value`, [:custom css] for a string starting `background:`,
  the owner's CSS (trusted, D-P4-13)."
  [v]
  (let [s (cond (keyword? v) (name v) (string? v) (str/trim v))]
    (cond
      (nil? s)                                  nil
      (= "auto" (u/lower s))                    [:auto]
      (= "none" (u/lower s))                    [:none]
      (re-find #"(?i)^background\s*:" s)        [:custom s]
      (and (string? v) (image-value v))         [:image (image-value v)]
      :else                                     nil)))

(def default-badge-icons
  "The title badge's built-in icons (P4-E1a): UI icons already in the sprite."
  [:book-open :pencil :hash])

(defn- check-identity!
  "P4-E1a: `:theme :blogger`, `:social`, `:footer`, `:banner-bg`,
  `:body-bg-img*` and `:title-badge*`. Every problem is a WARNING, and the
  check repairs `cfg` — drops what is bad, or sets the default — so the
  renderers and `clogem.sprite/brands-in-use` read valid values only: 0.2.0
  accepted (and ignored) any of these, so none may start failing a build."
  [cfg]
  (let [hint "See config.example.edn (DESIGN.md §11.3 item 13)."
        warn! (fn [msg] (diag/warn! nil msg hint) nil)
        th    (:theme cfg)
        ;; an explicit nil inside an identity map is absent, as a top-level
        ;; nil is (P4-E1a.1 item 8a)
        no-nils (fn [m] (if (map? m) (into {} (remove (comp nil? val)) m) m))
        image (fn [path v]
                (or (image-value v)
                    (do (warn! (str (path-str path) " is " (pr-str v) ", " (image-why v) "; it is ignored."))
                        nil)))
        ;; :blogger — a map with a :name or an :avatar
        blogger (let [b (no-nils (:blogger th))]
                  (cond
                    (nil? b) nil
                    (not (map? b))
                    (warn! (str ":theme :blogger is " (pr-str b) ", but it must be a map such as "
                                "{:name \"Jane\" :avatar \"/assets/me.png\"}; there is no blogger card."))
                    :else
                    (let [av  (when (contains? b :avatar) (image [:theme :blogger :avatar] (:avatar b)))
                          nm  (when (contains? b :name)
                                (if (per-lang-str? (:name b))
                                  (:name b)
                                  (warn! (str ":theme :blogger :name is " (pr-str (:name b))
                                              ", but it must be a string or a per-language map of strings; it is ignored."))))
                          sl  (when (contains? b :slogan)
                                (if (per-lang-str? (:slogan b))
                                  (:slogan b)
                                  (warn! (str ":theme :blogger :slogan is " (pr-str (:slogan b))
                                              ", but it must be a string or a per-language map of strings; it is ignored."))))]
                      (cond
                        (or nm av)
                        (cond-> {} nm (assoc :name nm) av (assoc :avatar av) sl (assoc :slogan sl))
                        ;; a bad :name or :avatar has said so already: one warning
                        (some #(contains? b %) [:name :avatar]) nil
                        :else
                        (warn! (str ":theme :blogger has neither a :name nor an :avatar; there is no blogger card."))))))
        ;; :social {:icons [{:icon :title :link :svg} …]}
        social (let [so (:social th)]
                 (cond
                   (nil? so) nil
                   (not (and (map? so) (sequential? (:icons so))))
                   (warn! (str ":theme :social is " (pr-str so) ", but it must be a map such as "
                               "{:icons [{:icon :github :title \"GitHub\" :link \"https://github.com/me\"}]}; "
                               "there are no social links."))
                   :else
                   (let [icons (vec (keep-indexed
                                     (fn [i e]
                                       (let [p [:theme :social :icons i]]
                                         (if-not (map? e)
                                           (warn! (str (path-str p) " is " (pr-str e) ", but it must be a map "
                                                       "with :icon, :title and :link; it is ignored."))
                                           (let [e    (no-nils e)
                                                 link (link-value (:link e))]
                                             (if-not link
                                               (warn! (str (path-str (conj p :link)) " is " (pr-str (:link e))
                                                           ", which is not an http(s) URL, a mailto: address or "
                                                           "a site path; the link is ignored."))
                                               (let [svg  (when (contains? e :svg) (image (conj p :svg) (:svg e)))
                                                     ic   (sprite/social-icon (:icon e))
                                                     ic   (cond
                                                            (or ic svg) ic
                                                            :else
                                                            (do (warn! (str (path-str p)
                                                                            (if (contains? e :icon)
                                                                              (str " :icon is " (pr-str (:icon e)) ", which names no icon")
                                                                              " has no :icon")
                                                                            "; using :link. The icons are "
                                                                            "the brands " (str/join " " (map name (sprite/brand-names)))
                                                                            " and the UI icons " (str/join " " (map name (sprite/ui-names))) "."))
                                                                :link))
                                                     ;; a blank language in a per-language title
                                                     ;; would name the link "" there: dropped, so
                                                     ;; the fallback chain names it (P4-E1a.1 item 3)
                                                     ;; a nil in it is absent, silently, and a title
                                                     ;; blank in every language warns once, below
                                                     ;; (P4-E1a.2 item 4)
                                                     t0    (let [t (:title e)]
                                                             (if (map? t) (into {} (remove (comp nil? val)) t) t))
                                                     all-blank? (and (map? t0) (seq t0)
                                                                     (every? #(and (string? %) (str/blank? %)) (vals t0)))
                                                     tv    (let [t t0]
                                                             (cond
                                                               all-blank? {}
                                                               (and (map? t) (every? string? (vals t)))
                                                               (into {} (remove (fn [[l x]]
                                                                                  (when (str/blank? x)
                                                                                    (warn! (str (path-str (conj p :title l)) " is "
                                                                                                (pr-str x) ", but a link's name must not be "
                                                                                                "blank; it is ignored, so that language "
                                                                                                "falls back."))
                                                                                    true)))
                                                                     t)
                                                               :else t))
                                                     title (if (per-lang-str? tv)
                                                             tv
                                                             (let [t (if (re-find #"(?i)^mailto:" link)
                                                                       (str/replace link #"(?i)^mailto:([^?]*).*$" "$1")
                                                                       (or (second (re-find #"(?i)^https?://([^/?#:]+)" link)) link))]
                                                               (warn! (str (path-str p)
                                                                           (cond
                                                                             all-blank?
                                                                             (str " :title is " (pr-str (:title e)) ", which is blank in every language")
                                                                             (and (contains? e :title) (not (and (map? tv) (empty? tv) (seq (:title e)))))
                                                                             (str " :title is " (pr-str (:title e)) ", but it must be a string or a per-language map of strings")
                                                                             :else
                                                                             " has no :title")
                                                                           "; the link is named " (pr-str t) "."))
                                                               t))]
                                                 (cond-> {:link link :title title}
                                                   ic  (assoc :icon ic)
                                                   svg (assoc :svg svg))))))))
                                     (:icons so)))]
                     (when (seq icons) {:icons icons}))))
        ;; :footer {:create-year :end-year :copyright-info :powered-by}
        footer (let [f (no-nils (:footer th))]
                 (cond
                   (nil? f) nil
                   (not (map? f))
                   (warn! (str ":theme :footer is " (pr-str f) ", but it must be a map such as "
                               "{:create-year 2019 :copyright-info \"Jane Doe\"}; it is ignored."))
                   :else
                   (reduce (fn [acc [k ok? what]]
                             (let [v (get f k)]
                               (cond
                                 (not (contains? f k)) acc
                                 (ok? v) (assoc acc k v)
                                 :else (do (warn! (str ":theme :footer " k " is " (pr-str v) ", but it must be "
                                                       what "; it is ignored."))
                                           acc))))
                           {}
                           [[:create-year #(and (integer? %) (<= 1000 % 9999)) "a year from 1000 to 9999"]
                            [:end-year #(and (integer? %) (<= 1000 % 9999)) "a year from 1000 to 9999"]
                            [:copyright-info #(or (string? %) (and (map? %) (every? string? (vals %))))
                             "a string or a per-language map of strings"]
                            [:powered-by boolean? "true or false"]])))
        ;; :banner-bg — nil is auto
        banner (let [v (:banner-bg th)]
                 (cond
                   (nil? v) nil
                   (banner-bg v) v
                   :else (warn! (str ":theme :banner-bg is " (pr-str v) ", but it must be \"auto\", \"none\", "
                                     "an image (an https: URL, a data:image/… URI or a site path) or CSS "
                                     "starting `background:`; using \"auto\"."))))
        ;; :body-bg-img — one image or a non-empty vector of them
        body-imgs (let [v (:body-bg-img th)]
                    (cond
                      (nil? v) nil
                      (string? v) (some-> (image [:theme :body-bg-img] v) vector)
                      (and (sequential? v) (seq v))
                      (not-empty (vec (keep-indexed (fn [i x] (image [:theme :body-bg-img i] x)) v)))
                      :else (warn! (str ":theme :body-bg-img is " (pr-str v) ", but it must be an image or a "
                                        "non-empty vector of images; there is no background image."))))
        ;; an explicit nil (deep-merge lets it win) is the default, silently
        opacity (let [v (:body-bg-img-opacity th)]
                  (cond
                    (nil? v) 0.5
                    (and (number? v) (< 0 v) (<= v 1)) (max 0.1 (/ (Math/round (* 10.0 v)) 10.0))
                    :else
                    (do (warn! (str ":theme :body-bg-img-opacity is " (pr-str v)
                                    ", but it must be a number above 0 and at most 1; using 0.5."))
                        0.5)))
        ;; at most a day: setInterval overflows above 2^31-1 ms and then
        ;; fires at once, nonstop (P4-E1a.1 item 4)
        interval (let [v (:body-bg-img-interval th)
                       finite? (and (number? v) (not (and (float? v) (or (Double/isNaN v) (Double/isInfinite v)))))]
                   (cond
                     (nil? v) 15
                     (and finite? (<= 1 v 86400)) v
                     (and finite? (> v 86400))
                     (do (warn! (str ":theme :body-bg-img-interval is " (pr-str v)
                                     ", but it must be at most 86400 seconds (a day); using 86400."))
                         86400)
                     :else
                     (do (warn! (str ":theme :body-bg-img-interval is " (pr-str v)
                                     ", but it must be a number of seconds, from 1 to 86400; using 15."))
                         15)))
        style (if (and body-imgs (= :line (:page-style th)))
                (do (warn! (str ":theme :page-style :line has no effect with :theme :body-bg-img: the image "
                                "shows through the page, so the content stays on cards; using :card."))
                    :card)
                (:page-style th))
        badge (let [v (:title-badge th)]
                (cond
                  (nil? v) true
                  (boolean? v) v
                  :else
                  (do (warn! (str ":theme :title-badge is " (pr-str v) ", but it must be true or false; using true."))
                      true)))
        badge-icons (let [v (:title-badge-icons th)]
                      (cond
                        (nil? v) nil
                        (not (sequential? v))
                        (warn! (str ":theme :title-badge-icons is " (pr-str v) ", but it must be a vector of "
                                    "images and icon keywords; using the built-in icons."))
                        :else
                        (not-empty
                         (vec (keep-indexed
                               (fn [i x]
                                 (let [p [:theme :title-badge-icons i]]
                                   (cond
                                     ;; `"star"`: a sprite icon is a keyword
                                     (and (string? x) (not (str/blank? x)) (not (re-find #"[/.]" x)) (not (scheme? x)))
                                     (warn! (str (path-str p) " is " (pr-str x) ", a bare word, not a file; "
                                                 "it is ignored. To use a sprite icon, write it as a keyword, "
                                                 "such as " (keyword (str/trim x)) "; the UI icons are "
                                                 (str/join " " (map name (sprite/ui-names))) "."))
                                     (string? x) (image p x)
                                     (and (keyword? x) (nil? (namespace x)) (contains? (sprite/ui-names) x)) x
                                     :else (warn! (str (path-str p) " is " (pr-str x) ", but it must be an image "
                                                       "or one of the UI icons " (str/join " " (map name (sprite/ui-names)))
                                                       "; it is ignored.")))))
                               v)))))
        put (fn [m k v] (if (some? v) (assoc m k v) (dissoc m k)))]
    (update cfg :theme
            #(-> %
                 (put :blogger blogger)
                 (put :social social)
                 (put :footer footer)
                 (put :banner-bg banner)
                 (put :body-bg-img body-imgs)
                 (assoc :body-bg-img-opacity opacity :body-bg-img-interval interval
                        :page-style style :title-badge badge)
                 (put :title-badge-icons badge-icons)))))

;; ---------------------------------------------------------------------------
;; htmlModules (Phase 4 Task E1b, §11.3 item 13, D-P4-13). The owner's raw
;; HTML is trusted (D-P4-13); what is checked is its shape. Every problem is
;; a WARNING that drops the value or uses the default: 0.2.0 accepted any
;; `:html-modules` (and warned it had no effect), so none may start failing.
;; There is no `defaults` entry: `check-shapes!` would make `false` an error.

(def module-slots
  "The htmlModules slots: vdoing's seven, in kebab case, and clogem-press's
  own `:head-extra` (DESIGN.md §5.3)."
  [:head-extra :home-sidebar-b :sidebar-t :sidebar-b :page-t :page-b :window-lb :window-rb])

(def ^:private show-mode-keys
  {:page-t :page-t-show-mode :page-b :page-b-show-mode})

(def ^:private head-re
  "The regexes behind `head-bad`, after HTML's tokenizer (WHATWG HTML
  §13.2.5). Whitespace is `[\\t\\n\\f\\r ]`; a tag name ends at whitespace,
  `/` or `>`. Every repetition is possessive (`*+`, `++`) or a lazy `.*?`,
  which Java runs as a loop, not by recursion, so no length of value can
  overflow the stack (a greedy `(?:a|b)*` recursed once per character);
  and each piece can match only one way, so the scan takes linear time."
  (let [ws    "[\\t\\n\\f\\r ]"
        sep   "[\\t\\n\\f\\r /]"
        end   "(?=[\\t\\n\\f\\r />]|\\z)"
        ;; A tag's attributes, up to and with the `>` that ends it, after
        ;; the tokenizer's attribute states. Where a name may start (after
        ;; the tag name, a value or a `/`), an `=` is a name's first
        ;; character; only straight after a name (whitespace allowed) does
        ;; `=` start a value. A quote opens a value only right after that
        ;; `=`, and only a quoted value may hold a `>`.
        name  "[^\\t\\n\\f\\r />][^\\t\\n\\f\\r />=]*+"
        more  (str "(?:" ws "++|[^\\t\\n\\f\\r />=]++)*+")
        value "(?:\"[^\"]*+\"|'[^']*+'|[^\\t\\n\\f\\r >\"'][^\\t\\n\\f\\r >]*+)"
        attrs (str "(?:" sep "*+" name more "(?:/|=" ws "*+" value "))*+"
                   sep "*+(?:" name more "(?:=" ws "*+)?)?>")
        start (fn [t] (str "<" t end attrs))
        ;; an end tag has attributes too: `</script x=">">` ends at its last `>`
        close (fn [t] (str "</" t "(?=[\\t\\n\\f\\r />])" attrs))
        ;; `<!-->` and `<!--->` are empty comments; `--!>` closes one too
        comment "<!--(?:-?>|.*?--!?>)"
        ;; RAWTEXT: the first `</style` or `</noscript` before whitespace,
        ;; `/` or `>` ends it
        raw   (fn [t] (str (start t) "(?:[^<]++|<(?!/" t "[\\t\\n\\f\\r />]))*+" (close t)))
        ;; Script data: `<!--` escapes it until `-->`. Escaped, a `</script`
        ;; still ends it, but a `<script` double-escapes it: a `</script>`
        ;; then only undoes that, and a `-->` ends both
        sc    "script[\\t\\n\\f\\r />]"
        data  (str "(?:[^<]++|<(?!/" sc "|!--))*+")
        esc   (str "(?:[^<-]++|-(?!->)|<(?!/?" sc "))*+")
        dbl   (str "(?:[^<-]++|-(?!->)|<(?!/" sc "))*+")
        body  (str data "(?:<!(?=--)" esc "(?:<" sc dbl "</" sc esc ")*+"
                   "(?:-->" data "|<" sc dbl "-->" data "|(?=</" sc ")))*+")
        ;; A <template> holds HTML: tags (whose quoted values may hold
        ;; `</template>`) and comments. Another <template>, an element
        ;; whose content is not HTML (a <script>, <style>, <title>, …) or
        ;; a `<!…>` or `<?…>` stops the scan: a browser may not end the
        ;; outer one where it seems to.
        deny  (str "(?:template|script|style|title|textarea|xmp|iframe|noembed|noframes|noscript"
                   "|plaintext)" end)
        inner (str "(?:[^<]++|<(?![A-Za-z!?/])|" comment "|<(?!" deny ")[A-Za-z][^\\t\\n\\f\\r />]*+" attrs
                   "|</(?!template[\\t\\n\\f\\r />])[A-Za-z][^\\t\\n\\f\\r />]*+" attrs ")*+")
        piece (str ws "++|" comment "|" (start "script") body (close "script") "|" (raw "style") "|"
                   (raw "noscript") "|" (start "template") inner (close "template") "|"
                   "<(?:link|meta)" end attrs)]
    {:pieces         (re-pattern (str "(?is)(?:" piece ")*+"))
     :open           (re-pattern (str "(?i)<(script|style|noscript|template|link|meta)" end))
     :script-start   (re-pattern (str "(?i)" (start "script")))
     :script-body    (re-pattern (str "(?is)" body "(?=</" sc ")"))
     :script-end     (re-pattern (str "(?i)</" sc))
     :template-start (re-pattern (str "(?i)" (start "template")))
     :template-body  (re-pattern (str "(?is)" inner))
     :deny           (re-pattern (str "(?i)<(" deny ")"))
     :declaration    #"<[!?]|</(?![A-Za-z])"
     :any-tag        #"<(/?)([A-Za-z][^\t\n\f\r />]*+)"
     :text           #"(?s).[^<]*+(?:<(?![A-Za-z!?/])[^<]*+)*+"}))

(defn- quoted
  "`s` in double quotes, as `pr-str` writes it, but with each character
  that does not show — a control, format or separator character other than
  a space, such as U+000B or U+FEFF — written as `\\uXXXX`."
  [s]
  (str \"
       (str/replace s #"[\\\"\p{C}\p{Z}]"
                    (fn [c]
                      (case c
                        " " " ", "\\" "\\\\", "\"" "\\\"", "\n" "\\n", "\t" "\\t", "\r" "\\r", "\f" "\\f"
                        (apply str (map #(format "\\u%04x" (int %)) c)))))
       \"))

(defn- head-bad
  "The first thing in `s` that is not head content, named as written —
  `<div>`, `</link>`, `text \"hi\"`, `an unclosed <script>` — or nil. `s`
  is read in order, one piece at a time, as HTML's tokenizer reads it:
  whitespace, a comment, a whole `<script>`, `<style>`, `<noscript>` or
  `<template>` element (its end tag in any case), or a `<link>` or `<meta>`
  tag. Anything else is bad: another element (a `<title>` would be a
  second title, a `<base>` would retarget every #fragment link;
  `<meta-data>` is not `<meta>`), an end tag, text, and a comment, element
  or tag that never closes, which would swallow the rest of `<head>`. A
  `<template>` may hold any HTML but what `head-re` lists; a `<noscript>`
  is read as a browser with scripting on reads it: as text."
  [s]
  (let [n    (count s)
        at   (fn [k i] (let [m (re-matcher (head-re k) s)]
                         (.region m (int i) (int n))
                         (when (.lookingAt m) m)))
        from (fn [^String p i] (.startsWith ^String s p (int i)))
        text (fn [i]
               (let [g    (.group ^java.util.regex.Matcher (at :text i))
                     k    (min 20 (count g))
                     t    (str/replace (subs g 0 k) #"[\t\n\f\r ]+$" "")
                     more (re-find #"[^\t\n\f\r ]" (subs g k))]
                 (str "text " (quoted (str t (when more "…"))))))
        i    (.end ^java.util.regex.Matcher (at :pieces 0))]
    (when (< i n)
      (if-let [o (at :open i)]
        (let [t  (.group o 1)
              no (str "an unclosed <" t ">")]
          (case (u/lower t)
            "script"
            (let [e (some-> (at :script-start i) .end)
                  m (re-matcher (head-re :script-end) s)]
              (if (and e (not (at :script-body e)) (.find m (int e)))
                (str no " (after \"<!--\" and \"<script\", HTML does not end it at \"</script>\")")
                no))
            "template"
            (let [j (some->> (at :template-start i) .end (at :template-body) .end)
                  d (when j (at :deny j))]
              (cond
                (or (nil? j) (= j n))  no
                d                      (str "<" (.group d 1) "> inside a <" t ">")
                (from "<!--" j)        "an unclosed <!--"
                (at :declaration j)    (str (text j) " inside a <" t ">")
                :else                  no))
            no))
        (if-let [tag (at :any-tag i)]
          (str "<" (.group tag 1) (.group tag 2) ">")
          (if (from "<!--" i) "an unclosed <!--" (text i)))))))

(defn- check-html-modules!
  "P4-E1b: `:theme :html-modules`. A slot is a string or a map of language
  keyword to string (`\"\"` is quiet and suppresses it in that language); a
  show-mode is :all, :article or :custom, as a keyword or a string; and
  `:head-extra` is head content only. The check repairs `cfg`, so the
  renderers (`clogem.theme.modules`) read valid values only. Unknown keys
  are `check-keys!`'s."
  [cfg]
  (let [hint  "See config.example.edn (vdoing's htmlModules)."
        warn! (fn [msg] (diag/warn! nil msg hint) nil)
        hm    (get-in cfg [:theme :html-modules])
        p     (fn [k] (path-str [:theme :html-modules k]))
        slot  (fn [k v]
                (cond
                  (nil? v) nil
                  (or (string? v)
                      (and (map? v) (every? keyword? (keys v)) (every? string? (vals v))))
                  v
                  :else
                  (warn! (str (p k) " is " (pr-str v) ", but it must be a string of HTML or a map of "
                              "language to string, such as {:en \"<p>…</p>\"}; it is ignored."))))
        head  (fn [v]
                (let [bad! (fn [lang s]
                             (when-let [b (head-bad s)]
                               (warn! (str (p :head-extra) (when lang (str " " lang)) " has " b
                                           ", but it must be head content only — <link>, <meta>, <script>, "
                                           "<style>, <noscript>, <template> or a comment; it is ignored."))
                               b))]
                  (cond
                    (string? v) (when-not (bad! nil v) v)
                    ;; a bad language's value becomes "": suppressed there,
                    ;; rather than falling back to another language's
                    (map? v)    (into {} (map (fn [[l s]] [l (if (bad! l s) "" s)])) v)
                    :else       v)))
        mode  (fn [k v]
                (let [m (cond (keyword? v) v
                              (string? v)  (keyword (u/lower (str/trim v))))]
                  (cond
                    (nil? v) nil
                    (#{:all :article :custom} m) m
                    :else
                    (do (warn! (str (p k) " is " (pr-str v) ", but it must be :all, :article or :custom "
                                    "(vdoing's \"article\" or \"custom\"); using :all."))
                        :all))))]
    (cond
      (or (nil? hm) (and (map? hm) (empty? hm))) cfg
      (not (map? hm))
      (do (warn! (str ":theme :html-modules is " (pr-str hm) ", but it must be a map of slots such as "
                      "{:page-t \"<p>…</p>\"}; nothing is injected."))
          (update cfg :theme dissoc :html-modules))
      :else
      (let [hm' (reduce (fn [m k]
                          (let [v (some->> (get hm k) (slot k))
                                v (if (= :head-extra k) (some-> v head) v)]
                            (if (some? v) (assoc m k v) (dissoc m k))))
                        hm module-slots)
            hm' (reduce (fn [m k]
                          (if-some [v (mode k (get hm k))] (assoc m k v) (dissoc m k)))
                        hm' (vals show-mode-keys))]
        (assoc-in cfg [:theme :html-modules] hm')))))

;; ---------------------------------------------------------------------------
;; Article-page parity (Phase 4 Task E2, §11.3 item 16, D-P4-13). Every bad
;; value is a WARNING that repairs it to its default or switches the feature
;; off: 0.2.0 accepted all of these as planned keys with no effect. Nothing
;; here has an entry in `defaults` (`check-shapes!` would make a non-map
;; under a map default an error); the repaired values are `assoc-in`ed, and
;; the accessors below read them.

(def ^:private repo-url-re
  "An `https://` repository URL: a host and an optional path, no query or
  fragment — an edit link appends `/edit/<branch>/<path>` to it."
  #"(?i)https://[^/?#\s]+(?:/[^?#\s]*)?")

(defn repo->url
  "A repository as a URL: `owner/name` (`giscus-repo-re`) is GitHub's,
  `https://github.com/owner/name`; an `https://` URL is kept, any trailing
  `/` dropped; anything else is nil."
  [v]
  (when (string? v)
    (let [s (str/trim v)]
      (cond
        (re-matches giscus-repo-re s) (str "https://github.com/" s)
        (re-matches repo-url-re s)    (str/replace s #"/+$" "")))))

(defn- parity-warn!
  "One Task E2 warning: the key, the value, what it must be and what it
  becomes, and vdoing's name for it."
  [path v what becomes vdoing]
  (diag/warn! nil (str (str/join " " path) " is " (pr-str v) ", but it must be " what "; " becomes ".")
              (str "See config.example.edn" (when vdoing (str " (vdoing's " vdoing ")")) "."))
  nil)

(defn- edit-link-dir
  "`:content :edit-link :dir` normalized — no leading, trailing or doubled
  `/`, no `.` segment — or ::bad: not a string, or a `..` segment or a `\\`."
  [v]
  (if-not (string? v)
    ::bad
    (let [segs (remove #{"" "."} (str/split (str/trim v) #"/"))]
      (if (or (str/includes? v "\\") (some #{".."} segs))
        ::bad
        (str/join "/" segs)))))

(defn- check-edit-link!
  "`:content :edit-link {:repo :branch :dir}` (D-P4-16): nil is off. Stored
  normalized as {:url :branch :dir} — `:repo` (else a valid `:theme :repo`)
  as a URL (`repo->url`), `:branch` default \"main\", `:dir` default \"\"."
  [cfg]
  (let [path [:content :edit-link]
        v    (get-in cfg path)
        off  (fn [cfg] (assoc-in cfg path nil))]
    (cond
      (nil? v) cfg

      (not (map? v))
      (do (parity-warn! path v "a map {:repo :branch :dir}" "the edit link is off" "editLinks")
          (off cfg))

      :else
      (let [{:keys [repo branch dir]} v
            url (repo->url (if (some? repo) repo (get-in cfg [:theme :repo])))]
        (cond
          (some? repo)
          (if url
            nil
            (parity-warn! (conj path :repo) repo "\"owner/name\" or an https:// URL"
                          "the edit link is off" "docsRepo"))
          (nil? url)
          (diag/warn! nil (str ":content :edit-link has no :repo, and :theme :repo names none; the edit link is off.")
                      "See config.example.edn (vdoing's docsRepo)."))
        (if-not url
          (off cfg)
          (let [branch (cond
                         (nil? branch) "main"
                         (and (string? branch) (not (str/blank? branch))) (str/trim branch)
                         :else (do (parity-warn! (conj path :branch) branch "a non-blank string"
                                                 "using \"main\"" "docsBranch")
                                   "main"))
                d      (if (nil? dir) "" (edit-link-dir dir))
                d      (if (= ::bad d)
                         (do (parity-warn! (conj path :dir) dir
                                           "a relative path inside the repository, with no .. segment and no \\"
                                           "using \"\"" "docsDir")
                             "")
                         d)]
            (assoc-in cfg path {:url url :branch branch :dir d})))))))

(defn- check-history-link!
  "`:content :history-link` — nil or false (default) is off; `true` inherits
  {:url :branch :dir} from normalized `:content :edit-link` (falling back to
  `:theme :repo`, \"main\", and \"\"); a map {:repo :branch :dir} resolves
  `:repo` via `repo->url` (falling back to `:edit-link` or `:theme :repo` when
  omitted), `:branch` (default from `:edit-link` or \"main\"), and `:dir`
  (default from `:edit-link` or \"\"). Stored normalized as {:url :branch :dir}
  or nil."
  [cfg]
  (let [path [:content :history-link]
        v    (get-in cfg path)
        off  (fn [cfg] (assoc-in cfg path nil))
        e    (get-in cfg [:content :edit-link])
        e    (when (and (map? e) (string? (:url e))) e)]
    (cond
      (or (nil? v) (false? v))
      (off cfg)

      (true? v)
      (let [url (or (:url e) (repo->url (get-in cfg [:theme :repo])))]
        (if-not url
          (do (diag/warn! nil ":content :history-link true requires :theme :repo or :content :history-link {:repo \"owner/name\"}; history link is off."
                          "See config.example.edn.")
              (off cfg))
          (assoc-in cfg path {:url    url
                              :branch (or (:branch e) "main")
                              :dir    (or (:dir e) "")})))

      (not (map? v))
      (do (parity-warn! path v "true, false, or a map {:repo :branch :dir}" "the history link is off" nil)
          (off cfg))

      :else
      (let [{:keys [repo branch dir]} v
            url (if (some? repo)
                  (repo->url repo)
                  (or (:url e) (repo->url (get-in cfg [:theme :repo]))))]
        (cond
          (some? repo)
          (when-not url
            (parity-warn! (conj path :repo) repo "\"owner/name\" or an https:// URL"
                          "the history link is off" nil))
          (nil? url)
          (diag/warn! nil ":content :history-link has no :repo, and neither :content :edit-link nor :theme :repo names one; the history link is off."
                      "See config.example.edn."))
        (if-not url
          (off cfg)
          (let [def-b  (or (:branch e) "main")
                def-d  (or (:dir e) "")
                branch (cond
                         (nil? branch) def-b
                         (and (string? branch) (not (str/blank? branch))) (str/trim branch)
                         :else (do (parity-warn! (conj path :branch) branch "a non-blank string"
                                                 (str "using " (pr-str def-b)) nil)
                                   def-b))
                d      (if (nil? dir) def-d (edit-link-dir dir))
                d      (if (= ::bad d)
                         (do (parity-warn! (conj path :dir) dir
                                           "a relative path inside the repository, with no .. segment and no \\"
                                           (str "using " (pr-str def-d)) nil)
                             def-d)
                         d)]
            (assoc-in cfg path {:url url :branch branch :dir d})))))))

(defn- check-update-bar!
  "`:theme :update-bar {:show-to-article :more-article}` (D-P4-13): nil is
  {:show-to-article true} — the bar is on, as in vdoing. `:more-article` is
  a site path (`/…`, not `//…`) or an `https://` URL."
  [cfg]
  (let [path [:theme :update-bar]
        v    (get-in cfg path)
        on   {:show-to-article true}]
    (cond
      (nil? v) (assoc-in cfg path on)

      (not (map? v))
      (do (parity-warn! path v "a map {:show-to-article :more-article}" "using {:show-to-article true}" "updateBar")
          (assoc-in cfg path on))

      :else
      (let [{s :show-to-article m :more-article} v
            s (cond
                (nil? s)     true
                (boolean? s) s
                :else (do (parity-warn! (conj path :show-to-article) s "true or false" "using true"
                                        "updateBar.showToArticle")
                          true))
            m (when (some? m)
                (let [t (when (string? m) (str/trim m))]
                  (if (and t (re-find #"^(?:/(?!/)|(?i:https://)\S)" t))
                    t
                    (parity-warn! (conj path :more-article) m
                                  "a site path starting with / or an https:// URL" "it is ignored"
                                  "updateBar.moreArticle"))))]
        (assoc-in cfg path (cond-> {:show-to-article s} m (assoc :more-article m)))))))

(defn logo-ok?
  "`:theme :logo`: a site path (`/…`, not `//…`) or an `https://` URL."
  [v]
  (boolean (and (string? v) (re-find #"^(?:/(?!/)|(?i:https://)\S)" v))))

(defn- label-ok?
  "`:theme :repo-label`: a non-blank string, or a per-language map of them
  (read by `i18n/resolve-str`)."
  [v]
  (or (and (string? v) (not (str/blank? v)))
      (and (map? v) (seq v) (every? #(and (string? %) (not (str/blank? %))) (vals v)))))

(defn- check-article-parity!
  "Phase 4 Task E2: `:theme :repo` first (the edit link falls back to it),
  then `:content :edit-link`, `:theme :last-updated`, `:theme :update-bar`,
  `:theme :logo` and `:theme :repo-label`."
  [cfg]
  (let [repo (get-in cfg [:theme :repo])
        cfg  (if (or (nil? repo) (repo->url repo))
               cfg
               (do (parity-warn! [:theme :repo] repo "\"owner/name\" or an https:// URL"
                                 "there is no repository link" "repo")
                   (assoc-in cfg [:theme :repo] nil)))
        logo (get-in cfg [:theme :logo])
        cfg  (if (or (nil? logo) (logo-ok? logo))
               cfg
               (do (parity-warn! [:theme :logo] logo "a site path starting with / (such as \"/assets/logo.svg\") or an https:// URL"
                                 "there is no logo" "logo")
                   (assoc-in cfg [:theme :logo] nil)))
        lbl  (get-in cfg [:theme :repo-label])
        cfg  (if (or (nil? lbl) (label-ok? lbl))
               cfg
               (do (parity-warn! [:theme :repo-label] lbl "a non-blank string or a map of them by language"
                                 "the label follows the host" "repoLabel")
                   (assoc-in cfg [:theme :repo-label] nil)))
        lu   (get-in cfg [:theme :last-updated])
        cfg  (cond
               (nil? lu)     (assoc-in cfg [:theme :last-updated] false)
               (boolean? lu) cfg
               :else (do (parity-warn! [:theme :last-updated] lu "true or false" "using false" "lastUpdated")
                         (assoc-in cfg [:theme :last-updated] false)))]
    (-> cfg check-edit-link! check-history-link! check-update-bar!)))

(defn- check-i18n-comments!
  "D-P3-14 / D-P3-15: the stored-preference behaviour, the comments
  provider and its keys, and the colour mode the page (and giscus) starts
  in — each a closed set."
  [cfg]
  (-> cfg
      (check-enum! [:i18n :preference] #{:banner :redirect :ignore}
                   "It says what a stored language preference does on a bare URL (DESIGN.md §6.4 rule 4, D-11).")
      (check-enum! [:comments :provider] #{:none :giscus}
                   "giscus is the only comments provider (DESIGN.md §6.8).")
      check-comments-keys!
      (check-enum! [:theme :default-mode] theme-modes
                   "It names the colour mode a page starts in (DESIGN.md §1.2, §6.8).")
      check-page-style!))

(defn- real-path
  "`p` absolute, normalized, and with every existing link resolved — so a
  symlink cannot hide that two paths are one directory."
  [p]
  (fs/path (.getCanonicalPath (fs/file (fs/normalize (fs/absolutize p))))))

(defn- within?
  "Is `p` equal to `dir` or inside it?"
  [dir p]
  (let [d (str dir) s (str p)]
    (or (= d s) (str/starts-with? s (str (str/replace d #"[/\\\\]+$" "") java.io.File/separator)))))

(def out-marker
  "The file every build writes into its output directory (P4-D.3 item 1).
  `bb clean` deletes only a directory that holds it, and the stale-page
  sweeps run only in a directory that held it before the build began
  (`out-owned?`, P4-D.4 item 3): the marker is what says clogem built
  there before, so a misconfigured `:build :out` that names a directory
  of the author's own is never emptied, while a `dist/` holding only
  `CNAME`, `.nojekyll` or a deploy worktree's `.git` builds as in 0.2.0."
  ".clogem-output")

(defn- protected-dirs
  "The site's own source directories, which no output directory may be,
  hold, or sit inside: the content, assets, i18n and overrides directories
  and `.git`, as {:label :path}, each real (`real-path`)."
  [cfg site]
  (for [[label k] [["the content directory" [:content :dir]]
                   ["the assets directory"  [:content :assets-dir]]
                   ["the i18n directory"    [:i18n :strings-dir]]]
        :let [v (u/blank->nil (str (get-in cfg k)))]
        :when v]
    {:label label :path (real-path (fs/path site v))}))

(def ^:private outside-site
  "How `out-dir-refusal` ends the one refusal `check-out-dir!` gives its own
  hint."
  "outside the site directory")

(defn out-dir-refusal
  "Why `out` — an output directory, already real (`real-path`) — is refused
  for the site `site` (real too), or nil (P4-D.3 item 1). A build writes
  into it and deletes from it, so it must be a directory of its own: not
  the site directory or an ancestor of it; not, not holding, and not
  inside one of the site's source directories (`protected-dirs`,
  `overrides/`, the site's `.git`); not inside any `.git`; and not
  another site's directory. It may hold a `.git` of its own (a deploy
  worktree), which `bb clean` then refuses to delete. A value written in
  site.edn (`from-file?`) must also stay inside the site directory,
  however it gets out — absolute, `..` or a link; the default `dist` and
  `--out` may resolve anywhere, through a link too (`dist ->
  /var/www/site`; CI builds `--out ../dist`; P4-D.4 item 3)."
  [cfg site out from-file?]
  (let [cfg-name (str (fs/file-name (or (:clogem/config-file cfg) "site.edn")))
        dirs     (concat (protected-dirs cfg site)
                         [{:label "the overrides directory" :path (real-path (fs/path site "overrides"))}
                          {:label "the site's .git"         :path (real-path (fs/path site ".git"))}])]
    (or
     (cond
       (= (str out) (str site)) "is the site directory itself"
       (within? out site)       (str "is " out ", which contains the site directory"))
     (some (fn [{:keys [label path]}]
             (when-not (= (str path) (str site))
               (cond
                 (= (str out) (str path)) (str "is " label " " path)
                 (within? out path)       (str "contains " label " " path)
                 (within? path out)       (str "is inside " label " " path))))
           dirs)
     (when (some #(= ".git" (str %)) (iterator-seq (.iterator ^java.nio.file.Path out)))
       (str "is " out ", inside a .git directory"))
     (when (and from-file? (not (within? site out)))
       (str "is " out ", " outside-site))
     (when (or (fs/exists? (fs/path out "site.edn"))
               (fs/exists? (fs/path out cfg-name)))
       (str "is " out ", which holds a " cfg-name " — another site's directory")))))

(defn- check-content-dir!
  "Normalize `:content :dir`: explicit nil resets to the default `\"content\"`,
  an empty/blank string normalizes to `\".\"` (flattened layout), and a
  non-string is a config error repaired to `\"content\"`."
  [cfg]
  (let [v (get-in cfg [:content :dir])]
    (cond
      (nil? v)
      (assoc-in cfg [:content :dir] (get-in defaults [:content :dir]))

      (string? v)
      (let [t (str/trim v)]
        (assoc-in cfg [:content :dir] (if (empty? t) "." t)))

      :else
      (do (diag/error! nil (str ":content :dir is " (pr-str v)
                                ", but it must be a directory path string such as \"content\" or \".\".")
                       "Using \"content\" so the rest of the report is readable, but the build will not run.")
          (assoc-in cfg [:content :dir] (get-in defaults [:content :dir]))))))

(defn- check-out-dir!
  "§11.2 item 46, P4-D.3 item 1: a build deletes `.html` files in its output
  directory that it did not write, and `bb clean` deletes it whole, so a
  `:build :out` that `out-dir-refusal` refuses is a config error, before
  anything is written or deleted. Repaired to the default so `doctor` can
  keep going."
  [cfg]
  (let [site    (real-path (:clogem/site-dir cfg))
        out-raw (get-in cfg [:build :out])
        given   (when (u/blank->nil (str out-raw)) (fs/path site (str out-raw)))
        out     (some-> given real-path)
        own     (str "A build removes .html files it did not write from its output directory "
                     "(DESIGN.md §11.2 item 46), and `bb clean` removes it whole, so it must be "
                     "a directory of its own, such as the default \"dist\".")
        [why hint]
        (cond
          (nil? out) ["is blank" own]
          ;; a link to nothing: `create-dirs` threw FileAlreadyExistsException
          ;; (P4-D.4 item 3)
          (and (fs/sym-link? given) (not (fs/exists? given)))
          [(str "is a symbolic link to " (fs/read-link given) ", which does not exist")
           "Create the directory it points to, or remove the link."]
          (and (fs/exists? out) (not (fs/directory? out)))
          [(str "is " out ", which is a file, not a directory") own]
          :else
          (let [why (out-dir-refusal cfg site out (and (:clogem/out-from-file? cfg)
                                                       (not (:clogem/out-from-cli? cfg))))]
            [why
             ;; "such as the default dist" was no help when the refused
             ;; value was `dist` itself, a link out of the site (P4
             ;; follow-ups item 6): the default may point anywhere, a
             ;; site.edn value may not
             (if (some-> why (str/ends-with? outside-site))
               (str "A :build :out written in site.edn must stay inside the site directory. "
                    "To build elsewhere — through a link such as dist -> /var/www/site, or ../dist — "
                    "remove :build :out from site.edn (the default \"dist\" may be a link) or pass --out.")
               own)]))]
    (if why
      (do (diag/error! nil (str ":build :out (" (pr-str out-raw) ")"
                                (when (:clogem/out-from-cli? cfg) ", given with --out,")
                                " " why "; refusing to build there.")
                       hint)
          (assoc-in cfg [:build :out] (get-in defaults [:build :out])))
      cfg)))

;; ---------------------------------------------------------------------------
;; Analytics, verification and the static directory (Phase 4 Task F, §11.3
;; items 14 and 15). Every bad value is a WARNING that switches the feature
;; off: 0.2.0 accepted (and ignored) all three, so a site that set one must
;; not start failing.

(declare site-url-root site-host static-dir)

(def analytics-providers
  "`:analytics :provider` values (D-13)."
  #{:none :ga4 :plausible :umami})

(def analytics-default-src
  "Each provider's script when `:analytics :src` is not set. Plausible's is
  the legacy script, the one that reads `data-domain`: the new one is a
  per-site `…/js/pa-XXXX.js`, so it has no default. GA4's gets `?id=`."
  {:ga4       "https://www.googletagmanager.com/gtag/js"
   :plausible "https://plausible.io/js/script.js"
   :umami     "https://cloud.umami.is/script.js"})

(def ^:private ga4-id-re #"G-[A-Z0-9]+")

(def ^:private uuid-re
  #"(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

(defn- https-url?
  "Is `s` an `https://` URL with a host? `http:` would be mixed content on
  an https page, and the browser blocks it."
  [s]
  (boolean (and (string? s) (re-matches #"(?i)https://[^/?#\s]+(?:[/?#]\S*)?" (str/trim s)))))

(defn- check-analytics!
  "§11.3 item 14: `:analytics`. Under :none (the default) nothing is read
  and nothing is said, whatever else the map holds. Otherwise every
  problem is a warning that sets `:provider :none` — analytics off —
  except a bad `:consent-default`, which counts as :denied. Leaves a
  provider that is on with its `:src` filled in and `:respect-dnt` a
  boolean."
  [cfg]
  (let [a    (:analytics cfg)
        p    (when (map? a) (:provider a))
        off! (fn [msg hint]
               (diag/warn! nil (str msg " Analytics is off.") hint)
               (assoc-in cfg [:analytics :provider] :none))
        {:keys [id domain src website-id init consent-default respect-dnt]} a
        ignored! (fn [k why] (diag/warn! nil (str ":analytics " k " " why "; it is ignored.")) nil)]
    (cond
      (or (nil? p) (= :none p))
      (assoc-in cfg [:analytics :provider] :none)

      (not (contains? analytics-providers p))
      (off! (str ":analytics :provider is " (pr-str p) ", but it must be one of "
                 (str/join ", " (map pr-str (sort (disj analytics-providers :none)))) " or :none.")
            "See config.example.edn (DESIGN.md D-13).")

      (nil? (site-url-root cfg))
      (off! (str ":analytics :provider " (pr-str p) " needs :site :url: the loader runs only on "
                 "the site's own host.")
            (str "Set :site :url to the deployed origin; a page served from anywhere else — "
                 "`bb serve`, localhost, a fork, a preview — then loads nothing."))

      (nil? (site-host cfg))
      (off! (str ":analytics :provider " (pr-str p) " needs a host in :site :url, and "
                 (pr-str (site-url-root cfg)) " has none it can use.")
            "Write the deployed origin, e.g. \"https://example.github.io\".")

      (and (some? src) (not (https-url? src)))
      (off! (str ":analytics :src is " (pr-str src) ", which is not an https:// URL.")
            "An http: script on an https page is mixed content, which the browser blocks.")

      (and (some? respect-dnt) (not (boolean? respect-dnt)))
      (off! (str ":analytics :respect-dnt is " (pr-str respect-dnt) ", but it must be true or false.")
            "true (the default) loads nothing for a reader whose browser sends Do Not Track or Global Privacy Control.")

      (and (= :ga4 p) (not (and (string? id) (re-matches ga4-id-re id))))
      (off! (if (and (string? id) (re-find #"(?i)^UA-" id))
              (str ":analytics :id is " (pr-str id) ", a Universal Analytics id: Universal Analytics "
                   "no longer collects data.")
              (str ":analytics :id is " (pr-str id) ", but GA4 needs a measurement id like \"G-XXXXXXXXXX\"."))
            "Use the GA4 property's measurement id (Admin → Data streams), which starts with G-.")

      (and (= :plausible p) (some? domain) (not (u/blank->nil (when (string? domain) domain))))
      (off! (str ":analytics :domain is " (pr-str domain) ", but it must be the site's domain as "
                 "Plausible knows it, e.g. \"example.com\".")
            "Leave :domain out to use Plausible's new script, with :src set to the site's own pa-….js.")

      (and (= :plausible p) (nil? domain) (nil? src))
      (off! (str ":analytics :provider :plausible needs either :src — the site's own script, "
                 "https://plausible.io/js/pa-XXXX.js — or :domain, for the legacy script.")
            "Copy the script URL from the site's settings in Plausible (Site installation).")

      (and (= :plausible p) (nil? domain) (some? init) (not (map? init)))
      (off! (str ":analytics :init is " (pr-str init) ", but it must be a map of plausible.init options.")
            "For example {:outbound-links true :file-downloads true} (config.example.edn).")

      (and (= :umami p) (not (and (string? website-id) (re-matches uuid-re website-id))))
      (off! (str ":analytics :website-id is " (pr-str website-id) ", but Umami needs the website's id, a UUID.")
            "Copy it from the website's settings in Umami (Tracking code: data-website-id).")

      :else
      (do
        (when (and (some? init) (not (and (= :plausible p) (nil? domain))))
          (ignored! :init (if (= :plausible p)
                            "is read only by Plausible's new script, and :domain selects the legacy one"
                            (str "is read only by Plausible's new script, not " (pr-str p)))))
        (let [consent (when (some? consent-default)
                        (cond
                          (not= :ga4 p)
                          (ignored! :consent-default (str "is read only by :ga4, not " (pr-str p)))
                          (#{:granted :denied} consent-default)
                          consent-default
                          :else
                          (do (diag/warn! nil (str ":analytics :consent-default is " (pr-str consent-default)
                                                   ", but it must be :granted or :denied; using :denied.")
                                          "Under :denied, GA4 sends no cookies until the site's own consent UI calls gtag('consent','update', …).")
                              :denied)))]
          (update cfg :analytics
                  #(cond-> (assoc % :src (str/trim (or src (analytics-default-src p)))
                                  :respect-dnt (if (false? respect-dnt) false true))
                     true          (dissoc :consent-default)
                     ;; trimmed, as :src is (P4-F.1 item 7)
                     (string? domain) (assoc :domain (str/trim domain))
                     consent       (assoc :consent-default consent))))))))

(defn- check-verification!
  "§11.3 item 15: `:seo :verification {:google … :bing …}`, each a
  non-blank string or a vector of them. Anything else warns and is
  ignored. Leaves each value a vector of trimmed, distinct strings."
  [cfg]
  (let [v (get-in cfg [:seo :verification])]
    (cond
      (nil? v) cfg

      (not (map? v))
      (do (diag/warn! nil (str ":seo :verification is " (pr-str v) ", but it must be a map like "
                               "{:google \"…\" :bing \"…\"}; it is ignored.")
                      "Each value is the content of the meta tag the search console asks for.")
          (update cfg :seo dissoc :verification))

      :else
      (assoc-in cfg [:seo :verification]
                (into {}
                      (for [k [:google :bing]
                            :let [x  (get v k)
                                  xs (cond (string? x) [x] (vector? x) x :else ::bad)]
                            :when (some? x)
                            :let [ok? (and (not= ::bad xs) (seq xs)
                                           (every? #(and (string? %) (not (str/blank? %))) xs))]
                            :when (or ok?
                                      (do (diag/warn! nil (str ":seo :verification " k " is " (pr-str x)
                                                           ", but it must be a non-blank string or a vector of them; "
                                                           "it is ignored.")
                                                  "Write the token from the meta tag's content attribute.")
                                          false))]
                        [k (vec (distinct (map str/trim xs)))]))))))

(defn- check-static-dir!
  "§11.3 item 15: `:content :static-dir`, copied as it is to the root of
  the output directory. Off by default (nil). It must be a relative path
  to a directory inside the site that is not, does not hold and does not
  sit inside a source directory (`protected-dirs`, `overrides/`, `.git`)
  or the output directory — `:build :out` or `--out`, so this runs after
  `check-out-dir!`. Anything else warns and switches the copy off."
  [cfg]
  (let [v (get-in cfg [:content :static-dir])]
    (if (nil? v)
      cfg
      (let [site (real-path (:clogem/site-dir cfg))
            s    (when (string? v) (u/blank->nil (str/trim v)))
            p    (when s (fs/path s))
            dir  (when (and p (not (fs/absolute? p)) (not (re-find #"^[/\\]" s)))
                   (real-path (fs/path site s)))
            out  (real-path (fs/path site (str (get-in cfg [:build :out]))))
            dirs (concat (protected-dirs cfg site)
                         [{:label "the overrides directory" :path (real-path (fs/path site "overrides"))}
                          {:label "the site's .git"         :path (real-path (fs/path site ".git"))}
                          {:label "the output directory"    :path out}])
            why  (cond
                   (nil? s)   "must be a directory name such as \"public\""
                   (nil? dir) "is absolute, but it must be a path inside the site"
                   (= (str dir) (str site)) "is the site directory itself"
                   (not (within? site dir)) (str "is " dir ", outside the site directory")
                   (some #(= ".git" (str %)) (iterator-seq (.iterator ^java.nio.file.Path p)))
                   "is inside a .git directory"
                   (and (fs/exists? dir) (not (fs/directory? dir))) (str "is " dir ", which is not a directory")
                   :else
                   (some (fn [{:keys [label path]}]
                           (when-not (= (str path) (str site))
                             (cond
                               (= (str dir) (str path)) (str "is " label)
                               (within? dir path)       (str "contains " label " " path)
                               (within? path dir)       (str "is inside " label " " path))))
                         dirs))]
        (if why
          (do (diag/warn! nil (str ":content :static-dir (" (pr-str v) ") " why
                                   "; nothing is copied from it.")
                          (str "It names a directory of its own, conventionally \"public\", whose files "
                               "are copied as they are to the root of the output directory."))
              (assoc-in cfg [:content :static-dir] nil))
          (assoc-in cfg [:content :static-dir] s))))))

(def ^:private indexnow-key-re
  "IndexNow key grammar (kept local so `clogem.config` does not depend on
  `clogem.indexnow`, which requires `clogem.config`): 8 to 128 ASCII letters,
  digits, or hyphens."
  #"^[A-Za-z0-9-]{8,128}$")

(defn- check-indexnow!
  "Phase 5 (§6.10, §8): `:seo :indexnow`. Under `:enabled` nil or false, nothing
  is read and nothing is said. A non-boolean `:enabled` warns and switches
  IndexNow off. When `:enabled` is true, validates `:key`, `:site :url` (with
  a host), and `<static-dir>/<key>.txt`; runs after `check-static-dir!` so
  `(static-dir cfg)` reflects the validated path."
  [cfg]
  (let [ix      (get-in cfg [:seo :indexnow])
        enabled (when (map? ix) (:enabled ix))]
    (cond
      (or (nil? enabled) (false? enabled))
      cfg

      (not (boolean? enabled))
      (do (diag/warn! nil (str ":seo :indexnow :enabled is " (pr-str enabled)
                               ", but it must be true or false; IndexNow is off.")
                      "Set :seo :indexnow :enabled to true or false.")
          (assoc-in cfg [:seo :indexnow :enabled] false))

      :else
      (let [k          (:key ix)
            valid-key? (and (string? k) (boolean (re-matches indexnow-key-re k)))
            sdir       (static-dir cfg)]
        (when-not valid-key?
          (diag/warn! nil (str ":seo :indexnow :key is " (pr-str k)
                               ", but IndexNow requires an 8–128 character string of ASCII letters, digits, or hyphens.")
                      "Generate a key matching ^[A-Za-z0-9-]{8,128}$ and set :seo :indexnow :key."))
        (cond
          (nil? (site-url-root cfg))
          (diag/warn! nil ":seo :indexnow :enabled true requires :site :url."
                      "Set :site :url to the deployed origin (e.g. \"https://example.github.io\").")

          (nil? (site-host cfg))
          (diag/warn! nil (str ":seo :indexnow :enabled true needs a host in :site :url, and "
                               (pr-str (site-url-root cfg)) " has none it can use.")
                      "Write the deployed origin, e.g. \"https://example.github.io\"."))
        (cond
          (nil? sdir)
          (let [fname (if valid-key? (str k ".txt") "<key>.txt")]
            (diag/warn! nil (str ":seo :indexnow :enabled true requires `" fname
                                 "` to be served at the site root, but :content :static-dir is not set.")
                        (str "Set :content :static-dir \"public\" and place `" fname
                             "` there containing the key.")))

          valid-key?
          (let [kf (fs/path sdir (str k ".txt"))]
            (if-not (fs/regular-file? kf)
              (diag/warn! nil (str ":seo :indexnow key file is missing: expected `" kf
                                   "` containing `" k "`.")
                          (str "Create `" kf "` whose contents are `" k "` so search engines can verify ownership."))
              (let [actual (try (str/trim (slurp (fs/file kf)))
                                (catch Exception _ nil))]
                (when (not= k actual)
                  (diag/warn! nil (str ":seo :indexnow key file `" kf
                                       "` does not match :seo :indexnow :key (expected `" k "`).")
                              (str "Update `" kf "` so its contents are `" k "`.")))))))
        cfg))))

(defn- validate!
  [{:keys [langs comments] :as cfg}]
  (let [{:keys [locales priority default default-declared]} langs]
    (when (empty? locales)
      (diag/error! nil ":langs :locales is empty — at least one language must be configured."))
    (when-not (contains? locales default-declared)
      (diag/error! nil (str ":langs :default is " (pr-str default-declared)
                            " which is not in :langs :locales " (pr-str (vec (keys locales))))
                   (str "Falling back to " (pr-str default) " so the rest of the report is "
                        "readable, but fix the config — the build will not run.")))
    (doseq [[k v] locales]
      (when (str/blank? (str (:html-lang v)))
        (diag/error! nil (str "locale " k " has no :html-lang — Pagefind and hreflang both need it.")))
      ;; V12: validate whenever present; require only when giscus is actually in use,
      ;; since a :none-comments site has nothing to route.
      (when-let [og (:og v)]
        (when-not (and (string? og) (re-matches og-locale-re og))
          (diag/error! nil (str "locale " k " has :og " (pr-str og)
                                ", which is not an Open Graph locale like \"en_US\".")
                       (str "ogp.me specifies language_TERRITORY (two lower-case letters, `_`, "
                            "two upper-case letters); zh-Hans is \"zh_CN\", zh-Hant \"zh_TW\"."))))
      (when-let [g (:giscus v)]
        (when-not (giscus-available-languages g)
          (diag/error! nil (str "locale " k " has :giscus " (pr-str g)
                                ", which is not one of giscus's availableLanguages.")
                       (str "giscus routes data-lang into the widget's iframe URL, so an "
                            "unroutable value 404s the widget entirely. Use \"en\" as the fallback.")))))
    (when (= :giscus (:provider comments))
      (doseq [[k v] locales]
        (when-not (:giscus v)
          (diag/error! nil (str "locale " k " has no :giscus mapping but :comments :provider is :giscus.")
                       (str "giscus has no " (name k) " locale; map it to \"en\" — this is mandatory, "
                            "not cosmetic (DESIGN.md §6.8)."))))
      ;; D-P3-15: `data-category` is the category's NAME, which giscus
      ;; shows; §6.8's snippet carried it but config never asked for it
      (doseq [k [:repo :repo-id :category :category-id]]
        (when (str/blank? (str (get comments k)))
          (diag/error! nil (str ":comments " k " is required when :provider is :giscus."))))
      ;; giscus wants `owner/name`; a URL or a bare name builds and then
      ;; breaks the widget on every page at runtime
      (let [repo (:repo comments)]
        (when (and (not (str/blank? (str repo)))
                   (not (and (string? repo) (re-matches giscus-repo-re repo))))
          (diag/error! nil (str ":comments :repo is " (pr-str repo)
                                ", which is not a GitHub repository like \"owner/name\".")
                       (str "giscus takes the repository as owner/name — no URL, no spaces "
                            "(e.g. \"EchoJustus/EchoJustus.github.io\").")))))
    (when (< (count priority) (count locales))
      (diag/warn! nil ":langs :priority does not cover every locale; missing ones were appended.")))
  (-> cfg check-theme! check-floor! check-fallback! check-site-url! check-x-default! check-search!
      check-katex-tool! check-markdown! check-plugins-shape!
      check-i18n-comments! check-content-dir! check-out-dir! check-highlight! check-sticky-line-numbers! check-page-chrome!
      ;; Phase 4 Task E1 (P4-E1a)
      check-identity!
      ;; Task E1b
      check-html-modules!
      ;; Task E2
      check-article-parity!
      ;; Task F; the static directory after the output directory it must avoid
      check-analytics! check-verification! check-static-dir!
      ;; Phase 5: after check-static-dir! so (static-dir cfg) is validated
      check-indexnow!))

(defn- map-paths
  "Every path in `m` whose value is a map, outermost first."
  ([m] (map-paths m []))
  ([m prefix]
   (mapcat (fn [[k v]]
             (when (map? v)
               (cons (conj prefix k) (map-paths v (conj prefix k)))))
           m)))

(defn- check-shapes!
  "A section the defaults hold as a map must be a map: `:search :pagefind`
  or `:theme {:fonts :self-hosted}` used to reach a later `assoc-in` and
  crash with a ClassCastException. A config error, repaired to the default
  so `doctor` can keep going. nil is allowed — deep-merge lets it un-set a
  section, and every reader falls back to the default. A tool nothing runs
  yet (`:tools :fswatcher`, not in `fatal-tool-ids`) and `:highlight` get a
  warning instead: 0.2.0 accepted any value there."
  [cfg]
  (reduce (fn [cfg path]
            (let [v (get-in cfg path ::absent)]
              (if (or (= ::absent v) (nil? v) (map? v) (not (map? (get-in cfg (pop path)))))
                cfg
                (let [msg (str (str/join " " path) " is " (pr-str v) ", but it must be a map, e.g. "
                               (pr-str (get-in defaults path)) ".")]
                  ;; 0.2.0 accepted any value for a tool nothing runs
                  ;; (`:tools {:chroma "2.27.0"}`): a warning, as for a bad pin
                  (cond
                    (and (= 2 (count path)) (= :tools (first path))
                         (not (contains? fatal-tool-ids (second path))))
                    (diag/warn! nil msg (unused-tool-hint (second path) nil))
                    ;; 0.2.0 accepted any :highlight (it was planned, and
                    ;; ignored); a cosmetic option stays a warning
                    (= [:highlight] path)
                    (diag/warn! nil msg "Using the default.")
                    :else
                    (diag/error! nil msg "Using the default so the rest of the report is readable, but the build will not run."))
                  (assoc-in cfg path (get-in defaults path))))))
          cfg (map-paths defaults)))

(defn- parse-langs-edn!
  "Validate and normalize the contents of a `langs.edn` file (either a vector
  of language codes `[:en :zh-Hant]` or a `:langs` map `{:enabled [...] ...}`)."
  [rel-path raw-edn]
  (cond
    (vector? raw-edn)
    {:enabled raw-edn}

    (map? raw-edn)
    (do (check-keys! (dissoc raw-edn :file) [:langs])
        (when (contains? raw-edn :file)
          (diag/warn! rel-path
                      (str ":file inside " rel-path " is ignored; :langs :file is only read from site.edn.")
                      "Set :langs {:file \"...\"} in site.edn instead."))
        (dissoc raw-edn :file))

    :else
    (do (diag/error! rel-path
                     (str rel-path " is " (pr-str raw-edn)
                          ", but it must be a vector of language codes (e.g. [:en :zh-Hant]) "
                          "or a map (e.g. {:enabled [:en :zh-Hant]}).")
                     (str "Write e.g. [:en :zh-Hant] in " rel-path "."))
        {})))

(defn- load-langs-file!
  "Resolve and optionally load `<site-dir>/langs.edn` (or a custom relative path
  from `:langs :file` in `site.edn` / overrides). Returns `{:file rel-str :data map}`."
  [site-dir from-file overrides]
  (let [l-site   (when (and (map? from-file) (map? (:langs from-file))) (:langs from-file))
        l-cli    (when (and (map? overrides) (map? (:langs overrides))) (:langs overrides))
        explicit? (or (some? (:file l-cli)) (some? (:file l-site)))
        raw-file (if (some? (:file l-cli)) (:file l-cli) (:file l-site))
        site     (real-path site-dir)]
    (if explicit?
      (let [s      (when (string? raw-file) (u/blank->nil (str/trim raw-file)))
            p      (when s (fs/path s))
            target (when (and p (not (fs/absolute? p)) (not (re-find #"^[/\\]" s)))
                     (real-path (fs/path site s)))]
        (cond
          (nil? s)
          (do (diag/error! nil (str ":langs :file is " (pr-str raw-file)
                                    ", but it must be a relative path inside the site directory, such as \"langs.edn\".")
                           "Set :langs :file to a relative path like \"langs.edn\", or omit it to use langs.edn automatically.")
              {:file "langs.edn" :data {}})

          (or (nil? target) (not (within? site target)))
          (do (diag/error! nil (str ":langs :file (" (pr-str raw-file)
                                    ") resolves outside the site directory; refusing to read it.")
                           "Write a relative path inside the site directory, such as \"langs.edn\".")
              {:file "langs.edn" :data {}})

          (or (= (str target) (str site)) (fs/directory? target))
          (do (diag/error! nil (str ":langs :file (" (pr-str raw-file) ") is a directory, not an EDN file.")
                           "Point :langs :file to a file such as \"langs.edn\".")
              {:file "langs.edn" :data {}})

          (not (fs/exists? target))
          (do (diag/error! nil (str ":langs :file " (pr-str s) " does not exist.")
                           (str "Create " s " (e.g. [:en :zh-Hant]), or remove :langs :file from site.edn."))
              {:file s :data {}})

          :else
          {:file s
           :data (parse-langs-edn! s (read-edn-file target))}))
      (let [default-f (fs/path site-dir "langs.edn")]
        (cond
          (not (fs/exists? default-f))
          {:file "langs.edn" :data {}}

          (fs/directory? default-f)
          (do (diag/error! "langs.edn" "langs.edn is a directory, not an EDN file."
                           "Remove or rename the directory, or set :langs :file in site.edn.")
              {:file "langs.edn" :data {}})

          :else
          {:file "langs.edn"
           :data (parse-langs-edn! "langs.edn" (read-edn-file default-f))})))))

(defn load-config
  "Read site config from `site-dir`, deep-merge over defaults, `langs.edn`,
  `site.edn` and `overrides`, normalize and validate. Emits diagnostics; the
  caller decides when to raise."
  ([site-dir] (load-config site-dir nil nil))
  ([site-dir config-file overrides]
   (let [site-dir  (fs/normalize (fs/absolutize (or site-dir ".")))
         cfg-file  (fs/path site-dir (or config-file "site.edn"))
         from-file (read-edn-file cfg-file)]
     (when-not from-file
       (diag/warn! (str cfg-file) "no site config found; using built-in defaults."))
     ;; D-P4-16: what the site wrote, before defaults or CLI overrides
     (check-keys! from-file)
     (let [{langs-rel-file :file l-file :data} (load-langs-file! site-dir from-file overrides)
           bad-site-langs?   (and (map? from-file) (some? (:langs from-file)) (not (map? (:langs from-file))))
           l-file            (if bad-site-langs? {} l-file)
           l-site            (when (and (map? from-file) (map? (:langs from-file))) (:langs from-file))
           l-cli             (when (and (map? overrides) (map? (:langs overrides))) (:langs overrides))
           l-user            (u/deep-merge l-file (or l-site {}) (or l-cli {}))
           raw-enabled       (:enabled l-user)
           explicit-default  (:default l-user)
           explicit-priority (or (:priority l-cli)
                                 (:priority l-site)
                                 (when-not (some? (:enabled l-site)) (:priority l-file)))]
       ;; `or {}` because deep-merge lets an explicit nil win — an absent source
       ;; must contribute nothing, not blank the defaults.
       (-> (u/deep-merge defaults
                         (if (seq l-file) {:langs l-file} {})
                         (or from-file {})
                         (or overrides {}))
           check-shapes!
           (update :langs normalize-langs {:has-enabled?      (some? raw-enabled)
                                           :raw-enabled       raw-enabled
                                           :explicit-default  explicit-default
                                           :explicit-priority explicit-priority
                                           :langs-file        langs-rel-file})
           (assoc :clogem/site-dir    (str site-dir)
                  :clogem/config-file (str cfg-file)
                  :clogem/version     (generator-version)
                  ;; P4-D.3 item 1: a :build :out written in site.edn must stay
                  ;; in the site; the default "dist" merged in from `defaults`
                  ;; is not one (P4-D.4 item 3: `dist -> /var/www/site`)
                  :clogem/out-from-cli? (some? (get-in overrides [:build :out]))
                  :clogem/out-from-file? (some? (get-in from-file [:build :out])))
           validate!)))))

;; ---------------------------------------------------------------------------
;; Derived accessors

(defn site-dir      [cfg] (fs/path (or (:clogem/site-dir cfg) ".")))
(defn content-dir   [cfg] (fs/path (site-dir cfg) (or (get-in cfg [:content :dir]) "content")))
(defn assets-dir    [cfg] (fs/path (site-dir cfg) (get-in cfg [:content :assets-dir])))
(defn strings-dir   [cfg] (fs/path (site-dir cfg) (get-in cfg [:i18n :strings-dir])))
(defn permalinks-file [cfg] (fs/path (site-dir cfg) (get-in cfg [:content :permalinks-file])))
(defn langs-file    [cfg] (fs/path (site-dir cfg) (or (u/blank->nil (get-in cfg [:langs :file])) "langs.edn")))
(defn out-dir       [cfg] (fs/path (site-dir cfg) (get-in cfg [:build :out])))

(defn- safe-real-str
  [p]
  (try
    (str (real-path p))
    (catch Exception _
      (str (fs/normalize (fs/absolutize p))))))

(defn flat-content?
  "True when `(content-dir cfg)` resolves to `(site-dir cfg)` itself (e.g. `:content {:dir \".\"}`)."
  [cfg]
  (= (safe-real-str (content-dir cfg))
     (safe-real-str (site-dir cfg))))

(defn site-rel
  "`p` as the site author would name it: relative to the site directory,
  with `/` separators, when it is inside it (`content/01.Guide/a.md`), `\".\"`
  when `p` is the site directory itself, else as it is. An edit link's path
  (Task E2) and a git log key are this. Only where `\\` is the separator is
  it replaced: on POSIX it is a name's own character (P4-E2.1)."
  [cfg p]
  (let [site (fs/normalize (fs/absolutize (site-dir cfg)))
        p    (fs/normalize (fs/absolutize p))]
    (cond
      (= (str p) (str site))
      "."

      (str/starts-with? (str p) (str site java.io.File/separator))
      (cond-> (str (fs/relativize site p))
        (= "\\" java.io.File/separator) (str/replace "\\" "/"))

      :else
      (str p))))

(defn static-dir
  "§11.3 item 15: the directory whose files are copied as they are to the
  root of the output directory, or nil — the default, and what a bad
  `:content :static-dir` is repaired to (`check-static-dir!`)."
  [cfg]
  (some->> (get-in cfg [:content :static-dir]) u/blank->nil (fs/path (site-dir cfg))))

(defn out-owned?
  "Did a build mark the directory `out` as its own: does it hold
  `out-marker`? Nothing else counts (P4-D.4 item 3: D.3 also adopted any
  directory with a `clogem/` and an `index.html`, so `bb clean --out` on
  a git deploy clone deleted its `.git`)."
  [out]
  (fs/regular-file? (fs/path out out-marker) {:nofollow-links true}))

(defn mark-out-dir!
  "Create `out` if need be and write `out-marker` into it, once."
  [out]
  (fs/create-dirs out)
  (let [m (fs/path out out-marker)]
    (when-not (fs/exists? m {:nofollow-links true})
      (spit (fs/file m) "This directory is clogem-press's build output: `bb build` rewrites it and `bb clean` deletes it.\n"))))

(defn lang-keys     [cfg] (get-in cfg [:langs :priority]))
(defn default-lang  [cfg] (get-in cfg [:langs :default]))
(defn locale        [cfg lang] (get-in cfg [:langs :locales lang]))
(defn html-lang     [cfg lang] (or (:html-lang (locale cfg lang)) (name lang)))

(defn og-locale     [cfg lang] (:og (locale cfg lang)))

(defn fallback-chain
  "The languages a lookup for `lang` tries, in order (§6.5, D-P3-7): `lang`
  itself, then `:i18n :fallback` with `:site-default` resolved to `:langs
  :default`. Distinct, so a chain never asks the same language twice."
  [cfg lang]
  (vec (distinct
        (cons lang
              (map #(if (= :site-default %) (default-lang cfg) %)
                   (or (get-in cfg [:i18n :fallback]) default-fallback))))))

(defn lang-for-suffix
  "Canonical language keyword for a filename suffix, matched case-insensitively
  over the configured set (§6.1). nil when the suffix is not a configured code."
  [cfg suffix]
  (when (some? suffix)
    (get-in cfg [:langs :by-lower (u/lower (str suffix))])))

(defn disabled-lang-for-suffix
  "Canonical language keyword for a filename suffix naming a locale omitted from
  `:langs :enabled` / `langs.edn`, matched case-insensitively. nil when `:enabled`
  is not active or the suffix is not an omitted locale."
  [cfg suffix]
  (when (some? suffix)
    (get-in cfg [:langs :disabled-by-lower (u/lower (str suffix))])))

(defn write-front-matter?
  [cfg]
  (boolean (get-in cfg [:content :write-front-matter])))

(defn site-url-root
  "`:site :url` without a trailing slash, or nil when it is blank. Every
  absolute URL (canonical, hreflang, sitemap, feeds, robots.txt — D-P3-1) is
  this plus a base-inclusive path; nil means emit none of them."
  [cfg]
  (some-> (get-in cfg [:site :url]) str str/trim u/blank->nil (str/replace #"/+$" "")))

(defn site-host
  "The host of `:site :url`, lower-cased, without userinfo or port — what
  the analytics loader compares `location.hostname` with — or nil. Read
  with `java.net.URL`: `java.net.URI` has no host for an IDN, and
  `java.net.IDN` is not in babashka 1.13.219, so an IDN stays Unicode
  here and the loader punycodes both sides."
  [cfg]
  (when-let [root (site-url-root cfg)]
    (try (some-> (.getHost (java.net.URL. root)) u/blank->nil u/lower)
         (catch Exception _ nil))))

(defn analytics
  "The `:analytics` map when this build loads a provider — one other than
  :none, outside `bb dev` (`:clogem/dev?`) — else nil (§11.3 item 14)."
  [cfg]
  (let [a (:analytics cfg)]
    (when (and (map? a) (contains? (disj analytics-providers :none) (:provider a))
               (not (:clogem/dev? cfg)))
      a)))

(defn cross-language?
  "Task G (§11.3 item 17, D-P4-17): does this site offer the per-reader
  \"Search all languages\" checkbox? Only a Pagefind site with
  `:search {:cross-language true}` — `--no-search` (`:provider :none`)
  turns it off with everything else search does."
  [cfg]
  (and (= :pagefind (get-in cfg [:search :provider]))
       (true? (get-in cfg [:search :cross-language]))))

(defn body-bg-images
  "P4-E1a: the `:theme :body-bg-img` images, a non-empty vector of
  `image-value`s, or nil when there is no background image."
  [cfg]
  (let [v (get-in cfg [:theme :body-bg-img])]
    (when (and (vector? v) (seq v)) v)))

(defn html-module
  "P4-E1b: an htmlModules slot's value as `check-html-modules!` left it — a
  string or a per-language map — or nil."
  [cfg slot]
  (get-in cfg [:theme :html-modules slot]))

(defn show-mode
  "P4-E1b: where `:page-t` or `:page-b` shows — :all (the default),
  :article or :custom (vdoing's pageTshowMode, pageBshowMode)."
  [cfg slot]
  (or (get-in cfg [:theme :html-modules (show-mode-keys slot)]) :all))

(defn module-set?
  "P4-E1b: does `slot` hold any HTML — a non-blank string, or a map with a
  non-blank value? (A page in a language whose value is \"\" still renders
  nothing.)"
  [cfg slot]
  (let [v (html-module cfg slot)]
    (boolean (if (map? v)
               (some #(and (string? %) (not (str/blank? %))) (vals v))
               (and (string? v) (not (str/blank? v)))))))

(defn windows?
  "P4-E1b: is either window set? Only then js/window.js ships."
  [cfg]
  (or (module-set? cfg :window-lb) (module-set? cfg :window-rb)))

(defn identity-css?
  "P4-E1a: does this site ship and link css/identity.css — the opt-in
  identity rules? Only while something on its pages needs them: a blogger
  card, social links, a background image, or (P4-E1b) an htmlModules slot
  other than :head-extra, which is never wrapped."
  [cfg]
  (boolean (or (map? (get-in cfg [:theme :blogger]))
               (seq (get-in cfg [:theme :social :icons]))
               (body-bg-images cfg)
               (some #(module-set? cfg %) (remove #{:head-extra} module-slots)))))

(defn edit-link
  "`:content :edit-link` as `check-edit-link!` left it — {:url :branch :dir}
  — or nil: the edit link is off (Task E2)."
  [cfg]
  (let [e (get-in cfg [:content :edit-link])]
    (when (and (map? e) (string? (:url e))) e)))

(defn history-link
  "`:content :history-link` as `check-history-link!` left it — {:url :branch :dir}
  — or nil: the history link is off."
  [cfg]
  (let [h (get-in cfg [:content :history-link])]
    (when (and (map? h) (string? (:url h))) h)))

(defn last-updated?
  "`:theme :last-updated`: show each article's last commit date (Task E2)."
  [cfg]
  (true? (get-in cfg [:theme :last-updated])))

(defn update-bar
  "`:theme :update-bar` as `check-update-bar!` left it: {:show-to-article
  bool, :more-article site-path-or-URL?}; on by default (D-P4-13)."
  [cfg]
  (let [u (get-in cfg [:theme :update-bar])]
    (merge {:show-to-article true} (when (map? u) u))))

(defn repo-url
  "`:theme :repo` as a URL (`repo->url`), or nil (Task E2)."
  [cfg]
  (repo->url (get-in cfg [:theme :repo])))

(defn absolute-url
  "The absolute URL of a base-inclusive site path, percent-encoded per
  segment (D-P2-3), or nil when `:site :url` is blank (D-P3-1)."
  [cfg path]
  (when-let [root (site-url-root cfg)]
    (str root (u/url-encode-path path))))

(defn base-path
  "Site base path, e.g. \"/\" for a user site or \"/clogem-press/\" for a project
  site. Prefixed onto every emitted URL, which encodes it.

  Decoded here, once (P4-D.2 item 10): `\"/%E6%96%87/\"` and `\"/文/\"`
  are one base. Written percent-encoded, it used to be encoded again in
  every link, the dev redirect and the printed URL."
  [cfg]
  (u/clean-url (u/percent-decode (or (get-in cfg [:site :base]) "/"))))

(defn table-opts
  "Effective site-wide table layout options `{:overflow :scroll|:fit,
  :sticky-columns n}`. `:theme :tables` (when present) merges over
  `:markdown :tables`. When `:overflow` is `:fit`, effective `:sticky-columns`
  is always `0`."
  [cfg]
  (let [md-t (merge table-defaults
                    (when (map? (get-in cfg [:markdown :tables]))
                      (select-keys (get-in cfg [:markdown :tables]) [:overflow :sticky-columns])))
        th-t (when (map? (get-in cfg [:theme :tables]))
               (into {} (remove (comp nil? val))
                     (select-keys (get-in cfg [:theme :tables]) [:overflow :sticky-columns])))
        eff  (merge md-t th-t)
        ov   (if (contains? table-overflows (:overflow eff)) (:overflow eff) :scroll)
        sc   (let [n (:sticky-columns eff)]
               (if (and (= :scroll ov) (integer? n) (<= 0 n max-sticky-columns)) n 0))]
    {:overflow ov :sticky-columns sc}))

(defn- coerce-table-overflow
  [v]
  (let [s (cond
            (and (keyword? v) (nil? (namespace v))) (u/lower (name v))
            (string? v) (u/lower (str/trim v))
            :else nil)]
    (case s
      "scroll" :scroll
      "fit"    :fit
      nil)))

(def ^:private fm-table-keys
  #{:overflow "overflow" :sticky-columns "sticky-columns" :stickyColumns "stickyColumns"})

(defn resolve-page-tables
  "Effective `{:overflow :scroll|:fit, :sticky-columns n}` for a page whose
  front-matter map is `fm`, merging any `tables:` override over `(table-opts cfg)`.
  Calls `(warn! msg)` when provided on invalid front-matter values."
  [cfg fm & [warn!]]
  (let [base  (table-opts cfg)
        warn! (or warn! (fn [_] nil))
        raw   (when (map? fm)
                (if (contains? fm :tables) (:tables fm) (get fm "tables")))]
    (cond
      (nil? raw)
      base

      (or (string? raw) (keyword? raw))
      (if-let [ov (coerce-table-overflow raw)]
        {:overflow       ov
         :sticky-columns (if (= :fit ov) 0 (:sticky-columns base))}
        (do (warn! (str "front matter tables: " (pr-str raw)
                        " must be \"scroll\", \"fit\", or a map {overflow, sticky-columns}; it is ignored."))
            base))

      (map? raw)
      (do
        (doseq [k (sort-by str (keys raw))
                :when (not (contains? fm-table-keys k))]
          (warn! (str "front matter tables: unknown option " (pr-str k)
                      " is ignored (expected overflow and/or sticky-columns).")))
        (let [has-ov? (or (contains? raw :overflow) (contains? raw "overflow"))
              raw-ov  (if (contains? raw :overflow) (:overflow raw) (get raw "overflow"))
              ov      (cond
                        (or (not has-ov?) (nil? raw-ov)) (:overflow base)
                        (coerce-table-overflow raw-ov)   (coerce-table-overflow raw-ov)
                        :else
                        (do (warn! (str "front matter tables.overflow: " (pr-str raw-ov)
                                        " must be \"scroll\" or \"fit\"; it is ignored."))
                            (:overflow base)))
              sc-keys [:sticky-columns "sticky-columns" :stickyColumns "stickyColumns"]
              has-sc? (boolean (some #(contains? raw %) sc-keys))
              raw-sc  (some #(when (contains? raw %) (get raw %)) sc-keys)
              sc      (cond
                        (or (not has-sc?) (nil? raw-sc)) (:sticky-columns base)
                        (and (integer? raw-sc) (<= 0 raw-sc max-sticky-columns)) raw-sc
                        :else
                        (do (warn! (str "front matter tables.sticky-columns: " (pr-str raw-sc)
                                        " must be an integer from 0 to " max-sticky-columns "; it is ignored."))
                            (:sticky-columns base)))]
          {:overflow       ov
           :sticky-columns (if (= :fit ov) 0 sc)}))

      :else
      (do (warn! (str "front matter tables: " (pr-str raw)
                      " must be \"scroll\", \"fit\", or a map {overflow, sticky-columns}; it is ignored."))
          base))))

(defn sticky-line-numbers?
  "Effective site-wide `:sticky-line-numbers` boolean (`:theme :sticky-line-numbers`
  overrides `:highlight :sticky-line-numbers` when set)."
  [cfg]
  (let [th (get-in cfg [:theme :sticky-line-numbers])]
    (if (boolean? th)
      th
      (boolean (get-in cfg [:highlight :sticky-line-numbers])))))

(defn resolve-page-sticky-line-numbers
  "Effective `:sticky-line-numbers` boolean for a page with front-matter map
  `fm`, supporting top-level `sticky-line-numbers:` / `stickyLineNumbers:` and
  nested `highlight: {sticky-line-numbers: ...}` over `(sticky-line-numbers? cfg)`."
  [cfg fm & [warn!]]
  (let [base    (sticky-line-numbers? cfg)
        warn!   (or warn! (fn [_] nil))
        ln-keys [:sticky-line-numbers "sticky-line-numbers" :stickyLineNumbers "stickyLineNumbers"]
        pick    (fn [m label]
                  (when (map? m)
                    (when-let [k (first (filter #(contains? m %) ln-keys))]
                      (let [v (get m k)]
                        (cond
                          (nil? v)     nil
                          (boolean? v) {:val v}
                          :else
                          (do (warn! (str "front matter " label ": " (pr-str v)
                                          " must be true or false; it is ignored."))
                              nil))))))
        top     (pick fm "sticky-line-numbers")
        hl-sub  (when (map? fm)
                  (let [h (if (contains? fm :highlight) (:highlight fm) (get fm "highlight"))]
                    (pick h "highlight.sticky-line-numbers")))]
    (cond
      top    (:val top)
      hl-sub (:val hl-sub)
      :else  base)))

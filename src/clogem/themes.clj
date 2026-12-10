;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.themes
  "Configurable multi-theme preset registry, user `:custom-themes` validation,
  and bottom-left theme picker descriptors (`:theme {:preset ... :presets ...
  :custom-themes [...]}` in `site.edn`).

  Ships seven built-in visual presets in canonical order:
    1. `:default`   — Classic vdoing emerald & card layout
    2. `:porcelain` — Pure white minimal & restrained hairlines
    3. `:bento`     — Rounded floating cards & soft elevation
    4. `:washi`     — Dark contrasting topbar & wave-paper texture
    5. `:gazette`   — Warm newsprint, editorial serif & hairline rules
    6. `:atelier`   — Warm alabaster, Oxford navy bar & serif headings
    7. `:monograph` — Book serif, oldstyle numerals & section rules

  User-authored custom themes (`:custom-themes [{:id :nord-ink :css \"themes/nord-ink.css\" ...}]`)
  are validated for slug grammar, non-collision with built-in IDs, and strict
  containment inside `site-dir`, then fingerprinted and exported under
  `<out>/clogem/themes/<id>.css`."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.i18n :as i18n]
            [clogem.util :as u])
  (:import [java.io File]
           [java.nio.file Path]))

;; ---------------------------------------------------------------------------
;; Built-in preset registry

(def builtin-presets
  "The seven built-in theme presets in canonical display order."
  [{:id      "default"
    :label   {:en "Classic" :zh-Hans "经典原版" :zh-Hant "經典原版"}
    :desc    {:en      "Classic vdoing emerald & card layout"
              :zh-Hans "经典翠绿与卡片层次"
              :zh-Hant "經典翠綠與卡片層次"}
    :swatch  "#1a7350"
    :surface "#f4f5f7"
    :custom? false}
   {:id      "porcelain"
    :label   {:en "Porcelain" :zh-Hans "素瓷纯白" :zh-Hant "素瓷純白"}
    :desc    {:en      "Pure white minimal & restrained hairlines"
              :zh-Hans "纯白素净 · 克制细线"
              :zh-Hant "純白素淨 · 克制細線"}
    :swatch  "#124f8f"
    :surface "#ffffff"
    :custom? false}
   {:id      "bento"
    :label   {:en "Elevated Bento" :zh-Hans "悬浮秩序" :zh-Hant "懸浮秩序"}
    :desc    {:en      "Rounded floating cards & soft elevation"
              :zh-Hans "圆角悬浮 · 阴影秩序"
              :zh-Hant "圓角懸浮 · 陰影秩序"}
    :swatch  "#2563eb"
    :surface "#f1f5f9"
    :custom? false}
   {:id      "washi"
    :label   {:en "Charcoal & Washi" :zh-Hans "撞色和纸" :zh-Hant "撞色和紙"}
    :desc    {:en      "Dark contrasting topbar & wave-paper texture"
              :zh-Hans "顶栏撞色 · 和纸肌理"
              :zh-Hant "頂欄撞色 · 和紙肌理"}
    :swatch  "#292b2f"
    :surface "#f2f1ed"
    :custom? false}
   {:id      "gazette"
    :label   {:en "Broadsheet Gazette" :zh-Hans "报刊印艺" :zh-Hant "報刊印藝"}
    :desc    {:en      "Warm newsprint, editorial serif & hairline rules"
              :zh-Hans "暖色报刊 · 衬线分割"
              :zh-Hant "暖色報刊 · 襯線分割"}
    :swatch  "#b53816"
    :surface "#faf8f4"
    :custom? false}
   {:id      "atelier"
    :label   {:en "Scholarly Atelier" :zh-Hans "温润学府" :zh-Hant "溫潤學府"}
    :desc    {:en      "Warm alabaster, Oxford navy bar & serif headings"
              :zh-Hans "温润象牙 · 学院藏青"
              :zh-Hant "溫潤象牙 · 學院藏青"}
    :swatch  "#2b4a8b"
    :surface "#fafaf7"
    :custom? false}
   {:id      "monograph"
    :label   {:en "Classic Monograph" :zh-Hans "经典学术" :zh-Hant "經典學術"}
    :desc    {:en      "Book serif, oldstyle numerals & section rules"
              :zh-Hans "古典专著 · 学术横线"
              :zh-Hant "古典專著 · 學術橫線"}
    :swatch  "#2874a6"
    :surface "#ffffff"
    :custom? false}])

(def builtin-ids
  "Ordered vector of built-in preset IDs."
  (mapv :id builtin-presets))

(def builtin-id-set
  "Set of built-in preset IDs."
  (set builtin-ids))

(def builtin-by-id
  "Map of `{id-str -> preset-descriptor}` for built-in presets."
  (into {} (map (juxt :id identity)) builtin-presets))

;; ---------------------------------------------------------------------------
;; Low-level validators & path containment

(def ^:private id-re
  #"^[a-z0-9][a-z0-9-]*$")

(def ^:private hex-color-re
  #"^#(?:[0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")

(def ^:private default-custom-swatch "#475569")
(def ^:private default-custom-surface "#f8fafc")

(defn- coerce-id
  "Convert an unnamespaced keyword or string theme ID into a trimmed string,
  or nil when `x` is neither."
  [x]
  (cond
    (and (keyword? x) (nil? (namespace x))) (name x)
    (string? x) (str/trim x)
    :else nil))

(defn- normalize-preset-id
  "Normalize `x` as a theme ID, accepting `:classic` / `\"classic\"` as an alias
  for the built-in `:default` (\"Classic\") preset."
  [x]
  (let [s (coerce-id x)]
    (if (= "classic" s) "default" s)))

(defn- localized-str?
  "True when `v` is a non-blank string or a non-empty map of keyword -> string."
  [v]
  (or (and (string? v) (not (str/blank? v)))
      (and (map? v)
           (seq v)
           (every? (fn [[k s]] (and (keyword? k) (string? s))) v))))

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

(defn- lexical-css-rel?
  "True when `s` is a safe relative `.css` path inside `site-dir`."
  [s]
  (and (string? s)
       (not (str/blank? s))
       (str/ends-with? (u/lower s) ".css")
       (not (str/starts-with? s "/"))
       (not (re-find #"[\\:\x00]" s))
       (let [segs (str/split s #"/" -1)]
         (every? #(and (not (str/blank? %))
                       (not (#{"." ".."} %))
                       (not= ".git" (u/lower %)))
                 segs))))

(defn- validate-custom-css
  "Validate `:css` on a `:custom-themes` entry against `cfg`.
  Returns `{:ok {:css-rel raw :source-path real-path}}` or `{:error msg}`."
  [cfg raw]
  (cond
    (not (and (string? raw) (not (str/blank? raw))))
    {:error (str ":css is " (pr-str raw)
                 ", but it must be a relative `.css` file path inside the site directory (e.g. \"themes/nord-ink.css\").")}

    (not (str/ends-with? (u/lower (str/trim raw)) ".css"))
    {:error (str ":css " (pr-str raw) " must name a `.css` stylesheet file.")}

    (not (lexical-css-rel? raw))
    {:error (str ":css " (pr-str raw)
                 " must be a safe relative `.css` path inside the site directory (no `..`, leading `/`, `\\`, `:`, or `.git`).")}

    (nil? (:clogem/site-dir cfg))
    {:error (str ":css " (pr-str raw) " cannot be resolved without a configured site directory.")}

    :else
    (let [site-dir (normal-abs (config/site-dir cfg))
          cand     (normal-abs (fs/path site-dir raw))
          git-d    (normal-abs (fs/path site-dir ".git"))
          out-d    (normal-abs (config/out-dir cfg))]
      (cond
        (not (same-or-under-ci? site-dir cand))
        {:error (str ":css " (pr-str raw) " resolves outside the site directory.")}

        (overlaps-ci? cand git-d)
        {:error (str ":css " (pr-str raw) " overlaps `.git/`.")}

        (overlaps-ci? cand out-d)
        {:error (str ":css " (pr-str raw) " overlaps the build output directory `" (config/site-rel cfg out-d) "`.")}

        (not (fs/exists? cand))
        {:error (str ":css " (pr-str raw) " does not exist.")}

        :else
        (let [site-real (try (fs/real-path site-dir) (catch Exception _ nil))
              cand-real (try (fs/real-path cand) (catch Exception _ nil))
              out-real  (when (fs/exists? out-d)
                          (try (fs/real-path out-d) (catch Exception _ nil)))]
          (cond
            (or (nil? site-real) (nil? cand-real)
                (not (strictly-within-real? site-real cand-real)))
            {:error (str ":css " (pr-str raw)
                         " resolves outside the site directory or into `.git` via a symbolic link.")}

            (and out-real (overlaps-ci? cand-real out-real))
            {:error (str ":css " (pr-str raw) " resolves into the build output directory.")}

            (not (fs/regular-file? cand-real))
            {:error (str ":css " (pr-str raw) " exists, but is not a regular file.")}

            :else
            {:ok {:css-rel     raw
                  :source-path cand-real}}))))))

(defn- default-label-for-id
  [id-str]
  (->> (str/split id-str #"-+")
       (remove str/blank?)
       (map str/capitalize)
       (str/join " ")))

(defn- analyze-custom-themes
  "Validate `[:theme :custom-themes]`, returning `{:custom [...] :by-id {...} :errors [[msg hint] ...]}`."
  [cfg]
  (let [raw (get-in cfg [:theme :custom-themes])]
    (cond
      (nil? raw)
      {:custom [] :by-id {} :errors []}

      (not (vector? raw))
      {:custom []
       :by-id  {}
       :errors [[(str ":theme :custom-themes is " (pr-str raw)
                      ", but it must be a vector of theme maps.")
                 "For example: [{:id :nord-ink :css \"themes/nord-ink.css\" :label \"Nord Ink\"}]."]]}

      :else
      (reduce-kv
       (fn [{:keys [custom by-id seen-ids errors]} idx item]
         (let [where (str ":theme :custom-themes[" idx "]")]
           (if-not (map? item)
             {:custom   custom
              :by-id    by-id
              :seen-ids seen-ids
              :errors   (conj errors [(str where " is " (pr-str item) ", but each entry must be a map.")
                                      nil])}
             (let [errs     (volatile! [])
                   add-err! (fn [m & [h]] (vswap! errs conj [(str where ": " m) h]))
                   raw-id   (:id item)
                   id-str   (coerce-id raw-id)
                   valid-id? (and (some? id-str) (boolean (re-matches id-re id-str)))
                   _        (cond
                              (not (contains? item :id))
                              (add-err! "missing required `:id` (e.g. `:nord-ink`).")

                              (not valid-id?)
                              (add-err! (str ":id is " (pr-str raw-id)
                                             ", but it must match `^[a-z0-9][a-z0-9-]*$` (e.g. `:nord-ink`)."))

                              (or (contains? builtin-id-set id-str) (= "classic" id-str))
                              (add-err! (str ":id " (pr-str raw-id)
                                             " collides with built-in theme preset `:" (if (= "classic" id-str) "default" id-str) "`.")
                                        (str "Built-in presets are: "
                                             (str/join ", " (map #(str ":" %) builtin-ids)) "."))

                              (contains? seen-ids id-str)
                              (add-err! (str "duplicate custom theme :id " (pr-str raw-id) ".")))
                   css-res  (validate-custom-css cfg (:css item))
                   _        (when-let [e (:error css-res)] (add-err! e))
                   lbl      (:label item)
                   _        (when (and (some? lbl) (not (localized-str? lbl)))
                              (add-err! (str ":label is " (pr-str lbl)
                                             ", but it must be a non-blank string or a language map.")))
                   desc     (:desc item)
                   _        (when (and (some? desc)
                                       (not (or (string? desc)
                                                (and (map? desc)
                                                     (every? (fn [[k s]] (and (keyword? k) (string? s))) desc)))))
                              (add-err! (str ":desc is " (pr-str desc)
                                             ", but it must be a string or a language map.")))
                   sw       (:swatch item)
                   _        (when (and (some? sw)
                                       (not (and (string? sw) (re-matches hex-color-re (str/trim sw)))))
                              (add-err! (str ":swatch is " (pr-str sw)
                                             ", but it must be a hex colour such as \"#5e81ac\".")))
                   surf     (:surface item)
                   _        (when (and (some? surf)
                                       (not (and (string? surf) (re-matches hex-color-re (str/trim surf)))))
                              (add-err! (str ":surface is " (pr-str surf)
                                             ", but it must be a hex colour such as \"#f8fafc\".")))
                   item-errs @errs]
               (if (seq item-errs)
                 {:custom   custom
                  :by-id    by-id
                  :seen-ids (cond-> seen-ids valid-id? (conj id-str))
                  :errors   (into errors item-errs)}
                 (let [{:keys [css-rel source-path]} (:ok css-res)
                       entry {:id          id-str
                              :label       (or lbl (default-label-for-id id-str))
                              :desc        desc
                              :swatch      (if sw (str/trim sw) default-custom-swatch)
                              :surface     (if surf (str/trim surf) default-custom-surface)
                              :custom?     true
                              :css-rel     css-rel
                              :asset-rel   (str "themes/" id-str ".css")
                              :source-path source-path}]
                   {:custom   (conj custom entry)
                    :by-id    (assoc by-id id-str entry)
                    :seen-ids (conj seen-ids id-str)
                    :errors   errors}))))))
       {:custom [] :by-id {} :seen-ids #{} :errors []}
       raw))))

(defn analyze
  "Analyze and normalize `:theme` `:preset`, `:presets`, and `:custom-themes`
  for `cfg` without emitting diagnostics.
  Returns `{:active id-str :selectable [desc ...] :custom [desc ...] :errors [[msg hint] ...]}`."
  [cfg]
  (let [{:keys [custom by-id errors]} (analyze-custom-themes cfg)
        all-order  (into builtin-presets custom)
        all-ids    (mapv :id all-order)
        all-by-id  (merge builtin-by-id by-id)
        avail-hint (str "Available themes: " (str/join ", " (map #(str ":" %) all-ids)) ".")
        errs       (volatile! errors)
        add-err!   (fn [msg & [hint]] (vswap! errs conj [msg hint]))
        ;; 1. Validate explicit :theme :preset (if supplied)
        raw-preset (get-in cfg [:theme :preset])
        explicit-active
        (when (some? raw-preset)
          (let [s (normalize-preset-id raw-preset)]
            (if (and s (contains? all-by-id s))
              s
              (let [near (when (and s (not (str/blank? s))) (u/closest s all-ids))]
                (add-err! (str ":theme :preset is " (pr-str raw-preset)
                               ", which is not a known theme preset or custom theme.")
                          (str (when near (str "Did you mean :" near "? "))
                               avail-hint
                               " Falling back to :default so the rest of the report is readable, "
                               "but the build will not run."))
                nil))))
        ;; 2. Validate :theme :presets (ordered selectable list)
        raw-presets (get-in cfg [:theme :presets])
        parsed-presets
        (cond
          (nil? raw-presets)
          nil

          (or (= :all raw-presets) (= "all" raw-presets))
          all-ids

          (vector? raw-presets)
          (if (empty? raw-presets)
            (do (add-err! ":theme :presets is [], but it must list at least one theme ID (or omit :presets)."
                          avail-hint)
                nil)
            (let [picked (reduce (fn [acc x]
                                   (let [s (normalize-preset-id x)]
                                     (if (and s (contains? all-by-id s))
                                       (conj acc s)
                                       (let [near (when (and s (not (str/blank? s))) (u/closest s all-ids))]
                                         (add-err! (str ":theme :presets contains unknown theme " (pr-str x) ".")
                                                   (str (when near (str "Did you mean :" near "? "))
                                                        avail-hint))
                                         acc))))
                                 []
                                 raw-presets)
                  dedup  (vec (distinct picked))]
              (when (seq dedup) dedup)))

          :else
          (do (add-err! (str ":theme :presets is " (pr-str raw-presets)
                             ", but it must be :all or a vector of theme IDs, e.g. [:default :porcelain :washi].")
                        avail-hint)
              nil))
        ;; 3. Resolve active default preset & exact configured order
        active-id      (or explicit-active (first parsed-presets) "default")
        _              (when (and explicit-active
                                  (vector? raw-presets)
                                  (seq parsed-presets)
                                  (not (some #{explicit-active} parsed-presets)))
                         (add-err! (str ":theme :preset " (pr-str raw-preset)
                                        " is not listed in :theme :presets " (pr-str raw-presets) ".")
                                   (str "Include :" explicit-active
                                        " in :theme :presets at the position where you want it shown, "
                                        "or set :theme :preset to one of "
                                        (pr-str (mapv keyword parsed-presets)) ".")))
        selectable-ids (or parsed-presets [active-id])]
    {:active     active-id
     :selectable (mapv all-by-id selectable-ids)
     :custom     custom
     :errors     @errs}))

;; ---------------------------------------------------------------------------
;; Public API

(defn check!
  "Validate `:theme` (`:preset`, `:presets`, `:custom-themes`) on `cfg`,
  emitting `diag/error!` for every violation. Wired into `clogem.cli/analyse`."
  [cfg]
  (let [cfg-file (:clogem/config-file cfg)
        res      (analyze cfg)]
    (doseq [[msg hint] (:errors res)]
      (if hint
        (diag/error! cfg-file msg hint)
        (diag/error! cfg-file msg)))
    res))

(defn active-preset
  "Active default theme ID string for `cfg` (e.g. `\"default\"` or `\"porcelain\"`)."
  [cfg]
  (:active (analyze cfg)))

(defn selectable
  "Ordered vector of normalized selectable theme descriptors for `cfg`."
  [cfg]
  (:selectable (analyze cfg)))

(defn custom-themes
  "Vector of valid normalized `:custom-themes` descriptors for `cfg`."
  [cfg]
  (:custom (analyze cfg)))

(defn switcher?
  "Does `cfg` enable the interactive bottom-left theme picker (`>= 2` themes)?"
  [cfg]
  (>= (count (selectable cfg)) 2))

(defn themes-css?
  "Should `css/themes.css` and `<html data-theme=\"...\">` be emitted for `cfg`?"
  [cfg]
  (let [{:keys [active selectable custom]} (analyze cfg)]
    (boolean (or (not= "default" active)
                 (>= (count selectable) 2)
                 (seq custom)))))

(defn custom-css-files
  "Vector of `{:id :asset-rel :source-path}` for every valid custom theme
  stylesheet `cfg` declares, exported under `<out>/clogem/themes/<id>.css`."
  [cfg]
  (mapv #(select-keys % [:id :asset-rel :source-path]) (custom-themes cfg)))

(defn watch-files
  "Safe filesystem `Path`s `bb dev` should watch for live custom-theme CSS
  edits, even before a missing file is created."
  [cfg]
  (let [raw (get-in cfg [:theme :custom-themes])]
    (if-not (and (vector? raw) (:clogem/site-dir cfg))
      []
      (let [site-dir (normal-abs (config/site-dir cfg))
            git-d    (normal-abs (fs/path site-dir ".git"))
            out-d    (normal-abs (config/out-dir cfg))]
        (vec
         (distinct
          (keep (fn [item]
                  (let [rel (when (map? item) (:css item))]
                    (when (lexical-css-rel? rel)
                      (let [c (normal-abs (fs/path site-dir rel))]
                        (when (and (same-or-under-ci? site-dir c)
                                   (not= (u/lower (str site-dir)) (u/lower (str c)))
                                   (not (overlaps-ci? c git-d))
                                   (not (overlaps-ci? c out-d)))
                          c)))))
                raw)))))))

(defn theme-label
  "Resolve theme descriptor's `:label` in `ctx` (`{:cfg :lang}`)."
  [ctx {:keys [id label]}]
  (or (some-> (i18n/resolve-str ctx label) str str/trim u/blank->nil)
      id))

(defn theme-desc
  "Resolve theme descriptor's `:desc` in `ctx` (`{:cfg :lang}`), or nil."
  [ctx {:keys [desc]}]
  (when (some? desc)
    (u/blank->nil (str/trim (str (i18n/resolve-str ctx desc))))))

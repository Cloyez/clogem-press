;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.theme.indexes
  "The three index systems — `/categories/`, `/tags/`, `/archives/` — rendered
  per language (DESIGN.md §5.2 step 3, §6.8, D-P2-2, D-P2-3).

  Every list here is built from article ids in the model, so an article appears
  exactly once per index by construction (§6.8: dedupe by identity is
  structural, not cosmetic). Row titles and targets follow §6.8: the reader's
  own language variant when the article has one, else the primary with the
  fallback notice. Row ORDER comes from the model and is identical in every
  language.

  vdoing computes categories/tags client-side in Vue; these are plain HTML —
  one static page per category, tag and pagination step, no query strings."
  (:require [clogem.i18n :as i18n]
            [clogem.theme.identity :as identity]
            [clogem.theme.layout :as layout]))

;; ---------------------------------------------------------------------------
;; Bars

(defn- bar
  "The filter bar of vdoing's CategoriesBar/TagsBar: every name with its count,
  the current one marked. `href-for` maps a raw name to a site URI. \"All\"
  links to the overview, which lists EVERY article (§11.2 item 20), so it
  counts every article — not just those the index holds (item 28)."
  [ctx index href-for current label-for]
  (into [:ul.clogem-bar]
        (cons
         [:li {:class (when (nil? current) "is-active")}
          [:a {:href (layout/href ctx (:root-uri ctx))} (i18n/tr ctx :index/all)]
          [:span.clogem-bar__count (count (get-in ctx [:model :posts]))]]
         (for [[k ids] index]
           [:li {:class (when (= k current) "is-active")}
            [:a {:href (layout/href ctx (href-for k))} (label-for k)]
            [:span.clogem-bar__count (count ids)]]))))

(defn- listing
  "Rows for `ids`, or the empty notice."
  [ctx ids]
  (if (seq ids)
    (into [:ul.clogem-list] (map #(layout/article-row ctx (get-in ctx [:model :articles %])) ids))
    [:p.clogem-empty (i18n/tr ctx :index/empty)]))

(defn- user-body
  "A user-authored `@pages/*.md` body renders above the generated list (D-P2-6)."
  [ctx]
  (when-let [b (:page-body ctx)]
    [:div.clogem-content b]))

;; ---------------------------------------------------------------------------
;; Pages

(defn overview
  "`/categories/` or `/tags/` and their `/page/N/` continuations: the bar
  with counts (D-P2-3) when there is anything to filter by, then every
  article, paginated (DESIGN.md §1: \"filterable bars + paginated lists\").
  An empty index renders no bar — an \"All 0\" bar filters nothing."
  [{:keys [index kind ids page total] :as ctx}]
  (let [label-for (if (= kind :categories) #(layout/category-label ctx %) str)]
    (layout/page ctx
                 [:section.clogem-index {:class (str "clogem-index--" (name kind))}
                  [:h1 (:title ctx)]
                  (user-body ctx)
                  (when (seq index) (bar ctx index (:href-for ctx) nil label-for))
                  (listing ctx ids)
                  (layout/pagination ctx page total (:page-url ctx))])))

(defn filtered
  "`/categories/<slug>/`, `/tags/<slug>/` and their `/page/N/` continuations."
  [{:keys [index kind current ids page total] :as ctx}]
  (let [label-for (if (= kind :categories) #(layout/category-label ctx %) str)
        heading   (i18n/tr ctx (if (= kind :categories) :index/category-title :index/tag-title)
                           {:name (label-for current)})]
    ;; the <title> is the heading, not the overview's title (fix 13)
    (layout/page (assoc ctx :title heading)
                 [:section.clogem-index {:class (str "clogem-index--" (name kind))}
                  [:h1 heading]
                  (bar ctx index (:href-for ctx) current label-for)
                  (listing ctx ids)
                  (layout/pagination ctx page total (:page-url ctx))])))

(defn archives
  "`/archives/`: year → month → rows, newest first, no pagination (D-P2-3)."
  [{:keys [archives] :as ctx}]
  (layout/page ctx
               (into [:section.clogem-index.clogem-index--archives
                      ;; P4-E1a: the title badge, chosen by the archive's
                      ;; path without base or language prefix
                      [:h1 (identity/title-badge ctx (get-in ctx [:index-paths :archives])) (:title ctx)]
                      (user-body ctx)]
                     (if (seq archives)
                       (for [[year months] archives]
                         (into [:section.clogem-archive-year [:h2 (str year)]]
                               (for [[month ids] months]
                                 [:section.clogem-archive-month
                                  [:h3 (format "%d-%02d" year month)]
                                  (listing ctx ids)])))
                       [[:p.clogem-empty (i18n/tr ctx :index/empty)]]))))

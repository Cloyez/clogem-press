;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.theme.layout
  "Theme chrome shared by every page: document shell, navbar, language
  switcher, sidebar, article rows, pagination, footer.

  Rule 2 of §6.4 is enforced structurally: chrome language always equals the
  page's content language, and `<html lang>` matches. There is no client-side
  string swapping anywhere in this namespace.

  Every URL emitted here is built from `clogem.config/base-path` (through
  `clogem.model`'s URL helpers), so `render/uri->file` can strip the base
  again — the site's `:base` belongs in every link and in no part of the file
  layout."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [hiccup2.core :as h]
            [clogem.assets :as assets]
            [clogem.code-font :as code-font]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.highlight :as highlight]
            [clogem.i18n :as i18n]
            [clogem.markdown :as markdown]
            [clogem.math :as math]
            [clogem.model :as model]
            [clogem.search :as search]
            [clogem.seo :as seo]
            [clogem.static-pages :as static-pages]
            [clogem.themes :as themes]
            [clogem.theme.icons :as icons]
            [clogem.theme.identity :as identity]
            ;; htmlModules slots; `clogem.theme.modules` never requires this
            ;; namespace, keeping the dependency one-way
            [clogem.theme.modules :as modules]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; URLs

(defn asset-href
  "A FILE under the theme's exported assets (css/js/fonts), base-inclusive
  and with its cache-busting `?v=<fingerprint>` (D-P4-7) — see
  `clogem.assets/href`, which every theme asset URL goes through."
  [ctx path]
  (assets/href (:cfg ctx) path))

(defn search-href
  "A file of the Pagefind bundle, which Pagefind writes to `dist/pagefind/`
  (D-P3-8): base-inclusive, like every other emitted URL. A file (not the
  bundle directory itself, which `<pagefind-config>` takes) carries
  `?v=<pinned Pagefind version>` (D-P4-7): the bundle's UI files are
  Pagefind's, and change exactly when the pin does."
  [ctx file]
  (let [url (u/url-encode-path (str/replace (str (config/base-path (:cfg ctx)) "/" search/output-subdir "/" file) #"/{2,}" "/"))]
    (if (str/blank? (str file))
      url
      (str url "?v=" (search/version (:cfg ctx))))))

(defn pagefind
  "`{k \"\"}` when the site indexes with Pagefind, else nil — so a
  `:search {:provider :none}` page carries no `data-pagefind-*` attribute at
  all (D-P3-9). Used as the attribute map of an element that has none."
  [{:keys [cfg]} k]
  (when (search/enabled? cfg) {k ""}))

(defn href
  "A site URI made safe for an href: every path segment percent-encoded, so a
  CJK or Tamil category slug (kept verbatim in the URI and in the directory
  name — D-P2-3) is legal in the attribute."
  [_ctx uri]
  (u/url-encode-path uri))

;; ---------------------------------------------------------------------------
;; Labels

(defn category-label
  "D-12: the raw directory-derived name in every language unless
  `:i18n :category-labels` localizes it. Display only — the key and the URL
  slug stay raw."
  [{:keys [cfg lang]} name]
  (let [labels (get-in cfg [:i18n :category-labels (str name)])]
    (or (cond
          (string? labels) labels
          ;; the §6.5 chain WITHOUT resolve-str's first-available last resort:
          ;; an English page must show "Basics", not the first translation
          ;; that happens to exist
          (map? labels)    (some #(u/blank->nil (str (get labels %)))
                                 (config/fallback-chain cfg lang)))
        (str name))))

(defn article-link
  "§6.8: the reader's own variant when the article has one, else the primary,
  flagged as a fallback."
  [{:keys [cfg lang] :as ctx} group]
  (let [vl (model/best-variant group lang)
        v  (get-in group [:variants vl])]
    ;; percent-encoded like every emitted href: front-matter permalinks may
    ;; contain CJK, Tamil, or spaces
    {:href      (href ctx (model/variant-url cfg group vl))
     :title     (:title v)
     :lang      vl
     :fallback? (not= vl lang)}))

(defn fallback-badge
  "The `:page/fallback-notice` marker on a row whose article has no variant in
  the page's language — gated by :show-fallback-notice."
  [{:keys [cfg] :as ctx} vl]
  (when (get-in cfg [:i18n :show-fallback-notice])
    [:span.clogem-fallback
     (merge (pagefind ctx :data-pagefind-ignore)   ; D-P3-9: chrome, not content
            {:title (i18n/tr ctx :page/fallback-notice
                             {:lang (get-in cfg [:langs :locales vl :label])})})
     (name vl)]))

(defn index-href
  "The site URI of a category or tag page in the page's language, or nil
  when that index system is switched off — or when no ARTICLE carries the
  value (a category that only a catalogue page sits in has no index page,
  so a link to it would dangle)."
  [{:keys [cfg lang index-paths model]} kind k]
  (when-let [root (get index-paths kind)]
    (when (contains? (get model kind) (str k))
      (model/site-url cfg lang (str root (u/slug k) "/")))))

(defn- author-of
  "Front matter `author:` else `:site :author`, per `i18n/resolve-author`."
  [{:keys [cfg] :as ctx} variant]
  (i18n/resolve-author ctx (or (get-in variant [:front-matter :author]) (get-in cfg [:site :author]))))

(defn title-tag
  "vdoing's `titleTag:` badge beside a title (原创 / 转载 / …), a plain text
  badge. vdoing's title badge — the icon before an article's title — is
  `clogem.theme.identity/title-badge`. Chrome, not content:
  Pagefind would otherwise glue it onto the title (`…before原创`)."
  [ctx variant]
  (when-let [t (u/blank->nil (str (get-in variant [:front-matter :titleTag])))]
    [:span.clogem-title-tag (pagefind ctx :data-pagefind-ignore) t]))

(defn result-title
  "The article title inside its `<h1>`: under Pagefind, wrapped so it alone
  is the result title (`data-pagefind-meta=\"title\"`), whatever else the
  heading holds; otherwise the bare text, so a :none page is unchanged."
  [{:keys [cfg]} title]
  (if (search/enabled? cfg)
    [:span {:data-pagefind-meta "title"} title]
    title))

(defn search-terms
  "D-P3-9: the attributes that make an article's categories and tags
  searchable words again once the meta line is ignored: Pagefind indexes the
  `data-clogem-terms` attribute (`data-pagefind-index-attrs`), whose values
  are separated by spaces, so `markdown` is a word of its own rather than
  `Localmarkdown`. Nil under :none, or with nothing to index."
  [{:keys [cfg] :as ctx} group]
  (when (search/enabled? cfg)
    (when-let [terms (seq (distinct (concat (map #(category-label ctx %) (:categories group))
                                            (map str (:tags group)))))]
      {:data-pagefind-index-attrs "data-clogem-terms"
       :data-clogem-terms (str/join " " terms)})))

(defn- filter-attr
  "D-P3-9: a category or tag is a Pagefind filter value — each in its own
  element, so values never run together — or nil under :none."
  [{:keys [cfg]} filter-name]
  (when (search/enabled? cfg) {:data-pagefind-filter filter-name}))

(defn article-info
  "vdoing's ArticleInfo line (D-P2-7): author, ISO date, categories and tags
  linked to their index pages (omitted when `:content :category` / `:tag` is
  false, matching vdoing's ArticleInfo.vue). `variant` supplies the author;
  `group` the language-invariant facts."
  [{:keys [cfg] :as ctx} group variant]
  (let [{:keys [name link]} (author-of ctx variant)
        d    (u/iso-date (:date group))
        cats (when (not (false? (get-in cfg [:content :category]))) (seq (:categories group)))
        tags (when (not (false? (get-in cfg [:content :tag]))) (seq (:tags group)))]
    ;; D-P3-9: the meta line is chrome — indexed, its date matched every
    ;; page for `2026` and opened every excerpt, and its tags ran into the
    ;; words around them (`Localmarkdown`). Its categories and tags are
    ;; still captured, as filters: `data-pagefind-ignore` drops text, not
    ;; filters
    (when (or name d cats tags)
      [:p.clogem-meta
       (pagefind ctx :data-pagefind-ignore)
       (when name
         [:span.clogem-meta__author {:title (i18n/tr ctx :page/author)}
          (if link [:a {:href link} name] name)])
       (when d
         [:time.clogem-meta__date {:datetime d :title (i18n/tr ctx :page/date)} d])
       (when cats
         (into [:span.clogem-meta__cats {:title (i18n/tr ctx :page/categories)}]
               (interpose " / "
                          (for [c cats]
                            (let [f (filter-attr ctx "category")]
                              (if-let [h (index-href ctx :categories c)]
                                [:a (merge {:href (href ctx h)} f) (category-label ctx c)]
                                (if f [:span f (category-label ctx c)] (category-label ctx c))))))))
       (when tags
         (into [:span.clogem-meta__tags {:title (i18n/tr ctx :page/tags)}]
               (for [t tags
                     :let [f (filter-attr ctx "tag")]]
                 (if-let [h (index-href ctx :tags t)]
                   [:a.clogem-tag (merge {:href (href ctx h)} f) (str t)]
                   [:span.clogem-tag f (str t)]))))])))

(defn breadcrumbs
  "vdoing's breadcrumb line (D-P2-7): the primary's category path, each crumb
  linking to the Catalogue page that covers that directory when one exists
  (`:catalogue`, keyed by dir-key), else to the category's index page. Posts
  have no tree slot, so their crumbs derive from the category alone."
  [{:keys [cfg lang model] :as ctx} group]
  (let [segs (when (= :tree (:kind group))
               (vec (remove str/blank? (str/split (str (:dir-key group)) #"/"))))
        cats (:categories group)]
    (when (seq cats)
      [:nav.clogem-breadcrumbs {:aria-label (i18n/tr ctx :page/breadcrumbs)}
       (into [:ol
              [:li [:a {:href (href ctx (model/home-url cfg lang))} (i18n/tr ctx :nav/home)]]]
             (map-indexed
              (fn [i c]
                (let [dir-key (when (and segs (< i (count segs)))
                                (str "/" (str/join "/" (take (inc i) segs))))
                      cat-pl  (when dir-key (get-in model [:catalogue dir-key]))
                      target  (if-let [g (and cat-pl (get-in model [:articles cat-pl]))]
                                ;; the URI, encoded once below
                                (model/variant-url cfg g (model/best-variant g lang))
                                (index-href ctx :categories c))]
                  ;; the separator icon is decorative (`aria-hidden`); the
                  ;; list's structure is what a screen reader announces
                  [:li (icons/icon ctx :chevron-right {:class "clogem-breadcrumbs__sep"})
                   (if target
                     [:a {:href (href ctx target)} (category-label ctx c)]
                     (category-label ctx c))]))
              cats))])))

(defn prev-next
  "The prev/next buttons. `prev`/`next` are {:href :title :lang} or nil."
  [{:keys [cfg prev next] :as ctx}]
  (when (or prev next)
    [:nav.clogem-prev-next
     (when prev
       [:a.clogem-prev-next__prev {:href (href ctx (:href prev)) :rel "prev" :lang (config/html-lang cfg (:lang prev))}
        [:span (i18n/tr ctx :page/prev)] " " (:title prev)])
     (when next
       [:a.clogem-prev-next__next {:href (href ctx (:href next)) :rel "next" :lang (config/html-lang cfg (:lang next))}
        [:span (i18n/tr ctx :page/next)] " " (:title next)])]))

(defn content-bg
  "`:theme :content-bg-style` 1–6 (vdoing's `contentBgStyle`): the main
  column's attributes for that pattern, on articles and catalogues; nil
  without one, so `<main class=\"clogem-main\"` stays as it was."
  [{:keys [cfg]}]
  (when-let [n (get-in cfg [:theme :content-bg-style])]
    {:class (str "clogem-bg-style-" n)}))

(defn page-buttons
  "vdoing's page buttons (`pageButton`, PageNav.vue): `prev-next`'s targets
  again, as two chevrons fixed at the viewport's edges. Duplicates of the
  visible links, so `aria-hidden` and out of the Tab order, and with no
  `rel` (the visible links declare it). CSS shows them only from 84rem,
  where they cover no box; `:theme :page-button false` omits them."
  [{:keys [cfg prev next] :as ctx}]
  (when-not (false? (get-in cfg [:theme :page-button]))
    (for [[t cls ic] [[prev "is-prev" :chevron-left] [next "is-next" :chevron-right]]
          :when t]
      [:a.clogem-page-button {:class cls :href (href ctx (:href t)) :aria-hidden "true" :tabindex "-1"
                              :title (:title t) :lang (config/html-lang cfg (:lang t))}
       (icons/icon ctx ic)])))

(defn article-row
  "One index row: title (linked per §6.8), the `titleTag` badge of the
  variant shown (matching vdoing's UpdateArticle rows), fallback marker,
  ISO date — the order of a home card's title."
  [{:keys [cfg] :as ctx} group]
  (let [{:keys [href title lang fallback?]} (article-link ctx group)]
    [:li.clogem-row
     [:a {:href href :lang (config/html-lang cfg lang)} title]
     (title-tag ctx (get-in group [:variants lang]))
     (when fallback? (fallback-badge ctx lang))
     (when-let [d (u/iso-date (:date group))]
       ;; chrome on the indexed catalogue page too (D-P3-9)
       [:time.clogem-meta__date (merge {:datetime d} (pagefind ctx :data-pagefind-ignore)) d])]))

;; ---------------------------------------------------------------------------
;; Chrome

(defn switch-target
  "Where the language switcher sends a reader of this page who picks `l`
  (§6.4 rule 3, D-P2-13):

    - an article that has an `l` variant → that variant's URL;
    - an article without one            → `l`'s home. Nothing on arrival
                                          says why, so `lang-switcher` marks
                                          that entry (`untranslated?`);
    - an index / catalogue / paginated
      page                              → the same page under `l` (:alt-url);
    - anything else                     → `l`'s home."
  [{:keys [cfg group alt-url]} l]
  (cond
    (and group (contains? (:variants group) l)) (model/variant-url cfg group l)
    group    (model/home-url cfg l)
    alt-url  (alt-url l)
    :else    (model/home-url cfg l)))

(defn untranslated?
  "Does the switcher entry for `l` land on `l`'s home only because this
  article has no `l` variant?"
  [{:keys [group]} l]
  (boolean (and group (not (contains? (:variants group) l)))))

(defn lang-label
  "How a language list names `l`: its own `:label`, then, in the page
  language's bracket (`:lang/gloss`), its name in the page's language
  (`i18n/lang-gloss`): `简体中文 (Simplified Chinese)` on an English page,
  `English（英文）` on a Simplified Chinese one. No bracket for the page's
  own language, or where there is no other name to add. The `:label` is
  marked with `l`'s lang (and its dir, when that differs from the page's);
  the bracket is in the page's language. `i18n/lang-label-text` formats the
  same string as plain text."
  [{:keys [cfg lang] :as ctx} l]
  (let [dir #(name (or (:dir (config/locale cfg %)) :ltr))]
    (list [:span (cond-> {:lang (config/html-lang cfg l)}
                   (not= (dir l) (dir lang)) (assoc :dir (dir l)))
           (get-in cfg [:langs :locales l :label])]
          (when-let [g (i18n/lang-gloss ctx l)]
            (i18n/gloss-text ctx g)))))

(defn lang-switcher
  "Navbar language switcher — site-wide, on every page, listing every
  configured language (§6.4 rule 3, D-P2-13). Every target is a real URL to a
  real document: §6.3's point that the buttons only *look* like a client-side
  toggle. The current language is marked with aria-current; the per-article
  `article-lang-switcher` lists only the variants an individual article has.

  Above 50rem the list is a dropdown (`languages`, the `:nav/language` label,
  `chevron-down`): a closed `<details>` whose list is its NEXT SIBLING, not
  its content, so CSS can reveal the list wherever the summary is hidden
  (inside the mobile drawer, or without JS) — a closed `<details>` hides its
  own children on browsers without `::details-content`.

  Each entry except the current language is formatted by `lang-label`: its
  native name followed by its gloss in the page's language. The current
  language, in its own name alone, comes first above a divider
  (`.clogem-langs__current`); the remaining languages follow `(config/lang-keys cfg)`
  (`:langs :priority`) order."
  [{:keys [cfg lang] :as ctx}]
  (let [locales (get-in cfg [:langs :locales])
        langs   (config/lang-keys cfg)]
    (when (> (count langs) 1)
      [:nav.clogem-langs {:aria-label (i18n/tr ctx :nav/language)}
       [:span.clogem-langs__label (i18n/tr ctx :nav/language)]
       [:details.clogem-langs__toggle
        [:summary (icons/icon ctx :languages) [:span (i18n/tr ctx :nav/language)]
         (icons/icon ctx :chevron-down {:class "clogem-navbar__caret"})]]
       (into [:ul]
             (for [l (cons lang (remove #{lang} langs))
                   :let [current? (= l lang)]]
               [:li (when current? {:class "clogem-langs__current"})
                (if current?
                      [:span.is-current {:lang (config/html-lang cfg l)
                                         :aria-current "true"}
                       (get-in locales [l :label])]
                      (let [fallback? (untranslated? ctx l)
                            notice    (when (and fallback? (get-in cfg [:i18n :show-fallback-notice]))
                                        (i18n/tr ctx :page/fallback-notice
                                                 {:lang (get-in locales [lang :label])}))]
                        ;; no `lang` on the link: its text is in two
                        ;; languages, and `lang-label` marks the target's
                        [:a (cond-> {:href (href ctx (switch-target ctx l))
                                     :hreflang (config/html-lang cfg l)
                                     ;; D-P3-13: js/lang.js stores this code as
                                     ;; the reader's preference on click
                                     :data-clogem-lang (name l)}
                              fallback? (assoc :class "is-untranslated"))
                         (lang-label ctx l)
                         ;; the notice is in the PAGE's language (§6.4 rule 2),
                         ;; as the link is, and said ONCE: a `title` as well
                         ;; made screen readers announce it twice
                         (when notice
                           [:span.clogem-visually-hidden (str " (" notice ")")])]))]))])))

(defn nav-href
  "Where a `:nav` link goes on a page in `lang` (D-P2-11):

    external                → untouched
    /pages/xxxxxx/          → that article, in the reader's language when it
                              has it (catalogue permalinks are what nav
                              conventionally points to)
    a site page (`/…/`)     → the same page under the language's prefix
                              (`/` → `/zh-Hans/`, `/categories/` →
                              `/zh-Hans/categories/`)
    a file (`/x.pdf`)       → the base only

  Where only the base is added, the base is percent-encoded and the link is
  appended as written so `#fragment`, `?query`, and existing `%20` escapes stay
  intact. A site page path is encoded segment by segment while preserving
  existing valid `%XX` escapes (`u/url-encode-path-once`), so
  `/%E6%96%87%E6%A1%A3/` is never double-encoded while `/tags/c#/` still
  resolves to `/tags/c%23/`."
  [{:keys [cfg lang model] :as ctx} link]
  (let [link      (str link)
        with-base #(str (href ctx (config/base-path cfg)) (str/replace % #"^/+" ""))]
    (cond
      (str/blank? link) (href ctx (model/home-url cfg lang))
      (re-find #"^(?:[a-zA-Z][a-zA-Z0-9+.-]*:|//|#)" link) link
      (get-in model [:articles (u/clean-url link)])
      (:href (article-link ctx (get-in model [:articles (u/clean-url link)])))
      ;; a permalink that names nothing: the base only, never a language
      ;; prefix that would invent a URL — doctor reports it
      (re-find #"^/pages/" link) (with-base link)
      (str/ends-with? link "/") (str (href ctx (model/site-url cfg lang "/"))
                                     (u/url-encode-path-once (str/replace (u/clean-url link) #"^/+" "")))
      :else (with-base link))))

(defn- nav-item
  "One `:nav` item. Its `:aria-label` (vdoing's `ariaLabel`; a string or a
  per-language map, like `:text`) names a dropdown's `<summary>` — the
  control vdoing's DropdownLink.vue labels — or a link. Nested subgroups
  inside a dropdown (`depth > 0`) emit `<details open>` so opening a top-level
  menu immediately displays its structured sections."
  ([ctx item] (nav-item ctx item 0))
  ([ctx {:keys [text link items aria-label]} depth]
   (let [label (i18n/resolve-str ctx text)
         aria  (some-> aria-label (->> (i18n/resolve-str ctx)) str u/blank->nil)
         dd?   (seq items)
         a     (if link
                 [:a (cond-> {:href (nav-href ctx link)} (and aria (not dd?)) (assoc :aria-label aria)) label]
                 [:span label])]
     (if dd?
       (let [sum  [:summary (when aria {:aria-label aria})
                   a (icons/icon ctx :chevron-down {:class "clogem-navbar__caret"})]
             menu (into [:ul.clogem-navbar__menu] (map #(nav-item ctx % (inc depth)) items))]
         [:li.clogem-navbar__item.has-items
          (if (pos? depth)
            [:details {:open ""} sum menu]
            [:details sum menu])])
       [:li.clogem-navbar__item a]))))

(defn search-ui-strings
  "The page's `search/ui-translations`, precomputed per language by
  `render/page-map` (`:search-ui`) or computed here."
  [ctx]
  (if (contains? ctx :search-ui) (:search-ui ctx) (search/ui-translations ctx)))

(defn search-merge-data
  "The page's `search/merge-data`, precomputed per language by
  `render/page-map` (`:search-merge`) or computed here."
  [ctx]
  (if (contains? ctx :search-merge) (:search-merge ctx) (search/merge-data ctx)))

(defn search-config
  "D-P3-10: `<pagefind-config>`, emitted FIRST in `<body>` on every page.
  Pagefind 1.5.2 can render its first component before the language is
  resolved when no config element precedes it (fixed upstream only on main,
  #1332). `bundle-path` is base-inclusive; `lang` is `search/ui-lang` (UI
  strings only — the index follows `<html lang>`); a language Pagefind has
  no strings for carries them in `data-clogem-translations`, which
  js/search.js hands to `setTranslations`.

  Pages that enable the \"Search all languages\" checkbox also carry
  `data-clogem-merge` for `js/search-all.js`; Pagefind's Component UI
  `register` ignores unknown attributes."
  [{:keys [cfg lang] :as ctx}]
  (when (search/enabled? cfg)
    (let [strings (search-ui-strings ctx)
          merge-data (search-merge-data ctx)]
      [:pagefind-config
       (cond-> {:bundle-path (search-href ctx "")
                :lang (search/ui-lang cfg lang)}
         strings (assoc :data-clogem-translations (json/generate-string strings))
         merge-data (assoc :data-clogem-merge (json/generate-string merge-data)))])))

(defn search-box
  "The navbar's search button and the dialog it opens (D-P3-10), labelled
  with the page language's `:nav/search`.

  On a page whose strings come from clogem-press (`search-ui-strings`), the
  `<pagefind-modal>` is NOT in the HTML: js/search.js creates it after
  `setTranslations`. Pagefind 1.5.2's modal and modal header re-render on
  every later `translations` event by wrapping their current children, so a
  modal that already exists ends up as a second, closed `<dialog>` inside
  the first — its input unreachable (measured on the Malay demo page). A
  modal created after the strings are set never re-renders."
  [{:keys [cfg] :as ctx}]
  (when (search/enabled? cfg)
    [:div.clogem-search
     [:pagefind-modal-trigger {:placeholder (i18n/tr ctx :nav/search)}]
     (when-not (search-ui-strings ctx)
       [:pagefind-modal])]))

(defn default-mode [cfg] (get-in cfg [:theme :default-mode] :auto))
(defn page-style [cfg] (get-in cfg [:theme :page-style] :card))

(def modes
  "The colour modes in vdoing's toggle order, each with its icon."
  [[:auto :monitor] [:light :sun] [:dark :moon] [:read :book-open]])

(defn mode-toggle
  "The colour-mode menu button (D-P4-3): a disclosure button
  (`aria-expanded`, `aria-controls`) opening four `aria-pressed` buttons in
  vdoing's order, each an icon and the page language's label. Rendered
  `hidden` — js/mode.js reveals it, so a reader without JS never meets a dead
  control — and the button shows the icon of the current mode, chosen in
  CSS from `<html data-mode>`, which the head script sets before the first
  paint. No Popover API: older iOS Safari lacks it.

  The button is named for the active mode (`:mode/current`,
  `Colour mode: {{mode}}`). The server renders the configured default mode;
  `data-label` carries the localized template with `{{mode}}` intact so
  `js/mode.js` updates the accessible label on every mode change."
  [{:keys [cfg] :as ctx}]
  (let [current (fn [m] (i18n/tr ctx :mode/current {:mode (i18n/tr ctx (keyword "mode" (name m)))}))]
    [:div.clogem-mode {:hidden true :data-clogem-mode ""}
     (into [:button.clogem-mode__button {:type "button" :aria-expanded "false"
                                         :aria-controls "clogem-mode-menu"
                                         :aria-label (current (default-mode cfg))
                                         :title (current (default-mode cfg))
                                         :data-label (i18n/tr ctx :mode/current)}]
           (for [[m ic] modes] (icons/icon ctx ic {:class (str "is-" (name m))})))
     (into [:ul#clogem-mode-menu.clogem-mode__menu {:hidden true}]
           (for [[m ic] modes]
             [:li [:button {:type "button" :data-mode (name m) :aria-pressed "false"}
                   (icons/icon ctx ic) " " [:span (i18n/tr ctx (keyword "mode" (name m)))]]]))]))

(defn- menu-toggle
  "Mobile drawer toggle: a `<details>` holding only its `<summary>`; CSS
  reveals its next sibling `#clogem-drawer` while open."
  [ctx hidden?]
  [:details.clogem-navbar__toggle (when hidden? {:hidden true})
   [:summary {:aria-controls "clogem-drawer"}
    (icons/icon ctx :menu {:class "is-menu"}) (icons/icon ctx :x {:class "is-close"})
    [:span.clogem-visually-hidden (i18n/tr ctx :nav/menu)]]])

(defn repo-label
  "The repository link's text (vdoing's NavLinks `repoLabel`):
  `:theme :repo-label` in the page's language, else GitHub, GitLab or
  Bitbucket by the URL's host, else the page language's `:nav/source`."
  [{:keys [cfg] :as ctx} url]
  (or (u/blank->nil (i18n/resolve-str ctx (get-in cfg [:theme :repo-label])))
      (let [host (u/lower (or (second (re-find #"(?i)^https://(?:www\.)?([^/?#]+)" (str url))) ""))]
        (some (fn [[re label]] (when (re-find re host) label))
              [[#"(^|\.)github\.com$" "GitHub"] [#"(^|\.)gitlab\.com$" "GitLab"]
               [#"(^|\.)bitbucket\.org$" "Bitbucket"]]))
      (i18n/tr ctx :nav/source)))

(defn- repo-item
  "`:theme :repo` rendered as the nav's last item: label plus `external-link`
  icon, opening in the same tab like every `:nav` link. Between 50rem and
  64rem the label is visually hidden while remaining the link's accessible
  name; inside the mobile drawer it renders as a full text link."
  [ctx]
  (when-let [url (config/repo-url (:cfg ctx))]
    [:li.clogem-navbar__item
     [:a.clogem-navbar__repo {:href url}
      [:span.clogem-navbar__repo-label (repo-label ctx url)] " " (icons/icon ctx :external-link)]]))

(defn static-jump-link
  "One `:static-pages` jump anchor for `entry`, or nil when `:label` is
  absent or blank in the page's language. Attaches `:data-tooltip` when the
  entry configures an optional hover tooltip (`:tooltip :prefix` or text)."
  [{:keys [cfg] :as ctx} entry & [extra-class]]
  (when-let [label (static-pages/entry-label ctx entry)]
    (let [aria    (static-pages/entry-aria-label ctx entry)
          tooltip (static-pages/entry-tooltip ctx entry)]
      [:a (cond-> {:class (str "clogem-nav-link clogem-static-jump"
                               (when extra-class (str " " extra-class)))
                   :href (static-pages/public-href cfg entry)
                   :data-static-id (:id entry)}
            aria (assoc :aria-label aria)
            tooltip (assoc :data-tooltip tooltip)
            (:new-tab entry) (assoc :target "_blank" :rel "noopener")
            (= :hash (:mode entry)) (assoc :data-static-hash (:prefix entry)))
       [:span.clogem-static-jump__label label]
       (when (:new-tab entry)
         (list " " (icons/icon ctx :external-link {:class "clogem-static-jump__icon"})))])))

(defn- static-nav-items
  "Top-right navbar items for `:static-pages` entries with `:position`
  `:navbar` (default) or `:both`."
  [{:keys [cfg] :as ctx}]
  (vec
   (keep (fn [entry]
           (when-let [a (static-jump-link ctx entry)]
             [:li.clogem-navbar__item.clogem-navbar__item--static a]))
         (static-pages/navbar-entries cfg))))

(defn blogger-static-jumps
  "Action pill container for `:static-pages` entries with `:position`
  `:blogger` or `:both`, or nil when none apply."
  [{:keys [cfg] :as ctx}]
  (when-let [links (seq (keep #(static-jump-link ctx % "clogem-static-jump--blogger")
                              (static-pages/blogger-entries cfg)))]
    (into [:div.clogem-blogger__static] links)))

(defn with-blogger-jumps
  "Append `:position :blogger` / `:both` static-page jump pills inside a
  rendered Blogger card vector when present."
  [ctx card]
  (let [jumps (blogger-static-jumps ctx)]
    (cond
      (and card jumps) (conj card jumps)
      card             card
      :else            nil)))

(defn- brand
  "The site title linking home; when `:theme :logo` is set, renders the logo
  before it as decorative (`alt=\"\"`) while keeping the title as the link's
  accessible name (visually hidden at 64rem and below, matching vdoing)."
  [{:keys [cfg lang] :as ctx}]
  (let [h     (href ctx (model/home-url cfg lang))
        title (i18n/resolve-str ctx (get-in cfg [:site :title]))]
    (if-let [logo (get-in cfg [:theme :logo])]
      [:a.clogem-navbar__brand.has-logo {:href h}
       [:img.clogem-navbar__logo {:src (if (str/starts-with? logo "/") (markdown/with-base cfg logo) logo) :alt ""}]
       [:span.clogem-navbar__title title]]
      [:a.clogem-navbar__brand {:href h} title])))

(defn navbar
  "Top navigation bar in visual order: brand, primary nav, language switcher,
  search trigger, and colour-mode toggle. At 50rem and below (with JS), nav
  and languages sit inside `#clogem-drawer` behind `menu-toggle`; above 50rem
  the drawer is `display: contents`. Primary nav ends with `:theme :repo`
  when configured. A single-language site without `:nav`, `:static-pages`, or
  `:repo` still emits a hidden drawer toggle on pages with a sidebar
  (`:sidebar?`) so `js/nav.js` can relocate the sidebar into the drawer."
  [{:keys [cfg sidebar?] :as ctx}]
  (let [repo   (repo-item ctx)
        jumps  (static-nav-items ctx)
        nav    [:nav.clogem-navbar__nav
                (-> [:ul]
                    (into (map #(nav-item ctx %) (:nav cfg)))
                    (into jumps)
                    (cond-> repo (conj repo)))]
        langs  (lang-switcher ctx)
        shown? (boolean (or (seq (:nav cfg)) (seq jumps) langs repo))]
    [:header.clogem-navbar
     (when (or shown? sidebar?) (menu-toggle ctx (not shown?)))
     (brand ctx)
     (if (or shown? sidebar?)
       [:div#clogem-drawer.clogem-navbar__drawer
        ;; Blogger card leads the drawer so opening it focuses its first link
        (with-blogger-jumps ctx (identity/drawer-card ctx))
        nav langs]
       nav)
     (search-box ctx)
     (mode-toggle ctx)]))

(defn- sidebar-node
  "One directory as <details>/<summary> — collapsible without JS — with its
  children in sidebar order. `open-all?` is [:theme :sidebar-open]; otherwise
  only the active trail (every ancestor of the current article) starts open."
  [{:keys [cfg model group] :as ctx} node open-all? trail]
  (let [current (:permalink group)]
    (into [:details.clogem-sidebar__dir
           (cond-> {:class (when (contains? trail (:dir-key node)) "is-active-trail")}
             (or open-all? (contains? trail (:dir-key node))) (assoc :open true))
           ;; a directory title IS a category name: D-12 labels apply
           [:summary (icons/icon ctx :chevron-right {:class "clogem-sidebar__caret"})
            (category-label ctx (:title node))]]
          [(into [:ul]
                 (for [c (:children node)]
                   (if (= :dir (:kind c))
                     [:li (sidebar-node ctx c open-all? trail)]
                     (let [g (get-in model [:articles (:permalink c)])
                           {:keys [href title lang fallback?]} (article-link ctx g)]
                       [:li {:class (when (= current (:permalink g)) "is-active")}
                        [:a {:href href :lang (config/html-lang cfg lang)
                             :aria-current (when (= current (:permalink g)) "page")}
                         title]
                        (when fallback? (fallback-badge ctx lang))]))))])))

(defn- ancestors-of
  "Every dir-key on the path to `dir-key`: \"/01.Guide/10.Basics\" →
  #{\"/01.Guide\" \"/01.Guide/10.Basics\"}."
  [dir-key]
  (let [segs (remove str/blank? (str/split (str dir-key) #"/"))]
    (set (map #(str "/" (str/join "/" (take % segs))) (range 1 (inc (count segs)))))))

(defn- sidebar-node-of
  "The sidebar tree node a page shows (`sidebar`), or nil: omitted when the
  primary variant's front matter sets `sidebar: false` or `showSidebar: false`
  (matching vdoing's `shouldShowSidebar` in Layout.vue)."
  [{:keys [model group]}]
  (when-let [top (and group
                      (let [fm (get-in group [:variants (:primary group) :front-matter])]
                        (not (or (false? (:sidebar fm)) (false? (:showSidebar fm)))))
                      (model/top-dir group))]
    (get-in model [:sidebar top])))

(defn sidebar?
  "Does the page show a sidebar tree?"
  [ctx]
  (some? (sidebar-node-of ctx)))

(defn sidebar
  "The left sidebar tree of D-P2-1, or nil when the page has none:

    - an article page shows ONLY its own top-level directory's tree;
    - a post (`sidebar: auto`) has no structured position and gets no tree;
    - `sidebar: false` or `showSidebar: false` on the primary variant
      hides the panel;
    - home, index and catalogue pages show none (they use `page`).

  Every directory is a <details> group; [:theme :sidebar-open true] opens all
  of them, false only the active trail. The leaf AND every ancestor of the
  current article are marked."
  [{:keys [cfg group] :as ctx}]
  (when-let [node (sidebar-node-of ctx)]
    [:aside#clogem-sidebar.clogem-sidebar
     ;; vdoing's sidebarT and sidebarB htmlModules slots wrap the tree
     (modules/module ctx :sidebar-t)
     [:nav {:aria-label (i18n/tr ctx :page/sidebar)}
      (sidebar-node ctx node
                    (not (false? (get-in cfg [:theme :sidebar-open])))
                    (ancestors-of (:dir-key group)))]
     (modules/module ctx :sidebar-b)]))

(defn sidebar-toggle
  "Desktop sidebar collapse button, emitted only on pages with a sidebar as
  the main column's first child outside `<article>`. Rendered `hidden`;
  `js/nav.js` reveals it and toggles `is-sidebar-collapsed` on the shell
  above 50rem, so without JS the sidebar remains visible with no dead button.
  CSS switches between `chevron-left` (expanded) and `chevron-right`
  (collapsed) via `aria-expanded`."
  [ctx]
  (when (sidebar? ctx)
    [:button.clogem-sidebar-toggle {:type "button" :hidden true :aria-expanded "true"
                                    :aria-controls "clogem-sidebar"
                                    :aria-label (i18n/tr ctx :page/sidebar)
                                    :title (i18n/tr ctx :page/sidebar)}
     (icons/icon ctx :chevron-left {:class "is-expanded"})
     (icons/icon ctx :chevron-right {:class "is-collapsed"})]))

(defn- right-menu-bar?
  [cfg]
  (not (false? (get-in cfg [:theme :right-menu-bar]))))

(defn toc?
  "Does the page render the TOC bar? Only when it has entries and
  `:theme :right-menu-bar` (vdoing's `rightMenuBar`) is not false.
  Headings keep their ids and anchors either way."
  [{:keys [cfg toc]}]
  (boolean (and (seq toc) (right-menu-bar? cfg))))

(defn toc
  "The right-hand TOC bar (D-P2-9): one link per entry of ctx :toc, levelled
  by class, hidden when there is nothing to list (`toc?`). The scroll-spy in
  js/toc.js marks the current entry; without JS it is a plain list of links."
  [{:keys [toc] :as ctx}]
  (when (toc? ctx)
    [:aside.clogem-toc
     [:nav {:aria-label (i18n/tr ctx :page/toc)}
      (into [:ul]
            (for [{:keys [level href text]} toc]
              [:li {:class (str "level-" level)}
               [:a {:href href} text]]))]]))

(defn article-langs?
  "Does this page render the external per-article content language switcher?
  True on multi-variant article pages (never catalogues, homes, or indexes)."
  [{:keys [cfg group page-kind]}]
  (boolean
   (and group
        (= :article page-kind)
        (nil? (:page-component group))
        (> (count (filter #(contains? (:variants group) %) (config/lang-keys cfg))) 1))))

(defn article-lang-switcher
  "External per-article content language switcher, rendered outside
  `<article>` and outside `.clogem-breadcrumbs`: in the right-hand rail on
  desktop (`clogem-article-langs--rail`) and inline above `<article>` on
  narrow viewports (`clogem-article-langs--inline`). Lists every available
  variant of the article in `(config/lang-keys cfg)` order, including the
  currently displayed variant, without `data-clogem-lang` so switching
  article content language never overwrites the site display language."
  [{:keys [cfg lang group] :as ctx} modifier-class]
  (when (article-langs? ctx)
    (let [avail (filter #(contains? (:variants group) %) (config/lang-keys cfg))
          label (i18n/tr ctx :page/article-lang)]
      [:nav (merge (pagefind ctx :data-pagefind-ignore)
                   {:aria-label label
                    :class (str "clogem-article-langs"
                                (when modifier-class (str " " modifier-class)))})
       [:div.clogem-article-langs__head
        (icons/icon ctx :languages)
        [:span.clogem-article-langs__title label]]
       (into [:ul.clogem-article-langs__list]
             (for [l avail
                   :let [active? (= l lang)]]
               [:li
                [:a (cond-> {:class (str "clogem-article-langs__link" (when active? " is-active"))
                             :href (href ctx (model/variant-url cfg group l))
                             :hreflang (config/html-lang cfg l)
                             :data-article-lang (name l)
                             :data-article-html-lang (config/html-lang cfg l)
                             :data-article-dir (name (or (:dir (config/locale cfg l)) :ltr))}
                      active? (assoc :aria-current "true"))
                 (lang-label ctx l)]]))])))

(defn shell
  "The page body between navbar and footer: the sidebar tree when the page
  has one, the main column, and the right-hand rail (article language
  switcher and/or TOC bar). `clogem-shell--wide`: a sidebar page whose TOC
  `:right-menu-bar false` dropped."
  [{:keys [cfg] :as ctx} main]
  (let [sb (sidebar ctx)
        tc (toc ctx)
        al (when (right-menu-bar? cfg)
             (article-lang-switcher ctx "clogem-article-langs--rail"))]
    [:div.clogem-shell (cond-> {:class (str/join " " (remove nil? [(when-not sb "clogem-shell--single")
                                                                   (when tc "clogem-shell--toc")
                                                                   (when (and al (not tc)) "clogem-shell--rail")
                                                                   ;; when `:right-menu-bar false` suppresses a
                                                                   ;; non-empty TOC, widen the article column from 80rem
                                                                   (when (and sb (seq (:toc ctx)) (not tc))
                                                                     "clogem-shell--wide")]))}
                         ;; `:theme :sidebar-collapsed true`, read by js/nav.js
                         ;; alone so no-JS pages never hide the sidebar
                         (and sb (true? (get-in cfg [:theme :sidebar-collapsed])))
                         (assoc :data-clogem-collapsed ""))
     sb
     main
     (if al [:div.clogem-rail al tc] tc)]))

(defn pagination
  "Previous / `Page n of total` / next. `url-for` maps a page number to its
  site URI; page 1 is the list's root."
  [ctx page total url-for]
  (when (> total 1)
    [:nav.clogem-pagination {:aria-label (i18n/tr ctx :index/page {:n page :total total})}
     (if (> page 1)
       [:a.clogem-pagination__prev {:href (href ctx (url-for (dec page))) :rel "prev"}
        (i18n/tr ctx :index/prev-page)]
       [:span.clogem-pagination__prev.is-disabled (i18n/tr ctx :index/prev-page)])
     [:span.clogem-pagination__page (i18n/tr ctx :index/page {:n page :total total})]
     (if (< page total)
       [:a.clogem-pagination__next {:href (href ctx (url-for (inc page))) :rel "next"}
        (i18n/tr ctx :index/next-page)]
       [:span.clogem-pagination__next.is-disabled (i18n/tr ctx :index/next-page)])]))

(defn footer
  "Site footer: social icon links, copyright line, and \"Powered by\" credit
  (`clogem.theme.identity/footer`), or nil when all three are empty. The
  generator version is emitted in `<meta name=\"generator\">`."
  [ctx]
  (when-let [body (identity/footer ctx)]
    (into [:footer.clogem-footer] body)))

;; ---------------------------------------------------------------------------
;; The stored language preference (§6.4 rules 3 and 4, D-P3-13, D-P3-14)

(defn multilingual?
  "More than one configured language: the switcher exists, and so does the
  preference it stores. A single-language site ships no js/lang.js."
  [cfg]
  (> (count (config/lang-keys cfg)) 1))

(defn preference
  "`:i18n :preference` — :banner (the D-11 default), :redirect or :ignore."
  [cfg]
  (get-in cfg [:i18n :preference] :banner))

(defn script-json
  "`data` as JSON that is inert inside a `<script>` element: `<`, `>` and `&`
  are \\u-escaped, so a `</script>` or `<!--` in a site's string override
  cannot end the element, and U+2028/2029 are escaped for older parsers. (The
  search strings of D-P3-10 sit in an attribute, which hiccup escapes; a
  `<script>` body is not escaped, so this does it.)"
  [data]
  (-> (json/generate-string data)
      (str/replace "<" "\\u003c")
      (str/replace ">" "\\u003e")
      (str/replace "&" "\\u0026")
      (str/replace " " "\\u2028")
      (str/replace " " "\\u2029")))

(defn has-code?
  "Does `content` hold a code block? Hiccup of a page's OWN content — a
  rendered body, an excerpt, the main column of a page with no sidebar —
  never the whole page: walking every page's sidebar made rendering a
  1000-article site about a third slower (2260 → 3070 ms). An article page
  reads the flag from its AST instead (`clogem.render`)."
  [content]
  (boolean (some #(and (vector? %) (= :pre (first %))
                       (str/includes? (str (:class (second %))) "clogem-code"))
                 (tree-seq sequential? seq content))))

(defn- group-has-code?
  "Does another variant of a multi-language article contain a fenced or raw
  code block, so dynamic article-language switching needs `js/code.js`?"
  [{:keys [group] :as ctx}]
  (boolean
   (and (article-langs? ctx)
        (some #(re-find #"(?m)^ {0,3}(?:`{3,}|~{3,})|<pre\b" (str (:body %)))
              (vals (:variants group))))))

(defn code-head
  "Code-block copy support (`js/code.js`), localized button labels, and the
  sprite's `copy`/`check` icon hrefs on any page with a code block
  (`:has-code?` in `ctx`, or another variant of a multi-language article),
  unless `:highlight :copy-button` is false. `js/code.js` injects the button
  only when the Clipboard API is available, so no-JS pages have no dead
  button and Pagefind / Atom feeds never index button chrome."
  [{:keys [cfg] :as ctx}]
  (when (and (highlight/copy-button? cfg) (or (:has-code? ctx) (group-has-code? ctx)))
    (list
     [:script {:type "application/json" :id "clogem-code-data"}
      (h/raw (script-json {:copy   (i18n/tr ctx :code/copy)
                           :copied (i18n/tr ctx :code/copied)
                           :icons  {:copy (icons/href ctx :copy) :check (icons/href ctx :check)}}))]
     [:script {:src (asset-href ctx "js/code.js") :defer true}])))

(defn math-page?
  "Does this rendered page require KaTeX stylesheets and runtime? True only
  when `:markdown :math :provider` is `:katex` AND either `:has-math?` was set
  from the article/group AST or the non-article `body` hiccup contains math."
  [{:keys [cfg] :as ctx} body]
  (boolean
   (and (math/enabled? cfg)
        (if (contains? ctx :has-math?)
          (:has-math? ctx)
          (math/hiccup-has-math? body)))))

(defn math-css-head
  "KaTeX vendor stylesheet and theme math rules, emitted only on pages with math."
  [ctx math?]
  (when math?
    (list
     [:link {:rel "stylesheet" :href (asset-href ctx math/katex-css)}]
     [:link {:rel "stylesheet" :href (asset-href ctx math/math-css)}])))

(defn math-js-head
  "Inline JSON math config (`#clogem-math-data`), deferred KaTeX runtime, and
  `js/math.js`, emitted only on pages with math."
  [{:keys [cfg] :as ctx} math?]
  (when math?
    (list
     [:script {:type "application/json" :id "clogem-math-data"}
      (h/raw (script-json (math/client-config cfg)))]
     [:script {:src (asset-href ctx math/katex-js) :defer true}]
     [:script {:src (asset-href ctx math/math-js) :defer true}])))

(defn- apply-content-indent
  "When `:markdown :indent-first-line` is true, ensure every `.clogem-content`
  container in `body` carries `.clogem-content--indent`."
  [cfg body]
  (if-not (true? (get-in cfg [:markdown :indent-first-line]))
    body
    (letfn [(walk-h [x]
              (cond
                (vector? x)
                (let [tag (first x)
                      tag' (if (and (keyword? tag)
                                    (= "div.clogem-content" (name tag)))
                             :div.clogem-content.clogem-content--indent
                             tag)]
                  (into [tag'] (map walk-h (rest x))))

                (sequential? x)
                (map walk-h x)

                :else x))]
      (map walk-h body))))

(defn lang-data
  "What js/lang.js (the banner) and the `:redirect` head script need, or nil
  when the page can show neither (D-P3-14). Only on a page served at its BARE
  URL — an article or catalogue at its identity URL, a home or an index
  overview at its unprefixed path — which is the page whose `seo-info` names
  itself as `x-default`. Never on a prefixed URL, so a redirect cannot loop;
  never on a filtered category or tag list (`:current`) or a `…/page/N/`
  (which has no set).

  The languages offered are the page's own hreflang set (`:alternates`),
  minus the page's language. Each carries its href and — under `:banner` —
  the three banner strings in THAT language, `{{lang}}` being its own label:
  the banner addresses a reader who chose it (the one exception to §6.4
  rule 2). `id` is the page's identity key, which a dismissal stores.

  The banner's `lang` and `dir` are those of the language its text is
  actually in: the target's, unless the target has no `:banner/available`
  string of its own (only a site-added language without site strings), when
  the §6.5 chain supplied it from another language."
  [{:keys [cfg lang seo group] :as ctx}]
  (let [mode (preference cfg)
        alts (:alternates seo)]
    (when (and (multilingual? cfg)
               (#{:banner :redirect} mode)
               (not (contains? ctx :current))
               (> (count alts) 1)
               (= (:canonical seo) (:x-default seo)))
      {:id    (if group (str (:permalink group)) (str (:canonical seo)))
       :lang  (name lang)
       :mode  (name mode)
       :alternates
       (into (sorted-map)
             (for [[l u] alts
                   :when (not= l lang)
                   :let [label (get-in cfg [:langs :locales l :label])
                         lctx  (assoc ctx :lang l)]]
               [(name l)
                (if (= :banner mode)
                  (let [shown (or (i18n/resolved-lang lctx :banner/available) l)]
                    {:url       (u/url-encode-path u)
                     :lang      (config/html-lang cfg shown)
                     :dir       (name (or (:dir (config/locale cfg shown)) :ltr))
                     :available (i18n/tr lctx :banner/available {:lang label})
                     :read      (i18n/tr lctx :banner/read {:lang label})
                     :dismiss   (i18n/tr lctx :banner/dismiss)})
                  {:url  (u/url-encode-path u)
                   :lang (config/html-lang cfg l)})]))})))

(def redirect-script
  "D-P3-14 `:redirect`: inline in `<head>`, after the data it reads and
  before any stylesheet — a parser-blocking script waits for every
  stylesheet above it — so it runs before `<body>` is parsed and nothing of
  the bare page is painted. The target is the variant's URL as it stands: a
  `#hash` or `?query` on the bare URL is dropped, since anchors differ per
  language. `lang-data` is emitted only on a bare URL, and every target is prefixed, so
  it can never redirect twice. Storage errors (blocked, private mode) and a
  missing or foreign preference leave the page as it is."
  (str "(function(){try{var p=localStorage.getItem(\"clogem-lang\"),"
       "d=JSON.parse(document.getElementById(\"clogem-lang-data\").textContent),"
       "a=d.alternates;"
       "if(!/[?&]variant=/.test(location.search)&&p&&p!==d.lang&&Object.prototype.hasOwnProperty.call(a,p))location.replace(a[p].url)}"
       "catch(e){}})();"))

(defn lang-head
  "The `<head>` part of D-P3-13/14: the page's `lang-data` as
  `<script type=\"application/json\" id=\"clogem-lang-data\">`, the inline
  redirect under `:redirect`, and js/lang.js (deferred) on every page of a
  multilingual site — it is what stores the switcher's choice, which
  `:ignore` keeps too."
  [ctx]
  (let [cfg (:cfg ctx)]
    (when (multilingual? cfg)
      (let [data (lang-data ctx)]
        (list
         (when data
           [:script {:type "application/json" :id "clogem-lang-data"} (h/raw (script-json data))])
         (when (and data (= :redirect (preference cfg)))
           [:script (h/raw redirect-script)])
         [:script {:src (asset-href ctx "js/lang.js") :defer true}])))))

;; ---------------------------------------------------------------------------
;; Comments (§6.8, D-P3-15)

(def giscus-client "https://giscus.app/client.js")

(defn comments?
  "Does this page carry the giscus widget? An article page — a tree article
  or a post, never a catalogue (nor a page that asked for one), a home or an
  index — on a site with `:comments {:provider :giscus}`, unless the PRIMARY
  variant says `comment: false` (§6.2: the primary decides; doctor warns when
  the variants disagree)."
  [{:keys [cfg group page-kind]}]
  (boolean
   (and (= :giscus (get-in cfg [:comments :provider]))
        group
        (= :article page-kind)
        (nil? (:page-component group))
        (not (false? (get-in group [:variants (:primary group) :front-matter :comment]))))))

(defn giscus-theme
  "`data-theme` from `:theme :default-mode` — the theme the widget starts in
  when js/comments.js has not run. comments.js replaces it with the stored
  mode's before client.js runs (the scripts are deferred, in order), re-sends
  it on the iframe's first message, and follows the toggle — the same
  mapping as here."
  [cfg]
  (case (get-in cfg [:theme :default-mode])
    :light "light"
    ;; :read is a light sepia palette: a dark widget under it would clash
    :read  "light"
    :dark  "dark"
    "preferred_color_scheme"))

(defn comments
  "D-P3-15: one giscus thread per article IDENTITY. `data-term` is the
  permalink exactly as `/pages/xxxxxx/` — no base, no language prefix — so
  every variant of an article opens the same discussion; `data-strict`
  stops fuzzy matching from merging unrelated threads; `data-lang` is the
  page locale's `:giscus` (`ms` and `ta` → `en`: giscus 404s on both)."
  [{:keys [cfg lang group] :as ctx}]
  (when (comments? ctx)
    (let [c (:comments cfg)]
      [:section.clogem-comments
       [:h2 (i18n/tr ctx :comments/title)]
       [:div.giscus]
       [:script {:src giscus-client
                 :data-repo (str (:repo c))
                 :data-repo-id (str (:repo-id c))
                 :data-category (str (:category c))
                 :data-category-id (str (:category-id c))
                 :data-mapping "specific"
                 :data-term (str (:permalink group))
                 :data-strict "1"
                 :data-reactions-enabled "1"
                 :data-emit-metadata "0"
                 :data-input-position "bottom"
                 :data-theme (giscus-theme cfg)
                 :data-lang (str (get-in cfg [:langs :locales lang :giscus]))
                 :data-loading "lazy"
                 :crossorigin "anonymous"
                 ;; deferred, not async: deferred scripts execute in document
                 ;; order, so js/comments.js (in <head>) sets data-theme from
                 ;; the stored colour mode before client.js reads currentScript
                 :defer true}]])))

;; ---------------------------------------------------------------------------
;; Colour modes (D-P4-2)

(def mode-script
  "The inline head script of D-P4-2, BYTE-IDENTICAL on every page so one CSP
  `sha256-…` covers the whole site (documented in DESIGN.md §6.8 and
  docs/02.Reference/50.configuration-and-security.md; pinned in theme_modes_test). Runs before
  any stylesheet is linked:

    - the mode is `localStorage['clogem-mode']` when that holds one of
      auto|light|dark|read — read inside try/catch, since storage can be
      blocked — else `<html data-default-mode>` (from `:theme
      :default-mode`), else auto;
    - it sets `<html data-mode>` to the mode, and replaces the server's
      `theme-mode-*` class with the RESOLVED mode: auto becomes
      theme-mode-light or theme-mode-dark from `prefers-color-scheme`;
    - while `data-mode` is auto, an OS change re-applies it, live
      (`addListener` for Safari before 14).

  Without JS the server's `theme-mode-<default>` stays, and
  `.theme-mode-auto` follows the OS through theme.css's media query."
  (str "(function(){var d=document.documentElement,v=/^(auto|light|dark|read)$/,"
       "q=window.matchMedia&&matchMedia(\"(prefers-color-scheme: dark)\"),m;"
       "try{m=localStorage.getItem(\"clogem-mode\")}catch(e){}"
       "if(!v.test(m))m=d.getAttribute(\"data-default-mode\");if(!v.test(m))m=\"auto\";"
       "d.setAttribute(\"data-mode\",m);"
       "function a(){var n=d.getAttribute(\"data-mode\");if(n==\"auto\")n=q&&q.matches?\"dark\":\"light\";"
       "d.className=(d.className.replace(/(^|\\s)theme-mode-\\S+/g,\"\")+\" theme-mode-\"+n).trim()}"
       "a();q&&(q.addEventListener?q.addEventListener(\"change\",a):q.addListener(a))})();"))

(defn mode-script-hash
  "The CSP source for `mode-script`: `'sha256-<base64>'`."
  []
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (str "'sha256-" (.encodeToString (java.util.Base64/getEncoder)
                                     (.digest md (.getBytes ^String mode-script "UTF-8")))
         "'")))


;; ---------------------------------------------------------------------------
;; Document

(defn seo-head
  "The `<head>` tags of D-P3-2 and D-P3-3, from the page's `:seo`
  (`clogem.render/seo-info`), or nothing when the page has none:

    - `rel=canonical`, self-referencing;
    - one `rel=alternate hreflang` per member of the page's equivalence set,
      itself included, plus `x-default` → the bare URL — only on a page that
      has a set (pagination past page 1 has none);
    - `og:locale` from the language's `:og`, and one `og:locale:alternate`
      per other language in the set;
    - Atom autodiscovery for the page's own language, when that feed exists.

  The links need an absolute URL, so a site with no `:site :url` gets none
  of them (D-P3-1); `og:locale` names a language, not a URL, and is emitted
  either way."
  [{:keys [cfg lang seo model]}]
  (when seo
    (let [url? (config/site-url-root cfg)
          abs  #(config/absolute-url cfg %)
          alts (when (get-in cfg [:seo :hreflang] true) (:alternates seo))
          og   (config/og-locale cfg lang)]
      (concat
       (when url?
         (concat
          [[:link {:rel "canonical" :href (abs (:canonical seo))}]]
          (for [[l u] alts]
            [:link {:rel "alternate" :hreflang (config/html-lang cfg l) :href (abs u)}])
          (when (seq alts)
            [[:link {:rel "alternate" :hreflang "x-default" :href (abs (:x-default seo))}]])))
       (when og
         (cons [:meta {:property "og:locale" :content og}]
               (for [o (distinct (keep (fn [[l _]] (config/og-locale cfg l)) (:alternates seo)))
                     :when (not= o og)]
                 [:meta {:property "og:locale:alternate" :content o}])))
       (when (contains? (:feed-langs model) lang)
         [[:link {:rel "alternate" :type "application/atom+xml"
                  :hreflang (config/html-lang cfg lang)
                  :title (str (i18n/resolve-str {:cfg cfg :lang lang} (get-in cfg [:site :title])))
                  :href (u/url-encode-path (seo/feed-uri cfg lang))}]])))))

;; ---------------------------------------------------------------------------
;; Verification and analytics

(defn verification-head
  "One `<meta name=\"google-site-verification\">` per `:seo :verification
  :google` token and one `<meta name=\"msvalidate.01\">` per `:bing`
  token (`config/check-verification!` normalizes each to a vector)."
  [cfg]
  (let [v (get-in cfg [:seo :verification])]
    (concat
     (for [t (:google v)] [:meta {:name "google-site-verification" :content t}])
     (for [t (:bing v)]   [:meta {:name "msvalidate.01" :content t}]))))

(defn- camel
  "`:hash-based-routing` → \"hashBasedRouting\": plausible.init's spelling."
  [k]
  (if (keyword? k)
    (let [[w & ws] (str/split (name k) #"-")]
      (apply str w (map str/capitalize ws)))
    (str k)))

(defn plausible-init
  "`:analytics :init` formatted for `plausible.init`: every option name is
  camelCased (including nested `:file-downloads` options), while keys inside
  `:custom-properties` remain verbatim user data. Unknown keys rejected by
  `config/known-keys` are omitted."
  [init]
  (let [known? (fn [path k] (= :ok (get-in config/known-keys [path k])))]
    (into (sorted-map)
          (for [[k v] init
                :when (known? [:analytics :init] k)]
            [(camel k)
             (cond
               (= :custom-properties k) v
               (map? v) (into (sorted-map)
                              (for [[k2 v2] v
                                    :when (or (nil? (get config/known-keys [:analytics :init k]))
                                              (known? [:analytics :init k] k2))]
                                [(camel k2) v2]))
               :else v)]))))

(defn analytics-attrs
  "The data-* attributes of the analytics loader's tag (all strings), or
  nil when the page loads no analytics (`config/analytics`)."
  [cfg]
  (when-let [{:keys [provider id domain src website-id init consent-default respect-dnt]}
             (config/analytics cfg)]
    (merge {:data-provider (name provider)
            :data-host (config/site-host cfg)
            :data-respect-dnt (str (boolean respect-dnt))
            :data-src src}
           (case provider
             :ga4       (cond-> {:data-id id}
                          (= :denied consent-default) (assoc :data-consent-default "denied"))
             :plausible (if domain
                          {:data-domain domain}
                          {:data-init (json/generate-string (plausible-init (or init {})))})
             :umami     {:data-website-id website-id}))))

(defn analytics-head
  "Deferred `js/analytics.js` loader configured via data-* attributes on
  every page built through `document` when an analytics provider is active
  outside `bb dev`."
  [{:keys [cfg] :as ctx}]
  (when-let [attrs (analytics-attrs cfg)]
    [:script (merge {:src (asset-href ctx "js/analytics.js") :defer true} attrs)]))

(defn- theme-swatch-svg
  "Dual-tone 16×16 SVG swatch dot for a theme descriptor, using presentation
  `fill` attributes so zero inline `style=` is emitted and strict `style-src
  'self'` CSP policies pass."
  [{:keys [swatch surface]}]
  [:svg.clogem-theme-picker__dot {:viewBox "0 0 16 16" :aria-hidden "true"}
   [:circle.clogem-theme-picker__surface {:cx "8" :cy "8" :r "7" :fill surface}]
   [:path.clogem-theme-picker__swatch {:d "M8 1a7 7 0 0 1 0 14z" :fill swatch}]
   [:circle.clogem-theme-picker__ring {:cx "8" :cy "8" :r "6.5" :fill "none"}]])

(defn theme-picker
  "Fixed bottom-left theme preset indicator and upward-opening popover menu,
  emitted only when `(themes/switcher? cfg)` is true (`>= 2` selectable
  themes). Degrades cleanly to `?theme=<id>` links when JavaScript is disabled."
  [{:keys [cfg] :as ctx}]
  (when (themes/switcher? cfg)
    (let [active-id (themes/active-preset cfg)
          options   (themes/selectable cfg)
          active    (or (some #(when (= active-id (:id %)) %) options)
                        (first options))
          act-lbl   (themes/theme-label ctx active)
          btn-tmpl  (i18n/tr ctx :theme/picker-button)
          btn-aria  (i18n/tr ctx :theme/picker-button {:theme act-lbl})
          grp-label (i18n/tr ctx :theme/picker-label)]
      [:div.clogem-theme-picker
       (merge (pagefind ctx :data-pagefind-ignore)
              {:data-default-theme active-id
               :data-label btn-tmpl})
       [:details.clogem-theme-picker__details
        [:summary.clogem-theme-picker__trigger {:aria-label btn-aria}
         (theme-swatch-svg active)
         [:span.clogem-theme-picker__current act-lbl]
         (icons/icon ctx :chevron-down {:class "clogem-theme-picker__caret"})]
        (into [:div.clogem-theme-picker__menu {:role "group" :aria-label grp-label}]
              (for [{:keys [id swatch surface] :as opt} options
                    :let [lbl  (themes/theme-label ctx opt)
                          desc (themes/theme-desc ctx opt)
                          cur? (= id active-id)]]
                [:a (cond-> {:class (str "clogem-theme-picker__option"
                                         (when cur? " is-active"))
                             :href (str "?theme=" id)
                             :data-clogem-theme id
                             :data-theme-label lbl
                             :data-theme-swatch swatch
                             :data-theme-surface surface}
                      cur? (assoc :aria-current "true"))
                 (theme-swatch-svg opt)
                 [:span.clogem-theme-picker__text
                  [:span.clogem-theme-picker__name lbl]
                  (when desc
                    [:span.clogem-theme-picker__desc desc])]]))]])))

(defn back-to-top
  "Back-to-top button emitted last in `<body>` on every navbar page unless
  `:theme :back-to-top` is false. Rendered `hidden` and revealed by
  `js/nav.js` once scrolled past 100 px, so no-JS pages show no dead control."
  [{:keys [cfg] :as ctx}]
  (when-not (false? (get-in cfg [:theme :back-to-top]))
    [:button.clogem-back-to-top {:type "button" :hidden true
                                 :aria-label (i18n/tr ctx :page/back-to-top)
                                 :title (i18n/tr ctx :page/back-to-top)}
     (icons/icon ctx :arrow-up)]))

(def class-token-re
  "A `pageClass` token: a CSS class name that needs no escaping."
  #"[A-Za-z_][A-Za-z0-9_-]*")

(defn page-classes
  "Front matter `pageClass` (vdoing's Layout.vue) — a whitespace-separated
  string or sequence of strings — validated and returned as distinct CSS class
  tokens for `<body class>`. Reads `:page-fm` in `ctx` (home `index.md` or
  `@pages/*`) or the article variant's front matter. Invalid values or tokens
  emit one warning per source file (`:page-file` or `:rel-path`) and are
  dropped."
  [{:keys [variant] :as ctx}]
  (let [[fm file] (if (contains? ctx :page-fm)
                    [(:page-fm ctx) (:page-file ctx)]
                    [(:front-matter variant) (:rel-path variant)])
        v     (get fm :pageClass)
        warn! (fn [msg] (when file (diag/warn! file msg)) nil)
        split #(remove str/blank? (str/split (str/trim %) #"\s+"))]
    (when (some? v)
      (if-let [toks (cond (string? v) (split v)
                          (and (sequential? v) (every? string? v)) (mapcat split v))]
        (distinct
         (filter (fn [t]
                   (or (re-matches class-token-re t)
                       (warn! (str "front matter pageClass: " (pr-str t) " is not a class name "
                                   "(a letter or _, then letters, digits, - or _); it is dropped."))))
                 toks))
        (warn! (str "front matter pageClass: " (pr-str v)
                    " is not a string or a list of strings; it is ignored."))))))

(defn- page-fm-and-file
  "Return `[fm file]` for front-matter options read during `document`."
  [{:keys [variant] :as ctx}]
  (if (contains? ctx :page-fm)
    [(:page-fm ctx) (:page-file ctx)]
    [(:front-matter variant) (:rel-path variant)]))

(defn page-table-opts
  "Effective `{:overflow :scroll|:fit, :sticky-columns n}` for this page,
  merging any front matter `tables:` override over `(config/table-opts cfg)`."
  [{:keys [cfg] :as ctx}]
  (let [[fm file] (page-fm-and-file ctx)]
    (config/resolve-page-tables cfg fm (fn [msg] (when file (diag/warn! file msg)) nil))))

(defn page-sticky-line-numbers?
  "Effective `:sticky-line-numbers` boolean for this page, merging any front
  matter `sticky-line-numbers:` / `stickyLineNumbers:` override over
  `(config/sticky-line-numbers? cfg)`."
  [{:keys [cfg] :as ctx}]
  (let [[fm file] (page-fm-and-file ctx)]
    (config/resolve-page-sticky-line-numbers cfg fm (fn [msg] (when file (diag/warn! file msg)) nil))))

(defn document
  "Wrap body hiccup in a complete HTML document.

  `<html lang>` is the page's own language — which Pagefind reads to pick an
  index, so it is not decoration (§6.4 rule 2)."
  [{:keys [cfg lang title] :as ctx} & body]
  (let [loc        (config/locale cfg lang)
        math?      (math-page? ctx body)
        {tbl-ov :overflow tbl-sticky :sticky-columns} (page-table-opts ctx)
        sticky-ln? (page-sticky-line-numbers? ctx)
        body       (apply-content-indent cfg body)]
    ;; D-P4-2: the mode and style classes live on <html>, where the head
    ;; script can set them before <body> exists; data-default-mode is what
    ;; it falls back to. `data-theme`, `data-table-*`, and `data-code-sticky-ln`
    ;; are emitted ONLY when non-default so default builds stay byte-identical.
    [:html (cond-> {:lang (config/html-lang cfg lang)
                    :dir  (name (or (:dir loc) :ltr))
                    :class (str "theme-mode-" (name (default-mode cfg))
                                " theme-style-" (name (page-style cfg)))
                    :data-default-mode (name (default-mode cfg))}
             (themes/themes-css? cfg)
             (assoc :data-theme (themes/active-preset cfg))

             (= :fit tbl-ov)
             (assoc :data-table-overflow "fit")

             (and (= :scroll tbl-ov) (pos? tbl-sticky))
             (assoc :data-table-sticky (str tbl-sticky))

             sticky-ln?
             (assoc :data-code-sticky-ln "true"))
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
      ;; scrollbars and form controls follow the resolved mode (theme.css
      ;; sets color-scheme per mode class)
      [:meta {:name "color-scheme" :content "light dark"}]
      ;; before every stylesheet, so the first frame is already in the mode
      [:script (h/raw mode-script)]
      [:meta {:name "generator" :content (str "clogem-press " (:clogem/version cfg))}]
      [:title (str title
                   (when-let [st (i18n/resolve-str ctx (get-in cfg [:site :title]))]
                     (when (not= st title) (str " · " st))))]
      (when-let [d (u/blank->nil (i18n/resolve-str ctx (get-in cfg [:site :description])))]
        [:meta {:name "description" :content d}])
      ;; Search console ownership verification tags (redirect stubs never pass through `document`)
      (verification-head cfg)
      ;; 404 and explicit non-indexed pages
      (when (:noindex? ctx) [:meta {:name "robots" :content "noindex"}])
      (seo-head ctx)
      ;; Stored language preference, banner payload, and inline `:redirect` before stylesheets
      (lang-head ctx)
      [:link {:rel "stylesheet" :href (asset-href ctx "css/theme.css")}]
      ;; Optional visual identity rules (`css/identity.css`) and `js/bodybg.js` when configured
      (identity/head ctx)
      ;; :static-pages: jump button & hash-overlay rules only when configured
      (when (static-pages/any-entries? cfg)
        [:link {:rel "stylesheet" :href (asset-href ctx "css/static-pages.css")}])
      ;; Syntax-highlighting token palette, emitted only when highlighting is enabled
      (when (assets/version cfg assets/highlight-css)
        [:link {:rel "stylesheet" :href (asset-href ctx assets/highlight-css)}])
      ;; Self-hosted KaTeX + math layout/counter rules, emitted ONLY on pages with math
      (math-css-head ctx math?)
      ;; Self-hosted Tamil `@font-face` stylesheet; `:system` sites link no font CSS or font bytes
      (when (= :self-hosted (get-in cfg [:theme :fonts :tamil]))
        [:link {:rel "stylesheet" :href (asset-href ctx "fonts/tamil.css")}])
      ;; Multi-theme preset overrides (`css/themes.css`) and user custom-theme
      ;; stylesheets (`themes/<id>.css`), linked before `overrides/custom.css`
      (when (themes/themes-css? cfg)
        (cons [:link {:rel "stylesheet" :href (asset-href ctx "css/themes.css")}]
              (for [{:keys [asset-rel]} (themes/custom-css-files cfg)]
                [:link {:rel "stylesheet" :href (asset-href ctx asset-rel)}])))
      ;; Configurable `:code-font` external stylesheet(s) and generated `css/code-font.css`
      (for [url (code-font/stylesheets cfg)]
        [:link {:rel "stylesheet" :href (if (str/starts-with? url "/") (markdown/with-base cfg url) url)}])
      (when (assets/version cfg assets/code-font-css)
        [:link {:rel "stylesheet" :href (asset-href ctx assets/code-font-css)}])
      ;; Pagefind Component UI assets; omitted completely under `:search {:provider :none}`
      (when (search/enabled? cfg)
        (list
         [:link {:rel "stylesheet" :href (search-href ctx "pagefind-component-ui.css")}]
         ;; Cross-language search checkbox styles, loaded after Pagefind's stylesheet
         (when (search-merge-data ctx)
           [:link {:rel "stylesheet" :href (asset-href ctx "css/search-all.css")}])
         [:script {:src (search-href ctx "pagefind-component-ui.js") :type "module"}]
         ;; Module scripts and deferred scripts run in document order, so `js/search.js`
         ;; executes after Pagefind registers its custom elements
         (when (search-ui-strings ctx)
           [:script {:src (asset-href ctx "js/search.js") :defer true}])
         ;; Runs after Pagefind's module and `js/search.js`'s `setTranslations` modal creation
         (when (search-merge-data ctx)
           [:script {:src (asset-href ctx "js/search-all.js") :defer true}])))
      ;; `:head-extra` tags and `js/window.js` (when window modules are present), before custom.css
      (modules/head ctx)
      ;; User override stylesheet (`overrides/custom.css`), linked last so equal-specificity rules win
      (when (assets/version cfg assets/custom-css)
        [:link {:rel "stylesheet" :href (asset-href ctx assets/custom-css)}])
      ;; Colour-mode toggle and `window.clogem.getMode` / `setMode`
      [:script {:src (asset-href ctx "js/mode.js") :defer true}]
      ;; Mobile navigation drawer, dropdown dismissal, and sidebar collapse
      [:script {:src (asset-href ctx "js/nav.js") :defer true}]
      ;; Multi-column sticky Markdown tables (`:sticky-columns >= 2` only; 0 and 1 ship 0 JS)
      (when (>= tbl-sticky 2)
        [:script {:src (assets/href (assoc cfg :clogem/tables-js? true) "js/tables.js") :defer true}])
      ;; Interactive theme preset picker (`?theme=<id>` URL query persistence)
      (when (themes/switcher? cfg)
        [:script {:src (asset-href ctx "js/themes.js") :defer true}])
      ;; :static-pages: full-viewport hash router (#/ or #/cv/) when configured
      (when (static-pages/hash-entries? cfg)
        [:script {:src (asset-href ctx "js/static-pages.js") :defer true}])
      ;; `window.clogem.setCommentsTheme` bridge for giscus iframes
      (when (comments? ctx)
        [:script {:src (asset-href ctx "js/comments.js") :defer true}])
      ;; Self-hosted scroll-spy on pages with a TOC or multi-language articles that may swap one in
      (when (or (toc? ctx) (and (article-langs? ctx) (right-menu-bar? cfg)))
        [:script {:src (asset-href ctx "js/toc.js") :defer true}])
      (code-head ctx)
      ;; Self-hosted KaTeX runtime and config JSON, emitted ONLY on pages with math
      (math-js-head ctx math?)
      ;; Analytics loader last so third-party telemetry never competes with page resources
      (analytics-head ctx)]
     (-> [:body {:class (str "lang-" (name lang)
                             (when-let [k (:page-kind ctx)] (str " page-" (name k)))
                             ;; appended after `page-<kind>` so `page-<kind>` remains the first `page-` token
                             (apply str (map #(str " " %) (page-classes ctx))))}
          (search-config ctx)]
         (into body)
         ;; Fixed background layer when `:theme :body-bg-img` is configured
         (conj (identity/body-bg ctx))
         ;; Floating bottom-left / bottom-right htmlModules windows (`:window-lb`, `:window-rb`)
         (into (modules/windows ctx))
         ;; Bottom-left theme preset indicator & popover (`:theme :presets`), when >= 2 themes
         (cond-> (themes/switcher? cfg)
           (conj (theme-picker ctx)))
         ;; every page built here has the navbar; outside it, which is the
         ;; containing block of anything fixed inside it
         (conj (back-to-top ctx))
         (cond-> (static-pages/hash-entries? cfg)
           (conj [:div.clogem-static-mounts
                  (merge (pagefind ctx :data-pagefind-ignore)
                         {:hidden true
                          :data-mounts (json/generate-string (static-pages/hash-mount-descriptors ctx))
                          :data-back-label (str "← " (i18n/tr ctx :nav/home))})])))]))

(defn page
  "A page with no sidebar tree — home, index, catalogue and paginated pages
  show none (D-P2-1): navbar, a single-column shell, footer."
  [ctx & main]
  (document (assoc ctx :has-code? (has-code? main))
            (navbar ctx)
            [:div.clogem-shell.clogem-shell--single
             (into [:main.clogem-main] main)]
            (footer ctx)))

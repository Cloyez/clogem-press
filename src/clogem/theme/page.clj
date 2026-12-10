;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.theme.page
  "Page templates: article, home, and the redirect stub."
  (:require [clogem.config :as config]
            [clogem.theme.identity :as identity]
            [clogem.theme.layout :as layout]
            [clogem.theme.modules :as modules]
            [clogem.theme.parity :as parity]
            [clogem.util :as u]))

(defn article
  [{:keys [group variant] :as ctx} content-hiccup]
  ;; No in-page fallback notice: every article page IS the variant in its own
  ;; language, so there was never a case to show one (the old `fallback?`
  ;; was always false). An untranslated article is flagged where the reader
  ;; meets it — on the switcher entry (layout/lang-switcher) and on index
  ;; rows (layout/fallback-badge).
  (layout/document
     (assoc ctx :title (:title variant))
     (layout/navbar (assoc ctx :sidebar? (layout/sidebar? ctx)))
     (layout/shell
      ctx
      [:main.clogem-main (layout/content-bg ctx)
       (layout/sidebar-toggle ctx)
       (layout/breadcrumbs ctx group)
       (layout/article-lang-switcher ctx "clogem-article-langs--inline")
       ;; D-P3-9: only an article's own body is indexed; once any page
       ;; carries data-pagefind-body, Pagefind skips every page that does
       ;; not, so homes, index and pagination pages drop out by themselves
       [:article.clogem-article
        (layout/pagefind ctx :data-pagefind-body)
        ;; P4-E1a: the title badge, chosen by the identity permalink
        [:h1 (identity/title-badge ctx (:permalink group))
         (layout/result-title ctx (:title variant)) (layout/title-tag ctx variant)]
        (layout/article-info ctx group variant)
        ;; P4-E1b: vdoing's pageT, above the content
        (modules/page-slot ctx :page-t)
        [(if (true? (get-in ctx [:cfg :markdown :indent-first-line]))
           :div.clogem-content.clogem-content--indent
           :div.clogem-content)
         (layout/search-terms ctx group) content-hiccup]]
       ;; P4-E1b: vdoing's pageB, right after the article
       (modules/page-slot ctx :page-b)
       ;; Task E2: vdoing's PageEdit, between the article and PageNav
       (parity/page-edit ctx)
       (layout/prev-next ctx)
       (layout/page-buttons ctx)
       (layout/comments ctx)
       ;; Task E2: vdoing's UpdateArticle, the 3 newest other articles
       (parity/update-bar ctx)])
     (layout/footer ctx)))

(defn redirect-stub
  "D-10 / D-15: a retired or de-canonicalized URL redirects rather than 404s.
  `<meta http-equiv=\"refresh\">` is all a static host can offer — GitHub Pages
  does not allow custom headers.

  No `rel=canonical` (D-P3-2): the stub is `noindex`, and a canonical beside
  noindex is the conflicting signal Google's guidance says not to send; the
  refresh is the redirect. A stub is never in an hreflang set or the sitemap,
  though under `:prefix-default? true` it IS the target of every set's
  `x-default`, which is the redirector role Google describes for it.
  `<html lang>` is the site default language's, not a hard-coded `en`."
  [cfg target]
  ;; the target is a site path, base included: percent-encoded like every
  ;; other emitted URL (P4-D.4 item 4: `/my docs/` was emitted raw)
  (let [url (u/url-encode-path target)]
    [:html {:lang (config/html-lang cfg (config/default-lang cfg))}
     [:head
      [:meta {:charset "utf-8"}]
      [:meta {:http-equiv "refresh" :content (str "0; url=" url)}]
      [:meta {:name "robots" :content "noindex"}]
      [:title "Redirecting…"]]
     [:body [:p "Redirecting to " [:a {:href url} target] "…"]]]))

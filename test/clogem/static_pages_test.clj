;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.static-pages-test
  "Unit and integration tests for `:static-pages` third-party static HTML / CV
  bundle integration (`clogem.static-pages`), smart path rewriting, collision
  validation, UI jump buttons, hash-prefix (`#/`) full-viewport router, and
  `bb dev` / `bb serve` static subpath serving."
  (:require [babashka.fs :as fs]
            [babashka.process :as bp]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.dev :as dev]
            [clogem.diag :as diag])
  (:import [java.util Arrays]))

;; ---------------------------------------------------------------------------
;; Helpers (temp directories only — zero dependency on showcase/)

(def ^:private en-article
  "---\ntitle: Hello Guide\ndate: \"2026-03-01 00:00:00\"\npermalink: /pages/t00001/\ncategories:\n  - Guide\ntags:\n  - Clojure\n---\n\n## Introduction\n\nWelcome to the blog.\n")

(def ^:private zh-article
  "---\ntitle: 你好指南\ndate: \"2026-03-01 00:00:00\"\npermalink: /pages/t00001/\ncategories:\n  - Guide\ntags:\n  - Clojure\n---\n\n## 简介\n\n欢迎来到博客。\n")

(def ^:private base-site-edn
  {:site      {:title {:en "Test Blog" :zh-Hans "测试博客"}
               :url   "https://blog.example"}
   :langs     {:default  :en
               :priority [:en :zh-Hans]
               :locales  {:en      {:label "English" :html-lang "en" :giscus "en" :dir :ltr :og "en_US"}
                          :zh-Hans {:label "简体中文" :html-lang "zh-Hans" :giscus "zh-CN" :dir :ltr :og "zh_CN"}
                          :zh-Hant nil :fr nil :de nil :es nil :pt nil :it nil :ms nil :ta nil}}
   :content   {:write-front-matter false}
   :theme     {:blogger {:avatar "/assets/avatar.svg"
                         :name   "Jane Doe"
                         :slogan {:en "Researcher & Engineer" :zh-Hans "研究员与工程师"}}}
   :search    {:provider :none}
   :highlight {:provider :none}})

(defn- with-temp-site
  "Create an isolated temp site with `edn` and `extra-files` ({rel -> string|bytes}),
  calling `(f site-dir out-dir)`."
  [edn extra-files f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-static-pages-test-"})]
    (try
      (spit (fs/file dir "site.edn") (pr-str edn))
      (fs/create-dirs (fs/path dir "content" "01.Guide"))
      (fs/create-dirs (fs/path dir "assets"))
      (spit (fs/file dir "assets" "avatar.svg") "<svg xmlns=\"http://www.w3.org/2000/svg\"/>")
      (spit (fs/file dir "content" "01.Guide" "10.hello.md") en-article)
      (spit (fs/file dir "content" "01.Guide" "10.hello.zh-Hans.md") zh-article)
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
        (mapv :message (:clogem/errors (ex-data e)))))))

(defn- try-sym-link!
  [link target]
  (try
    (fs/create-sym-link link target)
    true
    (catch java.io.IOException _ false)))

;; ---------------------------------------------------------------------------
;; 1. Subpath mode (:dir and :file), path rewriting, binary copying, and sweeps

(def ^:private sample-png-bytes
  (byte-array [0x89 0x50 0x4E 0x47 0x0D 0x0A 0x1A 0x0A 0x00 0x01 0x02 0x7F]))

(deftest subpath-mode-exports-dir-and-file-rewrites-paths-and-survives-sweeps
  (let [cv-html (str "<!DOCTYPE html><html><head>"
                     "<base href=\"/\">"
                     "<link rel=\"canonical\" href=\"https://old-cv.github.io//\">"
                     "<link rel=\"stylesheet\" href=\"/css/app.css\">"
                     "<link rel=\"stylesheet\" href=\"https://old-cv.github.io//css/print.css\">"
                     "<style>.hero { background: url(/img/me.png); }</style>"
                     "</head><body>"
                     "<a class=\"home\" href=\"/\">CV Home</a>"
                     "<a class=\"sub\" href=\"/sub/page.html\">Subpage</a>"
                     "<a class=\"blog\" href=\"/pages/t00001/\">Blog Post</a>"
                     "<a class=\"ext\" href=\"https://example.org/paper.pdf\">External</a>"
                     "<img src=\"/img/me.png\" srcset=\"/img/me.png 1x, /img/me@2x.png 2x\">"
                     "<script src=\"//cdn.example.org/lib.js\"></script>"
                     "</body></html>")
        cv-css  "@import \"/css/print.css\";\n.avatar { background-image: url('/img/me.png'); }\n"
        edn     (assoc base-site-edn
                       :static-pages
                       [{:id            "cv"
                         :dir           "static-pages/cv"
                         :prefix        "cv~/"
                         :rewrite-paths true
                         :label         {:en "Online CV" :zh-Hans "在线简历"}
                         :aria-label    {:en "Open Online CV" :zh-Hans "打开在线简历"}
                         :position      :both}
                        {:id            "onefile"
                         :file          "static-pages/single.html"
                         :prefix        "/resume~/"
                         :rewrite-paths false
                         :label         "OnePage"
                         :position      :navbar
                         :new-tab       true}])]
    (with-temp-site edn
      {"static-pages/cv/index.html"     cv-html
       "static-pages/cv/css/app.css"    cv-css
       "static-pages/cv/css/print.css"  "body { color: #111; }\n"
       "static-pages/cv/sub/page.html"  "<!doctype html><html><body><a href=\"/css/app.css\">css</a></body></html>"
       "static-pages/cv/img/me.png"     sample-png-bytes
       "static-pages/cv/img/me@2x.png"  sample-png-bytes
       "static-pages/single.html"       "<!doctype html><html><body><img src=\"/untouched.png\"></body></html>"}
      (fn [dir out]
        (testing "initial build exports subpath bundles, rewrites bundle-local root paths, and preserves binary bytes"
          (let [[printed ds] (run-build! dir out)]
            (is (empty? (diag/errors ds)) (pr-str ds))
            (is (re-find #"\(\d+ written, 0 unchanged\)" printed))
            (is (fs/regular-file? (fs/path out "cv~" "index.html")))
            (is (fs/regular-file? (fs/path out "cv~" "sub" "page.html")))
            (is (fs/regular-file? (fs/path out "resume~" "index.html")))
            ;; Binary bytes copied verbatim, never symlinked
            (is (not (fs/sym-link? (fs/path out "cv~" "img" "me.png"))))
            (is (Arrays/equals ^bytes sample-png-bytes
                               ^bytes (fs/read-all-bytes (fs/path out "cv~" "img" "me.png"))))
            ;; HTML & CSS smart path rewriting
            (let [exported-html (slurp (fs/file out "cv~" "index.html"))
                  exported-css  (slurp (fs/file out "cv~" "css" "app.css"))
                  sub-html      (slurp (fs/file out "cv~" "sub" "page.html"))
                  raw-single    (slurp (fs/file out "resume~" "index.html"))]
              (is (str/includes? exported-html "<base href=\"/cv~/\">"))
              (is (str/includes? exported-html "href=\"/cv~/css/app.css\""))
              (is (str/includes? exported-html "href=\"/cv~/css/print.css\"")
                  "baked canonical origin matching bundle top-level entry is rewritten too")
              (is (str/includes? exported-html "url(/cv~/img/me.png)"))
              (is (str/includes? exported-html "class=\"home\" href=\"/cv~/\""))
              (is (str/includes? exported-html "href=\"/cv~/sub/page.html\""))
              (is (str/includes? exported-html "src=\"/cv~/img/me.png\""))
              (is (str/includes? exported-html "srcset=\"/cv~/img/me.png 1x, /cv~/img/me@2x.png 2x\""))
              (is (str/includes? exported-html "href=\"/pages/t00001/\"")
                  "paths outside bundle top-entries (such as blog permalinks) stay untouched")
              (is (str/includes? exported-html "href=\"https://example.org/paper.pdf\""))
              (is (str/includes? exported-html "src=\"//cdn.example.org/lib.js\""))
              (is (str/includes? exported-css "@import \"/cv~/css/print.css\";"))
              (is (str/includes? exported-css "url('/cv~/img/me.png')"))
              (is (str/includes? sub-html "href=\"/cv~/css/app.css\""))
              (is (str/includes? raw-single "src=\"/untouched.png\"")
                  ":rewrite-paths false leaves HTML untouched"))
            ;; Subpath-only site ships static-pages.css, NOT static-pages.js
            (is (fs/regular-file? (fs/path out "clogem" "css" "static-pages.css")))
            (is (not (fs/exists? (fs/path out "clogem" "js" "static-pages.js"))))))

        (testing "UI jump links render in navbar and blogger card with localized labels and unencoded ~"
          (let [en-home (slurp (fs/file out "index.html"))
                zh-home (slurp (fs/file out "zh-Hans" "index.html"))]
            (is (str/includes? en-home "href=\"/cv~/\"") "~ must stay unencoded in href")
            (is (not (str/includes? en-home "%7E")) "~ must never be percent-encoded to %7E")
            (is (str/includes? en-home "aria-label=\"Open Online CV\""))
            (is (str/includes? en-home ">Online CV<"))
            (is (str/includes? zh-home "aria-label=\"打开在线简历\""))
            (is (str/includes? zh-home ">在线简历<"))
            (is (str/includes? en-home "clogem-blogger__static"))
            (is (re-find #"href=\"/resume~/\"[^>]*rel=\"noopener\"[^>]*target=\"_blank\"|href=\"/resume~/\"[^>]*target=\"_blank\"[^>]*rel=\"noopener\"" en-home))))

        (testing "incremental rebuild writes 0 changed files and stale-HTML sweep preserves static-pages HTML"
          (let [[printed _] (run-build! dir out)]
            (is (re-find #"\(0 written, \d+ unchanged\)" printed) printed)
            (is (not (str/includes? printed "removed")) printed)
            (is (fs/regular-file? (fs/path out "cv~" "index.html")))
            (is (fs/regular-file? (fs/path out "cv~" "sub" "page.html")))
            (is (fs/regular-file? (fs/path out "resume~" "index.html")))))

        (testing "--base /blog/ prefixes emitted links and mount-base while keeping dist/ file layout"
          (run-build! dir out {:base "/blog/"})
          (is (fs/regular-file? (fs/path out "cv~" "index.html")))
          (is (str/includes? (slurp (fs/file out "index.html")) "href=\"/blog/cv~/\""))
          (is (str/includes? (slurp (fs/file out "cv~" "index.html")) "href=\"/blog/cv~/css/app.css\"")))

        (testing "removing a static-pages entry sweeps its stale .html files on the next build"
          (spit (fs/file dir "site.edn") (pr-str (assoc edn :static-pages [])))
          (let [[printed _] (run-build! dir out)]
            (is (str/includes? printed "removed 3 stale pages"))
            (is (not (fs/exists? (fs/path out "cv~" "index.html"))))
            (is (not (fs/exists? (fs/path out "cv~" "sub" "page.html"))))
            (is (not (fs/exists? (fs/path out "resume~" "index.html"))))))))))

;; ---------------------------------------------------------------------------
;; 2. Hash mode (#/ and #/cv/), assets, no-inline-script invariant, and JS router

(deftest hash-mode-exports-to-underscore-static-and-runs-js-router-cleanly
  (let [edn (assoc base-site-edn
                   :static-pages
                   [{:id       "main-cv"
                     :dir      "static-pages/main"
                     :prefix   "#/"
                     :label    {:en "Main CV" :zh-Hans "主简历"}
                     :position :navbar}
                    {:id       "alt-cv"
                     :file     "static-pages/alt.html"
                     :prefix   "#/cv"
                     :label    {:en "Short CV" :zh-Hans "简版简历"}
                     :position :blogger}])]
    (with-temp-site edn
      {"static-pages/main/index.html"    "<!doctype html><html><head><link rel=\"stylesheet\" href=\"/css/s.css\"></head><body>Main</body></html>"
       "static-pages/main/css/s.css"     "body { background: url(/img/bg.svg); }"
       "static-pages/main/img/bg.svg"    "<svg/>"
       "static-pages/alt.html"           "<!doctype html><html><body>Alt CV</body></html>"}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)]
          (is (empty? (diag/errors ds)) (pr-str ds))
          (is (fs/regular-file? (fs/path out "_static" "main-cv" "index.html")))
          (is (fs/regular-file? (fs/path out "_static" "alt-cv" "index.html")))
          (is (fs/regular-file? (fs/path out "clogem" "css" "static-pages.css")))
          (is (fs/regular-file? (fs/path out "clogem" "js" "static-pages.js")))

          (testing "rewrites root-relative bundle paths to /_static/<id>/..."
            (is (str/includes? (slurp (fs/file out "_static" "main-cv" "index.html"))
                               "href=\"/_static/main-cv/css/s.css\""))
            (is (str/includes? (slurp (fs/file out "_static" "main-cv" "css" "s.css"))
                               "url(/_static/main-cv/img/bg.svg)")))

          (testing "renders data-mounts without inline <script> and links css + deferred js"
            (let [home-html (slurp (fs/file out "index.html"))
                  zh-html   (slurp (fs/file out "zh-Hans" "index.html"))
                  inlines   (map second (re-seq #"<script>(.*?)</script>" home-html))]
              (is (= 1 (count inlines)) "only the pinned colour-mode head script is inline")
              (is (re-find #"/clogem/css/static-pages\.css\?v=[0-9a-f]{8}" home-html))
              (is (re-find #"/clogem/js/static-pages\.js\?v=[0-9a-f]{8}" home-html))
              (is (str/includes? home-html "href=\"/#/\""))
              (is (str/includes? home-html "href=\"/#/cv/\""))
              (is (str/includes? home-html "class=\"clogem-static-mounts\""))
              (is (str/includes? zh-html "data-back-label=\"← 首页\"")))))

        (testing "js/static-pages.js matches #/ and #/cv/, ignores #heading, and restores state on Back"
          (when (fs/which "node")
            (let [js-src  (slurp "src/clogem/theme/resources/js/static-pages.js")
                  mounts  [{"id" "main-cv" "prefix" "#/" "src" "/_static/main-cv/" "label" "Main CV" "home" "/"}
                           {"id" "alt-cv" "prefix" "#/cv/" "src" "/_static/alt-cv/" "label" "Short CV" "home" "/"}]
                  harness (str "
var script = " (json/generate-string js-src) ";
var listeners = {};
var classes = new Set();
var bodyChildren = [];
function makeEl(tag) {
  var attrs = {}, handlers = {}, el = {
    tag: tag, className: '', textContent: '', children: [], parentNode: null,
    setAttribute: function(k, v) { attrs[k] = String(v); },
    getAttribute: function(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
    addEventListener: function(t, fn) { handlers[t] = fn; },
    appendChild: function(c) { c.parentNode = el; el.children.push(c); return c; },
    removeChild: function(c) { el.children = el.children.filter(function(x){ return x !== c; }); c.parentNode = null; },
    _attrs: attrs, _handlers: handlers
  };
  return el;
}
var holder = makeEl('div');
holder.setAttribute('data-mounts', " (json/generate-string (json/generate-string mounts)) ");
holder.setAttribute('data-back-label', '<- Home');
var body = makeEl('body');
var root = { classList: { add: function(c){ classes.add(c); }, remove: function(c){ classes.delete(c); }, contains: function(c){ return classes.has(c); } } };
var doc = {
  title: 'Test Blog',
  documentElement: root,
  body: body,
  querySelector: function(sel) { return sel.indexOf('.clogem-static-mounts') === 0 ? holder : null; },
  createElement: makeEl
};
var win = {
  location: { hash: '#introduction', pathname: '/', search: '' },
  history: { pushState: function(_s, _t, u) { win.location.hash = ''; win._pushed = u; } },
  addEventListener: function(t, fn) { listeners[t] = fn; }
};
new Function('window', 'document', script)(win, doc);
var s0 = { open: classes.has('clogem-static-open'), count: body.children.length, title: doc.title };
win.location.hash = '#/';
listeners.hashchange();
var s1 = { open: classes.has('clogem-static-open'), src: body.children[0].children[0].getAttribute('src'), title: doc.title };
win.location.hash = '#/cv';
listeners.hashchange();
var s2 = { open: classes.has('clogem-static-open'), src: body.children[0].children[0].getAttribute('src'), title: doc.title };
win.location.hash = '#heading-2';
listeners.hashchange();
var s3 = { open: classes.has('clogem-static-open'), count: body.children.length, title: doc.title };
win.location.hash = '#/about';
listeners.hashchange();
var back = body.children[0].children[1];
var s4Src = body.children[0].children[0].getAttribute('src');
back._handlers.click({ button: 0, preventDefault: function(){} });
var s4 = { srcBeforeClose: s4Src, openAfterClick: classes.has('clogem-static-open'), title: doc.title, pushed: win._pushed };
console.log(JSON.stringify([s0, s1, s2, s3, s4]));
")
                  tmp-js (fs/create-temp-file {:suffix ".js"})]
              (try
                (spit (fs/file tmp-js) harness)
                (let [res (bp/shell {:out :string :err :string :continue true} "node" (str tmp-js))
                      [s0 s1 s2 s3 s4] (json/parse-string (:out res) true)]
                  (is (zero? (:exit res)) (:err res))
                  (is (= {:open false :count 0 :title "Test Blog"} s0)
                      "#introduction heading anchor must not trigger static overlay")
                  (is (= {:open true :src "/_static/main-cv/" :title "Main CV"} s1))
                  (is (= {:open true :src "/_static/alt-cv/" :title "Short CV"} s2)
                      "#/cv longest-prefix match routes to alt-cv")
                  (is (= {:open false :count 0 :title "Test Blog"} s3)
                      "Browser Back / normal anchor tears down overlay and restores title")
                  (is (= {:srcBeforeClose "/_static/main-cv/#about"
                          :openAfterClick false
                          :title          "Test Blog"
                          :pushed         "/"}
                         s4)))
                (finally
                  (fs/delete-if-exists tmp-js))))))

        (testing "removing hash static-pages sweeps all files under dist/_static/"
          (spit (fs/file dir "site.edn") (pr-str (assoc edn :static-pages [])))
          (run-build! dir out)
          (is (not (fs/exists? (fs/path out "_static")))))))))

;; ---------------------------------------------------------------------------
;; 3. Collision detection & source containment security checks

(deftest rejects-prefix-collisions-and-unsafe-sources
  (with-temp-site base-site-edn
    {"static-pages/cv/index.html" "<h1>CV</h1>"
     "static-pages/no-index/a.js" "1"}
    (fn [dir _out]
      (let [outside (fs/create-temp-dir {:prefix "clogem-sp-outside-"})]
        (try
          (spit (fs/file outside "index.html") "<h1>secret</h1>")
          (doseq [[desc entry expected-re]
                  [["framework clogem/"       {:dir "static-pages/cv" :prefix "clogem/"}       #"framework reserved path `clogem`"]
                   ["framework _static/"      {:dir "static-pages/cv" :prefix "_static/"}      #"framework reserved path `_static`"]
                   ["framework pagefind/"     {:dir "static-pages/cv" :prefix "pagefind/"}     #"framework reserved path `pagefind`"]
                   ["framework assets/"       {:dir "static-pages/cv" :prefix "assets/"}       #"framework reserved path `assets`"]
                   ["permalink prefix pages/" {:dir "static-pages/cv" :prefix "pages/"}        #"permalink-prefix"]
                   ["active lang en/"         {:dir "static-pages/cv" :prefix "en/"}           #"active language URL prefix `/en/`"]
                   ["active lang zh-Hans/"    {:dir "static-pages/cv" :prefix "zh-Hans/"}      #"active language URL prefix `/zh-hans/`"]
                   ["enabled archives/"       {:dir "static-pages/cv" :prefix "archives/"}     #"enabled archives index path"]
                   ["enabled categories/"     {:dir "static-pages/cv" :prefix "categories/"}   #"enabled categories index path"]
                   ["traversal prefix"        {:dir "static-pages/cv" :prefix "../escape"}     #"traversal segments"]
                   ["hash without slash"      {:dir "static-pages/cv" :prefix "#intro"}        #"must start with \"#/\""]
                   ["source ../escape"        {:dir "../escape" :prefix "cv~/"}               #"safe relative path"]
                   ["source content/"         {:dir "content" :prefix "cv~/"}                 #"overlaps the content directory"]
                   ["source overrides/"       {:dir "overrides" :prefix "cv~/"}               #"overlaps the `overrides/` directory"]
                   ["source .git/"            {:dir ".git" :prefix "cv~/"}                    #"safe relative path|overlaps"]
                   ["source build out"        {:dir "dist" :prefix "cv~/"}                    #"overlaps the build output directory"]
                   ["missing index.html"      {:dir "static-pages/no-index" :prefix "cv~/"}   #"does not contain an `index\.html`"]
                   ["both :dir and :file"     {:dir "static-pages/cv" :file "static-pages/cv/index.html" :prefix "cv~/"} #"exactly one of `:dir` or `:file`"]]]
            (spit (fs/file dir "site.edn") (pr-str (assoc base-site-edn :static-pages [entry])))
            (let [errs (doctor-errors dir)]
              (is (seq errs) (str desc " should report an error"))
              (is (some #(re-find expected-re %) errs)
                  (str desc " -> got: " (pr-str errs)))))

          (when (try-sym-link! (fs/path dir "static-pages" "escaped-link") outside)
            (spit (fs/file dir "site.edn")
                  (pr-str (assoc base-site-edn :static-pages [{:dir "static-pages/escaped-link" :prefix "cv~/"}])))
            (let [errs (doctor-errors dir)]
              (is (some #(re-find #"outside the site directory" %) errs)
                  (str "symlink escaping site-dir rejected: " (pr-str errs)))))
          (finally
            (fs/delete-tree outside)))))))

;; ---------------------------------------------------------------------------
;; 4. Dev server subpath serving, trailing-slash redirect, MIME types, and watching

(deftest dev-handler-serves-subpaths-redirects-bare-dir-and-watches-sources
  (let [edn (assoc base-site-edn
                   :static-pages
                   [{:id "cv" :dir "static-pages/cv" :prefix "cv~/" :label "CV"}
                    {:id "one" :file "static-pages/one.html" :prefix "#/"}])]
    (with-temp-site edn
      {"langs.edn"                       "[:en :zh-Hans]\n"
       "static-pages/cv/index.html"      "<!doctype html><html><body><h1>Online CV</h1></body></html>"
       "static-pages/cv/resume.pdf"      "%PDF-1.4"
       "static-pages/cv/font.ttf"        "ttf-bytes"
       "static-pages/cv/site.webmanifest" "{\"name\":\"CV\"}"
       "static-pages/one.html"           "<!doctype html><html><body>One</body></html>"}
      (fn [dir out]
        (run-build! dir out)
        (let [h (dev/make-handler out {})]
          (testing "/cv~/ serves index.html with 200 and text/html"
            (let [r (h {:uri "/cv~/" :request-method :get :headers {"host" "localhost"}})]
              (is (= 200 (:status r)))
              (is (= "text/html; charset=utf-8" (get-in r [:headers "Content-Type"])))
              (is (str/includes? (String. ^bytes (:body r) "UTF-8") "<h1>Online CV</h1>"))))

          (testing "/cv~ without trailing slash redirects to /cv~/ preserving ~ and query string"
            (let [r1 (h {:uri "/cv~" :request-method :get :headers {"host" "localhost"}})
                  r2 (h {:uri "/cv~?tab=pubs" :request-method :get :headers {"host" "localhost"}})]
              (is (contains? #{301 302} (:status r1)))
              (is (= "/cv~/" (get-in r1 [:headers "Location"])))
              (is (contains? #{301 302} (:status r2)))
              (is (= "/cv~/?tab=pubs" (get-in r2 [:headers "Location"])))))

          (testing "common static CV asset MIME types are served accurately"
            (is (= "application/pdf"
                   (get-in (h {:uri "/cv~/resume.pdf" :request-method :get}) [:headers "Content-Type"])))
            (is (= "font/ttf"
                   (get-in (h {:uri "/cv~/font.ttf" :request-method :get}) [:headers "Content-Type"])))
            (is (= "application/manifest+json; charset=utf-8"
                   (get-in (h {:uri "/cv~/site.webmanifest" :request-method :get}) [:headers "Content-Type"])))))

        (testing "watch-specs and watched-paths include langs.edn and static-pages dirs/files"
          (let [[cfg _] (diag/collecting (config/load-config (str dir)))
                specs   (dev/watch-specs cfg)
                wpaths  (set (map #(str (fs/normalize (fs/absolutize %))) (dev/watched-paths cfg)))
                cv-dir  (str (fs/normalize (fs/absolutize (fs/path dir "static-pages" "cv"))))
                one-f   (str (fs/normalize (fs/absolutize (fs/path dir "static-pages" "one.html"))))
                langs-f (str (fs/normalize (fs/absolutize (fs/path dir "langs.edn"))))]
            (is (contains? wpaths cv-dir))
            (is (contains? wpaths one-f))
            (is (contains? wpaths langs-f))
            (is (dev/watched-event? specs (str (fs/path cv-dir "index.html"))))
            (is (dev/watched-event? specs one-f))
            (is (dev/watched-event? specs langs-f))))))))

;; ---------------------------------------------------------------------------
;; 5. Optional hover `:tooltip` on `.clogem-static-jump` buttons

(deftest static-jump-optional-hover-tooltip
  (let [edn (assoc base-site-edn
                   :static-pages
                   [{:id       "default-none"
                     :file     "static-pages/a.html"
                     :prefix   "#/plain"
                     :label    {:en "Plain CV" :zh-Hans "纯按钮"}
                     :position :navbar}
                    {:id       "hash-prefix"
                     :file     "static-pages/b.html"
                     :prefix   "#/"
                     :label    {:en "Online CV" :zh-Hans "在线简历"}
                     :tooltip  :prefix
                     :position :both}
                    {:id       "subpath-prefix"
                     :dir      "static-pages/cv"
                     :prefix   "cv~/"
                     :label    {:en "Academic" :zh-Hans "学术主页"}
                     :tooltip  true
                     :position :navbar}
                    {:id       "localized-tip"
                     :file     "static-pages/c.html"
                     :prefix   "#/slides"
                     :label    {:en "Slides" :zh-Hans "讲稿"}
                     :tooltip  {:en "Route: #/slides/" :zh-Hans "路由：#/slides/"}
                     :position :blogger}])]
    (with-temp-site edn
      {"static-pages/a.html"        "<!doctype html><html><body>A</body></html>"
       "static-pages/b.html"        "<!doctype html><html><body>B</body></html>"
       "static-pages/c.html"        "<!doctype html><html><body>C</body></html>"
       "static-pages/cv/index.html" "<!doctype html><html><body>CV</body></html>"}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)]
          (is (empty? (diag/errors ds)) (pr-str ds))
          (let [en-html (slurp (fs/file out "index.html"))
                zh-html (slurp (fs/file out "zh-Hans" "index.html"))
                anchor-for (fn [html id]
                             (re-find (re-pattern (str "<a [^>]*data-static-id=\"" id "\"[^>]*>")) html))]
            (testing ":tooltip nil (default) omits data-tooltip completely"
              (let [a (anchor-for en-html "default-none")]
                (is (some? a))
                (is (not (str/includes? a "data-tooltip=")))))

            (testing ":tooltip :prefix and :tooltip true emit clean route prefixes"
              (is (str/includes? (str (anchor-for en-html "hash-prefix")) "data-tooltip=\"#/\""))
              (is (str/includes? (str (anchor-for zh-html "hash-prefix")) "data-tooltip=\"#/\""))
              (is (str/includes? (str (anchor-for en-html "subpath-prefix")) "data-tooltip=\"/cv~/\""))
              (is (str/includes? (str (anchor-for zh-html "subpath-prefix")) "data-tooltip=\"/cv~/\"")))

            (testing "subpath prefix tooltip includes configured :site :base"
              (let [out-base (fs/path dir "dist-base")]
                (run-build! dir out-base {:base "/docs/"})
                (let [b-html (slurp (fs/file out-base "index.html"))]
                  (is (str/includes? (str (anchor-for b-html "subpath-prefix")) "data-tooltip=\"/docs/cv~/\"")))))

            (testing "localized :tooltip map resolves per page language"
              (is (str/includes? (str (anchor-for en-html "localized-tip")) "data-tooltip=\"Route: #/slides/\""))
              (is (str/includes? (str (anchor-for zh-html "localized-tip")) "data-tooltip=\"路由：#/slides/\"")))

            (testing "invalid :tooltip value emits config diagnostic error"
              (spit (fs/file dir "site.edn")
                    (pr-str (assoc base-site-edn
                                   :static-pages
                                   [{:file "static-pages/a.html"
                                     :prefix "#/"
                                     :label "CV"
                                     :tooltip 42}])))
              (let [errs (doctor-errors dir)]
                (is (some #(str/includes? % ":tooltip is 42") errs) (pr-str errs))))))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.themes-test
  "Unit, WCAG AA contrast, and integration tests for the configurable
  multi-theme preset engine (`clogem.themes`), all 7 built-in presets,
  user `:custom-themes` bundling & watching, bottom-left `.clogem-theme-picker`
  markup (SVG swatches with zero inline `style=`), and `js/themes.js` URL-query
  (`?theme=<id>`) switching with zero browser storage."
  (:require [babashka.fs :as fs]
            [babashka.process :as bp]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.css-palette :as cp]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.themes :as themes]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private en-article
  "---\ntitle: Theme Preset Study\ndate: \"2026-03-10 00:00:00\"\npermalink: /pages/th0001/\ncategories:\n  - Design\ntags:\n  - Typography\n---\n\n## Section Heading\n\nA scholarly paragraph with a [reference link](https://example.org) and `inline code`.\n\n> An editorial pull-quote block.\n")

(def ^:private zh-article
  "---\ntitle: 主题风格研究\ndate: \"2026-03-10 00:00:00\"\npermalink: /pages/th0001/\ncategories:\n  - Design\ntags:\n  - Typography\n---\n\n## 章节标题\n\n一段带有[参考链接](https://example.org)与 `行内代码` 的正文。\n\n> 一段排版引言。\n")

(def ^:private base-site-edn
  {:site      {:title {:en "Theme Lab" :zh-Hans "主题实验室"}
               :url   "https://themes.example"}
   :langs     {:default  :en
               :priority [:en :zh-Hans]
               :locales  {:en      {:label "English" :html-lang "en" :giscus "en" :dir :ltr :og "en_US"}
                          :zh-Hans {:label "简体中文" :html-lang "zh-Hans" :giscus "zh-CN" :dir :ltr :og "zh_CN"}
                          :zh-Hant nil :fr nil :de nil :es nil :pt nil :it nil :ms nil :ta nil}}
   :content   {:write-front-matter false}
   :search    {:provider :none}
   :highlight {:provider :none}})

(defn- with-temp-site
  [edn extra-files f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-themes-test-"})]
    (try
      (spit (fs/file dir "site.edn") (pr-str edn))
      (fs/create-dirs (fs/path dir "content" "01.Design"))
      (spit (fs/file dir "content" "01.Design" "10.study.md") en-article)
      (spit (fs/file dir "content" "01.Design" "10.study.zh-Hans.md") zh-article)
      (doseq [[rel content] extra-files
              :let [p (fs/path dir rel)]]
        (fs/create-dirs (fs/parent p))
        (spit (fs/file p) (str content)))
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
;; 1. Zero-overhead default site invariant

(deftest default-site-ships-no-themes-css-js-or-picker
  (with-temp-site base-site-edn {}
    (fn [dir out]
      (let [[_ ds] (run-build! dir out)
            html   (slurp (fs/file out "index.html"))]
        (is (empty? ds) (pr-str ds))
        (is (not (fs/exists? (fs/path out "clogem" "css" "themes.css"))))
        (is (not (fs/exists? (fs/path out "clogem" "js" "themes.js"))))
        (is (not (str/includes? html "data-theme=")))
        (is (not (str/includes? html "clogem-theme-picker")))))))

;; ---------------------------------------------------------------------------
;; 2. All 7 built-in presets build cleanly & pass WCAG AA contrast in all modes

(deftest all-seven-builtin-presets-build-and-link-before-custom-css
  (is (= ["default" "porcelain" "bento" "washi" "gazette" "atelier" "monograph"]
         themes/builtin-ids))
  (doseq [pid (map keyword themes/builtin-ids)]
    (testing (str "built-in preset " pid)
      (with-temp-site (assoc-in base-site-edn [:theme :preset] pid)
        {"overrides/custom.css" ":root { --siteMarker: 1; }\n"}
        (fn [dir out]
          (let [[_ ds] (run-build! dir out)
                html   (slurp (fs/file out "index.html"))]
            (is (empty? ds) (str pid " produced diagnostics: " (pr-str ds)))
            (is (not (fs/exists? (fs/path out "clogem" "js" "themes.js")))
                "single-preset site without :presets ships no js/themes.js")
            (if (= :default pid)
              (do
                (is (not (fs/exists? (fs/path out "clogem" "css" "themes.css"))))
                (is (not (str/includes? html "data-theme="))))
              (let [t-pos (str/index-of html "/clogem/css/themes.css?v=")
                    c-pos (str/index-of html "/clogem/overrides/custom.css?v=")]
                (is (fs/regular-file? (fs/path out "clogem" "css" "themes.css")))
                (is (str/includes? html (str "data-theme=\"" (name pid) "\"")))
                (is (some? t-pos))
                (is (some? c-pos))
                (is (< t-pos c-pos)
                    "css/themes.css must precede overrides/custom.css")))))))))

(deftest all-six-non-default-presets-pass-wcag-aa-across-every-mode-and-style
  (let [combined-css (str (slurp "src/clogem/theme/resources/css/theme.css")
                          "\n"
                          (slurp "src/clogem/theme/resources/css/themes.css"))
        rules        (cp/parse combined-css)]
    (doseq [tid (remove #{"default"} themes/builtin-ids)
            mode (keys cp/modes)
            style cp/styles]
      (let [el    (update (cp/html-state mode style) :attrs assoc "data-theme" tid)
            pal   (cp/computed rules el (:env (get cp/modes mode)))
            mins  (cp/minimums pal)
            fails (for [[fg [ratio surf]] mins :when (< ratio 4.5)]
                    (format "%s %s/%s: %s on %s is %.2f:1"
                            tid (name mode) (name style) fg surf ratio))]
        (is (empty? fails) (str/join "; " fails))))))

;; ---------------------------------------------------------------------------
;; 3. Multi-preset picker HTML, localization, and CSP-safe SVG swatches

(deftest presets-picker-renders-localized-options-with-zero-inline-styles-or-scripts
  (let [edn (assoc base-site-edn
                   :theme {:preset  :washi
                           :presets [:default :porcelain :bento :washi :gazette :atelier :monograph]})]
    (with-temp-site edn {}
      (fn [dir out]
        (let [[_ ds]  (run-build! dir out)
              en-html (slurp (fs/file out "index.html"))
              zh-html (slurp (fs/file out "zh-Hans" "index.html"))
              inlines (re-seq #"<script>(.*?)</script>" en-html)]
          (is (empty? ds) (pr-str ds))
          (is (fs/regular-file? (fs/path out "clogem" "css" "themes.css")))
          (is (fs/regular-file? (fs/path out "clogem" "js" "themes.js")))
          (is (= 1 (count inlines)) "no extra inline <script> beyond mode-script")
          (is (not (str/includes? en-html "style="))
              "theme picker must emit zero inline style= attributes (strict CSP safe)")
          (is (str/includes? en-html "data-theme=\"washi\""))
          (is (str/includes? en-html "data-default-theme=\"washi\""))
          (is (str/includes? en-html "aria-label=\"Theme: Charcoal &amp; Washi\""))
          (is (str/includes? zh-html "aria-label=\"主题风格：撞色和纸\""))
          (is (re-find #"/clogem/js/themes\.js\?v=[0-9a-f]{8}" en-html))
          (doseq [tid themes/builtin-ids]
            (is (str/includes? en-html (str "href=\"?theme=" tid "\""))
                (str "no-JS fallback link for " tid))
            (is (str/includes? en-html (str "data-clogem-theme=\"" tid "\""))))
          (is (re-find #"<a aria-current=\"true\"[^>]*data-clogem-theme=\"washi\"" en-html)))))))

;; ---------------------------------------------------------------------------
;; 4. User `:custom-themes` asset export, `:presets :all`, and dev watching

(deftest custom-themes-export-fingerprinted-css-link-in-head-and-register-in-watcher
  (let [edn (assoc base-site-edn
                   :theme {:preset  :nord-ink
                           :presets :all
                           :custom-themes
                           [{:id      :nord-ink
                             :css     "themes/nord-ink.css"
                             :label   {:en "Nord Ink" :zh-Hans "北极墨色"}
                             :desc    {:en "Cool arctic slate" :zh-Hans "冷冽北极石板"}
                             :swatch  "#5e81ac"
                             :surface "#eceff4"}]})]
    (with-temp-site edn
      {"themes/nord-ink.css" "html[data-theme=\"nord-ink\"] { --accent: #5e81ac; }\n"
       "overrides/custom.css" ":root { --afterCustomTheme: 1; }\n"}
      (fn [dir out]
        (let [[_ ds]  (run-build! dir out)
              en-html (slurp (fs/file out "index.html"))
              zh-html (slurp (fs/file out "zh-Hans" "index.html"))
              exported (fs/path out "clogem" "themes" "nord-ink.css")]
          (is (empty? ds) (pr-str ds))
          (is (fs/regular-file? exported))
          (is (str/includes? (slurp (fs/file exported)) "--accent: #5e81ac;"))
          (is (str/includes? en-html "data-theme=\"nord-ink\""))
          (is (re-find #"/clogem/themes/nord-ink\.css\?v=[0-9a-f]{8}" en-html))
          (is (< (str/index-of en-html "/clogem/css/themes.css?v=")
                 (str/index-of en-html "/clogem/themes/nord-ink.css?v=")
                 (str/index-of en-html "/clogem/overrides/custom.css?v="))
              "stylesheet cascade order: themes.css -> custom theme css -> overrides/custom.css")
          (is (str/includes? en-html "Nord Ink"))
          (is (str/includes? zh-html "北极墨色"))
          (is (= 8 (count (re-seq #"data-clogem-theme=\"" en-html)))
              ":presets :all expands to 7 built-ins + 1 custom theme")

          (testing "dev/watch-specs and dev/watched-paths track custom theme css"
            (let [[cfg _] (diag/collecting (config/load-config (str dir)))
                  specs   (dev/watch-specs cfg)
                  wpaths  (set (map #(str (fs/normalize (fs/absolutize %))) (dev/watched-paths cfg)))
                  css-f   (str (fs/normalize (fs/absolutize (fs/path dir "themes" "nord-ink.css"))))]
              (is (contains? wpaths css-f))
              (is (dev/watched-event? specs css-f)))))))))

;; ---------------------------------------------------------------------------
;; 5. Config validation & path containment security

(deftest rejects-invalid-presets-collisions-and-unsafe-custom-theme-paths
  (with-temp-site base-site-edn
    {"themes/ok.css" "/* ok */\n"
     "themes/not-css.txt" "nope"}
    (fn [dir _out]
      (let [outside (fs/create-temp-dir {:prefix "clogem-themes-outside-"})]
        (try
          (spit (fs/file outside "evil.css") "body{display:none}")
          (doseq [[desc theme-cfg expected-re]
                  [["unknown :preset"
                    {:preset :neon-cyber}
                    #"not a known theme preset"]
                   ["unknown item in :presets"
                    {:presets [:default :porcelian]}
                    #"Did you mean :porcelain\?"]
                   ["empty :presets vector"
                    {:presets []}
                    #"must list at least one theme ID"]
                   ["custom theme colliding with built-in :washi"
                    {:custom-themes [{:id :washi :css "themes/ok.css"}]}
                    #"collides with built-in theme preset `:washi`"]
                   ["duplicate custom theme :id"
                    {:custom-themes [{:id :nord :css "themes/ok.css"}
                                     {:id "nord" :css "themes/ok.css"}]}
                    #"duplicate custom theme :id"]
                   ["invalid custom theme :id grammar"
                    {:custom-themes [{:id "Bad_ID!" :css "themes/ok.css"}]}
                    #"must match `\^\[a-z0-9\]\[a-z0-9-\]\*\$`"]
                   ["missing custom theme :css file"
                    {:custom-themes [{:id :missing :css "themes/nope.css"}]}
                    #"does not exist"]
                   ["non-.css file in :custom-themes"
                    {:custom-themes [{:id :txt :css "themes/not-css.txt"}]}
                    #"must name a `\.css` stylesheet"]
                   ["path traversal ../ in :custom-themes :css"
                    {:custom-themes [{:id :escape :css "../evil.css"}]}
                    #"safe relative `\.css` path"]
                   ["invalid hex :swatch"
                    {:custom-themes [{:id :bad-hex :css "themes/ok.css" :swatch "not-a-color"}]}
                    #"must be a hex colour"]]]
            (spit (fs/file dir "site.edn") (pr-str (assoc base-site-edn :theme theme-cfg)))
            (let [errs (doctor-errors dir)]
              (is (seq errs) (str desc " should report an error"))
              (is (some #(re-find expected-re %) errs)
                  (str desc " -> got: " (pr-str errs)))))

          (when (try-sym-link! (fs/path dir "themes" "sym-escape.css")
                               (fs/path outside "evil.css"))
            (spit (fs/file dir "site.edn")
                  (pr-str (assoc base-site-edn
                                 :theme {:custom-themes [{:id :sym :css "themes/sym-escape.css"}]})))
            (let [errs (doctor-errors dir)]
              (is (some #(re-find #"outside the site directory" %) errs)
                  (str "symlink escaping site-dir rejected: " (pr-str errs)))))
          (finally
            (fs/delete-tree outside)))))))

;; ---------------------------------------------------------------------------
;; 6. Node VM execution harness for `js/themes.js`

(deftest themes-js-applies-url-param-switches-live-propagates-links-and-uses-zero-storage
  (let [js-src (slurp "src/clogem/theme/resources/js/themes.js")]
    (is (not (re-find #"localStorage|sessionStorage|cookie|window\.name" js-src))
        "js/themes.js must never touch Web Storage, cookies, or window.name")
    (when (fs/which "node")
      (let [harness (str "
var script = " (json/generate-string js-src) ";
var docListeners = {}, winListeners = {}, activeEl = null, replacedUrls = [];

function makeEl(tag, attrsInit) {
  var attrs = Object.assign(Object.create(null), attrsInit || {});
  var handlers = {};
  var classes = new Set((attrs['class'] || '').split(/\\s+/).filter(Boolean));
  var el = {
    tag: tag,
    open: Object.prototype.hasOwnProperty.call(attrs, 'open'),
    textContent: '',
    children: [],
    parentNode: null,
    classList: {
      add: function(c) { classes.add(c); },
      remove: function(c) { classes.delete(c); },
      toggle: function(c, on) { if (on) classes.add(c); else classes.delete(c); },
      contains: function(c) { return classes.has(c); }
    },
    setAttribute: function(k, v) { attrs[k] = String(v); if (k === 'open') el.open = true; },
    getAttribute: function(k) { return Object.prototype.hasOwnProperty.call(attrs, k) ? attrs[k] : null; },
    hasAttribute: function(k) { return Object.prototype.hasOwnProperty.call(attrs, k); },
    removeAttribute: function(k) { delete attrs[k]; if (k === 'open') el.open = false; },
    addEventListener: function(t, fn) { handlers[t] = fn; },
    appendChild: function(c) { c.parentNode = el; el.children.push(c); return c; },
    contains: function(target) {
      var cur = target;
      while (cur) { if (cur === el) return true; cur = cur.parentNode; }
      return false;
    },
    focus: function() { activeEl = el; },
    _attrs: attrs,
    _handlers: handlers
  };
  return el;
}

var root = makeEl('html', { 'data-theme': 'default' });
var picker = makeEl('div', {
  'class': 'clogem-theme-picker',
  'data-default-theme': 'default',
  'data-label': 'Theme: {{theme}}'
});
var details = makeEl('details', { 'class': 'clogem-theme-picker__details' });
var trigger = makeEl('summary', { 'class': 'clogem-theme-picker__trigger' });
var trigSurf = makeEl('circle', { 'class': 'clogem-theme-picker__surface', 'fill': '#f4f5f7' });
var trigSwatch = makeEl('path', { 'class': 'clogem-theme-picker__swatch', 'fill': '#1a7350' });
var trigLabel = makeEl('span', { 'class': 'clogem-theme-picker__current' });
trigLabel.textContent = 'Default';
trigger.appendChild(trigSurf);
trigger.appendChild(trigSwatch);
trigger.appendChild(trigLabel);

var menu = makeEl('div', { 'class': 'clogem-theme-picker__menu' });
var defs = [
  ['default', 'Default', '#1a7350', '#f4f5f7'],
  ['gazette', 'Broadsheet Gazette', '#b53816', '#faf8f4'],
  ['washi',   'Charcoal & Washi',   '#292b2f', '#f2f1ed']
];
var optEls = defs.map(function(d) {
  var a = makeEl('a', {
    'class': 'clogem-theme-picker__option',
    'href': '?theme=' + d[0],
    'data-clogem-theme': d[0],
    'data-theme-label': d[1],
    'data-theme-swatch': d[2],
    'data-theme-surface': d[3]
  });
  menu.appendChild(a);
  return a;
});
details.appendChild(trigger);
details.appendChild(menu);
picker.appendChild(details);

var internalArticle = makeEl('a', { 'href': '/pages/th0001/' });
var externalLink = makeEl('a', { 'href': 'https://example.org/docs/' });
var pdfAsset = makeEl('a', { 'href': '/assets/paper.pdf' });
var staticJump = makeEl('a', { 'href': '/#/', 'data-static-id': 'cv' });
var allLinks = optEls.concat([internalArticle, externalLink, pdfAsset, staticJump]);

picker.querySelector = function(sel) {
  if (sel === '.clogem-theme-picker__details') return details;
  if (sel === '.clogem-theme-picker__trigger') return trigger;
  if (sel === '.clogem-theme-picker__menu') return menu;
  return null;
};
picker.querySelectorAll = function(sel) {
  return sel === 'a[data-clogem-theme]' ? optEls : [];
};
trigger.querySelector = function(sel) {
  if (sel === '.clogem-theme-picker__current') return trigLabel;
  if (sel === '.clogem-theme-picker__surface') return trigSurf;
  if (sel === '.clogem-theme-picker__swatch') return trigSwatch;
  return null;
};

var doc = {
  documentElement: root,
  get activeElement() { return activeEl; },
  querySelector: function(sel) { return sel === '.clogem-theme-picker' ? picker : null; },
  querySelectorAll: function(sel) { return sel === 'a[href]' ? allLinks : []; },
  addEventListener: function(t, fn) { docListeners[t] = fn; }
};

var win = {
  clogem: {},
  location: {
    href: 'https://themes.example/zh-Hans/?q=1&theme=gazette#top',
    pathname: '/zh-Hans/',
    search: '?q=1&theme=gazette',
    hash: '#top'
  },
  history: {
    state: null,
    replaceState: function(_s, _t, u) {
      replacedUrls.push(u);
      var parsed = new URL(u, 'https://themes.example');
      win.location.pathname = parsed.pathname;
      win.location.search = parsed.search;
      win.location.hash = parsed.hash;
      win.location.href = parsed.href;
    }
  },
  addEventListener: function(t, fn) { winListeners[t] = fn; }
};

new Function('window', 'document', script)(win, doc);

// 1. Initial ?theme=gazette applied from URL
var s1 = {
  theme: root.getAttribute('data-theme'),
  label: trigLabel.textContent,
  aria: trigger.getAttribute('aria-label'),
  swatch: trigSwatch.getAttribute('fill'),
  articleHref: internalArticle.getAttribute('href'),
  extHref: externalLink.getAttribute('href'),
  pdfHref: pdfAsset.getAttribute('href'),
  staticHref: staticJump.getAttribute('href')
};

// 2. Click washi option via keyboard (detail: 0) while menu is open
details.setAttribute('open', '');
activeEl = optEls[2];
var prevented = false;
picker._handlers.click({
  target: optEls[2],
  button: 0,
  detail: 0,
  preventDefault: function() { prevented = true; }
});
var s2 = {
  prevented: prevented,
  theme: root.getAttribute('data-theme'),
  open: details.open,
  focusedTrigger: activeEl === trigger,
  url: replacedUrls[replacedUrls.length - 1],
  articleHref: internalArticle.getAttribute('href'),
  washiCurrent: optEls[2].getAttribute('aria-current'),
  gazetteCurrent: optEls[1].getAttribute('aria-current')
};

// 3. Reset to default removes theme param while keeping ?q=1 and #top
picker._handlers.click({
  target: optEls[0],
  button: 0,
  detail: 1,
  preventDefault: function() {}
});
var s3 = {
  theme: root.getAttribute('data-theme'),
  url: replacedUrls[replacedUrls.length - 1],
  articleHref: internalArticle.getAttribute('href')
};

// 4. Escape key closes open menu and refocuses trigger
details.setAttribute('open', '');
activeEl = optEls[1];
docListeners.keydown({ key: 'Escape', preventDefault: function() {} });
var s4 = { open: details.open, focusedTrigger: activeEl === trigger };

// 5. Unknown/hostile ?theme=__proto__ on popstate falls back safely to default
win.location.search = '?theme=__proto__';
winListeners.popstate();
var s5 = { theme: root.getAttribute('data-theme') };

console.log(JSON.stringify([s1, s2, s3, s4, s5]));
")
            tmp-js (fs/create-temp-file {:suffix ".js"})]
        (try
          (spit (fs/file tmp-js) harness)
          (let [res (bp/shell {:out :string :err :string :continue true} "node" (str tmp-js))
                [s1 s2 s3 s4 s5] (json/parse-string (:out res) true)]
            (is (zero? (:exit res)) (:err res))
            (is (= {:theme       "gazette"
                    :label       "Broadsheet Gazette"
                    :aria        "Theme: Broadsheet Gazette"
                    :swatch      "#b53816"
                    :articleHref "/pages/th0001/?theme=gazette"
                    :extHref     "https://example.org/docs/"
                    :pdfHref     "/assets/paper.pdf"
                    :staticHref  "/#/"}
                   s1))
            (is (= {:prevented      true
                    :theme          "washi"
                    :open           false
                    :focusedTrigger true
                    :url            "/zh-Hans/?q=1&theme=washi#top"
                    :articleHref    "/pages/th0001/?theme=washi"
                    :washiCurrent   "true"
                    :gazetteCurrent nil}
                   s2))
            (is (= {:theme       "default"
                    :url         "/zh-Hans/?q=1#top"
                    :articleHref "/pages/th0001/"}
                   s3))
            (is (= {:open false :focusedTrigger true} s4))
            (is (= {:theme "default"} s5)))
          (finally
            (fs/delete-if-exists tmp-js)))))))

;; ---------------------------------------------------------------------------
;; 7. Single-theme hiding, exact configured order, and independent default :preset

(deftest single-theme-hides-picker-and-multi-theme-preserves-exact-order-with-independent-default
  (testing "1-item :presets [:gazette] (even without :preset) activates gazette and hides picker"
    (doseq [tcfg [{:preset :gazette}
                  {:presets [:gazette]}
                  {:preset :gazette :presets [:gazette]}]]
      (with-temp-site (assoc base-site-edn :theme tcfg) {}
        (fn [dir out]
          (let [[_ ds] (run-build! dir out)
                html   (slurp (fs/file out "index.html"))]
            (is (empty? ds) (pr-str [tcfg ds]))
            (is (str/includes? html "data-theme=\"gazette\"") (pr-str tcfg))
            (is (not (str/includes? html "clogem-theme-picker")) (pr-str tcfg))
            (is (not (fs/exists? (fs/path out "clogem" "js" "themes.js"))) (pr-str tcfg)))))))

  (testing "multi-theme :presets preserves exact user order (without injecting :default) and :preset picks any non-first item as default"
    (let [edn (assoc base-site-edn
                     :theme {:preset  :washi
                             :presets [:monograph :nord-ink :washi :porcelain]
                             :custom-themes [{:id     :nord-ink
                                              :css    "themes/nord-ink.css"
                                              :label  "Nord Ink"
                                              :swatch "#5e81ac"}]})]
      (with-temp-site edn
        {"themes/nord-ink.css" "html[data-theme=\"nord-ink\"] { --accent: #5e81ac; }\n"}
        (fn [dir out]
          (let [[_ ds] (run-build! dir out)
                html   (slurp (fs/file out "index.html"))
                order  (mapv second (re-seq #"data-clogem-theme=\"([^\"]+)\"" html))]
            (is (empty? ds) (pr-str ds))
            (is (= ["monograph" "nord-ink" "washi" "porcelain"] order)
                "bottom-left picker options strictly follow configured :presets order")
            (is (str/includes? html "data-theme=\"washi\"")
                "3rd item :washi (not 1st item :monograph) is displayed by default")
            (is (str/includes? html "data-default-theme=\"washi\""))
            (is (re-find #"<a aria-current=\"true\"[^>]*data-clogem-theme=\"washi\"" html)))))))

  (testing "multi-theme :presets without explicit :preset defaults to first configured item without injecting :default"
    (with-temp-site (assoc base-site-edn :theme {:presets [:gazette :porcelain]}) {}
      (fn [dir out]
        (let [[_ ds] (run-build! dir out)
              html   (slurp (fs/file out "index.html"))
              order  (mapv second (re-seq #"data-clogem-theme=\"([^\"]+)\"" html))]
          (is (empty? ds) (pr-str ds))
          (is (= ["gazette" "porcelain"] order))
          (is (str/includes? html "data-theme=\"gazette\""))))))

  (testing "explicit :preset not present in explicit :presets vector reports a clear config error"
    (with-temp-site (assoc base-site-edn :theme {:preset :bento :presets [:monograph :gazette]}) {}
      (fn [dir _out]
        (let [errs (doctor-errors dir)]
          (is (some #(re-find #":theme :preset :bento is not listed in :theme :presets" %) errs)
              (pr-str errs)))))))

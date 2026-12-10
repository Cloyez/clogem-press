;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.markdown-options-test
  "Stage 1 tests: `:markdown` configuration & validation, autolink control,
  GitHub Style Alerts across all 10 locales, subscript/superscript/highlight
  with WCAG AA contrast, AST-level smart punctuation, softbreaks, first-line
  paragraph indentation, `:highlight` (`:wrap-lines`, `:default-lang`, claimed
  fences), and built-in self-hosted KaTeX math (`clogem.math`, `tools/katex`,
  per-page zero-overhead injection, and `js/math.js`)."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hiccup2.core :as h]
            [org.httpkit.server :as hk]
            [clogem.cli :as cli]
            [clogem.config :as config]
            [clogem.css-palette :as cp]
            [clogem.diag :as diag]
            [clogem.fake-tools :as fake]
            [clogem.highlight :as hl]
            [clogem.i18n :as i18n]
            [clogem.markdown :as markdown]
            [clogem.math :as math]
            [clogem.tools :as tools]))

(def ^:private theme-css-path "src/clogem/theme/resources/css/theme.css")
(def ^:private math-js-path   "src/clogem/theme/resources/js/math.js")

(defn- with-temp-dir
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-md-opts"})]
    (try (f dir)
         (finally (fake/delete-tree! dir)))))

(defn- load-site-edn
  [edn]
  (with-temp-dir
    (fn [dir]
      (spit (fs/file dir "site.edn") (pr-str edn))
      (diag/collecting (config/load-config (str dir))))))

(defn- render-md
  ([src] (render-md src {}))
  ([src md-cfg]
   (str (h/html (markdown/render src {:cfg {:markdown md-cfg}})))))

;; ---------------------------------------------------------------------------
;; 1. Config defaults, known-keys, and validation

(deftest markdown-and-highlight-config-defaults-and-validation
  (testing "100% backward-compatible defaults"
    (let [[cfg ds] (load-site-edn {})]
      (is (empty? (diag/errors ds)))
      (is (= config/markdown-defaults (:markdown cfg)))
      (is (false? (get-in cfg [:highlight :wrap-lines])))
      (is (nil? (get-in cfg [:highlight :default-lang])))
      (is (= "0.16.21" (get-in cfg [:tools :katex :version])))))

  (testing "top-level :plugins vector is accepted quietly with arbitrary :opts maps"
    (let [[cfg ds] (load-site-edn {:plugins [:tabs {:id :mermaid :opts {:theme "forest" :custom-flag 123}}]})]
      (is (empty? (diag/errors ds)))
      (is (empty? (diag/warnings ds)) (pr-str (map :message ds)))
      (is (= 2 (count (:plugins cfg)))))
    (let [[cfg ds] (load-site-edn {:plugins {:not "a-vector"}})]
      (is (= 1 (count (diag/errors ds))))
      (is (str/includes? (:message (first (diag/errors ds))) ":plugins is"))
      (is (= [] (:plugins cfg)))))

  (testing ":smart-punctuation normalization and validation"
    (let [[cfg ds] (load-site-edn {:markdown {:smart-punctuation true}})]
      (is (empty? ds))
      (is (= {:quotes :english :dashes true} (get-in cfg [:markdown :smart-punctuation]))))
    (let [[cfg ds] (load-site-edn {:markdown {:smart-punctuation {:quotes :guillemets :dashes false}}})]
      (is (empty? ds))
      (is (= {:quotes :guillemets :dashes false} (get-in cfg [:markdown :smart-punctuation]))))
    (doseq [bad [{:markdown {:smart-punctuation "yes"}}
                 {:markdown {:smart-punctuation {:quotes :french}}}
                 {:markdown {:smart-punctuation {:dashes "no"}}}]]
      (let [[_ ds] (load-site-edn bad)]
        (is (= 1 (count (diag/errors ds))) (pr-str bad ds)))))

  (testing ":markdown boolean and :math validation"
    (doseq [k [:autolinks :github-alerts :subscript :superscript :highlight :breaks :indent-first-line]]
      (let [[_ ds] (load-site-edn {:markdown {k "true"}})]
        (is (= 1 (count (diag/errors ds))) (str k))))
    (doseq [k [:inline :latex-delimiters :code-block :physics-macros]]
      (let [[_ ds] (load-site-edn {:markdown {:math {k 1}}})]
        (is (= 1 (count (diag/errors ds))) (str k))))
    (let [[_ ds] (load-site-edn {:markdown {:math {:provider :mathjax}}})]
      (is (= 1 (count (diag/errors ds)))))
    (let [[_ ds] (load-site-edn {:markdown {:math {:equation-numbering :auto}}})]
      (is (= 1 (count (diag/errors ds)))))
    (let [[cfg ds] (load-site-edn {:markdown {:math {:provider :katex
                                                     :equation-numbering :ams
                                                     :macros {"\\RR" "\\mathbb{R}"
                                                              :NN    "\\mathbb{N}"}}}})]
      (is (empty? ds) (pr-str ds))
      (is (= {"\\NN" "\\mathbb{N}" "\\RR" "\\mathbb{R}"}
             (get-in cfg [:markdown :math :macros]))))
    (let [[_ ds] (load-site-edn {:markdown {:math {:macros {"\\RR" 123}}}})]
      (is (= 1 (count (diag/errors ds))))))

  (testing ":highlight :wrap-lines and :default-lang validation"
    (let [[cfg ds] (load-site-edn {:highlight {:wrap-lines true :default-lang :clojure}})]
      (is (empty? ds))
      (is (true? (get-in cfg [:highlight :wrap-lines])))
      (is (= "clojure" (get-in cfg [:highlight :default-lang]))))
    (let [[cfg ds] (load-site-edn {:highlight {:wrap-lines "yes" :default-lang "  "}})]
      (is (empty? (diag/errors ds)))
      (is (= 2 (count (diag/warnings ds))))
      (is (false? (get-in cfg [:highlight :wrap-lines])))
      (is (nil? (get-in cfg [:highlight :default-lang])))))

  (testing ":tools :katex pin validation"
    (let [sha (apply str (repeat 64 "a"))
          [cfg ds] (load-site-edn {:tools {:katex {:version "0.16.21" :sha256 sha}}})]
      (is (empty? ds))
      (is (= {"any" sha} (get-in cfg [:tools :katex :sha256]))))
    (let [[_ ds] (load-site-edn {:tools {:katex {:version "bad"}}})]
      (is (= 1 (count (diag/errors ds)))))
    (let [[_ ds] (load-site-edn {:tools {:katex {:sha256 "short"}}})]
      (is (= 1 (count (diag/errors ds))))))

  (testing "unknown keys inside :markdown and :smart-punctuation warn cleanly"
    (let [[_ ds] (load-site-edn {:markdown {:autolink false
                                            :smart-punctuation {:quote :english}
                                            :math {:providr :katex}}})
          ms (map :message (diag/warnings ds))]
      (is (= 3 (count ms)) (pr-str ms))
      (is (some #(str/includes? % ":markdown :autolink") ms))
      (is (some #(str/includes? % ":markdown :smart-punctuation :quote") ms))
      (is (some #(str/includes? % ":markdown :math :providr") ms)))))

;; ---------------------------------------------------------------------------
;; 2. :autolinks

(deftest autolinks-option
  (let [src (str "Bare https://example.org/my_file_name?a=1&b=2, "
                 "paren (https://paren.example/p), "
                 "explicit [label](https://explicit.example/path), "
                 "self [https://self.example/x_y](https://self.example/x_y), "
                 "angle <https://angle.example/>, "
                 "ref [ref-label][r], "
                 "raw <a href=\"https://raw.example/\">raw</a>, "
                 "and `https://code.example/`.\n\n"
                 "[r]: https://ref.example/dest\n")]
    (testing ":autolinks true (default) links bare URLs"
      (let [html (render-md src {:autolinks true})]
        (is (str/includes? html "href=\"https://example.org/my_file_name?a=1&amp;b=2\""))
        (is (str/includes? html "href=\"https://paren.example/p\""))))

    (testing ":autolinks false keeps bare URLs plain text while keeping all explicit/angle/ref/HTML links"
      (let [html (render-md src {:autolinks false})]
        (is (not (str/includes? html "href=\"https://example.org")) html)
        (is (not (str/includes? html "href=\"https://paren.example")) html)
        (is (str/includes? html "Bare https://example.org/my_file_name?a=1&amp;b=2,")
            "underscores inside suppressed bare URLs are never turned into <em>")
        (is (str/includes? html "paren (https://paren.example/p),"))
        (is (str/includes? html "href=\"https://explicit.example/path\" rel=\"noopener noreferrer\" target=\"_blank\">label</a>"))
        (is (str/includes? html "href=\"https://self.example/x_y\" rel=\"noopener noreferrer\" target=\"_blank\">https://self.example/x_y</a>"))
        (is (str/includes? html "href=\"https://angle.example/\" rel=\"noopener noreferrer\" target=\"_blank\">https://angle.example/</a>"))
        (is (str/includes? html "href=\"https://ref.example/dest\" rel=\"noopener noreferrer\" target=\"_blank\">ref-label</a>"))
        (is (str/includes? html "<a href=\"https://raw.example/\">raw</a>"))
        (is (str/includes? html "<code>https://code.example/</code>"))))))

;; ---------------------------------------------------------------------------
;; 3. :github-alerts & 10-locale i18n titles

(deftest github-alerts-and-i18n
  (testing "all 5 GitHub alert types render .custom-block classes and localized titles"
    (doseq [[marker cls en-title]
            [["[!NOTE]"      "custom-block note"           "NOTE"]
             ["[!tip]"       "custom-block tip"            "TIP"]
             ["[!IMPORTANT]" "custom-block important"      "Important"]
             ["[!Warning]"   "custom-block warning"        "WARNING"]
             ["[!CAUTION]"   "custom-block danger caution" "Caution"]]]
      (let [html (render-md (str "> " marker "\n> Alert *body* line.\n"))]
        (is (str/includes? html (str "<div class=\"" cls "\">")) marker)
        (is (str/includes? html (str "<p class=\"custom-block-title\">" en-title "</p>")) marker)
        (is (str/includes? html "<p>Alert <em>body</em> line.</p>") marker))))

  (testing "custom title text on the [!KIND] line overrides the default localized title"
    (let [html (render-md "> [!IMPORTANT] Heads *up*\n> Read carefully.\n")]
      (is (str/includes? html "<p class=\"custom-block-title\">Heads <em>up</em></p>"))
      (is (str/includes? html "<p>Read carefully.</p>"))))

  (testing "all 10 locales define :container/important and :container/caution and localize alerts"
    (doseq [[lang want-imp want-caut]
            [[:en      "Important"  "Caution"]
             [:zh-Hans "重要"        "警示"]
             [:zh-Hant "重要"        "警示"]
             [:fr      "Important"  "Attention"]
             [:de      "Wichtig"    "Vorsicht"]
             [:es      "Importante" "Precaución"]
             [:pt      "Importante" "Cuidado"]
             [:it      "Importante" "Attenzione"]
             [:ms      "Penting"    "Awas"]
             [:ta      "முக்கியம்"   "எச்சரிக்கை"]]]
      (let [strings {lang (i18n/theme-strings lang)}
            ctx     {:cfg config/defaults :lang lang :strings strings}
            imp-h   (str (h/html (markdown/render "> [!IMPORTANT]\n> x\n" ctx)))
            caut-h  (str (h/html (markdown/render "> [!CAUTION]\n> y\n" ctx)))]
        (is (str/includes? imp-h (str "<p class=\"custom-block-title\">" want-imp "</p>")) (str lang))
        (is (str/includes? caut-h (str "<p class=\"custom-block-title\">" want-caut "</p>")) (str lang)))))

  (testing "coexists with ::: containers, ignores code blocks, and renders <blockquote> when disabled"
    (let [src  "::: tip\ncontainer\n:::\n\n> [!NOTE]\n> alert\n\n```md\n> [!CAUTION]\n> code\n```\n"
          on   (render-md src {:github-alerts true})
          off  (render-md src {:github-alerts false})]
      (is (str/includes? on "<div class=\"custom-block tip\">"))
      (is (str/includes? on "<div class=\"custom-block note\">"))
      (is (str/includes? on "&gt; [!CAUTION]"))
      (is (str/includes? off "<blockquote><p>[!NOTE]"))
      (is (not (str/includes? off "custom-block note")))))

  (testing "theme.css defines .custom-block.important and .custom-block.caution borders"
    (let [css (slurp theme-css-path)]
      (is (str/includes? css ".custom-block.important { border-color: #8250df; }"))
      (is (str/includes? css ".custom-block.caution { border-color: #cf222e; }")))))

;; ---------------------------------------------------------------------------
;; 4. :subscript, :superscript, :highlight & WCAG AA mark contrast

(deftest subscript-superscript-and-highlight-syntax
  (testing "off by default"
    (let [html (render-md "H~2~O and X^2^ and ==key==")]
      (is (not (str/includes? html "<sub>")))
      (is (not (str/includes? html "<sup>")))
      (is (not (str/includes? html "<mark")))))

  (testing ":subscript true renders H<sub>2</sub>O without breaking ~~strikethrough~~ or escapes"
    (let [html (render-md "H~2~O and ~~gone~~ and a ~not sub~ b and x~a\\ b~ and H\\~2\\~O and `H~2~O`"
                          {:subscript true})]
      (is (str/includes? html "H<sub>2</sub>O") html)
      (is (str/includes? html "<s>gone</s>") html)
      (is (str/includes? html "a ~not sub~ b") "whitespace inside single tildes stays literal, never <del>")
      (is (str/includes? html "x<sub>a b</sub>") "escaped space inside subscript")
      (is (str/includes? html "H~2~O") "escaped tildes render literally")
      (is (str/includes? html "<code>H~2~O</code>"))))

  (testing ":superscript true renders X<sup>2</sup> and respects escapes, whitespace, and code"
    (let [html (render-md "X^2^ and a ^not sup^ b and 2^n+1^ and X\\^2\\^ and `X^2^`"
                          {:superscript true})]
      (is (str/includes? html "X<sup>2</sup>") html)
      (is (str/includes? html "2<sup>n+1</sup>") html)
      (is (str/includes? html "a ^not sup^ b") html)
      (is (str/includes? html "X^2^") html)
      (is (str/includes? html "<code>X^2^</code>"))))

  (testing ":highlight true renders <mark class=\"clogem-mark\"> and supports nested formatting"
    (let [html (render-md "Read ==very *important* key== and \\=\\=not mark\\=\\= and === and `==code==`"
                          {:highlight true})]
      (is (str/includes? html "<mark class=\"clogem-mark\">very <em>important</em> key</mark>") html)
      (is (str/includes? html "==not mark==") html)
      (is (str/includes? html "<code>==code==</code>"))))

  (testing "headings with sub/sup/mark keep clean anchor ids and TOC text"
    (let [ctx {:cfg {:markdown {:subscript true :superscript true :highlight true}}}
          ast (markdown/parse "# T\n\n## Water H~2~O\n\n## Energy mc^2^\n\n## Key ==Term==\n" ctx)
          toc (markdown/toc ast 2)
          html (str (h/html (markdown/->hiccup ast ctx)))]
      (is (= ["Water H2O" "Energy mc2" "Key Term"] (mapv :text toc)))
      (is (= ["water-h2o" "energy-mc2" "key-term"] (mapv :id toc)))
      (doseq [id (map :id toc)]
        (is (str/includes? html (str "id=\"" id "\"")))))))

(deftest mark-meets-wcag-aa-across-all-colour-modes
  (let [css (slurp theme-css-path)]
    (doseq [mode (keys cp/modes)
            style cp/styles
            :let [pal   (cp/palette css mode style)
                  bg    (pal "--markBg")
                  fg    (pal "--markColor")
                  ratio (cp/contrast fg bg)]]
      (is (and bg fg) (str mode " " style " defines --markBg and --markColor"))
      (is (>= ratio 4.5) (format "%s/%s mark contrast %.2f:1 (%s on %s)"
                                 (name mode) (name style) ratio fg bg)))))

;; ---------------------------------------------------------------------------
;; 5. :smart-punctuation

(deftest smart-punctuation-across-quote-styles-and-siblings
  (testing ":english quotes, apostrophes, decades, dashes, and cross-sibling context"
    (let [html (render-md (str "\"Hello *world*\" and 'single *quote*' -- don't forget the '90s --- "
                               "wait... `\"code\" -- x` and [\"link\"](https://example.org/a--b \"a--b\") "
                               "and \\\"escaped\\\" \\-- \\...")
                          {:smart-punctuation true})]
      (is (str/includes? html "“Hello <em>world</em>”") html)
      (is (str/includes? html "‘single <em>quote</em>’") html)
      (is (str/includes? html "– don’t forget the ’90s — wait…") html)
      (is (str/includes? html "<code>&quot;code&quot; -- x</code>") "inline code untouched")
      (is (str/includes? html "href=\"https://example.org/a--b\"") "href untouched")
      (is (str/includes? html "title=\"a--b\"") "title attribute untouched")
      (is (str/includes? html ">“link”</a>") "link text smartened")
      (is (str/includes? html "&quot;escaped&quot; -- ...") "backslash-escaped punctuation stays straight")))

  (testing ":guillemets keeps contractions as U+2019 apostrophes"
    (let [html (render-md "\"Bonjour *monde*\" et 'l'arbre d'or' aujourd'hui"
                          {:smart-punctuation {:quotes :guillemets :dashes false}})]
      (is (str/includes? html "«Bonjour <em>monde</em>»") html)
      (is (str/includes? html "‹l’arbre d’or› aujourd’hui") html)))

  (testing ":german quotes keep contractions, possessives, and decades as U+2019"
    (let [html (render-md "\"Hallo *Welt*\" und 'klein' und Hans' Buch in den '90s, geht's?"
                          {:smart-punctuation {:quotes :german :dashes true}})]
      (is (str/includes? html "„Hallo <em>Welt</em>“") html)
      (is (str/includes? html "‚klein‘") html)
      (is (str/includes? html "Hans’ Buch in den ’90s, geht’s?") html)))

  (testing ":quotes :none with :dashes true leaves straight quotes alone"
    (let [html (render-md "\"straight\" and 'single' -- en --- em..."
                          {:smart-punctuation {:quotes :none :dashes true}})]
      (is (str/includes? html "&quot;straight&quot; and &apos;single&apos; – en — em…") html))))

;; ---------------------------------------------------------------------------
;; 6. :breaks and :indent-first-line

(deftest breaks-and-indent-first-line
  (testing ":breaks false vs true"
    (is (not (str/includes? (render-md "line 1\nline 2" {:breaks false}) "<br")))
    (is (str/includes? (render-md "line 1\nline 2" {:breaks true}) "line 1<br />line 2"))
    (let [alert-br (render-md "> [!NOTE]\n> line 1\n> line 2\n" {:breaks true})]
      (is (str/includes? alert-br "<p>line 1<br />line 2</p>")
          "no stray <br> before the first body line of a GitHub alert")))

  (testing ":indent-first-line CSS rule and class application"
    (is (str/includes? (slurp theme-css-path)
                       ".clogem-content--indent > p:not(:has(> img:only-child)) { text-indent: 2em; }"))
    (with-temp-dir
      (fn [dir]
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        (spit (fs/file dir "content" "01.Guide" "01.a.md")
              "---\ntitle: A\ndate: \"2026-01-01\"\npermalink: /pages/ind001/\n---\n\nFirst paragraph.\n")
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "S"} :search {:provider :none} :highlight {:provider :none}
                       :langs {:enabled [:en]}
                       :markdown {:indent-first-line true}}))
        (binding [diag/*sink* (atom [])]
          (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
        (let [html (slurp (fs/file dir "dist" "pages" "ind001" "index.html"))]
          (is (str/includes? html "class=\"clogem-content clogem-content--indent\"")))))))

;; ---------------------------------------------------------------------------
;; 7. :highlight extensions (:wrap-lines, :default-lang, claimed fences)

(deftest highlight-wrap-lines-default-lang-and-claimed-fences
  (testing ":wrap-lines adds is-wrap and :default-lang tags untagged fenced blocks"
    (let [ctx {:cfg {:highlight {:provider :none :wrap-lines true :default-lang "clojure"}}}
          fenced   (str (h/html (markdown/render "```\n(defn f [x] x)\n```\n" ctx)))
          indented (str (h/html (markdown/render "    indented\n" ctx)))]
      (is (str/includes? fenced "class=\"clogem-code language-clojure is-wrap\""))
      (is (str/includes? fenced "data-lang=\"clojure\""))
      (is (str/includes? indented "class=\"clogem-code is-wrap\""))
      (is (not (str/includes? indented "language-clojure"))
          "4-space indented blocks are not given :default-lang")))

  (testing "pairs and warn-unknown! apply :default-lang and skip \"math\" and :clogem/claimed-fences"
    (let [warns   (atom [])
          cfg     {:markdown {:math {:provider :katex :code-block true}}
                   :highlight {:default-lang "clojure"}
                   :clogem/claimed-fences #{"mermaid"}}
          session {:lexers {"clojure" "Clojure" "js" "JavaScript"}
                   :lexer-count 2
                   :version "2.27.0"
                   :default-lang "clojure"
                   :claimed (hl/claimed-fences cfg)
                   :warned (atom #{})}
          raw-ast {:type :doc
                   :content [{:type :code :info "" :content [{:type :text :text "(+ 1 2)\n"}]}
                             {:type :code :info "math" :content [{:type :text :text "E = mc^2\n"}]}
                             {:type :code :info "mermaid" :content [{:type :text :text "graph TD\n"}]}
                             {:type :code :info "unknownxyz" :content [{:type :text :text "x\n"}]}]}]
      (is (= [["Clojure" "(+ 1 2)\n"]] (vec (hl/pairs session raw-ast))))
      (let [[_ ds] (diag/collecting
                    (doseq [n (hl/code-nodes raw-ast)]
                      (hl/warn-unknown! session "a.md" (hl/effective-lang session n))))]
        (reset! warns (mapv :message (diag/warnings ds))))
      (is (= ["unknown code language \"unknownxyz\"; the block is shown as plain text."]
             @warns)))))

;; ---------------------------------------------------------------------------
;; 8. Built-in Math & Self-Hosted KaTeX

(defn- make-fake-katex-dir!
  [root]
  (let [d (fs/path root "fake-katex")]
    (fs/create-dirs (fs/path d "fonts"))
    (spit (fs/file d "katex.min.js")
          "window.katex={version:'0.16.21',render:function(t,el,o){el.innerHTML='<span class=\"katex\">'+t+'</span>';}};")
    (spit (fs/file d "katex.min.css")
          "@font-face{font-family:KaTeX_Main;src:url(fonts/KaTeX_Main-Regular.woff2) format(\"woff2\"),url(fonts/KaTeX_Main-Regular.ttf) format(\"truetype\")}.katex{font:1.21em KaTeX_Main}")
    (spit (fs/file d "fonts" "KaTeX_Main-Regular.woff2") "WOFF2BYTES")
    (spit (fs/file d "fonts" "KaTeX_Main-Regular.ttf") "TTFBYTES")
    d))

(deftest math-parsing-currency-guard-and-delimiters
  (testing ":provider :none disables inline $...$ and renders $$...$$ harmlessly as plain text"
    (let [ast  (markdown/parse "Prices are $100 and $200, or $x + 1$.\n\n$$\na + b\n$$\n"
                               {:cfg config/defaults})
          html (str (h/html (markdown/->hiccup ast {:cfg config/defaults})))]
      (is (false? (math/ast-has-math? ast)))
      (is (str/includes? html "Prices are $100 and $200, or $x + 1$."))
      (is (not (str/includes? html "clogem-math")))
      (is (str/includes? html "$$a + b$$"))))

  (testing ":provider :katex guards currency while parsing $x+1$, $10^2$, $2x$, and $$...$$"
    (let [cfg  {:markdown {:math {:provider :katex :inline true :code-block true :latex-delimiters false}}}
          src  (str "Between $100 and $200, or $5.00-$10.00, and Cost is $100 ($x + 1$), "
                    "plus $10^2$ and $2x$!\n\n"
                    "$$\n\\int_0^1 x^2 \\, dx\n$$\n\n"
                    "```math\nE = mc^2\n```\n")
          ast  (markdown/parse src {:cfg cfg})
          html (str (h/html (markdown/->hiccup ast {:cfg cfg})))]
      (is (true? (math/ast-has-math? ast)))
      (is (str/includes? html "Between $100 and $200, or $5.00-$10.00, and Cost is $100 (<span class=\"clogem-math-inline\">x + 1</span>)")
          html)
      (is (str/includes? html "<span class=\"clogem-math-inline\">10^2</span>"))
      (is (str/includes? html "<span class=\"clogem-math-inline\">2x</span>"))
      (is (str/includes? html "<div class=\"clogem-math-block\">\\int_0^1 x^2 \\, dx</div>"))
      (is (str/includes? html "<div class=\"clogem-math-block\">E = mc^2</div>"))))

  (testing ":inline false disables $...$ while keeping $$...$$ and ```math"
    (let [cfg  {:markdown {:math {:provider :katex :inline false :code-block true}}}
          html (str (h/html (markdown/render "Inline $x + 1$ stays text.\n\n```math\na = b\n```\n" {:cfg cfg})))]
      (is (str/includes? html "Inline $x + 1$ stays text."))
      (is (not (str/includes? html "clogem-math-inline")))
      (is (str/includes? html "<div class=\"clogem-math-block\">a = b</div>"))))

  (testing ":latex-delimiters true supports \\(...\\) and \\[...\\] without mangling underscores"
    (let [cfg  {:markdown {:math {:provider :katex :inline false :latex-delimiters true}}}
          src  "Inline \\(a_1 + a_2\\) and escaped \\\\(literal\\\\) and `\\(code\\)`.\n\n\\[\nx_1 + y_1 = z_1\n\\]\n"
          html (str (h/html (markdown/render src {:cfg cfg})))]
      (is (str/includes? html "<span class=\"clogem-math-inline\">a_1 + a_2</span>") html)
      (is (str/includes? html "\\(literal\\)") html)
      (is (str/includes? html "<code>\\(code\\)</code>") html)
      (is (str/includes? html "<div class=\"clogem-math-block\">\nx_1 + y_1 = z_1\n</div>") html)))

  (testing "inline $...$ math inside GFM Markdown table cells preserves table pipes and currency cells"
    (let [cfg  {:markdown {:math {:provider :katex :inline true}}}
          src  (str "| Method | Bandwidth / Norm | Complexity |\n"
                    "| --- | --- | --- |\n"
                    "| Rule | `bw.nrd0` ($0.9 \\min(\\hat{\\sigma}, \\mathrm{IQR}/1.34) n^{-1/5}$) | $O(n + M \\log M)$ |\n"
                    "| Norms | $|x| + \\|y\\|$ | $P(A | B)$ and $2|4$ |\n"
                    "|Plan|$100|$x + 1$|\n"
                    "|Fee | $99 | plain |\n"
                    "|Next|$y + 1$| ok |\n")
          ast  (markdown/parse src {:cfg cfg})
          html (str (h/html (markdown/->hiccup ast {:cfg cfg})))]
      (is (true? (math/ast-has-math? ast)))
      (is (str/includes? html "<td>Rule</td><td><code>bw.nrd0</code> (<span class=\"clogem-math-inline\">0.9 \\min(\\hat{\\sigma}, \\mathrm{IQR}/1.34) n^{-1/5}</span>)</td><td><span class=\"clogem-math-inline\">O(n + M \\log M)</span></td>")
          html)
      (is (str/includes? html "<td>Norms</td><td><span class=\"clogem-math-inline\">|x| + \\|y\\|</span></td><td><span class=\"clogem-math-inline\">P(A | B)</span> and <span class=\"clogem-math-inline\">2|4</span></td>")
          "literal `|` and `\\|` inside `$...$` never split GFM table cells")
      (is (str/includes? html "<td>Plan</td><td>$100</td><td><span class=\"clogem-math-inline\">x + 1</span></td>")
          "currency cell before tight GFM pipe stays currency without corrupting adjacent math cell")
      (is (str/includes? html "<td>Fee</td><td>$99</td><td>plain</td>")
          "currency cell never eats across table row boundary into a subsequent math cell")
      (is (str/includes? html "<td>Next</td><td><span class=\"clogem-math-inline\">y + 1</span></td><td>ok</td>")
          html))))

(deftest katex-tool-bundle-fetch-verify-and-cli
  (with-temp-dir
    (fn [dir]
      (let [src-parent (fs/path dir "tar-src")
            kdir       (fs/path src-parent "katex")
            archive    (fs/path dir "katex.tar.gz")]
        (fs/create-dirs (fs/path kdir "fonts"))
        (spit (fs/file kdir "katex.min.js") "/* katex js */")
        (spit (fs/file kdir "katex.min.css") "/* katex css */")
        (spit (fs/file kdir "fonts" "KaTeX_Main-Regular.woff2") "woff2")
        (spit (fs/file kdir "fonts" "KaTeX_Main-Regular.ttf") "ttf-not-copied")
        (p/shell {:dir (str src-parent) :out :string :err :string}
                 "tar" "-czf" (str archive) "katex")
        (let [sha    (tools/sha256-hex archive)
              hits   (atom 0)
              server (hk/run-server (fn [_]
                                      (swap! hits inc)
                                      {:status 200 :body (fs/file archive)})
                                    {:port 0 :legacy-return-value? false})]
          (try
            (let [url (str "http://127.0.0.1:" (hk/server-port server) "/katex-{{version}}.tar.gz")]
              (spit (fs/file dir "site.edn")
                    (pr-str {:tools {:cache-dir "cache"
                                     :katex {:version "0.16.21" :url url :sha256 sha}}}))
              (binding [tools/*env* {}
                        *err* (java.io.StringWriter.)]
                (let [out-str (str/trim (with-out-str (cli/fetch-tool {:site-dir (str dir) :tool "katex"})))
                      cached  (fs/path out-str)]
                  (is (= (str (fs/path dir "cache" "katex" "0.16.21")) out-str))
                  (is (= 1 @hits))
                  (is (fs/regular-file? (fs/path cached "katex.min.js")))
                  (is (fs/regular-file? (fs/path cached "katex.min.css")))
                  (is (fs/regular-file? (fs/path cached "fonts" "KaTeX_Main-Regular.woff2")))
                  (is (not (fs/exists? (fs/path cached "fonts" "KaTeX_Main-Regular.ttf")))
                      "only .woff2 fonts are installed, keeping the bundle compact")
                  ;; Second call uses verified stamp with zero HTTP hits
                  (cli/fetch-tool {:site-dir (str dir) :tool "katex"})
                  (is (= 1 @hits)))))
            (finally
              (hk/server-stop! server))))))))

(deftest per-page-and-per-site-zero-overhead-katex-injection
  (testing "a site with :provider :katex but NO math pages neither fetches KaTeX nor writes vendor/katex"
    (with-temp-dir
      (fn [dir]
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        (spit (fs/file dir "content" "01.Guide" "01.plain.md")
              "---\ntitle: Plain\ndate: \"2026-01-01\"\npermalink: /pages/pln001/\n---\n\nCosts $100 and $200.\n")
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "NoMath"}
                       :langs {:enabled [:en]}
                       :search {:provider :none}
                       :highlight {:provider :none}
                       :markdown {:math {:provider :katex}}
                       ;; Unreachable URL proves KaTeX is never fetched when no page has math
                       :tools {:cache-dir "empty-cache"
                               :katex {:url "http://127.0.0.1:1/unreachable.tar.gz"}}}))
        (binding [tools/*env* {}
                  diag/*sink* (atom [])]
          (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
        (let [dist (fs/path dir "dist")
              html (slurp (fs/file dist "pages" "pln001" "index.html"))]
          (is (not (fs/exists? (fs/path dist "clogem" "vendor" "katex"))))
          (is (not (fs/exists? (fs/path dist "clogem" "css" "math.css"))))
          (is (not (fs/exists? (fs/path dist "clogem" "js" "math.js"))))
          (is (not (str/includes? html "katex")))
          (is (not (str/includes? html "clogem-math-data")))))))

  (testing "only math pages (and multi-variant siblings of math articles) emit KaTeX tags"
    (with-temp-dir
      (fn [dir]
        (let [kdir (make-fake-katex-dir! dir)]
          (fs/create-dirs (fs/path dir "content" "01.Guide"))
          (spit (fs/file dir "content" "01.Guide" "01.math.md")
                "---\ntitle: Math EN\ndate: \"2026-01-01\"\npermalink: /pages/mth001/\n---\n\nEuler: $e^{i\\pi} + 1 = 0$.\n")
          (spit (fs/file dir "content" "01.Guide" "01.math.zh-Hans.md")
                "---\ntitle: 数学中文\ndate: \"2026-01-01\"\npermalink: /pages/mth001/\n---\n\n本变体暂未包含公式。\n")
          (spit (fs/file dir "content" "01.Guide" "02.prose.md")
                "---\ntitle: Pure Prose\ndate: \"2026-01-02\"\npermalink: /pages/prs002/\n---\n\nPlain prose article without formulas.\n")
          (spit (fs/file dir "site.edn")
                (pr-str {:site {:title "Mixed" :base "/docs/"}
                         :langs {:enabled [:en :zh-Hans]}
                         :search {:provider :none}
                         :highlight {:provider :none}
                         :markdown {:math {:provider           :katex
                                           :equation-numbering :ams
                                           :physics-macros     true
                                           :macros             {"\\RR" "\\mathbb{R}"}}}}))
          (binding [tools/*env* {"CLOGEM_KATEX" (str kdir)}
                    diag/*sink* (atom [])]
            (with-out-str (cli/build {:site-dir (str dir) :no-write true})))
          (let [dist      (fs/path dir "dist")
                math-en   (slurp (fs/file dist "pages" "mth001" "index.html"))
                math-zh   (slurp (fs/file dist "zh-Hans" "pages" "mth001" "index.html"))
                prose-en  (slurp (fs/file dist "pages" "prs002" "index.html"))
                katex-css (slurp (fs/file dist "clogem" "vendor" "katex" "katex.min.css"))]
            (is (fs/regular-file? (fs/path dist "clogem" "vendor" "katex" "katex.min.js")))
            (is (fs/regular-file? (fs/path dist "clogem" "vendor" "katex" "fonts" "KaTeX_Main-Regular.woff2")))
            (is (not (fs/exists? (fs/path dist "clogem" "vendor" "katex" "fonts" "KaTeX_Main-Regular.ttf"))))
            (is (re-find #"url\(fonts/KaTeX_Main-Regular\.woff2\?v=[0-9a-f]{8}\)" katex-css)
                "exported .woff2 URLs in katex.min.css get cache-busting fingerprints")
            (doseq [[label html] [["en math variant" math-en]
                                  ["zh-Hans sibling variant" math-zh]]]
              (is (re-find #"/docs/clogem/vendor/katex/katex\.min\.css\?v=[0-9a-f]{8}" html) label)
              (is (re-find #"/docs/clogem/css/math\.css\?v=[0-9a-f]{8}" html) label)
              (is (re-find #"/docs/clogem/vendor/katex/katex\.min\.js\?v=[0-9a-f]{8}" html) label)
              (is (re-find #"/docs/clogem/js/math\.js\?v=[0-9a-f]{8}" html) label)
              (let [cfg-json (second (re-find #"<script id=\"clogem-math-data\" type=\"application/json\">(.*?)</script>" html))
                    parsed   (json/parse-string cfg-json)]
                (is (= "ams" (get parsed "equationNumbering")) label)
                (is (= "\\mathbb{R}" (get-in parsed ["macros" "\\RR"])) label)
                (is (= "\\left| #1 \\right\\rangle" (get-in parsed ["macros" "\\ket"])) label)))
            (testing "plain prose page on the same site has ZERO KaTeX tags"
              (is (not (str/includes? prose-en "katex")))
              (is (not (str/includes? prose-en "math.css")))
              (is (not (str/includes? prose-en "math.js")))
              (is (not (str/includes? prose-en "clogem-math-data"))))))))))

(deftest math-js-client-behavior-under-node
  (if-not (fs/which "node")
    (is (nil? (System/getenv "CI")) "node is required on CI")
    (with-temp-dir
      (fn [dir]
        (let [script-src (slurp math-js-path)
              harness (str "
const calls = [];
const listeners = {};
function makeEl(cls, text) {
  const attrs = {};
  const classes = new Set(cls.split(/\\s+/).filter(Boolean));
  return {
    nodeType: 1,
    textContent: text,
    classList: {
      contains: (c) => classes.has(c),
      add: (c) => classes.add(c),
      remove: (c) => classes.delete(c)
    },
    getAttribute: (k) => (k in attrs ? attrs[k] : null),
    setAttribute: (k, v) => { attrs[k] = String(v); },
    _classes: () => Array.from(classes)
  };
}
const nInline = makeEl('clogem-math-inline', 'x + \\\\RR');
const nBlock  = makeEl('clogem-math-block', 'E = mc^2');
const nMult   = makeEl('clogem-math-block', '\\\\begin{multline} a + b \\\\\\\\ + c \\\\end{multline}');
let cfgText = JSON.stringify({ equationNumbering: 'all', macros: { '\\\\RR': '\\\\mathbb{R}' } });

global.window = {
  katex: {
    render: function(tex, el, opts) {
      calls.push({ tex, displayMode: opts.displayMode, throwOnError: opts.throwOnError, macros: opts.macros, classes: el._classes() });
      el.textContent = 'RENDERED:' + tex;
    }
  }
};
global.document = {
  getElementById: (id) => id === 'clogem-math-data' ? { textContent: cfgText } : null,
  querySelectorAll: () => [nInline, nBlock, nMult],
  addEventListener: (ev, fn) => { listeners[ev] = fn; }
};
" script-src "
// Calling renderMath again on already-rendered nodes is a no-op
window.clogem.renderMath(global.document);
// Dispatching clogem:article-lang-change renders newly swapped nodes
const nSwapped = makeEl('clogem-math-inline', 'y^2');
cfgText = JSON.stringify({ equationNumbering: 'none', macros: {} });
const nNoneBlk = makeEl('clogem-math-block', '\\\\begin{align} a &= b \\\\end{align}');
listeners['clogem:article-lang-change']({ detail: { article: { querySelectorAll: () => [nSwapped, nNoneBlk] } } });
console.log(JSON.stringify(calls));
")
              f (fs/path dir "harness.js")
              _ (spit (fs/file f) harness)
              r (p/shell {:out :string :err :string :continue true} "node" (str f))]
          (is (zero? (:exit r)) (:err r))
          (let [calls (json/parse-string (:out r) true)]
            (is (= 5 (count calls)))
            (is (= {:tex "x + \\RR" :displayMode false :throwOnError false}
                   (select-keys (nth calls 0) [:tex :displayMode :throwOnError])))
            (is (= "\\mathbb{R}" (get-in (nth calls 0) [:macros (keyword "\\RR")])))
            (is (= "\\begin{equation}\nE = mc^2\n\\end{equation}" (:tex (nth calls 1)))
                ":equation-numbering :all wraps bare display blocks in equation")
            (is (= "\\begin{gather} a + b \\\\ + c \\end{gather}" (:tex (nth calls 2)))
                "multline is normalized to gather and not double-wrapped")
            (is (= "y^2" (:tex (nth calls 3))))
            (is (some #{"clogem-math-no-num"} (:classes (nth calls 4)))
                ":equation-numbering :none marks display blocks with clogem-math-no-num")))))))

;; ---------------------------------------------------------------------------
;; 7. Configurable Markdown tables (:overflow, :sticky-columns), sticky code
;;    line numbers (:sticky-line-numbers), and per-page front matter overrides

(deftest tables-and-sticky-line-numbers-config-html-assets-and-front-matter
  (testing "privacy & fixed-position invariants on js/tables.js"
    (let [js-src (slurp "src/clogem/theme/resources/js/tables.js")]
      (is (not (re-find #"localStorage|sessionStorage|cookie|indexedDB" js-src))
          "js/tables.js must use zero browser storage")
      (is (not (re-find #"position\s*:\s*fixed" js-src))
          "js/tables.js must never create position: fixed layers")))

  (testing "global config validation for :markdown :tables, :theme :tables, and :sticky-line-numbers"
    (let [[cfg ds] (load-site-edn {})]
      (is (empty? ds))
      (is (= {:overflow :scroll :sticky-columns 0} (config/table-opts cfg)))
      (is (false? (config/sticky-line-numbers? cfg))))

    (let [[cfg ds] (load-site-edn {:markdown {:tables {:overflow :fit :sticky-columns 3}}})]
      (is (empty? ds) (pr-str ds))
      (is (= {:overflow :fit :sticky-columns 0} (config/table-opts cfg))
          "effective :sticky-columns is 0 when :overflow is :fit"))

    (let [[cfg ds] (load-site-edn {:markdown {:tables {:overflow :fit :sticky-columns 1}}
                                   :theme    {:tables {:overflow :scroll :sticky-columns 2}
                                              :sticky-line-numbers true}})]
      (is (empty? ds) (pr-str ds))
      (is (= {:overflow :scroll :sticky-columns 2} (config/table-opts cfg))
          ":theme :tables merges over :markdown :tables")
      (is (true? (config/sticky-line-numbers? cfg))))

    (doseq [bad [{:markdown {:tables {:overflow :wide}}}
                 {:markdown {:tables {:sticky-columns -1}}}
                 {:markdown {:tables {:sticky-columns 17}}}
                 {:markdown {:tables {:sticky-columns "2"}}}
                 {:markdown {:tables :fit}}
                 {:theme {:tables :fit}}
                 {:theme {:tables {:overflow :wrap}}}
                 {:theme {:tables {:sticky-columns -2}}}
                 {:highlight {:sticky-line-numbers "yes"}}
                 {:theme {:sticky-line-numbers 1}}]]
      (let [[_ ds] (load-site-edn bad)]
        (is (= 1 (count (diag/errors ds))) (pr-str bad ds)))))

  (testing "default build emits 0 extra <html> attributes and skips js/tables.js"
    (with-temp-dir
      (fn [dir]
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "Default Tables" :url "https://example.org"}
                       :langs {:default :en :enabled [:en]}
                       :search {:provider :none}
                       :highlight {:provider :none}}))
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        (spit (fs/file dir "content" "01.Guide" "01.a.md")
              "---\ntitle: Default\ndate: \"2026-04-01\"\npermalink: /pages/tb0001/\n---\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n")
        (let [out (fs/path dir "dist")]
          (with-out-str
            (cli/build {:site-dir (str dir) :out (str out) :no-write true :no-search true :no-highlight true}))
          (let [html (slurp (fs/file out "pages" "tb0001" "index.html"))]
            (is (not (fs/exists? (fs/path out "clogem" "js" "tables.js"))))
            (is (not (str/includes? html "data-table-overflow")))
            (is (not (str/includes? html "data-table-sticky")))
            (is (not (str/includes? html "data-code-sticky-ln")))
            (is (not (str/includes? html "tables.js"))))))))

  (testing "global :sticky-columns 1 + :sticky-line-numbers true emits <html> attrs with 0 bytes of JS"
    (with-temp-dir
      (fn [dir]
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "Sticky 1" :url "https://example.org"}
                       :langs {:default :en :enabled [:en]}
                       :search {:provider :none}
                       :highlight {:provider :none :sticky-line-numbers true}
                       :markdown {:tables {:overflow :scroll :sticky-columns 1}}}))
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        (spit (fs/file dir "content" "01.Guide" "01.a.md")
              "---\ntitle: Sticky One\ndate: \"2026-04-01\"\npermalink: /pages/tb0002/\n---\n\n| A | B |\n| --- | --- |\n| 1 | 2 |\n")
        (let [out (fs/path dir "dist")]
          (with-out-str
            (cli/build {:site-dir (str dir) :out (str out) :no-write true :no-search true :no-highlight true}))
          (let [html (slurp (fs/file out "pages" "tb0002" "index.html"))]
            (is (not (fs/exists? (fs/path out "clogem" "js" "tables.js")))
                "sticky-columns 1 is pure CSS and must not ship js/tables.js")
            (is (str/includes? html "data-table-sticky=\"1\""))
            (is (str/includes? html "data-code-sticky-ln=\"true\""))
            (is (not (str/includes? html "tables.js"))))))))

  (testing "per-page front matter overrides site defaults (and exports js/tables.js on demand when any page has sticky-columns >= 2)"
    (with-temp-dir
      (fn [dir]
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "Per-Page Overrides" :url "https://example.org"}
                       :langs {:default :en :enabled [:en]}
                       :search {:provider :none}
                       :highlight {:provider :none :sticky-line-numbers false}
                       :markdown {:tables {:overflow :scroll :sticky-columns 0}}}))
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        ;; Page A: shorthand `tables: fit` + camelCase `stickyLineNumbers: true`
        (spit (fs/file dir "content" "01.Guide" "01.fit.md")
              "---\ntitle: Fit Page\ndate: \"2026-04-01\"\npermalink: /pages/pfit01/\ntables: fit\nstickyLineNumbers: true\n---\n\nBody.\n")
        ;; Page B: map `tables: {stickyColumns: 2}` + nested `highlight: {sticky-line-numbers: true}`
        (spit (fs/file dir "content" "01.Guide" "02.sticky2.md")
              "---\ntitle: Sticky Two\ndate: \"2026-04-02\"\npermalink: /pages/pstk02/\ntables:\n  stickyColumns: 2\nhighlight:\n  sticky-line-numbers: true\n---\n\nBody.\n")
        ;; Page C: default page (no overrides)
        (spit (fs/file dir "content" "01.Guide" "03.default.md")
              "---\ntitle: Plain Default\ndate: \"2026-04-03\"\npermalink: /pages/pdef03/\n---\n\nBody.\n")
        (let [out (fs/path dir "dist")]
          (with-out-str
            (cli/build {:site-dir (str dir) :out (str out) :no-write true :no-search true :no-highlight true}))
          (let [html-a (slurp (fs/file out "pages" "pfit01" "index.html"))
                html-b (slurp (fs/file out "pages" "pstk02" "index.html"))
                html-c (slurp (fs/file out "pages" "pdef03" "index.html"))]
            (is (fs/regular-file? (fs/path out "clogem" "js" "tables.js"))
                "js/tables.js exported because Page B has stickyColumns: 2")
            ;; Page A: fit + sticky line numbers, no tables.js
            (is (str/includes? html-a "data-table-overflow=\"fit\""))
            (is (not (str/includes? html-a "data-table-sticky")))
            (is (str/includes? html-a "data-code-sticky-ln=\"true\""))
            (is (not (str/includes? html-a "tables.js")))
            ;; Page B: sticky-columns 2 + sticky line numbers + fingerprinted tables.js
            (is (str/includes? html-b "data-table-sticky=\"2\""))
            (is (not (str/includes? html-b "data-table-overflow")))
            (is (str/includes? html-b "data-code-sticky-ln=\"true\""))
            (is (re-find #"<script defer=\"defer\" src=\"/clogem/js/tables\.js\?v=[0-9a-f]{8}\"></script>" html-b))
            ;; Page C: untouched clean defaults
            (is (not (str/includes? html-c "data-table-overflow")))
            (is (not (str/includes? html-c "data-table-sticky")))
            (is (not (str/includes? html-c "data-code-sticky-ln")))
            (is (not (str/includes? html-c "tables.js"))))))))

  (testing "per-page front matter can also reset global sticky-columns 2 / :fit / sticky-line-numbers true back to off, and warns on invalid values"
    (with-temp-dir
      (fn [dir]
        (spit (fs/file dir "site.edn")
              (pr-str {:site {:title "Reset Overrides" :url "https://example.org"}
                       :langs {:default :en :enabled [:en]}
                       :search {:provider :none}
                       :highlight {:provider :none :sticky-line-numbers true}
                       :markdown {:tables {:overflow :fit}}}))
        (fs/create-dirs (fs/path dir "content" "01.Guide"))
        (spit (fs/file dir "content" "01.Guide" "01.scroll1.md")
              "---\ntitle: Scroll 1\ndate: \"2026-04-01\"\npermalink: /pages/pscr01/\ntables:\n  overflow: scroll\n  sticky-columns: 1\nsticky-line-numbers: false\n---\n\nBody.\n")
        (spit (fs/file dir "content" "01.Guide" "02.bad.md")
              "---\ntitle: Bad FM\ndate: \"2026-04-02\"\npermalink: /pages/pbad02/\ntables: bogus\nstickyLineNumbers: \"nope\"\n---\n\nBody.\n")
        (let [out (fs/path dir "dist")
              err-w (java.io.StringWriter.)
              _ (binding [*err* err-w]
                  (with-out-str
                    (cli/build {:site-dir (str dir) :out (str out) :no-write true :no-search true :no-highlight true})))
              doc-res (binding [*out* (java.io.StringWriter.) *err* (java.io.StringWriter.)]
                        (cli/doctor {:site-dir (str dir)}))
              html-1 (slurp (fs/file out "pages" "pscr01" "index.html"))
              html-2 (slurp (fs/file out "pages" "pbad02" "index.html"))
              err-str (str err-w)
              doc-warns (mapv :message (:warnings doc-res))]
          (is (empty? (:errors doc-res)) (pr-str doc-res))
          (is (str/includes? html-1 "data-table-sticky=\"1\""))
          (is (not (str/includes? html-1 "data-table-overflow")))
          (is (not (str/includes? html-1 "data-code-sticky-ln")))
          (is (str/includes? html-2 "data-table-overflow=\"fit\"") "invalid front matter falls back to site-wide :fit")
          (is (str/includes? html-2 "data-code-sticky-ln=\"true\"") "invalid stickyLineNumbers falls back to site-wide true")
          (is (str/includes? err-str "front matter tables: \"bogus\"") err-str)
          (is (str/includes? err-str "front matter sticky-line-numbers: \"nope\"") err-str)
          (is (some #(str/includes? % "front matter tables: \"bogus\"") doc-warns) (pr-str doc-warns))
          (is (some #(str/includes? % "front matter sticky-line-numbers: \"nope\"") doc-warns) (pr-str doc-warns)))))))

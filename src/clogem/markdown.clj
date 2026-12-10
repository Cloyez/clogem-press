;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.markdown
  "nextjournal/markdown wrapper (DESIGN.md §5.2 step 4), extended with
  configurable `:markdown` syntax, typography, GitHub alerts, and built-in
  KaTeX math delimiters.

  Core renderer overrides:

    :html-block / :html-inline  raw passthrough — REQUIRED. Without it the
                                default renderer emits a red \"Unknown type\"
                                box instead of the author's HTML.
    :heading                    anchor link built from the pre-computed slug
    :link                       permalink-aware rewriting with dead-link warnings
    :code                       `clogem.highlight/code-block` (Chroma, Phase 4 C)

  ## Heading slugs: what nextjournal/markdown actually does

  DESIGN.md called these \"GitHub-style\" and flagged CJK/Tamil behaviour as
  untested. Measured under bb 1.13.219 (nextjournal/markdown 0.7.225), the real
  algorithm is: strip inline markup to text, trim, lower-case (Unicode-aware),
  replace each space with `-`, replace `_` with `-`, and **leave everything else
  alone** — then de-duplicate within a document with `-2`, `-3` suffixes.

  `anchor-id` applies one deterministic repair — collapse any residual Unicode
  whitespace to `-` — and is used by BOTH the heading renderer and the TOC, so
  the two can never disagree. `clogem.util/url-encode-fragment` handles the
  href side."
  (:require [clojure.string :as str]
            [clojure.walk :as walk]
            [hiccup2.core :as h]
            [nextjournal.markdown :as md]
            [clogem.config :as config]
            [clogem.containers :as containers]
            [clogem.diag :as diag]
            [clogem.highlight :as highlight]
            [clogem.i18n :as i18n]
            [clogem.math :as math]
            [clogem.plugins :as plugins]
            [clogem.util :as u]))

(defn anchor-id
  "The pre-computed slug, repaired so it is a valid HTML id.

  The only repair is whitespace → `-`; everything else is passed through, so the
  id still matches what the AST's :toc carries for every heading that does not
  contain a tab."
  [slug]
  (when slug
    (-> (str slug)
        (str/replace #"\s+" "-")
        (str/replace #"^-+|-+$" ""))))

(defn- node-text
  "The raw text of an html-block / html-inline node. The parser stores the
  markup as :text children rather than on the node itself."
  [node]
  (or (:text node)
      (apply str (map :text (:content node)))))

(defn- children
  [ctx node]
  (map #(md/->hiccup ctx %) (:content node)))

;; ---------------------------------------------------------------------------
;; Normalized `:markdown` options

(defn- md-opts
  [cfg]
  (let [raw  (:markdown cfg)
        m    (merge config/markdown-defaults (when (map? raw) raw))
        mth  (merge (:math config/markdown-defaults) (when (map? (:math raw)) (:math raw)))
        sp   (:smart-punctuation m)
        sp*  (cond
               (or (nil? sp) (false? sp)) nil
               (true? sp) {:quotes :english :dashes true}
               (map? sp)  {:quotes (or (:quotes sp) :english)
                           :dashes (if (contains? sp :dashes) (boolean (:dashes sp)) true)}
               :else      nil)]
    (assoc m :math mth :smart-punctuation sp*)))

;; ---------------------------------------------------------------------------
;; Link rewriting (§5.2 step 4, §6.3)

(defn- external? [href]
  (boolean (re-find #"^(?:[a-zA-Z][a-zA-Z0-9+.-]*:|//|#|mailto:|tel:)" (str href))))

(defn with-base
  "vdoing's `$withBase`: a root-relative site path gets the site's `:base`
  prefixed, so `/assets/x.png` and `/categories/` written by an author work
  on a project site served under `/project/`. Already-prefixed paths and a
  root base are left alone."
  [cfg href]
  ;; the base as `config/base-path` decodes it, emitted percent-encoded —
  ;; `/my docs/` is `/my%20docs/` — and the author's own path as written
  ;; (P4-D.3 item 19)
  (let [base (config/base-path cfg)
        enc  (u/url-encode-path base)]
    (cond
      (= "/" base)                   href
      (str/starts-with? href enc)    href
      (str/starts-with? href base)   (str enc (subs href (count base)))
      :else                          (str/replace (str enc href) #"/{2,}" "/"))))

(defn rewrite-href
  "Resolve a link to its destination URL.

  Four cases are rewritten; everything else passes through untouched:

    `/pages/xxxxxx/`  → the identity URL, resolved to the reader's own language
                        variant when the article has one (§6.3)
    `other.md`        → the article that file belongs to, same resolution
    `#frag`           → percent-encoded, since heading ids may be non-ASCII
    `/anything/else`  → the site :base prefixed (`with-base`)

  A `.md` or `/pages/` target that resolves to nothing is a dead link and warns
  (the design's requirement); the original href is left in place so the page
  still renders."
  [{:keys [cfg articles by-rel-path lang from-path url-for]} href]
  (let [href (str href)]
    (cond
      (str/blank? href) href

      (str/starts-with? href "#")
      (str "#" (u/url-encode-fragment (subs href 1)))

      (external? href) href

      ;; a permalink, with or without a fragment
      (re-find #"^/pages/" href)
      (let [[path frag] (str/split href #"#" 2)
            group (get articles (u/clean-url path))]
        (if group
          (str (url-for group lang) (when frag (str "#" (u/url-encode-fragment frag))))
          (do (diag/warn! from-path (str "link to unknown permalink: " href))
              href)))

      ;; a relative .md link
      (re-find #"\.md(#.*)?$" href)
      (let [[path frag] (str/split href #"#" 2)
            group (get by-rel-path (u/lower path))]
        (if group
          (str (url-for group lang) (when frag (str "#" (u/url-encode-fragment frag))))
          (do (diag/warn! from-path (str "dead link: " href " does not resolve to a page"))
              href)))

      ;; a root-relative site path: assets, index pages, anything hand-written
      (str/starts-with? href "/")
      (with-base cfg href)

      :else href)))

;; ---------------------------------------------------------------------------
;; Pre-pass source scanner (autolink suppression, inline math & sub/sup/mark)

(defn- sentinel-prefix
  "Short PUA-wrapped alphanumeric prefix absent from `s`, containing no
  CommonMark punctuation."
  [^String s]
  (loop [n 0]
    (let [p (str "\uE000cgm" n "x")]
      (if (str/includes? s p)
        (recur (inc n))
        p))))

(defn- need-prepass?
  [opts]
  (let [mth (:math opts)]
    (boolean (or (false? (:autolinks opts))
                 (true? (:subscript opts))
                 (true? (:superscript opts))
                 (true? (:highlight opts))
                 (some? (:smart-punctuation opts))
                 (= :katex (:provider mth))))))

(def ^:private fence-open-re
  #"^([ \t>]*)(`{3,}|~{3,})(.*)$")

(defn- fence-open
  [line]
  (when-let [[_ _ fence info] (re-matches fence-open-re line)]
    (let [ch (first fence)]
      (when-not (and (= \` ch) (str/includes? info "`"))
        {:char ch :len (count fence)}))))

(defn- fence-close?
  [line {:keys [char len]}]
  (when-let [[_ fence] (re-matches #"^[ \t>]*(`{3,}|~{3,})[ \t]*$" line)]
    (and (= char (first fence)) (>= (count fence) len))))

(defn- standalone-math-fence?
  [line]
  (boolean (re-matches #"^[ \t>]*\$\$[ \t]*$" line)))

(defn- ref-link-def?
  [line]
  (boolean (re-matches #"^[ \t>]{0,3}\[[^\]]+\]:[ \t]*\S+.*$" line)))

(defn- blank-line-between?
  "Does `(subs s a b)` cross a blank line (paragraph boundary)?"
  [^String s ^long a ^long b]
  (boolean (re-find #"\r?\n[ \t>]*\r?\n" (subs s a b))))

(defn- count-run
  ^long [^String s ^long i ^long len target]
  (loop [j i]
    (if (and (< j len) (= target (.charAt s j)))
      (recur (inc j))
      (- j i))))

(defn- find-backtick-close
  "Find matching run of `n` backticks in `s` starting from `from`, without
  crossing a blank line."
  [^String s ^long from ^long len ^long n]
  (loop [j from]
    (when (< j len)
      (if (= \` (.charAt s j))
        (let [run (count-run s j len \`)]
          (cond
            (blank-line-between? s from j) nil
            (= run n) j
            :else (recur (+ j run))))
        (recur (inc j))))))

(defn- match-angle-or-html-tag
  "Length of an angle-bracket autolink `<https://...>` or HTML tag `<tag ...>`
  (including raw `<script>...</script>` / `<style>...</style>`) at index `i`,
  or nil."
  [^String s ^long i ^long len]
  (let [tail (subs s i (min len (+ i 2048)))]
    (or (when-let [m (re-find #"^<(?:https?://|mailto:)[^>\s]+>" tail)]
          (count m))
        (when-let [[whole raw-tag] (re-find #"^<(?:(script|style)\b[^>]*>|/?[A-Za-z][A-Za-z0-9-]*(?:\s+(?:\"[^\"]*\"|'[^']*'|[^\"'>])*)?>)" tail)]
          (if raw-tag
            (let [close-re (re-pattern (str "(?is)</" raw-tag "\\s*>"))
                  rest-s   (subs s (+ i (count whole)))
                  cm       (re-matcher close-re rest-s)]
              (if (.find cm)
                (+ (count whole) (.end cm))
                (count whole)))
            (count whole))))))

(defn- scan-link-dest
  "When `s` at `i` starts with `](`, return the index just past the balanced
  link destination `](...)` on the same paragraph, or nil."
  [^String s ^long i ^long len]
  (when (and (< (inc i) len)
             (= \] (.charAt s i))
             (= \( (.charAt s (inc i))))
    (loop [j (+ i 2) depth 1 quote-ch nil angle? false]
      (when (< j len)
        (let [c (.charAt s j)]
          (cond
            (and (= c \newline) (blank-line-between? s i (min len (+ j 4))))
            nil

            (= c \\)
            (recur (min len (+ j 2)) depth quote-ch angle?)

            quote-ch
            (recur (inc j) depth (if (= c quote-ch) nil quote-ch) false)

            angle?
            (recur (inc j) depth nil (not= c \>))

            (= c \<)
            (recur (inc j) depth nil true)

            (or (= c \") (= c \'))
            (recur (inc j) depth c false)

            (= c \()
            (recur (inc j) (inc depth) nil false)

            (= c \))
            (if (= 1 depth)
              (inc j)
              (recur (inc j) (dec depth) nil false))

            :else
            (recur (inc j) depth nil false)))))))

(defn- trim-bare-url
  "Trim trailing prose punctuation and unmatched `)` from a bare URL, matching
  GFM autolink boundary rules."
  [^String url]
  (loop [u url]
    (let [u' (str/replace u #"[.,;:!?]+$" "")]
      (if (str/ends-with? u' ")")
        (let [opens  (count (filter #(= \( %) u'))
              closes (count (filter #(= \) %) u'))]
          (if (> closes opens)
            (recur (subs u' 0 (dec (count u'))))
            u'))
        (if (= u' u) u' (recur u'))))))

(defn- match-bare-url
  "Matched bare `http(s)://...` URL starting at `i` in `s`, or nil."
  [^String s ^long i ^long len]
  (when (and (or (.startsWith s "https://" i) (.startsWith s "http://" i))
             (or (zero? i)
                 (let [prev (.charAt s (dec i))]
                   (not (or (Character/isLetterOrDigit prev)
                            (#{\+ \. \- \/ \:} prev))))))
    (when-let [m (re-find #"^https?://[^\s<>)\]\"]+(?:\([^\s<>)\]\"]*\))*[^\s<>\]\"]*"
                          (subs s i (min len (+ i 2048))))]
      (let [trimmed (trim-bare-url m)]
        (when (> (count trimmed) 8)
          trimmed)))))

(defn- find-next-unescaped-dollar
  [^String s ^long from ^long len]
  (loop [j from]
    (when (< j len)
      (let [c (.charAt s j)]
        (cond
          (= c \\) (recur (+ j 2))
          (= c \$) (when-not (blank-line-between? s from j) j)
          :else    (recur (inc j)))))))

(defn- find-double-dollar-close
  [^String s ^long from ^long len]
  (loop [j from]
    (when (< (inc j) len)
      (let [c (.charAt s j)]
        (cond
          (= c \\) (recur (+ j 2))
          (and (= c \$) (= \$ (.charAt s (inc j)))) j
          :else (recur (inc j)))))))

(defn- currency-false-positive?
  "True when `tex` between `$` and `$` is currency prose rather than TeX, e.g.
  `\"100 (\"` before `($x+1$)`, `\"100 in total (\"`, or a currency table cell
  before a GFM pipe (`|Plan|$100|$x+1$|` or `|Fee | $99 |\\n|Next|$y+1$|`)."
  [^String tex]
  (or
   ;; Ends with an opening bracket right before the next `$`, e.g. `$100 ($x$)`
   (boolean (re-find #"(?:^|[^\\])[(\[{]$" tex))
   ;; Currency cell ending at a GFM table pipe right before another cell's `$`
   (boolean (re-find #"^\d[\d,]*(?:\.\d+)?(?:[ \t,/A-Za-z]+)?[ \t]*(?:\r?\n[ \t]*)?\|(?:[\s\S]*\|)?$" tex))
   ;; Starts with currency digits followed by whitespace and a plain multi-letter
   ;; prose word (not a `\command`), e.g. `$100 and $`
   (boolean (re-find #"^\d[\d,]*(?:\.\d+)?[ \t,;]+[A-Za-z]{2,}\b" tex))))

(defn- match-inline-dollar-math
  "When `s` at `i` opens a valid Pandoc/GitHub `$...$` inline math span (not
  `$$`, not followed by whitespace, closed by the very next unescaped `$` on
  the same paragraph which is not preceded by whitespace and not followed by a
  digit `[0-9]`, and not currency prose), return `[tex next-idx]`."
  [^String s ^long i ^long len]
  (when (and (< (inc i) len)
             (= \$ (.charAt s i))
             (not= \$ (.charAt s (inc i)))
             (not (Character/isWhitespace (.charAt s (inc i)))))
    (when-let [j (find-next-unescaped-dollar s (inc i) len)]
      (when (and (> j (inc i))
                 (not (Character/isWhitespace (.charAt s (dec j))))
                 (not (and (< (inc j) len) (= \$ (.charAt s (inc j)))))
                 (not (and (< (inc j) len) (Character/isDigit (.charAt s (inc j))))))
        (let [tex (subs s (inc i) j)]
          (when-not (currency-false-positive? tex)
            [tex (inc j)]))))))

(defn- find-latex-close
  "Find closing `\\)` or `\\]` in `s` from `from`."
  [^String s from len close-ch allow-blank-lines?]
  (loop [j from]
    (when (< (inc j) len)
      (let [c (.charAt s j)]
        (if (= c \\)
          (if (= close-ch (.charAt s (inc j)))
            (when (or allow-blank-lines? (not (blank-line-between? s from j)))
              j)
            (recur (+ j 2)))
          (recur (inc j)))))))

(defn- scan-short-span
  "Scan a subscript (`~...~`) or superscript (`^...^`) starting at `i`
  (`delim` is `\\~` or `\\^`). Rejects unescaped whitespace and `delim` runs;
  unescapes `\\ ` to space and `\\<delim>` to `<delim>`. Returns `[inner end-i]`
  or nil."
  [^String s ^long i ^long len delim]
  (loop [j (inc i) buf (StringBuilder.)]
    (when (< j len)
      (let [c (.charAt s j)]
        (cond
          (Character/isWhitespace c)
          nil

          (= c \\)
          (when (< (inc j) len)
            (let [nc (.charAt s (inc j))]
              (cond
                (or (= nc \newline) (= nc \return)) nil
                (or (= nc \space) (= nc delim))
                (do (.append buf nc) (recur (+ j 2) buf))
                :else
                (do (.append buf \\) (.append buf nc) (recur (+ j 2) buf)))))

          (= c delim)
          (when (and (pos? (.length buf))
                     (not (and (= delim \~) (< (inc j) len) (= \~ (.charAt s (inc j))))))
            [(str buf) (inc j)])

          :else
          (do (.append buf c) (recur (inc j) buf)))))))

(defn- find-mark-close
  "Find matching closing `==` (not `===`, not `\\=`, not crossing a blank line)
  from `from`."
  [^String s ^long from ^long len]
  (loop [j from]
    (when (< (inc j) len)
      (let [c (.charAt s j)]
        (cond
          (= c \\) (recur (+ j 2))
          (and (= c \=) (= \= (.charAt s (inc j))))
          (cond
            (blank-line-between? s from j) nil
            (and (< (+ j 2) len) (= \= (.charAt s (+ j 2))))
            (recur (+ j (count-run s j len \=)))
            :else j)
          :else (recur (inc j)))))))

(defn- scan-prose-chunk
  "Scan one non-fenced prose chunk, inserting unambiguous sentinels."
  [^String chunk opts {:keys [prefix raws escs imaths bmaths]}]
  (let [len         (count chunk)
        autolinks?  (not (false? (:autolinks opts)))
        sub?        (true? (:subscript opts))
        sup?        (true? (:superscript opts))
        mark?       (true? (:highlight opts))
        smart?      (some? (:smart-punctuation opts))
        mth         (:math opts)
        katex?      (= :katex (:provider mth))
        inline-m?   (and katex? (not (false? (:inline mth))))
        latex-m?    (and katex? (true? (:latex-delimiters mth)))
        emit-tok!   (fn [store-atom tag val]
                      (let [idx (count @store-atom)]
                        (swap! store-atom conj val)
                        (str prefix tag idx "\uE001")))
        sub-o       (str prefix "SUBO\uE001")
        sub-c       (str prefix "SUBC\uE001")
        sup-o       (str prefix "SUPO\uE001")
        sup-c       (str prefix "SUPC\uE001")
        mrk-o       (str prefix "MRKO\uE001")
        mrk-c       (str prefix "MRKC\uE001")
        out         (StringBuilder. len)]
    (loop [i 0 mark-close -1]
      (if (>= i len)
        (str out)
        (if (= i mark-close)
          (do (.append out mrk-c)
              (recur (+ i 2) -1))
          (let [c (.charAt chunk i)]
            (cond
              ;; 1. HTML comment <!-- ... -->
              (.startsWith chunk "<!--" i)
              (let [end (let [k (.indexOf chunk "-->" (+ i 4))]
                          (if (neg? k) len (+ k 3)))]
                (.append out chunk i end)
                (recur end mark-close))

              ;; 2. Inline code backticks `...`
              (= c \`)
              (let [n     (count-run chunk i len \`)
                    close (find-backtick-close chunk (+ i n) len n)
                    end   (if close (+ close n) (+ i n))]
                (.append out chunk i end)
                (recur end mark-close))

              ;; 3. Angle-bracket autolink <https://...> or raw HTML tag <...>
              (= c \<)
              (if-let [span (match-angle-or-html-tag chunk i len)]
                (do (.append out chunk i (+ i span))
                    (recur (+ i span) mark-close))
                (do (.append out c)
                    (recur (inc i) mark-close)))

              ;; 4. Markdown link/image destination `](...)`
              (= c \])
              (if-let [end (scan-link-dest chunk i len)]
                (do (.append out chunk i end)
                    (recur end mark-close))
                (do (.append out c)
                    (recur (inc i) mark-close)))

              ;; 5. Backslash escapes & LaTeX `\( ... \)` / `\[ ... \]`
              (and (= c \\) (< (inc i) len))
              (let [nc (.charAt chunk (inc i))]
                (cond
                  (= nc \\)
                  (do (.append out "\\\\")
                      (recur (+ i 2) mark-close))

                  (and latex-m? (= nc \())
                  (if-let [close (find-latex-close chunk (+ i 2) len \) false)]
                    (do (.append out (emit-tok! imaths "I" (subs chunk (+ i 2) close)))
                        (recur (+ close 2) mark-close))
                    (do (.append out "\\(")
                        (recur (+ i 2) mark-close)))

                  (and latex-m? (= nc \[))
                  (if-let [close (find-latex-close chunk (+ i 2) len \] true)]
                    (do (.append out (emit-tok! bmaths "B" (subs chunk (+ i 2) close)))
                        (recur (+ close 2) mark-close))
                    (do (.append out "\\[")
                        (recur (+ i 2) mark-close)))

                  (and smart? (#{\" \' \- \.} nc))
                  (do (.append out (emit-tok! escs "E" (str nc)))
                      (recur (+ i 2) mark-close))

                  :else
                  (do (.append out \\)
                      (.append out nc)
                      (recur (+ i 2) mark-close))))

              ;; 6. Dollar math (`$$...$$` mid-line and `$...$` inline)
              (and katex? (= c \$))
              (if (and (< (inc i) len) (= \$ (.charAt chunk (inc i))))
                (if-let [close (find-double-dollar-close chunk (+ i 2) len)]
                  (do (.append out (emit-tok! bmaths "B" (subs chunk (+ i 2) close)))
                      (recur (+ close 2) mark-close))
                  (do (.append out "$$")
                      (recur (+ i 2) mark-close)))
                (if-let [[tex next-i] (when inline-m? (match-inline-dollar-math chunk i len))]
                  (do (.append out (emit-tok! imaths "I" tex))
                      (recur next-i mark-close))
                  (do (.append out \$)
                      (recur (inc i) mark-close))))

              ;; 7. Bare URL suppression when `:autolinks false`
              (and (not autolinks?) (= c \h))
              (if-let [url (match-bare-url chunk i len)]
                (do (.append out (emit-tok! raws "R" url))
                    (recur (+ i (count url)) mark-close))
                (do (.append out c)
                    (recur (inc i) mark-close)))

              ;; 8. Highlight `==...==`
              (and mark? (neg? mark-close)
                   (= c \=) (< (inc i) len) (= \= (.charAt chunk (inc i))))
              (let [run (count-run chunk i len \=)]
                (if (= 2 run)
                  (if-let [close (when (and (< (+ i 2) len)
                                            (not (Character/isWhitespace (.charAt chunk (+ i 2)))))
                                   (find-mark-close chunk (+ i 2) len))]
                    (if (and (> close (+ i 2))
                             (not (Character/isWhitespace (.charAt chunk (dec close)))))
                      (do (.append out mrk-o)
                          (recur (+ i 2) close))
                      (do (.append out "==")
                          (recur (+ i 2) mark-close)))
                    (do (.append out "==")
                        (recur (+ i 2) mark-close)))
                  (do (.append out chunk i (+ i run))
                      (recur (+ i run) mark-close))))

              ;; 9. Subscript `~...~` (preserving GFM `~~strikethrough~~`)
              (and sub? (= c \~))
              (let [run (count-run chunk i len \~)]
                (if (>= run 2)
                  (do (.append out chunk i (+ i run))
                      (recur (+ i run) mark-close))
                  (if-let [[inner next-i] (scan-short-span chunk i len \~)]
                    (do (.append out sub-o)
                        (.append out inner)
                        (.append out sub-c)
                        (recur next-i mark-close))
                    ;; Protect lone single `~` so CommonMark does not turn
                    ;; failed `~a b~` into `<del>a b</del>`
                    (do (.append out (emit-tok! raws "R" "~"))
                        (recur (inc i) mark-close)))))

              ;; 10. Superscript `^...^`
              (and sup? (= c \^))
              (if-let [[inner next-i] (scan-short-span chunk i len \^)]
                (do (.append out sup-o)
                    (.append out inner)
                    (.append out sup-c)
                    (recur next-i mark-close))
                (do (.append out \^)
                    (recur (inc i) mark-close)))

              :else
              (do (.append out c)
                  (recur (inc i) mark-close)))))))))

(defn- pre-process-source
  "Split `source` into fenced-code / standalone-`$$` regions vs prose chunks,
  running `scan-prose-chunk` only on prose regions."
  [source opts]
  (let [src    (str source)
        eol    (if (str/includes? src "\r\n") "\r\n" "\n")
        lines  (str/split src #"\r?\n" -1)
        n      (count lines)
        prefix (sentinel-prefix src)
        state  {:prefix prefix
                :raws   (atom [])
                :escs   (atom [])
                :imaths (atom [])
                :bmaths (atom [])}
        autolinks? (not (false? (:autolinks opts)))
        flush-prose! (fn [out prose-lines]
                       (if (seq prose-lines)
                         (conj out (scan-prose-chunk (str/join eol prose-lines) opts state))
                         out))]
    (loop [i 0 fence nil in-bmath? false prose [] out []]
      (if (>= i n)
        {:source (str/join eol (flush-prose! out prose))
         :state  {:prefix prefix
                  :raws   @(:raws state)
                  :escs   @(:escs state)
                  :imaths @(:imaths state)
                  :bmaths @(:bmaths state)}}
        (let [line (nth lines i)]
          (cond
            fence
            (recur (inc i)
                   (if (fence-close? line fence) nil fence)
                   false
                   []
                   (conj (flush-prose! out prose) line))

            in-bmath?
            (recur (inc i)
                   nil
                   (not (standalone-math-fence? line))
                   []
                   (conj (flush-prose! out prose) line))

            (fence-open line)
            (recur (inc i)
                   (fence-open line)
                   false
                   []
                   (conj (flush-prose! out prose) line))

            (standalone-math-fence? line)
            (recur (inc i)
                   nil
                   true
                   []
                   (conj (flush-prose! out prose) line))

            (and (not autolinks?) (ref-link-def? line))
            (recur (inc i)
                   nil
                   false
                   []
                   (conj (flush-prose! out prose) line))

            :else
            (recur (inc i) nil false (conj prose line) out)))))))

;; ---------------------------------------------------------------------------
;; AST post-processing: sentinels, math fences, GitHub alerts, smart punctuation

(defn- transform-math-fences
  "Convert ```` ```math ```` `:code` AST nodes into `:block-formula` nodes when
  `:markdown :math {:provider :katex :code-block true}` is active."
  [ast]
  (walk/postwalk
   (fn [node]
     (if (and (map? node)
              (= :code (:type node))
              (= "math" (some-> (:info node) highlight/parse-info :lang u/lower)))
       {:type :block-formula
        :text (str/replace (highlight/node-text node) #"\r?\n$" "")}
       node))
   ast))

(defn- clean-slug-sentinels
  "Strip/expand sentinel markers inside a precomputed heading/TOC `:id`
  (`nextjournal.markdown` lowercases heading ids during parsing)."
  [^String id {:keys [prefix raws escs imaths bmaths]}]
  (if-not (and id (str/includes? (u/lower id) (u/lower prefix)))
    id
    (let [re (re-pattern (str "(?i)" (java.util.regex.Pattern/quote prefix)
                              "(SUBO|SUBC|SUPO|SUPC|MRKO|MRKC|([REIB])(\\d+))\uE001"))]
      (str/replace id re
                   (fn [[_ _kind tag idx-s]]
                     (if tag
                       (let [idx (parse-long idx-s)
                             v   (case (str/upper-case tag)
                                   "R" (nth raws idx "")
                                   "E" (nth escs idx "")
                                   "I" (nth imaths idx "")
                                   "B" (nth bmaths idx ""))]
                         (-> (str/lower-case v)
                             (str/replace #" " "-")
                             (str/replace #"_" "-")))
                       ""))))))

(defn- restore-raw-only
  "Restore only `R<idx>` tokens in opaque text (e.g. indented code blocks)."
  [^String s {:keys [prefix raws]}]
  (if-not (and s (str/includes? s prefix))
    s
    (let [re (re-pattern (str (java.util.regex.Pattern/quote prefix) "R(\\d+)\uE001"))]
      (str/replace s re (fn [[_ idx-s]] (nth raws (parse-long idx-s) ""))))))

(defn- split-text-sentinels
  "Expand a `:text` node into a sequence of AST nodes and marker tokens."
  [^String s {:keys [prefix raws imaths bmaths]}]
  (if-not (str/includes? s prefix)
    [{:type :text :text s}]
    (let [re      (re-pattern (str (java.util.regex.Pattern/quote prefix)
                                   "(SUBO|SUBC|SUPO|SUPC|MRKO|MRKC|([RIB])(\\d+))\uE001"))
          matcher (re-matcher re s)
          buf     (StringBuilder.)
          out     (transient [])
          flush!  (fn [o]
                    (if (pos? (.length buf))
                      (let [t (str buf)]
                        (.setLength buf 0)
                        (conj! o {:type :text :text t}))
                      o))]
      (loop [last-end 0 o out]
        (if (.find matcher)
          (do
            (.append buf s last-end (.start matcher))
            (let [kind  (.group matcher 1)
                  tag   (.group matcher 2)
                  idx-s (.group matcher 3)]
              (if (= "R" tag)
                (do (.append buf (nth raws (parse-long idx-s) ""))
                    (recur (.end matcher) o))
                (let [o (flush! o)
                      node (case tag
                             "I" {:type :formula :text (nth imaths (parse-long idx-s) "")}
                             "B" {:type :block-formula-inline :text (nth bmaths (parse-long idx-s) "")}
                             {::marker kind})]
                  (recur (.end matcher) (conj! o node))))))
          (do
            (.append buf s last-end (count s))
            (persistent! (flush! o))))))))

(def ^:private marker-pairs
  {"SUBO" ["SUBC" :subscript "~"]
   "SUPO" ["SUPC" :superscript "^"]
   "MRKO" ["MRKC" :mark "=="]})

(defn- fold-markers
  "Fold matching `{::marker ...}` delimiters in `nodes` into `:subscript`,
  `:superscript`, and `:mark` AST nodes."
  [nodes]
  (if-not (some ::marker nodes)
    (vec nodes)
    (let [v (vec nodes)
          n (count v)]
      (loop [i 0 acc []]
        (if (>= i n)
          acc
          (let [item (nth v i)
                mk   (::marker item)]
            (if-let [[close-mk node-type raw-fallback] (get marker-pairs mk)]
              (let [close-idx (loop [j (inc i)]
                                (cond
                                  (>= j n) nil
                                  (= close-mk (::marker (nth v j))) j
                                  :else (recur (inc j))))]
                (if close-idx
                  (let [inner (fold-markers (subvec v (inc i) close-idx))]
                    (recur (inc close-idx)
                           (conj acc {:type node-type :content inner})))
                  (recur (inc i) (conj acc {:type :text :text raw-fallback}))))
              (if mk
                ;; Unmatched closer marker (should not happen) -> drop
                (recur (inc i) acc)
                (recur (inc i) (conj acc item))))))))))

(defn- standalone-inline-bmath
  "If a `:paragraph`'s `:content` holds solely one `:block-formula-inline`
  (plus optional whitespace text), return `{:type :block-formula :text ...}`."
  [content]
  (let [non-blank (remove #(and (= :text (:type %)) (str/blank? (:text %))) content)]
    (when (and (= 1 (count non-blank))
               (= :block-formula-inline (:type (first non-blank))))
      {:type :block-formula :text (:text (first non-blank))})))

(def ^:private opaque-sentinel-types
  #{:code :monospace :html-block :html-inline})

(defn- restore-ast-sentinels
  [node state]
  (cond
    (not (map? node))
    node

    (contains? opaque-sentinel-types (:type node))
    (cond-> node
      (string? (:text node))
      (update :text restore-raw-only state)
      (seq (:content node))
      (update :content (fn [cs]
                         (mapv #(if (string? (:text %))
                                  (update % :text restore-raw-only state)
                                  %)
                               cs))))

    :else
    (let [node (cond-> node
                 (get-in node [:attrs :id])
                 (update-in [:attrs :id] clean-slug-sentinels state)
                 (:toc node)
                 (update :toc restore-ast-sentinels state)
                 (seq (:children node))
                 (update :children #(mapv (fn [c] (restore-ast-sentinels c state)) %)))
          cs   (:content node)]
      (if-not (seq cs)
        node
        (let [expanded (->> cs
                            (mapcat (fn [child]
                                      (if (= :text (:type child))
                                        (split-text-sentinels (:text child) state)
                                        [(restore-ast-sentinels child state)])))
                            fold-markers)]
          (if-let [promoted (and (= :paragraph (:type node))
                                 (standalone-inline-bmath expanded))]
            promoted
            (assoc node :content expanded)))))))

;; ---------------------------------------------------------------------------
;; GitHub Style Alerts (`> [!NOTE]`, `> [!TIP]`, `> [!IMPORTANT]`,
;; `> [!WARNING]`, `> [!CAUTION]`)

(def ^:private github-alert-specs
  {"note"      {:class "custom-block note"           :title-key :container/note}
   "tip"       {:class "custom-block tip"            :title-key :container/tip}
   "important" {:class "custom-block important"      :title-key :container/important}
   "warning"   {:class "custom-block warning"        :title-key :container/warning}
   "caution"   {:class "custom-block danger caution" :title-key :container/caution}})

(def ^:private github-alert-re
  #"^\[!(?i)(note|tip|important|warning|caution)\](?:[ \t]+(.*))?$")

(defn- alert-default-title
  [ctx kind]
  (let [k (:title-key (get github-alert-specs kind))]
    (if (:strings ctx)
      (i18n/tr ctx k)
      (or (get (i18n/theme-strings :en) k) (str/upper-case kind)))))

(defn- parse-github-alert-blockquote
  "If `:blockquote` node `bq` begins with `[!NOTE|TIP|IMPORTANT|WARNING|CAUTION]`,
  transform it into a `:github-alert` node; else return `bq` unchanged."
  [bq]
  (let [blocks (:content bq)
        p0     (first blocks)
        inls   (when (= :paragraph (:type p0)) (:content p0))
        t0     (first inls)]
    (if-not (and (= :text (:type t0)) (string? (:text t0)))
      bq
      (if-let [[_ raw-kind rest-first-text] (re-matches github-alert-re (:text t0))]
        (let [kind       (u/lower raw-kind)
              spec       (get github-alert-specs kind)
              tail-inls  (rest inls)
              [line-tail after-break]
              (loop [xs tail-inls title-acc []]
                (if (empty? xs)
                  [title-acc []]
                  (let [x (first xs)]
                    (if (#{:softbreak :hardbreak} (:type x))
                      [title-acc (vec (rest xs))]
                      (recur (rest xs) (conj title-acc x))))))
              lead-raw   (some-> rest-first-text str/triml)
              lead-title (not-empty (if (seq line-tail) lead-raw (some-> lead-raw str/trimr)))
              title-inls (vec (concat (when lead-title [{:type :text :text lead-title}])
                                      line-tail))
              rem-blocks (vec (concat (when (seq after-break)
                                        [(assoc p0 :content after-break)])
                                      (rest blocks)))]
          {:type        :github-alert
           :alert-kind  kind
           :alert-class (:class spec)
           :title-nodes title-inls
           :content     rem-blocks})
        bq))))

(defn- transform-github-alerts
  [ast]
  (walk/postwalk
   (fn [node]
     (if (and (map? node) (= :blockquote (:type node)))
       (parse-github-alert-blockquote node)
       node))
   ast))

;; ---------------------------------------------------------------------------
;; Smart Punctuation (`:smart-punctuation`)

(def ^:private quote-palettes
  {:english    {:dq-open "\u201c" :dq-close "\u201d"
                :sq-open "\u2018" :sq-close "\u2019" :apos "\u2019"}
   :guillemets {:dq-open "\u00ab" :dq-close "\u00bb"
                :sq-open "\u2039" :sq-close "\u203a" :apos "\u2019"}
   :german     {:dq-open "\u201e" :dq-close "\u201c"
                :sq-open "\u201a" :sq-close "\u2018" :apos "\u2019"}})

(def ^:private open-context-chars
  #{\( \[ \{ \- \u2013 \u2014 \/})

(defn- opening-boundary?
  [ch]
  (or (nil? ch)
      (Character/isWhitespace ^char ch)
      (contains? open-context-chars ch)))

(defn- decade-at?
  "Does `stream` at `idx` (pointing to `'`) match `'90s` / `'80s`?"
  [^String stream ^long idx ^long len]
  (and (<= (+ idx 4) len)
       (Character/isDigit (.charAt stream (+ idx 1)))
       (Character/isDigit (.charAt stream (+ idx 2)))
       (= \s (.charAt stream (+ idx 3)))
       (or (= (+ idx 4) len)
           (not (Character/isLetterOrDigit (.charAt stream (+ idx 4)))))))

(def ^:private smart-opaque-inline-types
  #{:monospace :formula :block-formula :block-formula-inline :html-inline :html-block :image})

(def ^:private smart-transparent-inline-types
  #{:em :strong :strikethrough :link :subscript :superscript :mark})

(defn- apply-dashes
  [^String s]
  (-> s
      (str/replace "---" "\u2014")
      (str/replace "--" "\u2013")
      (str/replace "..." "\u2026")))

(defn- collect-inline-stream
  "Build virtual character stream over inline `nodes` to track character
  context across formatting siblings. Returns `{:stream str :spans {path [start end]}}`."
  [nodes]
  (let [sb    (StringBuilder.)
        spans (volatile! {})]
    (letfn [(walk-inlines [xs path-prefix]
              (doseq [[idx node] (map-indexed vector xs)
                      :let [p (conj path-prefix idx)
                            t (:type node)]]
                (cond
                  (= :text t)
                  (let [txt   (str (:text node))
                        start (.length sb)]
                    (.append sb txt)
                    (vswap! spans assoc p [start (.length sb)]))

                  (#{:softbreak :hardbreak} t)
                  (.append sb \newline)

                  (contains? smart-opaque-inline-types t)
                  (.append sb \uFFFC)

                  (and (contains? smart-transparent-inline-types t) (seq (:content node)))
                  (walk-inlines (:content node) p)

                  (seq (:content node))
                  (walk-inlines (:content node) p))))]
      (walk-inlines nodes [])
      {:stream (str sb) :spans @spans})))

(defn- transform-quotes-on-stream
  "Compute per-character replacement array over `stream` for `palette`."
  [^String stream {:keys [dq-open dq-close sq-open sq-close apos]}]
  (let [len  (count stream)
        outs (object-array len)]
    (loop [i 0 dq-depth 0 sq-depth 0]
      (if (>= i len)
        outs
        (let [c    (.charAt stream i)
              prev (when (pos? i) (.charAt stream (dec i)))
              nxt  (when (< (inc i) len) (.charAt stream (inc i)))]
          (cond
            (= c \")
            (let [can-open?  (and (some? nxt)
                                  (not (Character/isWhitespace ^char nxt))
                                  (or (opening-boundary? prev) (= prev \') (= prev \u2018)))
                  can-close? (and (some? prev) (not (Character/isWhitespace ^char prev)))
                  open?      (cond
                               (and can-open? (not can-close?)) true
                               (and can-close? (not can-open?)) false
                               (pos? dq-depth) false
                               :else can-open?)]
              (aset outs i (if open? dq-open dq-close))
              (recur (inc i) (if open? (inc dq-depth) (max 0 (dec dq-depth))) sq-depth))

            (= c \')
            (cond
              ;; Intraword contraction / elision: `don't`, `l'arbre`, `geht's`
              (and prev nxt
                   (Character/isLetterOrDigit ^char prev)
                   (Character/isLetterOrDigit ^char nxt))
              (do (aset outs i apos)
                  (recur (inc i) dq-depth sq-depth))

              ;; Decade abbreviation: `'90s`
              (and (opening-boundary? prev) (decade-at? stream i len))
              (do (aset outs i apos)
                  (recur (inc i) dq-depth sq-depth))

              :else
              (let [can-open?  (and (some? nxt)
                                    (not (Character/isWhitespace ^char nxt))
                                    (or (opening-boundary? prev) (= prev \") (= prev \u201c)))
                    can-close? (and (some? prev) (not (Character/isWhitespace ^char prev)))]
                (cond
                  (and can-open? (not can-close?))
                  (do (aset outs i sq-open)
                      (recur (inc i) dq-depth (inc sq-depth)))

                  ;; Closing an open single-quoted span `'...'`
                  (and can-close? (pos? sq-depth))
                  (do (aset outs i sq-close)
                      (recur (inc i) dq-depth (dec sq-depth)))

                  ;; Trailing possessive without open single quote: `dogs'`, `Hans'`
                  (and can-close? (not can-open?))
                  (do (aset outs i apos)
                      (recur (inc i) dq-depth sq-depth))

                  can-open?
                  (do (aset outs i sq-open)
                      (recur (inc i) dq-depth (inc sq-depth)))

                  :else
                  (do (aset outs i apos)
                      (recur (inc i) dq-depth sq-depth)))))

            :else
            (do (aset outs i (str c))
                (recur (inc i) dq-depth sq-depth))))))))

(defn- smarten-inline-nodes
  "Apply smart quotes and/or dashes across inline `nodes` sharing a block."
  [nodes {:keys [quotes dashes]}]
  (if (empty? nodes)
    nodes
    (let [palette (get quote-palettes quotes)
          {:keys [stream spans]} (when palette (collect-inline-stream nodes))
          outs    (when palette (transform-quotes-on-stream stream palette))]
      (letfn [(rebuild [xs path-prefix]
                (vec
                 (map-indexed
                  (fn [idx node]
                    (let [p (conj path-prefix idx)
                          t (:type node)]
                      (cond
                        (= :text t)
                        (let [q-str (if outs
                                      (let [[a b] (get spans p)
                                            sb    (StringBuilder. (- (long b) (long a)))]
                                        (loop [k (long a)]
                                          (when (< k (long b))
                                            (.append sb ^String (aget ^objects outs k))
                                            (recur (inc k))))
                                        (str sb))
                                      (str (:text node)))
                              d-str (if dashes (apply-dashes q-str) q-str)]
                          (assoc node :text d-str))

                        (contains? smart-opaque-inline-types t)
                        node

                        (and (contains? smart-transparent-inline-types t) (seq (:content node)))
                        (update node :content rebuild p)

                        :else node)))
                  xs)))]
        (rebuild nodes [])))))

(def ^:private smart-inline-block-types
  #{:paragraph :heading :table-data :table-header :plain :toc})

(def ^:private smart-skip-block-types
  #{:code :block-formula :block-formula-inline :html-block :html-inline})

(defn- apply-smart-punctuation
  [node sp-opts]
  (cond
    (not (map? node))
    node

    (contains? smart-skip-block-types (:type node))
    node

    :else
    (let [node (cond-> node
                 (:toc node)
                 (update :toc apply-smart-punctuation sp-opts)
                 (seq (:children node))
                 (update :children #(mapv (fn [c] (apply-smart-punctuation c sp-opts)) %))
                 (seq (:title-nodes node))
                 (update :title-nodes smarten-inline-nodes sp-opts))]
      (cond
        (and (contains? smart-inline-block-types (:type node)) (seq (:content node)))
        (update node :content smarten-inline-nodes sp-opts)

        (seq (:content node))
        (update node :content #(mapv (fn [c] (apply-smart-punctuation c sp-opts)) %))

        :else node))))

(defn- restore-escaped-punct
  [ast {:keys [prefix escs]}]
  (if (empty? escs)
    ast
    (let [re (re-pattern (str (java.util.regex.Pattern/quote prefix) "E(\\d+)\uE001"))]
      (walk/postwalk
       (fn [node]
         (if (and (map? node) (= :text (:type node)) (str/includes? (str (:text node)) prefix))
           (update node :text #(str/replace % re (fn [[_ idx-s]] (nth escs (parse-long idx-s) ""))))
           node))
       ast))))

;; ---------------------------------------------------------------------------
;; Renderers

(defn renderers
  [link-ctx]
  (let [cfg         (:cfg link-ctx)
        opts        (md-opts cfg)
        katex?      (math/enabled? cfg)
        reg         (plugins/registry-of cfg)
        has-fences? (seq (:code-fences reg))
        has-ast?    (seq (:ast-renderers reg))
        base        (cond-> (assoc md/default-hiccup-renderers

                                   :html-block  (fn [_ctx node] (h/raw (node-text node)))
                                   :html-inline (fn [_ctx node] (h/raw (node-text node)))

                                   :subscript   (fn [ctx node] (into [:sub] (children ctx node)))
                                   :superscript (fn [ctx node] (into [:sup] (children ctx node)))
                                   :mark        (fn [ctx node] (into [:mark.clogem-mark] (children ctx node)))

                                   :github-alert
                                   (fn [ctx node]
                                     (let [{:keys [alert-kind alert-class title-nodes]} node
                                           title (if (seq title-nodes)
                                                   (map #(md/->hiccup ctx %) title-nodes)
                                                   [(alert-default-title link-ctx alert-kind)])]
                                       (into [:div {:class alert-class}
                                              (into [:p.custom-block-title] title)]
                                             (children ctx node))))

                                   :formula
                                   (if katex?
                                     (fn [_ctx node] [:span.clogem-math-inline (:text node)])
                                     (fn [_ctx node] (str "$" (:text node) "$")))

                                   :block-formula
                                   (if katex?
                                     (fn [_ctx node] [:div.clogem-math-block (:text node)])
                                     (fn [_ctx node] [:p (str "$$" (:text node) "$$")]))

                                   :block-formula-inline
                                   (if katex?
                                     (fn [_ctx node] [:span.clogem-math-block (:text node)])
                                     (fn [_ctx node] (str "$$" (:text node) "$$")))

                                   :heading
                                   (fn [ctx node]
                                     (let [id (anchor-id (get-in node [:attrs :id]))]
                                       (into [(keyword (str "h" (:heading-level node)))
                                              (cond-> {} id (assoc :id id))
                                              (when id
                                                [:a.header-anchor (cond-> {:href (str "#" (u/url-encode-fragment id))
                                                                           :aria-hidden "true"}
                                                                    ;; D-P3-9: the `#` is chrome, not text
                                                                    (= :pagefind (get-in link-ctx [:cfg :search :provider]))
                                                                    (assoc :data-pagefind-ignore ""))
                                                 "#"])]
                                             (children ctx node))))

                                   :link
                                   (fn [ctx node]
                                     (let [href (rewrite-href link-ctx (get-in node [:attrs :href]))
                                           ext? (external? href)]
                                       (into [:a (cond-> {:href href}
                                                   (:title (:attrs node)) (assoc :title (:title (:attrs node)))
                                                   (and ext? (str/starts-with? (str href) "http"))
                                                   (assoc :target "_blank" :rel "noopener noreferrer"))]
                                             (children ctx node))))

                                   ;; images: the src is a link too — `/assets/x.png` needs the base
                                   :image
                                   (fn [_ctx node]
                                     (let [{:keys [src alt title]} (:attrs node)]
                                       [:img (cond-> {:src (rewrite-href link-ctx src)
                                                      :alt (or alt (md/node->text node))}
                                               title (assoc :title title))]))

                                   ;; Phase 4 Task C: Chroma behind the seam Phase 1 left here
                                   ;; (`clogem.highlight`), with Plugin API `:code-fences`
                                   ;; intercepting claimed languages before Chroma.
                                   :code
                                   (if has-fences?
                                     (fn [_ctx node]
                                       (let [raw-lang (:lang (highlight/parse-info (:info node)))]
                                         (if (plugins/code-fence? reg raw-lang)
                                           (plugins/dispatch-code-fence
                                            reg cfg
                                            {:lang     raw-lang
                                             :code     (node-text node)
                                             :info     (:info node)
                                             :node     node
                                             :page-ctx link-ctx})
                                           (highlight/code-block link-ctx node))))
                                     (fn [_ctx node] (highlight/code-block link-ctx node))))

                      (true? (:breaks opts))
                      (assoc :softbreak (fn [_ctx _node] [:br])))]
    (if has-ast?
      (plugins/compose-ast-renderers reg cfg base link-ctx)
      base)))

;; ---------------------------------------------------------------------------
;; Public API

(defn- strip-unenabled-block-formulas
  "When math provider is `:none`, convert any `:block-formula` nodes `md/parse`
  produced for `$$...$$` back into ordinary `:paragraph` nodes so `ast-has-math?`
  is false and smart punctuation / rendering never treats them as active math."
  [ast]
  (walk/postwalk
   (fn [node]
     (if (and (map? node) (= :block-formula (:type node)))
       {:type :paragraph :content [{:type :text :text (str "$$" (:text node) "$$")}]}
       node))
   ast))

(defn parse
  "Source → AST, after the container pre-pass (`clogem.containers/expand`) and
  configured `:markdown` transformations.
  `ctx` is the page context — `:cfg :lang :strings :dev?` for containers' and
  GitHub alerts' default titles in the page's language, plus the link context
  for card-list hrefs; the one-arity form is for ad-hoc parsing with English
  titles."
  ([source] (parse source {}))
  ([source ctx]
   (let [cfg      (:cfg ctx)
         opts     (md-opts cfg)
         expanded (containers/expand source (assoc ctx :rewrite-href #(rewrite-href ctx %)))
         pre?     (need-prepass? opts)
         {:keys [source state]} (if pre?
                                  (pre-process-source expanded opts)
                                  {:source expanded :state nil})
         ast      (md/parse {:disable-inline-formulas true} source)
         ast      (cond-> ast
                    (not (math/enabled? cfg)) strip-unenabled-block-formulas
                    (math/code-block? cfg)    transform-math-fences
                    pre?                      (restore-ast-sentinels state)
                    (not (false? (:github-alerts opts))) transform-github-alerts
                    (:smart-punctuation opts) (apply-smart-punctuation (:smart-punctuation opts))
                    (and pre? (seq (:escs state))) (restore-escaped-punct state))]
     ast)))

(defn ->hiccup
  [ast link-ctx]
  (md/->hiccup (renderers link-ctx) ast))

(defn render
  "Markdown source → hiccup."
  [source ctx]
  (->hiccup (parse source ctx) ctx))

(def more-marker-re #"<!--\s*more\s*-->")

(defn drop-leading-h1
  "The body's leading `# Title` duplicates the title the theme already
  renders (D-P2-9): an excerpt starts after it, and the article body is
  rendered without it so a page carries one <h1>, not two."
  [ast]
  (let [c (:content ast)]
    (if (and (= :heading (:type (first c))) (= 1 (:heading-level (first c))))
      (assoc ast :content (vec (rest c)))
      ast)))

(defn excerpt
  "The homepage excerpt of an article (D-P2-5, as amended in 0.1.1):
  everything before `<!-- more -->`, with the leading h1 dropped — and nil
  when there is no marker, as in VuePress and vdoing, which take an excerpt
  only from the marker. (A first-paragraph fallback cut real cards off
  mid-sentence.)

  Rendered under `diag/quietly`: the article page is the authoritative render
  and reports every real problem once; the excerpt would repeat each one per
  language home, and the slice can cut a `::: tip` open and warn about a
  container the article closes. The hiccup is realized inside the binding."
  [source link-ctx]
  (let [src (str source)]
    (when (re-find more-marker-re src)
      (diag/quietly
       (let [ast (drop-leading-h1 (parse (first (str/split src more-marker-re 2)) link-ctx))]
         (when (seq (:content ast))
           (walk/postwalk identity (->hiccup ast link-ctx))))))))

(defn toc-entries
  "Flatten the AST's :toc into [{:level :id :text :href}] with repaired ids,
  so the right-hand TOC bar and the heading anchors agree by construction.
  `:href` is the percent-encoded fragment (`#` + `url-encode-fragment`), the
  same encoding the heading anchor uses; the scroll-spy decodes it again
  before `getElementById`, because ids are stored unencoded."
  [ast]
  (letfn [(walk [node]
            (concat
             (when-let [lvl (:heading-level node)]
               (let [id (anchor-id (get-in node [:attrs :id]))]
                 [{:level lvl
                   :id    id
                   :text  (md/node->text node)
                   :href  (str "#" (u/url-encode-fragment (str id)))}]))
             (mapcat walk (:children node))))]
    (vec (mapcat walk (:children (:toc ast))))))

(defn toc
  "The right-hand TOC of D-P2-9: heading levels 2 … (1 + `depth`) — so the
  vdoing default `sidebarDepth: 2` shows h2–h3 — with the body's leading h1
  and every other h1 dropped, since the theme already renders the title."
  [ast depth]
  (let [depth (long (or depth 2))]
    (if (< depth 1)
      []                                   ; vdoing: `sidebarDepth: 0` = no TOC
      (filterv #(<= 2 (:level %) (inc depth)) (toc-entries ast)))))

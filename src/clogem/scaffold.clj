;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.scaffold
  "Content scaffolding (`bb new`) and surgical front-matter editing (`bb edit-fm`).

  Every front-matter edit obeys clogem-press's core rule: **never reserialize
  existing YAML or EDN blocks**. UTF-8 BOM, line endings (`\\r\\n` vs `\\n`),
  comments, blank lines, key ordering, and the Markdown body are preserved
  byte-for-byte."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.frontmatter :as fm]
            [clogem.model :as model]
            [clogem.scan :as scan]
            [clogem.util :as u])
  (:import [java.time LocalDateTime]
           [java.time.format DateTimeFormatter]
           [java.util.regex Pattern]))

;; ---------------------------------------------------------------------------
;; Formatting helpers (matching clogem.frontmatter)

(defn- yaml-needs-quoting?
  [^String s]
  (or (str/blank? s)
      (re-find #"[\r\n]" s)
      (re-find #"[:#\[\]{}&*!|>'\"%@`,]" s)
      (re-find #"^[-?]" s)
      (re-find #"^\s|\s$" s)
      (re-matches #"(?i)(true|false|null|~|yes|no|on|off|[+-]?\.inf|\.nan)" s)
      (re-matches #"[-+]?[0-9.eE_]+" s)
      (re-matches #"[-+]?0[xXoObB][0-9a-fA-F_]+" s)
      (re-matches #"\d{4}-\d{1,2}-\d{1,2}" s)))

(defn yaml-scalar
  "Format a single YAML scalar, quoting only values YAML would reinterpret."
  [v]
  (cond
    (nil? v)     "~"
    (boolean? v) (str v)
    (number? v)  (str v)
    (keyword? v) (name v)
    :else (let [s (str v)]
            (if (yaml-needs-quoting? s)
              (str \" (-> s
                          (str/replace "\\" "\\\\")
                          (str/replace "\"" "\\\"")
                          (str/replace "\r" "\\r")
                          (str/replace "\n" "\\n")) \")
              s))))

(defn yaml-lines
  "Format one front-matter key/value pair as a vector of YAML lines."
  [k v]
  (let [k (name k)]
    (cond
      (and (sequential? v) (empty? v)) [(str k ": []")]
      (sequential? v)                  (into [(str k ":")]
                                             (map #(str "  - " (yaml-scalar %)) v))
      (and (map? v) (empty? v))        [(str k ": {}")]
      (map? v)                         (into [(str k ":")]
                                             (map (fn [[mk mv]]
                                                    (str "  " (name mk) ": " (yaml-scalar mv))) v))
      :else                            [(str k ": " (yaml-scalar v))])))

(defn- edn-line
  [k v]
  (str " " (pr-str (keyword (name k))) " " (pr-str v)))

;; ---------------------------------------------------------------------------
;; Part 1: Surgical YAML editing

(defn- yaml-key-pattern
  "Regex matching top-level YAML key `kname` (unquoted or single/double quoted)
  at column 0, followed by `:` and whitespace or end-of-line."
  [kname]
  (let [q (Pattern/quote kname)]
    (re-pattern (str "^(?:" q "|\"(?:" q ")\"|'(?:" q ")')[ \\t]*:(?:[ \\t]|$)"))))

(defn- yaml-continuation-line?
  "True if `line` (non-blank) can continue the preceding top-level YAML key:
  indented content, a column-0 sequence item (`- ...`), or a closing flow
  bracket/brace (`]` / `}`)."
  [line]
  (boolean
   (or (re-find #"^[ \t]+\S" line)
       (re-find #"^-(?:[ \t]|$)" line)
       (re-find #"^[\]}]" line))))

(defn- find-yaml-key-span
  "Locate the first top-level YAML key `kname` in `lines` (a vector of lines).
  Returns `[start end]` (half-open indices) covering the key line, its
  continuation lines, and any blank lines strictly between continuation lines,
  stopping before the next column-0 key, column-0 comment, or trailing blank
  lines. Returns nil when absent."
  [lines kname]
  (let [pat (yaml-key-pattern kname)
        n   (count lines)]
    (loop [i 0]
      (when (< i n)
        (if (re-find pat (nth lines i))
          (let [end (loop [j       (inc i)
                           last-in (inc i)]
                      (if (>= j n)
                        last-in
                        (let [line (nth lines j)]
                          (cond
                            (str/blank? line)
                            (recur (inc j) last-in)

                            (yaml-continuation-line? line)
                            (recur (inc j) (inc j))

                            :else
                            last-in))))]
            [i end])
          (recur (inc i)))))))

(defn- yaml-set-one
  [lines k v]
  (let [kname (name k)
        repl  (yaml-lines kname v)]
    (if-let [[start end] (find-yaml-key-span lines kname)]
      (vec (concat (subvec lines 0 start) repl (subvec lines end)))
      ;; Append before any trailing blank lines so formatting stays clean.
      (let [trim-end (loop [j (count lines)]
                       (if (and (pos? j) (str/blank? (nth lines (dec j))))
                         (recur (dec j))
                         j))]
        (vec (concat (subvec lines 0 trim-end) repl (subvec lines trim-end)))))))

(defn- yaml-remove-one
  [lines k]
  (let [kname (name k)]
    (loop [ls lines]
      (if-let [[start end] (find-yaml-key-span ls kname)]
        (recur (vec (concat (subvec ls 0 start) (subvec ls end))))
        ls))))

;; ---------------------------------------------------------------------------
;; Part 1: Surgical EDN editing

(defn- edn-ws? [^Character ch]
  (or (= ch \space) (= ch \tab) (= ch \newline) (= ch \return) (= ch \,)))

(defn- edn-delim? [^Character ch]
  (or (= ch \() (= ch \)) (= ch \[) (= ch \]) (= ch \{) (= ch \}) (= ch \") (= ch \;)))

(declare scan-edn-form)

(defn- skip-edn-trivia
  "Advance index past whitespace, commas, and `;` line comments."
  [^String s idx]
  (let [n (.length s)]
    (loop [i idx]
      (if (>= i n)
        i
        (let [ch (.charAt s i)]
          (cond
            (edn-ws? ch) (recur (inc i))
            (= ch \;)    (recur (loop [j (inc i)]
                                  (if (or (>= j n) (= (.charAt s j) \newline))
                                    j
                                    (recur (inc j)))))
            :else i))))))

(defn- scan-edn-string
  [^String s start]
  (let [n (.length s)]
    (loop [i (inc start)]
      (if (>= i n)
        n
        (let [ch (.charAt s i)]
          (cond
            (= ch \\) (recur (min n (+ i 2)))
            (= ch \") (inc i)
            :else     (recur (inc i))))))))

(defn- scan-edn-char
  [^String s start]
  (let [n (.length s)]
    (if (>= (inc start) n)
      n
      (loop [i (+ start 2)]
        (if (or (>= i n)
                (edn-ws? (.charAt s i))
                (edn-delim? (.charAt s i)))
          i
          (recur (inc i)))))))

(defn- scan-edn-atom
  [^String s start]
  (let [n (.length s)]
    (loop [i start]
      (if (or (>= i n)
              (edn-ws? (.charAt s i))
              (edn-delim? (.charAt s i)))
        i
        (recur (inc i))))))

(defn- scan-edn-collection
  [^String s start close-ch]
  (let [n (.length s)]
    (loop [i (inc start)]
      (let [i (skip-edn-trivia s i)]
        (cond
          (>= i n) n
          (= (.charAt s i) close-ch) (inc i)
          :else
          (let [next-i (scan-edn-form s i)]
            (if (<= next-i i)
              (inc i)
              (recur next-i))))))))

(defn- scan-edn-form
  "Return the exclusive end index of the EDN form beginning at `start`."
  [^String s start]
  (let [n (.length s)]
    (if (>= start n)
      n
      (let [ch (.charAt s start)]
        (case ch
          \" (scan-edn-string s start)
          \\ (scan-edn-char s start)
          \( (scan-edn-collection s start \))
          \[ (scan-edn-collection s start \])
          \{ (scan-edn-collection s start \})
          \# (let [nxt (inc start)]
               (if (>= nxt n)
                 n
                 (let [c2 (.charAt s nxt)]
                   (cond
                     (= c2 \{) (scan-edn-collection s nxt \})
                     (= c2 \") (scan-edn-string s nxt)
                     (= c2 \_) (let [after-disc (scan-edn-form s (skip-edn-trivia s (inc nxt)))]
                                 after-disc)
                     :else     (let [tag-end    (scan-edn-atom s nxt)
                                     val-start  (skip-edn-trivia s tag-end)]
                                 (scan-edn-form s val-start))))))
          (scan-edn-atom s start))))))

(defn- skip-edn-trivia-and-discards
  "Advance index past whitespace, commas, `;` comments, and `#_ <form>` discards."
  [^String s idx]
  (let [n (.length s)]
    (loop [i (skip-edn-trivia s idx)]
      (if (and (< (inc i) n)
               (= (.charAt s i) \#)
               (= (.charAt s (inc i)) \_))
        (let [after (scan-edn-form s (skip-edn-trivia s (+ i 2)))]
          (recur (skip-edn-trivia s after)))
        i))))

(defn- scan-edn-map
  "Scan a top-level EDN map in `s`.
  Returns `{:open <idx> :close <idx> :entries [{:key :key-start :key-end :val-start :val-end} ...]}`
  or nil if `s` does not contain a well-formed top-level `{ ... }`."
  [^String s]
  (let [n    (.length s)
        open (skip-edn-trivia-and-discards s 0)]
    (when (and (< open n) (= \{ (.charAt s open)))
      (loop [i       (inc open)
             entries []]
        (let [i (skip-edn-trivia-and-discards s i)]
          (cond
            (>= i n) nil
            (= (.charAt s i) \})
            {:open open :close i :entries entries}

            :else
            (let [ks i
                  ke (scan-edn-form s ks)
                  vs (skip-edn-trivia-and-discards s ke)]
              (when (and (< vs n) (not= (.charAt s vs) \}))
                (let [ve  (scan-edn-form s vs)
                      k   (try (edn/read-string (subs s ks ke))
                               (catch Exception _ nil))]
                  (recur ve (conj entries {:key       k
                                           :key-start ks
                                           :key-end   ke
                                           :val-start vs
                                           :val-end   ve})))))))))))

(defn- edn-entry-matches?
  [entry target-name]
  (let [ek (:key entry)]
    (and (or (keyword? ek) (string? ek))
         (= (name ek) target-name))))

(defn- edn-set-one
  [^String fm-text k v eol]
  (let [parsed (scan-edn-map fm-text)]
    (when-not parsed
      (throw (ex-info "clogem-press: malformed EDN front matter (could not locate top-level map)."
                      {:babashka/exit 1})))
    (let [kname (name k)
          {:keys [open close entries]} parsed
          match (or (first (filter #(and (keyword? (:key %)) (= (name (:key %)) kname)) entries))
                    (first (filter #(edn-entry-matches? % kname) entries)))]
      (if match
        (str (subs fm-text 0 (:val-start match))
             (pr-str v)
             (subs fm-text (:val-end match)))
        (let [head (subs fm-text 0 close)
              tail (subs fm-text close)]
          (if (and (empty? entries)
                   (str/blank? (subs fm-text (inc open) close)))
            (str (subs fm-text 0 (inc open))
                 (pr-str (keyword kname)) " " (pr-str v)
                 tail)
            (str (str/trimr head) eol (edn-line kname v) tail)))))))

(defn- edn-remove-span
  "Compute `[start end]` byte range to delete for `entry` inside `s`, keeping
  surrounding comments, formatting, and EDN syntax intact."
  [^String s entries idx]
  (let [{:keys [key-start val-end]} (nth entries idx)
        n          (.length s)
        line-start (let [p (.lastIndexOf s "\n" (dec key-start))]
                     (if (neg? p) 0 (inc p)))
        only-ws-before? (str/blank? (subs s line-start key-start))
        after-ve   (loop [j val-end]
                     (if (and (< j n) (#{\space \tab \,} (.charAt s j)))
                       (recur (inc j))
                       j))
        eol-len    (cond
                     (and (< (inc after-ve) n)
                          (= (.charAt s after-ve) \return)
                          (= (.charAt s (inc after-ve)) \newline)) 2
                     (and (< after-ve n)
                          (= (.charAt s after-ve) \newline)) 1
                     :else 0)
        at-close?  (and (< after-ve n) (= (.charAt s after-ve) \}))]
    (cond
      ;; Entry is on its own line and followed by a newline -> remove whole line.
      (and only-ws-before? (pos? eol-len))
      [line-start (+ after-ve eol-len)]

      ;; Entry is on its own line right before `}` -> absorb preceding newline ONLY
      ;; if the previous entry ended on that preceding line (never eat a `;` comment's newline).
      (and only-ws-before? at-close?)
      (let [prev-nl-start (cond
                            (and (>= line-start 2)
                                 (= (.charAt s (- line-start 2)) \return)
                                 (= (.charAt s (dec line-start)) \newline))
                            (- line-start 2)

                            (and (>= line-start 1)
                                 (= (.charAt s (dec line-start)) \newline))
                            (dec line-start)

                            :else nil)
            prev-val-end  (when (pos? idx) (:val-end (nth entries (dec idx))))
            safe-absorb?  (and prev-nl-start
                               prev-val-end
                               (<= prev-val-end prev-nl-start)
                               (boolean (re-matches #"[ \t,]*" (subs s prev-val-end prev-nl-start))))]
        [(if safe-absorb? prev-nl-start line-start) after-ve])

      ;; Entry shares line with `{` (or prior entry) and ends the line.
      (and (not only-ws-before?) (pos? eol-len))
      (let [next-line-start (+ after-ve eol-len)
            next-non-ws     (loop [j next-line-start]
                              (if (and (< j n) (#{\space \tab} (.charAt s j)))
                                (recur (inc j))
                                j))
            next-ch         (when (< next-non-ws n) (.charAt s next-non-ws))]
        (if (and next-ch (not= next-ch \;) (not= next-ch \}) (not= next-ch \newline) (not= next-ch \return))
          [key-start next-non-ws]
          [key-start after-ve]))

      ;; Single-line inline entry before `}`.
      at-close?
      (let [back (loop [j key-start]
                   (if (and (pos? j) (#{\space \tab \,} (.charAt s (dec j))))
                     (recur (dec j))
                     j))]
        [back after-ve])

      ;; Single-line inline entry followed by another entry on the same line.
      :else
      [key-start after-ve])))

(defn- edn-remove-one
  [^String fm-text k]
  (let [kname (name k)]
    (loop [cur fm-text]
      (let [parsed (scan-edn-map cur)]
        (if-not parsed
          (throw (ex-info "clogem-press: malformed EDN front matter (could not locate top-level map)."
                          {:babashka/exit 1}))
          (let [entries (:entries parsed)
                idx     (first (keep-indexed (fn [i e] (when (edn-entry-matches? e kname) i)) entries))]
            (if (nil? idx)
              cur
              (let [[s e] (edn-remove-span cur entries idx)]
                (recur (str (subs cur 0 s) (subs cur e)))))))))))

;; ---------------------------------------------------------------------------
;; Part 1: Public surgical front-matter API

(defn- validate-parsed-fm!
  "Verify that an existing front-matter block parses to a mapping before editing."
  [fm-text path]
  (let [[parsed ds] (diag/collecting (fm/parse-fm fm-text (or path "<text>")))]
    (if (nil? parsed)
      (let [msg (or (some :message (diag/errors ds)) "malformed or non-mapping front matter")]
        (throw (ex-info (str "clogem-press: " (when path (str path ": ")) msg)
                        {:babashka/exit 1 :clogem/path path})))
      parsed)))

(defn- reassemble-fm
  "Reassemble raw markdown text after modifying `fm-text`, preserving BOM, EOL,
  body, and closing fence ending byte-for-byte."
  [raw {:keys [bom fm-text body eol]} new-fm-text]
  (if (= fm-text new-fm-text)
    raw
    (let [close-eol (if (or (seq body) (re-find #"(\r?\n)\z" raw)) eol "")]
      (str bom "---" eol
           new-fm-text eol
           "---" close-eol
           body))))

(defn set-keys
  "Surgically set `updates` (a map or ordered seq of `[k v]` pairs) in `text`'s
  front matter without reserializing existing keys.

  - `:yaml` — replaces existing top-level key spans in place; appends new keys
    before the closing `---`.
  - `:edn`  — replaces existing top-level `:key <form>` values in place; appends
    new pairs before the closing `}`.
  - `:none` — prepends a fresh YAML front-matter block preserving BOM and EOL."
  [text updates]
  (let [pairs (seq updates)]
    (if-not pairs
      text
      (let [{:keys [bom has-fm? fm-text body eol] :as parts} (fm/split-file text)]
        (cond
          (not has-fm?)
          (let [deduped (reduce (fn [acc [k v]]
                                  (let [kname (name k)
                                        idx   (first (keep-indexed (fn [i [ek _]] (when (= (name ek) kname) i)) acc))]
                                    (if idx
                                      (assoc acc idx [k v])
                                      (conj acc [k v]))))
                                [] pairs)]
            (str bom "---" eol
                 (str/join eol (mapcat (fn [[k v]] (yaml-lines k v)) deduped)) eol
                 "---" eol
                 (when-not (or (str/blank? body)
                               (str/starts-with? body "\n")
                               (str/starts-with? body "\r\n"))
                   eol)
                 body))

          (fm/edn-block? fm-text)
          (do (validate-parsed-fm! fm-text nil)
              (let [new-fm (reduce (fn [acc [k v]] (edn-set-one acc k v eol))
                                   fm-text pairs)]
                (reassemble-fm text parts new-fm)))

          :else
          (do (validate-parsed-fm! fm-text nil)
              (let [lines  (if (empty? fm-text) [] (str/split fm-text #"\r?\n" -1))
                    lines' (reduce (fn [ls [k v]] (yaml-set-one ls k v)) lines pairs)
                    new-fm (str/join eol lines')]
                (reassemble-fm text parts new-fm))))))))

(defn remove-keys
  "Surgically remove each key in `ks` from `text`'s YAML or EDN front matter,
  leaving comments, blank lines, other keys, and body untouched. No-op when a
  key is absent or the file has no front matter."
  [text ks]
  (let [ks (seq ks)]
    (if-not ks
      text
      (let [{:keys [has-fm? fm-text eol] :as parts} (fm/split-file text)]
        (cond
          (not has-fm?) text

          (fm/edn-block? fm-text)
          (do (validate-parsed-fm! fm-text nil)
              (let [new-fm (reduce edn-remove-one fm-text ks)]
                (reassemble-fm text parts new-fm)))

          :else
          (do (validate-parsed-fm! fm-text nil)
              (let [lines  (if (empty? fm-text) [] (str/split fm-text #"\r?\n" -1))
                    lines' (reduce yaml-remove-one lines ks)
                    new-fm (str/join eol lines')]
                (reassemble-fm text parts new-fm))))))))

(defn- normalize-fm-list
  [v]
  (cond
    (nil? v)        []
    (sequential? v) (into [] (comp (remove nil?) (map str) (remove str/blank?)) v)
    :else           (if-let [s (u/blank->nil (str v))] [s] [])))

(defn update-list-key
  "Surgically update list-valued front-matter key `k` (e.g. `:tags` or
  `:categories`): removes items in `remove-vals` and appends items in `add-vals`
  not already present (preserving order and deduplicating).

  Returns `text` byte-for-byte unchanged when the resulting list is identical
  to the existing one."
  [text k add-vals remove-vals]
  (let [kw       (keyword (name k))
        add-strs (into [] (comp (remove nil?) (map str) (remove str/blank?)) add-vals)
        rem-set  (into #{} (comp (remove nil?) (map str) (remove str/blank?)) remove-vals)]
    (if (and (empty? add-strs) (empty? rem-set))
      text
      (let [{:keys [has-fm? fm-text]} (fm/split-file text)
            parsed  (if has-fm? (validate-parsed-fm! fm-text nil) {})
            cur     (normalize-fm-list (get parsed kw))
            after   (into [] (remove rem-set) cur)
            updated (reduce (fn [acc item]
                              (if (some #{item} acc) acc (conj acc item)))
                            after add-strs)]
        (if (= updated cur)
          text
          (set-keys text [[kw updated]]))))))

;; ---------------------------------------------------------------------------
;; Shared path & config helpers

(defn- fail!
  ([msg] (fail! msg {}))
  ([msg data]
   (throw (ex-info msg (merge {:babashka/exit 1} data)))))

(defn- load-cfg!
  [site-dir config-file]
  (let [[cfg ds] (diag/collecting
                  (config/load-config (or site-dir ".")
                                      (or config-file "site.edn")
                                      {:content {:write-front-matter false}}))]
    (diag/print-all! ds)
    (diag/throw-on-errors! ds "config error")
    cfg))

(defn- norm-cmp
  [p]
  (let [s (str (fs/normalize (fs/absolutize p)))]
    (if (fs/windows?) (u/lower s) s)))

(defn- path=
  [a b]
  (= (norm-cmp a) (norm-cmp b)))

(defn- within?
  "True if `p` is equal to `dir` or strictly inside `dir`."
  [dir p]
  (let [d      (norm-cmp dir)
        s      (norm-cmp p)
        prefix (str (str/replace d #"[/\\]+$" "") java.io.File/separator)]
    (or (= d s) (str/starts-with? s prefix))))

(defn- strictly-within?
  "True if `p` is strictly inside `dir` (not equal to `dir` itself)."
  [dir p]
  (and (within? dir p) (not (path= dir p))))

(defn- unix-rel
  [root p]
  (let [rel (str (fs/relativize (fs/normalize (fs/absolutize root))
                                (fs/normalize (fs/absolutize p))))]
    (cond-> rel
      (= "\\" java.io.File/separator) (str/replace "\\" "/"))))

(defn- resolve-lang!
  [cfg lang cmd]
  (when (or (nil? lang) (boolean? lang))
    (fail! (str "clogem-press: " cmd ": `--lang` requires a configured language code. Configured languages: "
                (str/join ", " (map name (config/lang-keys cfg))) ".")))
  (let [s (if (keyword? lang) (name lang) (str/trim (str lang)))
        k (when-not (str/blank? s) (config/lang-for-suffix cfg s))
        allowed (set (config/lang-keys cfg))]
    (if (and k (contains? allowed k))
      k
      (fail! (str "clogem-press: " cmd ": unknown language " (pr-str s)
                  ". Configured languages: "
                  (str/join ", " (map name (config/lang-keys cfg))) ".")))))

(defn- normalize-seq-opt
  "Normalize a CLI option value (nil, scalar, or seq) to a vector."
  [v]
  (cond
    (nil? v)        []
    (sequential? v) (vec v)
    :else           [v]))

(defn- parse-list-opt
  "Parse `:tags` or `:categories` for `new!`. Returns nil when option was not
  provided; otherwise a deduplicated vector of trimmed non-blank strings
  (accepting a vector of strings or comma-separated string(s))."
  [v]
  (when (some? v)
    (when (boolean? v)
      (fail! "clogem-press: new: list option requires a value."))
    (let [items (if (sequential? v) v [v])]
      (->> items
           (mapcat #(str/split (str %) #","))
           (map str/trim)
           (remove str/blank?)
           distinct
           vec))))

(defn- parse-order-opt!
  [order]
  (when (some? order)
    (let [n (cond
              (integer? order) (long order)
              (string? order)  (when (re-matches #"\s*[+-]?\d+\s*" order)
                                 (parse-long (str/trim order)))
              :else            nil)]
      (if (and n (not (neg? n)))
        n
        (fail! (str "clogem-press: new: `--order` must be a non-negative integer, got "
                    (pr-str order) "."))))))

(defn- validate-slug!
  [raw-slug]
  (when (boolean? raw-slug)
    (fail! "clogem-press: new: `--slug` requires a value."))
  (let [s (str/trim (str raw-slug))]
    (when (or (str/blank? s)
              (#{"." ".."} s)
              (re-find #"[/\\]" s))
      (fail! (str "clogem-press: new: invalid `--slug` " (pr-str raw-slug)
                  " (must be a non-blank filename segment without path separators).")))
    s))

(defn- derive-slug
  [title raw-slug fallback]
  (if (some? raw-slug)
    (validate-slug! raw-slug)
    (let [s (u/slug title)]
      (if (= "_" s) fallback s))))

(def ^:private fm-date-fmt   (DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm:ss"))
(def ^:private file-date-fmt (DateTimeFormatter/ofPattern "yyyy-MM-dd"))

(defn- resolve-date!
  [date-opt]
  (if (some? date-opt)
    (do
      (when (or (boolean? date-opt) (str/blank? (str date-opt)))
        (fail! "clogem-press: new: `--date` requires a non-blank date string."))
      (let [d (str/trim (str date-opt))]
        (when (u/invalid-date? d)
          (fail! (str "clogem-press: new: `--date` " (pr-str d) " is not a valid calendar date.")))
        {:fm-date   d
         :file-date (if (u/date-shaped? d)
                      (u/iso-date d)
                      (.format (LocalDateTime/now) file-date-fmt))}))
    (let [now (LocalDateTime/now)]
      {:fm-date   (.format now fm-date-fmt)
       :file-date (.format now file-date-fmt)})))

;; ---------------------------------------------------------------------------
;; Part 2: `bb new` (`new!`)

(defn- collect-taken-permalinks
  [cfg ledger]
  (let [from-ledger (into (set (keys (:permalinks ledger)))
                          (keys (:tombstones ledger)))
        cdir        (config/content-dir cfg)
        from-files  (if (fs/directory? cdir)
                      (diag/quietly
                       (into #{}
                             (keep (fn [p]
                                     (when (and (fs/regular-file? p)
                                                (not (u/junk-file? p)))
                                       (when-let [pl (get-in (fm/read-file p) [:front-matter :permalink])]
                                         (when-not (u/unsafe-permalink? pl)
                                           (u/clean-url (str pl)))))))
                             (fs/glob cdir "**.md")))
                      #{})]
    (into from-ledger from-files)))

(defn- mint-permalink
  [cfg taken]
  (let [prefix (get-in cfg [:content :permalink-prefix] "/pages/")
        len    (get-in cfg [:content :permalink-length] 6)]
    (loop [tries 0]
      (let [candidate (u/clean-url (str prefix (u/random-hex len)))]
        (cond
          (not (taken candidate)) candidate
          (> tries 1000) (fail! "clogem-press: new: could not mint a free permalink after 1000 tries.")
          :else (recur (inc tries)))))))

(defn- next-tree-order
  "Inspect existing numbered `.md` files in `dir` and return `(+ 10 (or max 0))`."
  [dir]
  (let [orders (when (fs/directory? dir)
                 (keep (fn [p]
                         (when (and (fs/regular-file? p)
                                    (not (u/junk-file? p)))
                           (let [nm   (str (fs/file-name p))
                                 segs (str/split nm #"\." -1)]
                             (when (and (>= (count segs) 3)
                                        (= "md" (u/lower (last segs))))
                               (let [o (scan/parse-order (first segs))]
                                 (when (and o (not (neg? o))) o))))))
                       (fs/list-dir dir)))]
    (+ 10 (if (seq orders) (apply max orders) 0))))

(defn- parse-source-lang-info
  "Inspect a source markdown file's filename and front matter to determine its
  language and whether its filename carries a configured language suffix."
  [cfg path front-matter]
  (let [fname      (str (fs/file-name path))
        segs       (str/split fname #"\." -1)
        _          (when-not (and (>= (count segs) 2) (= "md" (u/lower (last segs))))
                     (fail! (str "clogem-press: new: `--variant-of` target must be a .md file: " fname)))
        body0      (vec (butlast segs))
        last-seg   (peek body0)
        suffix-hit (when (>= (count body0) 2)
                     (config/lang-for-suffix cfg last-seg))
        fm-lang    (when-let [fl (:lang front-matter)]
                     (config/lang-for-suffix cfg (name fl)))]
    {:lang        (or fm-lang suffix-hit (config/default-lang cfg))
     :suffix-str  (when suffix-hit last-seg)
     :suffix-lang suffix-hit
     :stem        (str/join "." (if suffix-hit (butlast body0) body0))}))

(defn- resolve-variant-source!
  [cfg raw-path]
  (when (or (boolean? raw-path) (str/blank? (str raw-path)))
    (fail! "clogem-press: new: `--variant-of` requires a path to an existing markdown file."))
  (let [cdir       (fs/normalize (fs/absolutize (config/content-dir cfg)))
        sdir       (fs/normalize (fs/absolutize (config/site-dir cfg)))
        p          (fs/path (str raw-path))
        candidates (if (fs/absolute? p)
                     [(fs/normalize p)]
                     [(fs/normalize (fs/path cdir p))
                      (fs/normalize (fs/path sdir p))
                      (fs/normalize (fs/absolutize p))])
        found      (first (filter fs/exists? candidates))]
    (when-not found
      (fail! (str "clogem-press: new: `--variant-of` source file not found: " raw-path)))
    (when-not (fs/regular-file? found)
      (fail! (str "clogem-press: new: `--variant-of` source is not a regular file: " raw-path)))
    (when-not (strictly-within? cdir found)
      (fail! (str "clogem-press: new: `--variant-of` source must be inside the content directory ("
                  cdir "): " found)))
    found))

(defn- resolve-tree-dir!
  [cfg raw-dir]
  (when (or (boolean? raw-dir) (str/blank? (str raw-dir)))
    (fail! "clogem-press: new: `--dir` requires a directory path inside content/ (e.g. `01.Guide`)."))
  (let [norm-str (-> (str raw-dir) str/trim (str/replace "\\" "/"))]
    (when (or (fs/absolute? (fs/path (str raw-dir)))
              (str/starts-with? norm-str "/"))
      (fail! (str "clogem-press: new: `--dir` must be relative to the content directory, got "
                  (pr-str raw-dir) ".")))
    (let [segs (vec (remove str/blank? (str/split norm-str #"/")))]
      (when (empty? segs)
        (fail! (str "clogem-press: new: `--dir` must name a subdirectory inside content/ (e.g. `01.Guide`).")))
      (when (some #{"." ".."} segs)
        (fail! (str "clogem-press: new: `--dir` must not contain `.` or `..` segments: "
                    (pr-str raw-dir) ".")))
      (when (or (contains? scan/excluded-dirs (first segs))
                (some #(str/starts-with? % ".") segs))
        (fail! (str "clogem-press: new: `--dir` " (pr-str raw-dir)
                    " is an excluded or hidden directory (use `--post` for `_posts/`).")))
      (let [cdir   (fs/normalize (fs/absolutize (config/content-dir cfg)))
            target (fs/normalize (apply fs/path cdir segs))]
        (when-not (strictly-within? cdir target)
          (fail! (str "clogem-press: new: `--dir` escapes the content directory: " (pr-str raw-dir))))
        {:dir-path target :segs segs}))))

(def ^:private fill-rank
  (into {} (map-indexed (fn [i k] [k i]) fm/fill-order)))

(defn- render-new-article
  [fm-map title]
  (let [ordered (->> (keys fm-map)
                     (sort-by #(vector (get fill-rank % 999) (name %)))
                     (mapv (fn [k] [k (get fm-map k)])))]
    (str "---\n"
         (str/join "\n" (mapcat (fn [[k v]] (yaml-lines k v)) ordered))
         "\n---\n\n# " title "\n\n")))

(defn- resolve-title
  [title args]
  (when (boolean? title)
    (fail! "clogem-press: new: `--title` requires a value."))
  (let [explicit (when (some? title) (u/blank->nil (str/trim (str title))))
        from-args (let [as (normalize-seq-opt args)]
                    (when (seq as)
                      (u/blank->nil (str/trim (str/join " " (map str as))))))]
    (or explicit from-args)))

(defn new!
  "Scaffold a new Markdown article, blog post, or language variant.

  Modes (mutually exclusive):
  - `--dir <dir>`               numbered tree article under `content/<dir>/`
  - `--post`                    blog post under `content/_posts/`
  - `--variant-of <path> --lang <lang>` translation sharing its source's permalink"
  [{:keys [site-dir config-file title dir post lang variant-of order slug tags categories date dry-run args]}]
  (let [post?       (boolean post)
        dir?        (some? dir)
        variant?    (some? variant-of)
        mode-count  (+ (if post? 1 0) (if dir? 1 0) (if variant? 1 0))
        _           (when (> mode-count 1)
                      (fail! (str "clogem-press: new: conflicting modes — choose exactly one of "
                                  "`--dir`, `--post`, or `--variant-of`.")))
        _           (when (zero? mode-count)
                      (fail! (str "clogem-press: new: specify one mode: `--dir <dir>` for a numbered tree article, "
                                  "`--post` for a blog post, or `--variant-of <path> --lang <lang>` for a language variant.")))
        _           (when (and (some? order) (not dir?))
                      (fail! "clogem-press: new: `--order` is only valid with `--dir`."))
        cfg         (load-cfg! site-dir config-file)
        cdir        (fs/normalize (fs/absolutize (config/content-dir cfg)))
        default-l   (config/default-lang cfg)
        cli-title   (resolve-title title args)
        cli-tags    (parse-list-opt tags)
        cli-cats    (parse-list-opt categories)
        dry-run?    (boolean dry-run)
        ledger      (model/read-ledger cfg)
        plan
        (cond
          ;; -----------------------------------------------------------------
          ;; Mode 1: Language variant (--variant-of <path> --lang <lang>)
          variant?
          (let [target-lang (if (some? lang)
                              (resolve-lang! cfg lang "new")
                              (fail! (str "clogem-press: new: `--variant-of` requires `--lang <lang>`. "
                                          "Configured languages: "
                                          (str/join ", " (map name (config/lang-keys cfg))) ".")))
                src-path    (resolve-variant-source! cfg variant-of)
                [src-file ds] (diag/collecting (fm/read-file src-path))
                _           (diag/throw-on-errors! ds "front matter error")
                src-fm      (:front-matter src-file)
                src-info    (parse-source-lang-info cfg src-path src-fm)
                _           (when (= target-lang (:lang src-info))
                              (fail! (str "clogem-press: new: target language `" (name target-lang)
                                          "` is the same as the source file's language ("
                                          (unix-rel cdir src-path) ").")))
                raw-pl      (:permalink src-fm)
                _           (when (or (nil? raw-pl) (str/blank? (str raw-pl)))
                              (fail! (str "clogem-press: new: source file " (unix-rel cdir src-path)
                                          " has no `permalink:` in front matter.\n"
                                          "  hint: Run `bb fm-fix` first to assign a permalink.")))
                _           (when (u/unsafe-permalink? raw-pl)
                              (fail! (str "clogem-press: new: source file " (unix-rel cdir src-path)
                                          " has an unsafe permalink: " (pr-str raw-pl))))
                permalink   (u/clean-url (str raw-pl))
                final-title (or cli-title
                                (u/blank->nil (some-> (:title src-fm) str str/trim))
                                (:stem src-info))
                final-date  (if (some? date)
                              (:fm-date (resolve-date! date))
                              (or (u/blank->nil (some-> (:date src-fm) str))
                                  (:fm-date (resolve-date! nil))))
                final-cats  (cond
                              (some? cli-cats) cli-cats
                              (contains? src-fm :categories) (normalize-fm-list (:categories src-fm))
                              :else nil)
                final-tags  (cond
                              (some? cli-tags) cli-tags
                              (contains? src-fm :tags) (normalize-fm-list (:tags src-fm))
                              :else [])
                target-name (if (= target-lang default-l)
                              (str (:stem src-info) ".md")
                              (str (:stem src-info) "." (name target-lang) ".md"))
                target-path (fs/normalize (fs/path (fs/parent src-path) target-name))
                fm-map      (cond-> {:title     final-title
                                     :date      final-date
                                     :permalink permalink
                                     :tags      final-tags}
                              (some? final-cats) (assoc :categories final-cats))]
            {:mode        :variant
             :target-path target-path
             :title       final-title
             :permalink   permalink
             :lang        target-lang
             :fm-map      fm-map})

          ;; -----------------------------------------------------------------
          ;; Mode 2: Blog post (--post)
          post?
          (let [_           (when-not cli-title
                              (fail! "clogem-press: new: missing title (pass `--title \"...\"` or positional title text)."))
                target-lang (if (some? lang) (resolve-lang! cfg lang "new") default-l)
                {:keys [fm-date file-date]} (resolve-date! date)
                post-slug   (derive-slug cli-title slug "post")
                stem        (str file-date "-" post-slug)
                target-name (if (= target-lang default-l)
                              (str stem ".md")
                              (str stem "." (name target-lang) ".md"))
                target-path (fs/normalize (fs/path cdir "_posts" target-name))
                taken       (collect-taken-permalinks cfg ledger)
                permalink   (mint-permalink cfg taken)
                final-cats  (if (some? cli-cats)
                              cli-cats
                              [(get-in cfg [:content :category-text] "Notes")])
                final-tags  (or cli-tags [])
                fm-map      (cond-> {:title      cli-title
                                     :date       fm-date
                                     :permalink  permalink
                                     :categories final-cats
                                     :tags       final-tags}
                              (not= target-lang default-l) (assoc :lang (name target-lang)))]
            {:mode         :post
             :target-path  target-path
             :title        cli-title
             :permalink    permalink
             :lang         target-lang
             :implicit-key (str "_posts||" stem)
             :fm-map       fm-map})

          ;; -----------------------------------------------------------------
          ;; Mode 3: Numbered tree article (--dir <dir>)
          :else
          (let [_           (when-not cli-title
                              (fail! "clogem-press: new: missing title (pass `--title \"...\"` or positional title text)."))
                {:keys [dir-path segs]} (resolve-tree-dir! cfg dir)
                target-lang (if (some? lang) (resolve-lang! cfg lang "new") default-l)
                order-num   (or (parse-order-opt! order) (next-tree-order dir-path))
                {:keys [fm-date]} (resolve-date! date)
                art-slug    (derive-slug cli-title slug "article")
                prefix      (format "%02d" (long order-num))
                target-name (if (= target-lang default-l)
                              (str prefix "." art-slug ".md")
                              (str prefix "." art-slug "." (name target-lang) ".md"))
                target-path (fs/normalize (fs/path dir-path target-name))
                taken       (collect-taken-permalinks cfg ledger)
                permalink   (mint-permalink cfg taken)
                final-cats  (if (some? cli-cats)
                              cli-cats
                              (mapv (comp :title scan/parse-dirname) segs))
                final-tags  (or cli-tags [])
                dir-key     (str "/" (str/join "/" segs))
                fm-map      (cond-> {:title      cli-title
                                     :date       fm-date
                                     :permalink  permalink
                                     :categories final-cats
                                     :tags       final-tags}
                              (not= target-lang default-l) (assoc :lang (name target-lang)))]
            {:mode         :tree
             :target-path  target-path
             :title        cli-title
             :permalink    permalink
             :lang         target-lang
             :implicit-key (str dir-key "|" order-num "|" art-slug)
             :fm-map       fm-map}))
        {:keys [mode target-path permalink fm-map implicit-key]
         final-title :title
         target-lang :lang} plan
        rel-path    (unix-rel cdir target-path)]
    (when (fs/exists? target-path)
      (fail! (str "clogem-press: new: file already exists: " rel-path)
             {:clogem/path (str target-path)}))
    (let [content (render-new-article fm-map final-title)]
      (if dry-run?
        (do
          (println (format "clogem-press new: dry-run: would create %s (%s)" rel-path permalink))
          (print content)
          {:path      (str target-path)
           :rel-path  rel-path
           :permalink permalink
           :title     final-title
           :lang      target-lang
           :dry-run?  true})
        (do
          (u/create-source-dirs! (fs/parent target-path))
          (u/write-source! target-path content)
          (when-not (= :variant mode)
            (let [updated (assoc-in ledger [:permalinks permalink]
                                    {:key   implicit-key
                                     :langs [(name target-lang)]
                                     :paths [rel-path]})]
              (model/write-ledger! cfg updated)))
          (println (format "clogem-press new: created %s (%s)" rel-path permalink))
          {:path      (str target-path)
           :rel-path  rel-path
           :permalink permalink
           :title     final-title
           :lang      target-lang
           :dry-run?  false})))))

;; ---------------------------------------------------------------------------
;; Part 3: `bb edit-fm` (`edit-fm!`)

(defn- glob-pattern?
  [s]
  (boolean (re-find #"[*?\[\]{}]" (str s))))

(defn- glob->regex
  "Convert a POSIX/git-style glob pattern (with `/` separators and `**` matching
  zero or more directory segments) to a `Pattern`."
  [^String pat]
  (let [n  (.length pat)
        sb (StringBuilder. "^")]
    (loop [i 0]
      (when (< i n)
        (let [ch (.charAt pat i)]
          (cond
            ;; `/**/` or leading `**/` matches zero or more directories
            (and (= ch \*)
                 (< (inc i) n)
                 (= (.charAt pat (inc i)) \*))
            (if (and (< (+ i 2) n) (= (.charAt pat (+ i 2)) \/))
              (do (.append sb "(?:.*/)?")
                  (recur (+ i 3)))
              (do (.append sb ".*")
                  (recur (+ i 2))))

            (= ch \*)
            (do (.append sb "[^/]*")
                (recur (inc i)))

            (= ch \?)
            (do (.append sb "[^/]")
                (recur (inc i)))

            (= ch \[)
            (let [close (.indexOf pat "]" (inc i))]
              (if (neg? close)
                (do (.append sb "\\[")
                    (recur (inc i)))
                (let [inner (subs pat (inc i) close)
                      inner (if (str/starts-with? inner "!")
                              (str "^" (subs inner 1))
                              inner)]
                  (.append sb (str "[" inner "]"))
                  (recur (inc close)))))

            (= ch \{)
            (let [close (.indexOf pat "}" (inc i))]
              (if (neg? close)
                (do (.append sb "\\{")
                    (recur (inc i)))
                (let [alts (str/split (subs pat (inc i) close) #"," -1)]
                  (.append sb (str "(?:" (str/join "|" (map #(Pattern/quote %) alts)) ")"))
                  (recur (inc close)))))

            (contains? #{\. \+ \( \) \^ \$ \| \\} ch)
            (do (.append sb \\)
                (.append sb ch)
                (recur (inc i)))

            :else
            (do (.append sb ch)
                (recur (inc i)))))))
    (.append sb "$")
    (re-pattern (.toString sb))))

(defn- split-glob-prefix
  "Split unix-normalized glob `pat` into `[static-prefix tail]`, where
  `static-prefix` holds leading path segments with no glob metacharacters."
  [pat]
  (let [drive? (re-find #"^[A-Za-z]:/" pat)
        abs?   (or drive? (str/starts-with? pat "/"))
        rest-p (cond drive? (subs pat 3)
                     abs?   (subs pat 1)
                     :else  pat)
        segs   (str/split rest-p #"/" -1)
        static (vec (take-while #(not (glob-pattern? %)) segs))
        tail   (vec (drop (count static) segs))
        prefix (cond
                 drive? (str (subs pat 0 3) (str/join "/" static))
                 abs?   (str "/" (str/join "/" static))
                 :else  (str/join "/" static))]
    {:abs?   (boolean abs?)
     :prefix prefix
     :tail   (str/join "/" tail)}))

(defn- walk-md-files
  "Return all regular, non-junk `.md` files under directory `root`."
  [root]
  (let [out (transient [])]
    (when (fs/directory? root)
      (fs/walk-file-tree
       root
       {:pre-visit-dir (fn [d _]
                         (let [nm (str (fs/file-name d))]
                           (if (and (not (path= root d))
                                    (#{".git" "node_modules"} nm))
                             :skip-subtree
                             :continue)))
        :visit-file    (fn [f attrs]
                         (when (and (.isRegularFile attrs)
                                    (not (u/junk-file? f))
                                    (str/ends-with? (u/lower (str (fs/file-name f))) ".md"))
                           (conj! out (fs/normalize (fs/absolutize f))))
                         :continue)}))
    (persistent! out)))

(defn- expand-glob-arg
  [roots raw-arg]
  (let [pat             (str/replace (str raw-arg) "\\" "/")
        {:keys [abs? prefix tail]} (split-glob-prefix pat)
        re              (glob->regex tail)
        match-under     (fn [walk-root]
                          (when (fs/directory? walk-root)
                            (let [wr (fs/normalize (fs/absolutize walk-root))]
                              (filterv (fn [f]
                                         (boolean (re-matches re (unix-rel wr f))))
                                       (walk-md-files wr)))))]
    (if abs?
      (or (match-under (fs/path prefix)) [])
      (or (some (fn [base]
                  (let [walk-root (if (str/blank? prefix) base (fs/path base prefix))
                        hits      (match-under walk-root)]
                    (when (seq hits) hits)))
                roots)
          []))))

(defn- resolve-explicit-arg!
  [roots raw-arg]
  (let [p          (fs/path (str raw-arg))
        candidates (if (fs/absolute? p)
                     [(fs/normalize p)]
                     (mapv #(fs/normalize (fs/path % p)) roots))
        found      (first (filter fs/exists? candidates))]
    (when-not found
      (fail! (str "clogem-press: edit-fm: file not found: " raw-arg)))
    (when (fs/directory? found)
      (fail! (str "clogem-press: edit-fm: " raw-arg " is a directory (pass a glob such as \""
                  (str/replace (str raw-arg) #"[/\\]+$" "") "/**/*.md\").")))
    (when-not (fs/regular-file? found)
      (fail! (str "clogem-press: edit-fm: not a regular file: " raw-arg)))
    (when-not (str/ends-with? (u/lower (str (fs/file-name found))) ".md")
      (fail! (str "clogem-press: edit-fm: not a markdown (.md) file: " raw-arg)))
    [found]))

(defn- resolve-target-files!
  [cfg args]
  (let [arg-list (into [] (comp (remove nil?) (map str) (remove str/blank?))
                       (normalize-seq-opt args))]
    (when (empty? arg-list)
      (fail! "clogem-press: edit-fm: no target files or glob patterns specified."))
    (let [cdir  (fs/normalize (fs/absolutize (config/content-dir cfg)))
          sdir  (fs/normalize (fs/absolutize (config/site-dir cfg)))
          cwd   (fs/normalize (fs/absolutize (fs/cwd)))
          roots [cdir sdir cwd]
          found (reduce (fn [acc arg]
                          (let [matches (if (glob-pattern? arg)
                                          (expand-glob-arg roots arg)
                                          (resolve-explicit-arg! roots arg))]
                            (into acc matches)))
                        [] arg-list)
          ;; Deduplicate preserving deterministic sorted order
          unique (->> found
                      (reduce (fn [m p]
                                (let [k (norm-cmp p)]
                                  (if (contains? m k) m (assoc m k p))))
                              {})
                      vals
                      (sort-by norm-cmp)
                      vec)]
      (when (empty? unique)
        (fail! (str "clogem-press: edit-fm: no markdown (.md) files matched: "
                    (str/join ", " arg-list) ".")))
      unique)))

(defn- coerce-scalar
  [^String raw]
  (let [trimmed (str/trim raw)]
    (cond
      (= "true" trimmed)  true
      (= "false" trimmed) false
      (re-matches #"[+-]?\d+" trimmed)
      (or (parse-long trimmed) raw)
      :else raw)))

(defn- parse-set-entry!
  [entry]
  (when (boolean? entry)
    (fail! "clogem-press: edit-fm: `--set` requires `key=value`."))
  (let [s   (str entry)
        idx (str/index-of s "=")]
    (when (nil? idx)
      (fail! (str "clogem-press: edit-fm: invalid `--set` entry " (pr-str s)
                  " (expected `key=value`).")))
    (let [k     (str/trim (subs s 0 idx))
          v-raw (subs s (inc idx))]
      (when (or (str/blank? k) (re-find #"[\r\n:]" k))
        (fail! (str "clogem-press: edit-fm: invalid key in `--set` entry " (pr-str s) ".")))
      [(keyword k) (coerce-scalar v-raw)])))

(defn- parse-unset-keys!
  [unset]
  (mapv (fn [item]
          (when (boolean? item)
            (fail! "clogem-press: edit-fm: `--unset` requires a key name."))
          (let [k (str/trim (if (keyword? item) (name item) (str item)))]
            (when (str/blank? k)
              (fail! "clogem-press: edit-fm: `--unset` key must not be blank."))
            (keyword k)))
        (normalize-seq-opt unset)))

(defn- parse-string-list-op!
  [flag-name v]
  (mapv (fn [item]
          (when (boolean? item)
            (fail! (str "clogem-press: edit-fm: `" flag-name "` requires a value.")))
          (let [s (str/trim (str item))]
            (when (str/blank? s)
              (fail! (str "clogem-press: edit-fm: `" flag-name "` value must not be blank.")))
            s))
        (normalize-seq-opt v)))

(defn- display-path
  [cfg p]
  (let [cdir (fs/normalize (fs/absolutize (config/content-dir cfg)))]
    (if (strictly-within? cdir p)
      (unix-rel cdir p)
      (config/site-rel cfg p))))

(defn- apply-ops-to-text
  "Apply edit-fm operations in deterministic order:
  1. `set-keys`
  2. `remove-keys`
  3. `update-list-key :tags`
  4. `update-list-key :categories`

  Returns `{:text new-text :changed? bool :touched [key-names]}`."
  [text {:keys [set-pairs unset-keys add-tags remove-tags add-cats remove-cats]}]
  (let [touched (transient [])
        t1      (reduce (fn [cur [k v]]
                          (let [nxt (set-keys cur [[k v]])]
                            (when (not= nxt cur) (conj! touched (name k)))
                            nxt))
                        text set-pairs)
        t2      (reduce (fn [cur k]
                          (let [nxt (remove-keys cur [k])]
                            (when (not= nxt cur) (conj! touched (name k)))
                            nxt))
                        t1 unset-keys)
        t3      (if (or (seq add-tags) (seq remove-tags))
                  (let [nxt (update-list-key t2 :tags add-tags remove-tags)]
                    (when (not= nxt t2) (conj! touched "tags"))
                    nxt)
                  t2)
        t4      (if (or (seq add-cats) (seq remove-cats))
                  (let [nxt (update-list-key t3 :categories add-cats remove-cats)]
                    (when (not= nxt t3) (conj! touched "categories"))
                    nxt)
                  t3)]
    {:text     t4
     :changed? (not= t4 text)
     :touched  (vec (distinct (persistent! touched)))}))

(defn edit-fm!
  "Surgically edit front matter across one or more Markdown files or globs.

  Operations are applied in deterministic order: `--set`, `--unset`,
  `--add-tag`/`--remove-tag`, `--add-category`/`--remove-category`.
  Untouched files are never written. Under `--dry-run`, reports planned changes
  and writes nothing."
  [{:keys [site-dir config-file set unset add-tag remove-tag add-category remove-category dry-run args]}]
  (let [set-pairs   (mapv parse-set-entry! (normalize-seq-opt set))
        unset-keys  (parse-unset-keys! unset)
        add-tags    (parse-string-list-op! "--add-tag" add-tag)
        remove-tags (parse-string-list-op! "--remove-tag" remove-tag)
        add-cats    (parse-string-list-op! "--add-category" add-category)
        remove-cats (parse-string-list-op! "--remove-category" remove-category)
        _           (when (every? empty? [set-pairs unset-keys add-tags remove-tags add-cats remove-cats])
                      (fail! (str "clogem-press: edit-fm: specify at least one operation "
                                  "(`--set`, `--unset`, `--add-tag`, `--remove-tag`, `--add-category`, or `--remove-category`).")))
        cfg         (load-cfg! site-dir config-file)
        files       (resolve-target-files! cfg args)
        ops         {:set-pairs   set-pairs
                     :unset-keys  unset-keys
                     :add-tags    add-tags
                     :remove-tags remove-tags
                     :add-cats    add-cats
                     :remove-cats remove-cats}
        ;; Compute all edits in memory first so a malformed front-matter block
        ;; aborts before any file is written.
        planned     (mapv (fn [p]
                            (let [raw (slurp (fs/file p))
                                  rel (display-path cfg p)]
                              (try
                                (assoc (apply-ops-to-text raw ops)
                                       :path p
                                       :rel  rel)
                                (catch clojure.lang.ExceptionInfo e
                                  (fail! (str "clogem-press: edit-fm: " rel ": " (ex-message e))
                                         {:clogem/path (str p)})))))
                          files)
        changed     (filterv :changed? planned)
        matched-n   (count files)
        updated-n   (count changed)
        dry-run?    (boolean dry-run)]
    (if dry-run?
      (do
        (doseq [{:keys [rel touched]} changed]
          (println (str rel " → " (str/join ", " touched))))
        (println (format "clogem-press edit-fm: dry-run: would update %d of %d file(s)"
                         updated-n matched-n))
        {:matched  matched-n
         :updated  updated-n
         :files    (mapv :rel changed)
         :dry-run? true})
      (do
        (doseq [{:keys [path text]} changed]
          (u/write-source! path text))
        (println (format "clogem-press edit-fm: updated %d of %d file(s)"
                         updated-n matched-n))
        {:matched  matched-n
         :updated  updated-n
         :files    (mapv :rel changed)
         :dry-run? false}))))

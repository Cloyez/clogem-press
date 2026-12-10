;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns package-starter
  "Packages the `starter/` repository template into release archives
  (`clogem-starter.zip`, `clogem-starter-<tag>.zip`,
  `clogem-starter-<tag>.tar.gz`, and `SHA256SUMS.txt`) with exact engine
  release tag and 40-character commit SHA pins stamped into
  `scripts/bootstrap.clj` and `.github/workflows/publish.yml`."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io OutputStream]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util.zip GZIPOutputStream ZipEntry ZipOutputStream]))

(def excluded-names
  "Directory and file names stripped when staging `starter/` for release."
  #{"dist" ".clogem" ".git" ".DS_Store" "Thumbs.db"})

(def ^:private tag-pattern #"^v[0-9]+\.[0-9]+\.[0-9]+$")
(def ^:private sha-pattern #"^[0-9a-f]{40}$")

(defn- fail!
  [msg & [data]]
  (throw (ex-info (str "package-starter: " msg)
                  (merge {:babashka/exit 1} data))))

(defn validate-pin-args!
  "Validate `:tag` (`vMAJOR.MINOR.PATCH`) and `:sha` (40-char lowercase hex)."
  [{:keys [tag sha]}]
  (let [tag (str/trim (str tag))
        sha (str/trim (str sha))]
    (when-not (re-matches tag-pattern tag)
      (fail! (str "invalid --tag " (pr-str tag)
                  " (expected vMAJOR.MINOR.PATCH, e.g. \"v0.4.0\").")
             {:tag tag}))
    (when-not (re-matches sha-pattern sha)
      (fail! (str "invalid --sha " (pr-str sha)
                  " (expected 40-character lowercase hex commit SHA).")
             {:sha sha}))
    {:tag tag :sha sha}))

(defn sha256-hex
  "Compute the lowercase 64-char SHA-256 hex digest of file `f`."
  [f]
  (let [md  (MessageDigest/getInstance "SHA-256")
        buf (byte-array 65536)]
    (with-open [in (io/input-stream (fs/file f))]
      (loop []
        (let [n (.read in buf)]
          (when (pos? n)
            (.update md buf 0 n)
            (recur)))))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- copy-starter-tree!
  "Copy `src-root` into `dst-root`, skipping any entry in `excluded-names`
  and refusing symbolic links."
  [src-root dst-root]
  (let [walk! (fn walk! [dir]
                (doseq [entry (sort-by #(str (fs/file-name %)) (fs/list-dir dir))
                        :let [nm (str (fs/file-name entry))]
                        :when (not (contains? excluded-names nm))]
                  (let [rel  (fs/relativize src-root entry)
                        dest (fs/path dst-root rel)]
                    (cond
                      (fs/sym-link? entry)
                      (fail! (str "refusing to package symbolic link in starter template: " rel)
                             {:path (str entry)})

                      (fs/directory? entry {:nofollow-links true})
                      (do (fs/create-dirs dest)
                          (walk! entry))

                      (fs/regular-file? entry {:nofollow-links true})
                      (do (fs/create-dirs (fs/parent dest))
                          (fs/copy entry dest {:replace-existing true}))))))]
    (fs/create-dirs dst-root)
    (walk! src-root)))

(def ^:private bootstrap-tag-re
  #"(?m)^(\s*\(def\s+(?:\^\S+\s+)?engine-tag\s+)\"main\"(\s*\))")

(def ^:private bootstrap-sha-re
  #"(?m)^(\s*\(def\s+(?:\^\S+\s+)?engine-sha\s+)\"main\"(\s*\))")

(defn stamp-bootstrap-text
  "Replace `(def engine-tag \"main\")` and `(def engine-sha \"main\")` (with
  flexible whitespace) in `bootstrap.clj` text, asserting both matched."
  [src {:keys [tag sha]}]
  (let [lf (str/replace (str src) "\r\n" "\n")]
    (when-not (re-find bootstrap-tag-re lf)
      (fail! "scripts/bootstrap.clj is missing `(def engine-tag \"main\")`."))
    (when-not (re-find bootstrap-sha-re lf)
      (fail! "scripts/bootstrap.clj is missing `(def engine-sha \"main\")`."))
    (-> lf
        (str/replace-first bootstrap-tag-re (str "$1\"" tag "\"$2"))
        (str/replace-first bootstrap-sha-re (str "$1\"" sha "\"$2")))))

(def ^:private publish-repo-then-ref-re
  #"(?m)(repository:\s*['\"]?Cloyez/clogem-press['\"]?\s*\n(?:\s+(?:#[^\n]*|[A-Za-z0-9_][A-Za-z0-9_-]*:[^\n]*)\n)*?\s+ref:\s*)['\"]?main['\"]?([ \t]*(?:#[^\n]*)?$)")

(def ^:private publish-ref-then-repo-re
  #"(?m)(with:\s*\n(?:\s+(?:#[^\n]*|[A-Za-z0-9_][A-Za-z0-9_-]*:[^\n]*)\n)*?\s+ref:\s*)['\"]?main['\"]?([ \t]*(?:#[^\n]*)?\n(?:\s+(?:#[^\n]*|[A-Za-z0-9_][A-Za-z0-9_-]*:[^\n]*)\n)*?\s+repository:\s*['\"]?Cloyez/clogem-press['\"]?\b)")

(defn stamp-publish-workflow-text
  "Replace `ref: main` in the `Cloyez/clogem-press` checkout block of
  `.github/workflows/publish.yml` with `ref: <sha>`, asserting it matched."
  [src {:keys [sha]}]
  (let [lf (str/replace (str src) "\r\n" "\n")]
    (cond
      (re-find publish-repo-then-ref-re lf)
      (str/replace-first lf publish-repo-then-ref-re (str "$1" sha "$2"))

      (re-find publish-ref-then-repo-re lf)
      (str/replace-first lf publish-ref-then-repo-re (str "$1" sha "$2"))

      :else
      (fail! ".github/workflows/publish.yml is missing `ref: main` in the Cloyez/clogem-press checkout block."))))

(defn- stamp-release-pins!
  [staged-starter pins]
  (let [bootstrap-f (fs/path staged-starter "scripts" "bootstrap.clj")
        publish-f   (fs/path staged-starter ".github" "workflows" "publish.yml")]
    (when-not (fs/regular-file? bootstrap-f {:nofollow-links true})
      (fail! (str "missing required starter file: " bootstrap-f)))
    (when-not (fs/regular-file? publish-f {:nofollow-links true})
      (fail! (str "missing required starter file: " publish-f)))
    (spit (fs/file bootstrap-f) (stamp-bootstrap-text (slurp (fs/file bootstrap-f)) pins))
    (spit (fs/file publish-f)   (stamp-publish-workflow-text (slurp (fs/file publish-f)) pins))))

(defn- collect-tree-entries
  "Return sorted `[{:entry-path \"clogem-starter/...\" :path <Path> :dir? bool}]`
  under `stage-dir` for `root-name`."
  [stage-dir root-name]
  (let [root (fs/path stage-dir root-name)
        acc  (atom [{:entry-path (str root-name "/") :path root :dir? true}])
        walk! (fn walk! [dir]
                (doseq [entry (sort-by #(str (fs/file-name %)) (fs/list-dir dir))]
                  (let [rel  (-> (str (fs/relativize stage-dir entry))
                                 (str/replace "\\" "/"))
                        dir? (fs/directory? entry {:nofollow-links true})]
                    (if dir?
                      (do (swap! acc conj {:entry-path (str rel "/") :path entry :dir? true})
                          (walk! entry))
                      (swap! acc conj {:entry-path rel :path entry :dir? false})))))]
    (walk! root)
    @acc))

(defn write-zip!
  "Write a deterministic `.zip` archive from `<stage-dir>/<root-name>` to
  `zip-path` with forward-slash entry paths rooted at `<root-name>/...`."
  [stage-dir root-name zip-path]
  (let [entries (collect-tree-entries stage-dir root-name)]
    (fs/create-dirs (fs/parent zip-path))
    (with-open [fos (io/output-stream (fs/file zip-path))
                zos (ZipOutputStream. fos StandardCharsets/UTF_8)]
      (doseq [{:keys [entry-path path dir?]} entries]
        (let [ze (ZipEntry. ^String entry-path)]
          (.setTime ze (.toMillis (fs/last-modified-time path)))
          (.putNextEntry zos ze)
          (when-not dir?
            (with-open [in (io/input-stream (fs/file path))]
              (io/copy in zos)))
          (.closeEntry zos))))))

(defn- put-ascii-bytes!
  [^bytes buf ^long off ^long len ^String s]
  (let [bs (.getBytes s StandardCharsets/UTF_8)
        n  (min (alength bs) len)]
    (System/arraycopy bs 0 buf off n)))

(defn- put-octal!
  [^bytes buf ^long off ^long width ^long val]
  (let [digits (dec width)
        s      (format (str "%0" digits "o") val)]
    (when (> (count s) digits)
      (fail! (str "value overflows tar octal header field: " val)))
    (put-ascii-bytes! buf off digits s)
    (aset-byte buf (+ off digits) (byte 0))))

(defn- split-ustar-path
  "Split `entry-path` into `[prefix name]` fitting USTAR's 155 + 100 byte fields."
  [^String entry-path]
  (let [bs (.getBytes entry-path StandardCharsets/UTF_8)]
    (if (<= (alength bs) 100)
      ["" entry-path]
      (let [idx (loop [i (dec (count entry-path))]
                  (cond
                    (neg? i) nil
                    (and (= \/ (.charAt entry-path i))
                         (<= (alength (.getBytes (subs entry-path 0 i) StandardCharsets/UTF_8)) 155)
                         (<= (alength (.getBytes (subs entry-path (inc i)) StandardCharsets/UTF_8)) 100))
                    i
                    :else (recur (dec i))))]
        (when-not idx
          (fail! (str "entry path exceeds USTAR 255-byte limit: " entry-path)))
        [(subs entry-path 0 idx) (subs entry-path (inc idx))]))))

(defn- tar-header-block
  ^bytes [{:keys [^String entry-path ^long size ^long mtime-sec dir? mode]}]
  (let [buf            (byte-array 512)
        [prefix ename] (split-ustar-path entry-path)]
    (put-ascii-bytes! buf 0 100 ename)
    (put-octal! buf 100 8 (long (or mode (if dir? 0755 0644))))
    (put-octal! buf 108 8 0)
    (put-octal! buf 116 8 0)
    (put-octal! buf 124 12 (if dir? 0 size))
    (put-octal! buf 136 12 (max 0 mtime-sec))
    ;; Checksum field (8 spaces while computing unsigned byte sum)
    (dotimes [i 8] (aset-byte buf (+ 148 i) (byte 32)))
    (aset-byte buf 156 (byte (int (if dir? \5 \0))))
    (put-ascii-bytes! buf 257 6 "ustar\u0000")
    (put-ascii-bytes! buf 263 2 "00")
    (put-ascii-bytes! buf 265 32 "root")
    (put-ascii-bytes! buf 297 32 "root")
    (when (seq prefix)
      (put-ascii-bytes! buf 345 155 prefix))
    (let [sum (loop [i 0 acc 0]
                (if (< i 512)
                  (recur (inc i) (+ acc (bit-and (aget buf i) 0xff)))
                  acc))
          chk (format "%06o" sum)]
      (put-ascii-bytes! buf 148 6 chk)
      (aset-byte buf 154 (byte 0))
      (aset-byte buf 155 (byte 32)))
    buf))

(defn write-tar-gz-java!
  "Pure-Java USTAR `.tar.gz` writer fallback when `tar` is unavailable."
  [stage-dir root-name tar-gz-path]
  (let [entries (collect-tree-entries stage-dir root-name)
        zeros   (byte-array 512)]
    (fs/create-dirs (fs/parent tar-gz-path))
    (with-open [fos (io/output-stream (fs/file tar-gz-path))
                ^OutputStream gzos (GZIPOutputStream. fos)]
      (doseq [{:keys [entry-path path dir?]} entries
              :let [sz    (if dir? 0 (fs/size path))
                    mtime (quot (.toMillis (fs/last-modified-time path)) 1000)
                    exec? (and (not dir?)
                               (or (str/ends-with? entry-path ".sh")
                                   (str/starts-with? entry-path (str root-name "/scripts/"))))
                    hdr   (tar-header-block {:entry-path entry-path
                                             :size       sz
                                             :mtime-sec  mtime
                                             :dir?       dir?
                                             :mode       (cond dir? 0755 exec? 0755 :else 0644)})]]
        (.write gzos hdr 0 512)
        (when-not dir?
          (with-open [in (io/input-stream (fs/file path))]
            (io/copy in gzos))
          (let [rem-bytes (mod sz 512)]
            (when (pos? rem-bytes)
              (.write gzos zeros 0 (int (- 512 rem-bytes)))))))
      ;; End-of-archive marker: two 512-byte zero blocks
      (.write gzos zeros 0 512)
      (.write gzos zeros 0 512))))

(defn write-tar-gz!
  "Write `<root-name>` under `stage-dir` as `tar-gz-path` via `tar -czf -`
  (streaming stdout so Windows drive letters are never parsed as `host:path`),
  falling back to pure-Java USTAR+GZIP if `tar` is not on PATH."
  [stage-dir root-name tar-gz-path]
  (fs/create-dirs (fs/parent tar-gz-path))
  (if-let [tar-bin (some-> (fs/which "tar") str)]
    (let [res (p/shell {:dir      (str stage-dir)
                        :out      (fs/file tar-gz-path)
                        :err      :string
                        :continue true}
                       tar-bin "-czf" "-" root-name)]
      (when-not (zero? (:exit res))
        (fs/delete-if-exists tar-gz-path)
        (fail! (str "`tar` failed creating " tar-gz-path ": " (str/trim (str (:err res)))))))
    (write-tar-gz-java! stage-dir root-name tar-gz-path)))

(defn package-starter!
  "Stage `--starter-dir`, stamp release `--tag` and `--sha` pins, and emit
  `clogem-starter.zip`, `clogem-starter-<tag>.zip`, `clogem-starter-<tag>.tar.gz`,
  and `SHA256SUMS.txt` into `--out-dir`."
  [{:keys [starter-dir out-dir tag sha]}]
  (let [{:keys [tag sha]} (validate-pin-args! {:tag tag :sha sha})
        starter-path      (fs/path (or starter-dir "starter"))
        out-path          (fs/path (or out-dir "dist-starter"))]
    (when-not (fs/directory? starter-path)
      (fail! (str "starter directory does not exist: " starter-path)
             {:starter-dir (str starter-path)}))
    (let [stage-dir      (fs/create-temp-dir {:prefix "clogem-starter-stage-"})
          root-name      "clogem-starter"
          staged-starter (fs/path stage-dir root-name)]
      (try
        (copy-starter-tree! starter-path staged-starter)
        (stamp-release-pins! staged-starter {:tag tag :sha sha})
        (fs/create-dirs out-path)
        (let [zip-name     "clogem-starter.zip"
              ver-zip-name (str "clogem-starter-" tag ".zip")
              tar-gz-name  (str "clogem-starter-" tag ".tar.gz")
              zip-file     (fs/path out-path zip-name)
              ver-zip-file (fs/path out-path ver-zip-name)
              tar-gz-file  (fs/path out-path tar-gz-name)
              sums-file    (fs/path out-path "SHA256SUMS.txt")]
          (write-zip! stage-dir root-name zip-file)
          (fs/copy zip-file ver-zip-file {:replace-existing true})
          (write-tar-gz! stage-dir root-name tar-gz-file)
          (let [archives (mapv (fn [[nm pth]]
                                 {:name   nm
                                  :path   (str pth)
                                  :sha256 (sha256-hex pth)})
                               [[zip-name     zip-file]
                                [ver-zip-name ver-zip-file]
                                [tar-gz-name  tar-gz-file]])
                sums-txt (str (str/join "\n"
                                        (map (fn [{:keys [sha256 name]}]
                                               (str sha256 "  " name))
                                             archives))
                              "\n")]
            (spit (fs/file sums-file) sums-txt)
            {:tag         tag
             :sha         sha
             :out-dir     (str out-path)
             :zip         (str zip-file)
             :version-zip (str ver-zip-file)
             :tar-gz      (str tar-gz-file)
             :checksums   (str sums-file)
             :archives    archives}))
        (finally
          (when (fs/exists? stage-dir {:nofollow-links true})
            (fs/delete-tree stage-dir)))))))

(def cli-spec
  {:starter-dir {:desc    "Path to the starter template directory."
                 :default "starter"
                 :ref     "<dir>"}
   :out-dir     {:desc    "Output directory for release archives and SHA256SUMS.txt."
                 :default "dist-starter"
                 :ref     "<dir>"}
   :tag         {:desc    "Release tag to stamp (vMAJOR.MINOR.PATCH, e.g. v0.4.0)."
                 :ref     "<tag>"}
   :sha         {:desc    "40-character lowercase hex commit SHA to stamp."
                 :ref     "<sha>"}
   :help        {:desc    "Show usage help."
                 :alias   :h
                 :coerce  :boolean}})

(defn- usage []
  (str "Usage: bb scripts/package_starter.clj --tag <vX.Y.Z> --sha <40-hex-sha> [options]\n\n"
       (cli/format-opts {:spec cli-spec
                         :order [:starter-dir :out-dir :tag :sha :help]})))

(defn -main
  [& args]
  (let [opts (cli/parse-opts args {:spec     cli-spec
                                   :restrict true
                                   :error-fn (fn [{:keys [msg]}]
                                               (fail! (str msg "\n\n" (usage))))})]
    (if (:help opts)
      (println (usage))
      (do
        (when (str/blank? (str (:tag opts)))
          (fail! (str "missing required option --tag.\n\n" (usage))))
        (when (str/blank? (str (:sha opts)))
          (fail! (str "missing required option --sha.\n\n" (usage))))
        (let [{:keys [out-dir archives checksums]} (package-starter! opts)]
          (println (str "Packaged clogem-starter into " out-dir ":"))
          (doseq [{:keys [name sha256]} archives]
            (println (str "  " sha256 "  " name)))
          (println (str "  wrote " checksums)))))))

(when (= *file* (System/getProperty "babashka.file"))
  (try
    (apply -main *command-line-args*)
    (catch clojure.lang.ExceptionInfo e
      (if-let [code (:babashka/exit (ex-data e))]
        (do (binding [*out* *err*]
              (println (ex-message e)))
            (System/exit (int code)))
        (throw e)))))

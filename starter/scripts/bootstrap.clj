;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns bootstrap
  "Self-bootstrapping engine installer, task proxy, and `bb init` setup wizard
  for clogem-press starter repositories."
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [babashka.http-client :as http]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.pprint :as pprint]
            [clojure.string :as str]
            [clojure.walk :as walk]))

;; Stamped during GitHub Releases by `scripts/package_starter.clj`.
(def engine-repo "Cloyez/clogem-press")
(def engine-tag  "main")
(def engine-sha  "main")

(def ^:dynamic *site-root*
  "Optional site root override for programmatic invocations and tests."
  nil)

(defn site-root
  "Return the normalized absolute path of the starter site root directory."
  []
  (if *site-root*
    (fs/normalize (fs/absolutize (fs/path *site-root*)))
    (let [cwd (fs/normalize (fs/absolutize (fs/path (System/getProperty "user.dir"))))]
      (if-let [cfg (not-empty (System/getProperty "babashka.config"))]
        (let [cfg-dir (some-> cfg fs/path fs/absolutize fs/normalize fs/parent)]
          (if (and cfg-dir (fs/regular-file? (fs/path cfg-dir "scripts" "bootstrap.clj")))
            cfg-dir
            cwd))
        cwd))))

(defn default-engine-cache-dir
  "Return the default user cache path for the pinned clogem-press engine."
  []
  (let [cache-base (or (some-> (System/getenv "XDG_CACHE_HOME") str/trim not-empty)
                       (str (fs/path (System/getProperty "user.home") ".cache")))
        ver-seg    (if (and (not= engine-sha "main") (>= (count engine-sha) 8))
                     (str engine-tag "-" (subs engine-sha 0 8))
                     engine-tag)]
    (str (fs/normalize (fs/path cache-base "clogem-press" "engine" ver-seg)))))

(defn- resolve-dir
  [root raw-dir]
  (let [p (fs/path (str/trim (str raw-dir)))]
    (fs/normalize (if (fs/relative? p)
                    (fs/path root p)
                    (fs/absolutize p)))))

(defn- saved-engine-dir-file
  [root]
  (fs/path root ".clogem" "engine-dir"))

(defn- read-saved-engine-dir
  [root]
  (let [f (saved-engine-dir-file root)]
    (when (fs/regular-file? f)
      (some-> (slurp (fs/file f)) str/trim not-empty))))

(defn- persist-engine-dir!
  [root target]
  (let [f (saved-engine-dir-file root)]
    (fs/create-dirs (fs/parent f))
    (spit (fs/file f) (str target "\n"))))

(defn engine-ready?
  "True when `dir` already contains a valid clogem-press engine tree."
  [dir]
  (boolean
   (and dir
        (fs/regular-file? (fs/path dir "bb.edn"))
        (fs/regular-file? (fs/path dir "src" "clogem" "cli.clj")))))

(defn- safe-zip-segments!
  [raw-name]
  (let [norm  (str/replace (str raw-name) "\\" "/")
        clean (str/replace norm #"^/+|/+$" "")]
    (when (or (str/starts-with? norm "/")
              (re-find #"^[A-Za-z]:" norm))
      (throw (ex-info (str "clogem-starter: refusing absolute path in engine zip: " (pr-str raw-name))
                      {:babashka/exit 1 :entry raw-name})))
    (when-not (str/blank? clean)
      (let [segs (str/split clean #"/" -1)]
        (when (some (fn [seg]
                      (or (str/blank? seg)
                          (= "." seg)
                          (= ".." seg)
                          (str/includes? seg ":")))
                    segs)
          (throw (ex-info (str "clogem-starter: unsafe zip entry path: " (pr-str raw-name))
                          {:babashka/exit 1 :entry raw-name})))
        segs))))

(defn- unpack-zip!
  [zip-file staging-dir]
  (let [staging-root (fs/normalize (fs/absolutize staging-dir))
        prefix       (str staging-root java.io.File/separator)]
    (with-open [zin (java.util.zip.ZipInputStream. (io/input-stream (fs/file zip-file)))]
      (loop []
        (when-let [entry (.getNextEntry zin)]
          (let [raw-name (.getName entry)
                dir?     (.isDirectory entry)]
            (when-let [segs (safe-zip-segments! raw-name)]
              (let [dest (fs/normalize (fs/absolutize (apply fs/path staging-root segs)))]
                (when-not (str/starts-with? (str dest) prefix)
                  (throw (ex-info (str "clogem-starter: zip entry escapes target directory: " (pr-str raw-name))
                                  {:babashka/exit 1 :entry raw-name})))
                (if dir?
                  (fs/create-dirs dest)
                  (do (fs/create-dirs (fs/parent dest))
                      (with-open [out (io/output-stream (fs/file dest))]
                        (io/copy zin out)))))))
          (.closeEntry zin)
          (recur))))))

(defn- locate-unpacked-engine
  [staging-dir]
  (if (fs/regular-file? (fs/path staging-dir "bb.edn"))
    staging-dir
    (let [entries (->> (fs/list-dir staging-dir)
                       (remove (fn [p]
                                 (let [nm (str (fs/file-name p))]
                                   (or (str/starts-with? nm ".")
                                       (= "__MACOSX" nm)))))
                       vec)]
      (if (and (= 1 (count entries))
               (fs/directory? (first entries))
               (fs/regular-file? (fs/path (first entries) "bb.edn")))
        (first entries)
        (throw (ex-info "clogem-starter: unpacked engine archive does not contain bb.edn"
                        {:babashka/exit 1 :staging (str staging-dir)}))))))

(defn- download-engine-zip!
  [dest-zip]
  (let [url  (str "https://github.com/" engine-repo "/archive/" engine-sha ".zip")
        resp (http/get url {:as :stream :follow-redirects true :throw false})]
    (if (= 200 (:status resp))
      (with-open [in  (:body resp)
                  out (io/output-stream (fs/file dest-zip))]
        (io/copy in out))
      (do (some-> ^java.io.Closeable (:body resp) .close)
          (throw (ex-info (str "clogem-starter: failed to download " url " (HTTP " (:status resp) ")")
                          {:babashka/exit 1 :url url :status (:status resp)}))))))

(defn- install-engine!
  [root target]
  (let [parent      (or (fs/parent target) root)
        _           (fs/create-dirs parent)
        stamp       (System/nanoTime)
        staging     (fs/path parent (str ".clogem-engine-staging-" stamp))
        tmp-zip     (fs/path parent (str ".clogem-engine-download-" stamp ".zip"))
        env-archive (some-> (System/getenv "CLOGEM_ENGINE_ARCHIVE") str/trim not-empty)]
    (fs/create-dirs staging)
    (try
      (let [zip-source (if env-archive
                         (let [arc (resolve-dir root env-archive)]
                           (when-not (fs/regular-file? arc)
                             (throw (ex-info (str "clogem-starter: CLOGEM_ENGINE_ARCHIVE does not exist: " arc)
                                             {:babashka/exit 1 :archive (str arc)})))
                           arc)
                         (do (download-engine-zip! tmp-zip)
                             tmp-zip))]
        (unpack-zip! zip-source staging)
        (let [unpacked (locate-unpacked-engine staging)]
          (when (fs/exists? target)
            (fs/delete-tree target))
          (if (fs/exists? target)
            (fs/copy-tree unpacked target {:replace-existing true})
            (try
              (fs/move unpacked target {:atomic-move true})
              (catch Exception _
                (fs/move unpacked target {:replace-existing true}))))
          (println (str "clogem-starter: installed clogem-press (" engine-tag ") -> " target))))
      (finally
        (fs/delete-if-exists tmp-zip)
        (when (fs/exists? staging)
          (fs/delete-tree staging))))))

(defn ensure-engine!
  "Resolve the target clogem-press engine directory, downloading and unpacking
  it on demand when absent. Persists explicit `engine-dir` into `.clogem/engine-dir`."
  [engine-dir]
  (let [root         (site-root)
        explicit-raw (some-> engine-dir str str/trim not-empty)
        env-raw      (some-> (System/getenv "CLOGEM_ENGINE_DIR") str/trim not-empty)
        saved-raw    (read-saved-engine-dir root)
        target       (cond
                       explicit-raw (resolve-dir root explicit-raw)
                       env-raw      (resolve-dir root env-raw)
                       saved-raw    (resolve-dir root saved-raw)
                       :else        (fs/path (default-engine-cache-dir)))]
    (when-not (engine-ready? target)
      (install-engine! root target))
    (when explicit-raw
      (persist-engine-dir! root target))
    (str target)))

;; ---------------------------------------------------------------------------
;; Surgical comment-preserving EDN updater for `site.edn`

(defn- skip-ws-and-comments
  [^String s ^long n ^long idx]
  (loop [i idx]
    (if (>= i n)
      i
      (let [c (.charAt s i)]
        (cond
          (or (Character/isWhitespace c) (= c \,))
          (recur (inc i))

          (= c \;)
          (let [nl (.indexOf s (int \newline) i)]
            (if (neg? nl) n (recur (inc nl))))

          :else i)))))

(defn- scan-string-end
  [^String s ^long n ^long quote-idx]
  (loop [i (inc quote-idx)]
    (when (>= i n)
      (throw (ex-info "unterminated string in EDN" {:index quote-idx})))
    (let [c (.charAt s i)]
      (cond
        (= c \\) (recur (+ i 2))
        (= c \") (inc i)
        :else    (recur (inc i))))))

(defn- token-delim?
  [^Character c]
  (or (Character/isWhitespace c)
      (contains? #{\, \{ \} \[ \] \( \) \" \; \\} c)))

(declare scan-edn-node)

(defn- scan-collection
  [^String s ^long n ^long open-idx kind ^Character close-ch]
  (loop [i        (inc open-idx)
         children []]
    (let [j (skip-ws-and-comments s n i)]
      (when (>= j n)
        (throw (ex-info (str "unterminated " kind " in EDN") {:index open-idx})))
      (if (= (.charAt s j) close-ch)
        {:kind kind :start open-idx :end (inc j) :children children}
        (let [child (scan-edn-node s n j)]
          (recur (long (:end child)) (conj children child)))))))

(defn- scan-edn-node
  [^String s ^long n ^long idx]
  (let [i (skip-ws-and-comments s n idx)]
    (when (< i n)
      (let [c (.charAt s i)]
        (cond
          (= c \")
          (let [end (scan-string-end s n i)]
            {:kind :scalar :start i :end end :text (subs s i end)})

          (= c \{) (scan-collection s n i :map \})
          (= c \[) (scan-collection s n i :vec \])
          (= c \() (scan-collection s n i :list \))

          (= c \\)
          (let [end (loop [j (+ i 2)]
                      (if (or (>= j n) (token-delim? (.charAt s j)))
                        j
                        (recur (inc j))))]
            {:kind :scalar :start i :end end :text (subs s i end)})

          (= c \#)
          (let [next-i (inc i)]
            (when (>= next-i n)
              (throw (ex-info "unexpected EOF after #" {:index i})))
            (let [nc (.charAt s next-i)]
              (cond
                (= nc \_)
                (let [discarded (scan-edn-node s n (inc next-i))]
                  (scan-edn-node s n (long (:end discarded))))

                (= nc \{)
                (assoc (scan-collection s n next-i :set \}) :start i)

                (= nc \")
                (let [end (scan-string-end s n next-i)]
                  {:kind :scalar :start i :end end :text (subs s i end)})

                :else
                (let [tag (scan-edn-node s n next-i)
                      val (scan-edn-node s n (long (:end tag)))]
                  {:kind :tagged :start i :end (:end val) :text (subs s i (:end val))}))))

          :else
          (let [end (loop [j (inc i)]
                      (if (or (>= j n) (token-delim? (.charAt s j)))
                        j
                        (recur (inc j))))]
            {:kind :scalar :start i :end end :text (subs s i end)}))))))

(defn update-edn-in
  "Surgically update key path `ks` in EDN string `edn-text` to `new-val` while
  preserving all comments, formatting, and surrounding keys."
  [edn-text ks new-val]
  (let [root (scan-edn-node edn-text (count edn-text) 0)]
    (when-not (= :map (:kind root))
      (throw (ex-info "clogem-starter: site.edn root must be an EDN map" {:babashka/exit 1})))
    (letfn [(step [node [k & more]]
              (let [k-str (pr-str k)
                    pairs (partition 2 (:children node))
                    hit   (first (filter (fn [[kn _]] (= k-str (:text kn))) pairs))]
                (if (empty? more)
                  (if-let [[_ vn] hit]
                    (str (subs edn-text 0 (:start vn))
                         (pr-str new-val)
                         (subs edn-text (:end vn)))
                    (let [ins-pos (dec (long (:end node)))]
                      (str (subs edn-text 0 ins-pos)
                           "\n " k-str " " (pr-str new-val)
                           (subs edn-text ins-pos))))
                  (if-let [[_ vn] hit]
                    (if (= :map (:kind vn))
                      (step vn more)
                      (throw (ex-info (str "clogem-starter: expected map at " k-str " in site.edn")
                                      {:babashka/exit 1 :key k})))
                    (let [ins-pos (dec (long (:end node)))
                          nested  (reduce (fn [acc sub-k] {sub-k acc}) new-val (reverse more))]
                      (str (subs edn-text 0 ins-pos)
                           "\n " k-str " " (pr-str nested)
                           (subs edn-text ins-pos)))))))]
      (let [updated (step root ks)]
        (edn/read-string updated)
        updated))))

(defn parse-site-url
  "Parse `raw-url` via `java.net.URI` into `{:url origin :base base-path}`."
  [raw-url]
  (let [trimmed     (str/trim (str raw-url))
        with-scheme (if (re-find #"^[a-zA-Z][a-zA-Z0-9+.-]*://" trimmed)
                      trimmed
                      (str "https://" trimmed))
        uri         (java.net.URI. with-scheme)
        scheme      (.getScheme uri)
        authority   (.getRawAuthority uri)
        _           (when (or (str/blank? scheme) (str/blank? authority))
                      (throw (ex-info (str "clogem-starter: invalid site URL " (pr-str raw-url)
                                           " (expected e.g. https://alice.github.io or https://alice.github.io/my-notes)")
                                      {:babashka/exit 1 :url raw-url})))
        origin      (str (str/lower-case scheme) "://" authority)
        raw-path    (or (.getRawPath uri) "")
        clean-path  (str/replace raw-path #"^/+|/+$" "")
        base        (if (str/blank? clean-path)
                      "/"
                      (str "/" clean-path "/"))]
    {:url origin :base base}))

(defn extract-github-repo
  "Extract `\"owner/repo\"` from a GitHub HTTPS or SSH remote URL, or nil."
  [remote-url]
  (when-let [s (some-> remote-url str/trim not-empty)]
    (let [clean (-> s
                    (str/replace #"/+$" "")
                    (str/replace #"\.git$" ""))]
      (second (re-find #"github\.com[:/]([^/\s]+/[^/\s]+)$" clean)))))

;; ---------------------------------------------------------------------------
;; `bb init` setup wizard & engine task delegation

(def init-cli-spec
  {:engine-dir {:desc "Custom download/install directory for clogem-press"}
   :title      {:desc "Site title (updates :site :title in site.edn)"}
   :url        {:desc "Site URL, e.g. https://alice.github.io or https://alice.github.io/my-notes"}
   :remote     {:desc "Remote Git URL, e.g. https://github.com/alice/my-notes.git"}
   :flat       {:coerce :boolean :desc "Flatten content/ into the site root and set :content {:dir \".\"} in site.edn."}
   :no-git     {:coerce :boolean :desc "Skip Git repository initialization and remote configuration"}
   :yes        {:alias :y :coerce :boolean :desc "Non-interactive mode accepting defaults and passed flags"}
   :help       {:alias :h :coerce :boolean :desc "Show help for bb init"}})

(defn- strip-content-prefix
  [x]
  (if (and (string? x) (str/starts-with? x "content/"))
    (let [rest-s (subs x (count "content/"))]
      (if (str/blank? rest-s) x rest-s))
    x))

(defn- rewrite-flat-permalinks!
  "Rewrite any `\"content/<rel>\"` path strings in `<root>/permalinks.edn`
  (`:allocated` and `:permalinks` `:paths`) to `\"<rel>\"`, preserving leading
  `;;` header comments and leaving the file untouched if already clean."
  [root]
  (let [perm-path (fs/path root "permalinks.edn")]
    (when (fs/regular-file? perm-path)
      (let [raw-text (slurp (fs/file perm-path))
            parsed   (edn/read-string raw-text)]
        (when (map? parsed)
          (let [updated (cond-> parsed
                          (contains? parsed :allocated)
                          (update :allocated #(walk/postwalk strip-content-prefix %))

                          (map? (:permalinks parsed))
                          (update :permalinks
                                  (fn [m]
                                    (into (sorted-map)
                                          (map (fn [[pl entry]]
                                                 [pl (if (map? entry)
                                                       (cond-> entry
                                                         (vector? (:paths entry))
                                                         (update :paths #(mapv strip-content-prefix %))
                                                         (string? (:path entry))
                                                         (update :path strip-content-prefix))
                                                       (strip-content-prefix entry))]))
                                          m)))

                          (map? (:tombstones parsed))
                          (update :tombstones #(into (sorted-map) %)))]
            (when (not= parsed updated)
              (let [header (->> (str/split-lines raw-text)
                                (take-while #(str/starts-with? (str/triml %) ";"))
                                (str/join "\n"))
                    body   (with-out-str (pprint/pprint updated))]
                (spit (fs/file perm-path)
                      (str (when-not (str/blank? header) (str header "\n"))
                           body))))))))))

(defn flatten-content-layout!
  "Move every entry inside `<root>/content` directly into `<root>/` (refusing
  safely before moving anything if a destination path already exists), delete
  the empty `<root>/content` directory, and normalize `permalinks.edn`.
  Idempotent when `<root>/content` has already been flattened."
  [root]
  (let [content-dir (fs/path root "content")]
    (when (fs/exists? content-dir {:nofollow-links true})
      (when-not (fs/directory? content-dir {:nofollow-links true})
        (throw (ex-info (str "clogem-starter: cannot flatten content/ — " content-dir " is not a directory")
                        {:babashka/exit 1 :path (str content-dir)})))
      (let [children   (vec (sort-by str (fs/list-dir content-dir)))
            collisions (filterv #(fs/exists? (fs/path root (fs/file-name %)) {:nofollow-links true})
                                children)]
        (when (seq collisions)
          (throw (ex-info (str "clogem-starter: refusing to flatten content/ because destination path(s) already exist at site root: "
                               (str/join ", " (map #(str (fs/file-name %)) collisions)))
                          {:babashka/exit 1
                           :collisions    (mapv #(str (fs/path root (fs/file-name %))) collisions)})))
        (doseq [child children]
          (fs/move child (fs/path root (fs/file-name child))))
        (fs/delete content-dir)))
    (rewrite-flat-permalinks! root)))

(defn- prompt-line
  [prompt]
  (print prompt)
  (flush)
  (some-> (read-line) str/trim not-empty))

(defn- init-git-repo!
  [git root]
  (let [r1 (p/shell {:dir (str root) :out :string :err :string :continue true}
                    git "init" "-b" "main")]
    (when-not (zero? (:exit r1))
      (p/shell {:dir (str root) :out :string :err :string} git "init")
      (p/shell {:dir (str root) :out :string :err :string}
               git "symbolic-ref" "HEAD" "refs/heads/main"))))

(defn- configure-git-remote!
  [git root remote]
  (when (fs/exists? (fs/path root ".git"))
    (let [chk (p/shell {:dir (str root) :out :string :err :string :continue true}
                       git "remote" "get-url" "origin")]
      (if (zero? (:exit chk))
        (p/shell {:dir (str root) :out :string :err :string}
                 git "remote" "set-url" "origin" remote)
        (p/shell {:dir (str root) :out :string :err :string}
                 git "remote" "add" "origin" remote)))))

(defn init!
  "Guided setup wizard (`bb init`) for configuring a fresh clogem-press site."
  [& args]
  (let [opts (cli/parse-opts (or args []) {:spec init-cli-spec})]
    (if (:help opts)
      (do (println "Usage: bb init [options]")
          (println)
          (println (cli/format-opts {:spec  init-cli-spec
                                     :order [:engine-dir :title :url :remote :flat :no-git :yes :help]})))
      (let [root            (site-root)
            site-edn-path   (fs/path root "site.edn")
            interactive?    (not (:yes opts))
            default-cache   (default-engine-cache-dir)
            chosen-engine   (or (some-> (:engine-dir opts) str/trim not-empty)
                                (when interactive?
                                  (prompt-line (str "1. Where should clogem-press be downloaded? [Enter for default cache: "
                                                    default-cache "]: "))))
            _               (ensure-engine! chosen-engine)
            cur-cfg         (when (fs/regular-file? site-edn-path)
                              (edn/read-string (slurp (fs/file site-edn-path))))
            default-title   (let [t (get-in cur-cfg [:site :title])]
                              (if (string? t) t "My Clogem Site"))
            default-url     (or (not-empty (str (get-in cur-cfg [:site :url])))
                                "https://example.github.io")
            chosen-title    (or (some-> (:title opts) str/trim not-empty)
                                (when interactive?
                                  (prompt-line (str "2a. Site title [" default-title "]: "))))
            chosen-url      (or (some-> (:url opts) str/trim not-empty)
                                (when interactive?
                                  (prompt-line (str "2b. Site URL [" default-url "]: "))))
            git-exe         (when-not (:no-git opts)
                              (some-> (fs/which "git") str))
            _               (when (and git-exe (not (fs/exists? (fs/path root ".git"))))
                              (let [do-init? (if interactive?
                                               (let [ans (prompt-line "3. Initialize local Git repository on branch 'main'? [Y/n]: ")]
                                                 (not (and ans (re-matches #"(?i)n(?:o)?" ans))))
                                               true)]
                                (when do-init?
                                  (init-git-repo! git-exe root))))
            chosen-remote   (when-not (:no-git opts)
                              (or (some-> (:remote opts) str/trim not-empty)
                                  (when interactive?
                                    (prompt-line "4. Remote GitHub repository URL (e.g. https://github.com/<user>/<repo>.git, Enter to skip): "))))
            _               (when (and git-exe chosen-remote)
                              (configure-git-remote! git-exe root chosen-remote))
            gh-repo         (when chosen-remote
                              (extract-github-repo chosen-remote))
            flat?           (boolean (:flat opts))]
        (when flat?
          (flatten-content-layout! root))
        (when (and (fs/regular-file? site-edn-path)
                   (or chosen-title chosen-url gh-repo flat?))
          (let [orig (slurp (fs/file site-edn-path))
                text (cond-> orig
                       chosen-title (update-edn-in [:site :title] chosen-title)
                       chosen-url   ((fn [s]
                                       (let [{:keys [url base]} (parse-site-url chosen-url)]
                                         (-> s
                                             (update-edn-in [:site :url] url)
                                             (update-edn-in [:site :base] base)))))
                       gh-repo      (update-edn-in [:theme :repo] gh-repo)
                       flat?        (update-edn-in [:content :dir] "."))]
            (spit (fs/file site-edn-path) text)))
        (println)
        (println "Setup complete! Next steps:")
        (println "  - Live preview:         bb dev")
        (println "  - New article:          bb new --dir 01.Guide \"My First Note\"")
        (println "  - Local folder publish: bb release --to ./published-site")
        (println "  - GitHub Pages deploy:  enable Settings -> Pages -> Source: GitHub Actions, then:")
        (println "                          git add . && git commit -m \"Initial site\" && git push -u origin main")))))

(defn find-bb-exe
  "Locate the running `bb` binary across Windows, macOS, and Linux."
  []
  (or (when (System/getProperty "babashka.version")
        (some-> (java.lang.ProcessHandle/current) .info .command (.orElse nil)))
      (some-> (fs/which "bb") str)
      "bb"))

(defn run-engine-task!
  "Ensure the clogem-press engine is installed, then run `task-name` via
  `<engine-dir>/bb.edn` from the starter site directory."
  [task-name & args]
  (let [root       (site-root)
        engine-dir (ensure-engine! nil)
        engine-cfg (str (fs/path engine-dir "bb.edn"))
        bb-exe     (find-bb-exe)
        res        (apply p/shell {:dir (str root) :continue true}
                          bb-exe "--config" engine-cfg task-name args)]
    (when-not (zero? (:exit res))
      (throw (ex-info (str "clogem-starter: task `" task-name "` failed with exit code " (:exit res))
                      {:babashka/exit (:exit res)
                       :task task-name})))
    nil))

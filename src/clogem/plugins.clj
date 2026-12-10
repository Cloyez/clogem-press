;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.plugins
  "Plugin API v1 runtime: discovery, classpath/:path loading, descriptor and
  `:opts` validation, per-page dynamic asset/tag collection (`*page-collector*`),
  hook dispatchers (`:containers`, `:code-fences`, `:ast-renderers`,
  `:page-transform`), isolated multi-file/WASM/font bundling under
  `<out>/clogem/plugins/<plugin-slug>/`, and verified SHA-256 download caching.

  Dependency direction: `clogem.plugins` depends only on `config`, `diag`,
  `tools`, and `util` (never on `markdown`, `containers`, `assets`, `render`,
  or `theme.layout`), so core pipeline stages can require `clogem.plugins`
  with zero circular dependencies."
  (:require [babashka.fs :as fs]
            [babashka.http-client :as http]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.tools :as tools]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Constants & identifiers

(def api-version
  "The Plugin API version supported by this generator."
  1)

(def plugin-slug-re
  "Canonical plugin slug grammar used for `<out>/clogem/plugins/<slug>/` and
  `<cache-root>/plugins/<slug>/`."
  #"^[a-z0-9][a-z0-9-]*$")

(defn plugin-slug
  "Normalize plugin `:id` (e.g. `:tabs` -> `\"tabs\"`, `:cloyez/tabs` ->
  `\"cloyez-tabs\"`, or an already-normalized slug string) and verify it
  matches `plugin-slug-re`. Returns nil when `id` is not a valid slug."
  [id]
  (let [raw (cond
              (keyword? id) (if-let [ns-part (namespace id)]
                              (str ns-part "-" (name id))
                              (name id))
              (string? id)  id
              :else         nil)]
    (when (and raw (re-matches plugin-slug-re raw))
      raw)))

;; ---------------------------------------------------------------------------
;; Safe relative paths & CSS url(...) fingerprinting

(def ^:private version-length 8)

(defn fingerprint
  "First 8 lowercase hex characters of the SHA-256 of `bs`."
  [^bytes bs]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")]
    (subs (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md bs)))
          0 version-length)))

(defn valid-rel-path?
  "True when `p` is a safe relative `/` path with no leading/trailing slash,
  no backslashes, no empty segments, no `.` or `..` segments, and no `.git`
  segment."
  [p]
  (boolean
   (and (string? p)
        (not (str/blank? p))
        (not (str/includes? p "\\"))
        (not (str/starts-with? p "/"))
        (not (str/ends-with? p "/"))
        (let [segs (str/split p #"/" -1)]
          (and (seq segs)
               (every? (fn [seg]
                         (and (seq seg)
                              (not (#{"." ".." ".git"} seg))))
                       segs))))))

(defn- normalize-prefix
  "Normalize an optional directory `:prefix` (\"\" or \"sub/dir/\"). Throws
  when invalid."
  [plugin-id prefix]
  (let [s (str (or prefix ""))]
    (if (str/blank? s)
      ""
      (let [trimmed (str/replace s #"/+$" "")]
        (when-not (valid-rel-path? trimmed)
          (throw (ex-info (str "clogem-press: plugin " plugin-id ": unsafe asset :prefix " (pr-str prefix))
                          {:babashka/exit 1 :clogem/plugin-error plugin-id})))
        (str trimmed "/")))))

(defn- assert-rel-path!
  [plugin-id p what]
  (when-not (valid-rel-path? p)
    (throw (ex-info (str "clogem-press: plugin " plugin-id ": invalid " what " " (pr-str p)
                         " (must be a clean relative path without `..`, leading `/`, `\\`, or `.git`).")
                    {:babashka/exit 1 :clogem/plugin-error plugin-id})))
  p)

(def ^:private css-url-re
  #"url\(\s*(['\"]?)([^'\")\s]+)\1\s*\)")

(defn- relative-css-ref?
  [s]
  (not (or (re-find #"^(?i)(?:[a-z][a-z0-9+.-]*:|/|#)" s)
           (str/includes? s "?"))))

(defn- unix-rel
  [p]
  (str/replace (str p) "\\" "/"))

(defn- rewrite-plugin-css
  "Rewrite relative `url(...)` references inside `css` when the target exists
  within the same plugin's bundle (`version-of` maps plugin-local `rel-path` to
  its 8-char fingerprint). Unmatched references are left verbatim."
  [css rel-css-path version-of]
  (let [dir (str (or (fs/parent rel-css-path) ""))]
    (str/replace css css-url-re
                 (fn [[whole q url]]
                   (if-not (relative-css-ref? url)
                     whole
                     (let [[path frag] (str/split url #"#" 2)
                           clean-target (unix-rel (fs/normalize (if (str/blank? dir)
                                                                  (fs/path path)
                                                                  (fs/path dir path))))]
                       (if-let [v (and (not (str/starts-with? clean-target ".."))
                                       (version-of clean-target))]
                         (str "url(" q path "?v=" v (when frag (str "#" frag)) q ")")
                         whole)))))))

;; ---------------------------------------------------------------------------
;; URL & JSON <head> helpers

(defn- lookup-version
  [cfg versions-map slug rel-path]
  (let [vm (or versions-map (:clogem/plugin-asset-versions cfg))]
    (when (map? vm)
      (or (get vm [slug rel-path])
          (get vm (str slug "/" rel-path))
          (get-in vm [slug rel-path])))))

(defn asset-url
  "Return the `:site :base`-safe, percent-encoded URL for `rel-path` under
  `<base>/clogem/plugins/<plugin-slug>/<rel-path>`, appending `?v=<fp>` when
  present in `versions-map` (or `(:clogem/plugin-asset-versions cfg)`)."
  ([cfg plugin-id rel-path]
   (asset-url cfg plugin-id rel-path nil))
  ([cfg plugin-id rel-path versions-map]
   (let [slug (or (plugin-slug plugin-id)
                  (throw (ex-info (str "clogem-press: invalid plugin id " (pr-str plugin-id))
                                  {:babashka/exit 1 :clogem/plugin-error plugin-id})))
         _    (assert-rel-path! slug rel-path "asset path")
         base (config/base-path (or cfg config/defaults))
         raw  (str/replace (str base "/clogem/plugins/" slug "/" rel-path) #"/{2,}" "/")
         enc  (u/url-encode-path raw)]
     (if-let [v (lookup-version cfg versions-map slug rel-path)]
       (str enc "?v=" v)
       enc))))

(defn json-script-content
  "Serialize `data` as JSON safe to embed verbatim inside a `<script
  type=\"application/json\">` element (`</` escaped as `<\\/` so `</script>`
  cannot close the tag early)."
  [data]
  (-> (json/generate-string data)
      (str/replace "</" "<\\/")))

;; ---------------------------------------------------------------------------
;; Per-page dynamic collector (`*page-collector*`)

(def ^:dynamic *page-collector*
  "Bound per page render by `collect-page` / `with-page-collector` to an atom
  accumulating deduplicated, insertion-ordered `:assets`, `:styles`,
  `:scripts`, and `:head` entries."
  nil)

(defn empty-page-bundle
  "An empty per-page plugin bundle."
  []
  {:assets  []
   :styles  []
   :scripts []
   :head    []})

(defn- normalize-asset-spec
  [slug spec]
  (when-not (map? spec)
    (throw (ex-info (str "clogem-press: plugin " slug ": asset descriptor must be a map, got " (pr-str spec))
                    {:babashka/exit 1 :clogem/plugin-error slug})))
  (let [modes (cond-> []
                (contains? spec :content)      (conj :content)
                (contains? spec :resource)     (conj :resource)
                (contains? spec :source)       (conj :source)
                (contains? spec :dir-source)   (conj :dir-source)
                (contains? spec :resource-dir) (conj :resource-dir))]
    (when (not= 1 (count modes))
      (throw (ex-info (str "clogem-press: plugin " slug ": asset descriptor must specify exactly one of "
                           ":content, :resource, :source, :dir-source, or :resource-dir — got " (pr-str spec))
                      {:babashka/exit 1 :clogem/plugin-error slug})))
    (case (first modes)
      (:content :resource :source)
      (let [p (:path spec)]
        (assert-rel-path! slug p "asset :path")
        (when (contains? spec :resource)
          (assert-rel-path! slug (:resource spec) "asset :resource"))
        (assoc spec :plugin-id slug :path p))

      :dir-source
      (let [dir (:dir-source spec)
            pfx (normalize-prefix slug (:prefix spec))]
        (when (str/blank? (str dir))
          (throw (ex-info (str "clogem-press: plugin " slug ": :dir-source cannot be blank.")
                          {:babashka/exit 1 :clogem/plugin-error slug})))
        {:plugin-id  slug
         :dir-source (str dir)
         :prefix     pfx})

      :resource-dir
      (let [rdir (:resource-dir spec)
            pfx  (normalize-prefix slug (:prefix spec))]
        (assert-rel-path! slug rdir "asset :resource-dir")
        {:plugin-id    slug
         :resource-dir rdir
         :prefix       pfx}))))

(defn- asset-dedup-key
  [spec]
  (cond
    (:path spec)         [(:plugin-id spec) :file (:path spec)]
    (:dir-source spec)   [(:plugin-id spec) :dir-source (:dir-source spec) (:prefix spec)]
    (:resource-dir spec) [(:plugin-id spec) :resource-dir (:resource-dir spec) (:prefix spec)]))

(defn- normalize-style-spec
  [slug spec]
  (cond
    (string? spec)
    (do (assert-rel-path! slug spec "style :href")
        {:plugin-id slug :href spec :attrs {}})

    (map? spec)
    (let [href  (or (:href spec) (:path spec))
          attrs (or (:attrs spec) {})]
      (assert-rel-path! slug href "style :href")
      (when-not (map? attrs)
        (throw (ex-info (str "clogem-press: plugin " slug ": style :attrs must be a map.")
                        {:babashka/exit 1 :clogem/plugin-error slug})))
      {:plugin-id slug :href href :attrs attrs})

    :else
    (throw (ex-info (str "clogem-press: plugin " slug ": style entry must be a relative path string or map, got "
                         (pr-str spec))
                    {:babashka/exit 1 :clogem/plugin-error slug}))))

(defn- normalize-script-spec
  [slug spec]
  (cond
    (string? spec)
    (do (assert-rel-path! slug spec "script :src")
        {:plugin-id slug :src spec :defer true :module? false :attrs {}})

    (map? spec)
    (let [src     (or (:src spec) (:path spec))
          module? (boolean (:module? spec))
          defer   (if (contains? spec :defer)
                    (boolean (:defer spec))
                    (not module?))
          attrs   (or (:attrs spec) {})]
      (assert-rel-path! slug src "script :src")
      (when-not (map? attrs)
        (throw (ex-info (str "clogem-press: plugin " slug ": script :attrs must be a map.")
                        {:babashka/exit 1 :clogem/plugin-error slug})))
      {:plugin-id slug
       :src       src
       :defer     defer
       :module?   module?
       :attrs     attrs})

    :else
    (throw (ex-info (str "clogem-press: plugin " slug ": script entry must be a relative path string or map, got "
                         (pr-str spec))
                    {:babashka/exit 1 :clogem/plugin-error slug}))))

(defn- head-dedup-key
  [el]
  (if (and (vector? el) (map? (second el)) (some? (:id (second el))))
    [:id (str (:id (second el)))]
    [:val el]))

(defn emit!
  "Record per-page `:assets`, `:styles`, `:scripts`, and `:head` entries for
  `plugin-id` into `*page-collector*` when active (deduplicated, preserving
  insertion order). Safe no-op (after validating shapes) when no collector is
  bound."
  [plugin-id {:keys [assets styles scripts head]}]
  (let [slug (or (plugin-slug plugin-id)
                 (throw (ex-info (str "clogem-press: invalid plugin id in emit!: " (pr-str plugin-id))
                                 {:babashka/exit 1 :clogem/plugin-error plugin-id})))
        norm-assets  (mapv #(normalize-asset-spec slug %) assets)
        norm-styles  (mapv #(normalize-style-spec slug %) styles)
        norm-scripts (mapv #(normalize-script-spec slug %) scripts)
        norm-head    (vec (remove nil? head))]
    (when-let [c *page-collector*]
      (swap! c
             (fn [st]
               (let [st (reduce (fn [s a]
                                  (let [k (asset-dedup-key a)]
                                    (if (contains? (:seen-assets s) k)
                                      s
                                      (-> s
                                          (update :seen-assets conj k)
                                          (update :assets conj a)))))
                                st norm-assets)
                     st (reduce (fn [s st-spec]
                                  (let [k [(:plugin-id st-spec) (:href st-spec) (:attrs st-spec)]]
                                    (if (contains? (:seen-styles s) k)
                                      s
                                      (-> s
                                          (update :seen-styles conj k)
                                          (update :styles conj st-spec)))))
                                st norm-styles)
                     st (reduce (fn [s sc-spec]
                                  (let [k [(:plugin-id sc-spec) (:src sc-spec)
                                           (:module? sc-spec) (:defer sc-spec) (:attrs sc-spec)]]
                                    (if (contains? (:seen-scripts s) k)
                                      s
                                      (-> s
                                          (update :seen-scripts conj k)
                                          (update :scripts conj sc-spec)))))
                                st norm-scripts)
                     st (reduce (fn [s h-el]
                                  (let [k (head-dedup-key h-el)]
                                    (if (contains? (:seen-head s) k)
                                      s
                                      (-> s
                                          (update :seen-head conj k)
                                          (update :head conj h-el)))))
                                st norm-head)]
                 st))))
    nil))

(defn- realize-deep
  "Force lazy sequences inside hiccup/data structures while `*page-collector*`
  is still bound, leaving records (such as `hiccup2.core/raw` RawStrings) and
  functions untouched."
  [x]
  (cond
    (seq? x)    (doall (map realize-deep x))
    (vector? x) (mapv realize-deep x)
    (map? x)    (if (record? x)
                  x
                  (into (empty x)
                        (map (fn [[k v]] [(realize-deep k) (realize-deep v)]))
                        x))
    (set? x)    (into (empty x) (map realize-deep) x)
    :else       x))

(defn collect-page
  "Invoke 0-arg thunk `f` under a fresh `*page-collector*`, eagerly realizing
  lazy sequences in `f`'s return value so nested AST/code-fence hooks fire
  inside the collector. Returns `[result page-bundle]` where `page-bundle` is
  `{:assets [...] :styles [...] :scripts [...] :head [...]}`."
  [f]
  (let [collector (atom {:assets       []
                         :styles       []
                         :scripts      []
                         :head         []
                         :seen-assets  #{}
                         :seen-styles  #{}
                         :seen-scripts #{}
                         :seen-head    #{}})]
    (binding [*page-collector* collector]
      (let [res (realize-deep (f))
            st  @collector]
        [res {:assets  (:assets st)
              :styles  (:styles st)
              :scripts (:scripts st)
              :head    (:head st)}]))))

(defn with-page-collector
  "Alias for `collect-page`: run 0-arg `f` with a fresh per-page collector and
  return `[result page-bundle]`."
  [f]
  (collect-page f))

(defn empty-bundle?
  "True when `page-bundle` contains no assets, styles, scripts, or head tags."
  [{:keys [assets styles scripts head]}]
  (and (empty? assets) (empty? styles) (empty? scripts) (empty? head)))

(defn replay-bundle!
  "Replay a previously collected `page-bundle` into the active `*page-collector*`,
  preserving deduplication and insertion order."
  [{:keys [assets styles scripts head]}]
  (when *page-collector*
    (doseq [a assets]
      (emit! (:plugin-id a) {:assets [(dissoc a :plugin-id)]}))
    (doseq [s styles]
      (emit! (:plugin-id s) {:styles [(dissoc s :plugin-id)]}))
    (doseq [sc scripts]
      (emit! (:plugin-id sc) {:scripts [(dissoc sc :plugin-id)]}))
    (when-let [c (and (seq head) *page-collector*)]
      (doseq [h-el head :when (some? h-el)]
        (let [k (head-dedup-key h-el)]
          (swap! c (fn [st]
                     (if (contains? (:seen-head st) k)
                       st
                       (-> st
                           (update :seen-head conj k)
                           (update :head conj h-el)))))))))
  nil)

(defn merge-page-bundles
  "Combine multiple `page-bundle` maps in order, deduplicating assets, styles,
  scripts, and head tags with the same rules as `emit!`."
  [bundles]
  (second
   (collect-page
    (fn []
      (doseq [b bundles]
        (replay-bundle! b))))))

;; ---------------------------------------------------------------------------
;; Verified SHA-256 download & shared cache API

(defn plugin-cache-dir
  "Dedicated cache directory for `plugin-id` outside the site tree:
  `<tools/cache-root>/plugins/<plugin-slug>/`. Honours `CLOGEM_TOOLS_DIR`,
  `:tools :cache-dir`, `XDG_CACHE_HOME`, and `~/.cache/clogem-press/tools`."
  [cfg plugin-id]
  (let [slug (or (plugin-slug plugin-id)
                 (throw (ex-info (str "clogem-press: invalid plugin id " (pr-str plugin-id))
                                 {:babashka/exit 1 :clogem/plugin-error plugin-id})))]
    (fs/path (tools/cache-root (or cfg config/defaults)) "plugins" slug)))

(defn- plugin-fail!
  [slug msg & [hint]]
  (throw (ex-info (str "clogem-press: plugin " slug ": " msg
                       (when hint (str "\n  hint: " hint)))
                  {:babashka/exit 1
                   :clogem/plugin-error slug})))

(defn- proxy-for
  [^java.net.URI url]
  (let [https? (= "https" (str/lower-case (str (.getScheme url))))
        port   (if (pos? (.getPort url)) (.getPort url) (if https? 443 80))
        raw    (if https?
                 (or (tools/getenv "HTTPS_PROXY") (tools/getenv "https_proxy"))
                 (or (tools/getenv "HTTP_PROXY") (tools/getenv "http_proxy")
                     (tools/getenv "HTTPS_PROXY") (tools/getenv "https_proxy")))]
    (when (and raw (not (tools/no-proxy? (.getHost url) port)))
      (java.net.URI. (if (str/includes? raw "://") raw (str "http://" raw))))))

(defn- proxy-credentials
  [^java.net.URI proxy]
  (when-let [ui (u/blank->nil (.getRawUserInfo proxy))]
    (let [[user pass] (str/split ui #":" 2)
          dec #(java.net.URLDecoder/decode (str %) "UTF-8")]
      [(dec user) (dec pass)])))

(defn- http-client-for
  [^java.net.URI uri]
  (let [proxy (proxy-for uri)
        [user pass] (some-> proxy proxy-credentials)]
    (http/client
     (cond-> (assoc http/default-client-opts :connect-timeout (:connect-ms tools/*timeouts*))
       proxy (assoc :proxy {:host (.getHost ^java.net.URI proxy)
                            :port (if (pos? (.getPort ^java.net.URI proxy))
                                    (.getPort ^java.net.URI proxy)
                                    80)})
       user  (assoc :authenticator {:user user :pass pass})))))

(defn- proxy-auth-header
  [^java.net.URI uri]
  (when-let [[user pass] (some-> (proxy-for uri) proxy-credentials)]
    {"Proxy-Authorization"
     (str "Basic " (.encodeToString (java.util.Base64/getEncoder)
                                    (.getBytes (str user ":" pass) "UTF-8")))}))

(defn- copy-with-idle-timeout!
  [^java.io.InputStream in dest idle-ms]
  (let [last-read (atom (System/currentTimeMillis))
        done      (atom false)
        timed-out (atom false)
        watchdog  (future
                    (loop []
                      (when-not @done
                        (if (> (- (System/currentTimeMillis) @last-read) idle-ms)
                          (do (reset! timed-out true) (.close in))
                          (do (Thread/sleep (long (max 10 (min 250 (quot idle-ms 4)))))
                              (recur))))))
        buf (byte-array 65536)]
    (try
      (with-open [out (io/output-stream (fs/file dest))]
        (loop []
          (let [n (.read in buf)]
            (when (pos? n)
              (reset! last-read (System/currentTimeMillis))
              (.write out buf 0 n)
              (recur)))))
      (catch java.io.IOException e
        (throw (if @timed-out
                 (java.io.IOException. (str "no data for " (quot idle-ms 1000) " s; gave up"))
                 e)))
      (finally
        (reset! done true)
        (future-cancel watchdog)))))

(defn- download-url!
  [slug url dest offline-hint]
  (let [uri    (java.net.URI. url)
        oops   (fn [what]
                 (plugin-fail! slug (str "could not download " url ": " what) offline-hint))
        reason (fn [^Exception e]
                 (if (instance? java.net.http.HttpTimeoutException e)
                   (str "timed out (" (or (ex-message e) "no response") ")")
                   (or (ex-message e) (.getName (class e)))))
        resp   (try
                 (http/get url {:as      :stream
                                :throw   false
                                :client  (http-client-for uri)
                                :timeout (:request-ms tools/*timeouts*)
                                :headers (merge {:accept-encoding "identity"}
                                                (proxy-auth-header uri))})
                 (catch Exception e (oops (reason e))))]
    (if (= 200 (:status resp))
      (try
        (with-open [^java.io.InputStream in (:body resp)]
          (copy-with-idle-timeout! in dest (:idle-ms tools/*timeouts*)))
        (catch Exception e
          (oops (str "the connection failed mid-download (" (reason e) ")"))))
      (do (some-> ^java.io.Closeable (:body resp) .close)
          (oops (str "HTTP " (:status resp)))))))

(defn- validate-sha256!
  [slug sha256]
  (let [s (some-> sha256 str str/trim u/lower)]
    (when-not (and s (re-matches #"[0-9a-f]{64}" s))
      (plugin-fail! slug (str "invalid or missing 64-hex :sha256 pin: " (pr-str sha256))))
    s))

(defn- safe-cache-segment!
  [slug seg what]
  (let [s (some-> seg str str/trim)]
    (when (or (str/blank? s)
              (str/includes? s "/")
              (str/includes? s "\\")
              (#{"." ".."} s))
      (plugin-fail! slug (str "invalid cache " what ": " (pr-str seg))))
    s))

(defn- resolve-override-path
  [cfg slug {:keys [local-path env]} expect-kind]
  (let [local-raw (when (some? local-path) (u/blank->nil (str local-path)))
        env-name  (when (some? env) (u/blank->nil (str env)))
        env-raw   (when env-name (tools/getenv env-name))]
    (when-let [given (or local-raw env-raw)]
      (let [base (if local-raw
                   (if (:clogem/site-dir cfg)
                     (config/site-dir cfg)
                     (fs/path (System/getProperty "user.dir")))
                   (fs/path (System/getProperty "user.dir")))
            f    (fs/normalize (fs/absolutize (fs/path base given)))
            src  (if local-raw "configured local-path" env-name)]
        (when-not (fs/exists? f)
          (plugin-fail! slug (str "override path " (pr-str given) " (" src ") does not exist: checked " f ".")))
        (case expect-kind
          :file (do (when (fs/directory? f)
                      (plugin-fail! slug (str "override path " (pr-str given) " (" src ") is a directory (" f "), expected a regular file.")))
                    (when-not (fs/regular-file? f)
                      (plugin-fail! slug (str "override path " f " (" src ") is not a regular file."))))
          :dir  (when-not (fs/directory? f)
                  (plugin-fail! slug (str "override path " (pr-str given) " (" src ") is not a directory (" f ")."))))
        (str f)))))

(defn ensure-cached-file!
  "Fetch, SHA-256 verify, and cache a single asset file for `plugin-id` outside
  the site tree (`<plugin-cache-dir>/<version-or-sha>/<filename>`).

  Checks `local-path` (resolved relative to `site-dir`) and `(tools/getenv env)`
  (resolved relative to working directory) first for offline / air-gapped use.
  Verifies SHA-256 on EVERY cache hit as well as after download under an
  inter-process file lock."
  [cfg plugin-id {:keys [url sha256 filename version env] :as spec}]
  (let [slug (or (plugin-slug plugin-id)
                 (throw (ex-info (str "clogem-press: invalid plugin id " (pr-str plugin-id))
                                 {:babashka/exit 1 :clogem/plugin-error plugin-id})))]
    (or (resolve-override-path cfg slug spec :file)
        (let [want  (validate-sha256! slug sha256)
              _     (when (str/blank? (str url))
                      (plugin-fail! slug "missing :url for ensure-cached-file!"))
              vseg  (safe-cache-segment! slug (or (u/blank->nil (str version)) (subs want 0 16)) ":version")
              inferred-name (some-> (java.net.URI. url) .getPath (str/split #"/") last u/blank->nil)
              fname (safe-cache-segment! slug (or (u/blank->nil (str filename)) inferred-name) ":filename")
              root  (plugin-cache-dir cfg slug)
              dir   (fs/path root vseg)
              dest  (fs/path dir fname)
              hit   (fn []
                      (when (and (fs/regular-file? dest {:nofollow-links true})
                                 (= want (tools/sha256-hex dest)))
                        (str dest)))
              hint  (str "No verified cached file at " dest "."
                         (when env (str " For offline builds, set " env " to a local copy of " fname ".")))]
          (or (hit)
              (tools/with-cache-lock
                (fs/path root (str vseg "-" fname ".lock"))
                (fn []
                  (or (hit)
                      (let [tmp (fs/path root (str vseg "-" fname ".download-" (System/nanoTime)))]
                        (fs/create-dirs dir)
                        (binding [*out* *err*]
                          (println (str "clogem-press: fetching plugin " slug " asset " fname
                                        (when version (str " (" version ")")) " → " dest)))
                        (try
                          (download-url! slug url tmp hint)
                          (let [got (tools/sha256-hex tmp)]
                            (when-not (= want got)
                              (fs/delete-if-exists tmp)
                              (plugin-fail! slug
                                            (str "sha256 mismatch for " url ": expected " want ", got " got
                                                 ". The download was deleted.")
                                            "Verify the pinned version and sha256 hash.")))
                          (when (fs/exists? dest {:nofollow-links true})
                            (if (fs/directory? dest {:nofollow-links true})
                              (fs/delete-tree dest)
                              (fs/delete dest)))
                          (fs/move tmp dest {:replace-existing true})
                          (str dest)
                          (finally
                            (fs/delete-if-exists tmp))))))))))))

(defn- walk-regular-files
  "Return a sorted vector of `[rel-unix-path fs-path]` for all regular files
  under `root-dir`, skipping symlinks, `.git` directories, `.clogem-verified.edn`
  stamps, and editor/OS junk."
  [slug root-dir]
  (let [root (fs/normalize (fs/absolutize root-dir))]
    (letfn [(step [d]
              (when (fs/directory? d {:nofollow-links true})
                (->> (sort-by #(str (fs/file-name %)) (fs/list-dir d))
                     (mapcat (fn [p]
                               (let [nm (str (fs/file-name p))]
                                 (cond
                                   (fs/sym-link? p)
                                   (plugin-fail! slug (str "refusing symbolic link in plugin asset directory: " p))

                                   (fs/directory? p {:nofollow-links true})
                                   (if (= ".git" nm) [] (step p))

                                   (fs/regular-file? p {:nofollow-links true})
                                   (if (or (= tools/stamp-name nm) (u/junk-file? p))
                                     []
                                     (let [rel (unix-rel (fs/relativize root p))]
                                       (assert-rel-path! slug rel "bundled file path")
                                       [[rel p]]))

                                   :else [])))))))]
      (vec (step root)))))

(defn- read-dir-stamp
  [dir]
  (let [f (fs/path dir tools/stamp-name)]
    (when (fs/regular-file? f {:nofollow-links true})
      (try
        (let [m (edn/read-string (slurp (fs/file f)))]
          (when (map? m) m))
        (catch Exception _ nil)))))

(defn- cached-archive-ok?
  [slug dir want-sha]
  (when (fs/directory? dir {:nofollow-links true})
    (let [{:keys [archive-sha256 files]} (read-dir-stamp dir)]
      (when (and (= want-sha archive-sha256)
                 (map? files)
                 (seq files))
        (let [actual (walk-regular-files slug dir)]
          (and (= (count files) (count actual))
               (every? (fn [[rel p]]
                         (when-let [expected (get files rel)]
                           (= expected (tools/sha256-hex p))))
                       actual)))))))

(defn- unzip-all!
  [slug archive staging]
  (let [staging-root (fs/normalize (fs/absolutize staging))]
    (try
      (with-open [zin (java.util.zip.ZipInputStream. (io/input-stream (fs/file archive)))]
        (loop []
          (when-let [e (.getNextEntry zin)]
            (let [raw-name (unix-rel (.getName e))
                  clean    (str/replace raw-name #"^/+|/+$" "")]
              (when-not (str/blank? clean)
                (when-not (valid-rel-path? clean)
                  (plugin-fail! slug (str "unsafe path inside zip archive: " (pr-str raw-name))))
                (let [dest (fs/normalize (fs/absolutize (fs/path staging-root clean)))]
                  (when-not (str/starts-with? (str dest) (str staging-root java.io.File/separator))
                    (plugin-fail! slug (str "zip entry escapes target directory: " (pr-str raw-name))))
                  (if (.isDirectory e)
                    (fs/create-dirs dest)
                    (do (fs/create-dirs (fs/parent dest))
                        (with-open [out (io/output-stream (fs/file dest))]
                          (io/copy zin out)))))))
            (recur))))
      (catch java.io.IOException e
        (plugin-fail! slug (str "could not unpack zip archive " archive ": " (ex-message e)))))))

(defn- untar-all!
  [slug archive staging]
  (let [{:keys [exit err]}
        (try
          (p/shell {:in (fs/file archive) :out :string :err :string :continue true}
                   tools/*tar* "--no-same-owner" "-xzf" "-" "-C" (str staging))
          (catch Exception e
            (plugin-fail! slug (str "could not run `" tools/*tar* "` to unpack archive: " (ex-message e))
                          "Install tar (POSIX tar or bsdtar) or set the plugin's offline directory env var.")))]
    (when-not (zero? exit)
      (plugin-fail! slug (str "could not unpack tar.gz archive " archive ": " (str/trim (str err)))))))

(defn- infer-archive-kind
  [slug archive url]
  (cond
    (#{:zip :tar.gz} archive) archive
    (str/ends-with? (u/lower (str url)) ".zip") :zip
    (or (str/ends-with? (u/lower (str url)) ".tar.gz")
        (str/ends-with? (u/lower (str url)) ".tgz")) :tar.gz
    :else (plugin-fail! slug (str "unknown :archive format " (pr-str archive)
                                  " (expected :tar.gz or :zip)."))))

(defn ensure-cached-archive!
  "Fetch, SHA-256 verify, and unpack a `.tar.gz` or `.zip` archive of multi-file
  plugin assets (WASM binaries, `.dump` images, font directories) into
  `<plugin-cache-dir>/<version-or-sha>/`.

  Checks `local-path` and `(tools/getenv env)` first (pointing to a pre-unpacked
  directory). Stamps every extracted file's SHA-256 in `.clogem-verified.edn`
  and re-verifies on every cache hit."
  [cfg plugin-id {:keys [url sha256 archive version env] :as spec}]
  (let [slug (or (plugin-slug plugin-id)
                 (throw (ex-info (str "clogem-press: invalid plugin id " (pr-str plugin-id))
                                 {:babashka/exit 1 :clogem/plugin-error plugin-id})))]
    (or (resolve-override-path cfg slug spec :dir)
        (let [want (validate-sha256! slug sha256)
              _    (when (str/blank? (str url))
                     (plugin-fail! slug "missing :url for ensure-cached-archive!"))
              kind (infer-archive-kind slug archive url)
              vseg (safe-cache-segment! slug (or (u/blank->nil (str version)) (subs want 0 16)) ":version")
              root (plugin-cache-dir cfg slug)
              dir  (fs/path root vseg)
              hint (str "No verified cached archive at " dir "."
                        (when env (str " For offline builds, point " env " at an unpacked local directory.")))]
          (if (cached-archive-ok? slug dir want)
            (str dir)
            (tools/with-cache-lock
              (fs/path root (str vseg ".lock"))
              (fn []
                (if (cached-archive-ok? slug dir want)
                  (str dir)
                  (let [ext     (if (= :zip kind) ".zip" ".tar.gz")
                        tmp-arc (fs/path root (str vseg ".download-" (System/nanoTime) ext))
                        staging (fs/path root (str vseg ".partial-" (System/nanoTime)))]
                    (tools/sweep-stale-downloads! dir)
                    (fs/create-dirs staging)
                    (binding [*out* *err*]
                      (println (str "clogem-press: fetching plugin " slug " archive"
                                    (when version (str " (" version ")")) " → " dir)))
                    (try
                      (download-url! slug url tmp-arc hint)
                      (let [got (tools/sha256-hex tmp-arc)]
                        (when-not (= want got)
                          (fs/delete-if-exists tmp-arc)
                          (plugin-fail! slug
                                        (str "sha256 mismatch for " url ": expected " want ", got " got
                                             ". The download was deleted.")
                                        "Verify the pinned version and sha256 hash.")))
                      (case kind
                        :zip    (unzip-all! slug tmp-arc staging)
                        :tar.gz (untar-all! slug tmp-arc staging))
                      (let [extracted (walk-regular-files slug staging)
                            _         (when (empty? extracted)
                                        (plugin-fail! slug (str "archive from " url " contained no regular files.")))
                            file-hashes (into (sorted-map)
                                              (map (fn [[rel p]] [rel (tools/sha256-hex p)]))
                                              extracted)]
                        (spit (fs/file staging tools/stamp-name)
                              (pr-str {:archive-sha256 want :files file-hashes}))
                        (when (fs/exists? dir {:nofollow-links true})
                          (if (fs/directory? dir {:nofollow-links true})
                            (fs/delete-tree dir)
                            (fs/delete dir)))
                        (fs/move staging dir {:atomic-move true})
                        (str dir))
                      (finally
                        (fs/delete-if-exists tmp-arc)
                        (when (fs/exists? staging)
                          (fs/delete-tree staging)))))))))))))

;; ---------------------------------------------------------------------------
;; Asset materialization (all 5 descriptor forms)

(defn- read-url-bytes
  [^java.net.URL u]
  (with-open [in (.openStream u)]
    (let [out (java.io.ByteArrayOutputStream.)]
      (io/copy in out)
      (.toByteArray out))))

(defn- expand-resource-dir
  [slug resource-dir prefix]
  (let [res-url (or (io/resource resource-dir)
                    (plugin-fail! slug (str "classpath :resource-dir not found: " (pr-str resource-dir))))]
    (case (.getProtocol res-url)
      "file"
      (let [dir (fs/path (.toURI res-url))]
        (when-not (fs/directory? dir {:nofollow-links true})
          (plugin-fail! slug (str "classpath :resource-dir is not a directory: " dir)))
        (mapv (fn [[rel p]]
                [(str prefix rel) (fs/read-all-bytes p)])
              (walk-regular-files slug dir)))

      "jar"
      (let [^java.net.JarURLConnection conn (.openConnection res-url)
            jar  (.getJarFile conn)
            base (str (str/replace resource-dir #"/+$" "") "/")]
        (->> (enumeration-seq (.entries jar))
             (keep (fn [^java.util.jar.JarEntry e]
                     (let [nm (.getName e)]
                       (when (and (not (.isDirectory e))
                                  (str/starts-with? nm base))
                         (let [rel (subs nm (count base))]
                           (when-not (or (= tools/stamp-name (last (str/split rel #"/")))
                                         (u/junk-file? rel))
                             (assert-rel-path! slug rel "jar resource path")
                             [(str prefix rel)
                              (with-open [in (.getInputStream jar e)]
                                (let [out (java.io.ByteArrayOutputStream.)]
                                  (io/copy in out)
                                  (.toByteArray out)))]))))))
             (sort-by first)
             vec))

      (plugin-fail! slug (str "unsupported URL protocol for :resource-dir " (pr-str resource-dir)
                              ": " (.getProtocol res-url))))))

(defn- expand-one-asset-spec
  "Expand a normalized asset spec into `[[rel-path ^bytes] ...]` within its
  plugin namespace."
  [{:keys [plugin-id path content resource source dir-source resource-dir prefix]}]
  (cond
    (some? content)
    [[path (cond
             (bytes? content)  content
             (string? content) (.getBytes ^String content "UTF-8")
             :else (plugin-fail! plugin-id (str ":content for " path " must be a String or byte[], got "
                                                (class content))))]]

    (some? resource)
    (let [u (or (io/resource resource)
                (plugin-fail! plugin-id (str "classpath :resource not found: " (pr-str resource))))]
      [[path (read-url-bytes u)]])

    (some? source)
    (let [f (fs/path source)]
      (when (fs/sym-link? f)
        (plugin-fail! plugin-id (str "refusing symbolic link for asset :source: " f)))
      (when-not (fs/regular-file? f {:nofollow-links true})
        (plugin-fail! plugin-id (str "asset :source is not a regular file: " f)))
      [[path (fs/read-all-bytes f)]])

    (some? dir-source)
    (let [d (fs/path dir-source)]
      (when (fs/sym-link? d)
        (plugin-fail! plugin-id (str "refusing symbolic link for asset :dir-source: " d)))
      (when-not (fs/directory? d {:nofollow-links true})
        (plugin-fail! plugin-id (str "asset :dir-source is not a directory: " d)))
      (mapv (fn [[rel p]]
              [(str prefix rel) (fs/read-all-bytes p)])
            (walk-regular-files plugin-id d)))

    (some? resource-dir)
    (expand-resource-dir plugin-id resource-dir prefix)))

(defn materialize-assets
  "Expand a sequence of normalized plugin asset specs (from one `page-bundle`
  or merged across all pages) into final fingerprinted bytes.

  Rewrites relative `url(...)` inside `.css` files within each plugin's own
  namespace while preserving exact filenames on disk for `.wasm`, `.dump`,
  fonts, and JS modules.

  Returns:
    {:files     {\"<slug>/<rel-path>\" ^bytes, ...}   ; relative to `<out>/clogem/plugins/`
     :by-plugin {slug {rel-path ^bytes, ...}}
     :versions  {[slug rel-path] \"8charfp\",
                 \"<slug>/<rel-path>\" \"8charfp\"}}"
  [asset-specs]
  (let [grouped (reduce (fn [acc spec]
                          (let [norm (if (:plugin-id spec)
                                       (normalize-asset-spec (:plugin-id spec) (dissoc spec :plugin-id))
                                       (throw (ex-info "asset spec missing :plugin-id" {:spec spec})))
                                slug (:plugin-id norm)]
                            (reduce (fn [m [rel bs]]
                                      (assoc-in m [slug rel] bs))
                                    acc
                                    (expand-one-asset-spec norm))))
                        (sorted-map)
                        asset-specs)]
    (reduce-kv
     (fn [out slug raw-map]
       (let [non-css (into (sorted-map)
                           (remove (fn [[rel _]] (str/ends-with? (u/lower rel) ".css")))
                           raw-map)
             v-of    (fn [rel] (some-> (get non-css rel) fingerprint))
             final   (into non-css
                           (for [[rel ^bytes bs] raw-map
                                 :when (str/ends-with? (u/lower rel) ".css")]
                             [rel (.getBytes ^String (rewrite-plugin-css (String. bs "UTF-8") rel v-of)
                                             "UTF-8")]))]
         (reduce-kv
          (fn [acc rel ^bytes bs]
            (let [fp   (fingerprint bs)
                  full (str slug "/" rel)]
              (-> acc
                  (assoc-in [:files full] bs)
                  (assoc-in [:by-plugin slug rel] bs)
                  (assoc-in [:versions [slug rel]] fp)
                  (assoc-in [:versions full] fp))))
          out
          final)))
     {:files (sorted-map) :by-plugin (sorted-map) :versions {}}
     grouped)))

(defn write-assets!
  "Write materialized plugin `:files` (`materialize-assets` output) under
  `<out-dir>/clogem/plugins/<slug>/<rel-path>`. Copies bytes directly, never
  symlinking."
  [out-dir {:keys [files]}]
  (when (seq files)
    (let [root (fs/path out-dir "clogem" "plugins")]
      (doseq [[rel ^bytes bs] files
              :let [dest (fs/path root rel)]]
        (fs/create-dirs (fs/parent dest))
        (fs/write-bytes dest bs)))))

;; ---------------------------------------------------------------------------
;; Classpath & `:path` loading

(def ^:private added-classpath-dirs
  (atom #{}))

(def ^:private runtime-add-classpath!
  "Babashka uses `babashka.classpath/add-classpath`; traditional JVM Clojure
  appends the directory URL to `Compiler/LOADER` (when bound) and the context
  thread's `DynamicClassLoader` so both `require` and `io/resource` (including
  across `pmap`/`future` workers) see `:path` plugins."
  (if (System/getProperty "babashka.version")
    (do (require 'babashka.classpath)
        (resolve 'babashka.classpath/add-classpath))
    (eval
     '(fn [dir]
        (let [url (.toURL (.toURI (clojure.java.io/file dir)))
              th  (Thread/currentThread)
              cl  (.getContextClassLoader th)
              ldr (when (.isBound clojure.lang.Compiler/LOADER)
                    (deref clojure.lang.Compiler/LOADER))
              dcl (loop [c cl]
                    (cond
                      (instance? clojure.lang.DynamicClassLoader c) c
                      (some? c) (recur (.getParent c))
                      :else nil))]
          (when (instance? clojure.lang.DynamicClassLoader ldr)
            (.addURL ^clojure.lang.DynamicClassLoader ldr url))
          (if dcl
            (when-not (identical? dcl ldr)
              (.addURL ^clojure.lang.DynamicClassLoader dcl url))
            (let [fresh (if (instance? clojure.lang.DynamicClassLoader ldr)
                          ldr
                          (doto (clojure.lang.DynamicClassLoader. cl)
                            (.addURL url)))]
              (.setContextClassLoader th fresh))))))))

(defn- add-classpath-once!
  [dir]
  (let [norm (str (fs/normalize (fs/absolutize dir)))]
    (when-not (contains? @added-classpath-dirs norm)
      (runtime-add-classpath! norm)
      (swap! added-classpath-dirs conj norm))))

(def ^:private added-site-deps
  "Memoized `[norm-site-dir deps-spec]` pairs already resolved via
  `babashka.deps/add-deps` (or local-root fallback on JVM Clojure) in this
  process."
  (atom #{}))

(defn- generator-deps-files
  "Normalized absolute paths of the generator's own `bb.edn` and `deps.edn`
  (including `babashka.config` when invoked via `bb --config`), so a site check
  never mistakes the generator's config for a content site's `bb.edn`."
  []
  (let [bb-cfg  (some-> (System/getProperty "babashka.config")
                        u/blank->nil fs/absolutize fs/normalize str)
        ver-res (io/resource "clogem/version.edn")
        gen-dir (when (and ver-res (= "file" (.getProtocol ver-res)))
                  (some-> (.toURI ver-res) fs/path fs/parent fs/parent fs/parent
                          fs/absolutize fs/normalize))]
    (cond-> #{}
      bb-cfg  (conj bb-cfg)
      gen-dir (conj (str (fs/path gen-dir "bb.edn"))
                    (str (fs/path gen-dir "deps.edn"))))))

(defn- find-site-deps-file
  "Return `<site-root>/bb.edn` (preferred) or `<site-root>/deps.edn` when it
  exists as a regular file and is not one of the generator's own config files."
  [site-root]
  (let [gen-files (generator-deps-files)
        bb-file   (fs/normalize (fs/path site-root "bb.edn"))
        deps-file (fs/normalize (fs/path site-root "deps.edn"))]
    (cond
      (and (fs/regular-file? bb-file)
           (not (contains? gen-files (str bb-file))))
      bb-file

      (and (fs/regular-file? deps-file)
           (not (contains? gen-files (str deps-file))))
      deps-file

      :else nil)))

(defn- normalize-site-dep-coord
  "Resolve any relative `:local/root` (and optional `:deps/root` paired with
  `:local/root`) against `site-root` so `babashka.deps/add-deps` finds the local
  dependency regardless of the process working directory."
  [site-root coord]
  (if-not (map? coord)
    coord
    (let [lr (:local/root coord)
          dr (:deps/root coord)]
      (if (and (string? lr) (not (str/blank? lr)))
        (let [lp     (fs/path lr)
              base   (if (fs/relative? lp)
                       (fs/path site-root lp)
                       (fs/absolutize lp))
              merged (if (and (string? dr) (not (str/blank? dr)))
                       (fs/path base dr)
                       base)]
          (-> coord
              (dissoc :deps/root)
              (assoc :local/root (str (fs/normalize merged)))))
        coord))))

(defn- add-jvm-local-roots!
  "Fallback for traditional JVM Clojure (`clj`) when `babashka.deps` is absent:
  add `:paths` (default `[\"src\" \"resources\"]`) of any `:local/root` entries
  in `norm-deps` to the dynamic classpath."
  [deps-file norm-deps]
  (doseq [[lib coord] norm-deps
          :let [lr (when (map? coord) (:local/root coord))]
          :when (and (string? lr) (not (str/blank? lr)))]
    (let [root (fs/normalize (fs/absolutize lr))]
      (if-not (fs/directory? root)
        (throw (ex-info (str "Local lib " lib " not found: " root)
                        {:lib lib :coord coord :file (str deps-file)}))
        (let [sub-deps (fs/path root "deps.edn")
              sub-map  (when (fs/regular-file? sub-deps)
                         (edn/read-string (slurp (fs/file sub-deps))))
              ps       (if (and (map? sub-map)
                                (sequential? (:paths sub-map))
                                (every? string? (:paths sub-map)))
                         (:paths sub-map)
                         ["src" "resources"])]
          (doseq [rel ps
                  :let [clean (str/trim rel)]
                  :when (not (str/blank? clean))
                  :let [d (fs/normalize (fs/path root clean))]
                  :when (fs/directory? d)]
            (add-classpath-once! d)))))))

(defn- ensure-site-deps!
  "When `<site-dir>` has its own `bb.edn` (preferred) or `deps.edn` distinct
  from `clogem-press/bb.edn` — the standard `cd <site-dir> && bb --config
  /path/to/clogem-press/bb.edn <task>` workflow — resolve its `:paths` and
  `:deps` once per process before loading `:ns` plugins."
  [cfg]
  (let [base      (if (some-> (:clogem/site-dir cfg) u/blank->nil)
                    (config/site-dir cfg)
                    (fs/path "."))
        site-root (fs/normalize (fs/absolutize base))]
    (when-let [deps-file (find-site-deps-file site-root)]
      (let [file-label (str deps-file)
            parsed     (try
                         (edn/read-string (slurp (fs/file deps-file)))
                         (catch Exception e
                           (diag/error! file-label
                                        (str "could not parse " deps-file ": " (ex-message e)))
                           ::bad))]
        (cond
          (= ::bad parsed)
          nil

          (not (map? parsed))
          (diag/error! file-label
                       (str deps-file " must contain an EDN map, got " (pr-str parsed) "."))

          :else
          (let [raw-paths (:paths parsed)
                raw-deps  (:deps parsed)]
            (when (some? raw-paths)
              (if-not (and (sequential? raw-paths)
                           (every? #(and (string? %) (not (str/blank? %))) raw-paths))
                (diag/error! file-label
                             (str ":paths in " deps-file
                                  " must be a vector of non-blank directory strings."))
                (doseq [rel raw-paths
                        :let [rp     (fs/path (str/trim rel))
                              target (fs/normalize (if (fs/relative? rp)
                                                     (fs/path site-root rp)
                                                     (fs/absolutize rp)))]
                        :when (fs/directory? target)]
                  (add-classpath-once! target))))
            (when (some? raw-deps)
              (if-not (and (map? raw-deps)
                           (every? (fn [[k v]] (and (symbol? k) (map? v))) raw-deps))
                (diag/error! file-label
                             (str ":deps in " deps-file
                                  " must be a map of `{lib-symbol coord-map}`."))
                (when (seq raw-deps)
                  (let [norm-deps (into {}
                                        (map (fn [[k v]] [k (normalize-site-dep-coord site-root v)]))
                                        raw-deps)
                        deps-spec (cond-> {:deps norm-deps}
                                    (map? (:mvn/repos parsed))
                                    (assoc :mvn/repos (:mvn/repos parsed))
                                    (keyword? (:deps-resolver parsed))
                                    (assoc :deps-resolver (:deps-resolver parsed)))
                        cache-key [(str site-root) deps-spec]]
                    (when-not (contains? @added-site-deps cache-key)
                      (try
                        (if (System/getProperty "babashka.version")
                          (let [add-deps! (requiring-resolve 'babashka.deps/add-deps)]
                            (add-deps! deps-spec))
                          (add-jvm-local-roots! deps-file norm-deps))
                        (swap! added-site-deps conj cache-key)
                        (catch Exception e
                          (diag/error! file-label
                                       (str "failed to resolve `:deps` in " deps-file " — "
                                            (or (ex-message e) (.getName (class e))))
                                       (str "Check the plugin coordinates (`:git/url`, `:git/sha`, "
                                            "`:deps/root`, or `:local/root`) in " deps-file ".")))))))))))))))

(defn- unwrap-symbol
  "Accept a symbol `foo.bar` in EDN or Clojure maps; also unwrap `(quote foo.bar)`
  if an author wrote `'foo.bar` inside `site.edn`."
  [x]
  (cond
    (symbol? x) x
    (and (seq? x) (= 2 (count x)) (= 'quote (first x)) (symbol? (second x))) (second x)
    :else nil))

(defn- read-ns-sym-from-file
  "Read the `(ns foo.bar ...)` symbol declared by Clojure file `f`, or nil."
  [f]
  (try
    (with-open [rdr (java.io.PushbackReader. (io/reader (fs/file f)))]
      (loop []
        (let [form (edn/read {:eof ::eof :readers default-data-readers} rdr)]
          (cond
            (= ::eof form) nil
            (and (seq? form) (= 'ns (first form)) (symbol? (second form))) (second form)
            :else (recur)))))
    (catch Exception _ nil)))

(defn- parse-ns-target
  "Split `sym` (`foo.bar` or `foo.bar/my-plugin`) into `[ns-sym var-sym]`."
  [sym]
  (if-let [ns-part (namespace sym)]
    [(symbol ns-part) (symbol (name sym))]
    [sym 'plugin]))

(defn- add-plugin-dir-paths!
  "Read `<dir>/deps.edn` `:paths` (defaulting to `[\"src\" \"resources\"]`) and
  add each existing safe subdirectory of `dir` to Babashka's classpath.
  Returns the vector of resolved source/resource directories added."
  [cfg-file idx dir]
  (let [root      (fs/normalize (fs/absolutize dir))
        deps-file (fs/path root "deps.edn")
        deps-map  (when (fs/regular-file? deps-file)
                    (try
                      (let [m (edn/read-string (slurp (fs/file deps-file)))]
                        (if (map? m)
                          m
                          (do (diag/error! cfg-file
                                           (str ":plugins [" idx "]: " deps-file " must contain an EDN map."))
                              nil)))
                      (catch Exception e
                        (diag/error! cfg-file
                                     (str ":plugins [" idx "]: could not parse " deps-file ": " (ex-message e)))
                        ::bad)))
        rel-paths (if (= ::bad deps-map)
                    nil
                    (let [ps (:paths deps-map ["src" "resources"])]
                      (if (and (sequential? ps) (every? string? ps))
                        ps
                        (do (diag/error! cfg-file
                                         (str ":plugins [" idx "]: :paths in " deps-file
                                              " must be a vector of relative directory strings."))
                            nil))))]
    (when rel-paths
      (reduce (fn [acc rel]
                (let [clean (str/replace (str/trim rel) #"^/+|/+$" "")]
                  (if (or (str/blank? clean) (not (valid-rel-path? clean)))
                    (do (diag/error! cfg-file
                                     (str ":plugins [" idx "]: unsafe :paths entry " (pr-str rel)
                                          " in " deps-file "."))
                        acc)
                    (let [sub (fs/normalize (fs/absolutize (fs/path root clean)))]
                      (if (and (str/starts-with? (str sub) (str root java.io.File/separator))
                               (fs/directory? sub {:nofollow-links true}))
                        (do (add-classpath-once! sub)
                            (conj acc sub))
                        acc)))))
              []
              rel-paths))))

(defn- add-file-ancestors-to-classpath!
  "When `.clj` file `f` sits inside `.../src/...`, add that `src/` directory
  and sibling `resources/` (or `<plugin-root>/deps.edn` `:paths`) to classpath
  so `(io/resource ...)` works identically to Git/Maven dependency loading."
  [cfg-file idx f]
  (loop [cur (fs/parent (fs/normalize (fs/absolutize f)))]
    (when cur
      (if (= "src" (str (fs/file-name cur)))
        (let [plugin-root (fs/parent cur)]
          (if (and plugin-root (fs/regular-file? (fs/path plugin-root "deps.edn")))
            (add-plugin-dir-paths! cfg-file idx plugin-root)
            (do (add-classpath-once! cur)
                (when-let [res-dir (and plugin-root (fs/path plugin-root "resources"))]
                  (when (fs/directory? res-dir {:nofollow-links true})
                    (add-classpath-once! res-dir))))))
        (recur (fs/parent cur))))))

(defn- discover-clj-files
  [dir]
  (let [src-dir (fs/path dir "src")
        scan-root (if (fs/directory? src-dir {:nofollow-links true}) src-dir dir)]
    (->> (concat (fs/glob scan-root "**.clj")
                 (fs/glob scan-root "**.cljc"))
         (filter #(fs/regular-file? % {:nofollow-links true}))
         (sort-by str)
         vec)))

(defn- resolve-var-from-ns!
  [cfg-file idx ns-sym var-sym hint & [reload?]]
  (try
    (cond
      reload?                 (require ns-sym :reload)
      (nil? (find-ns ns-sym)) (require ns-sym))
    (if-let [v (ns-resolve ns-sym var-sym)]
      v
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: namespace `" ns-sym "` does not define public var `" var-sym "`.")
                       "Define `(def plugin {...})` or `(defn plugin [] {...})` in the plugin namespace.")
          nil))
    (catch Exception e
      (diag/error! cfg-file
                   (str ":plugins [" idx "]: could not load plugin namespace `" ns-sym "` — " (ex-message e))
                   hint)
      nil)))

(defn- load-entry-var!
  [cfg cfg-file idx {:keys [path] :as entry}]
  (let [raw-ns  (:ns entry)
        ns-sym* (when (some? raw-ns) (unwrap-symbol raw-ns))]
    (cond
      (and (some? raw-ns) (nil? ns-sym*))
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: :ns is " (pr-str raw-ns)
                            ", expected a namespace symbol such as `clogem-plugin.tabs`.")
                       "In site.edn, write symbols unquoted: `{:ns clogem-plugin.tabs}`.")
          nil)

      (some? path)
      (if-not (and (string? path) (not (str/blank? path)))
        (do (diag/error! cfg-file
                         (str ":plugins [" idx "]: :path is " (pr-str path)
                              ", expected a non-blank relative or local path string."))
            nil)
        (let [base   (if (:clogem/site-dir cfg) (config/site-dir cfg) (fs/path "."))
              target (fs/normalize (fs/absolutize (fs/path base path)))]
          (cond
            (not (fs/exists? target))
            (do (diag/error! cfg-file
                             (str ":plugins [" idx "]: plugin :path " (pr-str path)
                                  " does not exist (checked " target ").")
                             "Point :path at a plugin directory (with deps.edn or src/) or a .clj source file.")
                nil)

            (fs/directory? target)
            (when (some? (add-plugin-dir-paths! cfg-file idx target))
              (let [reload? (boolean (:clogem/dev? cfg))]
                (if ns-sym*
                  (let [[t-ns t-var] (parse-ns-target ns-sym*)]
                    (resolve-var-from-ns! cfg-file idx t-ns t-var
                                          (str "Ensure `" t-ns "` matches a file under " target "/src.")
                                          reload?))
                  (let [files (discover-clj-files target)
                        nses  (vec (distinct (keep read-ns-sym-from-file files)))]
                    (cond
                      (empty? nses)
                      (do (diag/error! cfg-file
                                       (str ":plugins [" idx "]: no Clojure namespace found under " target ".")
                                       "Place plugin source under `<dir>/src/<ns>.clj` or pass `:ns` explicitly.")
                          nil)

                      (= 1 (count nses))
                      (resolve-var-from-ns! cfg-file idx (first nses) 'plugin
                                            (str "Check syntax and `(ns ...)` in " (first files) ".")
                                            reload?)

                      :else
                      (let [candidates (reduce (fn [acc n]
                                                 (try
                                                   (if reload? (require n :reload) (require n))
                                                   (if-let [v (ns-resolve n 'plugin)]
                                                     (conj acc [n v])
                                                     acc)
                                                   (catch Exception _ acc)))
                                               []
                                               nses)]
                      (cond
                        (= 1 (count candidates))
                        (second (first candidates))

                        (empty? candidates)
                        (do (diag/error! cfg-file
                                         (str ":plugins [" idx "]: none of the namespaces in " target
                                              " (" (str/join ", " nses) ") defines `plugin`.")
                                         "Specify `:ns your.plugin.ns` or define `plugin` in the entry namespace.")
                            nil)

                        :else
                        (do (diag/error! cfg-file
                                         (str ":plugins [" idx "]: multiple namespaces in " target
                                              " define `plugin` (" (str/join ", " (map first candidates)) ").")
                                         "Add `:ns <chosen-namespace>` to disambiguate.")
                            nil))))))))

            (fs/regular-file? target)
            (do (add-file-ancestors-to-classpath! cfg-file idx target)
                (try
                  (let [declared-ns (read-ns-sym-from-file target)
                        _           (load-file (str target))
                        [t-ns t-var] (if ns-sym*
                                       (parse-ns-target ns-sym*)
                                       [declared-ns 'plugin])]
                    (if-not t-ns
                      (do (diag/error! cfg-file
                                       (str ":plugins [" idx "]: " target " has no `(ns ...)` declaration.")
                                       "Add an `(ns ...)` form at the top of the plugin file.")
                          nil)
                      (if-let [v (ns-resolve t-ns t-var)]
                        v
                        (do (diag/error! cfg-file
                                         (str ":plugins [" idx "]: `" t-ns "` (" target ") does not define `" t-var "`.")
                                         "Define `(def plugin {...})` or `(defn plugin [] {...})`.")
                            nil))))
                  (catch Exception e
                    (diag/error! cfg-file
                                 (str ":plugins [" idx "]: failed to load " target " — " (ex-message e)))
                    nil)))

            :else
            (do (diag/error! cfg-file
                             (str ":plugins [" idx "]: :path " target " is neither a directory nor a regular file."))
                nil))))

      ns-sym*
      (let [[t-ns t-var] (parse-ns-target ns-sym*)]
        (resolve-var-from-ns! cfg-file idx t-ns t-var
                              (str "Add the plugin dependency to bb.edn `:deps` (e.g. via `:git/tag` + `:git/sha` "
                                   "or `:local/root`), or load it via `:path \"relative/path\"` in site.edn.")))

      :else
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: plugin entry must specify `:ns` or `:path`, got " (pr-str entry) "."))
          nil))))

(defn- realize-descriptor!
  [cfg-file idx plugin-var user-opts]
  (try
    (let [raw @plugin-var
          d   (if (fn? raw)
                (try
                  (raw)
                  (catch clojure.lang.ArityException _
                    (raw user-opts)))
                raw)]
      (if (map? d)
        d
        (do (diag/error! cfg-file
                         (str ":plugins [" idx "]: plugin var `" (symbol plugin-var)
                              "` must evaluate to a descriptor map (or 0-arg fn returning one), got "
                              (pr-str (class d)) "."))
            nil)))
    (catch Exception e
      (diag/error! cfg-file
                   (str ":plugins [" idx "]: error initializing `" (symbol plugin-var) "` — " (ex-message e)))
      nil)))

;; ---------------------------------------------------------------------------
;; Descriptor, version & `:opts` validation

(def ^:private allowed-entry-keys
  #{:ns :path :opts :enabled})

(def ^:private allowed-descriptor-keys
  #{:id :name :version :description :api-version :min-clogem-version
    :default-opts :validate-opts
    :assets :styles :scripts :head
    :containers :code-fences :ast-renderers :page-transform})

(defn- report-opt-issues!
  [cfg-file plugin-id issues]
  (reduce
   (fn [had-error? issue]
     (cond
       (nil? issue)
       had-error?

       (string? issue)
       (do (diag/error! cfg-file (str "plugin " plugin-id ": " issue))
           true)

       (map? issue)
       (let [lvl  (or (:level issue) :error)
             msg  (str "plugin " plugin-id ": " (:message issue))
             hint (:hint issue)]
         (case lvl
           (:warning :warn) (do (diag/warn! cfg-file msg hint) had-error?)
           :info            (do (diag/info! cfg-file msg hint) had-error?)
           (do (diag/error! cfg-file msg hint) true)))

       :else
       (do (diag/error! cfg-file (str "plugin " plugin-id ": invalid option diagnostic " (pr-str issue)))
           true)))
   false
   issues))

(defn- resolve-hook-map!
  [cfg-file plugin-id hook-key raw-hook merged-opts]
  (when (some? raw-hook)
    (let [m (try
              (if (fn? raw-hook) (raw-hook merged-opts) raw-hook)
              (catch Exception e
                (diag/error! cfg-file
                             (str "plugin " plugin-id ": " hook-key " initializer failed — " (ex-message e)))
                ::bad))]
      (cond
        (= ::bad m) ::bad
        (nil? m)    {}
        (and (map? m)
             (every? (fn [[k v]]
                       (and (or (string? k) (keyword? k))
                            (not (str/blank? (name k)))
                            (fn? v)))
                     m))
        m
        :else
        (do (diag/error! cfg-file
                         (str "plugin " plugin-id ": " hook-key
                              " must be a map of {name handler-fn} (or `(fn [opts] ...)` returning one)."))
            ::bad)))))

(defn- validate-and-compile-plugin!
  [cfg cfg-file idx seen-slugs user-opts desc]
  (let [id   (:id desc)
        slug (when (keyword? id) (plugin-slug id))]
    (cond
      (not (keyword? id))
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: plugin descriptor is missing required keyword `:id` (got "
                            (pr-str id) ")."))
          nil)

      (nil? slug)
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: plugin `:id` " (pr-str id)
                            " must normalize to a lowercase slug matching `^[a-z0-9][a-z0-9-]*$`.")
                       "Use lowercase letters, digits, and hyphens, e.g. `:tabs` or `:cloyez/tabs`.")
          nil)

      (contains? seen-slugs slug)
      (do (diag/error! cfg-file
                       (str ":plugins [" idx "]: duplicate plugin `" id "` (slug `" slug
                            "` already registered by :plugins [" (get seen-slugs slug) "]).")
                       "Keep each plugin listed once in `:plugins`, or set `:enabled false` on one entry.")
          nil)

      (not= api-version (:api-version desc))
      (let [v (:api-version desc)]
        (diag/error! cfg-file
                     (str "plugin " id ": unsupported `:api-version` " (pr-str v)
                          " (this clogem-press release supports Plugin API v" api-version ").")
                     (if (and (integer? v) (> v api-version))
                       (str "Upgrade clogem-press to a release supporting Plugin API v" v ".")
                       "Update the plugin to target `:api-version 1`."))
        nil)

      :else
      (let [unknown-ks (remove allowed-descriptor-keys (keys desc))
            _          (doseq [k unknown-ks]
                         (diag/warn! cfg-file
                                     (str "plugin " id ": unknown descriptor key " (pr-str k) "; ignored.")))
            floor      (:min-clogem-version desc)
            have-ver   (or (when-let [v (:clogem/version cfg)] (u/blank->nil (str v)))
                           (config/generator-version))
            floor-ok?  (cond
                         (nil? floor) true
                         (not (and (string? floor) (re-matches u/version-re floor)))
                         (do (diag/error! cfg-file
                                          (str "plugin " id ": `:min-clogem-version` is " (pr-str floor)
                                               ", expected a \"MAJOR.MINOR.PATCH\" string."))
                             false)
                         (not (u/version>= have-ver floor))
                         (do (diag/error! cfg-file
                                          (str "plugin " id " requires clogem-press >= " floor
                                               ", but this generator is " have-ver ".")
                                          "Bump the clogem-press `ref:` pin or downgrade the plugin.")
                             false)
                         :else true)
            def-opts   (:default-opts desc)
            defs-ok?   (if (or (nil? def-opts) (map? def-opts))
                         true
                         (do (diag/error! cfg-file
                                          (str "plugin " id ": `:default-opts` must be a map, got "
                                               (pr-str def-opts) "."))
                             false))]
        (when (and floor-ok? defs-ok?)
          (let [merged-opts (merge (or def-opts {}) user-opts)
                vfn         (:validate-opts desc)
                opt-err?    (when vfn
                              (if-not (fn? vfn)
                                (do (diag/error! cfg-file
                                                 (str "plugin " id ": `:validate-opts` must be a function."))
                                    true)
                                (try
                                  (let [issues (vfn merged-opts)]
                                    (when (seq issues)
                                      (report-opt-issues! cfg-file id issues)))
                                  (catch Exception e
                                    (diag/error! cfg-file
                                                 (str "plugin " id ": `:validate-opts` threw an exception — "
                                                      (ex-message e)))
                                    true))))]
            (when-not opt-err?
              (let [containers-map (resolve-hook-map! cfg-file id :containers (:containers desc) merged-opts)
                    fences-map     (resolve-hook-map! cfg-file id :code-fences (:code-fences desc) merged-opts)
                    ast-raw        (:ast-renderers desc)
                    ast-map        (when (some? ast-raw)
                                     (try
                                       (let [m (if (fn? ast-raw) (ast-raw merged-opts) ast-raw)]
                                         (if (and (map? m) (every? (fn [[k v]] (and (keyword? k) (fn? v))) m))
                                           m
                                           (do (diag/error! cfg-file
                                                            (str "plugin " id ": `:ast-renderers` must map keyword "
                                                                 "AST node types to `(fn [next-renderer env] ...)`."))
                                               ::bad)))
                                       (catch Exception e
                                         (diag/error! cfg-file
                                                      (str "plugin " id ": `:ast-renderers` initializer failed — "
                                                           (ex-message e)))
                                         ::bad)))
                    pt-fn          (:page-transform desc)
                    pt-ok?         (or (nil? pt-fn)
                                       (fn? pt-fn)
                                       (do (diag/error! cfg-file
                                                        (str "plugin " id ": `:page-transform` must be a function."))
                                           false))]
                (when (and (not= ::bad containers-map)
                           (not= ::bad fences-map)
                           (not= ::bad ast-map)
                           pt-ok?)
                  {:id             id
                   :slug           slug
                   :idx            idx
                   :descriptor     desc
                   :opts           merged-opts
                   :cache-dir      (str (plugin-cache-dir cfg slug))
                   :static-assets  (when (seq (:assets desc))
                                     (mapv #(normalize-asset-spec slug %) (:assets desc)))
                   :static-styles  (when (seq (:styles desc))
                                     (mapv #(normalize-style-spec slug %) (:styles desc)))
                   :static-scripts (when (seq (:scripts desc))
                                     (mapv #(normalize-script-spec slug %) (:scripts desc)))
                   :static-head    (vec (remove nil? (:head desc)))
                   :containers     (or containers-map {})
                   :code-fences    (or fences-map {})
                   :ast-renderers  (or ast-map {})
                   :page-transform pt-fn})))))))))

(defn empty-registry
  "An empty plugin registry with zero overhead."
  []
  {:plugins         []
   :by-slug         {}
   :containers      {}
   :code-fences     {}
   :claimed-fences  #{}
   :ast-renderers   []
   :page-transforms []})

(defn load-plugins
  "Load, validate, and index every enabled entry in `(:plugins cfg)`.
  Reports diagnostics through `clogem.diag` (so `bb doctor` and `bb build`
  share one pre-build gate) and returns a compiled plugin registry."
  [cfg]
  (let [raw-entries (:plugins cfg)
        cfg-file    (:clogem/config-file cfg)]
    (cond
      (nil? raw-entries)
      (empty-registry)

      (not (vector? raw-entries))
      (do (diag/error! cfg-file
                       (str ":plugins is " (pr-str raw-entries)
                            ", but it must be a vector of plugin maps, e.g. `[{:ns clogem-plugin.tabs}]`."))
          (empty-registry))

      (empty? raw-entries)
      (empty-registry)

      :else
      (let [_ (when (some (fn [entry]
                            (and (map? entry)
                                 (true? (get entry :enabled true))
                                 (some? (:ns entry))))
                          raw-entries)
                (ensure-site-deps! cfg))
            loaded
            (:plugins
             (reduce-kv
              (fn [{:keys [seen] :as st} idx entry]
                (if-not (map? entry)
                  (do (diag/error! cfg-file
                                   (str ":plugins [" idx "] is " (pr-str entry) ", expected a map."))
                      st)
                  (let [enabled (get entry :enabled true)]
                    (cond
                      (not (boolean? enabled))
                      (do (diag/error! cfg-file
                                       (str ":plugins [" idx "] :enabled is " (pr-str enabled)
                                            ", but it must be true or false."))
                          st)

                      (false? enabled)
                      st

                      :else
                      (do
                        (doseq [k (remove allowed-entry-keys (keys entry))]
                          (diag/warn! cfg-file
                                      (str ":plugins [" idx "] has unknown key " (pr-str k)
                                           " (supported keys: :ns, :path, :opts, :enabled).")))
                        (let [raw-opts (:opts entry)
                              opts-ok? (or (nil? raw-opts) (map? raw-opts))
                              _        (when-not opts-ok?
                                         (diag/error! cfg-file
                                                      (str ":plugins [" idx "] :opts is " (pr-str raw-opts)
                                                           ", expected a map.")))
                              u-opts   (if opts-ok? (or raw-opts {}) {})]
                          (if-let [pvar (and opts-ok? (load-entry-var! cfg cfg-file idx entry))]
                            (if-let [desc (realize-descriptor! cfg-file idx pvar u-opts)]
                              (if-let [compiled (validate-and-compile-plugin! cfg cfg-file idx seen u-opts desc)]
                                {:seen    (assoc seen (:slug compiled) idx)
                                 :plugins (conj (:plugins st) compiled)}
                                st)
                              st)
                            st)))))))
              {:seen {} :plugins []}
              raw-entries))

            containers-idx
            (reduce (fn [acc p]
                      (reduce-kv
                       (fn [m k handler-fn]
                         (let [lc (u/lower (name k))]
                           (if (contains? m lc)
                             (do (diag/warn! cfg-file
                                             (str "plugin " (:id p) " also declares container `" lc
                                                  "`, already claimed by plugin `"
                                                  (get-in m [lc :plugin-id]) "`; first plugin wins."))
                                 m)
                             (assoc m lc {:plugin-id (:id p)
                                          :slug      (:slug p)
                                          :opts      (:opts p)
                                          :cache-dir (:cache-dir p)
                                          :handler   handler-fn}))))
                       acc
                       (:containers p)))
                    {}
                    loaded)

            fences-idx
            (reduce (fn [acc p]
                      (reduce-kv
                       (fn [m k handler-fn]
                         (let [lc (u/lower (str/trim (name k)))]
                           (if (contains? m lc)
                             (do (diag/warn! cfg-file
                                             (str "plugin " (:id p) " also declares code fence `" lc
                                                  "`, already claimed by plugin `"
                                                  (get-in m [lc :plugin-id]) "`; first plugin wins."))
                                 m)
                             (assoc m lc {:plugin-id (:id p)
                                          :slug      (:slug p)
                                          :opts      (:opts p)
                                          :cache-dir (:cache-dir p)
                                          :handler   handler-fn}))))
                       acc
                       (:code-fences p)))
                    {}
                    loaded)

            ast-list
            (vec (for [p loaded
                       :when (seq (:ast-renderers p))]
                   {:plugin-id (:id p)
                    :slug      (:slug p)
                    :opts      (:opts p)
                    :cache-dir (:cache-dir p)
                    :renderers (:ast-renderers p)}))

            pt-list
            (vec (for [p loaded
                       :when (:page-transform p)]
                   {:plugin-id (:id p)
                    :slug      (:slug p)
                    :opts      (:opts p)
                    :cache-dir (:cache-dir p)
                    :handler   (:page-transform p)}))]
        {:plugins         loaded
         :by-slug         (into {} (map (fn [p] [(:slug p) p])) loaded)
         :containers      containers-idx
         :code-fences     fences-idx
         :claimed-fences  (set (keys fences-idx))
         :ast-renderers   ast-list
         :page-transforms pt-list}))))

(defn registry-of
  "Return a compiled registry from `reg-or-cfg` (accepts either a registry map
  directly, a `cfg` map carrying `:clogem/plugins`, or nil)."
  [reg-or-cfg]
  (cond
    (nil? reg-or-cfg)                      (empty-registry)
    (contains? reg-or-cfg :claimed-fences) reg-or-cfg
    (:clogem/plugins reg-or-cfg)           (:clogem/plugins reg-or-cfg)
    :else                                  (empty-registry)))

(defn active?
  "True when `reg-or-cfg` has at least one enabled, loaded plugin."
  [reg-or-cfg]
  (boolean (seq (:plugins (registry-of reg-or-cfg)))))

(defn ensure-loaded
  "Ensure `(:plugins cfg)` has been loaded and validated into `:clogem/plugins`
  (and `:clogem/claimed-fences` when any code fences are claimed). Zero-cost
  no-op returning `cfg` unchanged when `(:plugins cfg)` is nil/empty or
  `:clogem/plugins` is already attached."
  [cfg]
  (cond
    (nil? cfg) cfg
    (contains? cfg :clogem/plugins) cfg
    (let [p (:plugins cfg)]
      (or (nil? p) (and (vector? p) (empty? p))))
    cfg
    :else
    (let [reg     (load-plugins cfg)
          claimed (or (:claimed-fences reg) #{})]
      (cond-> (assoc cfg :clogem/plugins reg)
        (seq claimed) (assoc :clogem/claimed-fences claimed)))))

(defn watch-paths
  "Return `{:dirs [Path ...] :files [Path ...]}` of local `:path` plugin
  directories and source files for `bb dev` hot-rebuild watching. Safe no-op
  returning `{:dirs [] :files []}` when no `:path` plugins are configured."
  [cfg]
  (let [entries (:plugins cfg)]
    (if-not (sequential? entries)
      {:dirs [] :files []}
      (let [base  (if (:clogem/site-dir cfg) (config/site-dir cfg) (fs/path "."))
            out-d (when (:clogem/site-dir cfg)
                    (str (fs/normalize (fs/absolutize (config/out-dir cfg)))))
            skip? (fn [p]
                    (let [s  (str p)
                          lc (u/lower s)]
                      (or (some #(= ".git" (u/lower (str %))) (fs/components p))
                          (and out-d
                               (let [olc (u/lower out-d)]
                                 (or (= lc olc)
                                     (str/starts-with? lc (str olc java.io.File/separator))))))))]
        (reduce
         (fn [acc entry]
           (let [raw (when (and (map? entry) (not (false? (:enabled entry))))
                       (:path entry))]
             (if-not (and (string? raw) (not (str/blank? raw)))
               acc
               (let [target (fs/normalize (fs/absolutize (fs/path base raw)))]
                 (if (skip? target)
                   acc
                   (let [lc    (u/lower (str target))
                         file? (or (fs/regular-file? target)
                                   (and (not (fs/exists? target))
                                        (or (str/ends-with? lc ".clj")
                                            (str/ends-with? lc ".cljc"))))]
                     (if file?
                       (let [res-dir (loop [cur (fs/parent target)]
                                       (when cur
                                         (if (= "src" (str (fs/file-name cur)))
                                           (when-let [r (some-> (fs/parent cur) (fs/path "resources"))]
                                             (when (fs/directory? r {:nofollow-links true}) r))
                                           (recur (fs/parent cur)))))]
                         (cond-> (update acc :files conj target)
                           (and res-dir (not (skip? res-dir)))
                           (update :dirs conj (fs/normalize (fs/absolutize res-dir)))))
                       (update acc :dirs conj target))))))))
         {:dirs [] :files []}
         entries)))))

;; ---------------------------------------------------------------------------
;; Hook dispatchers

(defn claimed-fences
  "Set of lower-cased code fence language names claimed by active plugins
  (e.g. `#{\"mermaid\" \"flowchart\" \"sequence\"}`), so Chroma syntax
  highlighting skips them during pre-warming and rendering."
  [reg-or-cfg]
  (or (:claimed-fences (registry-of reg-or-cfg)) #{}))

(defn claimed-containers
  "Set of lower-cased `::: <name>` container names claimed by active plugins."
  [reg-or-cfg]
  (set (keys (:containers (registry-of reg-or-cfg)))))

(defn container?
  "True when an active plugin claims container `nm` (case-insensitive)."
  [reg-or-cfg nm]
  (contains? (:containers (registry-of reg-or-cfg)) (u/lower (str nm))))

(defn code-fence?
  "True when an active plugin claims code fence `lang` (case-insensitive)."
  [reg-or-cfg lang]
  (when-let [s (u/blank->nil (str/trim (str lang)))]
    (contains? (:code-fences (registry-of reg-or-cfg)) (u/lower s))))

(defn- emit-hook-return!
  [slug ret]
  (when (map? ret)
    (emit! slug (select-keys ret [:assets :styles :scripts :head]))))

(defn commonmark-safe-html
  "Ensure an HTML block string returned by a `:containers` pre-pass hook contains
  no physical blank lines (`^[ \\t]*$`), which would prematurely terminate a
  CommonMark Type 6 HTML block during `nextjournal.markdown/parse`:
    1. Newlines inside HTML tag attributes (`data-foo=\"a\\n\\nb\"`) and inside
       `<pre>` / `<textarea>` elements are encoded as `&#10;` (decoded back to
       exact `\\n` by the HTML5 parser in both `getAttribute` and `textContent`).
    2. Remaining blank lines outside `<pre>` / `<textarea>` are collapsed."
  [^String html]
  (if-not (re-find #"\r?\n[ \t]*\r?\n" (str html))
    (str html)
    (let [s   (str/replace (str html) "\r\n" "\n")
          len (.length s)
          sb  (StringBuilder. len)]
      (loop [i 0 in-tag? false quote-ch nil pre-depth 0]
        (if (>= i len)
          (->> (str/split (.toString sb) #"\n" -1)
               (remove #(str/blank? %))
               (str/join "\n"))
          (let [ch (.charAt s i)]
            (cond
              ;; Inside a quoted HTML attribute value
              quote-ch
              (do (if (= ch \newline)
                    (.append sb "&#10;")
                    (.append sb ch))
                  (recur (inc i) in-tag? (if (= ch quote-ch) nil quote-ch) pre-depth))

              ;; Inside an HTML tag `<...>`
              in-tag?
              (do (.append sb ch)
                  (cond
                    (or (= ch \") (= ch \'))
                    (recur (inc i) true ch pre-depth)

                    (= ch \>)
                    (recur (inc i) false nil pre-depth)

                    :else
                    (recur (inc i) true nil pre-depth)))

              ;; Opening `<` outside a tag
              (= ch \<)
              (let [rem-s (subs s i (min len (+ i 12)))
                    lc    (u/lower rem-s)
                    next-pre (cond
                               (or (str/starts-with? lc "<pre>")
                                   (str/starts-with? lc "<pre ")
                                   (str/starts-with? lc "<textarea>")
                                   (str/starts-with? lc "<textarea "))
                               (inc pre-depth)

                               (or (str/starts-with? lc "</pre>")
                                   (str/starts-with? lc "</textarea>"))
                               (max 0 (dec pre-depth))

                               :else pre-depth)]
                (.append sb ch)
                (recur (inc i) true nil next-pre))

              ;; Newline inside `<pre>` or `<textarea>`
              (and (= ch \newline) (pos? pre-depth))
              (do (.append sb "&#10;")
                  (recur (inc i) false nil pre-depth))

              :else
              (do (.append sb ch)
                  (recur (inc i) false nil pre-depth)))))))))

(defn dispatch-container
  "Invoke the registered plugin container handler for `name` (case-insensitive),
  returning the rendered HTML string, or nil when no plugin claims `name`.

  `:body` is normalized to a newline-joined string (and `:body-lines` provides
  the vector of lines). `:render-markdown` preserves the active
  `*page-collector*` so nested code fences or containers inside a tab/panel
  also register their per-page assets."
  [reg-or-cfg cfg {:keys [name args body indent ctx render-markdown versions-map]}]
  (let [reg (registry-of reg-or-cfg)
        lc  (u/lower (str name))]
    (when-let [{:keys [slug opts cache-dir handler]} (get-in reg [:containers lc])]
      (let [body-lines (cond
                         (vector? body)     body
                         (sequential? body) (vec body)
                         (nil? body)        []
                         :else              (vec (str/split (str body) #"\r?\n" -1)))
            body-str   (if (string? body) body (str/join "\n" body-lines))
            url-fn     (fn [rel] (asset-url cfg slug rel versions-map))
            md-fn      (or render-markdown identity)
            ret        (handler {:cfg             cfg
                                 :name            (str name)
                                 :args            (some-> args str)
                                 :body            body-str
                                 :body-lines      body-lines
                                 :indent          (str (or indent ""))
                                 :ctx             ctx
                                 :opts            opts
                                 :cache-dir       cache-dir
                                 :asset-url       url-fn
                                 :render-markdown md-fn})]
        (cond
          (string? ret) (commonmark-safe-html ret)
          (and (map? ret) (contains? ret :html))
          (do (emit-hook-return! slug ret)
              (commonmark-safe-html (str (:html ret))))
          (nil? ret) ""
          :else
          (throw (ex-info (str "clogem-press: plugin " slug ": container `" name
                               "` must return an HTML string or {:html \"...\" ...}, got " (pr-str ret))
                          {:babashka/exit 1 :clogem/plugin-error slug})))))))

(defn dispatch-code-fence
  "Invoke the registered plugin code-fence handler for `lang`
  (case-insensitive, first registered plugin wins). Returns hiccup when handled,
  or nil when no plugin claims `lang`."
  [reg-or-cfg cfg {:keys [lang code info node page-ctx versions-map]}]
  (let [reg (registry-of reg-or-cfg)
        lc  (some-> lang str str/trim u/lower)]
    (when-let [{:keys [slug opts cache-dir handler]} (and (seq lc) (get-in reg [:code-fences lc]))]
      (let [url-fn (fn [rel] (asset-url cfg slug rel versions-map))
            ret    (handler {:cfg       cfg
                             :lang      lc
                             :code      (str code)
                             :info      (str info)
                             :node      node
                             :page-ctx  page-ctx
                             :opts      opts
                             :cache-dir cache-dir
                             :asset-url url-fn})]
        (if (and (map? ret) (contains? ret :hiccup))
          (do (emit-hook-return! slug ret)
              (:hiccup ret))
          ret)))))

(defn compose-ast-renderers
  "Wrap `base-renderers` (`nextjournal.markdown` renderer map) with all active
  plugin `:ast-renderers` in registration order.

  Each wrapper receives `[next-renderer {:keys [ctx node page-ctx opts cache-dir asset-url]}]`,
  where `next-renderer` accepts either `(next-renderer node)` or
  `(next-renderer ctx node)`."
  ([reg-or-cfg cfg base-renderers page-ctx]
   (compose-ast-renderers reg-or-cfg cfg base-renderers page-ctx nil))
  ([reg-or-cfg cfg base-renderers page-ctx versions-map]
   (let [reg (registry-of reg-or-cfg)]
     (reduce
      (fn [rmap {:keys [slug opts cache-dir renderers]}]
        (let [url-fn (fn [rel] (asset-url cfg slug rel versions-map))]
          (reduce-kv
           (fn [acc node-type wrapper-fn]
             (let [prev-fn (get acc node-type)]
               (assoc acc node-type
                      (fn [md-ctx node]
                        (let [next-fn (fn
                                        ([n]   (when prev-fn (prev-fn md-ctx n)))
                                        ([c n] (when prev-fn (prev-fn c n))))
                              ret     (wrapper-fn next-fn
                                                  {:cfg       cfg
                                                   :ctx       md-ctx
                                                   :node      node
                                                   :page-ctx  page-ctx
                                                   :opts      opts
                                                   :cache-dir cache-dir
                                                   :asset-url url-fn})]
                          (if (and (map? ret) (contains? ret :hiccup))
                            (do (emit-hook-return! slug ret)
                                (:hiccup ret))
                            ret))))))
           rmap
           renderers)))
      base-renderers
      (:ast-renderers reg)))))

(defn emit-static!
  "Emit any top-level static `:assets`, `:styles`, `:scripts`, and `:head`
  declared directly on enabled plugin descriptors into `*page-collector*`.
  Plugins that want conditional per-page zero-bloat loading (like `:tabs`,
  `:diagrams`, and `:zoom`) omit top-level `:styles`/`:scripts` and emit from
  their hooks instead."
  [reg-or-cfg]
  (doseq [{:keys [slug static-assets static-styles static-scripts static-head]}
          (:plugins (registry-of reg-or-cfg))
          :when (or (seq static-assets) (seq static-styles)
                    (seq static-scripts) (seq static-head))]
    (emit! slug {:assets  (mapv #(dissoc % :plugin-id) static-assets)
                 :styles  (mapv #(dissoc % :plugin-id) static-styles)
                 :scripts (mapv #(dissoc % :plugin-id) static-scripts)
                 :head    static-head})))

(defn apply-page-transforms
  "Emit static plugin assets/tags (if any) and run all active plugin
  `:page-transform` hooks in registration order over `hiccup`, recording any
  emitted `:assets`, `:styles`, `:scripts`, and `:head` entries into
  `*page-collector*`."
  ([reg-or-cfg cfg page-ctx hiccup]
   (apply-page-transforms reg-or-cfg cfg page-ctx hiccup nil))
  ([reg-or-cfg cfg page-ctx hiccup versions-map]
   (let [reg (registry-of reg-or-cfg)]
     (emit-static! reg)
     (reduce
      (fn [cur {:keys [slug opts cache-dir handler]}]
        (let [url-fn (fn [rel] (asset-url cfg slug rel versions-map))
              ret    (handler {:cfg       cfg
                               :page-ctx  page-ctx
                               :hiccup    cur
                               :opts      opts
                               :cache-dir cache-dir
                               :asset-url url-fn})]
          (cond
            (nil? ret) cur
            (and (map? ret) (contains? ret :hiccup))
            (do (emit-hook-return! slug ret)
                (realize-deep (:hiccup ret)))
            :else
            (realize-deep ret))))
      hiccup
      (:page-transforms reg)))))

;; ---------------------------------------------------------------------------
;; HTML `<head>` tag builders & document hiccup injection

(defn style-tags
  "Render hiccup `[:link {:rel \"stylesheet\" ...}]` elements for `page-bundle`'s
  `:styles`, with `:site :base` and `?v=<fp>` resolved."
  ([cfg page-bundle]
   (style-tags cfg page-bundle nil))
  ([cfg page-bundle versions-map]
   (mapv (fn [{:keys [plugin-id href attrs]}]
           [:link (merge {:rel "stylesheet"}
                         attrs
                         {:href (asset-url cfg plugin-id href versions-map)})])
         (:styles page-bundle))))

(defn head-tags
  "Return extra `<head>` hiccup elements collected in `page-bundle`."
  [page-bundle]
  (vec (:head page-bundle)))

(defn script-tags
  "Render hiccup `[:script ...]` elements for `page-bundle`'s `:scripts`, with
  `:site :base` and `?v=<fp>` resolved."
  ([cfg page-bundle]
   (script-tags cfg page-bundle nil))
  ([cfg page-bundle versions-map]
   (mapv (fn [{:keys [plugin-id src defer module? attrs]}]
           [:script (cond-> (merge attrs {:src (asset-url cfg plugin-id src versions-map)})
                      module?                  (assoc :type "module")
                      (and defer (not module?)) (assoc :defer true))])
         (:scripts page-bundle))))

(defn- custom-css-link?
  [el]
  (and (vector? el)
       (= :link (first el))
       (map? (second el))
       (let [h (str (:href (second el)))]
         (str/includes? h "/clogem/overrides/custom.css"))))

(defn- analytics-script?
  [el]
  (and (vector? el)
       (= :script (first el))
       (map? (second el))
       (let [s (str (:src (second el)))]
         (str/includes? s "/clogem/js/analytics.js"))))

(defn- splice-before
  [items pred new-items]
  (if (empty? new-items)
    (vec items)
    (let [v   (vec items)
          idx (first (keep-indexed (fn [i x] (when (pred x) i)) v))]
      (if idx
        (vec (concat (subvec v 0 idx) new-items (subvec v idx)))
        (into v new-items)))))

(defn inject-page-bundle
  "Splice `page-bundle`'s `:styles`, `:head` elements, and `:scripts` into a
  complete `[:html ... [:head ...] [:body ...]]` document hiccup vector:
    - `:styles` and `:head` are inserted right before `overrides/custom.css`
      (when present; otherwise before the first deferred `<script>` or at the
      end of `:head`), so site `overrides/custom.css` still wins the cascade;
    - `:scripts` are inserted at the end of `:head` (right before
      `js/analytics.js` when present), executing after `mode.js`/`nav.js`/
      `code.js` in exact registration order.
  Returns `doc-hiccup` unchanged when `page-bundle` has no styles, head tags,
  or scripts."
  ([cfg doc-hiccup page-bundle]
   (inject-page-bundle cfg doc-hiccup page-bundle nil))
  ([cfg doc-hiccup page-bundle versions-map]
   (let [st-tags (style-tags cfg page-bundle versions-map)
         hd-tags (head-tags page-bundle)
         sc-tags (script-tags cfg page-bundle versions-map)]
     (if (and (empty? st-tags) (empty? hd-tags) (empty? sc-tags))
       doc-hiccup
       (if-not (and (vector? doc-hiccup) (= :html (first doc-hiccup)))
         doc-hiccup
         (mapv (fn [child]
                 (if (and (vector? child) (= :head (first child)))
                   (let [has-attrs? (map? (second child))
                         head-prefix (if has-attrs? [(first child) (second child)] [(first child)])
                         head-kids   (vec (drop (if has-attrs? 2 1) child))
                         style+head  (into st-tags hd-tags)
                         before-pred (if (some custom-css-link? head-kids)
                                       custom-css-link?
                                       #(and (vector? %) (= :script (first %))
                                             (map? (second %)) (:defer (second %))))
                         head-kids   (splice-before head-kids before-pred style+head)
                         head-kids   (splice-before head-kids analytics-script? sc-tags)]
                     (into head-prefix head-kids))
                   child))
               doc-hiccup))))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.showcase
  "Multi-site showcase launcher (`bb showcase`).

  Discovers all showcase site subdirectories containing `site.edn` under
  `--dir` (default `\"showcase\"`), builds each site read-only unless
  `--no-build` is set, binds one static HTTP preview server per site on
  sequential local ports (or OS-assigned ephemeral ports when `--port 0`),
  and prints an aligned directory of local URLs."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.i18n :as i18n]
            [clogem.util :as u]))

;; ---------------------------------------------------------------------------
;; Constants & discovery

(def canonical-order
  "Canonical display and port assignment order for the four standard
  showcase morphologies, followed alphabetically by any additional sites."
  ["kb-blog" "blog-only" "kb-only" "docs-site"])

(def ^:private canonical-rank
  (into {} (map-indexed (fn [i id] [id i])) canonical-order))

(def ^:private wildcard-ips
  #{"0.0.0.0" "::" "0:0:0:0:0:0:0:0" "[::]"})

(defn- fail!
  [msg & [hint]]
  (throw (ex-info (str "clogem-press: showcase: " msg
                       (when hint (str "\n  hint: " hint)))
                  {:babashka/exit 1})))

(defn discover-cases
  "Find immediate subdirectories of `dir` containing a regular `site.edn`
  file, ordered by `canonical-order` first and then alphabetically by
  directory name. Throws an `ex-info` (`{:babashka/exit 1}`) when `dir`
  does not exist or holds zero showcase sites."
  [dir]
  (let [raw  (or (some-> dir str str/trim u/blank->nil) "showcase")
        root (fs/normalize (fs/absolutize (fs/path raw)))]
    (when-not (fs/directory? root)
      (fail! (str "directory does not exist: " root)
             "Pass `--dir <dir>` pointing to a parent directory of showcase sites (each holding a `site.edn`)."))
    (let [cases (->> (fs/list-dir root)
                     (filter #(and (fs/directory? %)
                                   (fs/regular-file? (fs/path % "site.edn"))))
                     (map (fn [d]
                            (let [norm (fs/normalize (fs/absolutize d))
                                  id   (str (fs/file-name norm))]
                              {:id       id
                               :site-dir norm})))
                     (sort-by (fn [{:keys [id]}]
                                [(get canonical-rank id (count canonical-order)) id]))
                     vec)]
      (when (empty? cases)
        (fail! (str "no site subdirectories containing `site.edn` found in " root)
               "Place one or more clogem-press sites (each with a `site.edn`) inside `--dir <dir>`."))
      cases)))

;; ---------------------------------------------------------------------------
;; URL & server binding helpers

(defn- bare-ip
  [ip]
  (let [s (str/trim (str ip))]
    (if (and (str/starts-with? s "[") (str/ends-with? s "]"))
      (subs s 1 (dec (count s)))
      s)))

(defn showcase-url
  "Format the local HTTP URL for a showcase server bound to `ip` and `port`
  serving `base`."
  [ip port base]
  (let [trimmed   (str/trim (str ip))
        host-part (cond
                    (wildcard-ips (u/lower trimmed)) "127.0.0.1"
                    (str/includes? trimmed ":")      (str "[" (bare-ip trimmed) "]")
                    :else                            trimmed)
        path-part (.toASCIIString (java.net.URI. nil nil (str (or base "/")) nil))]
    (str "http://" host-part ":" port path-part)))

(defn- port-in-use-error?
  [^Throwable e]
  (let [msg (str (ex-message e))]
    (or (and (instance? java.net.BindException e)
             (not (re-find #"(?i)not available|assign" msg)))
        (and (instance? clojure.lang.ExceptionInfo e)
             (boolean (re-find #"(?i)in use" msg))))))

(defn- stop-raw-server!
  [srv]
  (when (fn? srv)
    (try (srv :timeout 0)
         (catch clojure.lang.ArityException _
           (try (srv) (catch Throwable _ nil)))
         (catch Throwable _ nil))))

(defn- wrap-stop-fn
  [srv]
  (let [stopped? (atom false)]
    (fn [& _]
      (when (compare-and-set! stopped? false true)
        (stop-raw-server! srv)))))

(defn- bind-case-server!
  "Start an HTTP server for `handler` on `ip` starting at `candidate-port`.
  When `candidate-port` is `0`, binds an OS-assigned ephemeral port.
  When `candidate-port` is `1..65535`, automatically increments past any busy
  port up to `65535` before failing. Returns `[srv actual-port]`."
  [handler ip candidate-port]
  (if (zero? candidate-port)
    (let [srv (dev/run-server! handler {:ip ip :port 0})]
      [srv (long (dev/bound-port srv 0))])
    (loop [p (long candidate-port)]
      (when (> p 65535)
        (fail! (str "no available port found up to 65535 on " ip " (started from " candidate-port ").")
               "Choose a lower starting `--port` or pass `--port 0` for OS-assigned ports."))
      (let [attempt (try
                      (let [srv (dev/run-server! handler {:ip ip :port p})]
                        [:ok srv (long (dev/bound-port srv p))])
                      (catch Exception e
                        (if (and (< p 65535) (port-in-use-error? e))
                          [:busy]
                          (throw e))))]
        (if (= :busy (first attempt))
          (recur (inc p))
          [(nth attempt 1) (nth attempt 2)])))))

(defn- prepare-case!
  [{:keys [id site-dir]} {:keys [build-fn no-build no-search no-highlight]}]
  (when-not no-build
    (build-fn {:site-dir     (str site-dir)
               :no-write     true
               :no-search    (boolean no-search)
               :no-highlight (boolean no-highlight)}))
  (let [[cfg ds] (diag/collecting (config/load-config (str site-dir)))
        _        (when no-build
                   (diag/print-all! ds)
                   (diag/throw-on-errors! ds "config error"))
        out-dir  (fs/normalize (fs/absolutize (config/out-dir cfg)))
        index-f  (fs/path out-dir "index.html")
        _        (when-not (fs/regular-file? index-f)
                   (fail! (str "built output missing for showcase site `" id "`: " index-f " does not exist.")
                          (if no-build
                            "Run `bb showcase` without `--no-build` to build all showcase sites first."
                            "Ensure the site renders an index.html page.")))
        base     (config/base-path cfg)
        title    (or (u/blank->nil
                      (str (i18n/resolve-str {:cfg cfg :lang (config/default-lang cfg)}
                                             (get-in cfg [:site :title]))))
                     id)]
    {:id        id
     :title     title
     :site-dir  (str site-dir)
     :out-dir   (str out-dir)
     :out-path  out-dir
     :base      base}))

(defn print-summary!
  "Print an aligned summary listing every running showcase site and its URL."
  [servers]
  (let [id-w  (apply max 1 (map (comp count :id) servers))
        url-w (apply max 1 (map (comp count :url) servers))
        fmt   (str "  %-" id-w "s  %-" url-w "s  (%s)")]
    (println (format "clogem-press showcase: serving %d site(s) (press Ctrl+C to stop)"
                     (count servers)))
    (doseq [{:keys [id url title]} servers]
      (println (format fmt id url title)))))

;; ---------------------------------------------------------------------------
;; Public lifecycle entrypoints

(defn start-all!
  "Discover, optionally build, and start one static HTTP server per showcase
  site under `:dir`. Returns `{:servers [...] :stop! (fn [] ...)}`.
  If starting server K fails, servers `0..K-1` are stopped before rethrowing."
  [{:keys [dir host port no-build no-search no-highlight build-fn] :as opts}]
  (let [start-port (if (some? port) port 4001)]
    (when-not (and (integer? start-port) (<= 0 start-port 65535))
      (fail! (str "invalid --port " (pr-str start-port) " — port must be an integer from 0 to 65535.")
             "Pass `--port 0` for OS-assigned ephemeral ports or a starting port from 1 to 65535."))
    (let [ip        (:ip (dev/server-options {:host host :port start-port}))
          cases     (discover-cases dir)
          builder   (or build-fn (:clogem/build-fn opts) (requiring-resolve 'clogem.cli/build))
          prepared  (mapv #(prepare-case! % {:build-fn     builder
                                             :no-build     no-build
                                             :no-search    no-search
                                             :no-highlight no-highlight})
                          cases)
          started   (atom [])]
      (try
        (loop [[item & more] prepared
               next-port     (long start-port)]
          (when item
            (let [{:keys [id title site-dir out-dir out-path base]} item
                  handler (dev/make-handler out-path {:inject-reload? false
                                                      :base           base
                                                      :check-host?    (dev/loopback-ip? ip)
                                                      :host-names     (dev/allowed-host-names ip)})
                  [srv actual-port] (bind-case-server! handler ip next-port)
                  stop-fn (wrap-stop-fn srv)
                  entry   {:id       id
                           :title    title
                           :site-dir site-dir
                           :out-dir  out-dir
                           :host     ip
                           :port     actual-port
                           :url      (showcase-url ip actual-port base)
                           :stop-fn  stop-fn}]
              (swap! started conj entry)
              (recur more (if (zero? start-port) 0 (inc actual-port))))))
        (let [servers  @started
              stopped? (atom false)
              stop!    (fn []
                         (when (compare-and-set! stopped? false true)
                           (doseq [{:keys [stop-fn]} servers]
                             (stop-fn))))]
          (print-summary! servers)
          {:servers servers
           :stop!   stop!})
        (catch Throwable t
          (doseq [{:keys [stop-fn]} @started]
            (try (stop-fn) (catch Throwable _ nil)))
          (throw t))))))

(defn run!
  "Start all showcase servers via `start-all!`, register a JVM shutdown hook
  calling `(:stop! handle)`, and block until interrupted."
  [opts]
  (let [stop-ref (atom nil)]
    (dev/add-shutdown-hook! (fn []
                              (when-let [stop! @stop-ref]
                                (stop!))))
    (let [handle (start-all! opts)]
      (reset! stop-ref (:stop! handle))
      @(promise))))

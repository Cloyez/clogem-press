;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.indexnow
  "Push built sitemap URLs to IndexNow (DESIGN.md §6.10, §8).

  Opt-in (`:seo {:indexnow {:enabled true :key \"...\"}}`). Reads the built
  `<out>/sitemap.xml`, verifies `<out>/<key>.txt` exists and matches `:key`,
  checks every URL belongs to `:site :url`'s host, and POSTs batches of up to
  10,000 URLs to the IndexNow endpoint via `java.net.http.HttpClient`."
  (:refer-clojure :exclude [run!])
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.data.xml :as xml]
            [clojure.string :as str]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.util :as u])
  (:import [java.net URI URL]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers
                          HttpResponse$BodyHandlers HttpTimeoutException]
           [java.time Duration]))

;; ---------------------------------------------------------------------------
;; Constants and dynamic bindings

(def default-endpoint
  "The IndexNow submission endpoint (shared across participating search engines)."
  "https://api.indexnow.org/indexnow")

(def ^:dynamic *batch-size*
  "Maximum URLs per IndexNow POST request (protocol limit is 10,000)."
  10000)

(def ^:dynamic *timeouts*
  "HTTP timeouts in milliseconds: connect and per-request."
  {:connect-ms 10000 :request-ms 30000})

(def key-re
  "IndexNow key grammar: 8 to 128 ASCII letters, digits, or hyphens."
  #"^[A-Za-z0-9-]{8,128}$")

;; ---------------------------------------------------------------------------
;; Pure helpers

(defn valid-key?
  "True when `s` is a valid IndexNow key (8–128 `[A-Za-z0-9-]` characters)."
  [s]
  (and (string? s) (boolean (re-matches key-re s))))

(defn key-file-status
  "Check `<dir>/<key>.txt` against `key`:
    :ok                — regular file exists and trimmed contents equal `key`
    :missing           — file does not exist or is not a regular file
    {:mismatch actual} — file exists, but trimmed contents differ from `key`"
  [dir key]
  (let [f (fs/path dir (str key ".txt"))]
    (if-not (fs/regular-file? f)
      :missing
      (let [actual (str/trim (slurp (fs/file f)))]
        (if (= actual key)
          :ok
          {:mismatch actual})))))

(defn key-location
  "The public URL where IndexNow verifies `<key>.txt`, honouring `:site :base`."
  [cfg key]
  (config/absolute-url cfg (str (config/base-path cfg) key ".txt")))

(defn- fail!
  [msg & [hint data]]
  (throw (ex-info (str "clogem-press: indexnow: " msg (when hint (str "\n  hint: " hint)))
                  (merge {:babashka/exit 1} data))))

(defn- element-text
  [node]
  (str/trim (apply str (filter string? (:content node)))))

(defn sitemap-urls
  "Extract `<loc>` URLs from `sitemap-path` using `clojure.data.xml/parse-str`,
  preserving document order and deduplicating."
  [sitemap-path]
  (let [root (try
               (xml/parse-str (slurp (fs/file sitemap-path)))
               (catch Exception e
                 (fail! (str "could not parse sitemap.xml at " sitemap-path ": " (ex-message e))
                        "Rebuild the site with `bb build` and verify sitemap.xml is valid XML.")))]
    (->> (tree-seq map? :content root)
         (filter #(and (map? %) (= "loc" (some-> (:tag %) name))))
         (map element-text)
         (remove str/blank?)
         distinct
         vec)))

(defn- url-host
  [s]
  (try (some-> (.getHost (URL. (str s))) u/blank->nil u/lower)
       (catch Exception _ nil)))

;; ---------------------------------------------------------------------------
;; HTTP client

(defn- post-batch!
  [^HttpClient client endpoint payload batch-idx total-batches key-loc host]
  (let [body (json/generate-string payload)
        req  (try
               (-> (HttpRequest/newBuilder (URI/create endpoint))
                   (.timeout (Duration/ofMillis (long (or (:request-ms *timeouts*) 30000))))
                   (.header "Content-Type" "application/json; charset=utf-8")
                   (.POST (HttpRequest$BodyPublishers/ofString body))
                   (.build))
               (catch Exception e
                 (fail! (str "invalid IndexNow endpoint " (pr-str endpoint) ": " (ex-message e)))))
        resp (try
               (.send client req (HttpResponse$BodyHandlers/ofString))
               (catch HttpTimeoutException e
                 (fail! (str "request timed out submitting batch " batch-idx "/" total-batches
                             " to " endpoint ": " (or (ex-message e) "no response"))
                        "Check network connectivity and retry `bb indexnow`."))
               (catch Exception e
                 (fail! (str "could not submit batch " batch-idx "/" total-batches
                             " to " endpoint ": " (or (ex-message e) (.getName (class e))))
                        "Check network connectivity and endpoint URL.")))
        status    (.statusCode resp)
        resp-body (some-> (.body resp) str str/trim u/blank->nil)
        snippet   (when resp-body
                    (str " (" (if (> (count resp-body) 200)
                                (str (subs resp-body 0 200) "…")
                                resp-body) ")"))]
    (cond
      (#{200 202} status)
      {:batch batch-idx :urls (count (get payload "urlList")) :status status :body (or resp-body "")}

      (= 400 status)
      (fail! (str "endpoint " endpoint " rejected batch " batch-idx "/" total-batches
                  " with HTTP 400 (Bad Request)" snippet ".")
             "Verify the IndexNow payload host, key, keyLocation, and URLs."
             {:status status :batch batch-idx})

      (= 403 status)
      (fail! (str "endpoint " endpoint " rejected key verification with HTTP 403 (Forbidden)" snippet ".")
             (str key-loc " must already be live on the published site (and contain the exact key) "
                  "before running `bb indexnow`.")
             {:status status :batch batch-idx})

      (= 422 status)
      (fail! (str "endpoint " endpoint " rejected batch " batch-idx "/" total-batches
                  " with HTTP 422 (Unprocessable Entity)" snippet ".")
             (str "Ensure every URL in sitemap.xml belongs to host " host
                  " and matches the schema/keyLocation " key-loc ".")
             {:status status :batch batch-idx})

      (= 429 status)
      (fail! (str "endpoint " endpoint " rate-limited batch " batch-idx "/" total-batches
                  " with HTTP 429 (Too Many Requests)" snippet ".")
             "Wait before retrying `bb indexnow`; avoid submitting too frequently."
             {:status status :batch batch-idx})

      :else
      (fail! (str "endpoint " endpoint " returned HTTP " status
                  " for batch " batch-idx "/" total-batches snippet ".")
             "Retry `bb indexnow` later if this is a transient server error."
             {:status status :batch batch-idx}))))

;; ---------------------------------------------------------------------------
;; Entrypoints

(defn push!
  "Validate IndexNow config, key file, and built `sitemap.xml`, then submit all
  URLs to IndexNow (or print the planned payload(s) when `:dry-run` is true)."
  [cfg & [{:keys [dry-run endpoint]}]]
  (let [idx-cfg (get-in cfg [:seo :indexnow])
        key     (:key idx-cfg)
        root    (config/site-url-root cfg)
        host    (config/site-host cfg)
        out     (config/out-dir cfg)]
    (when-not (true? (:enabled idx-cfg))
      (fail! "IndexNow is not enabled in site.edn."
             "Set :seo {:indexnow {:enabled true :key \"<your-key>\"}} in site.edn (DESIGN.md §6.10)."))
    (when-not (valid-key? key)
      (fail! (if (or (nil? key) (str/blank? (str key)))
               ":seo :indexnow :key is missing."
               (str ":seo :indexnow :key " (pr-str key) " is invalid."))
             "Use an 8–128 character key of ASCII letters, digits, or hyphens ([A-Za-z0-9-])."))
    (when-not (and root host)
      (fail! ":site :url is blank or invalid; IndexNow requires a canonical site origin."
             "Set :site {:url \"https://example.com\"} in site.edn and rebuild."))
    (let [key-file (fs/path out (str key ".txt"))
          kstatus  (key-file-status out key)]
      (cond
        (= :missing kstatus)
        (fail! (str "key file " key-file " does not exist.")
               (str "Create " key ".txt containing `" key "` inside your :content :static-dir (e.g. public/"
                    key ".txt) and run `bb build`."))

        (map? kstatus)
        (fail! (str "key file " key-file " contents do not match :seo :indexnow :key (found "
                    (pr-str (:mismatch kstatus)) ").")
               (str "Put `" key "` alone in public/" key ".txt (:content :static-dir) and run `bb build`."))))
    (let [sitemap (fs/path out "sitemap.xml")]
      (when-not (fs/regular-file? sitemap)
        (fail! (str "sitemap not found at " sitemap ".")
               "Run `bb build` with :seo {:sitemap true} and :site :url set."))
      (let [urls (sitemap-urls sitemap)]
        (doseq [u urls
                :let [uh (url-host u)]]
          (when (not= uh host)
            (fail! (str "sitemap.xml URL " (pr-str u) " has host " (pr-str uh)
                        ", which does not match :site :url host " (pr-str host) ".")
                   "Rebuild after ensuring :site :url matches the site's published origin.")))
        (if (empty? urls)
          (do (println "clogem-press indexnow: sitemap.xml has no URLs; nothing pushed.")
              {:status :empty :urls 0 :batches 0})
          (let [endpoint* (or (u/blank->nil (str endpoint)) default-endpoint)
                key-loc   (key-location cfg key)
                bsize     (if (and (integer? *batch-size*) (pos? *batch-size*))
                            *batch-size*
                            10000)
                batches   (vec (partition-all bsize urls))
                payloads  (mapv (fn [batch]
                                  {"host"        host
                                   "key"         key
                                   "keyLocation" key-loc
                                   "urlList"     (vec batch)})
                                batches)]
            (if dry-run
              (do
                (println (str "clogem-press indexnow [dry-run]: would submit "
                              (count urls) " URL(s) in " (count batches) " batch(es) → " endpoint*))
                (println (str "  host        : " host))
                (println (str "  keyLocation : " key-loc))
                (println "  sample URLs :")
                (doseq [u (take 5 urls)]
                  (println (str "    - " u)))
                (when (> (count urls) 5)
                  (println (format "    … (+%d more)" (- (count urls) 5))))
                {:status       :dry-run
                 :endpoint     endpoint*
                 :host         host
                 :key-location key-loc
                 :urls         (count urls)
                 :batches      (count batches)
                 :payloads     payloads})
              (let [client    (-> (HttpClient/newBuilder)
                                  (.connectTimeout (Duration/ofMillis (long (or (:connect-ms *timeouts*) 10000))))
                                  (.build))
                    total     (count payloads)
                    responses (vec (map-indexed
                                    (fn [i payload]
                                      (post-batch! client endpoint* payload (inc i) total key-loc host))
                                    payloads))
                    statuses  (str/join ", " (distinct (map :status responses)))]
                (println (format "clogem-press indexnow: submitted %d URL(s) in %d batch(es) → %s (HTTP %s)"
                                 (count urls) total endpoint* statuses))
                {:status       :ok
                 :endpoint     endpoint*
                 :host         host
                 :key-location key-loc
                 :urls         (count urls)
                 :batches      total
                 :responses    responses}))))))))

(defn run!
  "CLI entrypoint for `bb indexnow`: load config from `:site-dir` / `:config-file`
  (with optional `:out` override) and delegate to `push!`."
  [{:keys [site-dir config-file out dry-run endpoint]}]
  (let [[cfg ds] (diag/collecting
                  (config/load-config site-dir config-file
                                      (cond-> {}
                                        out (assoc-in [:build :out] out))))]
    (diag/print-all! ds)
    (diag/throw-on-errors! ds "config error")
    (push! cfg {:dry-run dry-run :endpoint endpoint})))

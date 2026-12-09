;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.indexnow-test
  "Phase 5 IndexNow push (`clogem.indexnow`): key validation, key-file checks,
  URL host checks, dry-run payloads (root and non-root `:base`), batching,
  empty sitemap handling, and local `org.httpkit.server` HTTP responses."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.config :as config]
            [clogem.diag :as diag]
            [clogem.indexnow :as indexnow]
            [org.httpkit.server :as hk]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private sample-key "a1b2c3d4e5f60718293a4b5c6d7e8f90")

(defn- with-tmp
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-indexnow"})]
    (try (binding [diag/*sink* (atom [])
                   *err* (java.io.StringWriter.)]
           (f dir))
         (finally (fs/delete-tree dir)))))

(defn- sitemap-xml
  [urls]
  (str "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
       "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\""
       " xmlns:xhtml=\"http://www.w3.org/1999/xhtml\">\n"
       (apply str (for [u urls]
                    (str "  <url><loc>" u "</loc></url>\n")))
       "</urlset>\n"))

(defn- setup-site!
  [dir {:keys [site-edn key-file-name key-file-content sitemap]}]
  (let [out (fs/path dir "dist")]
    (fs/create-dirs out)
    (when site-edn
      (spit (fs/file dir "site.edn") (pr-str site-edn)))
    (when (and key-file-name (some? key-file-content))
      (spit (fs/file out key-file-name) key-file-content))
    (when (some? sitemap)
      (spit (fs/file out "sitemap.xml") sitemap))
    (first (diag/collecting (config/load-config (str dir))))))

(defn- with-server
  "Start an `org.httpkit.server` on port 0. `handler` receives
  `{:method :uri :headers :body-str :json}` and returns a Ring response map.
  Calls `(f endpoint-url requests-atom)`."
  [handler f]
  (let [reqs   (atom [])
        server (hk/run-server
                (fn [req]
                  (let [body-str (if (:body req) (slurp (:body req)) "")
                        parsed   (try (json/parse-string body-str) (catch Exception _ nil))
                        entry    {:method   (:request-method req)
                                  :uri      (:uri req)
                                  :headers  (:headers req)
                                  :body-str body-str
                                  :json     parsed}]
                    (swap! reqs conj entry)
                    (handler entry)))
                {:port 0 :legacy-return-value? false})]
    (try (f (str "http://127.0.0.1:" (hk/server-port server) "/indexnow") reqs)
         (finally (hk/server-stop! server)))))

(defn- push-ex
  [cfg & [opts]]
  (try (with-out-str (indexnow/push! cfg opts))
       nil
       (catch clojure.lang.ExceptionInfo e e)))

;; ---------------------------------------------------------------------------
;; Pure helpers

(deftest valid-key-boundaries
  (testing "length bounds 8..128 and allowed characters [A-Za-z0-9-]"
    (is (false? (indexnow/valid-key? (apply str (repeat 7 "a")))) "7 chars fails")
    (is (true?  (indexnow/valid-key? (apply str (repeat 8 "a")))) "8 chars passes")
    (is (true?  (indexnow/valid-key? (apply str (repeat 128 "Z")))) "128 chars passes")
    (is (false? (indexnow/valid-key? (apply str (repeat 129 "Z")))) "129 chars fails")
    (is (true?  (indexnow/valid-key? "Ab09-cdEF-1234")) "letters, digits, hyphens pass")
    (doseq [bad [nil "" 12345678 :abcdefgh "abcd_efgh" "abcd.efgh" "abcd efgh" "abcd/efgh" "中文测试1234"]]
      (is (false? (indexnow/valid-key? bad)) (pr-str bad)))))

(deftest key-file-status-and-key-location
  (with-tmp
    (fn [dir]
      (is (= :missing (indexnow/key-file-status dir sample-key)))
      (spit (fs/file dir (str sample-key ".txt")) (str "  " sample-key "\r\n"))
      (is (= :ok (indexnow/key-file-status dir sample-key)))
      (spit (fs/file dir (str sample-key ".txt")) "wrong-key-content\n")
      (is (= {:mismatch "wrong-key-content"} (indexnow/key-file-status dir sample-key)))

      (let [cfg-root (first (diag/collecting
                             (config/load-config (str dir) nil
                                                 {:site {:url "https://example.com" :base "/"}})))
            cfg-base (first (diag/collecting
                             (config/load-config (str dir) nil
                                                 {:site {:url "https://example.github.io"
                                                         :base "/clogem-press/"}})))]
        (is (= (str "https://example.com/" sample-key ".txt")
               (indexnow/key-location cfg-root sample-key)))
        (is (= (str "https://example.github.io/clogem-press/" sample-key ".txt")
               (indexnow/key-location cfg-base sample-key)))))))

(deftest sitemap-urls-preserves-order-and-deduplicates
  (with-tmp
    (fn [dir]
      (let [sm (fs/path dir "sitemap.xml")]
        (spit (fs/file sm)
              (sitemap-xml ["https://example.com/pages/b/"
                            "https://example.com/pages/a/"
                            "https://example.com/pages/b/"
                            "https://example.com/"]))
        (is (= ["https://example.com/pages/b/"
                "https://example.com/pages/a/"
                "https://example.com/"]
               (indexnow/sitemap-urls sm)))))))

;; ---------------------------------------------------------------------------
;; Refusals

(deftest refuses-invalid-config-key-file-and-sitemap
  (testing "disabled by default or explicitly false"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn {:site {:url "https://example.com"}
                                               :seo  {:indexnow {:enabled false :key sample-key}}}})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "not enabled")))))))

  (testing "missing or invalid key"
    (doseq [bad-key [nil "" "short7" "invalid_char_key"]]
      (with-tmp
        (fn [dir]
          (let [cfg (setup-site! dir {:site-edn {:site {:url "https://example.com"}
                                                 :seo  {:indexnow {:enabled true :key bad-key}}}})]
            (let [e (push-ex cfg)]
              (is (some? e) (pr-str bad-key))
              (is (= 1 (:babashka/exit (ex-data e))))
              (is (str/includes? (ex-message e) ":key"))))))))

  (testing "blank :site :url"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn {:site {:url ""}
                                               :seo  {:indexnow {:enabled true :key sample-key}}}})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) ":site :url")))))))

  (testing "missing <out>/<key>.txt"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn {:site {:url "https://example.com"}
                                               :seo  {:indexnow {:enabled true :key sample-key}}}
                                    :sitemap  (sitemap-xml ["https://example.com/"])})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) (str sample-key ".txt")))
            (is (str/includes? (ex-message e) ":static-dir")))))))

  (testing "mismatched <out>/<key>.txt"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                       :seo  {:indexnow {:enabled true :key sample-key}}}
                                    :key-file-name    (str sample-key ".txt")
                                    :key-file-content "different-value\n"
                                    :sitemap          (sitemap-xml ["https://example.com/"])})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "do not match")))))))

  (testing "missing sitemap.xml"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                       :seo  {:indexnow {:enabled true :key sample-key}}}
                                    :key-file-name    (str sample-key ".txt")
                                    :key-file-content sample-key})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "sitemap")))))))

  (testing "cross-host URL in sitemap.xml"
    (with-tmp
      (fn [dir]
        (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                       :seo  {:indexnow {:enabled true :key sample-key}}}
                                    :key-file-name    (str sample-key ".txt")
                                    :key-file-content sample-key
                                    :sitemap          (sitemap-xml ["https://example.com/"
                                                                    "https://other.example/evil/"])})]
          (let [e (push-ex cfg)]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "other.example"))))))))

;; ---------------------------------------------------------------------------
;; Dry-run

(deftest dry-run-verifies-root-and-non-root-base-without-network
  (testing "root base `/`"
    (with-tmp
      (fn [dir]
        (let [urls ["https://example.com/" "https://example.com/pages/abc123/"]
              cfg  (setup-site! dir {:site-edn         {:site {:url "https://example.com" :base "/"}
                                                        :seo  {:indexnow {:enabled true :key sample-key}}}
                                     :key-file-name    (str sample-key ".txt")
                                     :key-file-content sample-key
                                     :sitemap          (sitemap-xml urls)})
              res  (atom nil)
              out  (with-out-str
                     (reset! res (indexnow/push! cfg {:dry-run true
                                                      :endpoint "http://127.0.0.1:1/never-called"})))]
          (is (= :dry-run (:status @res)))
          (is (= "example.com" (:host @res)))
          (is (= (str "https://example.com/" sample-key ".txt") (:key-location @res)))
          (is (= 2 (:urls @res)))
          (is (= 1 (:batches @res)))
          (is (= [{"host"        "example.com"
                   "key"         sample-key
                   "keyLocation" (str "https://example.com/" sample-key ".txt")
                   "urlList"     urls}]
                 (:payloads @res)))
          (is (str/includes? out "[dry-run]"))
          (is (str/includes? out (:key-location @res)))))))

  (testing "non-root base `/clogem-press/`"
    (with-tmp
      (fn [dir]
        (let [urls ["https://echojustus.github.io/clogem-press/"
                    "https://echojustus.github.io/clogem-press/pages/abc123/"]
              cfg  (setup-site! dir {:site-edn         {:site {:url "https://EchoJustus.github.io"
                                                               :base "/clogem-press/"}
                                                        :seo  {:indexnow {:enabled true :key sample-key}}}
                                     :key-file-name    (str sample-key ".txt")
                                     :key-file-content sample-key
                                     :sitemap          (sitemap-xml urls)})
              res  (atom nil)
              _    (with-out-str
                     (reset! res (indexnow/push! cfg {:dry-run true})))]
          (is (= :dry-run (:status @res)))
          (is (= indexnow/default-endpoint (:endpoint @res)))
          (is (= "echojustus.github.io" (:host @res)))
          (is (= (str "https://EchoJustus.github.io/clogem-press/" sample-key ".txt")
                 (:key-location @res)))
          (is (= [{"host"        "echojustus.github.io"
                   "key"         sample-key
                   "keyLocation" (str "https://EchoJustus.github.io/clogem-press/" sample-key ".txt")
                   "urlList"     urls}]
                 (:payloads @res))))))))

;; ---------------------------------------------------------------------------
;; Local HTTP server tests

(deftest live-push-http-200-and-202
  (doseq [code [200 202]]
    (testing (str "HTTP " code " succeeds")
      (with-tmp
        (fn [dir]
          (let [urls ["https://example.com/" "https://example.com/pages/p1/"]
                cfg  (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                          :seo  {:indexnow {:enabled true :key sample-key}}}
                                       :key-file-name    (str sample-key ".txt")
                                       :key-file-content sample-key
                                       :sitemap          (sitemap-xml urls)})]
            (with-server (fn [_] {:status code :body ""})
              (fn [endpoint reqs]
                (let [res (atom nil)
                      out (with-out-str
                            (reset! res (indexnow/push! cfg {:endpoint endpoint})))]
                  (is (= :ok (:status @res)))
                  (is (= 2 (:urls @res)))
                  (is (= 1 (:batches @res)))
                  (is (= [code] (mapv :status (:responses @res))))
                  (is (= 1 (count @reqs)))
                  (let [req (first @reqs)]
                    (is (= :post (:method req)))
                    (is (= "application/json; charset=utf-8"
                           (get-in req [:headers "content-type"])))
                    (is (= {"host"        "example.com"
                            "key"         sample-key
                            "keyLocation" (str "https://example.com/" sample-key ".txt")
                            "urlList"     urls}
                           (:json req))))
                  (is (str/includes? out (str "submitted 2 URL(s) in 1 batch(es) → " endpoint " (HTTP " code ")"))))))))))))

(deftest live-push-error-statuses-report-actionable-messages
  (doseq [[code expected-re]
          [[400 #"HTTP 400"]
           [403 #"already be live on the published site"]
           [422 #"HTTP 422"]
           [429 #"HTTP 429"]
           [503 #"HTTP 503"]]]
    (testing (str "HTTP " code)
      (with-tmp
        (fn [dir]
          (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                         :seo  {:indexnow {:enabled true :key sample-key}}}
                                      :key-file-name    (str sample-key ".txt")
                                      :key-file-content sample-key
                                      :sitemap          (sitemap-xml ["https://example.com/"])})]
            (with-server (fn [_] {:status code :body "error detail"})
              (fn [endpoint _]
                (let [e (push-ex cfg {:endpoint endpoint})]
                  (is (some? e))
                  (is (= 1 (:babashka/exit (ex-data e))))
                  (is (re-find expected-re (ex-message e)) (ex-message e)))))))))))

(deftest batches-urls-according-to-batch-size
  (with-tmp
    (fn [dir]
      (let [urls (mapv #(str "https://example.com/pages/p" % "/") (range 1 6))
            cfg  (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                      :seo  {:indexnow {:enabled true :key sample-key}}}
                                   :key-file-name    (str sample-key ".txt")
                                   :key-file-content sample-key
                                   :sitemap          (sitemap-xml urls)})]
        (with-server (fn [_] {:status 202 :body ""})
          (fn [endpoint reqs]
            (binding [indexnow/*batch-size* 2]
              (let [res (atom nil)
                    out (with-out-str
                          (reset! res (indexnow/push! cfg {:endpoint endpoint})))]
                (is (= :ok (:status @res)))
                (is (= 5 (:urls @res)))
                (is (= 3 (:batches @res)))
                (is (= [2 2 1] (mapv #(count (get-in % [:json "urlList"])) @reqs)))
                (is (= urls (vec (mapcat #(get-in % [:json "urlList"]) @reqs))))
                (is (str/includes? out "submitted 5 URL(s) in 3 batch(es)"))))))))))

(deftest empty-sitemap-is-a-noop
  (with-tmp
    (fn [dir]
      (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                     :seo  {:indexnow {:enabled true :key sample-key}}}
                                  :key-file-name    (str sample-key ".txt")
                                  :key-file-content sample-key
                                  :sitemap          (sitemap-xml [])})]
        (with-server (fn [_] {:status 500 :body "should never be called"})
          (fn [endpoint reqs]
            (let [res (atom nil)
                  out (with-out-str
                        (reset! res (indexnow/push! cfg {:endpoint endpoint})))]
              (is (= {:status :empty :urls 0 :batches 0} @res))
              (is (= 0 (count @reqs)))
              (is (str/includes? out "sitemap.xml has no URLs; nothing pushed.")))))))))

(deftest run-cli-wrapper-loads-site-dir-and-submits
  (with-tmp
    (fn [dir]
      (let [urls ["https://EXAMPLE.COM/" "https://example.com/pages/run1/"]]
        (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                             :seo  {:indexnow {:enabled true :key sample-key}}}
                          :key-file-name    (str sample-key ".txt")
                          :key-file-content sample-key
                          :sitemap          (sitemap-xml urls)})
        (with-server (fn [_] {:status 200 :body ""})
          (fn [endpoint reqs]
            (let [res (atom nil)
                  _   (with-out-str
                        (reset! res (indexnow/run! {:site-dir (str dir)
                                                    :out      "dist"
                                                    :endpoint endpoint})))]
              (is (= :ok (:status @res)))
              (is (= 2 (:urls @res)))
              (is (= 1 (count @reqs))))))))))

(deftest network-error-fails-cleanly-with-exit-1
  (with-tmp
    (fn [dir]
      (let [cfg (setup-site! dir {:site-edn         {:site {:url "https://example.com"}
                                                     :seo  {:indexnow {:enabled true :key sample-key}}}
                                  :key-file-name    (str sample-key ".txt")
                                  :key-file-content sample-key
                                  :sitemap          (sitemap-xml ["https://example.com/"])})
            ;; Bind and immediately stop an ephemeral server to get a closed local port.
            server (hk/run-server (fn [_] {:status 200}) {:port 0 :legacy-return-value? false})
            port   (hk/server-port server)
            _      (hk/server-stop! server)]
        (binding [indexnow/*timeouts* {:connect-ms 1000 :request-ms 1000}]
          (let [e (push-ex cfg {:endpoint (str "http://127.0.0.1:" port "/indexnow")})]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (re-find #"(?:could not submit|timed out submitting) batch" (ex-message e))
                (ex-message e))))))))


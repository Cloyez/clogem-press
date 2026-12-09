;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.showcase-test
  "Unit tests for `clogem.showcase` and `bb showcase` CLI integration.
  Self-contained against ephemeral temporary directories (zero dependency on any
  workspace `showcase/` directory)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clogem.cli :as cli]
            [clogem.dev :as dev]
            [clogem.diag :as diag]
            [clogem.showcase :as showcase]
            [org.httpkit.server :as http]))

;; ---------------------------------------------------------------------------
;; Helpers

(def ^:private mini-cases
  [["docs-site" "Documentation Site" "Docs Morphology Marker"]
   ["kb-only"   "Knowledge Base Only" "KB Only Morphology Marker"]
   ["blog-only" "Blog Only" "Blog Only Morphology Marker"]
   ["kb-blog"   "Evan's KB & Blog" "KB Blog Morphology Marker"]])

(defn- create-showcase-fixture!
  [root cases]
  (doseq [[id title marker] cases
          :let [sdir (fs/path root id)]]
    (fs/create-dirs (fs/path sdir "content" "01.Guide"))
    (spit (fs/file sdir "site.edn")
          (pr-str {:site      {:title title :url (str "https://" id ".example")}
                   :search    {:provider :none}
                   :highlight {:provider :none}}))
    (spit (fs/file sdir "content" "index.md")
          (str "---\nhome: true\nheroText: " title "\ntagline: " marker "\n---\n\n" marker "\n"))
    (spit (fs/file sdir "content" "01.Guide" "01.intro.md")
          (str "---\ntitle: Intro " id "\ndate: 2026-01-15 10:00:00\npermalink: /pages/"
               (subs (str (str/replace id "-" "") "000000") 0 6)
               "/\n---\n\nArticle for " marker ".\n")))
  ;; Non-site noise that discovery must ignore:
  (fs/create-dirs (fs/path root "notes-without-config"))
  (spit (fs/file root "README.md") "# Parent Showcase README\n")
  root)

(defn- with-tmp
  [f]
  (let [dir (fs/create-temp-dir {:prefix "clogem-showcase-test"})]
    (try (f dir)
         (finally (fs/delete-tree dir)))))

(defn- http-get
  [^String url-str]
  (let [conn ^java.net.HttpURLConnection (.openConnection (java.net.URL. url-str))]
    (.setConnectTimeout conn 3000)
    (.setReadTimeout conn 3000)
    (.setRequestMethod conn "GET")
    (try
      (let [status (.getResponseCode conn)
            stream (if (< status 400) (.getInputStream conn) (.getErrorStream conn))
            body   (if stream (slurp stream) "")]
        {:status status :body body})
      (finally
        (.disconnect conn)))))

(defn- free-base-port
  "Pick an available port well below 65500 to test sequential port allocation."
  []
  (loop [attempt 0]
    (let [s (java.net.ServerSocket. 0 50 (java.net.InetAddress/getByName "127.0.0.1"))
          p (.getLocalPort s)]
      (.close s)
      (if (or (< p 65400) (>= attempt 10))
        p
        (recur (inc attempt))))))

;; ---------------------------------------------------------------------------
;; Tests

(deftest canonical-ordering-and-ephemeral-ports-serve-all-four-sites
  (with-tmp
    (fn [tmp]
      (create-showcase-fixture! tmp mini-cases)
      (let [out-buf (java.io.StringWriter.)
            handle  (binding [*out* out-buf
                              *err* (java.io.StringWriter.)
                              diag/*sink* (atom [])]
                      (showcase/start-all! {:dir          (str tmp)
                                            :port         0
                                            :no-search    true
                                            :no-highlight true}))]
        (try
          (let [servers (:servers handle)
                out     (str out-buf)
                ports   (mapv :port servers)]
            (testing "canonical ordering places kb-blog, blog-only, kb-only, docs-site first"
              (is (= ["kb-blog" "blog-only" "kb-only" "docs-site"]
                     (mapv :id servers))))
            (testing "four distinct ephemeral ports bound on 127.0.0.1"
              (is (= 4 (count (set ports))) (pr-str ports))
              (is (every? pos-int? ports))
              (doseq [{:keys [host port url]} servers]
                (is (= "127.0.0.1" host))
                (is (= (str "http://127.0.0.1:" port "/") url))))
            (testing "summary output lists every site and its 127.0.0.1:<port> URL"
              (is (str/includes? out "clogem-press showcase: serving 4 site(s) (press Ctrl+C to stop)") out)
              (doseq [{:keys [id url title]} servers]
                (is (str/includes? out id) out)
                (is (str/includes? out url) out)
                (is (str/includes? out (str "(" title ")")) out)))
            (testing "HTTP 200 GET from all 4 distinct URLs with each site's own content"
              (let [markers {"kb-blog"   "KB Blog Morphology Marker"
                             "blog-only" "Blog Only Morphology Marker"
                             "kb-only"   "KB Only Morphology Marker"
                             "docs-site" "Docs Morphology Marker"}]
                (doseq [{:keys [id url]} servers
                        :let [{:keys [status body]} (http-get url)]]
                  (is (= 200 status) (str id " -> " url))
                  (is (str/includes? body (get markers id)) (str id " body mismatch"))))))
          (finally
            ((:stop! handle))))
        (testing "(:stop! handle) releases every bound port immediately"
          (doseq [{:keys [port]} (:servers handle)]
            (let [probe (http/run-server (fn [_] {:status 200 :body "rebound"})
                                         {:ip "127.0.0.1" :port port})]
              (probe :timeout 0))))))))

(deftest extra-sites-sort-alphabetically-after-canonical-four
  (with-tmp
    (fn [tmp]
      (create-showcase-fixture! tmp (conj mini-cases
                                          ["zeta-demo" "Zeta Demo" "Zeta Marker"]
                                          ["alpha-demo" "Alpha Demo" "Alpha Marker"]))
      (is (= ["kb-blog" "blog-only" "kb-only" "docs-site" "alpha-demo" "zeta-demo"]
             (mapv :id (showcase/discover-cases (str tmp))))))))

(deftest fixed-starting-port-increments-automatically-past-occupied-ports-and-no-build-reuses-dist
  (with-tmp
    (fn [tmp]
      (create-showcase-fixture! tmp mini-cases)
      ;; Build once first via start-all! and stop immediately so we can test
      ;; both fixed-port increment and --no-build reuse cleanly.
      (let [h0 (binding [*out* (java.io.StringWriter.)
                         *err* (java.io.StringWriter.)
                         diag/*sink* (atom [])]
                 (showcase/start-all! {:dir (str tmp) :port 0 :no-search true :no-highlight true}))]
        ((:stop! h0)))
      (let [base-port (free-base-port)
            ;; Occupy base-port AND base-port + 2 with dummy servers!
            blocker1  (http/run-server (fn [_] {:status 200 :body "blocker-1"})
                                       {:ip "127.0.0.1" :port base-port})
            occupied1 (:local-port (meta blocker1))
            blocker2  (http/run-server (fn [_] {:status 200 :body "blocker-2"})
                                       {:ip "127.0.0.1" :port (+ occupied1 2)})
            occupied2 (:local-port (meta blocker2))]
        (try
          (let [handle (binding [*out* (java.io.StringWriter.)
                                 *err* (java.io.StringWriter.)]
                         (showcase/start-all!
                          {:dir      (str tmp)
                           :host     "127.0.0.1"
                           :port     occupied1
                           :no-build true
                           :build-fn (fn [_] (throw (ex-info "build-fn must not run when :no-build is true" {})))}))]
            (try
              (let [ports (mapv :port (:servers handle))]
                (testing "skips pre-occupied ports and continues sequentially"
                  (is (not (contains? (set ports) occupied1)) (pr-str ports))
                  (is (not (contains? (set ports) occupied2)) (pr-str ports))
                  (is (= 4 (count (set ports))))
                  (is (= (sort ports) ports) "assigned ports remain strictly ascending")
                  (is (> (first ports) occupied1)))
                (testing "pre-occupied dummy servers stay untouched while all 4 showcase servers answer 200"
                  (is (= "blocker-1" (:body (http-get (str "http://127.0.0.1:" occupied1 "/")))))
                  (is (= "blocker-2" (:body (http-get (str "http://127.0.0.1:" occupied2 "/")))))
                  (doseq [{:keys [url]} (:servers handle)]
                    (is (= 200 (:status (http-get url))) url))))
              (finally
                ((:stop! handle)))))
          (finally
            (blocker1 :timeout 0)
            (blocker2 :timeout 0)))))))

(deftest error-handling-and-partial-startup-cleanup
  (with-tmp
    (fn [tmp]
      (testing "missing --dir throws clean ex-info with :babashka/exit 1"
        (let [missing (fs/path tmp "does-not-exist")
              e       (try (showcase/start-all! {:dir (str missing)}) nil
                           (catch clojure.lang.ExceptionInfo ex ex))]
          (is (some? e))
          (is (= 1 (:babashka/exit (ex-data e))))
          (is (str/includes? (ex-message e) "does-not-exist"))))

      (testing "empty --dir without site.edn subdirectories throws clean ex-info"
        (let [empty-dir (fs/path tmp "empty-parent")
              _         (fs/create-dirs (fs/path empty-dir "just-a-folder"))
              e         (try (showcase/start-all! {:dir (str empty-dir)}) nil
                             (catch clojure.lang.ExceptionInfo ex ex))]
          (is (some? e))
          (is (= 1 (:babashka/exit (ex-data e))))
          (is (str/includes? (ex-message e) "no site subdirectories"))))

      (testing "invalid --port fails upfront with :babashka/exit 1"
        (doseq [bad-port [-1 70000]]
          (let [e (try (showcase/start-all! {:dir (str tmp) :port bad-port}) nil
                       (catch clojure.lang.ExceptionInfo ex ex))]
            (is (some? e) (str bad-port))
            (is (= 1 (:babashka/exit (ex-data e)))))))

      (testing "--no-build fails cleanly naming the unbuilt case when dist/index.html is missing"
        (let [sroot (fs/path tmp "unbuilt")]
          (create-showcase-fixture! sroot [["kb-blog" "KB" "M"]])
          (let [e (try (showcase/start-all! {:dir (str sroot) :no-build true}) nil
                       (catch clojure.lang.ExceptionInfo ex ex))]
            (is (some? e))
            (is (= 1 (:babashka/exit (ex-data e))))
            (is (str/includes? (ex-message e) "kb-blog")))))

      (testing "if server K fails to bind, servers 0..K-1 are stopped in catch"
        (let [sroot   (fs/path tmp "partial")
              _       (create-showcase-fixture! sroot mini-cases)
              stopped (atom [])
              calls   (atom 0)]
          (with-redefs [dev/run-server!
                        (fn [_handler {:keys [port]}]
                          (let [idx (swap! calls inc)]
                            (if (= 3 idx)
                              (throw (ex-info "simulated fatal bind failure" {:babashka/exit 1}))
                              (with-meta
                                (fn [& _] (swap! stopped conj idx))
                                {:local-port (if (zero? port) (+ 51000 idx) port)}))))]
            (let [e (try
                      (binding [*out* (java.io.StringWriter.)
                                *err* (java.io.StringWriter.)
                                diag/*sink* (atom [])]
                        (showcase/start-all! {:dir (str sroot) :port 0 :no-search true :no-highlight true}))
                      nil
                      (catch clojure.lang.ExceptionInfo ex ex))]
              (is (some? e))
              (is (= "simulated fatal bind failure" (ex-message e)))
              (is (= [1 2] @stopped) "previously started servers 1 and 2 must be stopped on failure"))))))))

(def ^:private internal-ref-re
  #"\b(?:P\d+-)?[A-F]\d*[a-z]?\.\d+\b|(?i)\bround \d|\bitem \d|§\s*\d")

(deftest cli-showcase-help-and-unknown-option-warning
  (testing "bb showcase --help prints clean user-facing usage and all options"
    (let [help (with-out-str (cli/showcase {:help true}))]
      (is (str/includes? help "Usage: bb showcase [options]"))
      (doseq [flag ["--dir" "--host" "--port" "--no-build" "--no-search" "--no-highlight"]]
        (is (str/includes? help flag) (str "missing " flag " in:\n" help)))
      (is (not (re-find internal-ref-re help)) (str "internal reference leaked in --help:\n" help))))
  (testing "-h shorthand also prints help and exits cleanly"
    (let [help (with-out-str (cli/showcase {:h true}))]
      (is (str/includes? help "Usage: bb showcase [options]"))))
  (testing "unknown option emits standard stderr warning"
    (is (= ["--bogus"] (cli/unknown-options #'cli/showcase {:bogus true :dir "showcase"})))))

;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.lint
  "Fast development-time static analysis (`bb lint`):
   1. Clojure static checks via `clj-kondo --parallel` across `src`, `test`, `support`
   2. Frontend & browser-harness JS/MJS syntax checks via Node.js (`vm.Script` / `node --check`)

   Loaded only by the `bb lint` task (`bb.edn`), never by `bb build`,
   `bb dev`, or `bb release`, preserving zero runtime dependencies."
  (:require [babashka.cli :as bcli]
            [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def ^:private default-clj-targets ["src" "test" "support"])
(def ^:private default-js-targets  ["src/clogem/theme/resources/js" "test/browser"])

(defn- clj-file? [f]
  (let [n (str/lower-case (str (fs/file-name f)))]
    (or (str/ends-with? n ".clj")
        (str/ends-with? n ".cljc")
        (str/ends-with? n ".edn"))))

(defn- js-file? [f]
  (let [n (str/lower-case (str (fs/file-name f)))]
    (or (str/ends-with? n ".js")
        (str/ends-with? n ".mjs")
        (str/ends-with? n ".cjs"))))

(defn- mjs-file? [f]
  (str/ends-with? (str/lower-case (str f)) ".mjs"))

(defn- collect-js-files
  [targets]
  (->> targets
       (mapcat (fn [t]
                 (let [pt (fs/path t)]
                   (cond
                     (not (fs/exists? pt)) []
                     (fs/regular-file? pt) (if (js-file? pt) [pt] [])
                     (fs/directory? pt)
                     (->> (concat (fs/glob pt "**.js")
                                  (fs/glob pt "**.mjs")
                                  (fs/glob pt "**.cjs"))
                          (remove #(some #{"node_modules" "dist"} (map str (fs/components %)))))
                     :else []))))
       (map str)
       distinct
       sort
       vec))

(defn- collect-clj-targets
  [targets]
  (->> targets
       (filter (fn [t]
                 (let [pt (fs/path t)]
                   (and (fs/exists? pt)
                        (or (fs/directory? pt) (clj-file? pt))))))
       vec))

(defn- missing-tool-msg
  [tool hint]
  (str "clogem-press lint: required developer tool `" tool "` was not found on PATH.\n"
       "  hint: " hint))

(defn- run-kondo
  [targets strict?]
  (if (empty? targets)
    {:exit 0 :out ""}
    (if-let [exe (some-> (fs/which "clj-kondo") str)]
      (let [fail-level (if strict? "warning" "error")
            cmd (into [exe "--parallel" "--fail-level" fail-level "--lint"] targets)
            res (apply p/shell {:continue true :out :string :err :string} cmd)]
        {:exit (:exit res)
         :out  (str/trim (str (:out res) (:err res)))})
      {:exit 1
       :err  (missing-tool-msg
              "clj-kondo"
              "Install clj-kondo (https://github.com/clj-kondo/clj-kondo/releases) and ensure it is on PATH.")})))

(def ^:private node-batch-script
  "const fs = require('node:fs');
const vm = require('node:vm');
const files = JSON.parse(process.argv[1]);
let bad = 0;
for (const f of files) {
  try {
    const src = fs.readFileSync(f, 'utf8').replace(/^#![^\\n]*\\n/, '\\n');
    new vm.Script(src, { filename: f });
  } catch (e) {
    bad++;
    process.stderr.write(`node --check failed: ${f}\\n${e && e.stack ? e.stack : e}\\n`);
  }
}
process.exit(bad ? 1 : 0);")

(defn- check-scripts-batch
  [node-exe script-files]
  (if (empty? script-files)
    {:exit 0 :err ""}
    (let [res (p/shell {:continue true :out :string :err :string}
                       node-exe "-e" node-batch-script (json/generate-string script-files))]
      {:exit (:exit res)
       :err  (str/trim (str (:out res) (:err res)))})))

(defn- check-one-mjs
  [node-exe file]
  (let [res (p/shell {:continue true :out :string :err :string} node-exe "--check" file)]
    {:file file
     :exit (:exit res)
     :err  (str/trim (str (:out res) (:err res)))}))

(defn- run-node-check
  [js-files]
  (if (empty? js-files)
    {:exit 0 :out ""}
    (if-let [node-exe (some-> (fs/which "node") str)]
      (let [mjs-files    (filterv mjs-file? js-files)
            script-files (filterv (complement mjs-file?) js-files)
            script-fut   (future (check-scripts-batch node-exe script-files))
            pool         (when (seq mjs-files)
                           (java.util.concurrent.Executors/newFixedThreadPool
                            (min 8 (count mjs-files))))
            mjs-results  (if pool
                           (try
                             (let [futs (mapv (fn [f]
                                                (.submit pool ^java.util.concurrent.Callable
                                                         (fn [] (check-one-mjs node-exe f))))
                                              mjs-files)]
                               (mapv #(.get ^java.util.concurrent.Future %) futs))
                             (finally
                               (.shutdown pool)))
                           [])
            script-res   @script-fut
            mjs-fails    (filterv #(not (zero? (:exit %))) mjs-results)]
        (if (and (zero? (:exit script-res)) (empty? mjs-fails))
          {:exit 0
           :out  (str "node --check: " (count js-files) " JS/MJS file(s) OK")}
          {:exit 1
           :err  (str/trim
                  (str (:err script-res)
                       (when (and (not (str/blank? (:err script-res))) (seq mjs-fails)) "\n")
                       (str/join "\n"
                                 (map (fn [{:keys [file err]}]
                                        (str "node --check failed: " file
                                             (when-not (str/blank? err) (str "\n" err))))
                                      mjs-fails))))}))
      {:exit 1
       :err  (missing-tool-msg
              "node"
              "Install Node.js >= 20 (https://nodejs.org/) so `node --check` can validate JS/MJS syntax.")})))

(def ^:private cli-spec
  {:strict {:desc "Fail on warnings as well as errors (clj-kondo --fail-level warning)."
            :coerce :boolean}
   :help   {:desc "Show usage help."
            :alias :h
            :coerce :boolean}})

(defn -main
  [& args]
  (let [t0     (System/nanoTime)
        parsed (bcli/parse-args args {:spec cli-spec})
        opts   (:opts parsed)
        paths  (vec (:args parsed))]
    (if (:help opts)
      (do (println "Usage: bb lint [--strict] [path ...]")
          (println)
          (println (bcli/format-opts {:spec cli-spec})))
      (let [missing (filterv #(not (fs/exists? (fs/path %))) paths)
            _       (when (seq missing)
                      (binding [*out* *err*]
                        (println (str "clogem-press lint: path does not exist: " (str/join ", " missing))))
                      (throw (ex-info "lint target missing" {:babashka/exit 1})))
            clj-targets (if (seq paths)
                          (collect-clj-targets paths)
                          (collect-clj-targets default-clj-targets))
            js-files    (if (seq paths)
                          (collect-js-files paths)
                          (collect-js-files default-js-targets))
            kondo-fut   (future (run-kondo clj-targets (boolean (:strict opts))))
            node-fut    (future (run-node-check js-files))
            kondo-res   @kondo-fut
            node-res    @node-fut
            elapsed-ms  (quot (- (System/nanoTime) t0) 1000000)]
        (when-not (str/blank? (:out kondo-res))
          (println (:out kondo-res)))
        (when-not (str/blank? (:err kondo-res))
          (binding [*out* *err*] (println (:err kondo-res))))
        (when-not (str/blank? (:out node-res))
          (println (:out node-res)))
        (when-not (str/blank? (:err node-res))
          (binding [*out* *err*] (println (:err node-res))))
        (println (format "bb lint completed in %d ms." elapsed-ms))
        (when (or (not (zero? (:exit kondo-res)))
                  (not (zero? (:exit node-res))))
          (throw (ex-info "lint checks failed" {:babashka/exit 1})))))))

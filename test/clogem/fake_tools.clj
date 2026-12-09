;; Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
(ns clogem.fake-tools
  "Stand-ins for the Pagefind binary and its release tarball, so `bb test`
  never touches the network (D-P3-8). Not a test namespace itself."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Windows native-exe stand-in support
;;
;; On Windows, CreateProcess cannot execute `#!/bin/sh` scripts, and
;; `clogem.tools` expects archive members named `*.exe`. We compile ONE tiny
;; C# 5 stub `.exe` once per JVM via Windows' built-in .NET Framework `csc.exe`,
;; and each fake binary is that stub with a UTF-8 config trailer appended after
;; the PE image (which the Windows PE loader and CLR ignore). That gives real
;; `.exe` binaries in ~0.2 ms each, with no cmd.exe wrapper, no extra child
;; process tree on destroy, exact `\n` UTF-8 output, and distinct SHA-256 bytes.

(def ^:private windows-trailer-marker "\nCLOGEM_FAKE_TOOL_V1:")

(def ^:private windows-stub-cs
  "using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;

class ClogemFakeTool {
    static readonly Encoding Utf8 = new UTF8Encoding(false);

    static string ReadTrailer() {
        byte[] b = File.ReadAllBytes(typeof(ClogemFakeTool).Assembly.Location);
        string m = new string(new char[] {
            '\\n','C','L','O','G','E','M','_','F','A','K','E','_','T','O','O','L','_','V','1',':'
        });
        byte[] mb = Utf8.GetBytes(m);
        for (int i = b.Length - mb.Length; i >= 0; i--) {
            bool ok = true;
            for (int j = 0; j < mb.Length; j++) {
                if (b[i + j] != mb[j]) { ok = false; break; }
            }
            if (ok) {
                int start = i + mb.Length;
                return Utf8.GetString(b, start, b.Length - start);
            }
        }
        return \"\";
    }

    static void AppendLineSafe(string path, string text) {
        byte[] data = Utf8.GetBytes(text);
        for (int attempt = 0; attempt < 200; attempt++) {
            try {
                // FileShare.Read serializes concurrent writers so .NET's userspace
                // FileMode.Append seek-to-EOF never lets two processes overwrite each other.
                using (var fs = new FileStream(path, FileMode.Append, FileAccess.Write, FileShare.Read)) {
                    fs.Write(data, 0, data.Length);
                    fs.Flush();
                }
                return;
            } catch (IOException) {
                Thread.Sleep(10);
            }
        }
        using (var fs = new FileStream(path, FileMode.Append, FileAccess.Write, FileShare.Read)) {
            fs.Write(data, 0, data.Length);
            fs.Flush();
        }
    }

    static string ReadUnixText(string path) {
        return File.ReadAllText(path, Utf8).Replace(\"\\r\\n\", \"\\n\");
    }

    static int RunBinary(string[] cfg) {
        int code = cfg.Length > 1 ? int.Parse(cfg[1]) : 0;
        string output = cfg.Length > 2 ? cfg[2] : \"\";
        if (output.Length > 0) {
            Console.Out.Write(output + \"\\n\");
        }
        return code;
    }

    static int RunPagefind(string[] cfg, string[] args) {
        int code = cfg.Length > 1 ? int.Parse(cfg[1]) : 0;
        int sleepMs = cfg.Length > 2 ? int.Parse(cfg[2]) : 0;
        string runsFile = cfg.Length > 3 ? cfg[3] : \"\";
        string output = cfg.Length > 4 ? cfg[4] : \"\";
        string dir = Path.GetDirectoryName(typeof(ClogemFakeTool).Assembly.Location);

        if (runsFile.Length > 0) {
            AppendLineSafe(runsFile, \"run\\n\");
        }
        File.WriteAllText(Path.Combine(dir, \"args.txt\"), string.Join(\"\\n\", args) + \"\\n\", Utf8);
        Console.Out.Write(output + \"\\n\");
        Console.Out.Flush();

        if (code != 0) {
            if (sleepMs > 0) Thread.Sleep(sleepMs);
            Console.Error.Write(\"boom\\n\");
            return code;
        }

        string site = \"\";
        string sub = \"pagefind\";
        string outp = \"\";
        for (int i = 0; i < args.Length; i++) {
            if (args[i] == \"--site\" && i + 1 < args.Length) { site = args[++i]; }
            else if (args[i] == \"--output-subdir\" && i + 1 < args.Length) { sub = args[++i]; }
            else if (args[i] == \"--output-path\" && i + 1 < args.Length) { outp = args[++i]; }
        }
        if (site.Length == 0 && outp.Length == 0) {
            Console.Error.Write(\"fake pagefind: --site is required\\n\");
            return 2;
        }
        string b = outp.Length > 0 ? outp : Path.Combine(site, sub);
        Directory.CreateDirectory(b);
        File.WriteAllBytes(Path.Combine(b, \"pagefind-component-ui.js\"), new byte[0]);
        File.WriteAllBytes(Path.Combine(b, \"pagefind-component-ui.css\"), new byte[0]);
        File.WriteAllText(Path.Combine(b, \"pagefind-entry.json\"),
            \"{\\\"version\\\":\\\"fake\\\",\\\"languages\\\":{\\\"en\\\":{\\\"page_count\\\":2},\\\"ta\\\":{\\\"page_count\\\":1}}}\\n\",
            Utf8);
        if (sleepMs > 0) Thread.Sleep(sleepMs);
        return 0;
    }

    static int RunChroma(string[] cfg, string[] args) {
        int code = cfg.Length > 1 ? int.Parse(cfg[1]) : 0;
        bool splitWrong = cfg.Length > 2 && cfg[2] == \"1\";
        int stylesExit = cfg.Length > 3 ? int.Parse(cfg[3]) : 0;
        int lexerSleepMs = cfg.Length > 4 ? int.Parse(cfg[4]) : 0;
        string dir = Path.GetDirectoryName(typeof(ClogemFakeTool).Assembly.Location);

        AppendLineSafe(Path.Combine(dir, \"calls.txt\"), string.Join(\" \", args) + \"\\n\");
        AppendLineSafe(Path.Combine(dir, \"cwd.txt\"), Environment.CurrentDirectory + \"\\n\");

        if (args.Length > 0 && args[0] == \"--version\") {
            Console.Out.Write(\"2.27.0-fake\\n\");
            return 0;
        }
        if (args.Length > 0 && args[0] == \"--list\") {
            Console.Out.Write(ReadUnixText(Path.Combine(dir, \"chroma-2.27.0-list.txt\")));
            return 0;
        }

        bool styles = false;
        string style = \"\";
        bool hasLexer = false;
        var files = new List<string>();
        foreach (string a in args) {
            if (a == \"--html-styles\") { styles = true; }
            else if (a.StartsWith(\"--style=\")) { style = a.Substring(\"--style=\".Length); }
            else if (a.StartsWith(\"--lexer=\")) { hasLexer = true; }
            else if (!a.StartsWith(\"-\")) { files.Add(a); }
        }

        if (styles) {
            if (stylesExit != 0) {
                Console.Error.Write(\"fake chroma: no styles\\n\");
                return stylesExit;
            }
            string css = style == \"github-dark\" ? \"github-dark.css\" : \"github.css\";
            Console.Out.Write(ReadUnixText(Path.Combine(dir, css)));
            return 0;
        }

        if (hasLexer && lexerSleepMs > 0) {
            Thread.Sleep(lexerSleepMs);
        }

        if (code != 0) {
            Console.Error.Write(\"fake chroma: boom\\n\");
            return code;
        }

        foreach (string f in files) {
            Console.Out.Write(\"<pre class=\\\"chroma\\\"><code>\");
            using (var sr = new StreamReader(f, Utf8)) {
                string line;
                while ((line = sr.ReadLine()) != null) {
                    string s = line
                        .Replace(\"&\", \"&amp;\")
                        .Replace(\"<\", \"&lt;\")
                        .Replace(\">\", \"&gt;\")
                        .Replace(\"\\\"\", \"&#34;\")
                        .Replace(\"defn\", \"<span class=\\\"k\\\">defn</span>\");
                    Console.Out.Write(\"<span class=\\\"line\\\"><span class=\\\"cl\\\">\" + s + \"\\n</span></span>\");
                }
            }
            Console.Out.Write(\"</code></pre>\");
        }
        if (splitWrong) {
            Console.Out.Write(\"<pre class=\\\"chroma\\\"><code></code></pre>\");
        }
        return 0;
    }

    static int Main(string[] args) {
        Console.OutputEncoding = Utf8;
        string trailer = ReadTrailer();
        string[] cfg = trailer.Split('\\0');
        string mode = cfg.Length > 0 ? cfg[0] : \"\";
        if (mode == \"BINARY\") return RunBinary(cfg);
        if (mode == \"PAGEFIND\") return RunPagefind(cfg, args);
        if (mode == \"CHROMA\") return RunChroma(cfg, args);
        return 0;
    }
}
")

(defn- find-csc []
  (let [win (or (System/getenv "SystemRoot") (System/getenv "WINDIR") "C:\\Windows")
        candidates [(fs/path win "Microsoft.NET" "Framework64" "v4.0.30319" "csc.exe")
                    (fs/path win "Microsoft.NET" "Framework" "v4.0.30319" "csc.exe")]]
    (or (some #(when (fs/regular-file? %) (str %)) candidates)
        (some-> (fs/which "csc") str)
        (throw (ex-info "clogem.fake-tools: could not find Windows csc.exe to build fake test binaries" {})))))

(def ^:private windows-stub-bytes
  (delay
    (let [dir (fs/create-temp-dir {:prefix "clogem-fake-stub"})
          cs  (fs/path dir "stub.cs")
          exe (fs/path dir "stub.exe")]
      (try
        (spit (fs/file cs) windows-stub-cs)
        (let [{:keys [exit out err]}
              (p/shell {:out :string :err :string :continue true}
                       (find-csc) "/nologo" "/optimize+" (str "/out:" exe) (str cs))]
          (when-not (zero? exit)
            (throw (ex-info (str "clogem.fake-tools: csc.exe failed (exit " exit "): " out err) {})))
          (fs/read-all-bytes exe))
        (finally (fs/delete-tree dir))))))

(defn- write-windows-stub!
  [f fields]
  (fs/create-dirs (fs/parent f))
  (let [^bytes base    @windows-stub-bytes
        ^bytes trailer (.getBytes (str windows-trailer-marker (str/join "\u0000" (map str fields)) "\u0000") "UTF-8")
        out            (byte-array (+ (alength base) (alength trailer)))]
    (System/arraycopy base 0 out 0 (alength base))
    (System/arraycopy trailer 0 out (alength base) (alength trailer))
    (fs/write-bytes f out)
    f))

(defn- tar-gz!
  "Create gzipped tar `tgz` from `members` inside `stage`, writing to stdout so
  tar never interprets a Windows drive letter as `host:path`."
  [stage tgz members]
  (apply p/shell {:dir (str stage) :out (fs/file tgz)} "tar" "-czf" "-" members))

(defn fake-exit-binary!
  "Write an executable stand-in into `dir` named `base-name` (with `.exe` on
  Windows) that prints `output` (when non-empty) and exits `exit`. Returns its
  path as a string."
  [dir base-name exit & {:keys [output] :or {output ""}}]
  (let [fname (if (and (fs/windows?) (not (str/ends-with? (str/lower-case base-name) ".exe")))
                (str base-name ".exe")
                base-name)
        f     (fs/path dir fname)]
    (fs/create-dirs dir)
    (if (fs/windows?)
      (write-windows-stub! f ["BINARY" exit output])
      (do (spit (fs/file f)
                (str "#!/bin/sh\n"
                     (when (seq output) (str "echo '" output "'\n"))
                     "exit " exit "\n"))
          (fs/set-posix-file-permissions f "rwxr-xr-x")))
    (str f)))

;; ---------------------------------------------------------------------------
;; Pagefind stand-in

(defn fake-pagefind!
  "Write an executable `pagefind_extended` stand-in into `dir` and return its
  path. It records its arguments in `args.txt` beside itself, writes the
  bundle files the theme links to plus a `pagefind-entry.json` under
  `<--site>/<--output-subdir>/` (or `--output-path`, as `bb dev` passes), prints `output`, and exits `exit`. Without
  `--site` (or `--output-path`) it writes no bundle and exits 2: an empty site would otherwise
  mean `/pagefind`, at the filesystem root."
  [dir & {:keys [exit output sleep-ms runs-file] :or {exit 0 output "fake pagefind ran" sleep-ms 0}}]
  (let [fname (if (fs/windows?) "pagefind_extended.exe" "pagefind_extended")
        f     (fs/path dir fname)]
    (fs/create-dirs dir)
    (if (fs/windows?)
      (write-windows-stub! f ["PAGEFIND" exit (or sleep-ms 0) (or runs-file "") output])
      (do
        (spit (fs/file f)
              (str/join
               "\n"
               (remove nil?
                       ["#!/bin/sh"
                        (when runs-file (str "echo run >> '" runs-file "'"))
                        "printf '%s\\n' \"$@\" > \"$(dirname \"$0\")/args.txt\""
                        (str "echo '" output "'")
                        (if (zero? exit)
                          (str/join
                           "\n"
                           (remove nil?
                                   ["site=''; sub=pagefind; outp=''"
                                    "while [ $# -gt 0 ]; do"
                                    "  case \"$1\" in --site) site=\"$2\"; shift;; --output-subdir) sub=\"$2\"; shift;; --output-path) outp=\"$2\"; shift;; esac"
                                    "  shift"
                                    "done"
                                    "if [ -z \"$site\" ] && [ -z \"$outp\" ]; then echo 'fake pagefind: --site is required' >&2; exit 2; fi"
                                    "b=\"$site/$sub\"; if [ -n \"$outp\" ]; then b=\"$outp\"; fi"
                                    "mkdir -p \"$b\""
                                    ": > \"$b/pagefind-component-ui.js\""
                                    ": > \"$b/pagefind-component-ui.css\""
                                    "echo '{\"version\":\"fake\",\"languages\":{\"en\":{\"page_count\":2},\"ta\":{\"page_count\":1}}}' > \"$b/pagefind-entry.json\""
                                    (when (pos? (or sleep-ms 0))
                                      (str "sleep " (/ (double sleep-ms) 1000.0)))
                                    "exit 0"]))
                          (str (when (pos? (or sleep-ms 0))
                                 (str "sleep " (/ (double sleep-ms) 1000.0) "\n"))
                               "echo 'boom' >&2\nexit " exit))
                        ""])))
        (fs/set-posix-file-permissions f "rwxr-xr-x")))
    (str f)))

(defn args-of
  "The arguments the fake binary at `bin` was last run with, or nil."
  [bin]
  (let [f (fs/path (fs/parent bin) "args.txt")]
    (when (fs/exists? f) (str/split-lines (slurp (fs/file f))))))

(defn fake-tarball!
  "A `.tar.gz` holding a fake `pagefind_extended` at its root, as the release
  assets do. Returns its path. `opts` go to `fake-pagefind!` — a distinct
  `:output` makes a distinct binary."
  [dir & opts]
  (let [stage  (fs/path dir "stage")
        member (if (fs/windows?) "pagefind_extended.exe" "pagefind_extended")
        tgz    (fs/path dir "fake.tar.gz")]
    (apply fake-pagefind! stage opts)
    (fs/delete-if-exists (fs/path stage "args.txt"))
    (tar-gz! stage tgz [member])
    (str tgz)))

(defn symlink-tarball!
  "A `.tar.gz` whose `pagefind_extended` is a symbolic link to `target`."
  [dir target]
  (let [stage  (fs/path dir "stage-link")
        member (if (fs/windows?) "pagefind_extended.exe" "pagefind_extended")
        tgz    (fs/path dir "link.tar.gz")]
    (fs/create-dirs stage)
    (fs/create-sym-link (fs/path stage member) target)
    (tar-gz! stage tgz [member])
    (str tgz)))

(defn read-fragments
  "Every Pagefind fragment under `<out>/pagefind/fragment/`, parsed: gzip,
  then a `pagefind_dcd` signature, then the JSON of one indexed page —
  {:url :content :filters :meta …}, with `:lang` from the file name. The
  content is exactly the text Pagefind indexed, so a word glued to its
  neighbour shows up here as it does in search."
  [out]
  (for [f (sort (map str (fs/glob (fs/path out "pagefind" "fragment") "*.pf_fragment")))]
    (with-open [in (java.util.zip.GZIPInputStream. (io/input-stream (fs/file f)))]
      (let [s (slurp in :encoding "UTF-8")]
        (assoc (json/parse-string (subs s (str/index-of s "{")) true)
               :lang (first (str/split (str (fs/file-name f)) #"_")))))))

(defn- fake-binary!
  "An executable binary at `f` that prints `output`."
  [f output]
  (fs/create-dirs (fs/parent f))
  (if (fs/windows?)
    (write-windows-stub! f ["BINARY" 0 output])
    (do (spit (fs/file f) (str "#!/bin/sh\necho '" output "'\n"))
        (fs/set-posix-file-permissions f "rwxr-xr-x")))
  f)

(defn fake-tool-archive!
  "A release archive for the `clogem.tools` descriptor `tool` holding a fake
  binary named for `platform` that prints `output`, laid out as upstream
  ships it: Pagefind's and Chroma's are .tar.gz (Chroma's root also holds
  COPYING and README.md), the fswatcher pod's a zip whose single member is
  the binary. `:extra-zip-entries` adds {name → content} entries to a zip.
  Returns the archive's path."
  [dir tool platform & {:keys [output extra-zip-entries] :or {output "fake tool ran"}}]
  (let [member ((:member tool) platform)
        stage  (fs/path dir (str "stage-" (name (:id tool))))]
    (fs/create-dirs stage)
    (fake-binary! (fs/path stage member) output)
    (case (:archive tool)
      :zip
      (let [zip (fs/path dir (str (name (:id tool)) ".zip"))]
        (with-open [zout (java.util.zip.ZipOutputStream. (io/output-stream (fs/file zip)))]
          (doseq [[n content] extra-zip-entries]
            (.putNextEntry zout (java.util.zip.ZipEntry. ^String n))
            (.write zout (.getBytes (str content) "UTF-8"))
            (.closeEntry zout))
          (.putNextEntry zout (java.util.zip.ZipEntry. ^String member))
          (.write zout (fs/read-all-bytes (fs/path stage member)))
          (.closeEntry zout))
        (str zip))
      (let [tgz   (fs/path dir (str (name (:id tool)) ".tar.gz"))
            extra (when (= :chroma (:id tool))
                    (spit (fs/file stage "COPYING") "MIT\n")
                    (spit (fs/file stage "README.md") "chroma\n")
                    ["COPYING" "README.md"])]
        (tar-gz! stage tgz (concat extra [member]))
        (str tgz)))))

;; ---------------------------------------------------------------------------
;; A stand-in for Chroma (Phase 4 C)

(def highlight-fixtures
  "Real Chroma 2.27.0 output, captured once: `--list` and the two styles'
  `--html --html-styles`. The fake serves them, so a fake build ships the
  same highlight.css a real one does."
  "test/fixtures/highlight")

(defn fake-chroma!
  "Write an executable `chroma` stand-in into `dir` and return its path. It
  answers `--version`; `--list` with the captured real listing;
  `--html --html-styles --style=S` with the captured `github` or
  `github-dark` CSS; and `--lexer=L --html --html-only f…` with one
  `<pre class=\"chroma\"><code>…</code></pre>` per file, one
  `<span class=\"line\"><span class=\"cl\">` per line, escaped, with the
  word `defn` wrapped in `<span class=\"k\">` so a test can see a token.
  Every run appends its arguments to `calls.txt` and its working
  directory to `cwd.txt` beside itself. `:exit` makes the highlighting
  runs (not `--list`) fail with that status; `:split-wrong` makes them
  print one block too many; `:styles-exit` makes `--html-styles` fail;
  `:lexer-sleep-ms` pauses highlighting runs before exiting."
  [dir & {:keys [exit split-wrong styles-exit lexer-sleep-ms]}]
  (let [fname (if (fs/windows?) "chroma.exe" "chroma")
        f     (fs/path dir fname)]
    (fs/create-dirs dir)
    (doseq [n ["chroma-2.27.0-list.txt" "github.css" "github-dark.css"]]
      (fs/copy (fs/path highlight-fixtures n) (fs/path dir n) {:replace-existing true}))
    (if (fs/windows?)
      (write-windows-stub! f ["CHROMA"
                              (or exit 0)
                              (if split-wrong "1" "0")
                              (or styles-exit 0)
                              (or lexer-sleep-ms 0)])
      (do
        (spit (fs/file f)
              (str/join
               "\n"
               ["#!/bin/sh"
                "d=$(cd \"$(dirname \"$0\")\" && pwd)"
                "printf '%s\\n' \"$*\" >> \"$d/calls.txt\""
                "pwd >> \"$d/cwd.txt\""
                "case \"$1\" in"
                "  --version) echo '2.27.0-fake'; exit 0;;"
                "  --list) cat \"$d/chroma-2.27.0-list.txt\"; exit 0;;"
                "esac"
                "styles=''; style=''; files=''; has_lexer=''"
                "for a in \"$@\"; do"
                "  case \"$a\" in"
                "    --html-styles) styles=1;;"
                "    --style=*) style=\"${a#--style=}\";;"
                "    --lexer=*) has_lexer=1;;"
                "    -*) ;;"
                "    *) files=\"$files $a\";;"
                "  esac"
                "done"
                "if [ -n \"$styles\" ]; then"
                (if styles-exit (str "  echo 'fake chroma: no styles' >&2; exit " styles-exit) ":")
                "  if [ \"$style\" = github-dark ]; then cat \"$d/github-dark.css\"; else cat \"$d/github.css\"; fi"
                "  exit 0"
                "fi"
                (if (pos? (or lexer-sleep-ms 0))
                  (str "if [ -n \"$has_lexer\" ]; then sleep " (/ (double lexer-sleep-ms) 1000.0) "; fi")
                  ":")
                (if exit (str "echo 'fake chroma: boom' >&2; exit " exit) ":")
                "for f in $files; do"
                "  printf '<pre class=\"chroma\"><code>'"
                "  awk '{ gsub(/&/, \"\\\\&amp;\"); gsub(/</, \"\\\\&lt;\"); gsub(/>/, \"\\\\&gt;\"); gsub(/\"/, \"\\\\&#34;\");"
                "        gsub(/defn/, \"<span class=\\\"k\\\">defn</span>\");"
                "        printf \"<span class=\\\"line\\\"><span class=\\\"cl\\\">%s\\n</span></span>\", $0 }' \"$f\""
                "  printf '</code></pre>'"
                "done"
                (if split-wrong "printf '<pre class=\"chroma\"><code></code></pre>'" ":")
                "exit 0"
                ""]))
        (fs/set-posix-file-permissions f "rwxr-xr-x")))
    (str f)))

(defn chroma-calls
  "The argument lines the fake chroma at `bin` was run with, in order."
  [bin]
  (let [f (fs/path (fs/parent bin) "calls.txt")]
    (if (fs/exists? f) (str/split-lines (slurp (fs/file f))) [])))

(defn chroma-runs
  "Only the highlighting runs (`--lexer=…`) of the fake at `bin`."
  [bin]
  (filterv #(str/starts-with? % "--lexer=") (chroma-calls bin)))

(defn delete-tree!
  "Delete `p`, retrying briefly on Windows `IOException` (e.g.
  `AccessDeniedException` when a freshly exited `.exe` or antivirus scan
  briefly holds a file lock after a subprocess exits)."
  [p]
  (if-not (fs/windows?)
    (fs/delete-tree p)
    (loop [attempt 0]
      (let [err (try (fs/delete-tree p {:force true}) nil
                     (catch java.io.IOException e e))]
        (when err
          (if (< attempt 30)
            (do (Thread/sleep 100) (recur (inc attempt)))
            (throw err)))))))

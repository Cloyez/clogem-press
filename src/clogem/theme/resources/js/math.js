/* Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE). */
/* clogem-press — self-hosted KaTeX math initializer (`:markdown :math`).
 *
 * Loaded ONLY on pages containing `.clogem-math-inline` or `.clogem-math-block`
 * (or multi-variant articles where at least one variant contains math).
 * Renders raw TeX textContent (which doubles as clean readable no-JS fallback)
 * with `throwOnError: false`, honours `:equation-numbering` (`none|ams|all`)
 * and `:macros` / `:physics-macros`, exposes `window.clogem.renderMath(rootEl)`,
 * and re-renders automatically on `clogem:article-lang-change`.
 */
(function () {
  "use strict";

  var ns = (window.clogem = window.clogem || {});

  function readConfig() {
    var el = document.getElementById("clogem-math-data");
    if (!el) return { equationNumbering: "none", macros: {} };
    try {
      var parsed = JSON.parse(el.textContent || "{}");
      return {
        equationNumbering: parsed.equationNumbering || "none",
        macros: parsed.macros && typeof parsed.macros === "object" ? parsed.macros : {}
      };
    } catch (e) {
      return { equationNumbering: "none", macros: {} };
    }
  }

  var TOP_AMS_ENV_RE = /^\s*\\begin\{(?:equation|align|gather|alignat|CD)\*?\}/;

  function normalizeDisplayTex(rawTex, numbering) {
    var tex = String(rawTex || "")
      .replace(/\\begin\{multline\*\}/g, "\\begin{gather*}")
      .replace(/\\end\{multline\*\}/g, "\\end{gather*}")
      .replace(/\\begin\{multline\}/g, "\\begin{gather}")
      .replace(/\\end\{multline\}/g, "\\end{gather}");
    if (numbering === "all" && tex.trim() && !TOP_AMS_ENV_RE.test(tex)) {
      return "\\begin{equation}\n" + tex + "\n\\end{equation}";
    }
    return tex;
  }

  function collectMathNodes(root) {
    var out = [];
    if (!root) return out;
    if (root.nodeType === 1 && root.classList &&
        (root.classList.contains("clogem-math-inline") ||
         root.classList.contains("clogem-math-block"))) {
      out.push(root);
    }
    if (root.querySelectorAll) {
      var list = root.querySelectorAll(".clogem-math-inline, .clogem-math-block");
      for (var i = 0; i < list.length; i++) out.push(list[i]);
    }
    return out;
  }

  function renderMath(rootEl) {
    if (typeof window.katex === "undefined" || typeof window.katex.render !== "function") {
      return;
    }
    var cfg = readConfig();
    var numbering = cfg.equationNumbering;
    var macros = {};
    var baseMacros = cfg.macros;
    var keys = Object.keys(baseMacros);
    for (var k = 0; k < keys.length; k++) {
      macros[keys[k]] = baseMacros[keys[k]];
    }

    var nodes = collectMathNodes(rootEl || document);
    for (var i = 0; i < nodes.length; i++) {
      var el = nodes[i];
      if (el.getAttribute("data-math-rendered") === "1") continue;
      var raw = el.getAttribute("data-math-raw");
      if (raw === null) {
        raw = el.textContent || "";
        el.setAttribute("data-math-raw", raw);
      }
      var isBlock = el.classList.contains("clogem-math-block");
      if (isBlock && numbering === "none") {
        el.classList.add("clogem-math-no-num");
      } else {
        el.classList.remove("clogem-math-no-num");
      }
      var tex = isBlock ? normalizeDisplayTex(raw, numbering) : raw;
      window.katex.render(tex, el, {
        displayMode: isBlock,
        throwOnError: false,
        macros: macros
      });
      el.setAttribute("data-math-rendered", "1");
    }
  }

  ns.renderMath = renderMath;

  document.addEventListener("clogem:article-lang-change", function (e) {
    var target = (e && e.detail && e.detail.article) || document;
    renderMath(target);
  });

  renderMath(document);
})();

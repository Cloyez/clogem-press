/* clogem-press — the code block copy button (DESIGN.md §11.3 item 10).
 *
 * Vanilla, vendored, no dependencies (D-6). Shipped only when
 * :highlight :copy-button is on, and loaded on pages with code blocks (or
 * multi-language articles where another variant holds one). Exposes
 * `window.clogem.initCode` so dynamic article language switching can attach
 * copy buttons to newly swapped `pre.clogem-code` blocks.
 */
(function () {
  "use strict";
  if (!navigator.clipboard || typeof navigator.clipboard.writeText !== "function") return;
  var ns = (window.clogem = window.clogem || {});
  var SVG = "http://www.w3.org/2000/svg";
  var status = null;

  function icon(href) {
    var svg = document.createElementNS(SVG, "svg");
    svg.setAttribute("class", "clogem-icon");
    svg.setAttribute("width", "1em");
    svg.setAttribute("height", "1em");
    svg.setAttribute("aria-hidden", "true");
    svg.setAttribute("focusable", "false");
    var use = document.createElementNS(SVG, "use");
    use.setAttribute("href", href);
    svg.appendChild(use);
    return svg;
  }

  function initCode() {
    var el = document.getElementById("clogem-code-data");
    if (!el) return;
    var data;
    try { data = JSON.parse(el.textContent); } catch (e) { return; }
    var icons = data.icons || {};

    function show(btn, copied) {
      var label = copied ? data.copied : data.copy;
      while (btn.firstChild) btn.removeChild(btn.firstChild);
      btn.appendChild(icon(copied ? icons.check : icons.copy));
      btn.setAttribute("aria-label", label);
      btn.title = label;
      btn.classList.toggle("is-copied", copied);
    }

    var blocks = document.querySelectorAll("pre.clogem-code");
    if (!blocks.length) return;
    if (!status) {
      status = document.querySelector(".clogem-code-status");
      if (!status) {
        status = document.createElement("span");
        status.className = "clogem-visually-hidden clogem-code-status";
        status.setAttribute("role", "status");
        status.setAttribute("aria-live", "polite");
        document.body.appendChild(status);
      }
    }

    Array.prototype.forEach.call(blocks, function (pre) {
      var code = pre.querySelector("code");
      if (!code || pre.querySelector(":scope > .clogem-copy")) return;
      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "clogem-copy";
      show(btn, false);
      var timer = null;
      btn.addEventListener("click", function () {
        navigator.clipboard.writeText(code.textContent).then(function () {
          show(btn, true);
          status.textContent = "";
          status.textContent = data.copied;
          clearTimeout(timer);
          timer = setTimeout(function () { show(btn, false); status.textContent = ""; }, 2000);
        }, function () { /* denied: leave the button as it is */ });
      });
      pre.appendChild(btn);
      pre.classList.add("has-copy");
    });
  }

  ns.initCode = initCode;
  initCode();
})();

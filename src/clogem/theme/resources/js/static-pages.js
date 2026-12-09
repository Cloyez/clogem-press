/* clogem-press: hash-prefix (#/ or #/cv/) full-viewport static page router.
 * Shipped and linked only when a site configures at least one :mode :hash
 * entry in :static-pages. Never matches normal Markdown heading anchors
 * (#heading-slug has no leading slash after #). */
(function () {
  "use strict";

  var holder = document.querySelector(".clogem-static-mounts[data-mounts]");
  if (!holder) return;

  var mounts;
  try {
    mounts = JSON.parse(holder.getAttribute("data-mounts") || "[]");
  } catch (_e) {
    return;
  }
  if (!Array.isArray(mounts) || mounts.length === 0) return;

  // Longest prefix first so "#/cv/" wins over "#/".
  mounts = mounts.slice().sort(function (a, b) {
    return String(b.prefix || "").length - String(a.prefix || "").length;
  });

  var backLabel = holder.getAttribute("data-back-label") || "\u2190 Blog";
  var root = document.documentElement;
  var initialTitle = document.title;
  var overlay = null;
  var frame = null;
  var backLink = null;
  var currentSrc = null;

  function matchHash(hash) {
    if (!hash || hash.indexOf("#/") !== 0) return null;
    for (var i = 0; i < mounts.length; i++) {
      var m = mounts[i];
      var p = String(m.prefix || "");
      if (p === "#/") {
        return { mount: m, tail: hash.slice(2) };
      }
      var bare = p.replace(/\/$/, "");
      if (hash === bare) {
        return { mount: m, tail: "" };
      }
      if (hash.indexOf(p) === 0) {
        return { mount: m, tail: hash.slice(p.length) };
      }
    }
    return null;
  }

  function safeTail(tail) {
    if (!tail) return "";
    if (/(^|\/)\.\.(\/|$)|^[a-zA-Z][a-zA-Z0-9+.-]*:|^\/\/|\\/.test(tail)) {
      return "";
    }
    return tail;
  }

  function buildFrameSrc(mount, rawTail) {
    var base = String(mount.src || "");
    var tail = safeTail(rawTail);
    if (!tail) return base;
    if (tail.charAt(0) === "#") return base + tail;
    if (tail.indexOf("/") !== -1 || /\.[a-zA-Z0-9]+($|[?#])/.test(tail)) {
      return base + tail;
    }
    return base + "#" + tail;
  }

  function teardown() {
    if (overlay && overlay.parentNode) {
      overlay.parentNode.removeChild(overlay);
    }
    overlay = null;
    frame = null;
    backLink = null;
    currentSrc = null;
    root.classList.remove("clogem-static-open");
    document.title = initialTitle;
  }

  function closeToBlog(e) {
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    teardown();
    var cleanUrl = window.location.pathname + window.location.search;
    if (window.history && window.history.pushState) {
      window.history.pushState("", document.title, cleanUrl);
    } else {
      window.location.hash = "";
    }
  }

  function ensureOverlay(mount) {
    var label = String(mount.label || mount.id || "Static Page");
    var homeHref = String(mount.home || (window.location.pathname + window.location.search) || "/");
    if (!overlay) {
      overlay = document.createElement("div");
      overlay.className = "clogem-static-overlay";
      overlay.setAttribute("role", "region");

      frame = document.createElement("iframe");
      frame.className = "clogem-static-frame";

      backLink = document.createElement("a");
      backLink.className = "clogem-static-back";
      backLink.textContent = backLabel;
      backLink.addEventListener("click", closeToBlog);

      overlay.appendChild(frame);
      overlay.appendChild(backLink);
      (document.body || root).appendChild(overlay);
    }
    overlay.setAttribute("aria-label", label);
    frame.setAttribute("title", label);
    backLink.setAttribute("href", homeHref);
    backLink.setAttribute("title", backLabel);
  }

  function sync() {
    var hit = matchHash(window.location.hash);
    if (!hit) {
      if (overlay) teardown();
      return;
    }
    if (!overlay) {
      initialTitle = document.title;
    }
    root.classList.add("clogem-static-open");
    ensureOverlay(hit.mount);
    var nextSrc = buildFrameSrc(hit.mount, hit.tail);
    if (currentSrc !== nextSrc) {
      frame.setAttribute("src", nextSrc);
      currentSrc = nextSrc;
    }
    if (hit.mount.label) {
      document.title = String(hit.mount.label);
    }
  }

  window.addEventListener("hashchange", sync);
  window.addEventListener("popstate", sync);
  sync();
})();

/* Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE). */
/* Interactive bottom-left theme preset switcher (`:theme :presets`).
 * Persists reader selection purely via the `?theme=<id>` URL query parameter
 * (`history.replaceState` + same-origin internal link propagation), keeping
 * zero browser storage keys. */
(function () {
  "use strict";
  window.clogem = window.clogem || {};
  var root = document.documentElement;
  var picker = document.querySelector(".clogem-theme-picker");
  if (!picker || !root) return;

  var details = picker.querySelector(".clogem-theme-picker__details");
  var trigger = picker.querySelector(".clogem-theme-picker__trigger");
  var menu = picker.querySelector(".clogem-theme-picker__menu");
  var currentLabelEl = trigger && trigger.querySelector(".clogem-theme-picker__current");
  var triggerSurface = trigger && trigger.querySelector(".clogem-theme-picker__surface");
  var triggerSwatch = trigger && trigger.querySelector(".clogem-theme-picker__swatch");
  var defaultTheme = picker.getAttribute("data-default-theme") || root.getAttribute("data-theme") || "default";
  var labelTemplate = picker.getAttribute("data-label") || "Theme: {{theme}}";

  var optionNodes = picker.querySelectorAll ? picker.querySelectorAll("a[data-clogem-theme]") : [];
  var options = [];
  var byId = Object.create(null);
  for (var i = 0; i < optionNodes.length; i++) {
    var opt = optionNodes[i];
    var id = opt.getAttribute("data-clogem-theme");
    if (id) {
      options.push(opt);
      byId[id] = opt;
    }
  }
  if (!options.length) return;

  var activeTheme = defaultTheme;

  function hasTheme(id) {
    return Boolean(id && Object.prototype.hasOwnProperty.call(byId, id));
  }

  function readThemeParam(search) {
    var s = String(search || "").replace(/^\?/, "");
    if (!s) return null;
    var parts = s.split("&");
    for (var j = 0; j < parts.length; j++) {
      if (!parts[j]) continue;
      var eq = parts[j].indexOf("=");
      var rawK = eq >= 0 ? parts[j].slice(0, eq) : parts[j];
      var rawV = eq >= 0 ? parts[j].slice(eq + 1) : "";
      try {
        if (decodeURIComponent(rawK.replace(/\+/g, " ")) === "theme") {
          var val = decodeURIComponent(rawV.replace(/\+/g, " "));
          return hasTheme(val) ? val : null;
        }
      } catch (_e) {
        return null;
      }
    }
    return null;
  }

  function writeThemeSearch(search, themeId) {
    var s = String(search || "").replace(/^\?/, "");
    var kept = [];
    if (s) {
      var parts = s.split("&");
      for (var j = 0; j < parts.length; j++) {
        if (!parts[j]) continue;
        var eq = parts[j].indexOf("=");
        var rawK = eq >= 0 ? parts[j].slice(0, eq) : parts[j];
        var key = rawK;
        try { key = decodeURIComponent(rawK.replace(/\+/g, " ")); } catch (_e) {}
        if (key !== "theme") kept.push(parts[j]);
      }
    }
    if (themeId && themeId !== defaultTheme) {
      kept.push("theme=" + encodeURIComponent(themeId));
    }
    return kept.length ? "?" + kept.join("&") : "";
  }

  function isHtmlPath(pathname) {
    var p = String(pathname || "/");
    if (!p || p.slice(-1) === "/") return true;
    var last = p.split("/").pop() || "";
    if (/\.html?$/i.test(last)) return true;
    return last.indexOf(".") === -1;
  }

  function rewriteInternalHref(rawHref, themeId) {
    if (!rawHref) return null;
    var trimmed = String(rawHref);
    if (!trimmed ||
        trimmed.charAt(0) === "#" ||
        /^(?:mailto:|tel:|javascript:|data:|blob:)/i.test(trimmed)) {
      return null;
    }
    try {
      var base = (window.location && window.location.href) || "http://localhost/";
      var u = new URL(trimmed, base);
      var baseUrl = new URL(base);
      if (u.origin !== baseUrl.origin) return null;
      if (!isHtmlPath(u.pathname)) return null;
      var nextSearch = writeThemeSearch(u.search, themeId);
      return u.pathname + nextSearch + (u.hash || "");
    } catch (_e) {
      return null;
    }
  }

  function shouldPropagateAnchor(a) {
    if (!a || !a.getAttribute) return false;
    if (a.hasAttribute("data-clogem-theme") ||
        a.hasAttribute("data-static-id") ||
        a.hasAttribute("data-static-hash") ||
        a.hasAttribute("data-article-lang") ||
        a.hasAttribute("download")) {
      return false;
    }
    var target = a.getAttribute("target");
    if (target && target !== "_self") return false;
    return true;
  }

  function syncInternalLinks(themeId) {
    if (!document.querySelectorAll) return;
    var links = document.querySelectorAll("a[href]");
    for (var k = 0; k < links.length; k++) {
      var a = links[k];
      if (!shouldPropagateAnchor(a)) continue;
      var orig = a.getAttribute("data-clogem-orig-href");
      if (orig == null) {
        orig = a.getAttribute("href") || "";
        a.setAttribute("data-clogem-orig-href", orig);
      }
      var updated = rewriteInternalHref(orig, themeId);
      if (updated != null) {
        a.setAttribute("href", updated);
      }
    }
  }

  function closeMenu(refocus) {
    if (!details) return;
    details.open = false;
    if (details.removeAttribute) details.removeAttribute("open");
    if (refocus && trigger && trigger.focus) trigger.focus();
  }

  function applyTheme(id, updateHistory) {
    var targetId = hasTheme(id) ? id : (hasTheme(defaultTheme) ? defaultTheme : options[0].getAttribute("data-clogem-theme"));
    var chosen = byId[targetId];
    if (!chosen) return activeTheme;
    activeTheme = targetId;
    root.setAttribute("data-theme", activeTheme);

    for (var j = 0; j < options.length; j++) {
      var o = options[j];
      var match = o.getAttribute("data-clogem-theme") === activeTheme;
      if (o.classList) {
        o.classList.toggle("is-active", match);
      } else {
        o.className = "clogem-theme-picker__option" + (match ? " is-active" : "");
      }
      if (match) {
        o.setAttribute("aria-current", "true");
      } else if (o.removeAttribute) {
        o.removeAttribute("aria-current");
      }
    }

    var lbl = chosen.getAttribute("data-theme-label") || activeTheme;
    var surf = chosen.getAttribute("data-theme-surface");
    var sw = chosen.getAttribute("data-theme-swatch");
    if (currentLabelEl) currentLabelEl.textContent = lbl;
    if (triggerSurface && surf) triggerSurface.setAttribute("fill", surf);
    if (triggerSwatch && sw) triggerSwatch.setAttribute("fill", sw);
    if (trigger) {
      var aria = labelTemplate.replace("{{theme}}", lbl);
      trigger.setAttribute("aria-label", aria);
      trigger.setAttribute("title", aria);
    }

    if (updateHistory && window.history && window.history.replaceState && window.location) {
      var nextSearch = writeThemeSearch(window.location.search, activeTheme);
      var nextUrl = (window.location.pathname || "/") + nextSearch + (window.location.hash || "");
      window.history.replaceState(window.history.state || null, "", nextUrl);
    }

    syncInternalLinks(activeTheme);
    return activeTheme;
  }

  var initial = readThemeParam(window.location && window.location.search) ||
                (hasTheme(root.getAttribute("data-theme")) ? root.getAttribute("data-theme") : defaultTheme);
  applyTheme(initial, false);

  function findOptionFromTarget(t) {
    var cur = t;
    while (cur && cur !== picker) {
      if (cur.getAttribute && cur.getAttribute("data-clogem-theme")) return cur;
      cur = cur.parentNode;
    }
    return null;
  }

  picker.addEventListener("click", function (e) {
    var optEl = findOptionFromTarget(e.target);
    if (!optEl) return;
    if (e.defaultPrevented ||
        (e.button != null && e.button !== 0) ||
        e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) {
      return;
    }
    e.preventDefault();
    var focusInside = Boolean((e.detail === 0) ||
                              (menu && document.activeElement && menu.contains && menu.contains(document.activeElement)));
    applyTheme(optEl.getAttribute("data-clogem-theme"), true);
    closeMenu(focusInside);
  });

  document.addEventListener("click", function (e) {
    var t = e.target;
    if (details && (details.open || (details.hasAttribute && details.hasAttribute("open")))) {
      if (!picker.contains || !picker.contains(t)) closeMenu(false);
    }
    if (activeTheme !== defaultTheme && t && t.closest) {
      var a = t.closest("a[href]");
      if (a && shouldPropagateAnchor(a)) {
        var rewritten = rewriteInternalHref(a.getAttribute("href"), activeTheme);
        if (rewritten != null) a.setAttribute("href", rewritten);
      }
    }
  });

  document.addEventListener("keydown", function (e) {
    if (e.defaultPrevented || (e.key !== "Escape" && e.key !== "Esc")) return;
    if (details && (details.open || (details.hasAttribute && details.hasAttribute("open")))) {
      e.preventDefault();
      closeMenu(true);
    }
  });

  document.addEventListener("focusout", function (e) {
    if (!details || !(details.open || (details.hasAttribute && details.hasAttribute("open")))) return;
    if (e.relatedTarget && picker.contains && !picker.contains(e.relatedTarget)) {
      closeMenu(false);
    }
  });

  window.addEventListener("popstate", function () {
    var fromUrl = readThemeParam(window.location && window.location.search) || defaultTheme;
    applyTheme(fromUrl, false);
  });

  window.clogem.getTheme = function () { return activeTheme; };
  window.clogem.setTheme = function (id) { return applyTheme(id, true); };
})();

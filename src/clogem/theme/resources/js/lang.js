/* clogem-press — decoupled site UI language preference, per-article content
 * language switching, and the "also available" banner (DESIGN.md §6.4,
 * D-P3-13, D-P3-14).
 *
 * 1. Only a click on the site-wide navbar/drawer switcher
 *    (`.clogem-langs a[data-clogem-lang]`) writes `localStorage['clogem-lang']`.
 *    Nothing seeds it from `navigator.languages`. Clicking the external
 *    per-article switcher (`.clogem-article-langs a[data-article-lang]`)
 *    switches ONLY the article content in-place (prose, TOC, edit link,
 *    document title, `?variant=<lang>` URL state) without touching site UI
 *    chrome or the stored site display language preference.
 *
 * 2. When a reader with a stored site display language visits an article that
 *    has no translation in that language (`.clogem-langs a.is-untranslated`),
 *    the primary article content stays on screen while the site UI chrome
 *    (navbar, search trigger, language dropdown, breadcrumbs home link,
 *    mode labels, footer, back-to-top) syncs to the reader's preferred UI
 *    language.
 *
 * 3. Under `:i18n {:preference :banner}`, a bare URL that DOES have an
 *    alternate in the reader's stored language shows the dismissible note,
 *    recording dismissals in `localStorage['clogem-banner-dismissed']`.
 *
 * Every storage access is guarded inside `read`/`write`.
 */
(function () {
  "use strict";
  var PREF = "clogem-lang";
  var DISMISSED = "clogem-banner-dismissed";
  var KEEP = 100;

  function read(k) {
    try { return window.localStorage.getItem(k); } catch (e) { return null; }
  }
  function write(k, v) {
    try { window.localStorage.setItem(k, v); } catch (e) { /* storage blocked */ }
  }
  function has(o, k) {
    return !!o && Object.prototype.hasOwnProperty.call(o, k);
  }

  var body = document.body;
  var bodyCls = (body && body.className) || "";
  var pageMatch = bodyCls.match(/(?:^|\s)lang-([^\s]+)/);
  var pageCode = pageMatch ? pageMatch[1] : "";
  var isArticle = !!(body && body.classList.contains("page-article"));
  var initActive = document.querySelector(".clogem-article-langs a.is-active[data-article-lang]");
  var staticArticleLang = initActive ? initActive.getAttribute("data-article-lang") : pageCode;
  var activeArticleLang = staticArticleLang;
  var artSeq = 0;
  var chromeSeq = 0;

  function pathOf(u) {
    try { return new URL(u, location.href).pathname; } catch (e) { return u; }
  }

  function samePath(a, b) {
    return pathOf(a).replace(/\/+$/, "/") === pathOf(b).replace(/\/+$/, "/");
  }

  function findArticleLink(code) {
    var links = document.querySelectorAll(".clogem-article-langs a[data-article-lang]");
    for (var i = 0; i < links.length; i++) {
      if (links[i].getAttribute("data-article-lang") === code) return links[i];
    }
    return null;
  }

  function findSiteLangLink(code) {
    var links = document.querySelectorAll(".clogem-langs a[data-clogem-lang]");
    for (var i = 0; i < links.length; i++) {
      if (links[i].getAttribute("data-clogem-lang") === code) return links[i];
    }
    return null;
  }

  function findPrimaryArticleHref() {
    var xd = document.querySelector('link[rel="alternate"][hreflang="x-default"]');
    if (xd && xd.getAttribute("href")) return pathOf(xd.getAttribute("href"));
    if (document.getElementById("clogem-lang-data")) return location.pathname;
    var links = document.querySelectorAll(".clogem-article-langs a[data-article-lang]");
    if (!links.length) return location.pathname;
    for (var i = 0; i < links.length; i++) {
      var code = links[i].getAttribute("data-article-lang");
      var h = links[i].getAttribute("href") || "";
      if (code && h.indexOf("/" + code + "/") === -1) return h;
    }
    return links[0].getAttribute("href") || location.pathname;
  }

  function extractArticleTitle(art, doc) {
    var meta = art.querySelector('h1 [data-pagefind-meta="title"]');
    if (meta) return meta.textContent.trim();
    var h1 = art.querySelector("h1");
    if (h1) {
      var clone = h1.cloneNode(true);
      var drop = clone.querySelectorAll(".clogem-title-badge, .clogem-title-tag, .header-anchor");
      for (var i = 0; i < drop.length; i++) {
        if (drop[i].parentNode) drop[i].parentNode.removeChild(drop[i]);
      }
      var txt = clone.textContent.trim();
      if (txt) return txt;
    }
    var dt = (doc && doc.title) || "";
    var sep = dt.lastIndexOf(" · ");
    return sep !== -1 ? dt.slice(0, sep) : dt;
  }

  var initEditLink = document.querySelector(".clogem-page-edit__link");
  var initEditTpl = initEditLink ? initEditLink.cloneNode(true) : null;
  var initHistLink = document.querySelector(".clogem-page-edit__history");
  var initHistTpl = initHistLink ? initHistLink.cloneNode(true) : null;

  function syncPageEdit(doc) {
    var curEdit = document.querySelector(".clogem-page-edit");
    var newEdit = doc.querySelector(".clogem-page-edit");
    if (curEdit && newEdit) {
      var curLink = curEdit.querySelector(".clogem-page-edit__link");
      var newLink = newEdit.querySelector(".clogem-page-edit__link");
      if (curLink && newLink) {
        curLink.setAttribute("href", newLink.getAttribute("href"));
      } else if (!curLink && newLink) {
        var insLink = initEditTpl ? initEditTpl.cloneNode(true) : document.importNode(newLink, true);
        insLink.setAttribute("href", newLink.getAttribute("href"));
        curEdit.insertBefore(insLink, curEdit.firstChild);
      } else if (curLink && !newLink && curLink.parentNode) {
        curLink.parentNode.removeChild(curLink);
      }
      var curHist = curEdit.querySelector(".clogem-page-edit__history");
      var newHist = newEdit.querySelector(".clogem-page-edit__history");
      if (curHist && newHist) {
        curHist.setAttribute("href", newHist.getAttribute("href"));
      } else if (!curHist && newHist) {
        var insHist = initHistTpl ? initHistTpl.cloneNode(true) : document.importNode(newHist, true);
        insHist.setAttribute("href", newHist.getAttribute("href"));
        var beforeUpd = curEdit.querySelector(".clogem-page-edit__updated");
        curEdit.insertBefore(insHist, beforeUpd || null);
      } else if (curHist && !newHist && curHist.parentNode) {
        curHist.parentNode.removeChild(curHist);
      }
      var curUpd = curEdit.querySelector(".clogem-page-edit__updated");
      var newUpd = newEdit.querySelector(".clogem-page-edit__updated");
      if (curUpd && newUpd) {
        var curTime = curUpd.querySelector("time");
        var newTime = newUpd.querySelector("time");
        if (curTime && newTime) {
          var iso = newTime.getAttribute("datetime") || "";
          curTime.setAttribute("datetime", iso);
          if (iso.length >= 10) {
            curTime.textContent = curTime.textContent.replace(/\d{4}-\d{2}-\d{2}/, iso.slice(0, 10));
          }
        }
      } else if (!curUpd && newUpd) {
        curEdit.appendChild(document.importNode(newUpd, true));
      } else if (curUpd && !newUpd && curUpd.parentNode) {
        curUpd.parentNode.removeChild(curUpd);
      }
    } else if (!curEdit && newEdit) {
      var impEdit = document.importNode(newEdit, true);
      var impLink = impEdit.querySelector(".clogem-page-edit__link");
      if (impLink && initEditTpl) {
        var repLink = initEditTpl.cloneNode(true);
        repLink.setAttribute("href", impLink.getAttribute("href"));
        impEdit.replaceChild(repLink, impLink);
      }
      var impHist = impEdit.querySelector(".clogem-page-edit__history");
      if (impHist && initHistTpl) {
        var repHist = initHistTpl.cloneNode(true);
        repHist.setAttribute("href", impHist.getAttribute("href"));
        impEdit.replaceChild(repHist, impHist);
      }
      var main = document.querySelector("main.clogem-main");
      var before = main && (main.querySelector(".clogem-prev-next") ||
                            main.querySelector(".clogem-page-button") ||
                            main.querySelector(".clogem-comments") ||
                            main.querySelector(".clogem-update-bar"));
      if (main) main.insertBefore(impEdit, before || null);
    } else if (curEdit && !newEdit && curEdit.parentNode) {
      curEdit.parentNode.removeChild(curEdit);
    }
  }

  function syncToc(doc) {
    var shell = document.querySelector(".clogem-shell");
    var rail = document.querySelector(".clogem-rail");
    var curToc = document.querySelector("aside.clogem-toc");
    var newToc = doc.querySelector("aside.clogem-toc");
    if (newToc) {
      var newUl = newToc.querySelector("nav > ul");
      if (curToc && newUl) {
        var curUl = curToc.querySelector("nav > ul");
        if (curUl && curUl.parentNode) {
          curUl.parentNode.replaceChild(document.importNode(newUl, true), curUl);
        }
      } else if (!curToc && rail) {
        rail.appendChild(document.importNode(newToc, true));
      }
      if (shell && (rail || curToc)) {
        shell.classList.add("clogem-shell--toc");
        shell.classList.remove("clogem-shell--rail");
      }
    } else {
      if (curToc && curToc.parentNode) curToc.parentNode.removeChild(curToc);
      if (shell) {
        shell.classList.remove("clogem-shell--toc");
        if (rail) shell.classList.add("clogem-shell--rail");
      }
    }
  }

  function stripAssetVer(u) {
    return pathOf(u || "").replace(/\?.*$/, "");
  }

  function adoptVariantHeadAssets(doc, done) {
    if (!doc || !doc.head || !document.head) {
      done();
      return;
    }
    var assetPathRe = /\/clogem\/(?:plugins|vendor|css|js)\//;
    var skipJsRe = /\/clogem\/js\/(?:lang|analytics)\.js(?:\?|$)/;

    var seenStyles = {};
    var curLinks = document.head.querySelectorAll('link[rel="stylesheet"][href]');
    var customCssLink = null;
    for (var i = 0; i < curLinks.length; i++) {
      var ch = curLinks[i].getAttribute("href") || "";
      seenStyles[stripAssetVer(ch)] = true;
      if (ch.indexOf("/clogem/overrides/custom.css") !== -1) customCssLink = curLinks[i];
    }
    var newLinks = doc.head.querySelectorAll('link[rel="stylesheet"][href]');
    for (var j = 0; j < newLinks.length; j++) {
      var nh = newLinks[j].getAttribute("href") || "";
      var nk = stripAssetVer(nh);
      if (assetPathRe.test(nh) && !seenStyles[nk]) {
        seenStyles[nk] = true;
        var linkEl = document.createElement("link");
        linkEl.rel = "stylesheet";
        linkEl.href = nh;
        document.head.insertBefore(linkEl, customCssLink || null);
      }
    }

    var jsonBlocks = doc.head.querySelectorAll('script[type="application/json"][id]');
    for (var m = 0; m < jsonBlocks.length; m++) {
      var jid = jsonBlocks[m].getAttribute("id");
      if (jid && jid !== "clogem-lang-data" && !document.getElementById(jid)) {
        document.head.appendChild(document.importNode(jsonBlocks[m], true));
      }
    }

    var seenScripts = {};
    var curScripts = document.head.querySelectorAll("script[src]");
    for (var s = 0; s < curScripts.length; s++) {
      seenScripts[stripAssetVer(curScripts[s].getAttribute("src") || "")] = true;
    }
    var queue = [];
    var newScripts = doc.head.querySelectorAll("script[src]");
    for (var r = 0; r < newScripts.length; r++) {
      var src = newScripts[r].getAttribute("src") || "";
      var sk = stripAssetVer(src);
      if (assetPathRe.test(src) && !skipJsRe.test(src) && !seenScripts[sk]) {
        seenScripts[sk] = true;
        queue.push({
          src: src,
          type: newScripts[r].getAttribute("type")
        });
      }
    }

    if (!queue.length) {
      done();
      return;
    }
    var idx = 0;
    function loadNext() {
      if (idx >= queue.length) {
        done();
        return;
      }
      var item = queue[idx++];
      var sc = document.createElement("script");
      if (item.type) sc.type = item.type;
      sc.async = false;
      sc.onload = loadNext;
      sc.onerror = loadNext;
      sc.src = item.src;
      document.head.appendChild(sc);
    }
    loadNext();
  }

  function switchArticleLang(targetLang, href, pushHistory) {
    if (!window.fetch || !window.DOMParser) {
      location.assign(href);
      return;
    }
    var seq = ++artSeq;
    var linkMeta = findArticleLink(targetLang);
    fetch(href, { credentials: "same-origin" })
      .then(function (res) {
        if (!res.ok) throw new Error("HTTP " + res.status);
        return res.text();
      })
      .then(function (html) {
        if (seq !== artSeq) return;
        var doc = new DOMParser().parseFromString(html, "text/html");
        var curArt = document.querySelector("article.clogem-article");
        var newArt = doc.querySelector("article.clogem-article");
        if (!curArt || !newArt || !curArt.parentNode) {
          location.assign(href);
          return;
        }
        var impArt = document.importNode(newArt, true);
        var htmlLang = (linkMeta && linkMeta.getAttribute("data-article-html-lang")) ||
                       doc.documentElement.getAttribute("lang");
        var dir = (linkMeta && linkMeta.getAttribute("data-article-dir")) ||
                  doc.documentElement.getAttribute("dir") || "ltr";
        if (htmlLang) impArt.setAttribute("lang", htmlLang);
        if (dir) impArt.setAttribute("dir", dir);
        curArt.parentNode.replaceChild(impArt, curArt);

        var rootAttrs = ["data-table-overflow", "data-table-sticky", "data-code-sticky-ln"];
        for (var ri = 0; ri < rootAttrs.length; ri++) {
          var rv = doc.documentElement.getAttribute(rootAttrs[ri]);
          if (rv !== null) document.documentElement.setAttribute(rootAttrs[ri], rv);
          else document.documentElement.removeAttribute(rootAttrs[ri]);
        }

        syncPageEdit(doc);
        syncToc(doc);

        var titlePrefix = extractArticleTitle(impArt, doc);
        if (titlePrefix) {
          var sep = document.title.lastIndexOf(" · ");
          document.title = sep !== -1 ? titlePrefix + document.title.slice(sep) : titlePrefix;
        }

        var links = document.querySelectorAll(".clogem-article-langs a[data-article-lang]");
        for (var i = 0; i < links.length; i++) {
          var on = links[i].getAttribute("data-article-lang") === targetLang;
          links[i].classList.toggle("is-active", on);
          if (on) links[i].setAttribute("aria-current", "true");
          else links[i].removeAttribute("aria-current");
        }
        activeArticleLang = targetLang;
        if (body) body.setAttribute("data-article-active-lang", targetLang);

        if (pushHistory && window.history && history.pushState && window.URL) {
          var u = new URL(location.href);
          if (targetLang === staticArticleLang) u.searchParams.delete("variant");
          else u.searchParams.set("variant", targetLang);
          u.hash = "";
          var nextUrl = u.pathname + u.search;
          if (nextUrl !== location.pathname + location.search) {
            history.pushState({ articleLang: targetLang }, "", nextUrl);
          }
        }

        adoptVariantHeadAssets(doc, function () {
          if (seq !== artSeq) return;
          if (window.clogem && window.clogem.initCode) window.clogem.initCode();
          if (window.clogem && window.clogem.initToc) window.clogem.initToc();
          if (window.clogem && window.clogem.renderMath) window.clogem.renderMath(impArt);
          if (typeof window.CustomEvent === "function") {
            document.dispatchEvent(new CustomEvent("clogem:article-lang-change", {
              detail: { lang: targetLang, article: impArt }
            }));
          }
        });
      })
      .catch(function () {
        if (seq === artSeq) location.assign(href);
      });
  }

  function collectArticleTargets() {
    var map = {};
    if (pageCode) map[pageCode] = { href: location.pathname, untranslated: false };
    var siteLinks = document.querySelectorAll(".clogem-langs a[data-clogem-lang]");
    for (var i = 0; i < siteLinks.length; i++) {
      var c = siteLinks[i].getAttribute("data-clogem-lang");
      if (c) {
        map[c] = {
          href: siteLinks[i].getAttribute("href"),
          untranslated: siteLinks[i].classList.contains("is-untranslated")
        };
      }
    }
    var artLinks = document.querySelectorAll(".clogem-article-langs a[data-article-lang]");
    for (var j = 0; j < artLinks.length; j++) {
      var ac = artLinks[j].getAttribute("data-article-lang");
      if (ac) map[ac] = { href: artLinks[j].getAttribute("href"), untranslated: false };
    }
    return map;
  }

  function syncChromeToLang(prefCode, homeHref) {
    if (!window.fetch || !window.DOMParser || !homeHref) return;
    var curArt = document.querySelector("article.clogem-article");
    if (curArt && !curArt.hasAttribute("lang")) {
      var docLang = document.documentElement.getAttribute("lang");
      var docDir = document.documentElement.getAttribute("dir") || "ltr";
      if (docLang) curArt.setAttribute("lang", docLang);
      curArt.setAttribute("dir", docDir);
    }
    var targets = collectArticleTargets();
    var seq = ++chromeSeq;
    fetch(homeHref, { credentials: "same-origin" })
      .then(function (res) {
        if (!res.ok) throw new Error("HTTP " + res.status);
        return res.text();
      })
      .then(function (html) {
        if (seq !== chromeSeq) return;
        var homeDoc = new DOMParser().parseFromString(html, "text/html");
        var uiHtmlLang = homeDoc.documentElement.getAttribute("lang");
        var uiDir = homeDoc.documentElement.getAttribute("dir") || "ltr";

        var navbar = document.querySelector(".clogem-navbar");
        if (navbar) {
          if (uiHtmlLang) navbar.setAttribute("lang", uiHtmlLang);
          navbar.setAttribute("dir", uiDir);
        }

        var curToggleLabel = document.querySelector(".clogem-navbar__toggle .clogem-visually-hidden");
        var newToggleLabel = homeDoc.querySelector(".clogem-navbar__toggle .clogem-visually-hidden");
        if (curToggleLabel && newToggleLabel) curToggleLabel.textContent = newToggleLabel.textContent;

        var curBrand = document.querySelector(".clogem-navbar__brand");
        var newBrand = homeDoc.querySelector(".clogem-navbar__brand");
        if (curBrand && newBrand && curBrand.parentNode) {
          curBrand.parentNode.replaceChild(document.importNode(newBrand, true), curBrand);
        }

        var curNav = document.querySelector(".clogem-navbar__nav");
        var newNav = homeDoc.querySelector(".clogem-navbar__nav");
        if (curNav && newNav && curNav.parentNode) {
          curNav.parentNode.replaceChild(document.importNode(newNav, true), curNav);
        }

        var curLangs = document.querySelector(".clogem-langs");
        var newLangs = homeDoc.querySelector(".clogem-langs");
        if (curLangs && newLangs && curLangs.parentNode) {
          var impLangs = document.importNode(newLangs, true);
          var impLinks = impLangs.querySelectorAll("a[data-clogem-lang]");
          for (var i = 0; i < impLinks.length; i++) {
            var code = impLinks[i].getAttribute("data-clogem-lang");
            var info = has(targets, code) ? targets[code] : null;
            if (info && !info.untranslated && info.href) {
              impLinks[i].setAttribute("href", info.href);
              impLinks[i].classList.remove("is-untranslated");
            } else {
              impLinks[i].classList.add("is-untranslated");
            }
          }
          curLangs.parentNode.replaceChild(impLangs, curLangs);
        }

        var curTrigger = document.querySelector("pagefind-modal-trigger");
        var newTrigger = homeDoc.querySelector("pagefind-modal-trigger");
        if (curTrigger && newTrigger) {
          var searchLabel = newTrigger.getAttribute("placeholder");
          if (searchLabel) {
            curTrigger.setAttribute("placeholder", searchLabel);
            var applyTrigger = function () {
              var txt = curTrigger.querySelector(".pf-trigger-text");
              if (txt) txt.textContent = searchLabel;
              var btn = curTrigger.querySelector("button.pf-trigger-btn");
              if (btn && btn.hasAttribute("aria-label")) btn.setAttribute("aria-label", searchLabel);
            };
            applyTrigger();
            if (!curTrigger.querySelector(".pf-trigger-text") && window.customElements && customElements.whenDefined) {
              customElements.whenDefined("pagefind-modal-trigger").then(function () {
                setTimeout(applyTrigger, 0);
              });
            }
          }
        }

        var curModeBtn = document.querySelector(".clogem-mode__button");
        var newModeBtn = homeDoc.querySelector(".clogem-mode__button");
        if (curModeBtn && newModeBtn) {
          var pattern = newModeBtn.getAttribute("data-label");
          if (pattern) curModeBtn.setAttribute("data-label", pattern);
          var curItems = document.querySelectorAll(".clogem-mode__menu button[data-mode]");
          var activeLabel = "";
          for (var m = 0; m < curItems.length; m++) {
            var modeName = curItems[m].getAttribute("data-mode");
            var newSpan = homeDoc.querySelector('.clogem-mode__menu button[data-mode="' + modeName + '"] span');
            var curSpan = curItems[m].querySelector("span");
            if (curSpan && newSpan) curSpan.textContent = newSpan.textContent;
            if (curItems[m].getAttribute("aria-pressed") === "true" && curSpan) {
              activeLabel = curSpan.textContent.trim();
            }
          }
          if (pattern && activeLabel) {
            var full = pattern.replace(/\{\{\s*mode\s*\}\}/g, function () { return activeLabel; });
            curModeBtn.setAttribute("aria-label", full);
            curModeBtn.setAttribute("title", full);
          }
        }

        var crumbHome = document.querySelector(".clogem-breadcrumbs ol > li:first-child > a");
        if (crumbHome && newBrand) {
          var brandHref = newBrand.getAttribute("href");
          if (brandHref) {
            crumbHome.setAttribute("href", brandHref);
            var navAnchors = homeDoc.querySelectorAll(".clogem-navbar__nav a[href]");
            for (var n = 0; n < navAnchors.length; n++) {
              if (navAnchors[n].getAttribute("href") === brandHref) {
                var navText = navAnchors[n].textContent.trim();
                if (navText) crumbHome.textContent = navText;
                break;
              }
            }
          }
        }

        var curFooter = document.querySelector("footer.clogem-footer");
        var newFooter = homeDoc.querySelector("footer.clogem-footer");
        if (curFooter && newFooter && curFooter.parentNode) {
          var impFooter = document.importNode(newFooter, true);
          if (uiHtmlLang) impFooter.setAttribute("lang", uiHtmlLang);
          impFooter.setAttribute("dir", uiDir);
          curFooter.parentNode.replaceChild(impFooter, curFooter);
        }

        var curUp = document.querySelector("button.clogem-back-to-top");
        var newUp = homeDoc.querySelector("button.clogem-back-to-top");
        if (curUp && newUp) {
          var upLabel = newUp.getAttribute("aria-label");
          if (upLabel) {
            curUp.setAttribute("aria-label", upLabel);
            curUp.setAttribute("title", upLabel);
          }
        }

        var toggle = document.querySelector(".clogem-langs__toggle");
        if (toggle) toggle.open = false;
        var drawerToggle = document.querySelector(".clogem-navbar__toggle");
        if (drawerToggle) drawerToggle.open = false;

        if (body) body.setAttribute("data-ui-lang", prefCode);
      })
      .catch(function () { /* keep static chrome if fetch fails */ });
  }

  document.addEventListener("click", function (e) {
    var t = e.target;
    if (!t || !t.closest) return;
    var a = t.closest(".clogem-langs a[data-clogem-lang]");
    if (a) {
      var chosen = a.getAttribute("data-clogem-lang");
      write(PREF, chosen);
      if (!e.defaultPrevented && e.button === 0 && !e.metaKey && !e.ctrlKey && !e.shiftKey && !e.altKey &&
          isArticle && a.classList.contains("is-untranslated")) {
        var primaryHref = findPrimaryArticleHref();
        if (primaryHref) {
          e.preventDefault();
          if (samePath(primaryHref, location.pathname) && activeArticleLang === staticArticleLang &&
              !/[?&]variant=/.test(location.search)) {
            syncChromeToLang(chosen, a.getAttribute("href"));
          } else {
            location.assign(primaryHref);
          }
        }
      }
      return;
    }
    var artLink = t.closest(".clogem-article-langs a[data-article-lang]");
    if (artLink) {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      e.preventDefault();
      var targetLang = artLink.getAttribute("data-article-lang");
      var href = artLink.getAttribute("href");
      if (targetLang && href) switchArticleLang(targetLang, href, true);
    }
  });

  if (window.addEventListener && document.querySelector(".clogem-article-langs")) {
    window.addEventListener("popstate", function (e) {
      var v = (e.state && e.state.articleLang) ||
              (window.URLSearchParams ? new URLSearchParams(location.search).get("variant") : null) ||
              staticArticleLang;
      if (v && v !== activeArticleLang) {
        var link = findArticleLink(v);
        if (link) switchArticleLang(v, link.getAttribute("href"), false);
      }
    });
    if (window.URLSearchParams) {
      var initialVariant = new URLSearchParams(location.search).get("variant");
      if (initialVariant && initialVariant !== activeArticleLang) {
        var vLink = findArticleLink(initialVariant);
        if (vLink) switchArticleLang(initialVariant, vLink.getAttribute("href"), false);
      }
    }
  }

  var pref = read(PREF);
  if (isArticle && pref && pref !== pageCode) {
    var prefSiteLink = findSiteLangLink(pref);
    if (prefSiteLink && prefSiteLink.classList.contains("is-untranslated")) {
      syncChromeToLang(pref, prefSiteLink.getAttribute("href"));
    }
  }

  function dismissed() {
    try {
      var v = JSON.parse(read(DISMISSED) || "[]");
      return Array.isArray(v) ? v.filter(function (x) { return typeof x === "string"; }) : [];
    } catch (e) { return []; }
  }
  function dismiss(id) {
    var ids = dismissed().filter(function (x) { return x !== id; });
    ids.push(id);
    write(DISMISSED, JSON.stringify(ids.slice(-KEEP)));
  }

  if (/[?&]variant=/.test(location.search)) return;
  var el = document.getElementById("clogem-lang-data");
  if (!el) return;
  var d;
  try { d = JSON.parse(el.textContent); } catch (e) { return; }
  if (!d || d.mode !== "banner") return;

  if (!pref || pref === d.lang || !has(d.alternates, pref)) return;
  if (dismissed().indexOf(d.id) !== -1) return;
  var main = document.querySelector("main.clogem-main");
  if (!main) return;

  var t = d.alternates[pref];
  var note = document.createElement("div");
  note.className = "clogem-lang-banner";
  note.setAttribute("role", "note");
  note.setAttribute("lang", t.lang);
  if (t.dir) note.setAttribute("dir", t.dir);

  var text = document.createElement("span");
  text.className = "clogem-lang-banner__text";
  text.textContent = t.available + " ";
  var link = document.createElement("a");
  link.href = t.url;
  link.setAttribute("hreflang", t.lang);
  link.textContent = t.read;
  text.appendChild(link);

  var close = document.createElement("button");
  close.type = "button";
  close.className = "clogem-lang-banner__dismiss";
  close.setAttribute("aria-label", t.dismiss);
  close.textContent = "×";
  close.addEventListener("click", function () {
    dismiss(d.id);
    if (!main.hasAttribute("tabindex")) main.setAttribute("tabindex", "-1");
    main.focus();
    if (note.parentNode) note.parentNode.removeChild(note);
  });

  note.appendChild(text);
  note.appendChild(close);
  main.insertBefore(note, main.firstChild);
})();

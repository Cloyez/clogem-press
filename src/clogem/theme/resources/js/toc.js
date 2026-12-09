/* clogem-press — right-hand TOC scroll-spy (DESIGN.md §5.3, D-P2-9).
 *
 * Vanilla, vendored, no dependencies (D-6: no CDN of any kind). Marks the
 * `.clogem-toc` entry whose heading is the last one at or above the top of
 * the viewport with `is-active` — or, scrolled to the end of the page, where
 * the last headings can never reach the top, the entry of the fragment the
 * reader just followed, else the last heading whose top is in view
 * (P4-B2b.1). Progressive enhancement: without JS the TOC is a plain list of
 * anchor links.
 *
 * Exposes `window.clogem.initToc` so dynamic in-place article language
 * switching (`js/lang.js`) can re-collect TOC anchors without re-attaching
 * global scroll/resize listeners.
 *
 * Hrefs are PERCENT-ENCODED (`#%E4%BD%A0%E5%A5%BD`) while element ids are
 * stored UNENCODED (`id="你好"`), so the fragment is decoded before
 * `getElementById`.
 */
(function () {
  "use strict";
  var ns = (window.clogem = window.clogem || {});
  var entries = [];
  var current = null;
  var followed = null;
  var bound = false;
  var ticking = false;

  function byFragment(frag) {
    var id;
    try { id = decodeURIComponent(frag); } catch (e) { id = frag; }
    return document.getElementById(id);
  }

  function follow() {
    followed = location.hash ? byFragment(location.hash.slice(1)) : null;
  }

  function update() {
    if (!entries.length) return;
    var navbar = document.querySelector(".clogem-navbar");
    var y = window.scrollY || window.pageYOffset;
    var offset = (navbar ? Math.max(0, navbar.getBoundingClientRect().bottom) : 0) + 16;
    var active = entries[0];
    for (var i = 0; i < entries.length; i++) {
      if (entries[i].target.getBoundingClientRect().top + y - offset <= y) {
        active = entries[i];
      } else {
        break;
      }
    }
    var max = document.documentElement.scrollHeight - window.innerHeight;
    if (y >= max - 1 && (max > 0 || followed)) {
      var last = null, mine = null;
      var ft = followed ? followed.getBoundingClientRect().top : -1;
      for (var j = 0; j < entries.length; j++) {
        var t = entries[j].target;
        if (followed && (t === followed || t.compareDocumentPosition(followed) & 4)) mine = entries[j];
        if (t.getBoundingClientRect().top < window.innerHeight) last = entries[j];
      }
      if (mine && ft >= offset - 17 && ft < window.innerHeight) active = mine;
      else if (last) active = last;
    }
    if (active === current) return;
    if (current && current.link.parentNode) current.link.parentNode.classList.remove("is-active");
    if (active && active.link.parentNode) active.link.parentNode.classList.add("is-active");
    current = active;
  }

  function onScroll() {
    if (ticking) return;
    ticking = true;
    window.requestAnimationFrame(function () { update(); ticking = false; });
  }

  function initToc() {
    var stale = document.querySelectorAll(".clogem-toc li.is-active");
    for (var k = 0; k < stale.length; k++) stale[k].classList.remove("is-active");
    entries = [];
    current = null;
    var links = Array.prototype.slice.call(
      document.querySelectorAll(".clogem-toc a[href^='#']")
    );
    links.forEach(function (a) {
      var el = byFragment(a.getAttribute("href").slice(1));
      if (el) entries.push({ link: a, target: el });
    });
    follow();
    if (!entries.length) return;
    if (!bound) {
      bound = true;
      window.addEventListener("scroll", onScroll, { passive: true });
      window.addEventListener("hashchange", function () { follow(); onScroll(); });
      window.addEventListener("resize", onScroll);
      if (window.ResizeObserver) new ResizeObserver(onScroll).observe(document.documentElement);
    }
    update();
  }

  ns.initToc = initToc;
  initToc();
})();

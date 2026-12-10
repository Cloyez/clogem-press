/* Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE). */
/* clogem-press — multi-column sticky table layout (`:markdown {:tables {:sticky-columns n}}`
 * for `n >= 2`, or per-page `tables: {sticky-columns: n}`).
 *
 * Shipped and linked ONLY when `:sticky-columns >= 2` (`0` and `1` ship 0 bytes
 * of JS; `n = 1` is handled purely by `theme.css`). Uses `adoptedStyleSheets`
 * when available so zero inline `style=` attributes are emitted under strict
 * `style-src 'self'` CSP, handles `colSpan` / `rowSpan` grids cleanly, and
 * re-measures on `ResizeObserver`, `window` resize, and
 * `clogem:article-lang-change`. Zero browser storage is read or written.
 */
(function () {
  "use strict";

  var ns = (window.clogem = window.clogem || {});
  var sheet = null;
  if (typeof CSSStyleSheet === "function" && document.adoptedStyleSheets) {
    try {
      sheet = new CSSStyleSheet();
      document.adoptedStyleSheets = document.adoptedStyleSheets.concat(sheet);
    } catch (e) {
      sheet = null;
    }
  }

  var ro = null;
  var observed = [];

  function clearTableAttrs(tbl) {
    tbl.removeAttribute("data-clogem-tbl");
    var cells = tbl.querySelectorAll("[data-clogem-sc], [data-clogem-sc-edge], [data-clogem-sc-span]");
    for (var i = 0; i < cells.length; i++) {
      var c = cells[i];
      c.removeAttribute("data-clogem-sc");
      c.removeAttribute("data-clogem-sc-edge");
      c.removeAttribute("data-clogem-sc-span");
      if (!sheet) {
        c.style.position = "";
        c.style.left = "";
        c.style.zIndex = "";
        c.style.background = "";
        c.style.boxShadow = "";
      }
    }
  }

  function applyFallbackStyle(cell, leftPx, isEdge, isSpan, inHead) {
    if (isSpan) {
      cell.style.position = "static";
      cell.style.boxShadow = "none";
      return;
    }
    cell.style.position = "sticky";
    cell.style.left = leftPx + "px";
    cell.style.zIndex = inHead ? "3" : "2";
    cell.style.background = "var(--tableStickyBg, var(--mainBg))";
    cell.style.boxShadow = isEdge
      ? "inset -1px 0 0 var(--borderColor), 3px 0 6px -3px var(--shadowColor)"
      : "inset -1px 0 0 var(--borderColor)";
  }

  function buildGrid(tbl) {
    var rows = tbl.rows;
    var spanLeft = [];
    var placements = [];
    var maxCols = 0;

    for (var r = 0; r < rows.length; r++) {
      var row = rows[r];
      var cells = row.cells;
      var inHead = !!(row.parentNode && row.parentNode.tagName === "THEAD");
      var col = 0;
      var rowItems = [];

      for (var i = 0; i < cells.length; i++) {
        while (spanLeft[col] > 0) col++;
        var cell = cells[i];
        var cs = cell.colSpan || 1;
        var rs = cell.rowSpan || 1;
        var cStart = col;
        var cEnd = cStart + cs;
        if (cEnd > maxCols) maxCols = cEnd;
        if (rs > 1) {
          for (var s = cStart; s < cEnd; s++) {
            spanLeft[s] = (spanLeft[s] || 0) + rs;
          }
        }
        rowItems.push({ cell: cell, start: cStart, end: cEnd, span: cs, inHead: inHead });
        col = cEnd;
      }
      while (spanLeft[col] > 0) col++;
      if (col > maxCols) maxCols = col;

      for (var k = 0; k < spanLeft.length; k++) {
        if (spanLeft[k] > 0) spanLeft[k]--;
      }
      placements.push(rowItems);
    }

    return { placements: placements, maxCols: maxCols };
  }

  function measureColumnWidths(placements, effN) {
    var widths = [];
    var c;
    for (c = 0; c < effN; c++) widths[c] = null;

    for (var r = 0; r < placements.length; r++) {
      var rowItems = placements[r];
      for (var i = 0; i < rowItems.length; i++) {
        var it = rowItems[i];
        if (it.span === 1 && it.start < effN && widths[it.start] === null) {
          widths[it.start] = it.cell.getBoundingClientRect().width;
        }
      }
    }

    for (c = 0; c < effN; c++) {
      if (widths[c] === null) {
        widths[c] = 0;
        for (var r2 = 0; r2 < placements.length; r2++) {
          for (var j = 0; j < placements[r2].length; j++) {
            var m = placements[r2][j];
            if (m.start <= c && m.end > c && m.span > 0) {
              widths[c] = m.cell.getBoundingClientRect().width / m.span;
              r2 = placements.length;
              break;
            }
          }
        }
      }
    }
    return widths;
  }

  function syncTables() {
    var raw = document.documentElement.getAttribute("data-table-sticky");
    var n = parseInt(raw || "0", 10);
    var tables = document.querySelectorAll(".clogem-content table, .clogem-prose table");

    if (!n || n < 2) {
      for (var x = 0; x < tables.length; x++) clearTableAttrs(tables[x]);
      if (sheet) sheet.replaceSync("");
      return;
    }

    var css = [
      "html[data-table-sticky] table[data-clogem-tbl] [data-clogem-sc] {",
      "  position: sticky;",
      "  z-index: 2;",
      "  background: var(--tableStickyBg, var(--mainBg));",
      "  box-shadow: inset -1px 0 0 var(--borderColor);",
      "}",
      "html[data-table-sticky] table[data-clogem-tbl] thead [data-clogem-sc] { z-index: 3; }",
      "html[data-table-sticky] table[data-clogem-tbl] [data-clogem-sc-edge=\"1\"] {",
      "  box-shadow: inset -1px 0 0 var(--borderColor), 3px 0 6px -3px var(--shadowColor);",
      "}",
      "html[data-table-sticky] table[data-clogem-tbl] [data-clogem-sc-span=\"1\"] {",
      "  position: static;",
      "  box-shadow: none;",
      "}",
      "@media print {",
      "  html[data-table-sticky] table[data-clogem-tbl] [data-clogem-sc] {",
      "    position: static;",
      "    box-shadow: none;",
      "  }",
      "}"
    ];

    for (var t = 0; t < tables.length; t++) {
      var tbl = tables[t];
      clearTableAttrs(tbl);
      var grid = buildGrid(tbl);
      var effN = Math.min(n, grid.maxCols);
      if (effN < 1) continue;

      var tid = String(t);
      tbl.setAttribute("data-clogem-tbl", tid);
      var widths = measureColumnWidths(grid.placements, effN);
      var lefts = [];
      var cum = 0;
      for (var c = 0; c < effN; c++) {
        lefts[c] = Math.round(cum * 100) / 100;
        cum += widths[c];
        css.push(
          "html[data-table-sticky] table[data-clogem-tbl=\"" + tid + "\"] [data-clogem-sc=\"" + c + "\"] { left: " + lefts[c] + "px; }"
        );
      }

      for (var r = 0; r < grid.placements.length; r++) {
        var items = grid.placements[r];
        for (var i = 0; i < items.length; i++) {
          var it = items[i];
          if (it.end <= effN) {
            var isEdge = it.end === effN;
            it.cell.setAttribute("data-clogem-sc", String(it.start));
            if (isEdge) it.cell.setAttribute("data-clogem-sc-edge", "1");
            if (!sheet) applyFallbackStyle(it.cell, lefts[it.start], isEdge, false, it.inHead);
          } else if (it.start === 0 && it.end > effN) {
            it.cell.setAttribute("data-clogem-sc-span", "1");
            if (!sheet) applyFallbackStyle(it.cell, 0, false, true, it.inHead);
          }
        }
      }
    }

    if (sheet) sheet.replaceSync(css.join("\n"));
  }

  function observeTables() {
    if (typeof ResizeObserver !== "function") return;
    if (!ro) {
      ro = new ResizeObserver(function () {
        syncTables();
      });
    }
    for (var i = 0; i < observed.length; i++) {
      ro.unobserve(observed[i]);
    }
    observed = [];
    var tables = document.querySelectorAll(".clogem-content table, .clogem-prose table");
    for (var j = 0; j < tables.length; j++) {
      ro.observe(tables[j]);
      observed.push(tables[j]);
    }
  }

  function initTables() {
    syncTables();
    observeTables();
  }

  ns.initTables = initTables;

  window.addEventListener("resize", syncTables);
  window.addEventListener("load", syncTables);
  document.addEventListener("clogem:article-lang-change", initTables);

  initTables();
})();

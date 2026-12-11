// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Real Chromium browser verification for `plugins/tikz` (`clogem-plugin.tikz`):
//   1. Subpath `:site {:base "/docs/"}` serving: every stylesheet, engine bundle,
//      and glue script loads strictly under `/docs/clogem/plugins/tikz/...` with
//      zero third-party CDN requests;
//   2. CJK + Math `<svg>` rendering (uses real `CLOGEM_TIKZJAX` bundle when
//      provided or cached, falling back to an offline self-contained mock bundle
//      in air-gapped CI without pre-populated cache);
//   3. 4 colour modes (`light`, `read`, `dark`, `auto`) contrast & attribute sync,
//      plus `invert=false` fixed-palette surface protection in dark mode;
//   4. 320×740 mobile viewport horizontal containment inside `.clogem-tikz`;
//   5. 0 `/clogem/plugins/tikz/` requests on plain-prose pages, dynamic asset
//      adoption & rendering on `clogem:article-lang-change`, and readable
//      `<pre><code>` fallback with `javaScriptEnabled: false`.

import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from './harness.mjs';

const repo = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const hasTikzPlugin = existsSync(path.join(repo, 'plugins', 'tikz'));

const mime = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.json': 'application/json; charset=utf-8',
  '.woff2': 'font/woff2',
  '.ttf': 'font/ttf',
  '.wasm': 'application/wasm',
  '.png': 'image/png',
};

function resolveRealBundleDir() {
  const envDir = process.env.CLOGEM_TIKZJAX;
  if (envDir && existsSync(path.join(envDir, 'tikzjax-cjk.js'))) {
    return path.resolve(envDir);
  }
  const cacheHome =
    process.env.CLOGEM_TOOLS_DIR ||
    (process.env.XDG_CACHE_HOME
      ? path.join(process.env.XDG_CACHE_HOME, 'clogem-press', 'tools')
      : path.join(os.homedir(), '.cache', 'clogem-press', 'tools'));
  for (const ver of ['2.0.1', '2.0.0', '1.0.0']) {
    const cachedDir = path.join(cacheHome, 'plugins', 'tikz', ver);
    if (existsSync(path.join(cachedDir, 'tikzjax-cjk.js'))) {
      return cachedDir;
    }
  }
  return null;
}

const OFFLINE_MOCK_ENGINE_JS = `(function () {
  "use strict";
  function escapeXml(s) {
    return String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
  }
  window.TikzJaxCJK = {
    renderTikzBlock: function (containerEl, rawSource, options) {
      var opts = options || {};
      var invert = opts.invertColorsInDarkMode !== false;
      var stroke = invert ? "currentColor" : "#000000";
      var fill = invert ? (opts.darkModeBgCss || "var(--mainBg, #ffffff)") : "#ffffff";
      var matches = rawSource.match(/\\{([^{}]+)\\}/g) || [];
      var labels = matches.map(function (m) { return m.slice(1, -1); }).join(" · ");
      var svgHtml =
        '<svg xmlns="http://www.w3.org/2000/svg" width="460" height="96" viewBox="0 0 460 96">' +
        '<rect x="4" y="8" width="452" height="80" rx="8" fill="' + fill + '" stroke="' + stroke + '" stroke-width="2"/>' +
        '<text x="24" y="54" fill="' + stroke + '" font-size="15">' + escapeXml(labels || rawSource) + '</text>' +
        '</svg>';
      containerEl.innerHTML = svgHtml;
      return Promise.resolve(containerEl.querySelector("svg"));
    },
    attachCopyPngButton: function (containerEl) {
      var btn = document.createElement("button");
      btn.type = "button";
      btn.className = "tikz-copy-button";
      btn.setAttribute("aria-label", "Copy as PNG");
      btn.textContent = "PNG";
      containerEl.appendChild(btn);
      return btn;
    }
  };
})();
`;

let sharedFixturePromise = null;

async function buildTikzFixture() {
  if (!sharedFixturePromise) {
    sharedFixturePromise = (async () => {
      const site = await mkdtemp(path.join(os.tmpdir(), 'clogem-tikz-e2e-'));
      await mkdir(path.join(site, 'content', '01.Guide'), { recursive: true });
      await mkdir(path.join(site, 'plugins'), { recursive: true });
      await cp(path.join(repo, 'plugins', 'tikz'), path.join(site, 'plugins', 'tikz'), {
        recursive: true,
      });

      let bundleDir = resolveRealBundleDir();
      const usingRealWasm = Boolean(bundleDir);
      if (!bundleDir) {
        bundleDir = path.join(site, 'offline-tikz-bundle');
        await mkdir(bundleDir, { recursive: true });
        await writeFile(path.join(bundleDir, 'tikzjax-cjk.js'), OFFLINE_MOCK_ENGINE_JS, 'utf8');
        await writeFile(
          path.join(bundleDir, 'fonts.css'),
          '.tikz-copy-button{position:absolute;top:6px;left:6px;}\n',
          'utf8'
        );
      }

      const siteEdn = `{:site {:title "TikZ CJK E2E"
        :url   "https://example.org"
        :base  "/docs/"}
 :langs {:default :en :enabled [:en :fr :zh-Hans]}
 :search {:provider :none}
 :highlight {:provider :none}
 :plugins [{:path "plugins/tikz"
            :opts {:fences ["tikz" "chemfig"]}}]}
`;
      await writeFile(path.join(site, 'site.edn'), siteEdn, 'utf8');

      await writeFile(
        path.join(site, 'content', '01.Guide', '01.tikz.md'),
        `---
title: TikZ CJK Showcase
date: "2026-02-01"
permalink: /pages/tkz001/
---

\`\`\`tikz
\\begin{tikzpicture}[>=stealth, node distance=3.2cm]
  \\node[draw, rounded corners] (输入) {输入信号 $x$};
  \\node[draw, rounded corners, right of=输入] (滤波) {低通滤波器};
  \\node[draw, rounded corners, right of=滤波] (输出) {输出响应 $y$};
  \\draw[->] (输入) -- (滤波);
  \\draw[->] (滤波) -- (输出);
\\end{tikzpicture}
\`\`\`

\`\`\`tikz invert=false copy=false
\\begin{tikzpicture}
  \\draw (0,0) rectangle (2,1) node[pos=.5] {固定配色};
\\end{tikzpicture}
\`\`\`
`,
        'utf8'
      );

      await writeFile(
        path.join(site, 'content', '01.Guide', '01.tikz.zh-Hans.md'),
        `---
title: 核函数叠加原理示意图
date: "2026-02-01"
permalink: /pages/tkz001/
---

\`\`\`tikz
\\begin{tikzpicture}[>=stealth]
  \\draw[->, thick] (0,0) -- (3.2,0) node[right] {$x$};
  \\draw[->, thick] (0,0) -- (0,1.8) node[above] {$\\hat{f}_h(x)$};
  \\node[anchor=west] at (0.3, 1.2) {单点核 $\\frac{1}{nh}K(\\frac{x-X_1}{h})$};
\\end{tikzpicture}
\`\`\`
`,
        'utf8'
      );

      await writeFile(
        path.join(site, 'content', '01.Guide', '02.plain.md'),
        `---
title: Plain English Article
date: "2026-02-02"
permalink: /pages/pln002/
---

Pure prose article without any TikZ diagram fences.
`,
        'utf8'
      );

      await writeFile(
        path.join(site, 'content', '01.Guide', '02.plain.fr.md'),
        `---
title: Article Français avec TikZ
date: "2026-02-02"
permalink: /pages/pln002/
---

\`\`\`tikz
\\begin{tikzpicture}
  \\node[draw] (m) {切换渲染成功};
\\end{tikzpicture}
\`\`\`
`,
        'utf8'
      );

      const res = await new Promise((resolve) => {
        let out = '';
        const child = spawn(
          'bb',
          ['--config', path.join(repo, 'bb.edn'), 'build', '--no-search', '--no-highlight', '--no-write'],
          {
            cwd: site,
            env: { ...process.env, CLOGEM_TIKZJAX: bundleDir },
          }
        );
        child.stdout.on('data', (d) => { out += d; });
        child.stderr.on('data', (d) => { out += d; });
        child.on('error', (e) => resolve({ code: -1, out: e.message, missing: e.code === 'ENOENT' }));
        child.on('close', (code) => resolve({ code, out }));
      });

      return { site, dist: path.join(site, 'dist'), res, usingRealWasm };
    })();
  }
  return sharedFixturePromise;
}

test.afterAll(async () => {
  if (sharedFixturePromise) {
    const pending = sharedFixturePromise;
    sharedFixturePromise = null;
    const { site } = await pending;
    await rm(site, { recursive: true, force: true }).catch(() => {});
  }
});

async function mountDistUnderDocsBase(page, t, dist, requestedPaths = null) {
  await page.route(new URL('/**', t.baseURL).href, async (route) => {
    const u = new URL(route.request().url());
    if (requestedPaths) requestedPaths.push(u.pathname);
    let p = decodeURIComponent(u.pathname);
    if (!p.startsWith('/docs/')) {
      await route.fulfill({ status: 404, body: 'outside /docs/ base' });
      return;
    }
    let rel = p.slice('/docs/'.length);
    if (rel === '' || rel.endsWith('/')) rel += 'index.html';
    try {
      const body = await readFile(path.join(dist, rel));
      await route.fulfill({
        status: 200,
        body,
        contentType: mime[path.extname(rel).toLowerCase()] || 'application/octet-stream',
      });
    } catch {
      await route.fulfill({ status: 404, body: 'not found' });
    }
  });
}

test('plugins/tikz renders CJK SVG under :base "/docs/", adapts across 4 colour modes & 320px mobile, emits 0 bytes on plain pages, and upgrades on article-lang-change', async ({ t }) => {
  test.setTimeout(120000);
  if (!hasTikzPlugin) {
    console.log('  skip: plugins/tikz not present');
    return;
  }
  const { dist, res, usingRealWasm } = await buildTikzFixture();
  if (res.missing) {
    console.log('  skip: bb is not on PATH');
    return;
  }
  t.check(res.code === 0, `tikz fixture build exited ${res.code}: ${res.out.slice(-500)}`);
  if (res.code !== 0) return;

  const tikzRequests = [];
  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDistUnderDocsBase(page, t, dist, tikzRequests);

  await page.goto(new URL('docs/pages/tkz001/', t.baseURL).href, { waitUntil: 'load' });
  await page.waitForFunction(
    () =>
      document.querySelectorAll('.clogem-tikz[data-upgraded="true"] .clogem-tikz__stage svg')
        .length === 2,
    null,
    { timeout: 60000 }
  );

  const info = await page.evaluate(() => {
    const blocks = [...document.querySelectorAll('.clogem-tikz')];
    return {
      assetBase: window.clogem && window.clogem.tikzAssetBase,
      localStorageKeys: Object.keys(window.localStorage),
      blocks: blocks.map((b) => {
        const svg = b.querySelector('.clogem-tikz__stage svg');
        const text = svg ? svg.textContent || '' : '';
        return {
          upgraded: b.getAttribute('data-upgraded'),
          invertAttr: b.getAttribute('data-invert-dark'),
          colorMode: b.getAttribute('data-color-mode'),
          hasCopyBtn: !!b.querySelector('.tikz-copy-button'),
          hasFallbackSource: !!b.querySelector('.clogem-tikz__source'),
          svgWidth: svg ? svg.getBoundingClientRect().width : 0,
          svgHeight: svg ? svg.getBoundingClientRect().height : 0,
          svgText: text,
          hasPlaceholderLeak: text.includes('OBSData'),
        };
      }),
    };
  });

  t.check(
    info.assetBase === '/docs/clogem/plugins/tikz/',
    `tikz-init.js auto-derived subpath assetBase "/docs/clogem/plugins/tikz/" (got ${info.assetBase})`
  );
  t.check(
    tikzRequests.some((p) => p.startsWith('/docs/clogem/plugins/tikz/tikzjax-cjk.js')) &&
      tikzRequests.some((p) => p.startsWith('/docs/clogem/plugins/tikz/tikz-init.js')) &&
      tikzRequests.some((p) => p.startsWith('/docs/clogem/plugins/tikz/fonts.css')),
    `all plugin assets loaded strictly from /docs/clogem/plugins/tikz/ (${JSON.stringify(tikzRequests)})`
  );
  t.check(
    info.blocks.length === 2 &&
      info.blocks[0].upgraded === 'true' &&
      info.blocks[0].svgWidth > 40 &&
      info.blocks[0].svgHeight > 15 &&
      !info.blocks[0].hasFallbackSource &&
      !info.blocks[0].hasPlaceholderLeak &&
      info.blocks[0].svgText.includes('输入信号') &&
      info.blocks[0].svgText.includes('低通滤波器') &&
      info.blocks[0].svgText.includes('输出响应') &&
      info.blocks[0].hasCopyBtn,
    `block 1 rendered real SVG (realWasm=${usingRealWasm}) with restored CJK labels & copy button (${JSON.stringify(info.blocks[0])})`
  );
  t.check(
    info.blocks[1].upgraded === 'true' &&
      info.blocks[1].invertAttr === 'false' &&
      !info.blocks[1].hasCopyBtn &&
      info.blocks[1].svgText.includes('固定配色'),
    `block 2 honoured per-fence invert=false copy=false (${JSON.stringify(info.blocks[1])})`
  );
  t.check(
    info.localStorageKeys.every((k) => k.startsWith('clogem-')),
    `no unexpected localStorage keys written (${JSON.stringify(info.localStorageKeys)})`
  );

  // Switch across dark and read colour modes -> verify contrast and data-color-mode sync
  await page.evaluate(() => window.clogem.setMode('dark'));
  const darkState = await page.evaluate(() => {
    const first = document.querySelectorAll('.clogem-tikz')[0];
    const secondStage = document.querySelectorAll('.clogem-tikz .clogem-tikz__stage')[1];
    return {
      modeAttr: first.getAttribute('data-color-mode'),
      firstColor: getComputedStyle(first).color,
      firstBg: getComputedStyle(first).backgroundColor,
      secondStageBg: getComputedStyle(secondStage).backgroundColor,
    };
  });
  t.check(
    darkState.modeAttr === 'dark' &&
      darkState.firstColor !== darkState.firstBg &&
      darkState.secondStageBg === 'rgb(255, 255, 255)',
    `dark mode keeps legible foreground contrast and white card surface for invert=false (${JSON.stringify(darkState)})`
  );

  await page.evaluate(() => window.clogem.setMode('read'));
  const readModeAttr = await page.evaluate(() =>
    document.querySelector('.clogem-tikz').getAttribute('data-color-mode')
  );
  t.check(readModeAttr === 'read', `sepia read mode synced data-color-mode="read" (got ${readModeAttr})`);

  // Mobile 320×740 viewport overflow check
  await page.setViewportSize({ width: 320, height: 740 });
  const mobileOverflow = await page.evaluate(() => ({
    docScrollWidth: document.documentElement.scrollWidth,
    innerWidth: window.innerWidth,
  }));
  t.check(
    mobileOverflow.docScrollWidth <= mobileOverflow.innerWidth,
    `320px mobile viewport has zero horizontal page overflow (${JSON.stringify(mobileOverflow)})`
  );
  await page.close();

  // zh-Hans page regression check: `:lang(zh-Hans)` prose font rules must never override
  // Computer Modern (`cmmi*`/`cmr*`/`cmsy*`/`cmex*`) math `<text>` elements inside `<svg>`
  const zhPage = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDistUnderDocsBase(zhPage, t, dist);
  await zhPage.goto(new URL('docs/zh-Hans/pages/tkz001/', t.baseURL).href, { waitUntil: 'load' });
  await zhPage.waitForFunction(
    () =>
      document.querySelectorAll('.clogem-tikz[data-upgraded="true"] .clogem-tikz__stage svg')
        .length === 1,
    null,
    { timeout: 60000 }
  );
  const zhFontAudit = await zhPage.evaluate((realWasm) => {
    const htmlLang = document.documentElement.getAttribute('lang');
    const svg = document.querySelector('.clogem-tikz .clogem-tikz__stage svg');
    const texts = svg ? [...svg.querySelectorAll('text[font-family]')] : [];
    const mathNodes = texts
      .filter((el) => (el.getAttribute('font-family') || '').toLowerCase() !== 'sans-serif')
      .map((el) => ({
        attr: el.getAttribute('font-family'),
        computed: getComputedStyle(el).fontFamily,
      }));
    const cjkText = svg ? svg.textContent || '' : '';
    return {
      htmlLang,
      cjkOk: cjkText.includes('单点核'),
      realWasm,
      mathCount: mathNodes.length,
      mismatches: mathNodes.filter(
        (m) => !m.computed.toLowerCase().includes((m.attr || '').toLowerCase())
      ),
    };
  }, usingRealWasm);
  t.check(
    zhFontAudit.htmlLang === 'zh-Hans' &&
      zhFontAudit.cjkOk &&
      (!usingRealWasm || (zhFontAudit.mathCount >= 4 && zhFontAudit.mismatches.length === 0)),
    `<html lang="zh-Hans"> preserves Computer Modern math font-family on all SVG <text> nodes (${JSON.stringify(zhFontAudit)})`
  );
  await zhPage.close();

  // Plain English page loads 0 tikz assets, then switching to French variant dynamically adopts tikz & renders CJK SVG
  const plainRequests = [];
  const plainPage = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDistUnderDocsBase(plainPage, t, dist, plainRequests);
  await plainPage.goto(new URL('docs/pages/pln002/', t.baseURL).href, { waitUntil: 'load' });

  t.check(
    !plainRequests.some((p) => p.includes('/clogem/plugins/tikz/')),
    `plain text page issued 0 requests to /clogem/plugins/tikz/ (${JSON.stringify(plainRequests)})`
  );

  await plainPage.locator('.clogem-article-langs--rail a[data-article-lang="fr"]').click();
  await plainPage.waitForFunction(
    () => {
      const svg = document.querySelector('.clogem-tikz[data-upgraded="true"] svg');
      return svg && (svg.textContent || '').includes('切换渲染成功');
    },
    null,
    { timeout: 60000 }
  );
  t.check(true, 'clogem:article-lang-change dynamically adopted tikz bundle and rendered CJK SVG');
  await plainPage.close();

  // No-JS fallback check
  const noJsPage = await t.newPage({
    viewport: { width: 1024, height: 700 },
    javaScriptEnabled: false,
  });
  await mountDistUnderDocsBase(noJsPage, t, dist);
  await noJsPage.goto(new URL('docs/pages/tkz001/', t.baseURL).href, { waitUntil: 'load' });
  const fallbackText = await noJsPage.locator('.clogem-tikz__source code').first().textContent();
  t.check(
    Boolean(fallbackText && fallbackText.includes('\\begin{tikzpicture}')),
    'no-JS page displays readable TikZ source fallback'
  );
  await noJsPage.close();
});

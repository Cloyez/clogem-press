// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Real Chromium browser verification for:
//   1. Self-hosted KaTeX (`:markdown :math {:provider :katex}`): inline `$...$`,
//      LaTeX `\(...\)` + `:physics-macros` (`\bra`, `\ket`, `\dd`), `$$...$$`,
//      ```` ```math ````, AMS `\begin{equation}` numbering vs unnumbered
//      `\begin{equation*}`, 320×740 mobile overflow containment inside
//      `.clogem-math-block`, and 0 KaTeX network requests on non-math pages;
//   2. `plugins/tabs`: WAI-ARIA `role="tablist"` upgrade, click switching,
//      `ArrowRight` / `ArrowLeft` / `Home` / `End` keyboard navigation,
//      `:remember-selection true` cross-group sync, and `javaScriptEnabled: false`
//      readable fallback;
//   3. `plugins/diagrams` (real cached `mermaid@11.4.1`): `<svg>` rendering for
//      `mermaid`, `flowchart`, and `sequence` fences, plus live colour-mode
//      re-rendering (`window.clogem.setMode('dark')`) updating `:auto` diagrams
//      while preserving local `theme=forest` override;
//   4. `plugins/zoom`: `.medium-zoom-image` attachment and click-to-open
//      `.medium-zoom-overlay` / `.medium-zoom-image--opened`, exclusion of
//      `img.no-zoom` and `a > img`, 0 zoom requests on text-only pages, and
//      dynamic asset adoption across `.clogem-article-langs` variant switches.

import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from './harness.mjs';

const repo = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const hasOfficialPlugins =
  existsSync(path.join(repo, 'plugins', 'tabs')) &&
  existsSync(path.join(repo, 'plugins', 'diagrams')) &&
  existsSync(path.join(repo, 'plugins', 'zoom'));

const mime = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.json': 'application/json; charset=utf-8',
  '.woff2': 'font/woff2',
  '.png': 'image/png',
  '.xml': 'application/xml; charset=utf-8',
};

const sampleSvg = `<svg xmlns="http://www.w3.org/2000/svg" width="320" height="180" viewBox="0 0 320 180">
  <rect width="320" height="180" rx="12" fill="#e0ecff"/>
  <circle cx="90" cy="90" r="44" fill="#23588e"/>
  <rect x="160" y="54" width="120" height="24" rx="6" fill="#1e293b"/>
  <rect x="160" y="96" width="88" height="18" rx="4" fill="#475569"/>
</svg>
`;

let sharedBuildPromise = null;

async function buildMarkdownPluginsFixture() {
  if (!sharedBuildPromise) {
    sharedBuildPromise = (async () => {
      const site = await mkdtemp(path.join(os.tmpdir(), 'clogem-md-plugins-e2e-'));
      await mkdir(path.join(site, 'content', '01.Guide'), { recursive: true });
      await mkdir(path.join(site, 'assets'), { recursive: true });
      await writeFile(path.join(site, 'assets', 'sample-chart.svg'), sampleSvg, 'utf8');

      if (hasOfficialPlugins) {
        await mkdir(path.join(site, 'plugins'), { recursive: true });
        for (const nm of ['tabs', 'diagrams', 'zoom']) {
          await cp(path.join(repo, 'plugins', nm), path.join(site, 'plugins', nm), { recursive: true });
        }
      }

      const pluginsEdn = hasOfficialPlugins
        ? `:plugins [{:path "plugins/tabs"
             :opts {:remember-selection true
                    :style :pills}}
            {:path "plugins/diagrams"
             :opts {:theme :auto}}
            {:path "plugins/zoom"}]`
        : ':plugins []';

      const siteEdn = `{:site {:title "Markdown & Plugins E2E" :url "https://example.org"}
 :langs {:default :en :enabled [:en :fr]}
 :search {:provider :none}
 :highlight {:provider :none}
 :markdown {:math {:provider :katex
                   :inline true
                   :latex-delimiters true
                   :code-block true
                   :equation-numbering :ams
                   :physics-macros true}}
 ${pluginsEdn}}
`;
      await writeFile(path.join(site, 'site.edn'), siteEdn, 'utf8');

      // 1. Math article
      await writeFile(
        path.join(site, 'content', '01.Guide', '01.math.md'),
        `---
title: Math Showcase
date: "2026-02-01"
permalink: /pages/mth001/
---

Inline Pythagorean: <span id="inline-alg">$x^2 + y^2 = z^2$</span>.

Dirac bra-ket with physics macros: <span id="inline-phys">\\(\\bra{\\psi}\\ket{\\phi}\\)</span>.

Display integral:

$$
\\int_{-\\infty}^{\\infty} e^{-x^2}\\,\\dd x = \\sqrt{\\pi}
$$

Fenced math code block:

\`\`\`math
\\curl \\vb{E} = -\\pdv{\\vb{B}}{t}
\`\`\`

Numbered AMS equation:

$$
\\begin{equation}
E = mc^2
\\end{equation}
$$

Unnumbered AMS starred equation:

$$
\\begin{equation*}
a^2 + b^2 = c^2
\\end{equation*}
$$

Wide equation for mobile scroll check:

$$
S = \\sum_{k=1}^{N} \\left( \\alpha_1 x_k^1 + \\alpha_2 x_k^2 + \\alpha_3 x_k^3 + \\alpha_4 x_k^4 + \\alpha_5 x_k^5 + \\alpha_6 x_k^6 + \\alpha_7 x_k^7 + \\alpha_8 x_k^8 \\right)
$$
`,
        'utf8'
      );

      // 2. Tabs article
      await writeFile(
        path.join(site, 'content', '01.Guide', '02.tabs.md'),
        `---
title: Tabs Showcase
date: "2026-02-02"
permalink: /pages/tab002/
---

::: tabs
@tab macOS
Install on macOS with Homebrew.

@tab Windows
Install on Windows with Scoop.

@tab Linux
Install on Linux with curl.
:::

Second synced group sharing OS labels:

::: tabs
@tab macOS
macOS config path: \`~/.config\`.

@tab Windows
Windows config path: \`%APPDATA%\`.
:::
`,
        'utf8'
      );

      // 3. Diagrams article
      await writeFile(
        path.join(site, 'content', '01.Guide', '03.diagrams.md'),
        `---
title: Diagrams Showcase
date: "2026-02-03"
permalink: /pages/dgm003/
---

\`\`\`mermaid
graph TD
  A[Markdown] --> B[HTML]
\`\`\`

\`\`\`flowchart
  Start --> Verify --> Ship
\`\`\`

\`\`\`sequence
  Reader->>Browser: Open page
  Browser-->>Reader: Render SVG
\`\`\`

\`\`\`mermaid theme=forest
graph LR
  ForestA --> ForestB
\`\`\`
`,
        'utf8'
      );

      // 4. Zoom article
      await writeFile(
        path.join(site, 'content', '01.Guide', '04.zoom.md'),
        `---
title: Zoom Showcase
date: "2026-02-04"
permalink: /pages/zom004/
---

![Zoomable Chart](/assets/sample-chart.svg)

<p><img id="excluded-class" class="no-zoom" src="/assets/sample-chart.svg" alt="Excluded Class"></p>

[![Linked Chart](/assets/sample-chart.svg)](https://example.org)
`,
        'utf8'
      );

      // 5. Plain text article (English has 0 math/plugins; French sibling has tabs)
      await writeFile(
        path.join(site, 'content', '01.Guide', '05.plain.md'),
        `---
title: Pure Prose
date: "2026-02-05"
permalink: /pages/pln005/
---

This English article contains pure prose only, with zero math formulas, zero tabs, zero diagrams, and zero images.
`,
        'utf8'
      );

      if (hasOfficialPlugins) {
        await writeFile(
          path.join(site, 'content', '01.Guide', '05.plain.fr.md'),
          `---
title: Prose Française avec Onglets
date: "2026-02-05"
permalink: /pages/pln005/
---

::: tabs
@tab Premier
Contenu du premier onglet.

@tab Second
Contenu du second onglet.
:::
`,
          'utf8'
        );
      }

      const res = await new Promise((resolve) => {
        let out = '';
        const child = spawn(
          'bb',
          ['--config', path.join(repo, 'bb.edn'), 'build', '--no-search', '--no-highlight', '--no-write'],
          { cwd: site, env: process.env }
        );
        child.stdout.on('data', (d) => { out += d; });
        child.stderr.on('data', (d) => { out += d; });
        child.on('error', (e) => resolve({ code: -1, out: e.message, missing: e.code === 'ENOENT' }));
        child.on('close', (code) => resolve({ code, out }));
      });

      return { site, dist: path.join(site, 'dist'), res };
    })();
  }
  return sharedBuildPromise;
}

test.afterAll(async () => {
  if (sharedBuildPromise) {
    const pending = sharedBuildPromise;
    sharedBuildPromise = null;
    const { site } = await pending;
    await rm(site, { recursive: true, force: true }).catch(() => {});
  }
});

async function mountDist(page, t, dist, requestedPaths = null) {
  await page.route(new URL('/**', t.baseURL).href, async (route) => {
    const u = new URL(route.request().url());
    if (requestedPaths) requestedPaths.push(u.pathname);
    let rel = decodeURIComponent(u.pathname);
    if (rel.endsWith('/')) rel += 'index.html';
    rel = rel.replace(/^\/+/, '');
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

test('self-hosted KaTeX renders inline, physics macros, display, fenced math, AMS numbering, 320px scroll, and 0 bytes on plain pages', async ({ t }) => {
  const { dist, res } = await buildMarkdownPluginsFixture();
  if (res.missing) {
    console.log('  skip: bb is not on PATH');
    return;
  }
  t.check(res.code === 0, `fixture build exited ${res.code}: ${res.out.slice(-500)}`);
  if (res.code !== 0) return;

  const mathRequests = [];
  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDist(page, t, dist, mathRequests);

  await page.goto(new URL('pages/mth001/', t.baseURL).href, { waitUntil: 'load' });
  await page.waitForFunction(() => document.querySelectorAll('.katex').length >= 6);

  const mathInfo = await page.evaluate(() => {
    const inlineAlg = document.querySelector('#inline-alg .clogem-math-inline .katex');
    const inlinePhys = document.querySelector('#inline-phys .clogem-math-inline');
    const blocks = [...document.querySelectorAll('.clogem-math-block')];
    const eqnBlocks = blocks.map((b) => ({
      raw: b.getAttribute('data-math-raw') || '',
      hasKatexDisplay: !!b.querySelector('.katex-display'),
      hasEqnNum: !!b.querySelector('.eqn-num'),
      eqnNumWidth: b.querySelector('.eqn-num') ? b.querySelector('.eqn-num').getBoundingClientRect().width : 0,
    }));
    return {
      inlineAlgOk: !!inlineAlg,
      inlinePhysKatex: !!inlinePhys?.querySelector('.katex'),
      inlinePhysText: inlinePhys?.textContent || '',
      blockCount: blocks.length,
      allBlocksRendered: blocks.every((b) => b.getAttribute('data-math-rendered') === '1' && !!b.querySelector('.katex')),
      eqnBlocks,
    };
  });

  t.check(mathInfo.inlineAlgOk, 'inline $x^2 + y^2 = z^2$ rendered .katex DOM');
  t.check(
    mathInfo.inlinePhysKatex && mathInfo.inlinePhysText.includes('ψ') && mathInfo.inlinePhysText.includes('ϕ'),
    `LaTeX \\(\\bra{\\psi}\\ket{\\phi}\\) with :physics-macros rendered .katex (${mathInfo.inlinePhysText})`
  );
  t.check(
    mathInfo.blockCount === 5 && mathInfo.allBlocksRendered,
    `all 5 display/fenced/AMS math blocks rendered .katex (${JSON.stringify(mathInfo.eqnBlocks)})`
  );

  const numberedEq = mathInfo.eqnBlocks.find((b) => b.raw.includes('\\begin{equation}'));
  const starredEq = mathInfo.eqnBlocks.find((b) => b.raw.includes('\\begin{equation*}'));
  t.check(
    !!numberedEq && numberedEq.hasEqnNum && numberedEq.eqnNumWidth > 0,
    `\\begin{equation} renders visible AMS equation number (${JSON.stringify(numberedEq)})`
  );
  t.check(
    !!starredEq && !starredEq.hasEqnNum,
    `\\begin{equation*} remains unnumbered (${JSON.stringify(starredEq)})`
  );
  t.check(
    mathRequests.some((p) => p.includes('/clogem/vendor/katex/katex.min.js')),
    'math page loaded self-hosted KaTeX from /clogem/vendor/katex/'
  );

  // Mobile 320x740 viewport: wide equation scrolls inside .clogem-math-block without overflowing document
  await page.setViewportSize({ width: 320, height: 740 });
  await page.waitForTimeout(60);
  const mobileOverflow = await page.evaluate(() => {
    const blocks = [...document.querySelectorAll('.clogem-math-block')];
    const wide = blocks[blocks.length - 1];
    const cs = getComputedStyle(wide);
    return {
      docScrollWidth: document.documentElement.scrollWidth,
      innerWidth: window.innerWidth,
      blockOverflowX: cs.overflowX,
      blockScrollsInternally: wide.scrollWidth > wide.clientWidth,
    };
  });
  t.check(
    mobileOverflow.docScrollWidth <= mobileOverflow.innerWidth &&
      mobileOverflow.blockOverflowX === 'auto' &&
      mobileOverflow.blockScrollsInternally,
    `320x740 mobile viewport contains wide equation inside .clogem-math-block with zero page overflow (${JSON.stringify(mobileOverflow)})`
  );
  await page.close();

  // Non-math sibling page loads ZERO KaTeX CSS/JS requests
  const plainRequests = [];
  const plainPage = await t.newPage({ viewport: { width: 1280, height: 800 } });
  await mountDist(plainPage, t, dist, plainRequests);
  await plainPage.goto(new URL('pages/pln005/', t.baseURL).href, { waitUntil: 'load' });
  t.check(
    !plainRequests.some((p) => p.includes('katex') || p.includes('math.js') || p.includes('math.css')),
    `non-math page loaded 0 KaTeX requests (got ${JSON.stringify(plainRequests)})`
  );
  await plainPage.close();
});

test('plugins/tabs upgrades WAI-ARIA tablist, supports keyboard nav, syncs groups via remember-selection, and degrades cleanly without JS', async ({ t }) => {
  if (!hasOfficialPlugins) {
    console.log('  skip: official plugins/ workspace not present');
    return;
  }
  const { dist, res } = await buildMarkdownPluginsFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDist(page, t, dist);
  await page.goto(new URL('pages/tab002/', t.baseURL).href, { waitUntil: 'load' });
  await page.waitForSelector('.clogem-tabs[data-upgraded="true"] [role="tablist"]');

  const initTabs = await page.evaluate(() => {
    const groups = [...document.querySelectorAll('.clogem-tabs')];
    const g0Tabs = [...groups[0].querySelectorAll('[role="tab"]')];
    const g0Panels = [...groups[0].querySelectorAll('[role="tabpanel"]')];
    return {
      groupCount: groups.length,
      pillsStyle: groups[0].classList.contains('clogem-tabs--pills'),
      tabLabels: g0Tabs.map((b) => b.textContent.trim()),
      selected: g0Tabs.map((b) => b.getAttribute('aria-selected')),
      hidden: g0Panels.map((p) => p.hidden),
      fallbackHidden: getComputedStyle(g0Panels[0].querySelector('.clogem-tabs__fallback-label')).display === 'none',
    };
  });

  t.check(
    initTabs.groupCount === 2 &&
      initTabs.pillsStyle &&
      initTabs.tabLabels.join(',') === 'macOS,Windows,Linux' &&
      initTabs.selected.join(',') === 'true,false,false' &&
      initTabs.hidden.join(',') === 'false,true,true' &&
      initTabs.fallbackHidden,
    `tabs upgraded to WAI-ARIA tablist with pills style and hidden fallback labels (${JSON.stringify(initTabs)})`
  );

  // Clicking "Windows" on group 1 switches panel AND syncs group 2 via :remember-selection true
  await page.locator('.clogem-tabs').nth(0).locator('[role="tab"]', { hasText: 'Windows' }).click();
  const afterClick = await page.evaluate(() => {
    const groups = [...document.querySelectorAll('.clogem-tabs')];
    const activeLabel = (g) => g.querySelector('[role="tab"][aria-selected="true"]')?.textContent.trim();
    const visibleText = (g) => g.querySelector('[role="tabpanel"]:not([hidden])')?.textContent.trim();
    return {
      g0Active: activeLabel(groups[0]),
      g0Body: visibleText(groups[0]),
      g1Active: activeLabel(groups[1]),
      g1Body: visibleText(groups[1]),
      stored: localStorage.getItem('clogem-plugin-tabs'),
    };
  });

  t.check(
    afterClick.g0Active === 'Windows' &&
      afterClick.g0Body.includes('Scoop') &&
      afterClick.g1Active === 'Windows' &&
      afterClick.g1Body.includes('%APPDATA%') &&
      !!afterClick.stored,
    `clicking Windows switches active tabpanel and syncs second ::: tabs group (${JSON.stringify(afterClick)})`
  );

  // Keyboard navigation: focus active tab ("Windows", index 1) -> ArrowRight ("Linux"), ArrowLeft ("Windows"), Home ("macOS"), End ("Linux")
  const firstTablist = page.locator('.clogem-tabs').nth(0);
  await firstTablist.locator('[role="tab"][aria-selected="true"]').focus();
  await page.keyboard.press('ArrowRight');
  t.check(
    (await firstTablist.locator('[role="tab"][aria-selected="true"]').textContent())?.trim() === 'Linux',
    'ArrowRight advances to Linux tab'
  );
  await page.keyboard.press('ArrowLeft');
  t.check(
    (await firstTablist.locator('[role="tab"][aria-selected="true"]').textContent())?.trim() === 'Windows',
    'ArrowLeft moves back to Windows tab'
  );
  await page.keyboard.press('Home');
  t.check(
    (await firstTablist.locator('[role="tab"][aria-selected="true"]').textContent())?.trim() === 'macOS',
    'Home jumps to first tab (macOS)'
  );
  await page.keyboard.press('End');
  t.check(
    (await firstTablist.locator('[role="tab"][aria-selected="true"]').textContent())?.trim() === 'Linux',
    'End jumps to last tab (Linux)'
  );
  await page.close();

  // No-JS context (`javaScriptEnabled: false`): all panels and fallback labels remain visible and readable
  const noJsPage = await t.newPage({ viewport: { width: 1280, height: 800 }, javaScriptEnabled: false });
  await mountDist(noJsPage, t, dist);
  await noJsPage.goto(new URL('pages/tab002/', t.baseURL).href, { waitUntil: 'load' });
  const noJsState = await noJsPage.evaluate(() => {
    const firstGroup = document.querySelector('.clogem-tabs');
    const panels = [...firstGroup.querySelectorAll('.clogem-tabs__panel')];
    const labels = [...firstGroup.querySelectorAll('.clogem-tabs__fallback-label')];
    return {
      upgraded: firstGroup.getAttribute('data-upgraded'),
      hasTablist: !!firstGroup.querySelector('[role="tablist"]'),
      allPanelsVisible: panels.length === 3 && panels.every((p) => p.checkVisibility()),
      allLabelsVisible: labels.length === 3 && labels.every((l) => l.checkVisibility()),
      labelTexts: labels.map((l) => l.textContent.trim()),
    };
  });
  t.check(
    !noJsState.upgraded &&
      !noJsState.hasTablist &&
      noJsState.allPanelsVisible &&
      noJsState.allLabelsVisible &&
      noJsState.labelTexts.join(',') === 'macOS,Windows,Linux',
    `javaScriptEnabled:false renders all panels with readable fallback labels (${JSON.stringify(noJsState)})`
  );
  await noJsPage.close();
});

test('plugins/diagrams renders real Mermaid v11 SVGs and live-updates :auto theme on dark mode toggle while preserving theme=forest', async ({ t }) => {
  if (!hasOfficialPlugins) {
    console.log('  skip: official plugins/ workspace not present');
    return;
  }
  const { dist, res } = await buildMarkdownPluginsFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDist(page, t, dist);
  await page.goto(new URL('pages/dgm003/', t.baseURL).href, { waitUntil: 'load' });
  await page.waitForFunction(
    () => document.querySelectorAll('.clogem-diagram[data-upgraded="true"] .clogem-diagram__svg svg').length === 4
  );

  const readDiagrams = () =>
    page.evaluate(() =>
      [...document.querySelectorAll('.clogem-diagram')].map((d) => {
        const svg = d.querySelector('.clogem-diagram__svg svg');
        return {
          fence: d.getAttribute('data-diagram-fence'),
          fenceTheme: d.getAttribute('data-diagram-theme'),
          renderedTheme: d.getAttribute('data-rendered-theme'),
          autoTheme: d.getAttribute('data-auto-theme'),
          hasError: d.hasAttribute('data-diagram-error'),
          hasSvg: !!svg,
          svgId: svg ? svg.id : '',
          svgWidth: svg ? svg.getBoundingClientRect().width : 0,
        };
      })
    );

  const lightDiagrams = await readDiagrams();
  t.check(
    lightDiagrams.length === 4 &&
      lightDiagrams.every((d) => d.hasSvg && !d.hasError && d.svgWidth > 20),
    `all 4 mermaid/flowchart/sequence blocks rendered real <svg> in light mode (${JSON.stringify(lightDiagrams)})`
  );
  t.check(
    lightDiagrams[0].fence === 'mermaid' &&
      lightDiagrams[0].renderedTheme === 'default' &&
      lightDiagrams[1].fence === 'flowchart' &&
      lightDiagrams[1].renderedTheme === 'default' &&
      lightDiagrams[2].fence === 'sequence' &&
      lightDiagrams[2].renderedTheme === 'default' &&
      lightDiagrams[3].fenceTheme === 'forest' &&
      lightDiagrams[3].renderedTheme === 'forest' &&
      lightDiagrams[3].autoTheme === 'false',
    `light mode uses "default" for :auto fences and "forest" for theme=forest override (${JSON.stringify(lightDiagrams)})`
  );

  const forestSvgIdBefore = lightDiagrams[3].svgId;
  const autoSvgIdBefore = lightDiagrams[0].svgId;

  // Toggle colour mode to dark -> :auto diagrams re-render to "dark", while theme=forest stays "forest" untouched!
  await page.evaluate(() => window.clogem.setMode('dark'));
  await page.waitForFunction(() => {
    const autoNodes = [...document.querySelectorAll('.clogem-diagram[data-auto-theme="true"]')];
    return autoNodes.length === 3 && autoNodes.every((d) => d.getAttribute('data-rendered-theme') === 'dark');
  });

  const darkDiagrams = await readDiagrams();
  t.check(
    darkDiagrams[0].renderedTheme === 'dark' &&
      darkDiagrams[0].svgId !== autoSvgIdBefore &&
      darkDiagrams[1].renderedTheme === 'dark' &&
      darkDiagrams[2].renderedTheme === 'dark' &&
      darkDiagrams[3].renderedTheme === 'forest' &&
      darkDiagrams[3].svgId === forestSvgIdBefore,
    `dark mode toggle live-re-rendered :auto diagrams to "dark" while keeping theme=forest unchanged (${JSON.stringify(darkDiagrams)})`
  );

  await page.close();
});

test('plugins/zoom opens lightbox on content images, excludes .no-zoom and linked images, ships 0 bytes on plain pages, and adopts assets on variant switch', async ({ t }) => {
  if (!hasOfficialPlugins) {
    console.log('  skip: official plugins/ workspace not present');
    return;
  }
  const { dist, res } = await buildMarkdownPluginsFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDist(page, t, dist);
  await page.goto(new URL('pages/zom004/', t.baseURL).href, { waitUntil: 'load' });
  await page.waitForSelector('.clogem-content img.medium-zoom-image');

  const zoomTargets = await page.evaluate(() => {
    const imgs = [...document.querySelectorAll('.clogem-content img')];
    return imgs.map((img) => ({
      alt: img.getAttribute('alt'),
      zoomable: img.classList.contains('medium-zoom-image'),
      inLink: !!img.closest('a'),
      noZoomClass: img.classList.contains('no-zoom'),
    }));
  });

  t.check(
    zoomTargets.length === 3 &&
      zoomTargets[0].alt === 'Zoomable Chart' &&
      zoomTargets[0].zoomable &&
      zoomTargets[1].noZoomClass &&
      !zoomTargets[1].zoomable &&
      zoomTargets[2].inLink &&
      !zoomTargets[2].zoomable,
    `medium-zoom attached only to standalone content image and excluded .no-zoom & a>img (${JSON.stringify(zoomTargets)})`
  );

  // Click zoomable image -> opens .medium-zoom-overlay and .medium-zoom-image--opened
  await page.locator('.clogem-content img.medium-zoom-image').first().click();
  await page.waitForSelector('.medium-zoom-image--opened');
  const openedState = await page.evaluate(() => ({
    bodyOpened: document.body.classList.contains('medium-zoom--opened'),
    hasOverlay: !!document.querySelector('.medium-zoom-overlay'),
    hasOpenedClone: !!document.querySelector('.medium-zoom-image--opened'),
  }));
  t.check(
    openedState.bodyOpened && openedState.hasOverlay && openedState.hasOpenedClone,
    `clicking content image opens medium-zoom lightbox overlay (${JSON.stringify(openedState)})`
  );
  await page.close();

  // Text-only English page loads 0 plugin scripts initially, then switching to French variant dynamically adopts tabs.css/tabs.js and upgrades tablist!
  const plainRequests = [];
  const plainPage = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
  await mountDist(plainPage, t, dist, plainRequests);
  await plainPage.goto(new URL('pages/pln005/', t.baseURL).href, { waitUntil: 'load' });

  t.check(
    !plainRequests.some((p) => p.includes('/clogem/plugins/')),
    `text-only page loaded 0 plugin CSS/JS requests on initial load (got ${JSON.stringify(plainRequests)})`
  );

  await plainPage.locator('.clogem-article-langs--rail a[data-article-lang="fr"]').click();
  await plainPage.waitForSelector('.clogem-tabs[data-upgraded="true"] [role="tablist"]');
  const switchedTabs = await plainPage.evaluate(() =>
    [...document.querySelectorAll('.clogem-tabs [role="tab"]')].map((b) => b.textContent.trim())
  );
  t.check(
    switchedTabs.join(',') === 'Premier,Second',
    `in-place article language switch dynamically adopted tabs.css + tabs.js and upgraded French tabs (${switchedTabs.join(',')})`
  );
  await plainPage.close();
});

test('Chroma token spans on zh-Hans, zh-Hant, and Tamil pages use Cascadia Code monospace stack and honor configurable :code-font', async ({ t }) => {
  // 1. Verify zh-Hant and Tamil Chroma-highlighted code blocks on the built demo site
  for (const [rel, expectLang] of [
    ['zh-Hant/pages/e19a7c/index.html', 'zh-Hant'],
    ['ta/pages/e19a7c/index.html', 'ta'],
  ]) {
    const demoPage = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
    await demoPage.goto(t.url(rel), { waitUntil: 'load' });
    const info = await demoPage.evaluate(() => {
      const span = document.querySelector('pre.clogem-code.chroma code .cl span');
      return {
        htmlLang: document.documentElement.lang,
        hasSpan: !!span,
        fontFamily: span ? getComputedStyle(span).fontFamily : '',
      };
    });
    t.check(info.htmlLang === expectLang, `${rel}: <html lang> is ${expectLang} (got ${info.htmlLang})`);
    t.check(
      info.hasSpan &&
        /^"?Cascadia Code"?\b/.test(info.fontFamily) &&
        !/^(?:"?Source Han Sans|"?Segoe UI|"?Noto Sans Tamil)/i.test(info.fontFamily),
      `${rel}: inner Chroma token span uses Cascadia Code stack (${info.fontFamily})`
    );
    await demoPage.close();
  }

  // 2. Build a dedicated zh-Hans site with Chroma highlighting (default stack + configurable :code-font)
  const runSiteBuild = (siteDir) =>
    new Promise((resolve) => {
      let out = '';
      const child = spawn(
        'bb',
        ['--config', path.join(repo, 'bb.edn'), 'build', '--no-search', '--no-write'],
        { cwd: siteDir, env: process.env }
      );
      child.stdout.on('data', (d) => { out += d; });
      child.stderr.on('data', (d) => { out += d; });
      child.on('error', (e) => resolve({ code: -1, out: e.message, missing: e.code === 'ENOENT' }));
      child.on('close', (code) => resolve({ code, out }));
    });

  const zhMd = `---
title: 中文代码高亮字体测试
date: "2026-04-01"
permalink: /pages/zhcf01/
---

这是一段中文散文段落，并包含 \`inline-code\` 与按键 <kbd><span>Ctrl</span></kbd>。

| 对比维度 | 高斯核密度估计 | 直方图分箱法 | 自适应局部平滑 |
| --- | --- | --- | --- |
| 默认带宽规则 | 采用 Silverman 经验法则自动估计平滑窗口宽度并保持连续可微性 | 依赖固定箱宽与起始锚点位置，对离散跳变较为敏感 | 根据局部样本稠密度动态伸缩邻域半径 |
| 多峰分布敏感度 | 当分布存在多个紧邻峰值时单全局带宽可能产生过度平滑现象 | 箱宽过大会吞并次峰，箱宽过小则引入高频采样噪声 | 在高密度峰区自动收窄带宽以保留多峰细节 |
| 边界与数值稳定性 | 在有界支撑集边缘存在轻微核质量泄漏，但数值积分非常稳定 | 边界截断自然无越界质量，但导数处处不连续 | 稀疏尾部需设置最小带宽下界以防止方差膨胀 |

\`\`\`clojure
(defn 计算总和 [列表]
  (reduce + 0 列表))
\`\`\`
`;

  const tmpRoot = await mkdtemp(path.join(os.tmpdir(), 'clogem-code-font-e2e-'));
  try {
    // 2a. Default :code-font nil across presets on <html lang="zh-Hans">
    const defaultSite = path.join(tmpRoot, 'default-site');
    await mkdir(path.join(defaultSite, 'content', '01.Guide'), { recursive: true });
    await writeFile(
      path.join(defaultSite, 'site.edn'),
      `{:site {:title "代码字体默认栈" :url "https://example.org"}
 :langs {:default :zh-Hans :enabled [:zh-Hans :en]}
 :theme {:presets :all}
 :search {:provider :none}
 :highlight {:provider :chroma}}
`,
      'utf8'
    );
    await writeFile(path.join(defaultSite, 'content', '01.Guide', '01.code.zh-Hans.md'), zhMd, 'utf8');

    const defRes = await runSiteBuild(defaultSite);
    if (defRes.missing) {
      console.log('  skip: bb is not on PATH');
      return;
    }
    t.check(defRes.code === 0, `zh-Hans default code-font build exited ${defRes.code}: ${defRes.out.slice(-400)}`);
    if (defRes.code === 0) {
      for (const presetQuery of ['', '?theme=gazette', '?theme=monograph']) {
        const p = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
        await mountDist(p, t, path.join(defaultSite, 'dist'));
        await p.goto(new URL(`pages/zhcf01/${presetQuery}`, t.baseURL).href, { waitUntil: 'load' });
        const styles = await p.evaluate(() => {
          const tokenSpan = document.querySelector('pre.clogem-code.chroma code .cl span');
          const kbdSpan = document.querySelector('.clogem-content kbd span');
          const proseP = document.querySelector('.clogem-content p');
          const switcherSpan = document.querySelector('.clogem-langs [lang="zh-Hans"]');
          const labelTd = [...document.querySelectorAll('.clogem-content table tbody td:first-child')].pop();
          const tdRect = labelTd ? labelTd.getBoundingClientRect() : null;
          let lineCount = 0;
          if (labelTd) {
            const range = document.createRange();
            range.selectNodeContents(labelTd);
            lineCount = range.getClientRects().length;
          }
          return {
            htmlLang: document.documentElement.lang,
            tokenFont: tokenSpan ? getComputedStyle(tokenSpan).fontFamily : '',
            kbdSpanFont: kbdSpan ? getComputedStyle(kbdSpan).fontFamily : '',
            proseFont: proseP ? getComputedStyle(proseP).fontFamily : '',
            switcherFont: switcherSpan ? getComputedStyle(switcherSpan).fontFamily : '',
            firstColWidth: tdRect ? tdRect.width : 0,
            firstColLines: lineCount,
          };
        });
        t.check(styles.htmlLang === 'zh-Hans', `zh-Hans${presetQuery}: <html lang="zh-Hans">`);
        t.check(
          styles.firstColWidth >= 150 && styles.firstColLines === 1,
          `zh-Hans${presetQuery}: 8-char CJK table first-column label stays on 1 line (width=${styles.firstColWidth.toFixed(1)}px, lines=${styles.firstColLines})`
        );
        t.check(
          /^"?Cascadia Code"?\b/.test(styles.tokenFont) &&
            !/^(?:"?Source Han|"?Segoe UI)/i.test(styles.tokenFont),
          `zh-Hans${presetQuery}: Chroma tokenSpan fontFamily begins with Cascadia Code (${styles.tokenFont})`
        );
        t.check(
          /^"?Cascadia Code"?\b/.test(styles.kbdSpanFont),
          `zh-Hans${presetQuery}: nested <kbd><span> fontFamily begins with Cascadia Code (${styles.kbdSpanFont})`
        );
        t.check(
          Boolean(styles.proseFont) &&
            !/^"?Cascadia Code"?\b/.test(styles.proseFont) &&
            /Source Han/i.test(styles.proseFont),
          `zh-Hans${presetQuery}: prose paragraph keeps CJK body font stack (${styles.proseFont})`
        );
        t.check(
          Boolean(styles.switcherFont) &&
            !/^"?Cascadia Code"?\b/.test(styles.switcherFont) &&
            /Source Han/i.test(styles.switcherFont),
          `zh-Hans${presetQuery}: navbar language switcher <span lang="zh-Hans"> keeps CJK font stack (${styles.switcherFont})`
        );
        await p.close();
      }
    }

    // 2b. Configurable self-hosted :code-font {:family "Fira Code" :src ... :ligatures true} on <html lang="zh-Hans">
    const customSite = path.join(tmpRoot, 'custom-site');
    await mkdir(path.join(customSite, 'content', '01.Guide'), { recursive: true });
    await mkdir(path.join(customSite, 'assets', 'fonts'), { recursive: true });
    await cp(
      path.join(repo, 'src', 'clogem', 'theme', 'resources', 'fonts', 'noto-sans-tamil-400.woff2'),
      path.join(customSite, 'assets', 'fonts', 'FiraCode-Regular.woff2')
    );
    await writeFile(
      path.join(customSite, 'site.edn'),
      `{:site {:title "自定义代码字体" :url "https://example.org"}
 :langs {:default :zh-Hans :enabled [:zh-Hans]}
 :theme {:preset :monograph
         :code-font {:family "Fira Code"
                     :src "assets/fonts/FiraCode-Regular.woff2"
                     :ligatures true}}
 :search {:provider :none}
 :highlight {:provider :chroma}}
`,
      'utf8'
    );
    await writeFile(path.join(customSite, 'content', '01.Guide', '01.code.zh-Hans.md'), zhMd, 'utf8');

    const custRes = await runSiteBuild(customSite);
    t.check(custRes.code === 0, `zh-Hans custom :code-font build exited ${custRes.code}: ${custRes.out.slice(-400)}`);
    if (custRes.code === 0) {
      const requested = [];
      const p = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light' });
      await mountDist(p, t, path.join(customSite, 'dist'), requested);
      await p.goto(new URL('pages/zhcf01/', t.baseURL).href, { waitUntil: 'load' });
      const customStyles = await p.evaluate(() => {
        const tokenSpan = document.querySelector('pre.clogem-code.chroma code .cl span');
        return {
          tokenFont: tokenSpan ? getComputedStyle(tokenSpan).fontFamily : '',
          ligatures: tokenSpan ? getComputedStyle(tokenSpan).fontVariantLigatures : '',
        };
      });
      t.check(
        /^"?Fira Code"?\b/.test(customStyles.tokenFont),
        `zh-Hans custom :code-font: Chroma tokenSpan fontFamily begins with Fira Code (${customStyles.tokenFont})`
      );
      t.check(
        customStyles.ligatures === 'contextual',
        `zh-Hans custom :code-font (:ligatures true on monograph): fontVariantLigatures is contextual (${customStyles.ligatures})`
      );
      t.check(
        requested.some((u) => u === '/clogem/css/code-font.css'),
        `zh-Hans custom :code-font loaded /clogem/css/code-font.css (${JSON.stringify(requested)})`
      );
      await p.close();
    }
  } finally {
    await rm(tmpRoot, { recursive: true, force: true }).catch(() => {});
  }
});

test('configurable Markdown table :overflow :fit, multi-column :sticky-columns, sticky code line numbers, and per-page front matter overrides', async ({ t }) => {
  const tmpSite = await mkdtemp(path.join(os.tmpdir(), 'clogem-tables-sticky-e2e-'));
  try {
    await mkdir(path.join(tmpSite, 'content', '01.Guide'), { recursive: true });
    // Site default: :overflow :scroll, :sticky-columns 0, :sticky-line-numbers false
    await writeFile(
      path.join(tmpSite, 'site.edn'),
      `{:site {:title "Tables & Sticky Gutter E2E" :url "https://example.org"}
 :langs {:default :en :enabled [:en]}
 :search {:provider :none}
 :highlight {:provider :chroma :line-numbers true :sticky-line-numbers false}
 :markdown {:tables {:overflow :scroll :sticky-columns 0}}}
`,
      'utf8'
    );

    // Page A: per-page `tables: {overflow: fit}` + `stickyLineNumbers: true`
    await writeFile(
      path.join(tmpSite, 'content', '01.Guide', '01.fit-and-sticky-ln.md'),
      `---
title: Fit Table & Sticky Code Gutter
date: "2026-04-01"
permalink: /pages/tblfit/
tables:
  overflow: fit
stickyLineNumbers: true
---

| Parameter | Expression / Token | Complexity Bound | Detailed Behavioural Notes |
| --- | --- | --- | --- |
| Bandwidth Estimator | \`extremely_long_unbroken_kernel_bandwidth_identifier_token_alpha_beta_gamma_delta_0123456789\` | \`O(N_samples * log(N_samples) * D_dimensions)\` | Automatically wraps long tokens and prose inside the article column with zero horizontal overflow. |
| Tail Regularization | \`adaptive_boundary_reflection_and_variance_stabilization_pipeline_stage_v2\` | \`O(K_knots^2 + N_grid_points_evaluated_per_pass)\` | Ensures every column shrinks gracefully within the container width. |

\`\`\`clojure{2}
(defn compute-wide-pipeline [dataset configuration-map]
  (let [result (merge-with + dataset {:very-long-configuration-parameter-alpha 1001 :very-long-configuration-parameter-beta 2002 :very-long-configuration-parameter-gamma 3003 :very-long-configuration-parameter-delta 4004})]
    result))
\`\`\`
`,
      'utf8'
    );

    // Page B: per-page `tables: {sticky-columns: 2}` on a wide scrollable 5-column table
    await writeFile(
      path.join(tmpSite, 'content', '01.Guide', '02.sticky-two-cols.md'),
      `---
title: Sticky Two Columns
date: "2026-04-02"
permalink: /pages/tblst2/
tables:
  sticky-columns: 2
---

| Model Family | Variant Tier | Context Window & Throughput Benchmark | Memory Footprint & Quantization Profile | Multi-Language Evaluation Summary |
| --- | --- | --- | --- | --- |
| Transformer-XL | Dense-70B | Sustains 128k token context window with chunked prefill attention and flash decoding kernels across 8 nodes | Requires 140 GB FP16 or 42 GB 4-bit AWQ weights plus KV cache reservation | Strong cross-lingual transfer across 10 benchmark languages including CJK and Tamil |
| Mixture-of-Experts | Sparse-8x22B | Routes each token to top-2 experts for high throughput and low active FLOPs per generated token | Holds 176B total parameters in VRAM while activating 39B parameters per forward step | Excels at code synthesis, mathematical derivations, and structured table reasoning |
`,
      'utf8'
    );

    // Page C: un-overridden default page
    await writeFile(
      path.join(tmpSite, 'content', '01.Guide', '03.default-page.md'),
      `---
title: Default Table Page
date: "2026-04-03"
permalink: /pages/tbldef/
---

| Key | Value |
| --- | --- |
| mode | default |
`,
      'utf8'
    );

    const buildRes = await new Promise((resolve) => {
      let out = '';
      const child = spawn(
        'bb',
        ['--config', path.join(repo, 'bb.edn'), 'build', '--no-search', '--no-write'],
        { cwd: tmpSite, env: process.env }
      );
      child.stdout.on('data', (d) => { out += d; });
      child.stderr.on('data', (d) => { out += d; });
      child.on('error', (e) => resolve({ code: -1, out: e.message, missing: e.code === 'ENOENT' }));
      child.on('close', (code) => resolve({ code, out }));
    });

    if (buildRes.missing) {
      console.log('  skip: bb is not on PATH');
      return;
    }
    t.check(buildRes.code === 0, `tables/sticky fixture build exited ${buildRes.code}: ${buildRes.out.slice(-400)}`);
    if (buildRes.code !== 0) return;

    const dist = path.join(tmpSite, 'dist');

    // 1. Verify Page A (:overflow :fit + stickyLineNumbers: true)
    {
      const reqs = [];
      const page = await t.newPage({ viewport: { width: 960, height: 800 }, colorScheme: 'light' });
      await mountDist(page, t, dist, reqs);
      await page.goto(new URL('pages/tblfit/', t.baseURL).href, { waitUntil: 'load' });

      const fitInfo = await page.evaluate(() => {
        const prose = document.querySelector('.clogem-content');
        const tbl = prose.querySelector('table');
        const codeEl = prose.querySelector('pre.clogem-code.line-numbers > code');
        codeEl.scrollLeft = 180;
        const line1 = codeEl.querySelector('.line');
        const line2Hl = codeEl.querySelector('.line.hl');
        const before1 = getComputedStyle(line1, '::before');
        const before2 = getComputedStyle(line2Hl, '::before');
        return {
          overflowAttr: document.documentElement.getAttribute('data-table-overflow'),
          stickyLnAttr: document.documentElement.getAttribute('data-code-sticky-ln'),
          tableScrollWidth: tbl.scrollWidth,
          proseClientWidth: prose.clientWidth,
          codeScrollLeft: codeEl.scrollLeft,
          lnPosition: before1.position,
          lnLeft: before1.left,
          lnBg: before1.backgroundColor,
          hlBg: before2.backgroundColor,
        };
      });

      t.check(fitInfo.overflowAttr === 'fit', `Page A sets data-table-overflow="fit" (got ${fitInfo.overflowAttr})`);
      t.check(
        fitInfo.tableScrollWidth <= fitInfo.proseClientWidth + 1,
        `:overflow :fit keeps wide 4-column table inside .clogem-content (${fitInfo.tableScrollWidth} <= ${fitInfo.proseClientWidth + 1})`
      );
      t.check(
        fitInfo.stickyLnAttr === 'true' &&
          fitInfo.codeScrollLeft >= 150 &&
          fitInfo.lnPosition === 'sticky' &&
          fitInfo.lnLeft === '0px' &&
          fitInfo.lnBg !== 'rgba(0, 0, 0, 0)' &&
          fitInfo.hlBg !== fitInfo.lnBg,
        `stickyLineNumbers: true pins .line::before at left: 0px with opaque codeBg / codeHlBg while code scrolls (${JSON.stringify(fitInfo)})`
      );
      t.check(!reqs.includes('/clogem/js/tables.js'), `Page A (:overflow :fit) loads 0 js/tables.js (${JSON.stringify(reqs)})`);
      await page.close();
    }

    // 2. Verify Page B (:sticky-columns 2 on wide 5-column table, scrolled horizontally by 200px)
    {
      const reqs = [];
      const page = await t.newPage({ viewport: { width: 820, height: 800 }, colorScheme: 'light' });
      await mountDist(page, t, dist, reqs);
      await page.goto(new URL('pages/tblst2/', t.baseURL).href, { waitUntil: 'load' });

      const stickyInfo = await page.evaluate(() => {
        const tbl = document.querySelector('.clogem-content table');
        const row = tbl.querySelector('tbody tr');
        const c1 = row.cells[0];
        const c2 = row.cells[1];
        const c3 = row.cells[2];
        const col1Width = c1.getBoundingClientRect().width;
        tbl.scrollLeft = 200;
        const tblLeft = tbl.getBoundingClientRect().left;
        const r1 = c1.getBoundingClientRect();
        const r2 = c2.getBoundingClientRect();
        const r3 = c3.getBoundingClientRect();
        return {
          stickyAttr: document.documentElement.getAttribute('data-table-sticky'),
          hasInlineStyle: c1.hasAttribute('style') || c2.hasAttribute('style'),
          scrollLeft: tbl.scrollLeft,
          col1Width,
          c1Offset: r1.left - tblLeft,
          c2Offset: r2.left - tblLeft,
          c3Offset: r3.left - tblLeft,
          c2RightRel: r2.right - tblLeft,
        };
      });

      t.check(reqs.includes('/clogem/js/tables.js'), 'Page B (:sticky-columns 2) loaded /clogem/js/tables.js');
      t.check(stickyInfo.stickyAttr === '2', `Page B sets data-table-sticky="2"`);
      t.check(!stickyInfo.hasInlineStyle, 'adoptedStyleSheets emits 0 inline style= attributes on sticky cells');
      t.check(stickyInfo.scrollLeft >= 180, `wide 5-column table scrolled horizontally (scrollLeft=${stickyInfo.scrollLeft})`);
      t.check(
        Math.abs(stickyInfo.c1Offset - 0) <= 1,
        `sticky column 1 stays pinned at left === 0 while scrolled (offset=${stickyInfo.c1Offset.toFixed(2)})`
      );
      t.check(
        Math.abs(stickyInfo.c2Offset - stickyInfo.col1Width) <= 1.5,
        `sticky column 2 stays pinned at left === col1Width (${stickyInfo.c2Offset.toFixed(2)} vs ${stickyInfo.col1Width.toFixed(2)})`
      );
      t.check(
        stickyInfo.c3Offset < stickyInfo.c2RightRel - 50,
        `non-sticky column 3 scrolled underneath sticky column 2 (c3=${stickyInfo.c3Offset.toFixed(1)} < c2Right=${stickyInfo.c2RightRel.toFixed(1)})`
      );
      await page.close();
    }

    // 3. Verify Page C (default page has 0 extra attributes and 0 js/tables.js requests)
    {
      const reqs = [];
      const page = await t.newPage({ viewport: { width: 960, height: 700 }, colorScheme: 'light' });
      await mountDist(page, t, dist, reqs);
      await page.goto(new URL('pages/tbldef/', t.baseURL).href, { waitUntil: 'load' });
      const defAttrs = await page.evaluate(() => ({
        ov: document.documentElement.getAttribute('data-table-overflow'),
        st: document.documentElement.getAttribute('data-table-sticky'),
        ln: document.documentElement.getAttribute('data-code-sticky-ln'),
      }));
      t.check(
        defAttrs.ov === null && defAttrs.st === null && defAttrs.ln === null && !reqs.includes('/clogem/js/tables.js'),
        `default Page C emits 0 extra <html> attributes and loads 0 js/tables.js (${JSON.stringify(defAttrs)})`
      );
      await page.close();
    }
  } finally {
    await rm(tmpSite, { recursive: true, force: true }).catch(() => {});
  }
});

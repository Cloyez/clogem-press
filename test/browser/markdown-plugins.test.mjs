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

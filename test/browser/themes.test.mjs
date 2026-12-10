// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Visual & interactive browser verification for:
//   1. Clean `.clogem-static-jump` labels (zero route suffix in button text) +
//      `data-tooltip` (`"#/"`, `"/cv~/"`) hover/focus route-prefix tooltip;
//   2. Refined multi-level navbar dropdown (`<details open>` subgroup headers,
//      `borderInlineStartWidth === '0px'`, no crude 2px left border bar);
//   3. Bottom-left `.clogem-theme-picker` opening, listing 7 built-in presets +
//      custom `nord-ink`, live visual switching (`washi` contrasting dark topbar,
//      `gazette` `0px` sharp broadsheet corners, `bento` `18px` floating islands,
//      `nord-ink` custom Arctic palette), `?theme=...` internal link propagation,
//      `Escape` dismissal, and `0` `localStorage`/`sessionStorage` entries;
//   4. 2-column (`1024×740`) Left-Stacked Sticky TOC across multiple themes
//      (`default`, `porcelain`, `washi`, `gazette`, `monograph`, `nord-ink`):
//      sits below `.clogem-sidebar` at `scrollY = 0`, scrolls upward together
//      with `.clogem-sidebar`, and sticks cleanly on the left ~`16–22px` below
//      the TitleBar once `.clogem-sidebar` scrolls out of view.

import { spawn } from 'node:child_process';
import { cp, mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from './harness.mjs';

const repo = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');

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

const nordInkCss = `/* Custom theme fixture: Nord Ink */
html[data-theme="nord-ink"],
html[data-theme="nord-ink"].theme-mode-light {
  --bodyBg: #eef2f6;
  --mainBg: #ffffff;
  --sidebarBg: #f8fafc;
  --blurBg: rgba(255, 255, 255, 0.9);
  --customBlockBg: #e8eef5;
  --textColor: #1e293b;
  --textLightenColor: #18426b;
  --textColorSubtle: #475569;
  --borderColor: #cbd5e1;
  --accent: #23588e;
  --codeBg: #f1f5f9;
  --codeColor: #1e293b;
  --codeLineNumber: #475569;
  --codeHlBg: #e0ecff;
  --shadowColor: rgba(15, 23, 42, 0.08);
  --linesColor: rgba(35, 88, 142, 0.04);
  color-scheme: light;
}
html[data-theme="nord-ink"].theme-mode-read {
  --bodyBg: #eae4d5;
  --mainBg: #f5f1e6;
  --sidebarBg: #f2ede1;
  --blurBg: rgba(245, 241, 230, 0.92);
  --customBlockBg: #ebe5d6;
  --textColor: #2e2a24;
  --textLightenColor: #174168;
  --textColorSubtle: #575248;
  --borderColor: #d5ccb8;
  --accent: #1f5385;
  --codeBg: #242933;
  --codeColor: #d8dee9;
  --codeLineNumber: #9aa5b5;
  --codeHlBg: #2e3846;
  color-scheme: light;
}
html[data-theme="nord-ink"].theme-mode-dark {
  --bodyBg: #141923;
  --mainBg: #1c2230;
  --sidebarBg: #181e2a;
  --blurBg: rgba(28, 34, 48, 0.9);
  --customBlockBg: #242c3d;
  --textColor: #e2e8f0;
  --textLightenColor: #93c5fd;
  --textColorSubtle: #9ba8ba;
  --borderColor: #2e384d;
  --accent: #7ab8f5;
  --codeBg: #151a24;
  --codeColor: #e2e8f0;
  --codeLineNumber: #9ba8ba;
  --codeHlBg: #223047;
  color-scheme: dark;
}
@media (prefers-color-scheme: dark) {
  html[data-theme="nord-ink"].theme-mode-auto {
    --bodyBg: #141923;
    --mainBg: #1c2230;
    --sidebarBg: #181e2a;
    --blurBg: rgba(28, 34, 48, 0.9);
    --customBlockBg: #242c3d;
    --textColor: #e2e8f0;
    --textLightenColor: #93c5fd;
    --textColorSubtle: #9ba8ba;
    --borderColor: #2e384d;
    --accent: #7ab8f5;
    --codeBg: #151a24;
    --codeColor: #e2e8f0;
    --codeLineNumber: #9ba8ba;
    --codeHlBg: #223047;
    color-scheme: dark;
  }
}
html[data-theme="nord-ink"].theme-style-line { --bodyBg: var(--mainBg); }
html[data-theme="nord-ink"] :is(.clogem-main:not(.clogem-main--posts), .clogem-sidebar,
                                .clogem-home-right > section, .clogem-post-card) {
  border-radius: 10px;
}
`;

let sharedBuildPromise = null;

async function buildThemesFixture() {
  if (!sharedBuildPromise) {
    sharedBuildPromise = (async () => {
      const site = await mkdtemp(path.join(os.tmpdir(), 'clogem-themes-e2e-'));
      await cp(path.join(repo, 'test', 'examples', 'demo-site'), site, {
        recursive: true,
        filter: (src) => !src.split(path.sep).includes('dist'),
      });

      await mkdir(path.join(site, 'themes'), { recursive: true });
      await writeFile(path.join(site, 'themes', 'nord-ink.css'), nordInkCss, 'utf8');

      await mkdir(path.join(site, 'static-pages', 'hash-cv'), { recursive: true });
      await writeFile(
        path.join(site, 'static-pages', 'hash-cv', 'index.html'),
        '<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Hash CV</title></head><body><h1>Online CV</h1></body></html>',
        'utf8'
      );
      await mkdir(path.join(site, 'static-pages', 'sub-cv'), { recursive: true });
      await writeFile(
        path.join(site, 'static-pages', 'sub-cv', 'index.html'),
        '<!doctype html><html lang="en"><head><meta charset="utf-8"><title>Academic Homepage</title></head><body><h1>Academic</h1></body></html>',
        'utf8'
      );

      let edn = await readFile(path.join(site, 'site.edn'), 'utf8');
      edn = edn.replace(
        /:nav\s+\[[\s\S]*?\n\s*:theme\s+\{/,
        `:nav [{:text {:en "Home" :zh-Hans "首页" :zh-Hant "首頁" :ms "Laman utama" :ta "முகப்பு"} :link "/"}
       {:text {:en "Guide" :zh-Hans "指南" :zh-Hant "指南" :ms "Panduan" :ta "வழிகாட்டி"}
        :link "/pages/559f0f/"
        :items [{:text {:en "Core Concepts" :zh-Hans "核心概念"}
                 :items [{:text {:en "Conventions" :zh-Hans "目录约定"} :link "/pages/643259/"}
                         {:text {:en "Containers" :zh-Hans "容器块"} :link "/pages/c0nta1/"}]}
                {:text {:en "Advanced" :zh-Hans "进阶专题"}
                 :items [{:text {:en "Deep" :zh-Hans "深层"} :link "/pages/c4d33p/"}]}]}
       {:text {:en "Browse" :zh-Hans "浏览" :zh-Hant "瀏覽" :ms "Semak imbas" :ta "உலாவு"}
        :items [{:text {:en "Categories" :zh-Hans "分类"} :link "/categories/"}
                {:text {:en "Tags" :zh-Hans "标签"} :link "/tags/"}
                {:text {:en "Archives" :zh-Hans "归档"} :link "/archives/"}]}]

 :static-pages
 [{:id "hash-cv"
   :dir "static-pages/hash-cv"
   :prefix "#/"
   :label {:en "Online CV" :zh-Hans "在线简历"}
   :tooltip :prefix
   :aria-label {:en "Open Online CV" :zh-Hans "打开在线简历"}
   :position :both}
  {:id "sub-cv"
   :dir "static-pages/sub-cv"
   :prefix "cv~/"
   :label {:en "Academic" :zh-Hans "学术主页"}
   :tooltip :prefix
   :aria-label {:en "Open Academic Homepage" :zh-Hans "打开学术主页"}
   :position :both}]

 :theme {:presets :all
         :custom-themes [{:id :nord-ink
                          :css "themes/nord-ink.css"
                          :swatch "#23588e"
                          :surface "#eef2f6"
                          :label {:en "Nord Ink" :zh-Hans "北极墨色"}
                          :desc {:en "Cool Arctic slate & frost accents"
                                 :zh-Hans "冷冽北极石板灰蓝配色"}}] `
      );
      await writeFile(path.join(site, 'site.edn'), edn, 'utf8');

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

async function mountDist(page, t, dist) {
  await page.route(new URL('/**', t.baseURL).href, async (route) => {
    const u = new URL(route.request().url());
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

async function openFixture(page, t, relWithQuery) {
  await page.goto(new URL(relWithQuery, t.baseURL).href, { waitUntil: 'load' });
  await page.evaluate(() => Promise.race([document.fonts.ready, new Promise((r) => setTimeout(r, 1000))]));
  await page.waitForTimeout(80);
}

async function scrollTop(page, y) {
  return page.evaluate((y) => {
    scrollTo({ top: y, behavior: 'instant' });
    return scrollY;
  }, y);
}

test('clean static-jump tooltips and refined multi-level navbar dropdown', async ({ t }) => {
  const { dist, res } = await buildThemesFixture();
  if (res.missing) {
    console.log('  skip: bb is not on PATH');
    return;
  }
  t.check(res.code === 0, `themes fixture build exited ${res.code}: ${res.out.slice(-400)}`);
  if (res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light', reducedMotion: 'reduce' });
  await mountDist(page, t, dist);

  // Check English home ('') and Chinese home ('zh-Hans/', which renders blogger card jumps too)
  await openFixture(page, t, '');
  const enJumps = await page.evaluate(() =>
    [...document.querySelectorAll('.clogem-navbar__nav .clogem-static-jump')].map((a) => ({
      id: a.getAttribute('data-static-id'),
      text: a.textContent.trim(),
      href: a.getAttribute('href'),
      tooltip: a.getAttribute('data-tooltip'),
      beforeOpacity: getComputedStyle(a, '::after').opacity,
      afterContent: getComputedStyle(a, '::after').content,
    }))
  );

  t.check(enJumps.length === 2, `English navbar renders 2 static-jump pills (got ${enJumps.length})`);
  t.check(
    enJumps[0]?.text === 'Online CV' &&
      !enJumps[0]?.text.includes('(') &&
      enJumps[0]?.tooltip === '#/' &&
      enJumps[0]?.afterContent === '"#/"' &&
      enJumps[0]?.beforeOpacity === '0',
    `hash-cv pill has clean label & #/ tooltip: ${JSON.stringify(enJumps[0])}`
  );
  t.check(
    enJumps[1]?.text === 'Academic' &&
      !enJumps[1]?.text.includes('(') &&
      enJumps[1]?.tooltip === '/cv~/' &&
      enJumps[1]?.href === '/cv~/' &&
      enJumps[1]?.afterContent === '"/cv~/"',
    `sub-cv pill has clean label & /cv~/ tooltip: ${JSON.stringify(enJumps[1])}`
  );

  // Hover reveals ::after tooltip
  await page.hover('.clogem-navbar__nav .clogem-static-jump[data-static-id="sub-cv"]');
  const hoveredTooltip = await page.evaluate(() => {
    const a = document.querySelector('.clogem-navbar__nav .clogem-static-jump[data-static-id="sub-cv"]');
    const cs = getComputedStyle(a, '::after');
    return { opacity: cs.opacity, visibility: cs.visibility, content: cs.content };
  });
  t.check(
    hoveredTooltip.opacity === '1' && hoveredTooltip.visibility === 'visible',
    `hovering static-jump reveals ::after route-prefix tooltip (${JSON.stringify(hoveredTooltip)})`
  );

  // Multi-level navbar dropdown (Guide -> click caret so <a href> inside <summary> does not navigate)
  const guideCaret = page.locator('.clogem-navbar__nav > ul > li.has-items > details > summary > .clogem-navbar__caret').first();
  await guideCaret.click();
  const dropdownState = await page.evaluate(() => {
    const topDetails = document.querySelector('.clogem-navbar__nav > ul > li.has-items > details');
    const subDetails = [...topDetails.querySelectorAll('.clogem-navbar__menu details')];
    const subMenus = [...topDetails.querySelectorAll('.clogem-navbar__menu .clogem-navbar__menu')];
    const secondGroupLi = topDetails.querySelectorAll(':scope > .clogem-navbar__menu > li.has-items')[1];
    return {
      topOpen: topDetails.open,
      subCount: subDetails.length,
      allSubsOpen: subDetails.every((d) => d.open),
      subHeaders: subDetails.map((d) => d.querySelector('summary').textContent.trim()),
      subCaretsHidden: subDetails.every((d) => getComputedStyle(d.querySelector('.clogem-navbar__caret')).display === 'none'),
      borderInlineStartWidths: subMenus.map((u) => getComputedStyle(u).borderInlineStartWidth),
      borderLeftWidths: subMenus.map((u) => getComputedStyle(u).borderLeftWidth),
      secondGroupTopRule: secondGroupLi ? getComputedStyle(secondGroupLi).borderTopWidth : null,
      bulletWidth: getComputedStyle(subMenus[0].querySelector('a'), '::before').width,
    };
  });

  t.check(
    dropdownState.topOpen && dropdownState.subCount === 2 && dropdownState.allSubsOpen,
    `multi-level dropdown opens with 2 pre-expanded <details open> subgroups (${JSON.stringify(dropdownState)})`
  );
  t.check(
    dropdownState.borderInlineStartWidths.every((w) => w === '0px') &&
      dropdownState.borderLeftWidths.every((w) => w === '0px'),
    `nested subgroup menus have 0px inline-start border (no crude 2px bar): ${dropdownState.borderInlineStartWidths}`
  );
  t.check(
    dropdownState.subCaretsHidden && dropdownState.secondGroupTopRule === '1px' && dropdownState.bulletWidth === '4px',
    `desktop subgroup headers hide carets, separate groups with 1px rule, and draw 4px bullet dots (${JSON.stringify(dropdownState)})`
  );

  // Chinese home blogger card static-jump pills also carry clean labels + data-tooltip
  await openFixture(page, t, 'zh-Hans/');
  const zhBloggerJumps = await page.evaluate(() =>
    [...document.querySelectorAll('.clogem-home-right .clogem-blogger__static .clogem-static-jump')].map((a) => ({
      text: a.textContent.trim(),
      tooltip: a.getAttribute('data-tooltip'),
    }))
  );
  t.check(
    zhBloggerJumps.length === 2 &&
      zhBloggerJumps[0].text === '在线简历' &&
      zhBloggerJumps[0].tooltip === '#/' &&
      zhBloggerJumps[1].text === '学术主页' &&
      zhBloggerJumps[1].tooltip === '/cv~/',
    `zh-Hans blogger card static-jump pills use clean labels + prefix tooltips (${JSON.stringify(zhBloggerJumps)})`
  );

  await page.close();
});

test('bottom-left theme picker, 7 built-ins + custom nord-ink, URL propagation, Escape, and zero storage', async ({ t }) => {
  const { dist, res } = await buildThemesFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light', reducedMotion: 'reduce' });
  await mountDist(page, t, dist);
  await openFixture(page, t, 'pages/c0nta1/');

  const initPicker = await page.evaluate(() => {
    const picker = document.querySelector('.clogem-theme-picker');
    const r = picker.getBoundingClientRect();
    const opts = [...picker.querySelectorAll('a[data-clogem-theme]')].map((a) => a.getAttribute('data-clogem-theme'));
    const anyInlineStyle = !!picker.querySelector('[style]') || picker.hasAttribute('style');
    return {
      shown: picker.checkVisibility(),
      left: r.left,
      bottomGap: innerHeight - r.bottom,
      opts,
      anyInlineStyle,
      htmlTheme: document.documentElement.getAttribute('data-theme'),
      lsLen: localStorage.length,
      ssLen: sessionStorage.length,
    };
  });

  t.check(
    initPicker.shown && initPicker.left >= 8 && initPicker.left <= 40 && initPicker.bottomGap >= 8 && initPicker.bottomGap <= 40,
    `bottom-left .clogem-theme-picker positioned cleanly (${JSON.stringify(initPicker)})`
  );
  t.check(!initPicker.anyInlineStyle, 'theme picker emits zero inline style= attributes');
  t.check(
    initPicker.opts.join(',') === 'default,porcelain,bento,washi,gazette,atelier,monograph,nord-ink',
    `picker lists 7 built-ins + custom nord-ink in order (got ${initPicker.opts.join(',')})`
  );
  t.check(initPicker.lsLen === 0 && initPicker.ssLen === 0, 'initial storage has 0 entries');

  // Resting state: compact circular emblem without visible text; expands with label on hover and collapses on mouse leave
  await page.mouse.move(600, 100);
  const readTriggerGeom = () =>
    page.evaluate(() => {
      const trig = document.querySelector('.clogem-theme-picker__trigger');
      const dot = trig.querySelector('.clogem-theme-picker__dot');
      const cur = trig.querySelector('.clogem-theme-picker__current');
      const caret = trig.querySelector('.clogem-theme-picker__caret');
      const tr = trig.getBoundingClientRect();
      const dr = dot.getBoundingClientRect();
      const cr = cur.getBoundingClientRect();
      return {
        trigW: tr.width,
        trigH: tr.height,
        dotCenterOffset: Math.abs((dr.left + dr.right) / 2 - (tr.left + tr.right) / 2),
        curW: cr.width,
        curOpacity: getComputedStyle(cur).opacity,
        caretW: caret.getBoundingClientRect().width,
      };
    });
  const restGeom = await readTriggerGeom();
  t.check(
    Math.abs(restGeom.trigW - restGeom.trigH) <= 1.5 &&
      restGeom.dotCenterOffset <= 1.2 &&
      restGeom.curW <= 1 &&
      restGeom.curOpacity === '0' &&
      restGeom.caretW <= 1,
    `picker trigger rests as centered text-free circle (${JSON.stringify(restGeom)})`
  );

  await page.locator('.clogem-theme-picker__trigger').hover();
  const hoverGeom = await readTriggerGeom();
  t.check(
    hoverGeom.trigW >= restGeom.trigW + 35 &&
      Math.abs(hoverGeom.trigH - restGeom.trigH) <= 1 &&
      hoverGeom.curW >= 28 &&
      hoverGeom.curOpacity === '1' &&
      hoverGeom.caretW >= 6,
    `hovering picker trigger expands pill with active theme text (${JSON.stringify(hoverGeom)})`
  );

  await page.mouse.move(600, 100);
  const leaveGeom = await readTriggerGeom();
  t.check(
    Math.abs(leaveGeom.trigW - leaveGeom.trigH) <= 1.5 && leaveGeom.curW <= 1 && leaveGeom.curOpacity === '0',
    `moving pointer off trigger restores text-free circular emblem (${JSON.stringify(leaveGeom)})`
  );

  // Open picker and dismiss with Escape -> closes details and returns focus to trigger
  await page.locator('.clogem-theme-picker__trigger').click();
  t.check(
    await page.evaluate(() => document.querySelector('.clogem-theme-picker__details').open),
    'clicking trigger opens theme picker menu'
  );
  await page.keyboard.press('Escape');
  const afterEsc = await page.evaluate(() => ({
    open: document.querySelector('.clogem-theme-picker__details').open,
    focusedTrigger: document.activeElement === document.querySelector('.clogem-theme-picker__trigger'),
  }));
  t.check(!afterEsc.open && afterEsc.focusedTrigger, `Escape closes picker and focuses trigger (${JSON.stringify(afterEsc)})`);

  // Switch to washi -> contrasting dark charcoal topbar + wave-paper SVG canvas
  await page.locator('.clogem-theme-picker__trigger').click();
  await page.locator('.clogem-theme-picker__option[data-clogem-theme="washi"]').click();
  const washiState = await page.evaluate(() => {
    const nb = document.querySelector('.clogem-navbar');
    const brand = document.querySelector('.clogem-navbar__brand');
    return {
      theme: document.documentElement.getAttribute('data-theme'),
      search: location.search,
      open: document.querySelector('.clogem-theme-picker__details').open,
      navBg: getComputedStyle(nb).backgroundColor,
      navImg: getComputedStyle(nb).backgroundImage,
      brandColor: getComputedStyle(brand).color,
      htmlImg: getComputedStyle(document.documentElement).backgroundImage,
    };
  });
  t.check(
    washiState.theme === 'washi' &&
      washiState.search === '?theme=washi' &&
      !washiState.open &&
      washiState.navBg === 'rgb(43, 45, 48)' &&
      washiState.brandColor === 'rgb(253, 255, 239)' &&
      washiState.navImg.includes('data:image/svg+xml') &&
      washiState.htmlImg.includes('data:image/svg+xml'),
    `washi applies dark contrasting topbar & wave-paper SVG (${JSON.stringify(washiState)})`
  );

  // Switch to gazette -> 0px corners, unboxed newsprint, uppercase monospace chrome
  await page.locator('.clogem-theme-picker__trigger').click();
  await page.locator('.clogem-theme-picker__option[data-clogem-theme="gazette"]').click();
  const gazetteState = await page.evaluate(() => {
    const main = document.querySelector('main.clogem-main');
    const jump = document.querySelector('.clogem-static-jump');
    return {
      theme: document.documentElement.getAttribute('data-theme'),
      search: location.search,
      mainRadius: getComputedStyle(main).borderRadius,
      mainShadow: getComputedStyle(main).boxShadow,
      jumpRadius: getComputedStyle(jump).borderRadius,
      jumpTransform: getComputedStyle(jump).textTransform,
      htmlBg: getComputedStyle(document.documentElement).backgroundColor,
    };
  });
  t.check(
    gazetteState.theme === 'gazette' &&
      gazetteState.search === '?theme=gazette' &&
      gazetteState.mainRadius === '0px' &&
      gazetteState.mainShadow === 'none' &&
      gazetteState.jumpRadius === '0px' &&
      gazetteState.jumpTransform === 'uppercase' &&
      gazetteState.htmlBg === 'rgb(250, 248, 244)',
    `gazette applies 0px corners, zero shadows & uppercase monospace chrome (${JSON.stringify(gazetteState)})`
  );

  // Switch to bento -> 18px rounded floating cards with multi-layer shadow
  await page.locator('.clogem-theme-picker__trigger').click();
  await page.locator('.clogem-theme-picker__option[data-clogem-theme="bento"]').click();
  const bentoState = await page.evaluate(() => {
    const main = document.querySelector('main.clogem-main');
    const sb = document.querySelector('aside.clogem-sidebar');
    return {
      theme: document.documentElement.getAttribute('data-theme'),
      search: location.search,
      mainRadius: getComputedStyle(main).borderRadius,
      sbRadius: getComputedStyle(sb).borderRadius,
      mainShadow: getComputedStyle(main).boxShadow,
      htmlBg: getComputedStyle(document.documentElement).backgroundColor,
    };
  });
  t.check(
    bentoState.theme === 'bento' &&
      bentoState.search === '?theme=bento' &&
      bentoState.mainRadius === '18px' &&
      bentoState.sbRadius === '18px' &&
      bentoState.mainShadow !== 'none' &&
      bentoState.htmlBg === 'rgb(241, 245, 249)',
    `bento applies 18px rounded floating islands & slate canvas (${JSON.stringify(bentoState)})`
  );

  // Switch to custom nord-ink -> custom stylesheet tokens active & propagates across internal link click
  await page.locator('.clogem-theme-picker__trigger').click();
  await page.locator('.clogem-theme-picker__option[data-clogem-theme="nord-ink"]').click();
  const nordState = await page.evaluate(() => {
    const main = document.querySelector('main.clogem-main');
    return {
      theme: document.documentElement.getAttribute('data-theme'),
      search: location.search,
      currentText: document.querySelector('.clogem-theme-picker__current').textContent.trim(),
      accent: getComputedStyle(document.documentElement).getPropertyValue('--accent').trim(),
      htmlBg: getComputedStyle(document.documentElement).backgroundColor,
      mainRadius: getComputedStyle(main).borderRadius,
    };
  });
  t.check(
    nordState.theme === 'nord-ink' &&
      nordState.search === '?theme=nord-ink' &&
      nordState.currentText === 'Nord Ink' &&
      nordState.accent === '#23588e' &&
      nordState.htmlBg === 'rgb(238, 242, 246)' &&
      nordState.mainRadius === '10px',
    `custom nord-ink stylesheet & swatch label applied (${JSON.stringify(nordState)})`
  );

  // Click an internal sidebar article link (/pages/643259/) and verify ?theme=nord-ink propagates
  await Promise.all([
    page.waitForURL((u) => u.pathname.endsWith('/pages/643259/')),
    page.locator('aside.clogem-sidebar a[href*="/pages/643259/"]').first().click(),
  ]);
  await page.waitForTimeout(80);

  const afterNav = await page.evaluate(() => ({
    pathname: location.pathname,
    search: location.search,
    theme: document.documentElement.getAttribute('data-theme'),
    currentText: document.querySelector('.clogem-theme-picker__current').textContent.trim(),
    lsKeys: Object.keys(localStorage),
    ssKeys: Object.keys(sessionStorage),
    cookies: document.cookie,
  }));
  t.check(
    afterNav.pathname.endsWith('/pages/643259/') &&
      afterNav.search === '?theme=nord-ink' &&
      afterNav.theme === 'nord-ink' &&
      afterNav.currentText === 'Nord Ink',
    `internal link click propagated ?theme=nord-ink across navigation (${JSON.stringify(afterNav)})`
  );
  t.check(
    afterNav.lsKeys.length === 0 && afterNav.ssKeys.length === 0 && afterNav.cookies === '',
    `zero localStorage, sessionStorage, or cookie entries written (${JSON.stringify(afterNav)})`
  );

  // Switching back to default strips ?theme= from URL cleanly
  await page.locator('.clogem-theme-picker__trigger').click();
  await page.locator('.clogem-theme-picker__option[data-clogem-theme="default"]').click();
  const resetState = await page.evaluate(() => ({
    theme: document.documentElement.getAttribute('data-theme'),
    search: location.search,
    lsLen: localStorage.length,
    ssLen: sessionStorage.length,
  }));
  t.check(
    resetState.theme === 'default' && resetState.search === '' && resetState.lsLen === 0 && resetState.ssLen === 0,
    `selecting default preset restores clean URL with zero storage (${JSON.stringify(resetState)})`
  );

  await page.close();
});

test('2-column (1024x740) left-stacked sticky TOC across default, porcelain, washi, gazette, monograph, and nord-ink', async ({ t }) => {
  const { dist, res } = await buildThemesFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1024, height: 740 }, colorScheme: 'light', reducedMotion: 'reduce' });
  await mountDist(page, t, dist);

  for (const tid of ['default', 'porcelain', 'washi', 'gazette', 'monograph', 'nord-ink']) {
    const q = tid === 'default' ? '' : `?theme=${tid}`;
    await openFixture(page, t, `pages/c0nta1/${q}`);
    await scrollTop(page, 0);

    const readGeom = () =>
      page.evaluate(() => {
        const nav = document.querySelector('.clogem-navbar').getBoundingClientRect();
        const sb = document.querySelector('aside.clogem-sidebar').getBoundingClientRect();
        const main = document.querySelector('main.clogem-main').getBoundingClientRect();
        const tocEl = document.querySelector('.clogem-toc');
        const toc = tocEl.getBoundingClientRect();
        const railLangs = document.querySelector('.clogem-article-langs--rail');
        const inlineLangs = document.querySelector('.clogem-article-langs--inline');
        return {
          theme: document.documentElement.getAttribute('data-theme'),
          navBottom: nav.bottom,
          sbTop: sb.top,
          sbBottom: sb.bottom,
          sbLeft: sb.left,
          sbRight: sb.right,
          mainTop: main.top,
          mainLeft: main.left,
          tocTop: toc.top,
          tocBottom: toc.bottom,
          tocLeft: toc.left,
          tocRight: toc.right,
          tocShown: tocEl.checkVisibility(),
          railLangsHidden: !railLangs || getComputedStyle(railLangs).display === 'none',
          inlineLangsShown: !!inlineLangs && inlineLangs.checkVisibility(),
          overflow: document.documentElement.scrollWidth - innerWidth,
        };
      });

    const at0 = await readGeom();
    t.check(at0.theme === tid && at0.overflow <= 0, `1024x740 [${tid}] scrollY=0: theme=${at0.theme}, overflow=${at0.overflow}`);
    t.check(
      Math.abs(at0.sbTop - at0.mainTop) <= 1.5 && at0.sbRight <= at0.mainLeft,
      `1024x740 [${tid}] scrollY=0: sidebar (y=${at0.sbTop.toFixed(1)}, right=${at0.sbRight.toFixed(1)}) aligns with main (y=${at0.mainTop.toFixed(1)}, left=${at0.mainLeft.toFixed(1)})`
    );
    t.check(
      at0.tocShown &&
        at0.tocRight <= at0.mainLeft &&
        at0.tocTop >= at0.sbBottom + 15 &&
        at0.tocTop <= at0.sbBottom + 26,
      `1024x740 [${tid}] scrollY=0: TOC visible on left beneath sidebar (toc.top=${at0.tocTop.toFixed(1)}, sb.bottom=${at0.sbBottom.toFixed(1)}, gap=${(at0.tocTop - at0.sbBottom).toFixed(1)}px)`
    );
    t.check(
      at0.railLangsHidden && at0.inlineLangsShown,
      `1024x740 [${tid}] scrollY=0: inline article-lang switcher shown in <main>, rail switcher hidden`
    );

    // Intermediate scroll while sidebar is still on screen: TOC moves upward together with sidebar
    const midY = Math.min(120, Math.max(40, Math.floor((at0.tocTop - (at0.navBottom + 24)) / 2)));
    t.check((await scrollTop(page, midY)) === midY, `1024x740 [${tid}]: scrollY reached ${midY}`);
    const atMid = await readGeom();
    t.check(
      atMid.sbBottom > atMid.navBottom &&
        Math.abs((at0.tocTop - atMid.tocTop) - midY) <= 2 &&
        Math.abs((atMid.tocTop - atMid.sbBottom) - (at0.tocTop - at0.sbBottom)) <= 1.5,
      `1024x740 [${tid}] scrollY=${midY}: TOC scrolled upward together with visible sidebar (delta=${(at0.tocTop - atMid.tocTop).toFixed(1)}px vs ${midY}px)`
    );

    // Deep scroll past sidebar: sidebar exits above navbar, TOC sticks on the left ~16–22px below TitleBar
    t.check((await scrollTop(page, 700)) === 700, `1024x740 [${tid}]: scrollY reached 700`);
    const at700 = await readGeom();
    const titleBarGap = at700.tocTop - at700.navBottom;
    t.check(
      at700.sbBottom <= at700.navBottom + 2,
      `1024x740 [${tid}] scrollY=700: sidebar scrolled out above TitleBar (sb.bottom=${at700.sbBottom.toFixed(1)}, nav.bottom=${at700.navBottom.toFixed(1)})`
    );
    t.check(
      at700.tocShown && at700.tocRight <= at700.mainLeft && titleBarGap >= 16 && titleBarGap <= 22,
      `1024x740 [${tid}] scrollY=700: TOC sticks on left below TitleBar with comfortable gap (${titleBarGap.toFixed(1)}px, want 16..22px)`
    );
    console.log(
      `  1024x740 [${tid}]: y=0 tocTop=${at0.tocTop.toFixed(1)} (sbBottom=${at0.sbBottom.toFixed(1)}, gap=${(at0.tocTop - at0.sbBottom).toFixed(1)}px) | ` +
      `y=${midY} tocTop=${atMid.tocTop.toFixed(1)} | y=700 sbBottom=${at700.sbBottom.toFixed(1)} tocTop=${at700.tocTop.toFixed(1)} (navBottom=${at700.navBottom.toFixed(1)}, gap=${titleBarGap.toFixed(1)}px)`
    );
  }

  await page.close();
});

test('CJK Source Han Sans and Source Han Serif unification across sans, broadsheet gazette, atelier, and monograph themes', async ({ t }) => {
  const { dist, res } = await buildThemesFixture();
  if (res.missing || res.code !== 0) return;

  const page = await t.newPage({ viewport: { width: 1280, height: 800 }, colorScheme: 'light', reducedMotion: 'reduce' });
  await mountDist(page, t, dist);

  const hasSourceHanSansFirst = (ff) => {
    const s = ff.toLowerCase();
    const shIdx = Math.min(
      ...[s.indexOf('source han sans'), s.indexOf('noto sans sc'), s.indexOf('noto sans tc')].filter((i) => i >= 0)
    );
    const sysIdx = Math.min(
      ...[s.indexOf('pingfang'), s.indexOf('microsoft yahei'), s.indexOf('microsoft jhenghei')].filter((i) => i >= 0)
    );
    return Number.isFinite(shIdx) && Number.isFinite(sysIdx) && shIdx < sysIdx;
  };

  const isPureSourceHanSerif = (ff) => {
    const s = ff.toLowerCase();
    return (
      (s.includes('source han serif') || s.includes('noto serif sc') || s.includes('noto serif tc')) &&
      !s.includes('microsoft yahei') &&
      !s.includes('microsoft jhenghei') &&
      !s.includes('pingfang') &&
      !s.includes('simsun')
    );
  };

  // 1. Sans presets (default, porcelain, bento, washi): Source Han Sans before system default sans; code stays monospace
  for (const tid of ['default', 'porcelain', 'bento', 'washi']) {
    const q = tid === 'default' ? '' : `?theme=${tid}`;
    await openFixture(page, t, `zh-Hans/pages/c0nta1/${q}`);
    const f = await page.evaluate(() => {
      const h1 = document.querySelector('.clogem-article h1');
      const p = document.querySelector('.clogem-content p');
      const code = document.querySelector('.clogem-content code');
      return {
        h1: getComputedStyle(h1).fontFamily,
        p: getComputedStyle(p).fontFamily,
        code: code ? getComputedStyle(code).fontFamily : 'ui-monospace',
      };
    });
    t.check(hasSourceHanSansFirst(f.h1) && hasSourceHanSansFirst(f.p), `[${tid}] zh-Hans h1/p prioritize Source Han Sans with system sans fallback: h1=${f.h1}`);
    t.check(f.code.toLowerCase().includes('monospace'), `[${tid}] zh-Hans code keeps monospace: ${f.code}`);
  }

  // 2. Broadsheet Gazette & Classic Monograph: headings, post card link <a lang="zh-Hans">, and full prose unified on Source Han Serif, upright CJK h2/blockquote
  for (const tid of ['gazette', 'monograph']) {
    await openFixture(page, t, `?theme=${tid}`);
    const homeCardFont = await page.evaluate(() => {
      const a = document.querySelector('.clogem-post-card__title a[lang="zh-Hans"]') || document.querySelector('.clogem-post-card__title a');
      return a ? getComputedStyle(a).fontFamily : '';
    });
    t.check(isPureSourceHanSerif(homeCardFont), `[${tid}] home .clogem-post-card__title a[lang="zh-Hans"] uses Source Han Serif: ${homeCardFont}`);

    await openFixture(page, t, `zh-Hans/pages/c0nta1/?theme=${tid}`);
    const zh = await page.evaluate(() => {
      const h1 = document.querySelector('.clogem-article h1');
      const h2 = document.querySelector('.clogem-content h2');
      const p = document.querySelector('.clogem-content p');
      return {
        h1Font: getComputedStyle(h1).fontFamily,
        h1Weight: getComputedStyle(h1).fontWeight,
        h2Font: getComputedStyle(h2).fontFamily,
        h2Style: getComputedStyle(h2).fontStyle,
        pFont: getComputedStyle(p).fontFamily,
      };
    });
    t.check(
      isPureSourceHanSerif(zh.h1Font) && isPureSourceHanSerif(zh.h2Font) && isPureSourceHanSerif(zh.pFont),
      `[${tid}] zh-Hans h1, h2, and body p all use Source Han Serif: h1=${zh.h1Font} p=${zh.pFont}`
    );
    t.check(zh.h2Style === 'normal', `[${tid}] zh-Hans h2 suppresses faux-oblique CJK Songti (fontStyle=${zh.h2Style})`);
    if (tid === 'gazette') {
      t.check(Number(zh.h1Weight) >= 700, `[gazette] display h1 uses bold editorial Songti weight (${zh.h1Weight})`);
    }
  }

  // English gazette h2 still keeps true Latin serif italic
  await openFixture(page, t, 'pages/c0nta1/?theme=gazette');
  const enH2Style = await page.evaluate(() => getComputedStyle(document.querySelector('.clogem-content h2')).fontStyle);
  t.check(enH2Style === 'italic', `[gazette] English h2 retains literary serif italic (${enH2Style})`);

  // 3. Scholarly Atelier: display headings (including child <a lang="zh-Hans">) use Source Han Serif; body prose uses Source Han Sans
  await openFixture(page, t, '?theme=atelier');
  const atelierCardA = await page.evaluate(() => {
    const a = document.querySelector('.clogem-post-card__title a[lang="zh-Hans"]') || document.querySelector('.clogem-post-card__title a');
    return a ? getComputedStyle(a).fontFamily : '';
  });
  t.check(isPureSourceHanSerif(atelierCardA), `[atelier] .clogem-post-card__title a[lang="zh-Hans"] inherits Source Han Serif: ${atelierCardA}`);

  await openFixture(page, t, 'zh-Hans/pages/c0nta1/?theme=atelier');
  const atelier = await page.evaluate(() => ({
    h1: getComputedStyle(document.querySelector('.clogem-article h1')).fontFamily,
    h2: getComputedStyle(document.querySelector('.clogem-content h2')).fontFamily,
    p: getComputedStyle(document.querySelector('.clogem-content p')).fontFamily,
  }));
  t.check(
    isPureSourceHanSerif(atelier.h1) && isPureSourceHanSerif(atelier.h2) && hasSourceHanSansFirst(atelier.p),
    `[atelier] zh-Hans headings use Source Han Serif while prose uses Source Han Sans: h1=${atelier.h1} p=${atelier.p}`
  );

  // 4. Traditional Chinese (zh-Hant) home under gazette uses Source Han Serif TC/SC
  await openFixture(page, t, 'zh-Hant/?theme=gazette');
  const hantFont = await page.evaluate(() => {
    const el = document.querySelector('.clogem-post-card__title a') || document.body;
    return getComputedStyle(el).fontFamily;
  });
  t.check(isPureSourceHanSerif(hantFont), `[gazette] zh-Hant uses Source Han Serif: ${hantFont}`);

  await page.close();
});

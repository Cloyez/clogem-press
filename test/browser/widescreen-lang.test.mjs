// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Widescreen viewport centering (1440, 1536, 1600, 1920) & decoupled Site UI
// Language vs. Article Content Language E2E verification:
//
//   1. At 1920×1080 (and 1600×900, 1536×864, 1440×900):
//      - Article WITH TOC (`pages/c0nta1/`, `pages/643259/`): `<main>` center
//        equals `innerWidth / 2` within <= 2px, `<main>` width >= 840 at 1536px
//        and >= 1140 at 1920px.
//      - Article WITHOUT TOC (`pages/cjk001/`, `pages/284c67/`): `<main>` center
//        ALSO equals `innerWidth / 2` within <= 2px (no +160px right shift).
//      - Home WITH right sidebar (`zh-Hans/`): widened (`main.width >= 1000` at
//        1536px and `>= 1250` at 1920px) and visually balanced around screen center.
//      - Pure single-column pages (`''`, `categories/guide/`, `pages/559f0f/`):
//        centered within <= 1px and widened (`>= 1280px` at 1536px, `>= 1550px` at 1920px).
//      - `.clogem-page-button` at 1344, 1408, 1440, 1536, 1600, 1920 never overlaps
//        `.clogem-sidebar`, `.clogem-main`, `.clogem-rail`, or `.clogem-toc`.
//   2. Decoupled Article Language Switcher (`.clogem-article-langs`):
//      - Outside `<article>` and outside `.clogem-breadcrumbs`: in `.clogem-rail`
//        on desktop and `.clogem-article-langs--inline` at 360px/320px with zero
//        horizontal overflow.
//      - Clicking `English` / `繁體中文` on `/zh-Hans/pages/643259/` with
//        `localStorage['clogem-lang'] === 'zh-Hans'` switches `<article>` H1,
//        prose, TOC (with working scroll-spy), and edit link `href` while keeping
//        Site UI Chrome in Simplified Chinese and `localStorage['clogem-lang']`
//        unchanged at `'zh-Hans'`.
//      - Visiting an untranslated article (`pages/3ce486/`, `pages/cjk001/`)
//        while `localStorage['clogem-lang'] === 'ms'` preserves the primary
//        article content while syncing Site UI Chrome to Malay (`Laman utama`,
//        `Bahasa`, `Cari`).

import { test } from './harness.mjs';

function url(t, rel) {
  const p = rel.split('/').map(encodeURIComponent).join('/');
  return new URL(p, t.baseURL).href;
}

async function open(page, t, rel) {
  await page.goto(url(t, rel), { waitUntil: 'load' });
  await page.waitForSelector('button.pf-trigger-btn', { state: 'attached', timeout: 5000 }).catch(() => {});
  await page.evaluate(() => Promise.race([document.fonts.ready, new Promise((r) => setTimeout(r, 1000))]));
  await page.waitForTimeout(120);
}

async function checkWidescreenGeometry(t) {
  for (const [width, height] of [[1440, 900], [1536, 864], [1600, 900], [1920, 1080]]) {
    const page = await t.newPage({ viewport: { width, height }, reducedMotion: 'reduce' });
    const half = width / 2;

    // Articles WITH TOC and WITHOUT TOC must all center <main> at innerWidth / 2
    for (const rel of ['pages/c0nta1/', 'pages/643259/', 'pages/cjk001/', 'pages/284c67/']) {
      await open(page, t, rel);
      const g = await page.evaluate(() => {
        const m = document.querySelector('main.clogem-main').getBoundingClientRect();
        const a = document.querySelector('article.clogem-article').getBoundingClientRect();
        return {
          left: m.left, right: m.right, width: m.width,
          center: (m.left + m.right) / 2,
          artWidth: a.width,
          overflow: document.documentElement.scrollWidth - innerWidth
        };
      });
      t.check(Math.abs(g.center - half) <= 2,
              `${width}×${height} /${rel}: <main> center is ${g.center.toFixed(1)} px, want ${half} ± 2`);
      t.check(g.overflow <= 0, `${width}×${height} /${rel}: overflow ${g.overflow}`);
      if (width === 1536) {
        t.check(g.width >= 840, `1536×864 /${rel}: <main> width is ${g.width.toFixed(1)} px, want >= 840`);
      }
      if (width === 1920) {
        t.check(g.width >= 1140, `1920×1080 /${rel}: <main> width is ${g.width.toFixed(1)} px, want >= 1140`);
      }
    }

    // Collapsed sidebar at 1920×1080 keeps <main> centered
    if (width === 1920) {
      await open(page, t, 'pages/c0nta1/');
      await page.locator('.clogem-sidebar-toggle').click();
      const collapsedCenter = await page.evaluate(() => {
        const m = document.querySelector('main.clogem-main').getBoundingClientRect();
        return (m.left + m.right) / 2;
      });
      t.check(Math.abs(collapsedCenter - 960) <= 2,
              `1920×1080 collapsed /pages/c0nta1/: <main> center is ${collapsedCenter.toFixed(1)} px, want 960 ± 2`);
    }

    // Home WITH right sidebar (zh-Hans/)
    await open(page, t, 'zh-Hans/');
    const homeRight = await page.evaluate(() => {
      const sh = document.querySelector('.clogem-shell--home').getBoundingClientRect();
      const m = document.querySelector('main.clogem-main').getBoundingClientRect();
      const r = document.querySelector('.clogem-home-right').getBoundingClientRect();
      return {
        shellW: sh.width, shellCenter: (sh.left + sh.right) / 2,
        mainLeft: m.left, mainRight: m.right, mainW: m.width,
        rightLeft: r.left, rightW: r.width
      };
    });
    t.check(Math.abs(homeRight.shellCenter - half) <= 1.5,
            `${width}×${height} /zh-Hans/: home shell center ${homeRight.shellCenter.toFixed(1)} vs ${half}`);
    t.check(homeRight.mainLeft < half && homeRight.mainRight > half,
            `${width}×${height} /zh-Hans/: <main> (${homeRight.mainLeft.toFixed(0)}–${homeRight.mainRight.toFixed(0)}) spans across viewport center ${half}`);
    if (width === 1536) {
      t.check(homeRight.mainW >= 1000,
              `1536×864 /zh-Hans/: home <main> width is ${homeRight.mainW.toFixed(1)} px, want >= 1000`);
    }
    if (width === 1920) {
      t.check(homeRight.mainW >= 1250,
              `1920×1080 /zh-Hans/: home <main> width is ${homeRight.mainW.toFixed(1)} px, want >= 1250`);
    }

    // Pure single-column pages ('', categories/guide/, pages/559f0f/)
    for (const rel of ['', 'categories/guide/', 'pages/559f0f/']) {
      await open(page, t, rel);
      const s = await page.evaluate(() => {
        const m = document.querySelector('main.clogem-main').getBoundingClientRect();
        return { width: m.width, center: (m.left + m.right) / 2 };
      });
      t.check(Math.abs(s.center - half) <= 1,
              `${width}×${height} /${rel}: single-col <main> center ${s.center.toFixed(1)} vs ${half}`);
      if (width === 1536) {
        t.check(s.width >= 1280,
                `1536×864 /${rel}: single-col <main> width is ${s.width.toFixed(1)} px, want >= 1280`);
      }
      if (width === 1920) {
        t.check(s.width >= 1550,
                `1920×1080 /${rel}: single-col <main> width is ${s.width.toFixed(1)} px, want >= 1550`);
      }
    }

    await page.close();
  }

  // Page button clearance across 1344, 1408, 1440, 1536, 1600, 1920
  const page = await t.newPage({ viewport: { width: 1920, height: 1080 }, reducedMotion: 'reduce' });
  for (const rel of ['pages/c0nta1/', 'pages/643259/']) {
    await open(page, t, rel);
    for (const width of [1344, 1408, 1440, 1536, 1600, 1920]) {
      await page.setViewportSize({ width, height: 900 });
      const overlaps = await page.evaluate(() => {
        const rect = (e) => e.getBoundingClientRect();
        const btns = [...document.querySelectorAll('a.clogem-page-button')].filter((b) => b.checkVisibility());
        const targets = ['.clogem-sidebar', '.clogem-main', '.clogem-rail', '.clogem-article-langs--rail', '.clogem-toc']
          .map((sel) => [sel, document.querySelector(sel)])
          .filter(([, el]) => el && el.checkVisibility());
        const hits = [];
        for (const b of btns) {
          const br = rect(b);
          for (const [sel, el] of targets) {
            const er = rect(el);
            if (br.left < er.right && er.left < br.right && br.top < er.bottom && er.top < br.bottom) {
              hits.push(`${b.className} (${br.left.toFixed(1)}–${br.right.toFixed(1)}) overlaps ${sel} (${er.left.toFixed(1)}–${er.right.toFixed(1)})`);
            }
          }
        }
        return { btnCount: btns.length, hits };
      });
      t.check(overlaps.btnCount >= 1 && overlaps.hits.length === 0,
              `${width}px /${rel}: page buttons (${overlaps.btnCount}) overlap nothing (${overlaps.hits.join('; ')})`);
    }
  }
  await page.close();
}

async function checkDecoupledArticleSwitcher(t) {
  // 1. Placement & responsive rail vs. inline bar + decoupled switching
  {
    const page = await t.newPage({ viewport: { width: 1920, height: 1080 }, reducedMotion: 'reduce' });
    await page.addInitScript(() => {
      try { localStorage.setItem('clogem-lang', 'zh-Hans'); } catch (e) {}
    });
    await open(page, t, 'zh-Hans/pages/643259/');

    const initial = await page.evaluate(() => {
      const rail = document.querySelector('.clogem-article-langs--rail');
      const inline = document.querySelector('.clogem-article-langs--inline');
      const art = document.querySelector('article.clogem-article');
      const crumbs = document.querySelector('.clogem-breadcrumbs');
      return {
        oldVariants: !!document.querySelector('.clogem-variants'),
        railVisible: !!rail && rail.checkVisibility(),
        inlineVisible: !!inline && inline.checkVisibility(),
        insideArticle: !!art.querySelector('.clogem-article-langs'),
        insideCrumbs: !!(crumbs && crumbs.querySelector('.clogem-article-langs')),
        hasClogemLangAttr: [...document.querySelectorAll('.clogem-article-langs a')].some((a) => a.hasAttribute('data-clogem-lang')),
        h1: art.querySelector('h1').textContent.trim(),
        navText: document.querySelector('.clogem-navbar__nav').textContent,
        currentSiteLang: document.querySelector('.clogem-langs .is-current')?.textContent.trim(),
        searchText: document.querySelector('.pf-trigger-text')?.textContent.trim() ||
                    document.querySelector('pagefind-modal-trigger')?.getAttribute('placeholder'),
        footerText: document.querySelector('footer.clogem-footer')?.textContent || '',
        initialHistHref: document.querySelector('.clogem-page-edit__history')?.getAttribute('href'),
        initialHistText: document.querySelector('.clogem-page-edit__history')?.textContent.trim(),
        storedPref: localStorage.getItem('clogem-lang')
      };
    });

    t.check(!initial.oldVariants, 'zh-Hans/pages/643259/: old .clogem-variants is gone');
    t.check(initial.railVisible && !initial.inlineVisible,
            `1920px: rail switcher visible (${initial.railVisible}), inline hidden (${initial.inlineVisible})`);
    t.check(!initial.insideArticle && !initial.insideCrumbs,
            'article switcher is strictly outside <article> and .clogem-breadcrumbs');
    t.check(!initial.hasClogemLangAttr, 'article switcher links carry no data-clogem-lang attribute');
    t.check(initial.h1.includes('约定') && initial.currentSiteLang === '简体中文' && initial.storedPref === 'zh-Hans',
            `initial state: h1="${initial.h1}", site="${initial.currentSiteLang}", pref="${initial.storedPref}"`);
    t.check(initial.initialHistHref?.endsWith('/commits/main/test/examples/demo-site/content/01.Guide/10.Basics/02.conventions.zh-Hans.md') &&
            initial.initialHistText === '修订历史',
            `initial history link targets zh-Hans source (${initial.initialHistHref}) with Chinese UI label ("${initial.initialHistText}")`);

    // Narrow viewport (360px & 320px): inline bar shows, rail hides, zero horizontal overflow
    for (const narrow of [360, 320]) {
      await page.setViewportSize({ width: narrow, height: 740 });
      const m = await page.evaluate(() => ({
        railVisible: document.querySelector('.clogem-article-langs--rail').checkVisibility(),
        inlineVisible: document.querySelector('.clogem-article-langs--inline').checkVisibility(),
        overflow: document.documentElement.scrollWidth - innerWidth
      }));
      t.check(!m.railVisible && m.inlineVisible && m.overflow <= 0,
              `${narrow}px: inline visible (${m.inlineVisible}), rail hidden (${m.railVisible}), overflow ${m.overflow}`);
    }

    await page.setViewportSize({ width: 1920, height: 1080 });

    // Click English in .clogem-article-langs--rail
    await page.locator('.clogem-article-langs--rail a[data-article-lang="en"]').click();
    await page.waitForFunction(() => document.body.getAttribute('data-article-active-lang') === 'en');

    const afterEn = await page.evaluate(() => {
      const art = document.querySelector('article.clogem-article');
      return {
        h1: art.querySelector('h1').textContent.trim(),
        artLang: art.getAttribute('lang'),
        prose: art.querySelector('.clogem-content').textContent,
        tocLinks: [...document.querySelectorAll('.clogem-toc a')].map((a) => a.getAttribute('href')),
        tocAria: document.querySelector('.clogem-toc nav')?.getAttribute('aria-label'),
        editHref: document.querySelector('.clogem-page-edit__link')?.getAttribute('href'),
        editText: document.querySelector('.clogem-page-edit__link')?.textContent.trim(),
        histHref: document.querySelector('.clogem-page-edit__history')?.getAttribute('href'),
        histText: document.querySelector('.clogem-page-edit__history')?.textContent.trim(),
        navText: document.querySelector('.clogem-navbar__nav').textContent,
        currentSiteLang: document.querySelector('.clogem-langs .is-current')?.textContent.trim(),
        searchText: document.querySelector('.pf-trigger-text')?.textContent.trim() ||
                    document.querySelector('pagefind-modal-trigger')?.getAttribute('placeholder'),
        crumbHome: document.querySelector('.clogem-breadcrumbs ol > li:first-child > a')?.textContent.trim(),
        footerText: document.querySelector('footer.clogem-footer')?.textContent || '',
        activeCodes: [...document.querySelectorAll('.clogem-article-langs a.is-active')].map((a) => a.getAttribute('data-article-lang')),
        searchParam: new URLSearchParams(location.search).get('variant'),
        pathname: location.pathname,
        initialHistHref: document.querySelector('.clogem-page-edit__history')?.getAttribute('href'),
        initialHistText: document.querySelector('.clogem-page-edit__history')?.textContent.trim(),
        storedPref: localStorage.getItem('clogem-lang')
      };
    });

    t.check(afterEn.h1.toLowerCase().includes('conventions') && afterEn.artLang === 'en' && afterEn.prose.includes('Three files share this number'),
            `switched to English content: h1="${afterEn.h1}", lang="${afterEn.artLang}"`);
    t.check(afterEn.tocLinks.includes('#numbered-directories') && afterEn.tocLinks.includes('#language-suffixes'),
            `TOC updated to English headings: ${afterEn.tocLinks.join(', ')}`);
    t.check(afterEn.editHref && afterEn.editHref.endsWith('/02.conventions.md') && afterEn.editText === '编辑此页',
            `edit link points to English source (${afterEn.editHref}) while keeping Chinese UI text ("${afterEn.editText}")`);
    t.check(afterEn.histHref && afterEn.histHref.endsWith('/commits/main/test/examples/demo-site/content/01.Guide/10.Basics/02.conventions.md') &&
            afterEn.histText === '修订历史',
            `history link points to English commit history (${afterEn.histHref}) while keeping Chinese UI text ("${afterEn.histText}")`);
    t.check(afterEn.currentSiteLang === '简体中文' &&
            afterEn.navText === initial.navText &&
            afterEn.searchText === '搜索' &&
            afterEn.crumbHome === '首页' &&
            afterEn.footerText.includes('驱动'),
            `Site UI Chrome stayed Simplified Chinese (current="${afterEn.currentSiteLang}", search="${afterEn.searchText}", home="${afterEn.crumbHome}")`);
    t.check(afterEn.storedPref === 'zh-Hans', `localStorage['clogem-lang'] stayed 'zh-Hans' (got '${afterEn.storedPref}')`);
    t.check(afterEn.pathname.endsWith('/zh-Hans/pages/643259/') && afterEn.searchParam === 'en',
            `URL updated in-place to ${afterEn.pathname}?variant=${afterEn.searchParam}`);
    t.check(afterEn.activeCodes.length === 2 && afterEn.activeCodes.every((c) => c === 'en'),
            `both rail and inline switchers mark 'en' active (${afterEn.activeCodes})`);

    // Verify TOC click & scroll-spy work on the dynamically swapped TOC
    await page.locator('.clogem-toc a[href="#language-suffixes"]').click();
    await page.waitForTimeout(150);
    const spyWorks = await page.evaluate(() =>
      document.querySelector('.clogem-toc a[href="#language-suffixes"]')?.parentElement.classList.contains('is-active'));
    t.check(spyWorks, 'TOC scroll-spy marks #language-suffixes active after dynamic swap');

    // Switch to Traditional Chinese (zh-Hant)
    await page.locator('.clogem-article-langs--rail a[data-article-lang="zh-Hant"]').click();
    await page.waitForFunction(() => document.body.getAttribute('data-article-active-lang') === 'zh-Hant');
    const afterHant = await page.evaluate(() => ({
      h1: document.querySelector('article.clogem-article h1').textContent.trim(),
      editHref: document.querySelector('.clogem-page-edit__link')?.getAttribute('href'),
      histHref: document.querySelector('.clogem-page-edit__history')?.getAttribute('href'),
      histText: document.querySelector('.clogem-page-edit__history')?.textContent.trim(),
      currentSiteLang: document.querySelector('.clogem-langs .is-current')?.textContent.trim(),
      storedPref: localStorage.getItem('clogem-lang')
    }));
    t.check(afterHant.h1.includes('慣例') && afterHant.editHref?.endsWith('/02.conventions.zh-Hant.md') &&
            afterHant.histHref?.endsWith('/commits/main/test/examples/demo-site/content/01.Guide/10.Basics/02.conventions.zh-Hant.md') &&
            afterHant.histText === '修订历史',
            `switched to zh-Hant content: h1="${afterHant.h1}", edit="${afterHant.editHref}", history="${afterHant.histHref}" ("${afterHant.histText}")`);
    t.check(afterHant.currentSiteLang === '简体中文' && afterHant.storedPref === 'zh-Hans',
            `Site UI Chrome and localStorage still zh-Hans (${afterHant.currentSiteLang}, ${afterHant.storedPref})`);

    // History back returns to English variant without changing Site UI Chrome
    await page.goBack();
    await page.waitForFunction(() => document.body.getAttribute('data-article-active-lang') === 'en');
    t.check((await page.locator('article.clogem-article h1').textContent()).toLowerCase().includes('conventions'),
            'history.back() restores English article variant via popstate');

    await page.close();
  }

  // 2. Visiting an untranslated article while localStorage['clogem-lang'] === 'ms' (Malay)
  {
    const page = await t.newPage({ viewport: { width: 1280, height: 800 }, reducedMotion: 'reduce' });
    await page.addInitScript(() => {
      try { localStorage.setItem('clogem-lang', 'ms'); } catch (e) {}
    });

    for (const [rel, expectedTitle] of [['pages/3ce486/', 'Getting started'], ['pages/cjk001/', '中文分类下的文章']]) {
      await open(page, t, rel);
      await page.waitForFunction(() => document.body.getAttribute('data-ui-lang') === 'ms', null, { timeout: 5000 });
      const state = await page.evaluate(() => ({
        h1: document.querySelector('article.clogem-article h1').textContent.trim(),
        navText: document.querySelector('.clogem-navbar__nav').textContent,
        langSummary: document.querySelector('.clogem-langs__toggle summary span')?.textContent.trim(),
        currentSiteLang: document.querySelector('.clogem-langs .is-current')?.textContent.trim(),
        searchText: document.querySelector('.pf-trigger-text')?.textContent.trim() ||
                    document.querySelector('pagefind-modal-trigger')?.getAttribute('placeholder'),
        footerText: document.querySelector('footer.clogem-footer')?.textContent || '',
        initialHistHref: document.querySelector('.clogem-page-edit__history')?.getAttribute('href'),
        initialHistText: document.querySelector('.clogem-page-edit__history')?.textContent.trim(),
        storedPref: localStorage.getItem('clogem-lang')
      }));
      t.check(state.h1.includes(expectedTitle),
              `/${rel} with pref='ms': primary article content preserved ("${state.h1}")`);
      t.check(state.navText.includes('Laman utama') &&
              state.langSummary === 'Bahasa' &&
              state.currentSiteLang === 'Bahasa Melayu' &&
              state.searchText === 'Cari' &&
              state.footerText.includes('Dikuasakan oleh') &&
              state.storedPref === 'ms',
              `/${rel} with pref='ms': Site UI Chrome synced to Malay (nav="${state.navText.trim()}", summary="${state.langSummary}", search="${state.searchText}", pref="${state.storedPref}")`);
    }
    await page.close();
  }

  // 3. Clicking an untranslated language in top-right .clogem-langs while reading an article
  {
    const page = await t.newPage({ viewport: { width: 1280, height: 800 }, reducedMotion: 'reduce' });
    await open(page, t, 'zh-Hans/pages/643259/');
    await page.locator('.clogem-langs__toggle > summary').click();
    await page.locator('.clogem-langs a.is-untranslated[data-clogem-lang="ms"]').click();
    await page.waitForFunction(() => location.pathname.endsWith('/pages/643259/') && document.body.getAttribute('data-ui-lang') === 'ms',
                               null, { timeout: 5000 });
    const s = await page.evaluate(() => ({
      pathname: location.pathname,
      h1: document.querySelector('article.clogem-article h1').textContent.trim(),
      navText: document.querySelector('.clogem-navbar__nav').textContent,
      langSummary: document.querySelector('.clogem-langs__toggle summary span')?.textContent.trim(),
      storedPref: localStorage.getItem('clogem-lang')
    }));
    t.check(s.pathname.endsWith('/pages/643259/') && s.h1.toLowerCase().includes('conventions'),
            `clicking untranslated Malay stayed on primary article ${s.pathname} ("${s.h1}") instead of /ms/ Home`);
    t.check(s.navText.includes('Laman utama') && s.langSummary === 'Bahasa' && s.storedPref === 'ms',
            `Site UI Chrome updated to Malay and stored pref='ms' (${JSON.stringify(s)})`);
    await page.close();
  }
}

test('widescreen geometry and page button clearance', async ({ t }) => {
  await checkWidescreenGeometry(t);
});

test('decoupled article language switcher and UI language sync', async ({ t }) => {
  await checkDecoupledArticleSwitcher(t);
});

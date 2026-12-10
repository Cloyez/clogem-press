// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Shared `@playwright/test` fixture (`t`) for clogem-press browser tests.
//
// Preserves 100% of the original `run.mjs` harness semantics per test case:
//   - `t.browser`: Playwright Browser instance
//   - `t.baseURL`: served site root URL (`http://127.0.0.1:8000/` by default)
//   - `t.dist`:    built directory path (`examples/demo-site/dist` by default)
//   - `t.pages`:   sorted list of relative `.html` paths under `t.dist`
//   - `t.url(rel)`: reader-facing URL for `rel` (percent-encoded per segment)
//   - `t.newPage(opts)`: creates an isolated BrowserContext whose route guard
//     aborts all third-party requests outside `baseURL.origin`, tracked for
//     automatic teardown after the test completes
//   - `t.check(ok, message)`: records non-fatal check assertions and fails the
//     test at teardown with a summary of any failures

import { test as base, expect } from '@playwright/test';
import { readdir, stat } from 'node:fs/promises';
import net from 'node:net';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const baseURL = new URL(process.env.CLOGEM_BROWSER_BASE_URL || 'http://127.0.0.1:8000/');
const dist = path.resolve(
  process.env.CLOGEM_BROWSER_DIST || path.join(here, '..', '..', 'examples', 'demo-site', 'dist')
);

async function htmlFiles(dir, rel = '') {
  const out = [];
  const entries = (await readdir(dir, { withFileTypes: true })).sort((a, b) =>
    a.name < b.name ? -1 : 1
  );
  for (const e of entries) {
    const r = rel ? `${rel}/${e.name}` : e.name;
    if (e.isDirectory()) out.push(...(await htmlFiles(path.join(dir, e.name), r)));
    else if (e.isFile() && e.name.endsWith('.html')) out.push(r);
  }
  return out;
}

// `zh-Hans/pages/x/index.html` → the URL a reader visits, each segment
// percent-encoded (the CJK and Tamil index slugs are kept verbatim on disk)
export function pageURL(rel) {
  const p = rel.replace(/(^|\/)index\.html$/, '$1');
  return new URL(p.split('/').map(encodeURIComponent).join('/'), baseURL).href;
}

let cachedPagesPromise = null;
function loadPages() {
  if (!cachedPagesPromise) {
    cachedPagesPromise = (async () => {
      if (!(await stat(dist).catch(() => null))?.isDirectory()) {
        throw new Error(`browser tests: ${dist} does not exist; build the site first`);
      }
      return htmlFiles(dist);
    })();
  }
  return cachedPagesPromise;
}

// Ephemeral localhost port helper so parallel `bb dev` / `bb serve` tests
// never collide on a shared random port range.
export function freePort() {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.unref();
    srv.on('error', reject);
    srv.listen(0, '127.0.0.1', () => {
      const addr = srv.address();
      const port = typeof addr === 'object' && addr ? addr.port : 0;
      srv.close(() => resolve(port));
    });
  });
}

export const test = base.extend({
  t: async ({ browser }, use, testInfo) => {
    const pages = await loadPages();
    const failures = [];
    let checks = 0;
    const contexts = [];

    const t = {
      browser,
      baseURL: baseURL.href,
      dist,
      pages,
      url: pageURL,
      check(ok, message) {
        checks++;
        if (!ok) failures.push(message);
      },
      async newPage(opts = {}) {
        const ctx = await browser.newContext(opts);
        contexts.push(ctx);
        await ctx.route('**/*', (route) =>
          new URL(route.request().url()).origin === baseURL.origin
            ? route.continue()
            : route.abort()
        );
        return ctx.newPage();
      },
    };

    await use(t);

    testInfo.annotations.push({ type: 'checks', description: String(checks) });

    for (const c of contexts) {
      await c.close().catch(() => {});
    }

    if (failures.length > 0) {
      const shown = failures.slice(0, 50).map((m) => `  - ${m}`).join('\n');
      const more = failures.length > 50 ? `\n  … and ${failures.length - 50} more` : '';
      throw new Error(`${failures.length} of ${checks} check(s) failed:\n${shown}${more}`);
    }
  },
});

export { expect };

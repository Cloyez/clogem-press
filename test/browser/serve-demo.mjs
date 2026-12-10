// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Auto-start helper for `@playwright/test`'s `webServer`:
//   1. Ensures `test/examples/demo-site/dist/index.html` exists (building the demo
//      site with `--no-write` if missing, so a fresh checkout works out of the
//      box without dirtying tracked source files).
//   2. Execs/spawns `bb serve` on `http://127.0.0.1:8000/`.
//
// When a server is already listening on 127.0.0.1:8000 (as in CI or manual
// local runs), Playwright's `reuseExistingServer: true` attaches immediately
// without invoking this script.

import { spawn } from 'node:child_process';
import { stat } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..', '..');
const bbConfig = path.join(repo, 'bb.edn');
const demoSite = path.join(repo, 'test', 'examples', 'demo-site');
const defaultDist = path.join(demoSite, 'dist');
const customDist = process.env.CLOGEM_BROWSER_DIST
  ? path.resolve(process.env.CLOGEM_BROWSER_DIST)
  : null;
const dist = customDist || defaultDist;

function runBuild() {
  return new Promise((resolve, reject) => {
    const child = spawn(
      'bb',
      ['--config', bbConfig, 'build', '--site-dir', demoSite, '--no-write'],
      { cwd: repo, stdio: 'inherit', env: process.env }
    );
    child.on('error', reject);
    child.on('close', (code) => resolve(code ?? 1));
  });
}

async function main() {
  const indexHtml = path.join(dist, 'index.html');
  const hasIndex = (await stat(indexHtml).catch(() => null))?.isFile();

  if (!hasIndex) {
    if (customDist && customDist !== defaultDist) {
      console.error(`browser tests: ${indexHtml} does not exist; build the site first`);
      process.exit(1);
    }
    const code = await runBuild();
    if (code !== 0) {
      process.exit(code);
    }
  }

  const serveArgs = customDist && customDist !== defaultDist
    ? ['--config', bbConfig, 'serve', '--dir', dist, '--host', '127.0.0.1', '--port', '8000']
    : ['--config', bbConfig, 'serve', '--site-dir', demoSite, '--host', '127.0.0.1', '--port', '8000'];

  const child = spawn('bb', serveArgs, {
    cwd: repo,
    stdio: 'inherit',
    env: process.env,
  });

  for (const sig of ['SIGINT', 'SIGTERM']) {
    process.on(sig, () => {
      if (child.exitCode === null && child.signalCode === null) {
        child.kill(sig);
      }
    });
  }

  child.on('error', (err) => {
    console.error(`browser tests: failed to start bb serve: ${err.message}`);
    process.exit(1);
  });
  child.on('exit', (code, sig) => {
    process.exit(code ?? (sig ? 1 : 0));
  });
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});

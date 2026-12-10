// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// Backward-compatible CLI entry point around `@playwright/test` (`playwright.config.mjs`).
// Nothing here ships, and `bb test` never loads it.
//
//   node test/browser/run.mjs                  all 13 parallel browser test suites
//   node test/browser/run.mjs layout           only matching spec file(s)
//   node test/browser/run.mjs layout -g item11 filter by test title pattern
//
// Environment:
//   CLOGEM_BROWSER_BASE_URL  where the site is served   (http://127.0.0.1:8000/)
//   CLOGEM_BROWSER_DIST      the directory being served (../../examples/demo-site/dist)
//   CLOGEM_CHROMIUM          optional preinstalled Chromium executable path

import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const cli = path.join(here, 'node_modules', '@playwright', 'test', 'cli.js');

if (!existsSync(cli)) {
  console.error('browser tests: @playwright/test is not installed; run `npm ci` in test/browser first');
  process.exit(1);
}

// Normalize `test/browser/foo.test.mjs` -> `foo.test.mjs` when invoked from repo root.
const forwarded = process.argv.slice(2).map((arg) =>
  arg.startsWith('-') ? arg : arg.replace(/^(\.[\\/])?test[\\/]browser[\\/]/, '')
);

const child = spawn(process.execPath, [cli, 'test', ...forwarded], {
  cwd: here,
  stdio: 'inherit',
  env: process.env,
});

child.on('error', (err) => {
  console.error(err);
  process.exit(1);
});

child.on('exit', (code, sig) => {
  process.exit(code ?? (sig ? 1 : 0));
});

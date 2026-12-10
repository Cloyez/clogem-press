// Copyright (c) 2026 clogem-press contributors. EPL-2.0 (see LICENSE).
//
// `@playwright/test` configuration for clogem-press browser tests (Phase 4,
// D-P4-18). Runs all 13 `*.test.mjs` suites across parallel Chromium workers.
//
// Environment:
//   CLOGEM_BROWSER_BASE_URL  where the site is served   (http://127.0.0.1:8000/)
//   CLOGEM_BROWSER_DIST      the directory being served (../../examples/demo-site/dist)
//   CLOGEM_CHROMIUM          optional preinstalled Chromium executable path

import { defineConfig } from '@playwright/test';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const explicitBaseURL = process.env.CLOGEM_BROWSER_BASE_URL;
const baseURL = explicitBaseURL || 'http://127.0.0.1:8000/';

export default defineConfig({
  testDir: '.',
  testMatch: '**/*.test.mjs',
  fullyParallel: true,
  workers: process.env.CI ? 4 : undefined,
  timeout: 120_000,
  retries: 0,
  reporter: process.env.CI ? [['line'], ['github']] : [['list']],
  use: {
    browserName: 'chromium',
    baseURL,
    launchOptions: process.env.CLOGEM_CHROMIUM
      ? { executablePath: process.env.CLOGEM_CHROMIUM }
      : {},
  },
  webServer: explicitBaseURL
    ? undefined
    : {
        command: 'node serve-demo.mjs',
        cwd: here,
        url: 'http://127.0.0.1:8000/',
        reuseExistingServer: true,
        timeout: 120_000,
      },
});

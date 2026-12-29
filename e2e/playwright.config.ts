import { defineConfig, devices } from '@playwright/test';

/**
 * FinVault End-to-End Playwright Test Suite
 * Runs cleanly against the live local stack (http://127.0.0.1:5173 -> proxy /api -> 127.0.0.1:8085).
 *
 * Uses installed Google Chrome (`channel: 'chrome'`) by default so no extra Chromium download is required.
 * Set PLAYWRIGHT_CHANNEL="" to use Playwright's bundled Chromium (e.g. in CI after `npx playwright install`).
 *
 * Optional live-auth env vars (NEVER commit credentials):
 *   FINVAULT_TEST_EMAIL      — account email/username
 *   FINVAULT_TEST_PASSWORD   — account password (or FINVAULT_TEST_PIN)
 *   FINVAULT_TEST_PIN        — quick unlock PIN
 *   FINVAULT_VAULT_PASSPHRASE — optional, enables unlocked Vault Card Wallet checks
 */
const baseURL = process.env.FINVAULT_BASE_URL || 'http://127.0.0.1:5173';
const channel = process.env.PLAYWRIGHT_CHANNEL !== undefined ? process.env.PLAYWRIGHT_CHANNEL : 'chrome';

export default defineConfig({
  testDir: './tests',
  fullyParallel: false,
  workers: 1,
  retries: process.env.CI ? 1 : 0,
  timeout: 45_000,
  expect: {
    timeout: 10_000,
  },
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }],
  ],
  use: {
    baseURL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    ...(channel ? { channel } : {}),
  },
  projects: [
    {
      name: 'desktop-chrome',
      use: {
        ...devices['Desktop Chrome'],
        viewport: { width: 1440, height: 900 },
        ...(channel ? { channel } : {}),
      },
    },
  ],
});

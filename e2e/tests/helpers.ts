import { expect, Page } from '@playwright/test';

export interface ErrorMonitor {
  consoleErrors: string[];
  pageErrors: string[];
  httpFailures: string[];
  assertClean: (opts?: { allowStatuses?: number[]; allowPaths?: RegExp[] }) => void;
}

export function attachErrorMonitor(page: Page): ErrorMonitor {
  const consoleErrors: string[] = [];
  const pageErrors: string[] = [];
  const httpFailures: string[] = [];

  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      const txt = msg.text();
      // Ignore expected browser resource log lines for intentionally negative auth checks
      if (!txt.includes('Failed to load resource: the server responded with a status of 401')) {
        consoleErrors.push(txt);
      }
    }
  });
  page.on('pageerror', (err) => {
    pageErrors.push(err.message);
  });
  page.on('response', (resp) => {
    const status = resp.status();
    if (status >= 400 && resp.url().includes('127.0.0.1')) {
      httpFailures.push(`${status} ${resp.request().method()} ${new URL(resp.url()).pathname}`);
    }
  });

  return {
    consoleErrors,
    pageErrors,
    httpFailures,
    assertClean(opts) {
      const allowStatuses = opts?.allowStatuses ?? [];
      const allowPaths = opts?.allowPaths ?? [];
      const unexpectedHttp = httpFailures.filter((entry) => {
        const [statusStr, , path] = entry.split(' ');
        const status = Number(statusStr);
        if (allowStatuses.includes(status)) return false;
        if (allowPaths.some((re) => re.test(path))) return false;
        return true;
      });
      expect(pageErrors, `Uncaught page errors: ${pageErrors.join('; ')}`).toEqual([]);
      expect(consoleErrors, `Console errors: ${consoleErrors.join('; ')}`).toEqual([]);
      expect(unexpectedHttp, `Unexpected HTTP failures: ${unexpectedHttp.join('; ')}`).toEqual([]);
    },
  };
}

export async function isSignedIn(page: Page): Promise<boolean> {
  const resp = await page.request.get('/api/auth/status');
  if (!resp.ok()) return false;
  const data = (await resp.json()) as { authenticated?: boolean };
  return Boolean(data.authenticated);
}

export async function ensureSignedIn(page: Page): Promise<boolean> {
  await page.goto('/');
  await page.waitForLoadState('networkidle');
  if (await isSignedIn(page)) {
    return true;
  }

  const email = process.env.FINVAULT_TEST_EMAIL || '';
  const pin = process.env.FINVAULT_TEST_PIN || '';
  const password = process.env.FINVAULT_TEST_PASSWORD || '';

  if (!pin && !password) {
    return false;
  }

  if (pin) {
    const pinTab = page.getByRole('button', { name: 'Quick PIN', exact: true });
    if (await pinTab.isVisible() && await pinTab.isEnabled()) {
      await pinTab.click();
      if (email) {
        await page.locator('input[autocomplete="username"]').fill(email);
      }
      await page.locator('input[inputmode="numeric"]').fill(pin);
      await page.getByRole('button', { name: /Unlock with PIN/i }).click();
      await page.waitForSelector('aside nav', { timeout: 10_000 });
      return true;
    }
  }

  if (email && password) {
    await page.getByRole('button', { name: 'Password', exact: true }).click();
    await page.locator('input[autocomplete="username"]').fill(email);
    await page.locator('input[autocomplete="current-password"]').fill(password);
    await page.getByRole('button', { name: /^Sign In$/i }).click();
    await page.waitForSelector('aside nav', { timeout: 10_000 });
    return true;
  }

  return false;
}

export async function navigateSidebar(page: Page, label: string) {
  const sidebar = page.locator('aside');
  await sidebar.hover();
  await sidebar.getByRole('button', { name: label, exact: true }).click();
  await page.waitForTimeout(250);
}

export async function openAccountMenuSection(page: Page, label: 'Reports & Excel' | 'Settings') {
  const sidebar = page.locator('aside');
  await sidebar.hover();
  await sidebar.locator('button[title*="Reports & Settings"]').click();
  await sidebar.getByRole('button', { name: label }).click();
  await page.waitForTimeout(250);
}

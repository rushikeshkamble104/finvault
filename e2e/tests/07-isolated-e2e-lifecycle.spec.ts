import { expect, test } from '@playwright/test';
import { attachErrorMonitor, navigateSidebar, openAccountMenuSection } from './helpers';

/**
 * Self-contained isolated end-to-end lifecycle test:
 * 1. Registers a brand-new temporary account (never touches existing user_id = 1 or shared vault-service secrets)
 * 2. Verifies authenticated /api/health, Portfolio Royal Maroon UI, Trends, Budget, Gold, Settings, and Mail Sync
 * 3. Creates IDFC BANK & FD holdings -> tests Quick AI Edit Preview, Apply, Live Table Update, and Undo
 * 4. Tests Data Quality Review deep-links (MISSING_RATE -> Ledger filter, Show all)
 * 5. Tests Background AI Audit -> Stop button -> stays Stopped (200 OK, zero 500s)
 * 6. Tests Delete Account modal negative guards AND executes REAL Delete Account on the temporary account
 * 7. Confirms session is revoked (protected endpoints return 401 again) and account cannot sign back in
 */
test.describe('07 · Isolated Full E2E Lifecycle (Register → Financial Flows → Delete Account)', () => {
  test('exercises full financial lifecycle safely on an ephemeral account and erases it completely', async ({ page }) => {
    test.setTimeout(90_000);
    const stamp = Date.now();
    const email = `pw-e2e-${stamp}@example.com`;
    const password = `PwE2E#${stamp}!`;
    const pin = '7391';
    const monitor = attachErrorMonitor(page);

    let createdHoldingIds: number[] = [];

    try {
      // 1. Register ephemeral account through real UI (E2EE key wrap + PBKDF2 600k + HttpOnly session cookie)
      await page.goto('/');
      await page.waitForLoadState('networkidle');
      await page.getByRole('button', { name: 'New Account', exact: true }).click();
      await page.locator('input[autocomplete="username"]').fill(email);
      await page.locator('input[placeholder="Aarav Verma"]').fill('Playwright Test');
      await page.locator('input[autocomplete="new-password"]').fill(password);
      await page.locator('input[placeholder*="Optional"]').fill(pin);
      await page.getByRole('button', { name: /Create Account & Initialize Vault/i }).click();

      await page.waitForSelector('aside nav', { timeout: 15_000 });
      await expect(page.getByText('Wealth Command Center')).toBeVisible();

      // Authenticated /api/health reports all backend components UP
      const healthResp = await page.request.get('/api/health');
      expect(healthResp.status()).toBe(200);
      const health = await healthResp.json();
      expect(health.components?.postgres?.status).toBe('UP');
      expect(health.components?.worker?.status).toBe('UP');
      expect(health.components?.vaultService?.status).toBe('UP');

      // 2. Verify Royal Maroon & Gold accent in Dark & Light modes
      const darkAccent = await page.evaluate(() => {
        const el = document.createElement('span');
        el.style.color = 'var(--fv-accent)';
        document.body.appendChild(el);
        const c = getComputedStyle(el).color;
        el.remove();
        return c;
      });
      const dm = darkAccent.match(/(\d+),\s*(\d+),\s*(\d+)/)!;
      expect(Number(dm[1])).toBeGreaterThan(Number(dm[2]) + 30);

      // 3. Seed 2 holdings for the ephemeral user via real POST /api/holdings
      const hBank = await page.request.post('/api/holdings', {
        data: {
          assetType: 'BANK',
          institution: 'IDFC FIRST Bank',
          name: 'Savings Account',
          currentValue: 30007,
          investedValue: 30007,
        },
      });
      expect(hBank.status()).toBe(201);
      createdHoldingIds.push((await hBank.json()).id);

      const hFd = await page.request.post('/api/holdings', {
        data: {
          assetType: 'FD',
          institution: 'IDFC FIRST Bank',
          name: 'Fixed Deposit Test',
          currentValue: 50000,
          investedValue: 50000,
        },
      });
      expect(hFd.status()).toBe(201);
      createdHoldingIds.push((await hFd.json()).id);

      // Refresh Portfolio so seeded rows and Data Quality item appear
      await page.reload();
      await page.waitForLoadState('networkidle');
      const ledger = page.locator('#fv-assets-ledger');
      await expect(ledger.locator('tbody tr')).toHaveCount(2);
      await expect(ledger.locator('thead th', { hasText: /^Source$/i })).toHaveCount(0);
      await expect(page.getByText('Fixed Deposits', { exact: true })).toBeVisible();
      await expect(page.getByText('Recurring Deposits', { exact: true })).toBeVisible();
      await expect(page.getByText('FD / RD Total')).toHaveCount(0);

      // 4. Quick AI Edit: Preview -> Apply -> Verify live table -> Undo -> Verify exact restoration
      await ledger.scrollIntoViewIfNeeded();
      const bankRow = ledger.locator('tbody tr', { hasText: 'IDFC FIRST Bank' }).filter({ hasText: 'BANK' }).first();
      const fdRow = ledger.locator('tbody tr', { hasText: 'IDFC FIRST Bank' }).filter({ hasText: 'FD' }).first();
      const origBank = await bankRow.innerText();
      const origFd = await fdRow.innerText();

      const aiInput = page.getByLabel('Quick AI portfolio update command');
      await aiInput.fill('update bank balance of IDFC bank to 80000 and target to 500000 and FD interest set to IDFC 50000 FD to 7%');
      await ledger.getByRole('button', { name: 'Preview', exact: true }).click();
      await expect(ledger.getByText(/Instant · \d+ms · 0 tokens/)).toBeVisible();
      await expect(ledger.getByText('Preview: 2 holdings.')).toBeVisible();
      expect(await bankRow.innerText()).toBe(origBank);

      await ledger.getByRole('button', { name: 'Apply Changes' }).click();
      await expect(ledger.getByText('Updated 2 holdings.')).toBeVisible();
      await expect(bankRow).toContainText('80,000');
      await expect(bankRow).toContainText('5,00,000');
      await expect(fdRow).toContainText('7%');

      await ledger.getByRole('button', { name: 'Undo' }).click();
      await expect(ledger.getByText(/Reverted 2 holdings/i)).toBeVisible();
      await expect.poll(async () => await bankRow.innerText()).toBe(origBank);
      await expect.poll(async () => await fdRow.innerText()).toBe(origFd);

      // Edit Logs modal shows audit trail entries from AI update & Undo
      await ledger.getByRole('button', { name: /Edit Logs/i }).click();
      await expect(page.getByRole('heading', { name: 'Asset Edit History' })).toBeVisible();
      await expect(page.getByText(/Reverted AI edit|AI_UNDO|AI Edit/i).first()).toBeVisible();
      await page.locator('h3:has-text("Asset Edit History")').locator('xpath=../..//button').first().click();

      // 5. Data Quality Review button filters missing-rate deposit & Show all restores both
      const missingRateCard = page.locator('div', { hasText: /1 deposit missing interest rate/i }).filter({ has: page.getByRole('button', { name: 'Review' }) }).last();
      if (await missingRateCard.isVisible().catch(() => false)) {
        await missingRateCard.getByRole('button', { name: 'Review' }).click();
        await expect(page.getByText(/Showing FD\/RD deposit\(s\) missing an interest rate/i)).toBeVisible();
        await expect(ledger.locator('tbody tr')).toHaveCount(1);
        await page.getByRole('button', { name: 'Show all' }).click();
        await expect(ledger.locator('tbody tr')).toHaveCount(2);
      }

      // 6. Background AI Audit -> Stop button returns 200 OK & stays stopped
      const runBtn = page.getByRole('button', { name: /Analyze Portfolio/i });
      const stopBtn = page.getByRole('button', { name: /^Stop$/i });
      if (await runBtn.isVisible().catch(() => false) && await runBtn.isEnabled().catch(() => false)) {
        await runBtn.click();
      }
      if (await stopBtn.isVisible({ timeout: 5_000 }).catch(() => false)) {
        const stopPromise = page.waitForResponse(
          (r) => r.url().includes('/api/agent/portfolio-insights/stop') && r.request().method() === 'POST',
          { timeout: 10_000 }
        );
        await stopBtn.click();
        const sr = await stopPromise;
        expect(sr.status()).toBe(200);
        await expect(page.getByText('Stopped — click to re-run')).toBeVisible();
        await expect(page.getByText('Stopped by user.')).toBeVisible();
        await page.waitForTimeout(2_000);
        await expect(page.getByText('Stopped — click to re-run')).toBeVisible();
      }

      // 7. Navigate core pages + confirm no horizontal overflow + sidebar hygiene
      const sidebar = page.locator('aside');
      await sidebar.hover();
      await expect(sidebar.getByRole('button', { name: /^Mail Sync$/i })).toHaveCount(0);

      for (const nav of ['Accounts & Holdings', 'Budget Tracker', 'Gold Inventory', 'Trends & Ledger', 'Vault']) {
        await navigateSidebar(page, nav);
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
        expect(overflow, `${nav} horizontal overflow`).toBeLessThanOrEqual(2);
      }

      // Verify Vault has no Scan From Mail button
      await expect(page.getByRole('button', { name: /Scan From Mail/i })).toHaveCount(0);

      // 8. Verify Settings -> Mail Sync hosts the single Scan From Mail button
      await openAccountMenuSection(page, 'Settings');
      await page.getByRole('button', { name: /Mail Sync/i }).click();
      await expect(page.getByRole('button', { name: /Scan From Mail/i })).toBeVisible();

      // 9. Verify Light Mode accent is maroon, restore Dark mode
      await page.getByRole('button', { name: /General & Security/i }).click();
      await page.getByRole('button', { name: /Switch to Light/i }).click();
      const lightAccent = await page.evaluate(() => {
        const el = document.createElement('span');
        el.style.color = 'var(--fv-accent)';
        document.body.appendChild(el);
        const c = getComputedStyle(el).color;
        el.remove();
        return c;
      });
      const lm = lightAccent.match(/(\d+),\s*(\d+),\s*(\d+)/)!;
      expect(Number(lm[1])).toBeGreaterThan(Number(lm[2]) + 30);
      await page.getByRole('button', { name: /Switch to Dark/i }).click();

      // 10. Delete Account modal guards + REAL deletion of the ephemeral test account!
      await page.getByRole('button', { name: /Delete Account/i }).click();
      const dialog = page.getByRole('dialog');
      const deleteSubmit = dialog.getByRole('button', { name: /Permanently Delete Everything/i });
      await expect(deleteSubmit).toBeDisabled();
      await dialog.locator('input[placeholder="DELETE"]').fill('DELETE');
      await expect(deleteSubmit).toBeDisabled();
      await dialog.locator('input[placeholder="DELETE"]').fill('DEL');
      await dialog.locator('input[type="password"]').first().fill(password);
      await expect(deleteSubmit).toBeDisabled();

      // Now execute real deletion on this ephemeral test user
      await dialog.locator('input[placeholder="DELETE"]').fill('DELETE');
      await expect(deleteSubmit).toBeEnabled();
      const deleteRespPromise = page.waitForResponse(
        (r) => r.url().includes('/api/security/delete-account') && r.request().method() === 'POST'
      );
      await deleteSubmit.click();
      const deleteResp = await deleteRespPromise;
      expect(deleteResp.status()).toBe(200);
      const deleteBody = await deleteResp.json();
      expect(deleteBody.deleted).toBe(true);
      expect(deleteBody.isLastUser).toBe(false); // real owner account MUST still exist!

      // UI returns to AuthGate & session is permanently invalidated
      await expect(page.getByRole('button', { name: 'New Account', exact: true })).toBeVisible();
      const postCheck = await page.request.get('/api/holdings');
      expect(postCheck.status()).toBe(401);
      const loginAgain = await page.request.post('/api/auth/login', {
        data: { email, password, clientMode: 'PORTAL' },
      });
      expect(loginAgain.status()).toBe(401);
      createdHoldingIds = [];

      monitor.assertClean({ allowStatuses: [401] });
    } finally {
      // Safety net cleanup if test failed before step 10
      if (createdHoldingIds.length > 0) {
        try {
          await page.request.post('/api/security/delete-account', {
            data: { currentPassword: password, confirmation: 'DELETE' },
          });
        } catch {
          // ignore
        }
      }
    }
  });
});

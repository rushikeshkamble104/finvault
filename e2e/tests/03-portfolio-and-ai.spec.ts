import { expect, test } from '@playwright/test';
import { attachErrorMonitor, ensureSignedIn } from './helpers';

test.describe('03 · Portfolio, Quick AI Edit + Undo, Background Audit + Stop, Review Buttons', () => {
  test.beforeEach(async ({ page }) => {
    const signedIn = await ensureSignedIn(page);
    test.skip(!signedIn, 'Set FINVAULT_TEST_EMAIL + FINVAULT_TEST_PIN/PASSWORD to run authenticated Portfolio E2E tests.');
  });

  test('renders Wealth Command Center, separate FD/RD cards, Edit Logs, and no Source column', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await expect(page.getByText('Wealth Command Center')).toBeVisible();
    await expect(page.getByText('Total Net Worth')).toBeVisible();
    await expect(page.getByText('Total P&L')).toBeVisible();
    await expect(page.getByText('Fixed Deposits', { exact: true })).toBeVisible();
    await expect(page.getByText('Recurring Deposits', { exact: true })).toBeVisible();
    await expect(page.getByText('FD / RD Total')).toHaveCount(0);

    // Assets & Accounts Ledger must not contain the removed Source column
    const ledger = page.locator('#fv-assets-ledger');
    await expect(ledger).toBeVisible();
    await expect(ledger.locator('thead th', { hasText: /^Source$/i })).toHaveCount(0);

    // Edit Logs modal opens and closes cleanly
    await ledger.getByRole('button', { name: /Edit Logs/i }).click();
    await expect(page.getByRole('heading', { name: 'Asset Edit History' })).toBeVisible();
    await page.getByRole('button', { name: 'Close' }).first().click().catch(async () => {
      await page.keyboard.press('Escape');
      const xBtn = page.locator('h3:has-text("Asset Edit History")').locator('xpath=../..//button').first();
      if (await xBtn.isVisible()) await xBtn.click();
    });
    monitor.assertClean();
  });

  test('Quick AI Edit Preview -> Apply -> Live Table Update -> Undo restores exact values (0 tokens)', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    const ledger = page.locator('#fv-assets-ledger');
    await ledger.scrollIntoViewIfNeeded();

    const bankRow = ledger.locator('tbody tr', { hasText: 'IDFC FIRST Bank' }).filter({ hasText: 'BANK' }).first();
    const fdRow = ledger.locator('tbody tr', { hasText: 'IDFC FIRST Bank' }).filter({ hasText: 'FD' }).first();
    test.skip((await bankRow.count()) === 0 || (await fdRow.count()) === 0, 'IDFC BANK/FD sample rows not present.');

    const originalBankText = await bankRow.innerText();
    const originalFdText = await fdRow.innerText();

    const aiInput = page.getByLabel('Quick AI portfolio update command');
    await aiInput.fill('update bank balance of IDFC bank to 80000 and target to 500000 and FD interest set to IDFC 50000 FD to 7%');

    // Preview does NOT mutate table rows
    await ledger.getByRole('button', { name: 'Preview', exact: true }).click();
    await expect(ledger.getByText(/Instant · \d+ms · 0 tokens/)).toBeVisible();
    await expect(ledger.getByText('Preview: 2 holdings.')).toBeVisible();
    expect(await bankRow.innerText()).toBe(originalBankText);
    expect(await fdRow.innerText()).toBe(originalFdText);

    // Apply updates live immediately
    await ledger.getByRole('button', { name: 'Apply Changes' }).click();
    await expect(ledger.getByText('Updated 2 holdings.')).toBeVisible();
    await expect(bankRow).toContainText('80,000');
    await expect(bankRow).toContainText('5,00,000');
    await expect(fdRow).toContainText('7%');

    // Undo restores exact original rows
    await ledger.getByRole('button', { name: 'Undo' }).click();
    await expect(ledger.getByText(/Reverted 2 holdings/i)).toBeVisible();
    await expect.poll(async () => await bankRow.innerText()).toBe(originalBankText);
    await expect.poll(async () => await fdRow.innerText()).toBe(originalFdText);

    // Reordered natural phrasing preview check
    await aiInput.fill('7.25% rate on my 50k idfc fd');
    await ledger.getByRole('button', { name: 'Preview', exact: true }).click();
    await expect(ledger.getByText(/Preview: 1 holding\./)).toBeVisible();
    await expect(ledger.getByText(/7\.25%/)).toBeVisible();
    await ledger.getByRole('button', { name: 'Dismiss' }).click();

    monitor.assertClean();
  });

  test('Data Quality Review buttons scroll & filter correctly', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    const missingRateItem = page.locator('div', { hasText: /missing interest rate/i }).filter({ has: page.getByRole('button', { name: 'Review' }) }).last();
    if (await missingRateItem.isVisible().catch(() => false)) {
      await missingRateItem.getByRole('button', { name: 'Review' }).click();
      await expect(page.getByText(/Showing FD\/RD deposit\(s\) missing an interest rate/i)).toBeVisible();
      await page.getByRole('button', { name: 'Show all' }).click();
      await expect(page.getByText(/Showing FD\/RD deposit\(s\) missing an interest rate/i)).toHaveCount(0);
    }

    const uncatItem = page.locator('div', { hasText: /uncategorized transaction/i }).filter({ has: page.getByRole('button', { name: 'Review' }) }).last();
    if (await uncatItem.isVisible().catch(() => false)) {
      await uncatItem.getByRole('button', { name: 'Review' }).click();
      await expect(page.locator('#fv-trends-ledger')).toBeVisible();
      await expect(page.getByLabel('Ledger category filter')).toHaveValue('Uncategorized');
      await expect(page.getByLabel('Ledger year filter')).toHaveValue('');
      await expect(page.getByLabel('Ledger month filter')).toHaveValue('');
      await expect(page.getByRole('button', { name: /Auto-categorize in Budget/i })).toBeVisible();
    }
    monitor.assertClean();
  });

  test('Background AI Audit shows Stop button, cancels cleanly without 500s, and stays stopped', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    const runBtn = page.getByRole('button', { name: /Analyze Portfolio/i });
    const stopBtn = page.getByRole('button', { name: /^Stop$/i });
    if (await runBtn.isVisible().catch(() => false) && await runBtn.isEnabled().catch(() => false)) {
      await runBtn.click();
    }
    if (await stopBtn.isVisible({ timeout: 5_000 }).catch(() => false)) {
      const stopReqPromise = page.waitForResponse(
        (r) => r.url().includes('/api/agent/portfolio-insights/stop') && r.request().method() === 'POST',
        { timeout: 10_000 }
      );
      await stopBtn.click();
      const stopResp = await stopReqPromise;
      expect(stopResp.status()).toBe(200);
      await expect(page.getByText('Stopped — click to re-run')).toBeVisible();
      await expect(page.getByText('Stopped by user.')).toBeVisible();
      await page.waitForTimeout(2_500);
      await expect(page.getByText('Stopped — click to re-run')).toBeVisible();
    }
    monitor.assertClean();
  });
});

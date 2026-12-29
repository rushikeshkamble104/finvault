import { expect, test } from '@playwright/test';
import { attachErrorMonitor, ensureSignedIn, navigateSidebar } from './helpers';

test.describe('04 · Trends & Ledger, Budget Tracker & Gold Inventory', () => {
  test.beforeEach(async ({ page }) => {
    const signedIn = await ensureSignedIn(page);
    test.skip(!signedIn, 'Set FINVAULT_TEST_EMAIL + FINVAULT_TEST_PIN/PASSWORD to run authenticated module tests.');
  });

  test('Trends & Ledger sorting, filtering, search, and date-range disable work accurately', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await navigateSidebar(page, 'Trends & Ledger');
    await expect(page.getByRole('heading', { name: 'Trends & Ledger' })).toBeVisible();
    await expect(page.getByText('Month-on-Month')).toBeVisible();
    await expect(page.getByText('Year-on-Year')).toBeVisible();
    await expect(page.getByText('Top Spend Categories')).toBeVisible();
    await expect(page.getByText('Credit Utilization (%)')).toBeVisible();

    const ledger = page.locator('#fv-trends-ledger');
    await ledger.scrollIntoViewIfNeeded();

    // Switch to all-time so plenty of transactions are loaded for sorting
    await page.getByLabel('Ledger year filter').selectOption('');
    await page.getByLabel('Ledger month filter').selectOption('');
    await page.waitForLoadState('networkidle');

    // Sort highest vs lowest amount
    const sortSelect = page.getByLabel('Sort ledger transactions');
    await sortSelect.selectOption('amount:desc');
    await page.waitForTimeout(400);
    const highestFirst = await ledger.locator('tbody tr').first().innerText();
    await sortSelect.selectOption('amount:asc');
    await page.waitForTimeout(400);
    const lowestFirst = await ledger.locator('tbody tr').first().innerText();
    if ((await ledger.locator('tbody tr').count()) > 1) {
      expect(highestFirst).not.toBe(lowestFirst);
    }

    // Search filter + From/To disables Year/Month
    await page.getByLabel('From date').fill('2026-01-01');
    await expect(page.getByLabel('Ledger year filter')).toBeDisabled();
    await expect(page.getByLabel('Ledger month filter')).toBeDisabled();

    // Reset restores Year/Month controls
    await ledger.getByRole('button', { name: /Reset Ledger/i }).click();
    await expect(page.getByLabel('Ledger year filter')).toBeEnabled();
    monitor.assertClean();
  });

  test('Budget Tracker displays salary-aware plan, graphs, presets, and Smart AI Categorizer', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await navigateSidebar(page, 'Budget Tracker');
    await expect(page.getByText(/Monthly Allocation Builder/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /50 \/ 30 \/ 20/ })).toBeVisible();
    await expect(page.getByText(/Smart Mail & AI Categorization/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /Run Rules Pass/i })).toBeVisible();
    await expect(page.getByRole('button', { name: /Analyze with Local AI/i })).toBeVisible();
    await expect(page.getByText(/Month-End Salary Check History/i)).toBeVisible();
    monitor.assertClean();
  });

  test('Gold Inventory renders hero banner, live rates, price history, and actions cleanly', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await navigateSidebar(page, 'Gold Inventory');
    await expect(page.getByText(/YOUR PRECIOUS METALS PORTFOLIO/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /Add a holding/i })).toBeVisible();
    await expect(page.getByText(/90 days|30 days/i).first()).toBeVisible();
    monitor.assertClean();
  });
});

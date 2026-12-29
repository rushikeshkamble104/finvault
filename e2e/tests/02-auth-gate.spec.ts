import { expect, test } from '@playwright/test';
import { attachErrorMonitor, ensureSignedIn } from './helpers';

test.describe('02 · Authentication Gate & Session Persistence', () => {
  test('renders Quick PIN, Password, and New Account modes and rejects wrong password safely', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await page.goto('/');
    await page.waitForLoadState('networkidle');

    // If an account exists, verify all 3 auth tabs and negative password login UI
    await expect(page.getByRole('button', { name: 'Quick PIN', exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'Password', exact: true })).toBeVisible();
    await expect(page.getByRole('button', { name: 'New Account', exact: true })).toBeVisible();

    await page.getByRole('button', { name: 'Password', exact: true }).click();
    const pwInput = page.locator('input[autocomplete="current-password"]');
    await expect(pwInput).toHaveAttribute('type', 'password');
    await page.getByRole('button', { name: 'Show password' }).click();
    await expect(pwInput).toHaveAttribute('type', 'text');
    await page.getByRole('button', { name: 'Hide password' }).click();
    await expect(pwInput).toHaveAttribute('type', 'password');

    await page.locator('input[autocomplete="username"]').fill('nonexistent@example.com');
    await pwInput.fill('BadPass#9999');
    await page.getByRole('button', { name: /^Sign In$/i }).click();
    await expect(page.getByRole('alert')).toBeVisible();

    // New Account tab displays live password strength bar
    await page.getByRole('button', { name: 'New Account', exact: true }).click();
    await page.locator('input[autocomplete="new-password"]').fill('StrongPass#2026!');
    await expect(page.getByText('Strong', { exact: true })).toBeVisible();

    monitor.assertClean({ allowStatuses: [401] });
  });

  test('signs in cleanly with env credentials and persists session across reload', async ({ page }) => {
    test.skip(
      !process.env.FINVAULT_TEST_PIN && !(process.env.FINVAULT_TEST_EMAIL && process.env.FINVAULT_TEST_PASSWORD),
      'Set FINVAULT_TEST_EMAIL + FINVAULT_TEST_PIN (or FINVAULT_TEST_PASSWORD) to run authenticated sign-in test.'
    );
    const monitor = attachErrorMonitor(page);
    const ok = await ensureSignedIn(page);
    expect(ok).toBe(true);
    await expect(page.getByRole('heading', { name: 'Portfolio' })).toBeVisible();

    // Session cookie persists across hard reload
    await page.reload();
    await page.waitForLoadState('networkidle');
    await expect(page.getByRole('heading', { name: 'Portfolio' })).toBeVisible();
    monitor.assertClean();
  });
});

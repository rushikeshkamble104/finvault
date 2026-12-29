import { expect, test } from '@playwright/test';
import { attachErrorMonitor, ensureSignedIn, navigateSidebar, openAccountMenuSection } from './helpers';

test.describe('05 · Vault Card Wallet, Settings, Mail Sync & Delete Account Safety', () => {
  test.beforeEach(async ({ page }) => {
    const signedIn = await ensureSignedIn(page);
    test.skip(!signedIn, 'Set FINVAULT_TEST_EMAIL + FINVAULT_TEST_PIN/PASSWORD to run authenticated Vault/Settings tests.');
  });

  test('sidebar omits top-level Mail Sync and Vault has no Scan From Mail button', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    const sidebar = page.locator('aside');
    await sidebar.hover();
    await expect(sidebar.getByRole('button', { name: /^Mail Sync$/i })).toHaveCount(0);

    await navigateSidebar(page, 'Vault');
    await expect(page.getByText(/AES-256-GCM Credentials & Identity Vault/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /Scan From Mail/i })).toHaveCount(0);

    // Optional unlock via env var (never hardcoded)
    const passphrase = process.env.FINVAULT_VAULT_PASSPHRASE || '';
    const unlockBtn = page.getByRole('button', { name: /Unlock Vault/i });
    if (passphrase && await unlockBtn.isVisible().catch(() => false)) {
      await page.getByPlaceholder(/Master Passphrase/i).fill(passphrase);
      await unlockBtn.click();
      await expect(page.getByRole('button', { name: /Lock Vault/i })).toBeVisible();
    }

    // If unlocked, validate full CardStack + Add Card modal security fields without saving dummy data
    if (await page.getByRole('button', { name: /Lock Vault/i }).isVisible().catch(() => false)) {
      await expect(page.getByText(/Vault Card Wallet/i)).toBeVisible();
      await page.getByRole('button', { name: /Add Card/i }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog).toBeVisible();
      await expect(dialog.getByText('Save Card to Vault')).toBeVisible();
      for (const label of ['Issuer / Bank', 'Card Name', 'Cardholder Name', 'Network', 'Full Card Number', 'Last 4', 'Expiry (MM/YY)', 'CVV (3–4 digits)', 'Card PIN (optional)']) {
        await expect(dialog.getByText(label, { exact: false }).first()).toBeVisible();
      }
      // Sensitive fields are masked by default
      await expect(dialog.locator('input[placeholder="•••"]')).toHaveAttribute('type', 'password');
      await expect(dialog.locator('input[placeholder="••••"]')).toHaveAttribute('type', 'password');
      await dialog.getByRole('button', { name: 'Cancel' }).click();
      await expect(dialog).toHaveCount(0);
    }
    monitor.assertClean();
  });

  test('Settings Danger Zone Delete Account modal enforces password + DELETE confirmation (never submits)', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    await openAccountMenuSection(page, 'Settings');
    await expect(page.getByRole('button', { name: /General & Security/i })).toBeVisible();
    await expect(page.getByRole('button', { name: /Mail Sync/i })).toBeVisible();

    await page.getByRole('button', { name: /Delete Account/i }).click();
    const dialog = page.getByRole('dialog');
    await expect(dialog).toBeVisible();
    const submitBtn = dialog.getByRole('button', { name: /Permanently Delete Everything/i });
    await expect(submitBtn).toBeDisabled();

    // Only typing DELETE keeps submit disabled
    const confirmInput = dialog.locator('input[placeholder="DELETE"]');
    await confirmInput.fill('DELETE');
    await expect(submitBtn).toBeDisabled();

    // Dummy password + incomplete "DEL" keeps submit disabled
    await confirmInput.fill('DEL');
    await dialog.locator('input[type="password"]').first().fill('dummy-not-real');
    await expect(submitBtn).toBeDisabled();

    // Close cleanly — NEVER submit deletion!
    await dialog.getByRole('button', { name: 'Cancel' }).click();
    await expect(dialog).toHaveCount(0);

    // Mail Sync tab hosts the single Scan From Mail action
    await page.getByRole('button', { name: /Mail Sync/i }).click();
    await expect(page.getByRole('button', { name: /Scan From Mail/i })).toBeVisible();
    monitor.assertClean();
  });
});

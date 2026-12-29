import { expect, test } from '@playwright/test';
import { attachErrorMonitor, ensureSignedIn, navigateSidebar, openAccountMenuSection } from './helpers';

function parseRgb(color: string): [number, number, number] {
  const m = color.match(/rgba?\((\d+),\s*(\d+),\s*(\d+)/);
  if (!m) return [0, 0, 0];
  return [Number(m[1]), Number(m[2]), Number(m[3])];
}

test.describe('06 · Royal Maroon & Gold Theme & Responsive Overflow Checks', () => {
  test.beforeEach(async ({ page }) => {
    const signedIn = await ensureSignedIn(page);
    test.skip(!signedIn, 'Set FINVAULT_TEST_EMAIL + FINVAULT_TEST_PIN/PASSWORD to run authenticated theme/layout checks.');
  });

  test('accent tokens resolve to Royal Maroon (not legacy emerald green) in Dark & Light modes', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    // Dark mode check
    const darkAccent = await page.evaluate(() => {
      const btn = document.createElement('button');
      btn.style.color = 'var(--fv-accent)';
      document.body.appendChild(btn);
      const val = getComputedStyle(btn).color;
      btn.remove();
      return val;
    });
    const [dr, dg] = parseRgb(darkAccent);
    expect(dr, `Dark --fv-accent should be maroon (R>G), got ${darkAccent}`).toBeGreaterThan(dg + 30);

    // Check Light mode via Settings -> Appearance, then restore Dark mode
    await openAccountMenuSection(page, 'Settings');
    const toggleLight = page.getByRole('button', { name: /Switch to Light/i });
    if (await toggleLight.isVisible()) {
      await toggleLight.click();
      await page.waitForTimeout(150);
      const lightAccent = await page.evaluate(() => {
        const btn = document.createElement('button');
        btn.style.color = 'var(--fv-accent)';
        document.body.appendChild(btn);
        const val = getComputedStyle(btn).color;
        btn.remove();
        return val;
      });
      const [lr, lg] = parseRgb(lightAccent);
      expect(lr, `Light --fv-accent should be maroon (R>G), got ${lightAccent}`).toBeGreaterThan(lg + 30);
      await page.getByRole('button', { name: /Switch to Dark/i }).click();
    }
    monitor.assertClean();
  });

  test('no horizontal page overflow across core views at 1440x900 and 1280x720', async ({ page }) => {
    const monitor = attachErrorMonitor(page);
    for (const vp of [{ width: 1440, height: 900 }, { width: 1280, height: 720 }]) {
      await page.setViewportSize(vp);
      for (const nav of ['Portfolio', 'Accounts & Holdings', 'Budget Tracker', 'Gold Inventory', 'Trends & Ledger', 'Vault']) {
        await navigateSidebar(page, nav);
        const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
        expect(overflow, `${nav} at ${vp.width}x${vp.height} has horizontal overflow ${overflow}px`).toBeLessThanOrEqual(2);
      }
    }
    monitor.assertClean();
  });
});

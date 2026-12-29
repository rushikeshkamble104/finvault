import { expect, test } from '@playwright/test';

const PROTECTED_ROUTES: Array<{ method: 'GET' | 'POST'; path: string; body?: Record<string, unknown> }> = [
  { method: 'GET', path: '/api/portfolio/summary' },
  { method: 'GET', path: '/api/holdings' },
  { method: 'GET', path: '/api/holdings/logs' },
  { method: 'POST', path: '/api/holdings/ai-command', body: { command: 'set idfc fd rate to 7%' } },
  { method: 'POST', path: '/api/holdings/ai-command/undo', body: { undoToken: 'invalid-token' } },
  { method: 'GET', path: '/api/trends/overview' },
  { method: 'GET', path: '/api/transactions' },
  { method: 'GET', path: '/api/transactions/categories' },
  { method: 'GET', path: '/api/budget/summary' },
  { method: 'GET', path: '/api/gold/summary' },
  { method: 'GET', path: '/api/vault/secrets' },
  { method: 'GET', path: '/api/vault/detected-cards' },
  { method: 'GET', path: '/api/agent/portfolio-insights' },
  { method: 'POST', path: '/api/agent/portfolio-insights/run' },
  { method: 'POST', path: '/api/agent/portfolio-insights/stop' },
  { method: 'GET', path: '/api/security/audit' },
  { method: 'POST', path: '/api/security/delete-account', body: { currentPassword: 'wrong', confirmation: 'DELETE' } },
];

test.describe('01 · Security Headers & API Authentication Guards', () => {
  test('health endpoint reports healthy components and security headers', async ({ request }) => {
    const resp = await request.get('/api/health');
    expect(resp.status()).toBe(200);
    const headers = resp.headers();
    expect(headers['x-content-type-options']).toBe('nosniff');
    expect(headers['x-frame-options']).toBe('DENY');
    expect(headers['referrer-policy']).toBe('no-referrer');
    expect(headers['cache-control']).toBe('no-store');

    const body = await resp.json();
    expect(body.status).toBe('UP');
    // Unauthenticated health must not leak internal component topology or URLs
    expect(body.components).toBeUndefined();
  });

  test('auth status never leaks credentials or hashes', async ({ request }) => {
    const resp = await request.get('/api/auth/status');
    expect(resp.status()).toBe(200);
    const text = await resp.text();
    expect(text).not.toMatch(/password_hash|pin_hash|salt_b64|token_hash|secret/i);
    const data = JSON.parse(text);
    expect(typeof data.hasAccount).toBe('boolean');
    expect(typeof data.authenticated).toBe('boolean');
    expect(data.idleTimeoutSeconds).toBeGreaterThanOrEqual(60);
  });

  test('all protected financial, vault, AI, and security routes reject unauthenticated access with 401', async ({ request }) => {
    for (const route of PROTECTED_ROUTES) {
      const resp =
        route.method === 'GET'
          ? await request.get(route.path)
          : await request.post(route.path, { data: route.body ?? {} });
      expect(resp.status(), `${route.method} ${route.path} should return 401`).toBe(401);
    }
  });

  test('invalid password login returns 401 and sets no session cookie', async ({ request }) => {
    const resp = await request.post('/api/auth/login', {
      data: { email: 'nonexistent@example.com', password: 'WrongPassword#123', clientMode: 'PORTAL' },
    });
    expect(resp.status()).toBe(401);
    const setCookie = resp.headers()['set-cookie'] || '';
    expect(setCookie).not.toContain('fv_session=');
  });

  test('vault microservice wipe endpoint requires internal service token', async ({ request }) => {
    const resp = await request.post('http://127.0.0.1:8002/api/vault/wipe');
    expect(resp.status()).toBe(401);
  });
});

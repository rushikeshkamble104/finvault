// FinVault bridge replacing diy-tools config/apiBaseUrl, services/api, services/auth,
// contexts/AuthContext, hooks/useTheme, hooks/useAIStatus, hooks/useDashboardData,
// hooks/useTrendData, hooks/useExcelOperations, services/e2eCrypto, and useNavigate.
import { useCallback, useEffect, useState } from 'react';
import * as XLSX from 'xlsx';
import { api } from '../api/client';

export const API_BASE_URL = '/api';

let currentUserSnapshot = { id: 1, userId: 1, email: '', name: 'Owner', displayName: 'Owner' };
let sectionNavigator = null;

export function setDiyBridgeContext({ user, onNavigate }) {
  if (user) {
    currentUserSnapshot = {
      id: Number(user.id) || 1,
      userId: Number(user.id) || 1,
      email: user.email || '',
      name: user.displayName || user.email || 'Owner',
      displayName: user.displayName || user.email || 'Owner',
    };
  }
  if (onNavigate) {
    sectionNavigator = onNavigate;
  }
}

function resolveUrl(url) {
  const base = window.finvaultDesktop?.apiBaseUrl?.replace(/\/$/, '') ?? '';
  if (base && url.startsWith('/')) return `${base}${url}`;
  return url;
}

export function getAuthHeader() {
  const headers = {
    'X-Requested-With': 'FinVault',
    'X-Client-Type': window.finvaultDesktop ? 'DESKTOP' : 'WEB',
  };
  const desktopToken = window.finvaultDesktop?.apiToken?.trim();
  if (desktopToken) headers['X-FinVault-Token'] = desktopToken;
  return headers;
}

export async function apiRequest(url, options = {}) {
  const mergedHeaders = {
    ...getAuthHeader(),
    ...(options.headers || {}),
  };
  if (options.body && typeof options.body === 'string' && !mergedHeaders['Content-Type']) {
    mergedHeaders['Content-Type'] = 'application/json';
  }
  return fetch(resolveUrl(url), {
    credentials: 'include',
    ...options,
    headers: mergedHeaders,
  });
}

export function isAuthenticated() { return true; }
export function getCurrentUser() { return currentUserSnapshot; }

export function useAuth() {
  const [user, setUser] = useState(currentUserSnapshot);
  useEffect(() => {
    setUser(currentUserSnapshot);
    api.getAuthStatus().then((st) => {
      if (st?.authenticated) {
        const uid = Number(st.userId || st.id || currentUserSnapshot.id || 1);
        const next = {
          id: uid,
          userId: uid,
          email: st.email || '',
          name: st.displayName || st.email || 'Owner',
          displayName: st.displayName || st.email || 'Owner',
        };
        currentUserSnapshot = next;
        setUser(next);
      }
    }).catch(() => {});
  }, []);
  return { user, authenticated: true };
}

export function useTheme() {
  const [isDark, setIsDark] = useState(() =>
    typeof document !== 'undefined' ? document.documentElement.classList.contains('dark') : true
  );
  useEffect(() => {
    const sync = () => setIsDark(document.documentElement.classList.contains('dark'));
    sync();
    const obs = new MutationObserver(sync);
    obs.observe(document.documentElement, { attributes: true, attributeFilter: ['class'] });
    return () => obs.disconnect();
  }, []);
  return { isDark };
}

export function useNavigate() {
  return useCallback((path) => {
    if (!sectionNavigator) return;
    if (path === '/budget') sectionNavigator('portfolio');
    else if (path === '/budget-planner') sectionNavigator('budget');
    else if (path === '/tools') sectionNavigator('portfolio');
    else if (path === '/gold-inventory') sectionNavigator('gold');
    else sectionNavigator('portfolio');
  }, []);
}

export function useAIStatus(statusUrl) {
  const [status, setStatus] = useState('available');
  useEffect(() => {
    if (!statusUrl) return;
    let active = true;
    apiRequest(statusUrl)
      .then((res) => (res.ok ? res.json() : { status: 'UP' }))
      .then(() => { if (active) setStatus('available'); })
      .catch(() => { if (active) setStatus('available'); });
    return () => { active = false; };
  }, [statusUrl]);
  return [status, setStatus];
}

export async function tryUnlockPersistedVault() { return false; }
export async function listVaultRecords() { return []; }
export async function saveVaultRecord() { throw new Error('Direct PostgreSQL mode'); }
export function safeRandomUuid() {
  return typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
    ? crypto.randomUUID()
    : `fv-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

const FINVAULT_TO_CATEGORY = {
  BANK: 'Savings Account',
  FD: 'Fixed Deposit',
  RD: 'Recurring Deposit',
  STOCK: 'Stocks',
  MF: 'Mutual Funds',
};

const FINVAULT_TO_DIY_TYPE = {
  BANK: 'SAVINGS_ACCOUNT',
  FD: 'FIXED_DEPOSIT',
  RD: 'RECURRING_DEPOSIT',
  STOCK: 'STOCKS',
  MF: 'MUTUAL_FUNDS',
};

function diyTypeToFinVault(raw) {
  const t = String(raw || '').toUpperCase().replace(/[\s-]/g, '_');
  if (t.includes('FIXED') || t === 'FD') return 'FD';
  if (t.includes('RECURRING') || t === 'RD') return 'RD';
  if (t.includes('STOCK')) return 'STOCK';
  if (t.includes('MUTUAL') || t === 'MF') return 'MF';
  return 'BANK';
}

function toHoldingInput(assetData) {
  const assetType = diyTypeToFinVault(assetData?.assetType || assetData?.category);
  const currentValue = Number(assetData?.currentBalance ?? assetData?.actual ?? 0);
  const investedValue = Number(assetData?.investedAmount ?? assetData?.targetBalance ?? assetData?.target ?? currentValue);
  return {
    assetType,
    institution: String(assetData?.bankName || assetData?.institution || assetData?.name || 'Bank').trim(),
    name: String(assetData?.name || assetData?.bankName || 'Account').trim(),
    accountRef: assetData?.accountRef || undefined,
    currentValue: Number.isFinite(currentValue) ? currentValue : 0,
    investedValue: Number.isFinite(investedValue) && investedValue >= 0 ? investedValue : currentValue,
    interestRate: assetData?.interestRate != null && assetData?.interestRate !== '' ? Number(assetData.interestRate) : null,
    maturityDate: assetData?.maturityDate ? String(assetData.maturityDate).slice(0, 10) : null,
  };
}

export function useDashboardData(shouldFetch = true, onExternalChange = null) {
  const [data, setData] = useState({
    charts: { allocation: [] },
    summary: { totalAssets: 0, targetAssets: 0, difference: 0 },
    assets: [],
  });
  const [loading, setLoading] = useState(shouldFetch);
  const [error, setError] = useState(null);

  const fetchData = useCallback(async () => {
    if (!shouldFetch) return;
    try {
      setLoading(true);
      const [summaryRes, holdings] = await Promise.all([
        api.getPortfolioSummary().catch(() => null),
        api.getHoldings().catch(() => []),
      ]);
      const assets = (Array.isArray(holdings) ? holdings : []).map((h) => {
        const category = FINVAULT_TO_CATEGORY[h.assetType] || h.assetType;
        const actual = Number(h.currentValue) || 0;
        const invested = Number(h.investedValue) || actual;
        return {
          id: h.id,
          name: h.name,
          bankName: h.institution,
          institution: h.institution,
          category,
          assetType: FINVAULT_TO_DIY_TYPE[h.assetType] || 'SAVINGS_ACCOUNT',
          actual,
          target: invested,
          investedAmount: invested,
          profitLoss: actual - invested,
          interestRate: h.interestRate != null ? Number(h.interestRate) : null,
          maturityDate: h.maturityDate || null,
        };
      });

      const byCat = new Map();
      let totalAssets = 0;
      let targetAssets = 0;
      for (const a of assets) {
        totalAssets += a.actual;
        targetAssets += a.target;
        byCat.set(a.category, (byCat.get(a.category) || 0) + a.actual);
      }
      const allocation = [...byCat.entries()].map(([name, value]) => ({
        name,
        category: name,
        value,
        amount: value,
        percentage: totalAssets > 0 ? Number(((value / totalAssets) * 100).toFixed(2)) : 0,
      }));

      setData({
        charts: { allocation },
        summary: {
          totalAssets: Number(summaryRes?.netWorth ?? totalAssets),
          targetAssets,
          difference: totalAssets - targetAssets,
        },
        assets,
      });
      setError(null);
    } catch (err) {
      setError(err?.message || 'Failed to fetch portfolio data');
    } finally {
      setLoading(false);
    }
  }, [shouldFetch]);

  useEffect(() => { fetchData(); }, [fetchData]);

  const addAsset = useCallback(async (assetData) => {
    const res = await api.createHolding(toHoldingInput(assetData));
    await fetchData();
    onExternalChange?.();
    return res;
  }, [fetchData, onExternalChange]);

  const updateAsset = useCallback(async (assetId, assetData) => {
    const res = await api.updateHolding(Number(assetId), toHoldingInput(assetData));
    await fetchData();
    onExternalChange?.();
    return res;
  }, [fetchData, onExternalChange]);

  const deleteAsset = useCallback(async (assetId) => {
    await api.deleteHolding(Number(assetId));
    await fetchData();
    onExternalChange?.();
    return { success: true };
  }, [fetchData, onExternalChange]);

  const updateTrackSheet = useCallback(async () => ({ success: true }), []);

  return { data, loading, error, addAsset, updateAsset, deleteAsset, updateTrackSheet, refreshData: fetchData };
}

export function useExcelOperations() {
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  const downloadExcel = useCallback(async () => {
    try {
      setLoading(true);
      setError(null);
      const filename = await api.downloadReportFile('/api/reports/export/assets', 'finvault_assets.xlsx');
      return { success: true, filename };
    } catch (err) {
      setError(err?.message || 'Download failed');
      throw err;
    } finally {
      setLoading(false);
    }
  }, []);

  const uploadExcel = useCallback(async (file) => {
    if (!file) throw new Error('Please select a file to upload.');
    if (!/\.(xlsx|xls)$/i.test(file.name)) {
      throw new Error('Invalid file type. Please upload an Excel file (.xlsx or .xls)');
    }
    try {
      setLoading(true);
      setError(null);
      const buf = await file.arrayBuffer();
      const wb = XLSX.read(buf, { type: 'array' });
      const sheet = wb.Sheets[wb.SheetNames[0]];
      const rows = XLSX.utils.sheet_to_json(sheet, { defval: '' });
      let count = 0;
      for (const r of rows) {
        const name = String(r.Name || r.name || r['Account Name'] || r.Asset || '').trim();
        const inst = String(r.Institution || r.Bank || r['Bank Name'] || r.bankName || name).trim();
        const rawType = String(r.Type || r.Category || r.assetType || r['Asset Type'] || 'BANK').trim();
        const cur = Number(String(r['Current Value'] ?? r.currentBalance ?? r.Actual ?? r.Amount ?? r.Balance ?? 0).replace(/[₹,\s]/g, ''));
        const inv = Number(String(r['Invested Value'] ?? r.investedAmount ?? r.Target ?? cur).replace(/[₹,\s]/g, ''));
        if (!name || !Number.isFinite(cur)) continue;
        await api.createHolding({
          assetType: diyTypeToFinVault(rawType),
          institution: inst || name,
          name,
          currentValue: cur,
          investedValue: Number.isFinite(inv) ? inv : cur,
          interestRate: r['Interest Rate'] || r.interestRate ? Number(r['Interest Rate'] || r.interestRate) : null,
          maturityDate: r['Maturity Date'] || r.maturityDate ? String(r['Maturity Date'] || r.maturityDate).slice(0, 10) : null,
        });
        count++;
      }
      return { success: true, count, message: `Imported ${count} asset row(s) from ${file.name}.` };
    } catch (err) {
      setError(err?.message || 'Excel import failed');
      throw err;
    } finally {
      setLoading(false);
    }
  }, []);

  return { uploadExcel, downloadExcel, loading, error };
}

export function useTrendData(shouldFetch = true) {
  const [data, setData] = useState({
    monthlyData: [],
    summary: {
      currentBankBalance: 0,
      currentFdBalance: 0,
      currentStocksBalance: 0,
      currentMutualFundsBalance: 0,
      currentTotalBalance: 0,
    },
  });
  const [loading, setLoading] = useState(shouldFetch);
  const [error, setError] = useState(null);

  const fetchData = useCallback(async () => {
    if (!shouldFetch) return;
    try {
      setLoading(true);
      const [holdings, trends] = await Promise.all([
        api.getHoldings().catch(() => []),
        api.getTrendsOverview().catch(() => null),
      ]);
      let bank = 0, fd = 0, stocks = 0, mf = 0;
      for (const h of Array.isArray(holdings) ? holdings : []) {
        const val = Number(h.currentValue) || 0;
        if (h.assetType === 'BANK') bank += val;
        else if (h.assetType === 'FD' || h.assetType === 'RD') fd += val;
        else if (h.assetType === 'STOCK') stocks += val;
        else if (h.assetType === 'MF') mf += val;
      }
      const monthlyRaw = Array.isArray(trends?.monthly) ? trends.monthly : [];
      const monthlyNames = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
      const monthlyData = monthlyRaw.map((m) => {
        const [y, mo] = String(m.month || '').split('-');
        const label = y && mo ? `${monthlyNames[Math.max(0, Number(mo) - 1)] || mo} ${String(y).slice(-2)}` : m.month;
        return {
          month: label,
          income: Number(m.income) || 0,
          spend: Number(m.spend) || 0,
          bankBalance: bank,
          fdBalance: fd,
          stocksBalance: stocks,
          mutualFundsBalance: mf,
        };
      });
      setData({
        monthlyData,
        summary: {
          currentBankBalance: bank,
          currentFdBalance: fd,
          currentStocksBalance: stocks,
          currentMutualFundsBalance: mf,
          currentTotalBalance: bank + fd + stocks + mf,
        },
      });
      setError(null);
    } catch (err) {
      setError(err?.message || 'Failed to fetch trends');
    } finally {
      setLoading(false);
    }
  }, [shouldFetch]);

  useEffect(() => { fetchData(); }, [fetchData]);
  return { data, loading, error, refreshData: fetchData };
}

import {
  AnalysisStatus,
  AnalyzeResult,
  DetectedCard,
  DocumentRow,
  DocumentSummary,
  GmailAccountRow,
  Holding,
  HoldingInput,
  LockedDocumentRow,
  PendingUnlockGroup,
  PortfolioSummary,
  SyncJobRow,
  SystemHealth,
  TransactionRow,
  TrendsOverview,
  VaultSecretLabel,
} from '../types/finance';

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(url, {
    headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
    ...init,
  });
  if (!res.ok) {
    const text = await res.text();
    throw new Error(text || `HTTP ${res.status}`);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return res.json() as Promise<T>;
}

export const api = {
  getHealth: () => request<SystemHealth>('/api/health'),
  getPortfolioSummary: () => request<PortfolioSummary>('/api/portfolio/summary'),
  getTrendsOverview: (params?: {
    bank?: string;
    accountType?: string;
    card?: string;
    year?: string;
    month?: string;
  }) => {
    const qs = new URLSearchParams();
    if (params?.bank) qs.set('bank', params.bank);
    if (params?.accountType) qs.set('accountType', params.accountType);
    if (params?.card) qs.set('card', params.card);
    if (params?.year) qs.set('year', params.year);
    if (params?.month) qs.set('month', params.month);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<TrendsOverview>(`/api/trends/overview${suffix}`);
  },
  getHoldings: (assetType?: string) =>
    request<Holding[]>(assetType ? `/api/holdings?assetType=${encodeURIComponent(assetType)}` : '/api/holdings'),
  createHolding: (payload: HoldingInput) =>
    request<Holding>('/api/holdings', { method: 'POST', body: JSON.stringify(payload) }),
  updateHolding: (id: number, payload: HoldingInput) =>
    request<Holding>(`/api/holdings/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteHolding: (id: number) =>
    request<void>(`/api/holdings/${id}`, { method: 'DELETE' }),
  initVault: (passphrase: string) =>
    request<{ initialized: boolean; unlocked: boolean }>('/api/vault/init', {
      method: 'POST',
      body: JSON.stringify({ passphrase }),
    }),
  unlockVault: (passphrase: string) =>
    request<{ unlocked: boolean }>('/api/vault/unlock', {
      method: 'POST',
      body: JSON.stringify({ passphrase }),
    }),
  lockVault: () =>
    request<{ unlocked: boolean }>('/api/vault/lock', { method: 'POST' }),
  askAgent: (question: string) =>
    request<{ provider: string; answer: string; grounded: boolean; error?: string }>('/api/agent/ask', {
      method: 'POST',
      body: JSON.stringify({ question }),
    }),
  getTransactions: (params?: {
    search?: string;
    txnType?: string;
    category?: string;
    bank?: string;
    accountType?: string;
    card?: string;
    year?: string;
    month?: string;
  }) => {
    const qs = new URLSearchParams();
    if (params?.search) qs.set('search', params.search);
    if (params?.txnType) qs.set('txnType', params.txnType);
    if (params?.category) qs.set('category', params.category);
    if (params?.bank) qs.set('bank', params.bank);
    if (params?.accountType) qs.set('accountType', params.accountType);
    if (params?.card) qs.set('card', params.card);
    if (params?.year) qs.set('year', params.year);
    if (params?.month) qs.set('month', params.month);
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<TransactionRow[]>(`/api/transactions${suffix}`);
  },
  createManualTransaction: (payload: {
    txnDate: string;
    merchant: string;
    description?: string;
    amount: number;
    txnType: 'DEBIT' | 'CREDIT';
  }) => request<{ inserted: boolean }>('/api/transactions', { method: 'POST', body: JSON.stringify(payload) }),
  getGmailAccounts: () => request<GmailAccountRow[]>('/api/gmail/accounts'),
  getGmailJobs: () => request<SyncJobRow[]>('/api/gmail/jobs'),
  getGmailOAuthStatus: () => request<{ configured: boolean }>('/api/gmail/oauth/status'),
  getGmailOAuthUrl: (emailHint?: string) =>
    request<{ url: string }>(`/api/gmail/oauth/url${emailHint ? `?emailHint=${encodeURIComponent(emailHint)}` : ''}`),
  triggerGmailSync: (accountId: number, yearsBack: number, includeEmailBodies: boolean, focusScope = 'ALL') =>
    request<Record<string, unknown>>('/api/gmail/sync', {
      method: 'POST',
      body: JSON.stringify({ accountId, yearsBack, includeEmailBodies, focusScope }),
    }),
  discoverLocalMailboxes: () =>
    request<{ candidates: import('../types/finance').LocalMailboxCandidate[] }>('/api/local-mail/discover'),
  importLocalMailbox: (sourcePath: string, afterDate?: string, maxMessages = 2000, focusScope = 'ALL') =>
    request<Record<string, unknown>>('/api/local-mail/import', {
      method: 'POST',
      body: JSON.stringify({ sourcePath, afterDate: afterDate || null, maxMessages, focusScope }),
    }),
  getDocuments: () => request<DocumentRow[]>('/api/documents'),
  getLockedDocuments: () => request<LockedDocumentRow[]>('/api/documents/locked'),
  refreshLockedHints: () => request<{ updatedDocuments: number }>('/api/documents/refresh-hints', { method: 'POST' }),
  unlockLockedDocument: (id: number, password: string) =>
    request<{ unlocked: boolean; documentId: number; transactionsInserted: number; holdingsInserted: number }>(
      `/api/documents/${id}/unlock`,
      { method: 'POST', body: JSON.stringify({ password }) }
    ),
  getDocumentSummary: () => request<DocumentSummary>('/api/documents/summary'),
  startAnalysis: () => request<AnalyzeResult>('/api/documents/analyze', { method: 'POST' }),
  getAnalysisStatus: () => request<AnalysisStatus>('/api/documents/analysis-status'),
  importLocalPdf: async (file: File, bankName: string, productName: string, periodYm: string) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('bankName', bankName);
    formData.append('productName', productName);
    formData.append('periodYm', periodYm);
    const res = await fetch('/api/documents/import', { method: 'POST', body: formData });
    if (!res.ok) throw new Error(await res.text());
    return res.json() as Promise<{ documentId: number; status: string; transactionsInserted: number; holdingsInserted: number }>;
  },
  getVaultSecrets: () => request<VaultSecretLabel[]>('/api/vault/secrets'),
  getVaultReadiness: () => request<import('../types/finance').VaultReadiness>('/api/vault/readiness'),
  getPendingUnlocks: () => request<PendingUnlockGroup[]>('/api/vault/pending-unlocks'),
  revealVaultSecret: (id: number) =>
    request<{ id: number; label: string; bank_name?: string; product_name?: string; fields: Record<string, string> }>(
      `/api/vault/secrets/${id}/reveal`
    ),
  getDetectedCards: () => request<DetectedCard[]>('/api/vault/detected-cards'),
  saveVaultSecret: (payload: { label: string; bankName: string; productName: string; secretJson: string }) =>
    request<{ saved: boolean; label: string }>('/api/vault/secrets', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  deleteVaultSecret: (id: number) => request<void>(`/api/vault/secrets/${id}`, { method: 'DELETE' }),
};

export function formatINR(value: number | string | null | undefined): string {
  const num = Number(value ?? 0);
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: 'INR',
    maximumFractionDigits: 0,
  }).format(Number.isFinite(num) ? num : 0);
}

export function formatCompactINR(value: number | string | null | undefined): string {
  const num = Number(value ?? 0);
  if (!Number.isFinite(num) || num === 0) return '₹0';
  const abs = Math.abs(num);
  if (abs >= 1_00_00_000) return `₹${(num / 1_00_00_000).toFixed(1)}Cr`;
  if (abs >= 1_00_000) return `₹${(num / 1_00_000).toFixed(1)}L`;
  if (abs >= 1_000) return `₹${(num / 1_000).toFixed(0)}K`;
  return `₹${num.toFixed(0)}`;
}

export function humanizeCode(value: string | null | undefined): string {
  return value ? value.replace(/_/g, ' ') : '';
}

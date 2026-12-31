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

export interface AuthStatus {
  id?: number;
  userId?: number;
  hasAccount: boolean;
  authenticated: boolean;
  username?: string;
  email?: string;
  displayName?: string;
  clientMode?: 'PORTAL' | 'APP';
  preferredMailSource?: 'MAILCRAFT' | 'GMAIL_OAUTH';
  hasPin?: boolean;
  idleTimeoutSeconds?: number;
}

export interface SecurityAuditEvent {
  id: number;
  event_type: string;
  actor: string;
  client_mode: string;
  detail: string;
  created_at: string;
}

export interface EncryptedBackupRow {
  fileName: string;
  sizeBytes: number;
  modifiedAt: string;
  sha256Prefix: string;
}

export interface BudgetDeepInsights {
  monthKey: string;
  healthScore: number | null;
  healthGrade: string;
  scoreBreakdown: {
    needs: number | null;
    wants: number | null;
    investments: number;
    cashflow: number;
    hygiene: number;
  };
  lowConfidence?: boolean;
  categorizedCoveragePct?: number;
  categorizedDebitAmount?: number;
  totalDebitAmount?: number;
  uncategorizedAmount?: number;
  placeholderMerchantCount?: number;
  headline: string;
  pillars: Array<{
    title: string;
    metric: string;
    detail: string;
    tone: 'accent' | 'gold' | 'warn' | 'danger' | 'neutral';
  }>;
  cutDownPlan: Array<{
    target: string;
    kind: string;
    currentSpend: number;
    suggestedTarget: number;
    monthlySaving: number;
    annualSaving: number;
    reason: string;
    severity: 'high' | 'medium' | 'low';
  }>;
  totalPotentialMonthlySaving: number;
  totalPotentialAnnualSaving: number;
  tenYearSipValueAt12Pct: number;
  improvements: Array<{ title: string; priority: 'high' | 'medium' | 'low'; detail: string }>;
  categoryDeltas: Array<{
    category: string;
    bucket: string;
    amount: number;
    avg3m: number;
    deltaPct: number | null;
    txnCount: number;
    status: 'SPIKE' | 'SAVED' | 'NORMAL';
  }>;
  recurringCharges: Array<{
    merchant: string;
    category: string;
    monthsSeen: number;
    avgAmount: number;
    annualized: number;
    steadySubscription: boolean;
  }>;
  investmentStats: {
    currentInvested: number;
    targetInvested: number;
    gap: number;
    monthsInvested6m: number;
    activeMonths6m: number;
    avgMonthlyInvested6m: number;
    breakdown: Array<{ category: string; amount: number; avg3m: number; txnCount: number }>;
  };
  uncategorizedCount: number;
  excludedCardTransfers: number;
  ollamaAvailable: boolean;
  detectedModel?: string | null;
  aiStatus: 'IDLE' | 'RUNNING' | 'COMPLETED';
  provider: string;
  aiNotes: string[];
  aiActionPlan: Array<{ title: string; impact: string; detail: string; priority: 'high' | 'medium' | 'low' }>;
  aiAnalyzedAt?: string | null;
}

export interface DesktopUpdateState {
  status: 'idle' | 'checking' | 'up-to-date' | 'available' | 'downloading' | 'verifying' | 'installing' | 'error';
  currentVersion: string;
  latestVersion: string;
  releaseNotes: string;
  releaseUrl: string;
  assetName: string;
  progressPct: number;
  transferredBytes: number;
  totalBytes: number;
  autoCheck: boolean;
  lastCheckedAt?: string | null;
  message: string;
  isPackaged: boolean;
  hasUpdateToken?: boolean;
  tokenSource?: 'env' | 'saved' | 'none';
}

export interface DesktopAppState {
  windowBounds?: { width: number; height: number; x: number | null; y: number | null; maximized: boolean };
  lastSection: string;
  theme: 'dark' | 'light';
  palette?: import('../theme/palettes').ThemePalette;
  launchAtLogin: boolean;
  setupDismissed: boolean;
}

export interface RequirementItem {
  id: string;
  name: string;
  required: boolean;
  installed: boolean;
  status: string;
  detail: string;
  installable: boolean;
  command: string;
  docUrl: string;
  manualSteps: string;
}

export interface RequirementsReport {
  platform: string;
  arch: string;
  packageManager: string;
  allRequiredReady: boolean;
  missingRequiredCount: number;
  setupDocUrl: string;
  items: RequirementItem[];
}

interface DesktopBridge {
  apiBaseUrl?: string;
  apiToken?: string;
  platform?: string;
  pickMailboxPath?: () => Promise<string | null>;
  saveVaultBundle?: (jsonContent: string) => Promise<{ saved: boolean; path?: string }>;
  getUpdateState?: () => Promise<DesktopUpdateState | null>;
  checkForUpdates?: () => Promise<DesktopUpdateState | null>;
  installUpdate?: () => Promise<DesktopUpdateState | null>;
  setAutoUpdateEnabled?: (enabled: boolean) => Promise<DesktopUpdateState | null>;
  setUpdateToken?: (token: string) => Promise<DesktopUpdateState | null>;
  openReleasePage?: () => Promise<{ opened: boolean }>;
  getAppState?: () => Promise<DesktopAppState | null>;
  saveAppState?: (patch: Partial<DesktopAppState>) => Promise<DesktopAppState | null>;
  setLaunchAtLogin?: (enabled: boolean) => Promise<DesktopAppState | null>;
  checkRequirements?: () => Promise<RequirementsReport | null>;
  installRequirement?: (reqId: string) => Promise<{ ok: boolean; code: number; cancelled?: boolean; error?: string | null }>;
  openExternalDocs?: (url: string) => Promise<{ opened: boolean }>;
  retryStartup?: () => Promise<{ ready: boolean }>;
  onSetupLog?: (callback: (chunk: string) => void) => () => void;
  onUpdateStatus?: (callback: (state: DesktopUpdateState) => void) => () => void;
  onLockRequested?: (callback: () => void) => () => void;
}

declare global {
  interface Window {
    finvaultDesktop?: DesktopBridge;
  }
}

function resolveUrl(url: string): string {
  const base = window.finvaultDesktop?.apiBaseUrl?.replace(/\/$/, '') ?? '';
  if (base && url.startsWith('/')) {
    return `${base}${url}`;
  }
  return url;
}

let unauthorizedHandler: (() => void) | null = null;
export function setUnauthorizedHandler(fn: (() => void) | null) {
  unauthorizedHandler = fn;
}

function secureHeaders(extra?: HeadersInit): HeadersInit {
  const base: Record<string, string> = {
    'X-Requested-With': 'FinVault',
    'X-Client-Type': window.finvaultDesktop ? 'DESKTOP' : 'WEB',
  };
  const desktopToken = window.finvaultDesktop?.apiToken?.trim();
  if (desktopToken) {
    base['X-FinVault-Token'] = desktopToken;
  }
  if (extra && !Array.isArray(extra) && !(extra instanceof Headers)) {
    Object.assign(base, extra);
  }
  return base;
}

async function request<T>(url: string, init?: RequestInit): Promise<T> {
  const res = await fetch(resolveUrl(url), {
    credentials: 'include',
    headers: secureHeaders({ 'Content-Type': 'application/json', ...(init?.headers ?? {}) }),
    ...init,
  });
  if (res.status === 401 && !url.startsWith('/api/auth/') && !url.startsWith('/api/vault/unlock')) {
    unauthorizedHandler?.();
  }
  if (!res.ok) {
    const text = await res.text();
    let message = text || `HTTP ${res.status}`;
    try {
      const parsed = JSON.parse(text) as { error?: string; detail?: string };
      if (parsed?.error) message = parsed.error;
      else if (parsed?.detail) message = parsed.detail;
    } catch {
      // keep raw text
    }
    throw new Error(message);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return res.json() as Promise<T>;
}

export const api = {
  // Authentication & Security
  getAuthStatus: () => request<AuthStatus>('/api/auth/status'),
  registerOwner: (payload: {
    email: string;
    displayName: string;
    password: string;
    pin?: string;
    preferredMailSource: 'MAILCRAFT' | 'GMAIL_OAUTH';
    clientMode: 'PORTAL' | 'APP';
    wrappedKey?: string;
    kdfParams?: string;
  }) =>
    request<AuthStatus>('/api/auth/register', { method: 'POST', body: JSON.stringify(payload) }),
  loginPassword: (email: string, password: string, clientMode: 'PORTAL' | 'APP') =>
    request<AuthStatus>('/api/auth/login', { method: 'POST', body: JSON.stringify({ email, username: email, password, clientMode }) }),
  loginPin: (email: string, pin: string) =>
    request<AuthStatus>('/api/auth/pin-login', { method: 'POST', body: JSON.stringify({ email, username: email, pin }) }),
  logout: () => request<{ authenticated: boolean }>('/api/auth/logout', { method: 'POST' }),
  updatePin: (currentPassword: string, pin: string) =>
    request<{ hasPin: boolean }>('/api/security/pin', { method: 'POST', body: JSON.stringify({ currentPassword, pin }) }),
  changePassword: (currentPassword: string, newPassword: string) =>
    request<{ updated: boolean }>('/api/security/change-password', { method: 'POST', body: JSON.stringify({ currentPassword, newPassword }) }),
  emergencyLockdown: () => request<{ lockedDown: boolean }>('/api/security/lockdown', { method: 'POST' }),
  deleteAccount: (currentPassword: string, confirmation: string) =>
    request<{ deleted: boolean; isLastUser?: boolean; filesRemoved?: number; vaultWiped?: boolean }>(
      '/api/security/delete-account',
      { method: 'POST', body: JSON.stringify({ currentPassword, confirmation }) }
    ),
  getSecurityAudit: (limit = 40) => request<SecurityAuditEvent[]>(`/api/security/audit?limit=${limit}`),
  createEncryptedBackup: (passphrase: string) =>
    request<{ fileName: string; sizeBytes: number; sha256: string; createdAt: string }>('/api/security/backup', {
      method: 'POST',
      body: JSON.stringify({ passphrase }),
    }),
  listEncryptedBackups: () => request<EncryptedBackupRow[]>('/api/security/backups'),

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
  getHoldingLogs: (limit = 50) =>
    request<SecurityAuditEvent[]>(`/api/holdings/logs?limit=${limit}`),
  createHolding: (payload: HoldingInput) =>
    request<Holding>('/api/holdings', { method: 'POST', body: JSON.stringify(payload) }),
  updateHolding: (id: number, payload: HoldingInput) =>
    request<Holding>(`/api/holdings/${id}`, { method: 'PUT', body: JSON.stringify(payload) }),
  deleteHolding: (id: number) =>
    request<void>(`/api/holdings/${id}`, { method: 'DELETE' }),
  runHoldingAiCommand: (command: string, opts?: { previewOnly?: boolean; holdingIdHint?: number }) =>
    request<{
      applied: boolean;
      previewOnly: boolean;
      engine: string;
      elapsedMs: number;
      summary: string;
      changes: Array<{
        holdingId: number;
        assetType: string;
        institution: string;
        name: string;
        before: Record<string, string | number | null>;
        after: Record<string, string | number | null>;
        summary: string;
      }>;
      ambiguous: Array<{
        clause: string;
        candidates: Array<{
          id: number;
          assetType: string;
          institution: string;
          name: string;
          currentValue: number;
        }>;
      }>;
      unresolved: string[];
      undoToken?: string | null;
    }>('/api/holdings/ai-command', {
      method: 'POST',
      body: JSON.stringify({
        command,
        previewOnly: opts?.previewOnly ?? false,
        holdingIdHint: opts?.holdingIdHint ?? null,
      }),
    }),
  undoHoldingAiCommand: (undoToken: string) =>
    request<{ undone: boolean; restoredCount: number; summary: string }>('/api/holdings/ai-command/undo', {
      method: 'POST',
      body: JSON.stringify({ undoToken }),
    }),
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
  getPortfolioInsights: () =>
    request<{
      status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
      progressPct: number;
      currentStep: string;
      provider?: string | null;
      ollamaAvailable: boolean;
      detectedModel?: string | null;
      isStale: boolean;
      summaryText?: string | null;
      suggestions: Array<{ title: string; detail: string; priority: 'high' | 'medium' | 'low'; source?: string }>;
      anomalies: Array<{ code: string; severity: 'high' | 'medium' | 'low'; title: string; detail: string; targetSection?: string }>;
      dismissedItems?: Array<{ itemKey: string; itemKind: 'ANOMALY' | 'SUGGESTION'; title: string; createdAt?: string | null }>;
      proposedFixes: Array<{ id: string; kind: string; title: string; detail: string; merchant?: string; category?: string }>;
      errorMessage?: string | null;
      analyzedAt?: string | null;
      updatedAt?: string | null;
    }>('/api/agent/portfolio-insights'),
  runPortfolioInsights: () =>
    request<Record<string, unknown>>('/api/agent/portfolio-insights/run', { method: 'POST' }),
  stopPortfolioInsights: () =>
    request<Record<string, unknown>>('/api/agent/portfolio-insights/stop', { method: 'POST' }),
  applyPortfolioFix: (fix: { id: string; kind: string; merchant?: string; category?: string }) =>
    request<{ applied: boolean; transactionsUpdated?: number; category?: string }>('/api/agent/portfolio-insights/apply-fix', {
      method: 'POST',
      body: JSON.stringify(fix),
    }),
  dismissPortfolioInsight: (payload: { itemKind: 'ANOMALY' | 'SUGGESTION'; itemKey: string; title: string }) =>
    request<Record<string, unknown>>('/api/agent/portfolio-insights/dismiss', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  restorePortfolioInsight: (itemKey?: string) =>
    request<Record<string, unknown>>(
      `/api/agent/portfolio-insights/dismiss${itemKey ? `?itemKey=${encodeURIComponent(itemKey)}` : ''}`,
      { method: 'DELETE' }
    ),
  getTransactionCategories: () => request<string[]>('/api/transactions/categories'),
  getTransactionMerchants: () => request<string[]>('/api/transactions/merchants'),
  getTransactions: (params?: {
    search?: string;
    txnType?: string;
    category?: string;
    merchant?: string;
    source?: string;
    bank?: string;
    accountType?: string;
    card?: string;
    year?: string;
    month?: string;
    dateFrom?: string;
    dateTo?: string;
    sortBy?: 'date' | 'amount' | 'merchant' | 'category' | 'source' | 'type';
    sortDir?: 'asc' | 'desc';
    limit?: number;
  }) => {
    const qs = new URLSearchParams();
    if (params?.search) qs.set('search', params.search);
    if (params?.txnType) qs.set('txnType', params.txnType);
    if (params?.category) qs.set('category', params.category);
    if (params?.merchant) qs.set('merchant', params.merchant);
    if (params?.source) qs.set('source', params.source);
    if (params?.bank) qs.set('bank', params.bank);
    if (params?.accountType) qs.set('accountType', params.accountType);
    if (params?.card) qs.set('card', params.card);
    if (params?.year) qs.set('year', params.year);
    if (params?.month) qs.set('month', params.month);
    if (params?.dateFrom) qs.set('dateFrom', params.dateFrom);
    if (params?.dateTo) qs.set('dateTo', params.dateTo);
    if (params?.sortBy) qs.set('sortBy', params.sortBy);
    if (params?.sortDir) qs.set('sortDir', params.sortDir);
    qs.set('limit', String(params?.limit ?? 0));
    return request<TransactionRow[]>(`/api/transactions?${qs.toString()}`);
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
  stopSyncJob: (jobId: number) =>
    request<{ jobId: number; stopped: boolean; status: string }>(`/api/gmail/jobs/${jobId}/stop`, {
      method: 'POST',
    }),
  getGmailOAuthStatus: () =>
    request<{
      configured: boolean;
      redirectUri?: string;
      source?: string;
      canSaveCredentials?: boolean;
    }>('/api/gmail/oauth/status'),
  configureGmailOAuth: (payload: { clientId: string; clientSecret: string; redirectUri?: string }) =>
    request<{
      configured: boolean;
      redirectUri?: string;
      source?: string;
      canSaveCredentials?: boolean;
    }>('/api/gmail/oauth/configure', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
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
  testImapConnection: (payload: { email: string; appPassword: string; host?: string; port?: number; folder?: string }) =>
    request<{ ok: boolean; host: string; folder: string; totalMessages: number }>('/api/local-mail/imap/test', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  startImapSync: (payload: {
    email: string;
    appPassword: string;
    host?: string;
    port?: number;
    folder?: string;
    sinceDate?: string;
    maxMessages?: number;
  }) =>
    request<{
      status: string;
      email: string;
      host: string;
      total: number;
      downloaded: number;
      skipped: number;
      errors: number;
      targetPath: string;
      error?: string | null;
    }>('/api/local-mail/imap/sync', { method: 'POST', body: JSON.stringify(payload) }),
  getImapProgress: () =>
    request<{
      status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
      email: string;
      host: string;
      total: number;
      downloaded: number;
      skipped: number;
      errors: number;
      targetPath: string;
      error?: string | null;
    }>('/api/local-mail/imap/progress'),
  stopImapSync: () => request<Record<string, unknown>>('/api/local-mail/imap/stop', { method: 'POST' }),
  getDocuments: (params?: { status?: string; product?: string; bank?: string; q?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.status) qs.set('status', params.status);
    if (params?.product) qs.set('product', params.product);
    if (params?.bank) qs.set('bank', params.bank);
    if (params?.q) qs.set('q', params.q);
    if (params?.limit) qs.set('limit', String(params.limit));
    const suffix = qs.toString() ? `?${qs.toString()}` : '';
    return request<DocumentRow[]>(`/api/documents${suffix}`);
  },
  getLockedDocuments: () => request<LockedDocumentRow[]>('/api/documents/locked'),
  refreshLockedHints: () => request<{ updatedDocuments: number }>('/api/documents/refresh-hints', { method: 'POST' }),
  unlockLockedDocument: (id: number, password: string) =>
    request<{
      unlocked: boolean;
      documentId: number;
      transactionsInserted: number;
      holdingsInserted: number;
      siblingUnlocked?: number;
      savedToVault?: boolean;
    }>(
      `/api/documents/${id}/unlock`,
      { method: 'POST', body: JSON.stringify({ password }) }
    ),
  getDocumentSummary: () => request<DocumentSummary>('/api/documents/summary'),
  startAnalysis: () => request<AnalyzeResult>('/api/documents/analyze', { method: 'POST' }),
  autoUnlockDocuments: (bank?: string) =>
    request<{ jobId: number; status: string; totalFiles: number; mode?: string }>('/api/documents/auto-unlock', {
      method: 'POST',
      body: JSON.stringify(bank && bank !== 'ALL' ? { bank } : {}),
    }),
  stopAnalysis: () =>
    request<{ stopped: boolean; status: string }>('/api/documents/analysis-stop', {
      method: 'POST',
    }),
  getAnalysisStatus: () => request<AnalysisStatus>('/api/documents/analysis-status'),
  importLocalPdf: async (file: File, bankName: string, productName: string, periodYm: string) => {
    const formData = new FormData();
    formData.append('file', file);
    formData.append('bankName', bankName);
    formData.append('productName', productName);
    formData.append('periodYm', periodYm);
    const res = await fetch(resolveUrl('/api/documents/import'), { method: 'POST', credentials: 'include', headers: secureHeaders(), body: formData });
    if (!res.ok) throw new Error(await res.text());
    return res.json() as Promise<{ documentId: number; status: string; transactionsInserted: number; holdingsInserted: number }>;
  },
  bulkUploadDocuments: async (
    files: File[],
    opts: { bankName: string; productName: string; periodYm?: string; password?: string; sendEmail: boolean }
  ) => {
    const formData = new FormData();
    files.forEach((f) => formData.append('files', f));
    formData.append('bankName', opts.bankName || 'General');
    formData.append('productName', opts.productName || 'FD');
    if (opts.periodYm) formData.append('periodYm', opts.periodYm);
    if (opts.password) formData.append('password', opts.password);
    formData.append('sendEmail', String(opts.sendEmail));
    const res = await fetch(resolveUrl('/api/documents/bulk-upload'), {
      method: 'POST',
      credentials: 'include',
      headers: secureHeaders(),
      body: formData,
    });
    if (!res.ok) {
      const text = await res.text();
      try {
        throw new Error(JSON.parse(text).error || text);
      } catch {
        throw new Error(text || `HTTP ${res.status}`);
      }
    }
    return res.json() as Promise<{
      total: number;
      unlockedCount: number;
      lockedCount: number;
      duplicateCount: number;
      errorCount: number;
      transactionsInserted: number;
      holdingsInserted: number;
      results: Array<{
        fileName: string;
        documentId?: number;
        status: string;
        transactionsInserted?: number;
        holdingsInserted?: number;
        message: string;
      }>;
      email: {
        sent: boolean;
        queued?: boolean;
        channel: string;
        message: string;
      };
    }>;
  },
  getVaultSecrets: () => request<VaultSecretLabel[]>('/api/vault/secrets'),
  getVaultReadiness: () => request<import('../types/finance').VaultReadiness>('/api/vault/readiness'),
  getPendingUnlocks: () => request<PendingUnlockGroup[]>('/api/vault/pending-unlocks'),
  revealVaultSecret: (id: number) =>
    request<{ id: number; label: string; bank_name?: string; product_name?: string; fields: Record<string, string> }>(
      `/api/vault/secrets/${id}/reveal`
    ),
  getDetectedCards: () => request<DetectedCard[]>('/api/vault/detected-cards'),
  getDetectedBanks: () => request<import('../types/finance').DetectedBank[]>('/api/vault/detected-banks'),
  scanVaultFromMail: () =>
    request<{
      pdfsSyncedToVaultDb: number;
      cardsDiscovered: number;
      cardsReconciled: number;
      banksDiscovered: number;
      banksReconciled: number;
      repairedCardNames: number;
      cleanedFalsePositives: number;
      vaultUnlocked: boolean;
    }>('/api/vault/scan-from-mail', { method: 'POST' }),
  mergeVaultSecret: (payload: { label: string; bankName: string; productName: string; patch: Record<string, unknown> }) =>
    request<{ saved: boolean; label: string }>('/api/vault/secrets/merge', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  getVaultDocuments: (status?: string, limit = 500) => {
    const qs = new URLSearchParams();
    if (status) qs.set('status', status);
    qs.set('limit', String(limit));
    return request<import('../types/finance').VaultDocumentRow[]>(`/api/vault/documents?${qs.toString()}`);
  },
  getVaultDocumentsSummary: () =>
    request<{ totals: { total: number; parsed: number; needs_password: number }; breakdown: Array<Record<string, unknown>>; dbPath?: string }>(
      '/api/vault/documents/summary'
    ),
  syncVaultDocuments: () => request<{ synced: number }>('/api/vault/documents/sync', { method: 'POST' }),
  getMailSummary: () =>
    request<{ total: number; byBank: Array<{ bank_name: string; count: number }>; byCategory: Array<{ category: string; count: number }> }>(
      '/api/mail/summary'
    ),
  getSyncedEmails: (params?: { search?: string; bank?: string; category?: string; limit?: number }) => {
    const qs = new URLSearchParams();
    if (params?.search) qs.set('search', params.search);
    if (params?.bank) qs.set('bank', params.bank);
    if (params?.category) qs.set('category', params.category);
    qs.set('limit', String(params?.limit ?? 200));
    return request<import('../types/finance').SyncedEmailRow[]>(`/api/mail/emails?${qs.toString()}`);
  },
  askBudgetAssistant: (monthKey: string, question?: string) =>
    request<import('../types/finance').BudgetAssistantResponse & { provider?: string }>('/api/budget/assistant', {
      method: 'POST',
      body: JSON.stringify({ monthKey, question: question ?? '' }),
    }),
  getBudgetDeepInsights: (month?: string) =>
    request<BudgetDeepInsights>(
      month ? `/api/budget/deep-insights?month=${encodeURIComponent(month)}` : '/api/budget/deep-insights'
    ),
  runBudgetAiCoach: (monthKey: string) =>
    request<BudgetDeepInsights>('/api/budget/deep-insights/ai-refine', {
      method: 'POST',
      body: JSON.stringify({ monthKey }),
    }),
  stopBudgetAiCoach: () =>
    request<{ stopped: boolean }>('/api/budget/deep-insights/stop', { method: 'POST' }),
  saveVaultSecret: (payload: { label: string; bankName: string; productName: string; secretJson: string }) =>
    request<{ saved: boolean; label: string }>('/api/vault/secrets', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  deleteVaultSecret: (id: number) => request<void>(`/api/vault/secrets/${id}`, { method: 'DELETE' }),
  exportEncryptedVault: () => request<Record<string, unknown>>('/api/companion/export-vault'),

  // Encrypted Multi-Device Companion Sync (Wi-Fi AES-256-GCM)
  getCompanionSettings: () =>
    request<{
      enabled: boolean;
      lanPort: number;
      lanIp: string;
      running: boolean;
      protocol: string;
      bindError?: string;
    }>('/api/companion/settings'),
  updateCompanionSettings: (payload: { enabled?: boolean; lanPort?: number }) =>
    request<{
      enabled: boolean;
      lanPort: number;
      lanIp: string;
      running: boolean;
      protocol: string;
      bindError?: string;
    }>('/api/companion/settings', { method: 'PUT', body: JSON.stringify(payload) }),
  createPairingSession: () =>
    request<{
      protocol: string;
      pairingCode: string;
      lanIp: string;
      syncPort: number;
      expiresAt: string;
      expiresInSeconds: number;
      username: string;
      email: string;
      displayName: string;
      lanEnabled: boolean;
    }>('/api/companion/pairing-session', { method: 'POST' }),
  listPairedDevices: () =>
    request<{
      enabled?: boolean;
      lanIp: string;
      syncPort: number;
      devices: Array<{
        id: number;
        device_id: string;
        device_name: string;
        platform: string;
        paired_at: string;
        last_synced_at?: string | null;
      }>;
    }>('/api/companion/devices'),
  revokePairedDevice: (id: number) =>
    request<{ revoked: boolean }>(`/api/companion/devices/${id}`, { method: 'DELETE' }),

  // OS-aware MailCraft backend bridge & DB-Only Storage Retention
  getMailCraftStatus: () => request<import('../types/finance').MailCraftStatus>('/api/mailcraft/status'),
  installMailCraft: (target: 'app' | 'cli' = 'app') =>
    request<import('../types/finance').MailCraftInstallState>('/api/mailcraft/install', {
      method: 'POST',
      body: JSON.stringify({ target }),
    }),
  getMailCraftInstallStatus: () =>
    request<import('../types/finance').MailCraftInstallState>('/api/mailcraft/install/status'),
  openMailCraft: () =>
    request<{ launched: boolean; osLabel: string; appPath: string; version?: string | null }>('/api/mailcraft/open', {
      method: 'POST',
    }),
  syncMailCraft: (payload?: { afterDate?: string; maxMessages?: number; focusScope?: string }) =>
    request<Record<string, unknown>>('/api/mailcraft/sync', {
      method: 'POST',
      body: JSON.stringify(payload ?? {}),
    }),
  getStorageStats: () => request<import('../types/finance').StorageStats>('/api/storage/stats'),
  updateRetentionMode: (retentionMode: import('../types/finance').RetentionMode) =>
    request<{ retentionMode: import('../types/finance').RetentionMode }>('/api/storage/retention', {
      method: 'PUT',
      body: JSON.stringify({ retentionMode }),
    }),
  runStorageCleanup: (retentionMode?: import('../types/finance').RetentionMode) =>
    request<{ retentionMode: string; deletedPdfFiles: number; prunedRawJsonRows: number; prunedArchivedEmails: number }>(
      '/api/storage/cleanup',
      { method: 'POST', body: JSON.stringify(retentionMode ? { retentionMode } : {}) }
    ),

  // Personal Budget Tracker
  getBudgetSummary: (month?: string) =>
    request<import('../types/finance').BudgetSummary>(
      month ? `/api/budget/summary?month=${encodeURIComponent(month)}` : '/api/budget/summary'
    ),
  getBudgetMonth: (monthKey: string) =>
    request<import('../types/finance').BudgetPlan>(`/api/budget/month/${encodeURIComponent(monthKey)}`),
  getAllBudgets: () => request<import('../types/finance').BudgetPlan[]>('/api/budget/all'),
  saveBudget: (payload: {
    monthKey: string;
    monthlyIncome: number;
    needsPct: number;
    wantsPct: number;
    investmentsPct: number;
    needsSpent?: number;
    wantsSpent?: number;
    investmentsSpent?: number;
    userVerified?: boolean;
    source?: string;
    notes?: string;
    lineItems?: import('../types/finance').BudgetLineItem[];
  }) =>
    request<import('../types/finance').BudgetPlan>('/api/budget/save', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  syncBudgetFromMail: (monthKey: string) =>
    request<import('../types/finance').BudgetPlan>(`/api/budget/month/${encodeURIComponent(monthKey)}/sync-from-mail`, {
      method: 'POST',
    }),
  autoSyncSalaryBudgets: () =>
    request<{ syncedMonths: number; skippedVerified: number; checkedMonths: number }>('/api/budget/auto-sync-salaries', {
      method: 'POST',
    }),
  recategorizeTransactions: () =>
    request<{ recategorized: number; investmentsCategorized?: number; remainingUncategorized: number }>('/api/budget/recategorize-transactions', {
      method: 'POST',
    }),
  getOllamaCategorizerHealth: () =>
    request<{
      connected: boolean;
      loopbackOnly: boolean;
      availableModels: string[];
      selectedModel?: string;
      error?: string;
    }>('/api/budget/ai-categorize/health'),
  getOllamaCategorizerStatus: () =>
    request<{
      status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
      connectionVerified: boolean;
      model?: string;
      totalUncatStart?: number;
      rulesUpdated?: number;
      merchantsTotal: number;
      merchantsProcessed: number;
      actionableTxnsTotal?: number;
      txnsProcessed?: number;
      batchesTotal: number;
      batchesDone: number;
      progressPct?: number;
      txnsUpdated: number;
      skippedNoise: number;
      skippedUncertain?: number;
      failedBatches: number;
      currentMerchant?: string;
      currentStage?: string;
      elapsedSec?: number;
      recentMappings: Array<{ merchant: string; category: string; txns: number }>;
      error?: string | null;
    }>('/api/budget/ai-categorize/status'),
  startOllamaCategorize: (model?: string, maxMerchants = 0) =>
    request<Record<string, unknown>>('/api/budget/ai-categorize/start', {
      method: 'POST',
      body: JSON.stringify({ model, maxMerchants }),
    }),
  stopOllamaCategorize: () =>
    request<Record<string, unknown>>('/api/budget/ai-categorize/stop', { method: 'POST' }),
  deleteBudget: (id: number) => request<void>(`/api/budget/${id}`, { method: 'DELETE' }),

  // Gold Inventory Tracker
  getGoldHoldings: () => request<import('../types/finance').GoldHolding[]>('/api/gold'),
  getGoldSummary: () => request<import('../types/finance').GoldSummary>('/api/gold/summary'),
  createGoldHolding: (payload: Record<string, unknown>) =>
    request<import('../types/finance').GoldHolding>('/api/gold', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  updateGoldHolding: (id: number, payload: Record<string, unknown>) =>
    request<import('../types/finance').GoldHolding>(`/api/gold/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload),
    }),
  verifyGoldHolding: (id: number) =>
    request<import('../types/finance').GoldHolding>(`/api/gold/${id}/verify`, { method: 'POST' }),
  deleteGoldHolding: (id: number) => request<void>(`/api/gold/${id}`, { method: 'DELETE' }),
  detectGoldFromMail: (ownerName?: string) =>
    request<{
      scannedEmails: number;
      newlyDetected: number;
      alreadyImported: number;
      skippedPromotions: number;
      sipConsolidatedGroups?: number;
    }>(
      `/api/gold/detect-from-mail${ownerName ? `?ownerName=${encodeURIComponent(ownerName)}` : ''}`,
      { method: 'POST' }
    ),
  getGoldPrices: () => request<import('../types/finance').GoldPriceSnapshot>('/api/gold/current-prices'),
  refreshGoldPrices: () =>
    request<import('../types/finance').GoldPriceSnapshot>('/api/gold/current-prices/refresh', { method: 'POST' }),
  saveManualGoldPrices: (rates: Record<string, number>) =>
    request<import('../types/finance').GoldPriceSnapshot>('/api/gold/current-prices/manual', {
      method: 'POST',
      body: JSON.stringify(rates),
    }),
  getGoldPriceHistory: (days = 30) =>
    request<import('../types/finance').GoldPriceHistory>(`/api/gold/price-history?days=${days}`),
  getGoldAnalytics: () => request<import('../types/finance').GoldAnalytics>('/api/gold/analytics'),
  getGoldDuplicates: () => request<import('../types/finance').GoldDuplicatePair[]>('/api/gold/duplicates'),
  resolveGoldDuplicate: (keepId: number, removeId: number) =>
    request<{ keptId: number; removedId: number }>('/api/gold/duplicates/resolve', {
      method: 'POST',
      body: JSON.stringify({ keepId, removeId }),
    }),
  getGoldSkills: () => request<import('../types/finance').GoldSkillPack>('/api/gold/skills'),
  analyzeGoldPdf: async (file: File, opts?: { password?: string; ownerName?: string; geminiApiKey?: string }) => {
    const fd = new FormData();
    fd.append('file', file);
    if (opts?.password) fd.append('password', opts.password);
    if (opts?.ownerName) fd.append('ownerName', opts.ownerName);
    const headers: Record<string, string> = {};
    if (opts?.geminiApiKey) headers['X-Gemini-Api-Key'] = opts.geminiApiKey;
    const res = await fetch(resolveUrl('/api/gold/ai-analyze-pdf'), { method: 'POST', credentials: 'include', headers: secureHeaders(headers), body: fd });
    if (!res.ok) {
      const txt = await res.text();
      try { throw new Error(JSON.parse(txt).error || txt); } catch { throw new Error(txt || `HTTP ${res.status}`); }
    }
    return res.json() as Promise<import('../types/finance').GoldPdfAnalysisResult>;
  },
  auditGoldJson: (json: string, ownerName?: string) =>
    request<{ success: boolean; rows: Array<Record<string, unknown>>; blockingErrors: string[]; warnings: string[] }>(
      '/api/gold/ai-audit-json',
      { method: 'POST', body: JSON.stringify({ json, ownerName: ownerName ?? '' }) }
    ),
  generateGoldExcelBlob: async (json: string, ownerName?: string) => {
    const res = await fetch(resolveUrl('/api/gold/ai-generate-excel'), {
      method: 'POST',
      credentials: 'include',
      headers: secureHeaders({ 'Content-Type': 'application/json' }),
      body: JSON.stringify({ json, ownerName: ownerName ?? '' }),
    });
    if (!res.ok) {
      const txt = await res.text();
      try { throw new Error(JSON.parse(txt).error || txt); } catch { throw new Error(txt || `HTTP ${res.status}`); }
    }
    return res.blob();
  },

  // Holdings Review Prompts & Smart Popups
  getHoldingReviewPrompts: () =>
    request<import('../types/finance').HoldingReviewPrompt[]>('/api/holdings/review-prompts'),
  resolveHoldingReview: (
    id: number,
    payload: {
      action: 'KEEP_PREVIOUS' | 'APPLY_MAIL' | 'SAVE';
      currentValue?: number | null;
      investedValue?: number | null;
      interestRate?: number | null;
      maturityDate?: string | null;
    }
  ) =>
    request<import('../types/finance').Holding>(`/api/holdings/${id}/resolve-review`, {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // Loans & Liabilities
  getLoans: () => request<import('../types/finance').LoanRecord[]>('/api/loans'),
  getLoanSummary: () => request<import('../types/finance').LoanSummary>('/api/loans/summary'),
  detectLoansFromMail: () =>
    request<{
      scannedEmails: number;
      skippedPromotions: number;
      loansDetectedOrUpdated: number;
      iciciStatementEmis?: number;
      selfUpdatesApplied: number;
    }>('/api/loans/detect-from-mail', { method: 'POST' }),
  listLoanDocuments: (loanId: number) =>
    request<import('../types/finance').LoanDocumentRow[]>(`/api/loans/${loanId}/documents`),
  attachLoanDocument: async (loanId: number, file: File, opts?: { password?: string; label?: string }) => {
    const fd = new FormData();
    fd.append('file', file);
    if (opts?.password) fd.append('password', opts.password);
    if (opts?.label) fd.append('label', opts.label);
    const res = await fetch(resolveUrl(`/api/loans/${loanId}/documents`), {
      method: 'POST',
      credentials: 'include',
      headers: secureHeaders(),
      body: fd,
    });
    if (!res.ok) {
      const txt = await res.text();
      try { throw new Error(JSON.parse(txt).error || txt); } catch { throw new Error(txt || `HTTP ${res.status}`); }
    }
    return res.json() as Promise<{
      documentId: number;
      status: string;
      message: string;
      documents: import('../types/finance').LoanDocumentRow[];
    }>;
  },
  detachLoanDocument: (loanId: number, docId: number) =>
    request<void>(`/api/loans/${loanId}/documents/${docId}`, { method: 'DELETE' }),
  calculateLoanSavings: (
    loanId: number,
    scenario: { extraMonthly?: number; extraAnnual?: number; lumpSum?: number; penaltyPct?: number }
  ) =>
    request<Record<string, unknown>>(`/api/loans/${loanId}/calculator`, {
      method: 'POST',
      body: JSON.stringify(scenario),
    }),
  analyzeLoanWithAi: (
    loanId: number,
    scenario: { extraMonthly?: number; extraAnnual?: number; lumpSum?: number; penaltyPct?: number }
  ) =>
    request<{
      provider: string;
      ollamaAvailable: boolean;
      snippetsScanned: number;
      documentAudit: Array<{ severity: string; title: string; detail: string }>;
      calculator: Record<string, unknown>;
      analysis: {
        verdict: string;
        bestStrategy: string;
        clauseFindings: Array<{ severity: string; title: string; detail: string }>;
        closureAdvice: string;
        nextSteps: string[];
      };
    }>(`/api/loans/${loanId}/ai-analysis`, {
      method: 'POST',
      body: JSON.stringify(scenario),
    }),
  fetchDocumentPdfBlob: async (docId: number): Promise<
    | { ok: true; blob: Blob }
    | { ok: false; locked: boolean; passwordHint?: string; error: string }
  > => {
    const res = await fetch(resolveUrl(`/api/documents/${docId}/view`), {
      credentials: 'include',
      headers: secureHeaders(),
    });
    if (res.ok) {
      const raw = await res.blob();
      const blob = raw.type === 'application/pdf' ? raw : new Blob([raw], { type: 'application/pdf' });
      return { ok: true, blob };
    }
    let body: { locked?: boolean; passwordHint?: string; error?: string } = {};
    try { body = await res.json(); } catch { /* ignore */ }
    return {
      ok: false,
      locked: res.status === 423 || Boolean(body.locked),
      passwordHint: body.passwordHint,
      error: body.error || `Unable to load PDF (HTTP ${res.status})`,
    };
  },
  createLoan: (payload: import('../types/finance').LoanInput) =>
    request<import('../types/finance').LoanRecord>('/api/loans', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  updateLoan: (id: number, payload: import('../types/finance').LoanInput) =>
    request<import('../types/finance').LoanRecord>(`/api/loans/${id}`, {
      method: 'PUT',
      body: JSON.stringify(payload),
    }),
  verifyLoan: (id: number) =>
    request<import('../types/finance').LoanRecord>(`/api/loans/${id}/verify`, { method: 'POST' }),
  deleteLoan: (id: number) => request<void>(`/api/loans/${id}`, { method: 'DELETE' }),

  // MailCraft / Self-Update Email Sync
  getSelfMailConfig: () => request<import('../types/finance').SelfMailConfigStatus>('/api/mailcraft/self-mail/config'),
  saveSelfMailConfig: (payload: {
    smtpHost: string;
    smtpPort: number;
    smtpUser: string;
    smtpPassword?: string;
    recipientEmail?: string;
  }) =>
    request<import('../types/finance').SelfMailConfigStatus>('/api/mailcraft/self-mail/config', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),
  clearSelfMailConfig: () => request<void>('/api/mailcraft/self-mail/config', { method: 'DELETE' }),
  testSelfMailConfig: () =>
    request<import('../types/finance').SelfMailSendResult>('/api/mailcraft/self-mail/test', { method: 'POST' }),
  sendSelfUpdateMail: (payload: { entity: 'LOAN' | 'HOLDING'; entityId?: number; data?: Record<string, unknown> }) =>
    request<import('../types/finance').SelfMailSendResult>('/api/mailcraft/send-self-update', {
      method: 'POST',
      body: JSON.stringify(payload),
    }),

  // Reports & Excel (User Account -> Reports)
  uploadReportExcel: async (
    kind: 'gold' | 'budget' | 'assets',
    file: File,
    opts?: { mode?: 'preview' | 'commit'; duplicatePolicy?: 'upgrade_mail' | 'remove_and_add' | 'skip_duplicates' | 'add_new' }
  ) => {
    const formData = new FormData();
    formData.append('file', file);
    const qs = new URLSearchParams();
    if (kind === 'gold' && opts?.mode) qs.set('mode', opts.mode);
    if (kind === 'gold' && opts?.duplicatePolicy) qs.set('duplicatePolicy', opts.duplicatePolicy);
    const url = `/api/reports/import/${kind}${qs.toString() ? `?${qs.toString()}` : ''}`;
    const res = await fetch(resolveUrl(url), { method: 'POST', credentials: 'include', headers: secureHeaders(), body: formData });
    if (!res.ok) {
      const text = await res.text();
      try {
        const parsed = JSON.parse(text);
        throw new Error(parsed.error || text);
      } catch {
        throw new Error(text || `HTTP ${res.status}`);
      }
    }
    return res.json() as Promise<import('../types/finance').ReportImportResult>;
  },
  downloadReportFile: async (url: string, fallbackName: string) => {
    const res = await fetch(resolveUrl(url), { credentials: 'include', headers: secureHeaders() });
    if (!res.ok) throw new Error(`Download failed (HTTP ${res.status})`);
    const blob = await res.blob();
    const cd = res.headers.get('content-disposition');
    let filename = fallbackName;
    if (cd) {
      const m = cd.match(/filename="?([^"]+)"?/i);
      if (m && m[1]) filename = m[1];
    }
    const objUrl = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = objUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(objUrl);
    return filename;
  },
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

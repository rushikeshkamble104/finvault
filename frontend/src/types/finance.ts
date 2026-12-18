export type NavSection = 'portfolio' | 'holdings' | 'trends' | 'agent';

export type AssetType = 'BANK' | 'FD' | 'RD' | 'STOCK' | 'MF';

export interface Holding {
  id: number;
  assetType: AssetType;
  institution: string;
  name: string;
  accountRef?: string | null;
  currentValue: number;
  investedValue: number;
  interestRate?: number | null;
  maturityDate?: string | null;
  source: 'CAS_PDF' | 'BANK_PDF' | 'MANUAL';
}

export interface HoldingInput {
  assetType: AssetType;
  institution: string;
  name: string;
  accountRef?: string;
  currentValue: number;
  investedValue?: number;
  interestRate?: number | null;
  maturityDate?: string | null;
}

export interface PortfolioSummary {
  netWorth: number;
  totalInvested: number;
  allocation: Array<{
    asset_type: AssetType;
    count: number;
    current_value: number;
    invested_value: number;
  }>;
  cashflow: {
    cashflow_month?: string;
    is_current_month?: boolean;
    monthly_income: number;
    monthly_spend: number;
    total_transactions: number;
  };
  creditUtilization: {
    total_limit: number;
    total_due: number;
    latest_period?: string | null;
    fy_label?: string;
    fy_cycles?: number;
    fy_total_due?: number;
    fy_total_limit?: number;
    fy_utilization_pct?: number;
    fy_peak_pct?: number;
  };
}

export interface TrendsOverview {
  monthly: Array<{ month: string; income: number; spend: number }>;
  yearly: Array<{ year: number; income: number; spend: number }>;
  categories: Array<{ category: string; total_spend: number }>;
  creditUtilizationHistory: Array<{
    period_ym: string;
    bank_name: string;
    card_name: string;
    credit_limit: number;
    statement_due: number;
    utilization_pct: number;
  }>;
  bySourceMonthly?: Array<{
    month: string;
    source_label: string;
    bank_name: string;
    product_name: string;
    is_credit_card: boolean;
    income: number;
    spend: number;
  }>;
  cardsAndAccounts?: Array<{
    bank_name: string;
    product_name: string;
    source_label: string;
    is_credit_card: boolean;
    txn_count: number;
    total_income: number;
    total_spend: number;
    latest_due: number;
    credit_limit: number;
    latest_period?: string | null;
    utilization_pct: number;
  }>;
  filterOptions?: {
    banks: string[];
    cards: Array<{
      bank_name: string;
      product_name: string;
      source_label: string;
      is_credit_card: boolean;
    }>;
    years: string[];
    months: string[];
  };
}

export interface SystemHealth {
  status: string;
  service: string;
  storageRoot: string;
  ollamaModel: string;
  components: {
    postgres: { status: string; error?: string };
    worker: { status: string; url?: string; error?: string };
    vaultService?: { status: string; url?: string; error?: string };
    ollama: { status: string; url?: string; error?: string };
    vault: { initialized: boolean; unlocked: boolean };
  };
}

export interface TransactionRow {
  id: number;
  txn_date: string;
  merchant: string;
  description?: string | null;
  amount: number;
  txn_type: 'DEBIT' | 'CREDIT';
  category: string;
  source: 'PDF' | 'EMAIL_BODY' | 'MANUAL';
  bank_name?: string | null;
  product_name?: string | null;
  source_label?: string | null;
}

export interface GmailAccountRow {
  id: number;
  email: string;
  last_synced_at?: string | null;
  last_message_id?: string | null;
  sync_status: string;
}

export interface LocalMailboxCandidate {
  path: string;
  kind: string;
  name: string;
  importable: boolean;
  note: string;
}

export interface DocumentRow {
  id: number;
  bank_name: string;
  product_name: string;
  period_ym: string;
  file_path_locked?: string | null;
  file_path_unlocked?: string | null;
  sha256_hash: string;
  status: string;
  created_at: string;
}

export interface DocumentSummary {
  totals: {
    total: number;
    parsed: number;
    needs_password: number;
  };
  breakdown: Array<{
    bank_name: string;
    product_name: string;
    status: string;
    count: number;
  }>;
}

export interface AnalyzeResult {
  newlyUnlocked: number;
  stillNeedsPassword: number;
  documentsReparsed: number;
  transactionsInserted: number;
  holdingsInserted: number;
}

export interface VaultSecretLabel {
  id: number;
  label: string;
  bank_name?: string | null;
  product_name?: string | null;
  summary?: {
    hasName?: boolean;
    fullName?: string;
    hasDob?: boolean;
    dobMasked?: string;
    hasPan?: boolean;
    panMasked?: string;
    hasMobile?: boolean;
    mobileMasked?: string;
    cardLast4?: string;
    cardName?: string;
    hasFullCard?: boolean;
    accountLast4?: string;
    hasAccountNumber?: boolean;
    hasCustomerId?: boolean;
    hasCustomPassword?: boolean;
  };
}

export interface VaultReadiness {
  initialized: boolean;
  unlocked: boolean;
  ready: boolean;
  hasName?: boolean;
  firstName?: string;
  fullName?: string;
  hasDob?: boolean;
  dobMasked?: string;
  hasPan?: boolean;
  panMasked?: string;
  hasMobile?: boolean;
  mobileMasked?: string;
  missingFields: string[];
}

export interface DetectedCard {
  issuer: string;
  last4: string;
  cardName?: string;
  secretId?: number;
  periodYm?: string;
  creditLimit?: number;
  statementDue?: number;
  utilizationPct?: number;
  autoSaved?: boolean;
  source?: string;
}

export interface AskedField {
  key: string;
  label: string;
  reason: string;
  suggestedTarget: 'CARD' | 'BANK' | 'IDENTITY';
  required?: boolean;
  inVault: boolean;
  hasBankOverride?: boolean;
  currentMasked?: string;
}

export interface PendingUnlockGroup {
  bank_name: string;
  product_name: string;
  issuerName: string;
  cardOrAccountName: string;
  last4?: string | null;
  targetSection: 'CARD' | 'BANK';
  lockedCount: number;
  periods: string[];
  sampleHint: string;
  askedFields: AskedField[];
  note: string;
}

export interface VaultPendingRequest {
  targetSection: 'CARD' | 'BANK';
  bankName: string;
  last4?: string | null;
  askedFields: AskedField[];
  note: string;
}

export interface LockedDocumentRow {
  id: number;
  bank_name: string;
  product_name: string;
  period_ym: string;
  file_path_locked?: string | null;
  source_subject?: string | null;
  email_sender?: string | null;
  password_hint: string;
  issuerName?: string;
  cardOrAccountName?: string;
  last4?: string | null;
  targetSection?: 'CARD' | 'BANK';
  askedFields?: AskedField[];
  vaultNote?: string;
  vaultUnlocked?: boolean;
  vaultCardNumber?: string | null;
  vaultCustomerId?: string | null;
  vaultCustomPassword?: string | null;
  created_at: string;
}

export interface AnalysisStatus {
  id?: number;
  status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'FAILED';
  current_step?: string;
  total_files?: number;
  processed_files?: number;
  newly_unlocked?: number;
  still_locked?: number;
  txns_inserted?: number;
  logs_text: string;
}

export interface SyncJobRow {
  id: number;
  email: string;
  sync_mode: string;
  status: 'RUNNING' | 'COMPLETED' | 'FAILED';
  current_stage?: string | null;
  last_item?: string | null;
  messages_scanned: number;
  pdfs_saved: number;
  emails_parsed: number;
  txns_inserted: number;
  error_message?: string | null;
  started_at: string;
  finished_at?: string | null;
}

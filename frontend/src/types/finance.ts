export type NavSection =
  | 'portfolio'
  | 'holdings'
  | 'budget'
  | 'gold'
  | 'loans'
  | 'trends'
  | 'vault'
  | 'sync'
  | 'agent'
  | 'reports'
  | 'settings';

export type BudgetBucket = 'NEEDS' | 'WANTS' | 'INVESTMENTS';

export interface BudgetLineItem {
  id?: number;
  bucket: BudgetBucket;
  itemKey: string;
  label: string;
  plannedAmount: number;
  actualAmount: number;
  paid: boolean;
  detectedFromMail: boolean;
  userVerified: boolean;
  matchedTxnCount: number;
  sourceNote?: string | null;
}

export interface BudgetPlan {
  id: number | null;
  monthKey: string;
  saved: boolean;
  monthlyIncome: number;
  needsPct: number;
  wantsPct: number;
  investmentsPct: number;
  needsTarget: number;
  wantsTarget: number;
  investmentsTarget: number;
  needsSpent: number;
  wantsSpent: number;
  investmentsSpent: number;
  detectedIncome: number;
  detectedNeeds: number;
  detectedWants: number;
  detectedUncategorized?: number;
  detectedInvestments: number;
  categorizedCoveragePct?: number;
  staleWantsOverrideIgnored?: boolean;
  totalExpenses: number;
  totalOutflow: number;
  cashBalance: number;
  percentageSpent: number;
  savingsRate: number;
  userVerified: boolean;
  source: 'MAIL_AUTO' | 'MANUAL' | 'EXCEL' | 'HYBRID';
  notes?: string | null;
  updatedAt?: string | null;
  lineItems: BudgetLineItem[];
}

export interface SalaryCheckEntry {
  monthKey: string;
  checkDate: string;
  detected: boolean;
  salaryAmount?: number | null;
  salaryDate?: string | null;
  merchant?: string | null;
  source?: string | null;
  matchReason?: 'SALARY_MAIL' | 'MONTH_END_CREDIT' | null;
  status: 'CREDITED' | 'PENDING_MONTH_END' | 'NOT_DETECTED';
  expectedSalary?: number | null;
  varianceVsAvg?: number | null;
  hasPlan?: boolean;
}

export interface BudgetCategoryRow {
  category: string;
  txn_count: number;
  total: number;
}

export interface BudgetMonthlyHistoryRow {
  monthKey: string;
  salary: number;
  income: number;
  needs: number;
  wants: number;
  investments: number;
  expenses: number;
  outflow: number;
  savings: number;
}

export interface DetectedRecurringBudgetItem {
  category: string;
  label: string;
  txn_count: number;
  amount: number;
  bucket: 'NEEDS' | 'WANTS' | 'INVESTMENTS';
}

export interface BudgetSummary {
  currentBudget: BudgetPlan & { cardPaymentsAndTransfers?: number };
  allBudgets: BudgetPlan[];
  availableMonths: Array<{ month_key: string; txn_count: number; has_plan: boolean }>;
  salaryCheck?: SalaryCheckEntry;
  salaryHistory?: SalaryCheckEntry[];
  avgSalary?: number;
  latestSalary?: SalaryCheckEntry | null;
  categoryBreakdown?: BudgetCategoryRow[];
  detectedRecurring?: DetectedRecurringBudgetItem[];
  monthlyHistory?: BudgetMonthlyHistoryRow[];
  holdingsSnapshot: {
    bank: number;
    fd: number;
    rd: number;
    stocks: number;
    mutualFunds: number;
    total: number;
  };
  uncategorizedTxnCount: number;
  insights: string[];
}

export interface GoldHolding {
  id: number;
  personName: string;
  purchaseDate: string;
  purchaseWeightGrams: number;
  purchasePricePerGram?: number | null;
  purchaseLocation?: string | null;
  purity: string;
  goldType?: string | null;
  transactionType: 'BUY' | 'SELL';
  itemDescription?: string | null;
  receiptNumber?: string | null;
  sellerGstin?: string | null;
  grossWeightGrams?: number | null;
  makingCharges?: number | null;
  gstAmount?: number | null;
  invoiceTotal?: number | null;
  receiptDetailsJson?: string | null;
  sourcePageNumber?: number | null;
  sourceLineNumber?: number | null;
  purchaseAmount?: number | null;
  currentGoldRate?: number | null;
  currentValue?: number | null;
  profitLoss?: number | null;
  profitLossPercentage?: number | null;
  valuationError?: string | null;
  profitLossError?: string | null;
  entryMethod: string;
  source: 'MANUAL' | 'EXCEL' | 'MAIL_EMAIL' | 'MAIL_PDF';
  sourceEmailId?: number | null;
  userVerified: boolean;
  notes?: string | null;
}

export interface GoldPriceSnapshot {
  available: boolean;
  rates: Record<string, number>;
  source?: string | null;
  sourceUpdatedAt?: string | null;
  fetchedAt?: string | null;
  lastCheckedAt?: string | null;
  stale: boolean;
  message?: string | null;
  fetchError?: string | null;
}

export interface GoldSummary {
  holdingsCount: number;
  unverifiedCount: number;
  boughtWeightGrams: number;
  soldWeightGrams: number;
  netWeightGrams: number;
  goldOnlyCostBasis: number;
  sellProceeds: number;
  matchedSellProceeds?: number;
  allInOutlay: number;
  totalMakingCharges: number;
  totalGst: number;
  currentValue?: number | null;
  profitLoss?: number | null;
  profitLossPercentage?: number | null;
  allInProfitLoss?: number | null;
  completeValuation: boolean;
  completeCostBasis: boolean;
  purityBreakdown: Array<{ purity: string; netGrams: number; currentValue: number }>;
  ratesSnapshot: GoldPriceSnapshot;
}

export interface GoldAnalytics {
  available: boolean;
  message?: string;
  currentPrice?: number;
  observations?: number;
  buyScore?: number;
  sellScore?: number;
  buyLabel?: string;
  sellLabel?: string;
  ma7?: number | null;
  ma30?: number | null;
  momentum?: number | null;
  nearestSupport?: number | null;
  nearestResistance?: number | null;
  atSupport?: boolean;
  atResistance?: boolean;
  marketSession?: string;
  marketReason?: string;
  note?: string;
  contributions?: Array<{
    name: string;
    weight: number;
    rawValue: string;
    score: number;
    influence: string;
    reason: string;
  }>;
}

export interface GoldPriceHistory {
  days: number;
  points: Array<{ timestamp: string; marketDate: string; rates: Record<string, number> }>;
}

export interface ReportImportResult {
  type: 'gold' | 'budget' | 'assets';
  mode?: 'preview' | 'commit';
  duplicatePolicy?: string;
  totalValidRows?: number;
  importedCount?: number;
  updatedCount?: number;
  upgradedMailCount?: number;
  skippedCount?: number;
  duplicateMatches?: number;
  importedPlans?: number;
  importedItems?: number;
  errorCount: number;
  blockingErrors?: string[];
  rows: Array<{
    rowNumber: number;
    sheet?: string;
    status: string;
    id?: number;
    name?: string;
    monthKey?: string;
    purchaseDate?: string;
    transactionType?: string;
    weightGrams?: number;
    purity?: string;
    purchaseAmount?: number;
    receiptNumber?: string;
    seller?: string;
    matchType?: string;
    existingId?: number;
    existingSource?: string;
    existingWeight?: number;
    existingAmount?: number;
    existingDate?: string;
    error?: string;
  }>;
}

export interface GoldDuplicatePair {
  reason: string;
  recommendedKeep: GoldHolding;
  recommendedRemove: GoldHolding;
}

export interface GoldSkillPack {
  skillName: string;
  version: string;
  skillMd: string;
  geminiInstructions: string;
  chatGptInstructions: string;
  openAiYaml: string;
}

export interface GoldPdfAnalysisResult {
  filename: string;
  pageCount: number;
  scannedPageCount: number;
  pages: Array<{ pageNumber: number; charCount: number; lineCount: number; likelyScanned: boolean; text: string }>;
  promptForExternalAi: string;
  geminiConfigured: boolean;
  aiProviderUsed?: string | null;
  aiError?: string;
  rawAiJson?: string;
  rows: Array<Record<string, unknown>>;
  blockingErrors: string[];
  warnings: string[];
  excelReady: boolean;
}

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

export interface HoldingReviewPrompt {
  holdingId: number;
  kind: 'MAIL_VALUE_CHANGED' | 'OUTDATED_MATURITY' | 'MISSING_DEPOSIT_DETAILS' | 'MISSING_COST_BASIS';
  priority: 'high' | 'medium' | 'low';
  assetType: AssetType;
  institution: string;
  name: string;
  source: string;
  currentValue: number;
  investedValue: number;
  interestRate?: number | null;
  maturityDate?: string | null;
  title: string;
  question: string;
  missingFields: Array<'currentValue' | 'investedValue' | 'interestRate' | 'maturityDate'>;
  previousValue?: number;
  mailValue?: number;
  periodYm?: string;
}

export type LoanType =
  | 'HOME'
  | 'CAR'
  | 'PERSONAL'
  | 'EDUCATION'
  | 'GOLD'
  | 'CREDIT_CARD_EMI'
  | 'OTHER';

export interface LoanRecord {
  id: number;
  lender: string;
  loan_type: LoanType;
  account_ref?: string | null;
  principal_amount?: number | null;
  outstanding_balance?: number | null;
  interest_rate?: number | null;
  emi_amount?: number | null;
  tenure_months?: number | null;
  remaining_months?: number | null;
  start_date?: string | null;
  next_due_date?: string | null;
  status: 'ACTIVE' | 'CLOSED' | 'REVIEW';
  source: 'MAIL_AUTO' | 'TXN_AUTO' | 'MANUAL' | 'SELF_MAIL_UPDATE';
  needs_review: boolean;
  review_reason?: string | null;
  verified_by_user: boolean;
  notes?: string | null;
  last_mail_date?: string | null;
  self_mail_sent_at?: string | null;
  self_mail_status?: string | null;
  source_document_id?: number | null;
  document_count?: number;
  updated_at?: string | null;
}

export interface LoanDocumentRow {
  id: number;
  bank_name: string;
  product_name: string;
  period_ym: string;
  status: string;
  source_subject?: string | null;
  password_hint?: string | null;
  has_unlocked_file: boolean;
  has_locked_file: boolean;
  label?: string | null;
  created_at?: string | null;
}

export interface LoanInput {
  lender: string;
  loanType: LoanType;
  accountRef?: string | null;
  principalAmount?: number | null;
  outstandingBalance?: number | null;
  interestRate?: number | null;
  emiAmount?: number | null;
  tenureMonths?: number | null;
  remainingMonths?: number | null;
  startDate?: string | null;
  nextDueDate?: string | null;
  status: 'ACTIVE' | 'CLOSED' | 'REVIEW';
  needsReview?: boolean;
  reviewReason?: string | null;
  verifiedByUser?: boolean;
  notes?: string | null;
}

export interface LoanSummary {
  totalLoans: number;
  activeLoans: number;
  reviewOnlyLoans: number;
  closedLoans: number;
  needsReviewCount: number;
  totalLiabilities: number;
  totalMonthlyEmi: number;
}

export interface SelfMailConfigStatus {
  smtpConfigured: boolean;
  smtpHost: string;
  smtpPort: number;
  smtpUser: string;
  recipientEmail: string;
  canSaveCredentials: boolean;
  mailcraftCliInstalled: boolean;
  mailcraftMailboxFound: boolean;
}

export interface SelfMailSendResult {
  sent: boolean;
  queued?: boolean;
  needsCliInstall?: boolean;
  mailcraftOpen?: boolean;
  channel: string;
  recipient: string;
  subject: string;
  mailtoUrl: string;
  emlFileName: string;
  emlContent: string;
  message: string;
  error?: string;
}

export interface PortfolioSummary {
  netWorth: number;
  grossAssets?: number;
  totalLiabilities?: number;
  totalMonthlyEmi?: number;
  activeLoansCount?: number;
  loansNeedingReview?: number;
  netWorthAfterLoans?: number;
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
    available_limit?: number;
    current_utilization_pct?: number;
    active_banks?: number;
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
  file_name?: string;
  has_locked_file?: boolean;
  source_subject?: string | null;
  password_hint?: string | null;
  file_path_locked?: string | null;
  file_path_unlocked?: string | null;
  sha256_hash: string;
  status: string;
  retention_state?: string;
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
    cardholderName?: string;
    network?: string;
    hasFullCard?: boolean;
    hasExpiry?: boolean;
    expiryMasked?: string;
    hasCvv?: boolean;
    cvvMasked?: string;
    creditLimit?: number;
    billingDay?: number;
    accountLast4?: string;
    accountType?: string;
    hasAccountNumber?: boolean;
    hasCustomerId?: boolean;
    hasIfsc?: boolean;
    ifsc?: string;
    hasUpi?: boolean;
    hasPin?: boolean;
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
  hasFullCard?: boolean;
  hasExpiry?: boolean;
  hasCvv?: boolean;
  network?: string;
  autoSaved?: boolean;
  source?: string;
  docCount?: number;
  lockedCount?: number;
  parsedCount?: number;
  minimumDue?: number;
  dueDate?: string | null;
}

export interface DetectedBank {
  bankName: string;
  accountName: string;
  accountLast4?: string;
  accountType?: string;
  ifsc?: string;
  balance?: number;
  latestPeriod?: string;
  docCount?: number;
  source?: string;
}

export interface VaultDocumentRow {
  id: number;
  external_doc_id: number;
  bank_name: string;
  product_name: string;
  period_ym: string;
  file_name?: string;
  file_path_locked?: string | null;
  file_path_unlocked?: string | null;
  status: string;
  source_subject?: string | null;
  password_hint?: string | null;
  updated_at?: string;
}

export interface SyncedEmailRow {
  id: number;
  gmail_message_id: string;
  sender?: string;
  subject?: string;
  snippet?: string;
  received_at?: string;
  bank_name?: string;
  category?: string;
}

export interface BudgetAssistantResponse {
  monthKey: string;
  answer: string;
  recommendations: string[];
  reminders: string[];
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
  file_name?: string;
  has_locked_file?: boolean;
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
  status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
  current_step?: string;
  total_files?: number;
  processed_files?: number;
  progress_pct?: number;
  newly_unlocked?: number;
  still_locked?: number;
  txns_inserted?: number;
  logs_text: string;
}

export interface SyncJobRow {
  id: number;
  email: string;
  sync_mode: string;
  status: 'RUNNING' | 'COMPLETED' | 'FAILED' | 'STOPPED' | 'TIMED_OUT';
  current_stage?: string | null;
  last_item?: string | null;
  messages_scanned: number;
  total_messages?: number;
  progress_pct?: number;
  pdfs_saved: number;
  emails_parsed: number;
  txns_inserted: number;
  error_message?: string | null;
  started_at: string;
  finished_at?: string | null;
}

export type RetentionMode = 'MINIMAL' | 'BALANCED' | 'FULL_ARCHIVE';

export interface ImapProvider {
  provider: string;
  host: string;
  port: number;
  note: string;
}

export interface ImapAccountRow {
  id: number;
  email: string;
  imap_host: string;
  imap_port: number;
  folder: string;
  auth_method?: 'APP_PASSWORD' | 'XOAUTH2_GOOGLE' | 'XOAUTH2_MICROSOFT';
  has_saved_password: boolean;
  last_uid: number;
  last_synced_at?: string | null;
  sync_status: string;
  retention_mode: RetentionMode;
}

export interface MailCraftInstallState {
  status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'FAILED';
  stage: string;
  assetName: string;
  version: string;
  installedPath: string;
  error?: string | null;
}

export interface MailCraftStatus {
  osKey: 'macos' | 'windows' | 'linux';
  osLabel: string;
  arch: string;
  canLaunchGui: boolean;
  isHeadless: boolean;
  installed: boolean;
  appPath?: string | null;
  cliInstalled: boolean;
  cliPath?: string | null;
  version?: string | null;
  latestVersion: string;
  releaseTag: string;
  recommendedAsset: string;
  downloadUrl: string;
  cliAsset?: string | null;
  cliDownloadUrl?: string | null;
  missingPackages: string[];
  systemInstallCommand?: string | null;
  mailboxFound: boolean;
  mailboxPath?: string | null;
  mailboxName?: string | null;
  mailboxNote?: string | null;
  installState: MailCraftInstallState;
}

export interface StorageStats {
  retentionMode: RetentionMode;
  total_docs: number;
  parsed_docs: number;
  locked_docs: number;
  raw_json_bytes: number;
  archived_emails: number;
  email_body_bytes: number;
  total_transactions: number;
  total_holdings: number;
}

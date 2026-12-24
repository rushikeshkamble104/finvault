import { useEffect, useState } from 'react';
import {
  CheckCircle2,
  CreditCard,
  FileText,
  FileUp,
  FolderOpen,
  KeyRound,
  Landmark,
  Loader2,
  Mail,
  Play,
  RefreshCw,
  Trash2,
  UserCheck,
  X,
} from 'lucide-react';
import { BankStack, secretToUnifiedBank } from './BankStack';
import { CardStack } from './CardStack';
import { api, humanizeCode } from '../api/client';
import {
  DetectedCard,
  DocumentRow,
  DocumentSummary,
  GmailAccountRow,
  LocalMailboxCandidate,
  SyncJobRow,
  VaultSecretLabel,
} from '../types/finance';

interface SyncVaultModalProps {
  open: boolean;
  initialTab?: 'gmail' | 'files' | 'pii' | 'import';
  vaultUnlocked: boolean;
  onClose: () => void;
  onDataChanged: () => void;
  onStartAnalysis?: () => void;
}

const CARD_ISSUERS = [
  { id: 'HDFC_Bank', label: 'HDFC Bank' },
  { id: 'ICICI_Bank', label: 'ICICI Bank' },
  { id: 'Axis_Bank', label: 'Axis Bank' },
  { id: 'SBI', label: 'SBI Card' },
  { id: 'AU_Bank', label: 'AU Small Finance Bank' },
  { id: 'HSBC', label: 'HSBC' },
  { id: 'Kotak_Bank', label: 'Kotak Mahindra Bank' },
  { id: 'IDFC_FIRST', label: 'IDFC FIRST Bank' },
  { id: 'IndusInd', label: 'IndusInd Bank' },
  { id: 'Amex', label: 'American Express' },
  { id: 'Other_Bank', label: 'Other Issuer' },
];

const BANK_BROKERS = [
  { id: 'SBI', label: 'State Bank of India (SBI)' },
  { id: 'HDFC_Bank', label: 'HDFC Bank' },
  { id: 'ICICI_Bank', label: 'ICICI Bank' },
  { id: 'Axis_Bank', label: 'Axis Bank' },
  { id: 'DCB_Bank', label: 'DCB Bank' },
  { id: 'Kotak_Bank', label: 'Kotak Mahindra Bank' },
  { id: 'CDSL_NSDL', label: 'CDSL / NSDL CAS' },
  { id: 'Other_Bank', label: 'Other Bank / Broker' },
];

export function SyncVaultModal({
  open,
  initialTab = 'gmail',
  vaultUnlocked,
  onClose,
  onDataChanged,
  onStartAnalysis,
}: SyncVaultModalProps) {
  const [tab, setTab] = useState<'gmail' | 'files' | 'pii' | 'import'>(initialTab);
  const [syncSource, setSyncSourceState] = useState<'gmail_oauth' | 'mailcraft_local'>(() => {
    const saved = window.localStorage.getItem('finvault_sync_source');
    if (saved === 'mailcraft_local' || saved === 'gmail_oauth') return saved;
    return 'mailcraft_local';
  });
  const setSyncSource = (next: 'gmail_oauth' | 'mailcraft_local') => {
    setSyncSourceState(next);
    window.localStorage.setItem('finvault_sync_source', next);
  };
  const [nowTick, setNowTick] = useState(() => Date.now());
  const focusScope = 'ALL' as const;
  const [accounts, setAccounts] = useState<GmailAccountRow[]>([]);
  const [localCandidates, setLocalCandidates] = useState<LocalMailboxCandidate[]>([]);
  const [localSourcePath, setLocalSourcePath] = useState('');
  const [localAfterDate, setLocalAfterDate] = useState('');
  const [jobs, setJobs] = useState<SyncJobRow[]>([]);
  const [oauthConfigured, setOauthConfigured] = useState(false);
  const [secrets, setSecrets] = useState<VaultSecretLabel[]>([]);
  const [detectedCards, setDetectedCards] = useState<DetectedCard[]>([]);
  const [docs, setDocs] = useState<DocumentRow[]>([]);
  const [docSummary, setDocSummary] = useState<DocumentSummary | null>(null);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // Section 1: Personal Identity
  const [fullName, setFullName] = useState('');
  const [dob, setDob] = useState('');
  const [pan, setPan] = useState('');
  const [mobileNumber, setMobileNumber] = useState('');

  // Section 2: Credit Card (Only Issuer + Card Number / Last 4 required)
  const [cardIssuer, setCardIssuer] = useState('HDFC_Bank');
  const [cardNumberInput, setCardNumberInput] = useState('');

  // Section 3: Bank / Demat Account
  const [accountBank, setAccountBank] = useState('SBI');
  const [customerId, setCustomerId] = useState('');
  const [customPassword, setCustomPassword] = useState('');

  // Local PDF import form
  const [pdfFile, setPdfFile] = useState<File | null>(null);
  const [bankName, setBankName] = useState('HDFC_Bank');
  const [productName, setProductName] = useState('Credit_Card');
  const [periodYm, setPeriodYm] = useState('2026_12');

  const loadModalData = async () => {
    try {
      const [accs, jobList, oauth, docList, summary, detected, discovered] = await Promise.all([
        api.getGmailAccounts(),
        api.getGmailJobs(),
        api.getGmailOAuthStatus(),
        api.getDocuments(),
        api.getDocumentSummary(),
        api.getDetectedCards(),
        api.discoverLocalMailboxes().catch(() => ({ candidates: [] })),
      ]);
      setAccounts(accs);
      setJobs(jobList);
      setOauthConfigured(oauth.configured);
      setDocs(docList);
      setDocSummary(summary);
      setDetectedCards(detected);
      const cands = discovered.candidates ?? [];
      setLocalCandidates(cands);
      if (!localSourcePath && cands.length > 0) {
        const preferred = cands.find((c) => c.importable) ?? cands[0];
        if (preferred?.path) setLocalSourcePath(preferred.path);
      }
      if (!window.localStorage.getItem('finvault_sync_source') && jobList.length > 0 && jobList[0].sync_mode === 'LOCAL_IMPORT') {
        setSyncSource('mailcraft_local');
      }
      if (vaultUnlocked) {
        setSecrets(await api.getVaultSecrets());
      } else {
        setSecrets([]);
      }
    } catch {
      // Backend might be offline
    }
  };

  useEffect(() => {
    if (open) {
      setTab(initialTab);
      setStatusMsg(null);
      setErrorMsg(null);
      loadModalData();
    }
  }, [open, vaultUnlocked, initialTab]);

  const runningJob = jobs.find((j) => j.status === 'RUNNING');

  useEffect(() => {
    if (!open || !runningJob) return;
    const tickTimer = window.setInterval(() => setNowTick(Date.now()), 1000);
    const timer = window.setInterval(() => {
      api
        .getGmailJobs()
        .then((latest) => {
          setJobs(latest);
          if (!latest.some((j) => j.status === 'RUNNING')) {
            loadModalData();
            onDataChanged();
          }
        })
        .catch(() => {});
    }, 1500);
    return () => {
      window.clearInterval(tickTimer);
      window.clearInterval(timer);
    };
  }, [open, runningJob?.id]);

  if (!open) return null;

  const personalSecret =
    secrets.find((s) => s.label === 'PERSONAL_IDENTITY') ??
    secrets.find((s) => s.label === 'PRIMARY_PROFILE');
  const cardSecrets = secrets.filter((s) => s.product_name === 'Credit_Card');
  const bankSecrets = secrets.filter(
    (s) =>
      s.label !== 'PERSONAL_IDENTITY' &&
      s.label !== 'PRIMARY_PROFILE' &&
      s.product_name !== 'Credit_Card'
  );

  const isCardSaved = (issuer: string, last4: string) =>
    cardSecrets.some((c) => c.bank_name === issuer && c.summary?.cardLast4 === last4);

  const handleConnectGmail = async () => {
    setErrorMsg(null);
    try {
      const { url } = await api.getGmailOAuthUrl();
      window.open(url, '_blank', 'noopener,noreferrer');
      setStatusMsg('Opened Google OAuth consent in a new tab. Complete login, then click Refresh.');
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Unable to start Gmail OAuth');
    }
  };

  const handleSyncAccount = async (accountId: number, yearsBack: number) => {
    setBusy(true);
    setErrorMsg(null);
    setStatusMsg(null);
    try {
      await api.triggerGmailSync(accountId, yearsBack, true, focusScope);
      setStatusMsg('Sync started — tracking live fetch progress below.');
      await loadModalData();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Sync failed');
    } finally {
      setBusy(false);
    }
  };

  const handleStopJob = async (jobId: number) => {
    setBusy(true);
    setErrorMsg(null);
    try {
      await api.stopSyncJob(jobId);
      setStatusMsg(`Stopped sync job #${jobId}.`);
      await loadModalData();
      onDataChanged();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Unable to stop sync job');
    } finally {
      setBusy(false);
    }
  };

  const handleRerunJob = async (job: SyncJobRow) => {
    setBusy(true);
    setErrorMsg(null);
    try {
      if (job.status === 'RUNNING') {
        await api.stopSyncJob(job.id);
      }
      if (job.sync_mode === 'LOCAL_IMPORT') {
        const path = localSourcePath.trim() || localCandidates.find((c) => c.importable)?.path || '';
        if (!path) {
          setErrorMsg('No MailCraft / local mailbox path found to rerun.');
          return;
        }
        setSyncSource('mailcraft_local');
        await api.importLocalMailbox(path, localAfterDate.trim() || undefined, 200000, 'ALL');
        setStatusMsg('Restarted MailCraft local import (ALL banks & cards).');
      } else {
        const acc = accounts[0];
        if (!acc) {
          setErrorMsg('No Gmail account connected to rerun.');
          return;
        }
        setSyncSource('gmail_oauth');
        await api.triggerGmailSync(acc.id, 5, true, 'ALL');
        setStatusMsg(`Restarted Gmail sync for ${acc.email}.`);
      }
      await loadModalData();
      onDataChanged();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Unable to rerun sync job');
    } finally {
      setBusy(false);
    }
  };

  const handleImportLocalMailbox = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!localSourcePath.trim()) {
      setErrorMsg('Enter the path to a .mailcraft export, .mbox archive, or .eml folder.');
      return;
    }
    setBusy(true);
    setErrorMsg(null);
    setStatusMsg(null);
    try {
      setSyncSource('mailcraft_local');
      await api.importLocalMailbox(localSourcePath.trim(), localAfterDate.trim() || undefined, 200000, focusScope);
      setStatusMsg('Local mailbox import started — extracting finance emails & PDFs below.');
      await loadModalData();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Local mailbox import failed');
    } finally {
      setBusy(false);
    }
  };

  const handleSavePersonal = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: 'PERSONAL_IDENTITY',
        bankName: 'ALL',
        productName: 'IDENTITY',
        secretJson: JSON.stringify({ fullName, dob, pan, mobileNumber }),
      });
      setStatusMsg('Personal Identity encrypted & saved in Vault.');
      setFullName('');
      setDob('');
      setPan('');
      setMobileNumber('');
      await loadModalData();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save identity');
    } finally {
      setBusy(false);
    }
  };

  const saveCardToVault = async (issuer: string, digitsInput: string) => {
    const digits = digitsInput.replace(/[^0-9]/g, '');
    if (digits.length < 4) {
      setErrorMsg('Enter at least the last 4 digits of the card.');
      return;
    }
    const last4 = digits.slice(-4);
    const payload: Record<string, string> = { cardLast4: last4 };
    if (digits.length > 4) {
      payload.cardNumber = digits;
    }
    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: `CARD_${issuer}_${last4}`,
        bankName: issuer,
        productName: 'Credit_Card',
        secretJson: JSON.stringify(payload),
      });
      setStatusMsg(`Saved ${humanizeCode(issuer)} card (**${last4}) in Vault.`);
      setCardNumberInput('');
      await loadModalData();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save card');
    } finally {
      setBusy(false);
    }
  };

  const handleSaveBankAccount = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: `BANK_${accountBank}`,
        bankName: accountBank,
        productName: 'Bank_Account',
        secretJson: JSON.stringify({ customerId, customPassword }),
      });
      setStatusMsg(`Saved ${humanizeCode(accountBank)} account details in Vault.`);
      setCustomerId('');
      setCustomPassword('');
      await loadModalData();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save account');
    } finally {
      setBusy(false);
    }
  };

  const handleDeleteSecret = async (id: number) => {
    await api.deleteVaultSecret(id);
    await loadModalData();
  };

  const handleImportPdf = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!pdfFile) return;
    setBusy(true);
    setErrorMsg(null);
    setStatusMsg(null);
    try {
      const res = await api.importLocalPdf(pdfFile, bankName, productName, periodYm);
      setStatusMsg(`PDF ${res.status}: ${res.transactionsInserted} transactions, ${res.holdingsInserted} holdings extracted.`);
      setPdfFile(null);
      await loadModalData();
      onDataChanged();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'PDF import failed');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="sync-modal-title"
    >
      <div className="max-h-[90vh] w-full max-w-3xl overflow-y-auto rounded-2xl bg-white p-6 shadow-2xl dark:bg-obsidian-850">
        <div className="mb-4 flex items-center justify-between border-b border-slate-200 pb-3 dark:border-obsidian-700">
          <h2 id="sync-modal-title" className="text-lg font-semibold">
            Gmail Sync, Encrypted Vault &amp; Received Files
          </h2>
          <button
            onClick={onClose}
            aria-label="Close modal"
            className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <div className="mb-5 flex flex-wrap gap-2">
          <TabBtn active={tab === 'gmail'} onClick={() => setTab('gmail')} icon={<Mail className="h-4 w-4" />} label="Gmail / MailCraft Sync" />
          <TabBtn
            active={tab === 'files'}
            onClick={() => setTab('files')}
            icon={<FileText className="h-4 w-4" />}
            label={`Received Files (${docSummary?.totals.total ?? docs.length})`}
          />
          <TabBtn active={tab === 'pii'} onClick={() => setTab('pii')} icon={<KeyRound className="h-4 w-4" />} label="Vault Details" />
          <TabBtn active={tab === 'import'} onClick={() => setTab('import')} icon={<FileUp className="h-4 w-4" />} label="Import Local PDF" />
        </div>

        {statusMsg && (
          <div className="mb-4 rounded-lg border border-sage-500/30 bg-sage-500/10 px-3 py-2 text-xs text-sage-700 dark:text-sage-400">
            {statusMsg}
          </div>
        )}
        {errorMsg && (
          <div className="mb-4 rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-700 dark:text-rose-300">
            {errorMsg}
          </div>
        )}

        {tab === 'gmail' && (
          <div className="space-y-4">
            <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
              <button
                type="button"
                onClick={() => setSyncSource('gmail_oauth')}
                className={`rounded-xl border p-3 text-left transition ${
                  syncSource === 'gmail_oauth'
                    ? 'border-sage-500 bg-sage-500/10'
                    : 'border-slate-200 hover:bg-slate-50 dark:border-obsidian-700 dark:hover:bg-slate-800/50'
                }`}
              >
                <div className="flex items-center justify-between text-xs font-semibold">
                  <span>Option 1 · Gmail API Sync (OAuth2)</span>
                  {syncSource === 'gmail_oauth' && <CheckCircle2 className="h-4 w-4 text-sage-500" />}
                </div>
                <div className="mt-1 text-[11px] text-slate-500">
                  Current OAuth2 read-only sync directly from Gmail. Subject to Google API query limits.
                </div>
              </button>
              <button
                type="button"
                onClick={() => setSyncSource('mailcraft_local')}
                className={`rounded-xl border p-3 text-left transition ${
                  syncSource === 'mailcraft_local'
                    ? 'border-sage-500 bg-sage-500/10'
                    : 'border-slate-200 hover:bg-slate-50 dark:border-obsidian-700 dark:hover:bg-slate-800/50'
                }`}
              >
                <div className="flex items-center justify-between text-xs font-semibold">
                  <span>Option 2 · MailCraft / Local Mailbox</span>
                  {syncSource === 'mailcraft_local' && <CheckCircle2 className="h-4 w-4 text-sage-500" />}
                </div>
                <div className="mt-1 text-[11px] text-slate-500">
                  Download all mail locally via MailCraft (IMAP) or .mbox/.eml with zero Gmail API quota.
                </div>
              </button>
            </div>

            {syncSource === 'gmail_oauth' ? (
              <>
                <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl bg-slate-50 p-4 text-sm dark:bg-obsidian-800/60">
                  <div>
                    <div className="font-medium">
                      Google OAuth2 (read-only: <code className="rounded bg-slate-200 px-1 py-0.5 text-xs dark:bg-slate-700">gmail.readonly</code>)
                    </div>
                    <div className="text-xs text-slate-500">
                      {oauthConfigured
                        ? 'Client credentials detected. Unlock the Vault before connecting or syncing.'
                        : 'Set FINVAULT_GMAIL_CLIENT_ID and FINVAULT_GMAIL_CLIENT_SECRET.'}
                    </div>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <button
                      onClick={loadModalData}
                      className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-3 py-1.5 text-xs dark:border-obsidian-600"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      Refresh
                    </button>
                    {onStartAnalysis && (
                      <button
                        onClick={() => {
                          onClose();
                          onStartAnalysis();
                        }}
                        disabled={Boolean(runningJob)}
                        className="inline-flex items-center gap-1.5 rounded-lg bg-sage-700 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-800 disabled:opacity-50"
                      >
                        <Play className="h-3.5 w-3.5" />
                        Start Analysis
                      </button>
                    )}
                    <button
                      onClick={handleConnectGmail}
                      disabled={!vaultUnlocked}
                      className="rounded-lg bg-sage-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      Connect Gmail Account
                    </button>
                  </div>
                </div>

                <div className="space-y-2">
                  {accounts.map((acc) => (
                    <div
                      key={acc.id}
                      className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200 px-4 py-3 text-sm dark:border-obsidian-700"
                    >
                      <div>
                        <div className="font-medium">{acc.email}</div>
                        <div className="text-xs text-slate-500">
                          Status: {acc.sync_status}
                          {acc.last_synced_at ? ` · Last sync: ${new Date(acc.last_synced_at).toLocaleString()}` : ''}
                        </div>
                      </div>
                      <div className="flex gap-2">
                        <button
                          disabled={busy || Boolean(runningJob) || !vaultUnlocked}
                          onClick={() => handleSyncAccount(acc.id, 1)}
                          className="rounded-lg border border-slate-300 px-3 py-1 text-xs font-medium hover:bg-slate-100 disabled:opacity-50 dark:border-obsidian-600 dark:hover:bg-slate-800"
                        >
                          Sync Recent (1Y)
                        </button>
                        <button
                          disabled={busy || Boolean(runningJob) || !vaultUnlocked}
                          onClick={() => handleSyncAccount(acc.id, 5)}
                          className="rounded-lg bg-sage-600 px-3 py-1 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                        >
                          5-Year Backfill
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              </>
            ) : (
              <div className="space-y-3 rounded-xl border border-slate-200 p-4 dark:border-obsidian-700">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <div className="flex items-center gap-2 text-sm font-semibold">
                      <FolderOpen className="h-4 w-4 text-sage-500" />
                      <span>MailCraft / Local Mailbox Import (.mailcraft, .mbox, .eml)</span>
                    </div>
                    <p className="mt-1 text-xs text-slate-500">
                      1. Install MailCraft &amp; sync your Gmail locally (no Gmail API rate limits).
                      <br />
                      2. Click your detected live <code className="rounded bg-slate-100 px-1 dark:bg-obsidian-800">mailbox.mailcraft</code> below (or any exported <code className="rounded bg-slate-100 px-1 dark:bg-obsidian-800">.mbox</code> / <code className="rounded bg-slate-100 px-1 dark:bg-obsidian-800">.eml</code> folder) and import directly.
                    </p>
                  </div>
                  <div className="flex gap-2">
                    <button
                      type="button"
                      onClick={loadModalData}
                      className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs dark:border-obsidian-600"
                    >
                      <RefreshCw className="h-3.5 w-3.5" />
                      Scan Disk
                    </button>
                    {onStartAnalysis && (
                      <button
                        type="button"
                        onClick={() => {
                          onClose();
                          onStartAnalysis();
                        }}
                        disabled={Boolean(runningJob)}
                        className="inline-flex items-center gap-1.5 rounded-lg bg-sage-700 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-800 disabled:opacity-50"
                      >
                        <Play className="h-3.5 w-3.5" />
                        Start Analysis
                      </button>
                    )}
                  </div>
                </div>

                {localCandidates.length > 0 && (
                  <div className="space-y-1.5">
                    <div className="text-[11px] font-semibold uppercase text-slate-500">Detected Local Mailboxes</div>
                    <div className="flex flex-wrap gap-2">
                      {localCandidates.map((c) => (
                        <button
                          key={c.path}
                          type="button"
                          onClick={() => setLocalSourcePath(c.path)}
                          title={`${c.path} — ${c.note}`}
                          className={`rounded-lg border px-2.5 py-1 text-left text-xs ${
                            c.importable
                              ? 'border-sage-500/40 bg-sage-500/10 text-sage-700 hover:bg-sage-500/20 dark:text-sage-400'
                              : 'border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300'
                          }`}
                        >
                          <span className="font-medium">{c.name}</span>
                          {!c.importable && <span className="ml-1.5 text-[10px] opacity-80">(needs Export)</span>}
                        </button>
                      ))}
                    </div>
                  </div>
                )}

                <form onSubmit={handleImportLocalMailbox} className="grid grid-cols-1 gap-2 sm:grid-cols-3">
                  <input
                    type="text"
                    value={localSourcePath}
                    onChange={(e) => setLocalSourcePath(e.target.value)}
                    placeholder="C:\Users\...\mailcraft-export.mailcraft or .mbox / .eml folder"
                    className="sm:col-span-2 rounded-lg border border-slate-300 bg-transparent px-3 py-2 text-xs dark:border-obsidian-600"
                    required
                  />
                  <input
                    type="date"
                    value={localAfterDate}
                    onChange={(e) => setLocalAfterDate(e.target.value)}
                    aria-label="Filter emails after date"
                    className="rounded-lg border border-slate-300 bg-transparent px-3 py-2 text-xs dark:border-obsidian-600"
                  />
                  <div className="sm:col-span-3 flex items-center justify-between gap-2 pt-1">
                    <span className="text-[11px] text-slate-500">
                      Filters finance alerts, bank/card statements, CAS PDFs &amp; exact password hints locally.
                    </span>
                    <button
                      type="submit"
                      disabled={busy || Boolean(runningJob)}
                      className="rounded-lg bg-sage-600 px-4 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      Import Local Mailbox
                    </button>
                  </div>
                </form>
              </div>
            )}

            {runningJob && (() => {
              const runElapsedSec = runningJob.started_at
                ? Math.max(0, Math.floor((nowTick - new Date(runningJob.started_at).getTime()) / 1000))
                : 0;
              const runIsStale = runElapsedSec > 120 && runningJob.messages_scanned === 0;
              return (
                <div className="rounded-xl border border-sage-500/40 bg-sage-500/10 p-4 text-xs">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex items-center gap-2 font-semibold text-sage-700 dark:text-sage-400">
                      <Loader2 className="h-4 w-4 animate-spin" />
                      <span>{runningJob.current_stage || 'Syncing mailbox...'}</span>
                    </div>
                    <div className="flex items-center gap-1.5">
                      <span className="text-[11px] text-slate-500 dark:text-slate-400">
                        {Math.floor(runElapsedSec / 60)}m {runElapsedSec % 60}s
                      </span>
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => (runIsStale ? handleRerunJob(runningJob) : handleStopJob(runningJob.id))}
                        className="rounded-md bg-rose-600 px-3 py-1 text-[11px] font-semibold text-white hover:bg-rose-700 disabled:opacity-50"
                      >
                        {runIsStale ? 'Stop & Rerun' : 'Stop'}
                      </button>
                    </div>
                  </div>
                  {runningJob.last_item && (
                    <div className="mt-1 truncate text-slate-600 dark:text-slate-300">Current: {runningJob.last_item}</div>
                  )}
                  <div className="mt-2 grid grid-cols-2 gap-2 sm:grid-cols-4">
                    <div className="rounded bg-white/70 px-2 py-1 dark:bg-obsidian-850/70">Scanned: <strong>{runningJob.messages_scanned}</strong></div>
                    <div className="rounded bg-white/70 px-2 py-1 dark:bg-obsidian-850/70">PDFs: <strong>{runningJob.pdfs_saved}</strong></div>
                    <div className="rounded bg-white/70 px-2 py-1 dark:bg-obsidian-850/70">Alerts: <strong>{runningJob.emails_parsed}</strong></div>
                    <div className="rounded bg-white/70 px-2 py-1 dark:bg-obsidian-850/70">Txns: <strong>{runningJob.txns_inserted}</strong></div>
                  </div>
                </div>
              );
            })()}

            {jobs.length > 0 && (
              <div className="space-y-1.5">
                <div className="text-xs font-semibold uppercase text-slate-500">Recent Sync Jobs</div>
                <div className="max-h-56 space-y-1.5 overflow-y-auto">
                  {jobs.slice(0, 6).map((j) => {
                    const elapsedSec =
                      j.status === 'RUNNING' && j.started_at
                        ? Math.max(0, Math.floor((nowTick - new Date(j.started_at).getTime()) / 1000))
                        : null;
                    const elapsedLabel =
                      elapsedSec !== null
                        ? `${Math.floor(elapsedSec / 60)}m ${elapsedSec % 60}s elapsed`
                        : null;
                    const isStale = elapsedSec !== null && elapsedSec > 120 && j.messages_scanned === 0;
                    const badgeClass =
                      j.status === 'COMPLETED'
                        ? 'bg-sage-500/15 text-sage-500'
                        : j.status === 'FAILED' || j.status === 'TIMED_OUT'
                          ? 'bg-rose-500/15 text-rose-500'
                          : j.status === 'STOPPED'
                            ? 'bg-slate-500/20 text-slate-400'
                            : 'bg-amber-500/15 text-amber-500';
                    return (
                      <div
                        key={j.id}
                        className="space-y-1.5 rounded-lg bg-slate-50 px-3 py-2 text-xs dark:bg-obsidian-800/60"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div>
                            <span className="font-medium">{j.email}</span> · {j.sync_mode}
                            <span className="ml-2 text-slate-500">
                              {j.messages_scanned} scanned · {j.pdfs_saved} PDFs · {j.txns_inserted} txns
                            </span>
                          </div>
                          <div className="flex items-center gap-1.5">
                            {(j.status === 'FAILED' || j.status === 'STOPPED' || j.status === 'TIMED_OUT') && (
                              <button
                                type="button"
                                disabled={busy || Boolean(runningJob)}
                                onClick={() => handleRerunJob(j)}
                                className="rounded bg-sage-700 px-2 py-0.5 text-[11px] font-semibold text-white hover:bg-sage-800 disabled:opacity-50"
                              >
                                Rerun
                              </button>
                            )}
                            <span className={`rounded px-2 py-0.5 font-medium ${badgeClass}`}>
                              {j.status}
                            </span>
                          </div>
                        </div>
                        {j.status === 'RUNNING' && (
                          <div className="rounded-md border border-amber-500/25 bg-slate-900/90 px-2.5 py-2 font-mono text-[11px] text-amber-200">
                            <div className="flex flex-wrap items-center justify-between gap-2">
                              <span>&gt; {j.current_stage || 'Running backend sync...'}</span>
                              {elapsedLabel && <span className="text-slate-400">{elapsedLabel}</span>}
                            </div>
                            {j.last_item && (
                              <div className="mt-0.5 truncate text-sage-400">item: {j.last_item}</div>
                            )}
                            {isStale && (
                              <div className="mt-1 rounded bg-rose-500/20 px-2 py-1 text-rose-300">
                                Stale / no progress for {elapsedLabel}. Use Stop &amp; Rerun above.
                              </div>
                            )}
                          </div>
                        )}
                        {j.error_message && <div className="mt-0.5 text-rose-500">{j.error_message}</div>}
                      </div>
                    );
                  })}
                </div>
              </div>
            )}
          </div>
        )}

        {tab === 'files' && (
          <div className="space-y-4">
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl bg-slate-50 p-4 text-xs dark:bg-obsidian-800/60">
              <div className="flex flex-wrap gap-4">
                <span>Total Received: <strong>{docSummary?.totals.total ?? docs.length}</strong></span>
                <span className="text-sage-700 dark:text-sage-400">
                  Unlocked / Parsed: <strong>{docSummary?.totals.parsed ?? 0}</strong>
                </span>
                <span className="text-amber-600 dark:text-amber-400">
                  Locked (Needs Password): <strong>{docSummary?.totals.needs_password ?? 0}</strong>
                </span>
              </div>
              {onStartAnalysis && (
                <button
                  onClick={() => {
                    onClose();
                    onStartAnalysis();
                  }}
                  className="inline-flex items-center gap-1.5 rounded-lg bg-sage-700 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-800"
                >
                  <Play className="h-3.5 w-3.5" />
                  Start Analysis
                </button>
              )}
            </div>

            {docSummary && docSummary.breakdown.length > 0 && (
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
                {docSummary.breakdown.map((b, idx) => (
                  <div key={idx} className="flex items-center justify-between rounded-lg border border-slate-200 px-3 py-2 text-xs dark:border-obsidian-700">
                    <span>
                      <strong>{humanizeCode(b.bank_name)}</strong> · {humanizeCode(b.product_name)}
                    </span>
                    <span
                      className={`rounded px-2 py-0.5 font-medium ${
                        b.status === 'PARSED' ? 'bg-sage-500/15 text-sage-500' : 'bg-amber-500/15 text-amber-500'
                      }`}
                    >
                      {b.count} · {b.status === 'PARSED' ? 'Unlocked' : 'Locked'}
                    </span>
                  </div>
                ))}
              </div>
            )}

            <div className="max-h-60 space-y-1.5 overflow-y-auto">
              {docs.map((d) => {
                const filePath = d.file_path_unlocked || d.file_path_locked || '';
                const fileName = filePath.split(/[/\\]/).pop() || `#${d.id}`;
                return (
                  <div key={d.id} className="flex items-center justify-between gap-2 rounded-lg bg-slate-50 px-3 py-2 text-xs dark:bg-obsidian-800/60">
                    <div className="min-w-0">
                      <div className="truncate font-medium">{fileName}</div>
                      <div className="text-[11px] text-slate-500">
                        {humanizeCode(d.bank_name)} · {humanizeCode(d.product_name)} ({humanizeCode(d.period_ym)})
                      </div>
                    </div>
                    <span
                      className={`shrink-0 rounded px-2 py-0.5 font-medium ${
                        d.status === 'PARSED' ? 'bg-sage-500/15 text-sage-500' : 'bg-amber-500/15 text-amber-500'
                      }`}
                    >
                      {d.status === 'PARSED' ? 'Unlocked' : 'Locked'}
                    </span>
                  </div>
                );
              })}
            </div>
          </div>
        )}

        {tab === 'pii' && (
          <div className="space-y-5">
            {!vaultUnlocked ? (
              <p className="text-sm text-amber-500">
                Unlock the master passphrase vault first to view or save your encrypted identity &amp; cards.
              </p>
            ) : (
              <>
                {/* 1. Personal Identity (One-time) */}
                <div className="rounded-xl border border-slate-200 p-4 dark:border-obsidian-700">
                  <div className="mb-3 flex items-center justify-between">
                    <div className="flex items-center gap-2 text-sm font-semibold">
                      <UserCheck className="h-4 w-4 text-sage-500" />
                      <span>1. Personal Identity (used across all PDFs)</span>
                    </div>
                    {personalSecret && (
                      <span className="inline-flex items-center gap-1 rounded-full bg-sage-500/15 px-2.5 py-0.5 text-xs font-medium text-sage-500">
                        <CheckCircle2 className="h-3.5 w-3.5" />
                        Saved ({personalSecret.summary?.fullName || 'Ready'})
                      </span>
                    )}
                  </div>
                  <form onSubmit={handleSavePersonal} className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
                    <input
                      required
                      value={fullName}
                      onChange={(e) => setFullName(e.target.value)}
                      placeholder="Full Name (as on statements)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <input
                      required
                      value={dob}
                      onChange={(e) => setDob(e.target.value)}
                      placeholder="DOB (DDMMYYYY)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <input
                      value={pan}
                      onChange={(e) => setPan(e.target.value.toUpperCase())}
                      placeholder="PAN (optional, for CAS)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <input
                      value={mobileNumber}
                      onChange={(e) => setMobileNumber(e.target.value)}
                      placeholder="Mobile Number (optional, for SBI/Experian)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <button
                      type="submit"
                      disabled={busy}
                      className="sm:col-span-2 rounded-lg bg-sage-600 px-4 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      {personalSecret ? 'Update Personal Identity' : 'Save Personal Identity'}
                    </button>
                  </form>
                </div>

                {/* 2. Credit Cards (Only Issuer + Card Number / Last 4 digits) */}
                <div className="rounded-xl border border-slate-200 p-4 dark:border-obsidian-700 space-y-3">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-2 text-sm font-semibold">
                      <CreditCard className="h-4 w-4 text-sage-500" />
                      <span>2. Credit Cards (Issuer + Card Number or Last 4 Digits)</span>
                    </div>
                    {cardSecrets.length > 0 && (
                      <span className="inline-flex items-center gap-1 rounded-full bg-sage-500/15 px-2.5 py-0.5 text-xs font-medium text-sage-500">
                        <CheckCircle2 className="h-3.5 w-3.5" />
                        {cardSecrets.length} Card{cardSecrets.length > 1 ? 's' : ''} Saved
                      </span>
                    )}
                  </div>

                  {(() => {
                    const cardSecretMap: Record<string, number> = {};
                    const combinedCards: DetectedCard[] = [...detectedCards];
                    for (const s of cardSecrets) {
                      const issuer = s.bank_name || 'Other_Bank';
                      const last4 = s.summary?.cardLast4 || '0000';
                      cardSecretMap[`${issuer}_${last4}`] = s.id;
                      if (!combinedCards.some((c) => c.issuer === issuer && c.last4 === last4)) {
                        combinedCards.push({
                          issuer,
                          last4,
                          cardName: s.summary?.cardName || `${humanizeCode(issuer)} Card **${last4}`,
                          autoSaved: true,
                        });
                      }
                    }
                    return combinedCards.length > 0 ? (
                      <CardStack
                        cards={combinedCards}
                        title="Saved Card Stack"
                        secretIdMap={cardSecretMap}
                        allowReveal
                        onEditCard={(card, _sid, revealed) => {
                          setCardIssuer(card.issuer);
                          setCardNumberInput(revealed?.cardNumber || card.last4);
                        }}
                        onDeleteCard={handleDeleteSecret}
                      />
                    ) : null;
                  })()}

                  <form
                    onSubmit={(e) => {
                      e.preventDefault();
                      saveCardToVault(cardIssuer, cardNumberInput);
                    }}
                    className="grid grid-cols-1 gap-2.5 sm:grid-cols-3"
                  >
                    <select
                      value={cardIssuer}
                      onChange={(e) => setCardIssuer(e.target.value)}
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    >
                      {CARD_ISSUERS.map((c) => (
                        <option key={c.id} value={c.id}>{c.label}</option>
                      ))}
                    </select>
                    <input
                      required
                      value={cardNumberInput}
                      onChange={(e) => setCardNumberInput(e.target.value)}
                      placeholder="Last 4 digits (e.g. 4356) or full card no."
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <button
                      type="submit"
                      disabled={busy}
                      className="rounded-lg bg-sage-600 px-3 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      Save Card
                    </button>
                  </form>
                </div>

                {/* 3. Bank / Broker Accounts (Stacked Bank Wallet + Edit) */}
                <div className="rounded-xl border border-slate-200 p-4 dark:border-obsidian-700 space-y-3">
                  <div className="flex items-center justify-between">
                    <div className="flex items-center gap-2 text-sm font-semibold">
                      <Landmark className="h-4 w-4 text-sage-500" />
                      <span>3. Bank / Demat Accounts (Optional Customer ID / Password)</span>
                    </div>
                    {bankSecrets.length > 0 && (
                      <span className="inline-flex items-center gap-1 rounded-full bg-sage-500/15 px-2.5 py-0.5 text-xs font-medium text-sage-500">
                        <CheckCircle2 className="h-3.5 w-3.5" />
                        {bankSecrets.length} Saved
                      </span>
                    )}
                  </div>
                  <form onSubmit={handleSaveBankAccount} className="grid grid-cols-1 gap-2.5 sm:grid-cols-4">
                    <select
                      value={accountBank}
                      onChange={(e) => setAccountBank(e.target.value)}
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    >
                      {BANK_BROKERS.map((b) => (
                        <option key={b.id} value={b.id}>{b.label}</option>
                      ))}
                    </select>
                    <input
                      value={customerId}
                      onChange={(e) => setCustomerId(e.target.value)}
                      placeholder="Customer ID (optional)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <input
                      type="password"
                      value={customPassword}
                      onChange={(e) => setCustomPassword(e.target.value)}
                      placeholder="Custom PDF password"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <button
                      type="submit"
                      disabled={busy}
                      className="rounded-lg bg-sage-600 px-3 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      Save Account
                    </button>
                  </form>
                  {bankSecrets.length > 0 && (
                    <BankStack
                      banks={bankSecrets.map(secretToUnifiedBank)}
                      vaultUnlocked={vaultUnlocked}
                      title="Saved Bank Stack"
                      onEditBank={(bank, revealed) => {
                        setAccountBank(bank.bankName || 'SBI');
                        setCustomerId(revealed?.customerId || '');
                        setCustomPassword(revealed?.customPassword || '');
                      }}
                      onDeleteBank={handleDeleteSecret}
                    />
                  )}
                </div>
              </>
            )}
          </div>
        )}

        {tab === 'import' && (
          <div className="space-y-4">
            <form onSubmit={handleImportPdf} className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <input
                value={bankName}
                onChange={(e) => setBankName(e.target.value)}
                placeholder="Bank Name"
                className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
              />
              <input
                value={productName}
                onChange={(e) => setProductName(e.target.value)}
                placeholder="Product (Credit_Card / CAS_Portfolio / Bank_Account)"
                className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
              />
              <input
                value={periodYm}
                onChange={(e) => setPeriodYm(e.target.value)}
                placeholder="YYYY_MM"
                className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
              />
              <input
                type="file"
                accept="application/pdf"
                required
                onChange={(e) => setPdfFile(e.target.files?.[0] ?? null)}
                className="sm:col-span-2 text-sm"
              />
              <button
                type="submit"
                disabled={busy || !pdfFile}
                className="rounded-lg bg-sage-600 px-4 py-2 text-sm font-medium text-white hover:bg-sage-700 disabled:opacity-50"
              >
                {busy ? 'Extracting...' : 'Unlock & Extract PDF'}
              </button>
            </form>
          </div>
        )}
      </div>
    </div>
  );
}

function TabBtn({
  active,
  onClick,
  icon,
  label,
}: {
  active: boolean;
  onClick: () => void;
  icon: React.ReactNode;
  label: string;
}) {
  return (
    <button
      onClick={onClick}
      className={`inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium ${
        active
          ? 'bg-slate-900 text-white dark:bg-sage-600'
          : 'bg-slate-100 text-slate-600 hover:bg-slate-200 dark:bg-obsidian-800 dark:text-slate-300'
      }`}
    >
      {icon}
      {label}
    </button>
  );
}

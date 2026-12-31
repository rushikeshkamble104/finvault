import { useEffect, useState } from 'react';
import {
  CheckCircle2,
  Copy,
  Database,
  Download,
  ExternalLink,
  FileUp,
  FolderOpen,
  HardDrive,
  Laptop,
  Mail,
  Play,
  RefreshCw,
  ShieldCheck,
  Square,
  Terminal,
} from 'lucide-react';
import { api } from '../api/client';
import type {
  LocalMailboxCandidate,
  MailCraftStatus,
  RetentionMode,
  StorageStats,
  SyncJobRow,
} from '../types/finance';

type SyncTab = 'mailcraft' | 'files';

interface SyncPageProps {
  syncJobs?: SyncJobRow[];
  userEmail?: string;
  preferredMailSource?: 'MAILCRAFT' | 'GMAIL_OAUTH';
  onJobsChanged?: () => Promise<void>;
  onStartAnalysis?: () => Promise<void>;
}

export function SyncPage({
  syncJobs,
  onJobsChanged,
  onStartAnalysis,
}: SyncPageProps) {
  const [activeTab, setActiveTab] = useState<SyncTab>('mailcraft');
  const [message, setMessage] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  // OS-aware MailCraft status
  const [mcStatus, setMcStatus] = useState<MailCraftStatus | null>(null);
  const [jobs, setJobs] = useState<SyncJobRow[]>(syncJobs ?? []);
  const [launching, setLaunching] = useState(false);
  const [installing, setInstalling] = useState(false);
  const [syncing, setSyncing] = useState(false);
  const [afterDate, setAfterDate] = useState('');
  const [focusScope, setFocusScope] = useState('ALL');

  // Offline PDF & Local Mailbox import
  const [scanningMail, setScanningMail] = useState(false);
  const [pdfFile, setPdfFile] = useState<File | null>(null);
  const [bankName, setBankName] = useState('HDFC');
  const [productName, setProductName] = useState('Savings Account');
  const [periodYm, setPeriodYm] = useState('');
  const [localCandidates, setLocalCandidates] = useState<LocalMailboxCandidate[]>([]);
  const [manualMailboxPath, setManualMailboxPath] = useState('');

  // Storage Retention
  const [retentionMode, setRetentionMode] = useState<RetentionMode>('MINIMAL');
  const [storageStats, setStorageStats] = useState<StorageStats | null>(null);
  const [cleaningStorage, setCleaningStorage] = useState(false);

  const notify = (kind: 'ok' | 'err', text: string) => setMessage({ kind, text });

  const refresh = async () => {
    try {
      const [status, jobList, stats, discovered] = await Promise.all([
        api.getMailCraftStatus(),
        api.getGmailJobs(),
        api.getStorageStats().catch(() => null),
        api.discoverLocalMailboxes().catch(() => ({ candidates: [] as LocalMailboxCandidate[] })),
      ]);
      setMcStatus(status);
      setJobs(jobList);
      if (stats) {
        setStorageStats(stats);
        setRetentionMode(stats.retentionMode);
      }
      setLocalCandidates(discovered.candidates ?? []);
      if (discovered.candidates?.length && !manualMailboxPath) {
        setManualMailboxPath(discovered.candidates[0].path);
      }
      if (onJobsChanged) {
        await onJobsChanged();
      }
    } catch (err) {
      notify('err', String(err));
    }
  };

  useEffect(() => {
    void refresh();
  }, []);

  // Poll live sync jobs (400ms) or MailCraft installer progress (1200ms) while active
  useEffect(() => {
    const jobRunning = jobs.some((j) => j.status === 'RUNNING');
    const installRunning = mcStatus?.installState.status === 'RUNNING' || installing;
    if (!jobRunning && !installRunning) return;

    const id = window.setInterval(async () => {
      try {
        if (jobRunning) {
          const jobList = await api.getGmailJobs();
          setJobs(jobList);
          if (!jobList.some((j) => j.status === 'RUNNING')) {
            void refresh();
            void onJobsChanged?.();
          }
        }
        if (installRunning) {
          const state = await api.getMailCraftInstallStatus();
          setMcStatus((prev) => (prev ? { ...prev, installState: state } : prev));
          if (installing && state.status !== 'RUNNING') {
            setInstalling(false);
            if (state.status === 'COMPLETED') {
              notify('ok', state.stage || 'MailCraft setup completed.');
              void refresh();
              void onJobsChanged?.();
            } else if (state.status === 'FAILED') {
              notify('err', state.error || 'MailCraft install failed.');
            }
          }
        }
      } catch {
        // Ignore transient poll errors
      }
    }, jobRunning ? 400 : 1200);
    return () => window.clearInterval(id);
  }, [jobs, mcStatus?.installState.status, installing, onJobsChanged]);

  const handleInstall = async (target: 'app' | 'cli' = 'app') => {
    setInstalling(true);
    setMessage(null);
    try {
      const state = await api.installMailCraft(target);
      notify('ok', state.stage || 'Started downloading verified MailCraft release...');
      void refresh();
    } catch (err) {
      setInstalling(false);
      notify('err', String(err));
    }
  };

  const handleSignInMailCraft = async () => {
    setLaunching(true);
    setMessage(null);
    try {
      const res = await api.openMailCraft();
      notify(
        'ok',
        `Opened MailCraft on ${res.osLabel}. Click "Sign in with Google" or Outlook inside MailCraft, then come back and click "Sync Mails to DB".`
      );
    } catch (err) {
      notify('err', String(err));
    } finally {
      setLaunching(false);
    }
  };

  const handleSyncMailCraft = async () => {
    setSyncing(true);
    setMessage(null);
    try {
      await api.syncMailCraft({
        afterDate: afterDate || undefined,
        maxMessages: 0,
        focusScope,
      });
      notify(
        'ok',
        `Background sync started from MailCraft. Your transactions and holdings will update shortly.`
      );
      void refresh();
    } catch (err) {
      notify('err', String(err));
    } finally {
      setSyncing(false);
    }
  };

  const handleCopyCommand = async (cmd: string) => {
    try {
      await navigator.clipboard.writeText(cmd);
      notify('ok', 'Copied Linux setup command.');
    } catch {
      notify('err', 'Could not copy automatically.');
    }
  };

  const handlePdfUpload = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!pdfFile) return;
    try {
      const res = await api.importLocalPdf(pdfFile, bankName, productName, periodYm);
      notify('ok', `Imported ${pdfFile.name}: +${res.transactionsInserted} transactions, +${res.holdingsInserted} holdings.`);
      setPdfFile(null);
      void refresh();
    } catch (err) {
      notify('err', String(err));
    }
  };

  const handleImportMailbox = async (sourcePath: string) => {
    try {
      await api.importLocalMailbox(sourcePath, afterDate || undefined, 0, focusScope);
      notify('ok', `Started mailbox import from ${sourcePath}.`);
      void refresh();
    } catch (err) {
      notify('err', String(err));
    }
  };

  const handleRetentionChange = async (next: RetentionMode) => {
    setRetentionMode(next);
    try {
      await api.updateRetentionMode(next);
      const stats = await api.getStorageStats();
      setStorageStats(stats);
      notify('ok', `Storage retention switched to ${next}.`);
    } catch (err) {
      notify('err', String(err));
    }
  };

  const handleCleanupStorage = async () => {
    setCleaningStorage(true);
    try {
      const res = await api.runStorageCleanup(retentionMode);
      notify(
        'ok',
        `Cleaned ${res.deletedPdfFiles} raw files, ${res.prunedRawJsonRows} parser payloads, and ${res.prunedArchivedEmails} email archives.`
      );
      void refresh();
    } catch (err) {
      notify('err', String(err));
    } finally {
      setCleaningStorage(false);
    }
  };

  const installRunning = mcStatus?.installState.status === 'RUNNING' || installing;

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-[26px] font-semibold tracking-tight text-[var(--fv-ink)]">Mail Sync</h1>
          <p className="text-[12.5px] text-[var(--fv-ink-muted)]">
            Sign in securely through MailCraft to import your bank statements, alerts, and transactions into FinVault.
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={scanningMail}
            onClick={async () => {
              setScanningMail(true);
              setMessage(null);
              try {
                const r = await api.scanVaultFromMail();
                setMessage({
                  kind: 'ok',
                  text: `Scan From Mail complete: ${r.pdfsSyncedToVaultDb} PDFs indexed, ${r.cardsDiscovered} cards & ${r.banksDiscovered} banks detected.`,
                });
                await onJobsChanged?.();
              } catch (ex) {
                setMessage({ kind: 'err', text: ex instanceof Error ? ex.message : 'Scan From Mail failed.' });
              } finally {
                setScanningMail(false);
              }
            }}
            className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <Mail className="h-3.5 w-3.5" /> {scanningMail ? 'Scanning…' : 'Scan From Mail'}
          </button>
          <button
            type="button"
            onClick={() => void refresh()}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <RefreshCw className="h-3.5 w-3.5" /> Refresh
          </button>
        </div>
      </div>

      {message && (
        <div
          className="rounded-xl border px-4 py-2.5 text-[12.5px]"
          style={{
            borderColor: message.kind === 'ok' ? 'var(--fv-accent)' : 'var(--fv-danger)',
            backgroundColor: message.kind === 'ok' ? 'var(--fv-accent-soft)' : 'var(--fv-danger-soft)',
            color: message.kind === 'ok' ? 'var(--fv-accent)' : 'var(--fv-danger)',
          }}
        >
          {message.text}
        </div>
      )}

      {/* 2 Simple Options */}
      <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
        <button
          type="button"
          onClick={() => setActiveTab('mailcraft')}
          className="fv-card p-4 text-left transition"
          style={
            activeTab === 'mailcraft'
              ? { borderColor: 'var(--fv-accent)', boxShadow: '0 0 0 2px var(--fv-accent-soft)' }
              : undefined
          }
        >
          <div className="flex items-center justify-between gap-2">
            <span className="inline-flex items-center gap-2 text-[14px] font-semibold text-[var(--fv-ink)]">
              <Mail className="h-4 w-4 text-[var(--fv-accent)]" /> Sign in with MailCraft
            </span>
            <span
              className="rounded px-1.5 py-0.5 text-[10px] font-medium"
              style={
                mcStatus?.installed
                  ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }
                  : { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
              }
            >
              {mcStatus ? (mcStatus.installed ? 'Ready' : `Install for ${mcStatus.osLabel}`) : 'Detecting...'}
            </span>
          </div>
          <p className="mt-1 text-[12px] text-[var(--fv-ink-muted)]">
            No passwords or complex setup needed — MailCraft handles sign-in and FinVault imports your transactions automatically.
          </p>
        </button>

        <button
          type="button"
          onClick={() => setActiveTab('files')}
          className="fv-card p-4 text-left transition"
          style={
            activeTab === 'files'
              ? { borderColor: 'var(--fv-accent)', boxShadow: '0 0 0 2px var(--fv-accent-soft)' }
              : undefined
          }
        >
          <div className="flex items-center justify-between gap-2">
            <span className="inline-flex items-center gap-2 text-[14px] font-semibold text-[var(--fv-ink)]">
              <FileUp className="h-4 w-4 text-[var(--fv-gold)]" /> PDF / Mailbox File
            </span>
            <span
              className="rounded px-1.5 py-0.5 text-[10px] font-medium"
              style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
            >
              Offline
            </span>
          </div>
          <p className="mt-1 text-[12px] text-[var(--fv-ink-muted)]">
            Upload statement PDFs or import a <code>.mailcraft</code>, <code>.mbox</code>, or <code>.eml</code> archive directly.
          </p>
        </button>
      </div>

      {/* PRIMARY: MailCraft Backend Setup, Sign-In & Sync */}
      {activeTab === 'mailcraft' && (
        <section className="fv-card space-y-5 p-5">
          {/* System Detection Strip */}
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <div className="fv-subcard p-3.5">
              <div className="flex items-center gap-1.5 text-[11px] uppercase tracking-wide text-[var(--fv-ink-muted)]">
                <Laptop className="h-3.5 w-3.5" /> Detected System
              </div>
              <div className="mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">
                {mcStatus ? `${mcStatus.osLabel} (${mcStatus.arch})` : 'Detecting...'}
              </div>
              <div className="text-[11px] text-[var(--fv-ink-muted)]">
                {mcStatus?.isHeadless ? 'Headless server (no display)' : 'Desktop session ready'}
              </div>
            </div>

            <div className="fv-subcard p-3.5">
              <div className="flex items-center gap-1.5 text-[11px] uppercase tracking-wide text-[var(--fv-ink-muted)]">
                <ShieldCheck className="h-3.5 w-3.5" /> MailCraft Backend
              </div>
              <div
                className="mt-1 text-[14px] font-semibold"
                style={{ color: mcStatus?.installed ? 'var(--fv-accent)' : 'var(--fv-gold)' }}
              >
                {mcStatus?.installed
                  ? `Installed${mcStatus.version ? ` (v${mcStatus.version})` : ''}`
                  : 'Not Installed'}
              </div>
              <div className="text-[11px] text-[var(--fv-ink-muted)]">
                {mcStatus?.cliInstalled
                  ? 'CLI companion ready'
                  : mcStatus?.latestVersion
                    ? `Latest official release: v${mcStatus.latestVersion}`
                    : 'Official UCSLabs/mailcraft'}
              </div>
            </div>

            <div className="fv-subcard p-3.5">
              <div className="flex items-center gap-1.5 text-[11px] uppercase tracking-wide text-[var(--fv-ink-muted)]">
                <Database className="h-3.5 w-3.5" /> MailCraft Mailbox
              </div>
              <div
                className="mt-1 text-[14px] font-semibold"
                style={{ color: mcStatus?.mailboxFound ? 'var(--fv-accent)' : 'var(--fv-ink-secondary)' }}
              >
                {mcStatus?.mailboxFound ? mcStatus.mailboxName || 'mailbox.mailcraft' : 'Awaiting Sign-In'}
              </div>
              <div className="text-[11px] text-[var(--fv-ink-muted)]">
                {mcStatus?.mailboxFound ? 'Ready to sync' : 'Sign in inside MailCraft once'}
              </div>
            </div>
          </div>

          {/* Linux Keyring Dependency Hint (only shown if Linux is missing keyring packages) */}
          {mcStatus && mcStatus.missingPackages.length > 0 && mcStatus.systemInstallCommand && (
            <div className="fv-subcard space-y-2 p-4" style={{ borderColor: 'var(--fv-gold)' }}>
              <div className="flex items-center gap-2 text-[12.5px] font-semibold text-[var(--fv-gold)]">
                <Terminal className="h-4 w-4" /> Linux System Packages Needed for MailCraft Keyring
              </div>
              <p className="text-[12px] text-[var(--fv-ink-secondary)]">
                Run this once on your Ubuntu/Debian machine so MailCraft can store sign-in tokens safely in the Linux keyring:
              </p>
              <div className="flex items-center gap-2 rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2 text-[11.5px]">
                <code className="flex-1 overflow-x-auto text-[var(--fv-ink)]">{mcStatus.systemInstallCommand}</code>
                <button
                  type="button"
                  onClick={() => void handleCopyCommand(mcStatus.systemInstallCommand!)}
                  className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                >
                  <Copy className="h-3 w-3" /> Copy
                </button>
              </div>
            </div>
          )}

          {/* Live Install Progress */}
          {mcStatus && mcStatus.installState.status !== 'IDLE' && (
            <div
              className="fv-subcard flex flex-wrap items-center justify-between gap-2 p-3.5 text-[12px]"
              style={{
                borderColor:
                  mcStatus.installState.status === 'FAILED' ? 'var(--fv-danger)' : 'var(--fv-accent)',
              }}
            >
              <div>
                <strong className="text-[var(--fv-ink)]">
                  {mcStatus.installState.status}: {mcStatus.installState.stage}
                </strong>
                {mcStatus.installState.error && (
                  <div className="mt-0.5 text-[var(--fv-danger)]">{mcStatus.installState.error}</div>
                )}
              </div>
              {mcStatus.installState.assetName && (
                <code className="text-[11px] text-[var(--fv-ink-muted)]">{mcStatus.installState.assetName}</code>
              )}
            </div>
          )}

          {/* Headless Linux server explanation */}
          {mcStatus?.isHeadless && (
            <div className="fv-subcard p-4 text-[12px] text-[var(--fv-ink-secondary)]" style={{ borderColor: 'var(--fv-gold)' }}>
              <strong className="text-[var(--fv-ink)]">Headless Linux Server Detected:</strong> MailCraft&apos;s Google / Outlook sign-in opens a browser window on the same machine where MailCraft runs. On a remote headless server, sign in via MailCraft on your Mac, Windows, or Linux desktop and import the resulting <code>.mailcraft</code> file under <strong>PDF / Mailbox File</strong>.
            </div>
          )}

          {/* Primary Actions */}
          <div className="flex flex-wrap items-center justify-between gap-4 border-t border-[var(--fv-border)] pt-4">
            <div className="flex flex-wrap items-center gap-2.5">
              {!mcStatus?.installed ? (
                <button
                  type="button"
                  disabled={installRunning || !mcStatus}
                  onClick={() => void handleInstall('app')}
                  className="fv-btn-primary inline-flex items-center gap-2 px-4 py-2 text-[13px]"
                >
                  <Download className="h-4 w-4" />
                  {installRunning
                    ? 'Installing MailCraft...'
                    : `Install MailCraft for ${mcStatus?.osLabel ?? 'This System'}`}
                </button>
              ) : (
                <button
                  type="button"
                  disabled={launching || mcStatus.isHeadless}
                  onClick={() => void handleSignInMailCraft()}
                  className="fv-btn-primary inline-flex items-center gap-2 px-4 py-2 text-[13px]"
                >
                  <ExternalLink className="h-4 w-4" />
                  {launching ? 'Opening MailCraft...' : 'Sign in with MailCraft'}
                </button>
              )}

              {mcStatus?.mailboxFound && (
                <button
                  type="button"
                  disabled={syncing}
                  onClick={() => void handleSyncMailCraft()}
                  className="fv-btn-secondary inline-flex items-center gap-2 px-4 py-2 text-[13px]"
                  style={{ borderColor: 'var(--fv-accent)', color: 'var(--fv-accent)' }}
                >
                  <Play className="h-4 w-4" />
                  {syncing ? 'Starting Sync...' : 'Sync Mails to DB Now'}
                </button>
              )}

              {mcStatus?.osKey === 'macos' && mcStatus.installed && !mcStatus.cliInstalled && (
                <button
                  type="button"
                  disabled={installRunning}
                  onClick={() => void handleInstall('cli')}
                  className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-2 text-[12px]"
                >
                  <Terminal className="h-3.5 w-3.5" /> Install mailcraft-cli
                </button>
              )}
            </div>

            {/* Scope & optional date filter */}
            <div className="flex flex-wrap items-center gap-2">
              <input
                type="date"
                value={afterDate}
                onChange={(e) => setAfterDate(e.target.value)}
                className="fv-input px-2.5 py-1.5 text-[12px]"
                title="Sync emails since date (optional)"
              />
              <select
                value={focusScope}
                onChange={(e) => setFocusScope(e.target.value)}
                className="fv-input px-2.5 py-1.5 text-[12px]"
              >
                <option value="ALL">All Finance Statements &amp; Alerts</option>
                <option value="MUTUAL_FUNDS">Mutual Funds Only</option>
                <option value="GOLD_BULLION">Gold &amp; Jewellery Receipts</option>
              </select>
            </div>
          </div>

          <div className="fv-subcard flex flex-wrap items-center justify-between gap-2 px-3.5 py-2.5 text-[12px] text-[var(--fv-ink-secondary)]">
            <span>
              <CheckCircle2 className="mr-1.5 inline h-3.5 w-3.5 align-[-2px] text-[var(--fv-accent)]" />
              Verified downloads from official MailCraft releases — FinVault never asks for or stores your email password.
            </span>
            {mcStatus?.downloadUrl && (
              <a
                href={mcStatus.downloadUrl}
                target="_blank"
                rel="noreferrer"
                className="inline-flex items-center gap-1 text-[var(--fv-accent)] hover:underline"
              >
                {mcStatus.recommendedAsset} <ExternalLink className="h-3 w-3" />
              </a>
            )}
          </div>
        </section>
      )}

      {/* SECONDARY: Offline PDF & .mailcraft / .mbox / .eml Import */}
      {activeTab === 'files' && (
        <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
          <section className="fv-card space-y-3 p-5">
            <h2 className="flex items-center gap-2 text-[15px] font-semibold text-[var(--fv-ink)]">
              <FileUp className="h-4 w-4 text-[var(--fv-gold)]" /> Upload PDF Statement
            </h2>
            <p className="text-[12px] text-[var(--fv-ink-muted)]">
              Upload any bank, credit card, broker, or gold invoice PDF directly from your device.
            </p>
            <form onSubmit={handlePdfUpload} className="space-y-3">
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                <input value={bankName} onChange={(e) => setBankName(e.target.value)} placeholder="Bank / Institution" className="fv-input px-3 py-2 text-[12px]" />
                <input value={productName} onChange={(e) => setProductName(e.target.value)} placeholder="Account / Card" className="fv-input px-3 py-2 text-[12px]" />
                <input value={periodYm} onChange={(e) => setPeriodYm(e.target.value)} placeholder="YYYY-MM" className="fv-input px-3 py-2 text-[12px]" />
              </div>
              <input
                type="file"
                accept=".pdf,application/pdf"
                onChange={(e) => setPdfFile(e.target.files?.[0] ?? null)}
                className="fv-input block w-full px-3 py-2.5 text-[12px]"
              />
              <button type="submit" disabled={!pdfFile} className="fv-btn-primary px-4 py-2 text-[12.5px]">
                Import &amp; Parse PDF
              </button>
            </form>
          </section>

          <section className="fv-card space-y-3 p-5">
            <h2 className="flex items-center gap-2 text-[15px] font-semibold text-[var(--fv-ink)]">
              <FolderOpen className="h-4 w-4 text-[var(--fv-accent)]" /> Import .mailcraft / .mbox / .eml Archive
            </h2>
            <p className="text-[12px] text-[var(--fv-ink-muted)]">
              Import a local <code>.mailcraft</code> mailbox, Google Takeout <code>.mbox</code>, or folder of <code>.eml</code> files into FinVault.
            </p>
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              <input type="date" value={afterDate} onChange={(e) => setAfterDate(e.target.value)} className="fv-input px-3 py-2 text-[12px]" />
              <select value={focusScope} onChange={(e) => setFocusScope(e.target.value)} className="fv-input px-3 py-2 text-[12px]">
                <option value="ALL">All Finance Statements &amp; Alerts</option>
                <option value="MUTUAL_FUNDS">Mutual Funds Only</option>
                <option value="GOLD_BULLION">Gold &amp; Jewellery Receipts</option>
              </select>
            </div>
            <div className="flex gap-2">
              <input
                value={manualMailboxPath}
                onChange={(e) => setManualMailboxPath(e.target.value)}
                placeholder="/path/to/mailbox.mailcraft"
                className="fv-input flex-1 px-3 py-2 text-[12px]"
              />
              <button
                type="button"
                disabled={!manualMailboxPath}
                onClick={() => void handleImportMailbox(manualMailboxPath)}
                className="fv-btn-primary px-4 py-2 text-[12px]"
              >
                Import
              </button>
            </div>
            {localCandidates.map((cand) => (
              <div key={cand.path} className="fv-subcard flex items-center justify-between gap-2 px-3 py-2 text-[12px]">
                <span className="truncate text-[var(--fv-ink-secondary)]">
                  {cand.name} ({cand.kind})
                </span>
                <button
                  type="button"
                  onClick={() => void handleImportMailbox(cand.path)}
                  className="fv-btn-secondary px-2.5 py-1 text-[11.5px]"
                >
                  Import
                </button>
              </div>
            ))}
          </section>
        </div>
      )}

      {/* Auto-Delete Storage Policy */}
      <details className="fv-card p-5">
        <summary className="flex cursor-pointer list-none flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2">
            <Database className="h-4 w-4 text-[var(--fv-accent)]" />
            <span className="text-[14px] font-semibold text-[var(--fv-ink)]">
              Storage: Save Extracted Data to DB &amp; Auto-Delete Temp Files ({retentionMode})
            </span>
          </div>
          <div className="flex items-center gap-4 text-[12px] text-[var(--fv-ink-muted)]">
            {storageStats && (
              <span className="tabular-nums">
                <HardDrive className="mr-1 inline h-3.5 w-3.5" />
                {storageStats.total_transactions} txns · {storageStats.total_docs} docs ·{' '}
                {(storageStats.raw_json_bytes / (1024 * 1024)).toFixed(2)} MB cache
              </span>
            )}
            <span className="text-[var(--fv-accent)]">Configure / Clean up</span>
          </div>
        </summary>

        <div className="mt-4 space-y-4 border-t border-[var(--fv-border)] pt-4">
          <div className="grid grid-cols-1 gap-3 md:grid-cols-3">
            {(
              [
                {
                  mode: 'MINIMAL' as RetentionMode,
                  title: 'Minimal (Auto-Delete · Default)',
                  desc: 'Deletes raw PDFs and temporary email copies after saving extracted details.',
                },
                {
                  mode: 'BALANCED' as RetentionMode,
                  title: 'Balanced (Locked PDFs Only)',
                  desc: 'Keeps password-protected PDFs until unlocked; deletes everything else once parsed.',
                },
                {
                  mode: 'FULL_ARCHIVE' as RetentionMode,
                  title: 'Full Statement Archive',
                  desc: 'Retains statement PDFs and archived finance email excerpts for re-parsing.',
                },
              ] as const
            ).map((opt) => (
              <button
                key={opt.mode}
                type="button"
                onClick={() => void handleRetentionChange(opt.mode)}
                className="fv-subcard p-3.5 text-left transition"
                style={
                  retentionMode === opt.mode
                    ? { borderColor: 'var(--fv-accent)', boxShadow: '0 0 0 2px var(--fv-accent-soft)' }
                    : undefined
                }
              >
                <div className="text-[12.5px] font-semibold text-[var(--fv-ink)]">{opt.title}</div>
                <div className="mt-1 text-[11.5px] text-[var(--fv-ink-muted)]">{opt.desc}</div>
              </button>
            ))}
          </div>

          <div className="flex flex-wrap justify-end gap-2">
            {onStartAnalysis && (
              <button type="button" onClick={() => void onStartAnalysis()} className="fv-btn-secondary px-3.5 py-2 text-[12px]">
                Run Statement Analysis
              </button>
            )}
            <button
              type="button"
              disabled={cleaningStorage}
              onClick={() => void handleCleanupStorage()}
              className="fv-btn-secondary px-3.5 py-2 text-[12px]"
            >
              {cleaningStorage ? 'Cleaning...' : 'Clean Up Raw Files Now'}
            </button>
          </div>
        </div>
      </details>

      {/* Recent Sync Jobs */}
      <section className="fv-card space-y-4 p-5">
        <h2 className="text-[15px] font-semibold text-[var(--fv-ink)]">Recent Sync Jobs</h2>
        {(() => {
          const activeJob = jobs.find((j) => j.status === 'RUNNING');
          if (!activeJob) return null;
          const total = activeJob.total_messages ?? 0;
          const pct = activeJob.progress_pct ?? (total > 0 ? Math.min(100, Math.floor((activeJob.messages_scanned * 100) / total)) : 0);
          return (
            <div className="fv-subcard space-y-2 p-4" style={{ borderColor: 'var(--fv-accent)' }}>
              <div className="flex flex-wrap items-center justify-between gap-2 text-[12.5px]">
                <span className="font-semibold text-[var(--fv-ink)]">
                  {activeJob.current_stage ?? 'Syncing...'}
                </span>
                <div className="flex items-center gap-3 tabular-nums">
                  <span className="text-[var(--fv-ink-secondary)]">
                    {total > 0 ? `${activeJob.messages_scanned} / ${total}` : `${activeJob.messages_scanned} processed`}
                  </span>
                  <span className="font-semibold text-[var(--fv-accent)]">{pct}%</span>
                  <button
                    type="button"
                    onClick={() => void api.stopSyncJob(activeJob.id).then(() => { void refresh(); void onJobsChanged?.(); })}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2 py-0.5 text-[11px] text-[var(--fv-danger)]"
                  >
                    <Square className="h-3 w-3" /> Stop
                  </button>
                </div>
              </div>
              <div className="h-2 w-full overflow-hidden rounded-full" style={{ backgroundColor: 'var(--fv-surface)' }}>
                <div
                  className="h-full rounded-full transition-[width] duration-150"
                  style={{ width: `${Math.max(0, Math.min(100, pct))}%`, backgroundColor: 'var(--fv-accent)' }}
                />
              </div>
              {activeJob.last_item && (
                <p className="truncate text-[11px] text-[var(--fv-ink-muted)]">{activeJob.last_item}</p>
              )}
            </div>
          );
        })()}
        {jobs.length === 0 ? (
          <p className="text-[12px] text-[var(--fv-ink-muted)]">No sync runs yet. Click Sign in with MailCraft or Sync Mails to DB Now above.</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-[12.5px]">
              <thead className="border-b border-[var(--fv-border)] text-[11px] uppercase tracking-wide text-[var(--fv-ink-muted)]">
                <tr>
                  <th className="py-2 pr-3">Account / Source</th>
                  <th className="py-2 pr-3">Stage</th>
                  <th className="py-2 pr-3">Progress</th>
                  <th className="py-2 pr-3">Status</th>
                  <th className="py-2 pr-3">Txns Saved</th>
                  <th className="py-2">Action</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[var(--fv-border)]">
                {jobs.slice(0, 15).map((job) => {
                  const total = job.total_messages ?? 0;
                  const pct = job.status === 'COMPLETED'
                    ? 100
                    : (job.progress_pct ?? (total > 0 ? Math.min(100, Math.floor((job.messages_scanned * 100) / total)) : 0));
                  return (
                  <tr key={job.id}>
                    <td className="py-2.5 pr-3 text-[var(--fv-ink)]">{job.email ?? job.sync_mode}</td>
                    <td className="py-2.5 pr-3 text-[var(--fv-ink-secondary)]">{job.current_stage ?? '—'}</td>
                    <td className="py-2.5 pr-3">
                      <div className="flex min-w-[130px] items-center gap-2 tabular-nums">
                        <div className="h-1.5 flex-1 overflow-hidden rounded-full" style={{ backgroundColor: 'var(--fv-elevated)' }}>
                          <div
                            className="h-full rounded-full transition-[width] duration-150"
                            style={{ width: `${Math.max(0, Math.min(100, pct))}%`, backgroundColor: 'var(--fv-accent)' }}
                          />
                        </div>
                        <span className="w-9 text-right text-[11px] font-medium text-[var(--fv-accent)]">{pct}%</span>
                      </div>
                      <div className="mt-0.5 text-[10.5px] tabular-nums text-[var(--fv-ink-muted)]">
                        {total > 0 ? `${job.messages_scanned}/${total}` : `${job.messages_scanned ?? 0}`}
                      </div>
                    </td>
                    <td className="py-2.5 pr-3">
                      <span
                        className="rounded px-2 py-0.5 text-[11px] font-medium"
                        style={
                          job.status === 'COMPLETED'
                            ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }
                            : job.status === 'RUNNING'
                              ? { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
                              : { backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)' }
                        }
                      >
                        {job.status}
                      </span>
                      {job.error_message && (
                        <div className="mt-1 max-w-xs text-[11px] text-[var(--fv-danger)]">{job.error_message}</div>
                      )}
                    </td>
                    <td className="py-2.5 pr-3 tabular-nums font-medium text-[var(--fv-accent)]">{job.txns_inserted ?? 0}</td>
                    <td className="py-2.5">
                      {job.status === 'RUNNING' && (
                        <button
                          type="button"
                          onClick={() => void api.stopSyncJob(job.id).then(() => { void refresh(); void onJobsChanged?.(); })}
                          className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px] text-[var(--fv-danger)]"
                        >
                          <Square className="h-3 w-3" /> Stop
                        </button>
                      )}
                    </td>
                  </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </div>
  );
}

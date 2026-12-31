import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  ArrowLeft,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Eye,
  EyeOff,
  FileKey2,
  FileLock2,
  FileText,
  KeyRound,
  Loader2,
  RefreshCw,
  Search,
  Sparkles,
  Square,
  Unlock,
  Upload,
  X,
} from 'lucide-react';
import { api } from '../api/client';
import { DocumentRow, DocumentSummary, LockedDocumentRow, PendingUnlockGroup } from '../types/finance';

interface VaultDocumentsPanelProps {
  vaultUnlocked: boolean;
  initialTab?: 'LOCKED' | 'UNLOCKED' | 'ALL' | 'BREAKDOWN';
  onChanged?: () => void;
}

type DocTab = 'LOCKED' | 'UNLOCKED' | 'ALL' | 'BREAKDOWN';

function prettyProduct(raw: string): string {
  const key = (raw || '').toLowerCase();
  if (key === 'credit_card') return 'Credit Card';
  if (key === 'cas_portfolio') return 'CAS / Portfolio';
  if (key === 'bank_account') return 'Bank Account';
  return raw.replace(/_/g, ' ') || 'Document';
}

function prettyBank(raw: string): string {
  return (raw || 'Other Bank').replace(/_/g, ' ');
}

export function VaultDocumentsPanel({
  vaultUnlocked,
  initialTab = 'LOCKED',
  onChanged,
}: VaultDocumentsPanelProps) {
  const [tab, setTab] = useState<DocTab>(initialTab);
  const [productFilter, setProductFilter] = useState<string>('ALL');
  const [bankFilter, setBankFilter] = useState<string>('ALL');
  const [search, setSearch] = useState('');

  const [summary, setSummary] = useState<DocumentSummary | null>(null);
  const [lockedDocs, setLockedDocs] = useState<LockedDocumentRow[]>([]);
  const [pendingGroups, setPendingGroups] = useState<PendingUnlockGroup[]>([]);
  const [allDocs, setAllDocs] = useState<DocumentRow[]>([]);
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [passwords, setPasswords] = useState<Record<number, string>>({});
  const [showPasswords, setShowPasswords] = useState<Record<number, boolean>>({});
  const [expandedGroups, setExpandedGroups] = useState<Record<string, boolean>>({});
  const [unlockingId, setUnlockingId] = useState<number | null>(null);
  const [runningAuto, setRunningAuto] = useState(false);
  const [highlightedDocId, setHighlightedDocId] = useState<number | null>(null);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [uploadFiles, setUploadFiles] = useState<File[]>([]);
  const [uploadBank, setUploadBank] = useState('General');
  const [uploadProduct, setUploadProduct] = useState('FD');
  const [uploadPeriod, setUploadPeriod] = useState(() => {
    const now = new Date();
    return `${now.getFullYear()}_${String(now.getMonth() + 1).padStart(2, '0')}`;
  });
  const [uploadPassword, setUploadPassword] = useState('');
  const [showUploadPw, setShowUploadPw] = useState(false);
  const [uploadSendEmail, setUploadSendEmail] = useState(true);
  const [uploadingBulk, setUploadingBulk] = useState(false);
  const [bulkResult, setBulkResult] = useState<{
    total: number;
    unlockedCount: number;
    lockedCount: number;
    duplicateCount: number;
    errorCount: number;
    transactionsInserted: number;
    holdingsInserted: number;
    results: Array<{ fileName: string; status: string; message: string; transactionsInserted?: number; holdingsInserted?: number }>;
    email: { sent: boolean; queued?: boolean; channel: string; message: string };
  } | null>(null);
  const lockedListRef = useRef<HTMLDivElement>(null);
  const pwInputRefs = useRef<Record<number, HTMLInputElement | null>>({});
  const [jobState, setJobState] = useState<{
    status: string;
    current_step?: string;
    progress_pct?: number;
    processed_files?: number;
    total_files?: number;
    newly_unlocked?: number;
    still_locked?: number;
  } | null>(null);

  useEffect(() => {
    setTab(initialTab);
  }, [initialTab]);

  const loadAll = useCallback(async () => {
    setLoading(true);
    setErr(null);
    try {
      const [sum, locked, groups] = await Promise.all([
        api.getDocumentSummary(),
        api.getLockedDocuments(),
        api.getPendingUnlocks().catch(() => [] as PendingUnlockGroup[]),
      ]);
      setSummary(sum);
      setLockedDocs(Array.isArray(locked) ? locked : []);
      setPendingGroups(Array.isArray(groups) ? groups : []);

      if (tab === 'UNLOCKED' || tab === 'ALL') {
        const docs = await api.getDocuments({
          status: tab === 'UNLOCKED' ? 'PARSED' : undefined,
          product: productFilter !== 'ALL' ? productFilter : undefined,
          bank: bankFilter !== 'ALL' ? bankFilter : undefined,
          q: search.trim() || undefined,
          limit: 500,
        });
        setAllDocs(Array.isArray(docs) ? docs : []);
      }
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Unable to load PDF documents.');
    } finally {
      setLoading(false);
    }
  }, [tab, productFilter, bankFilter, search]);

  useEffect(() => {
    void loadAll();
  }, [loadAll, vaultUnlocked]);

  // Attach to any already-running analysis/auto-unlock job on mount (e.g., started from Personal Identity save)
  useEffect(() => {
    api.getAnalysisStatus()
      .then((st) => {
        if (st.status === 'RUNNING') {
          setJobState(st);
          setRunningAuto(true);
        }
      })
      .catch(() => {});
  }, []);

  useEffect(() => {
    if (!runningAuto && jobState?.status !== 'RUNNING') return;
    const id = window.setInterval(async () => {
      try {
        const st = await api.getAnalysisStatus();
        setJobState(st);
        if (st.status !== 'RUNNING') {
          setRunningAuto(false);
          setNotice(
            st.status === 'COMPLETED'
              ? `Unlocked ${Number(st.newly_unlocked ?? 0)} PDF(s) · ${Number(st.still_locked ?? 0)} still locked.`
              : st.status === 'STOPPED'
                ? `Stopped — unlocked ${Number(st.newly_unlocked ?? 0)} PDF(s).`
                : 'Unlock finished.'
          );
          void loadAll();
          onChanged?.();
        }
      } catch {
        // ignore transient poll errors
      }
    }, 1000);
    return () => window.clearInterval(id);
  }, [runningAuto, jobState?.status, loadAll, onChanged]);

  const totals = summary?.totals ?? { total: 0, parsed: 0, needs_password: 0 };
  const lockedByProduct = useMemo(() => {
    let bank = 0;
    let card = 0;
    let cas = 0;
    for (const b of summary?.breakdown ?? []) {
      if (b.status !== 'NEEDS_PASSWORD') continue;
      const n = Number(b.count || 0);
      if (b.product_name === 'Credit_Card') card += n;
      else if (b.product_name === 'CAS_Portfolio') cas += n;
      else bank += n;
    }
    return { bank, card, cas };
  }, [summary]);

  const bankOptions = useMemo(() => {
    const names = new Set<string>();
    (summary?.breakdown ?? []).forEach((b) => {
      if (b.bank_name) names.add(b.bank_name);
    });
    return [...names].sort((a, b) => a.localeCompare(b));
  }, [summary]);

  const filteredLocked = useMemo(() => {
    const q = search.trim().toLowerCase();
    return lockedDocs.filter((d) => {
      if (productFilter !== 'ALL' && d.product_name !== productFilter) return false;
      if (bankFilter !== 'ALL' && d.bank_name !== bankFilter) return false;
      if (!q) return true;
      return [
        d.bank_name,
        d.issuerName,
        d.cardOrAccountName,
        d.product_name,
        d.period_ym,
        d.file_name,
        d.source_subject,
        d.password_hint,
        d.last4,
      ].some((v) => String(v || '').toLowerCase().includes(q));
    });
  }, [lockedDocs, productFilter, bankFilter, search]);

  const filteredGroups = useMemo(() => {
    const q = search.trim().toLowerCase();
    return pendingGroups.filter((g) => {
      if (productFilter !== 'ALL' && g.product_name !== productFilter) return false;
      if (bankFilter !== 'ALL' && g.bank_name !== bankFilter) return false;
      if (!q) return true;
      return [g.issuerName, g.bank_name, g.cardOrAccountName, g.product_name, g.note, g.last4]
        .some((v) => String(v || '').toLowerCase().includes(q));
    });
  }, [pendingGroups, productFilter, bankFilter, search]);

  const groupedLockedRows = useMemo(() => {
    const map = new Map<
      string,
      {
        key: string;
        bank_name: string;
        product_name: string;
        issuerName: string;
        cardOrAccountName: string;
        last4?: string | null;
        docs: LockedDocumentRow[];
        representative: LockedDocumentRow;
        sampleHint?: string | null;
        minPeriod: string;
        maxPeriod: string;
      }
    >();
    for (const d of filteredLocked) {
      const key = `${d.bank_name}|${d.product_name}|${d.last4 || ''}`;
      const existing = map.get(key);
      if (!existing) {
        map.set(key, {
          key,
          bank_name: d.bank_name,
          product_name: d.product_name,
          issuerName: d.issuerName || prettyBank(d.bank_name),
          cardOrAccountName: d.cardOrAccountName || prettyProduct(d.product_name),
          last4: d.last4,
          docs: [d],
          representative: d,
          sampleHint: d.password_hint,
          minPeriod: d.period_ym || '',
          maxPeriod: d.period_ym || '',
        });
      } else {
        existing.docs.push(d);
        if (!existing.sampleHint && d.password_hint) existing.sampleHint = d.password_hint;
        if (d.period_ym && (!existing.minPeriod || d.period_ym < existing.minPeriod)) existing.minPeriod = d.period_ym;
        if (d.period_ym && (!existing.maxPeriod || d.period_ym > existing.maxPeriod)) existing.maxPeriod = d.period_ym;
      }
    }
    return [...map.values()].sort((a, b) => b.docs.length - a.docs.length);
  }, [filteredLocked]);

  const breakdownRows = useMemo(() => {
    const map = new Map<string, { bank: string; product: string; unlocked: number; locked: number }>();
    for (const b of summary?.breakdown ?? []) {
      const key = `${b.bank_name}|${b.product_name}`;
      const existing = map.get(key) ?? { bank: b.bank_name, product: b.product_name, unlocked: 0, locked: 0 };
      if (b.status === 'PARSED') existing.unlocked += Number(b.count || 0);
      else if (b.status === 'NEEDS_PASSWORD') existing.locked += Number(b.count || 0);
      map.set(key, existing);
    }
    const q = search.trim().toLowerCase();
    return [...map.values()]
      .filter((r) => (productFilter === 'ALL' || r.product === productFilter))
      .filter((r) => (bankFilter === 'ALL' || r.bank === bankFilter))
      .filter((r) => !q || prettyBank(r.bank).toLowerCase().includes(q) || prettyProduct(r.product).toLowerCase().includes(q))
      .sort((a, b) => (b.locked - a.locked) || (b.unlocked - a.unlocked));
  }, [summary, productFilter, bankFilter, search]);

  const handleUnlockOne = async (docId: number) => {
    const pw = (passwords[docId] || '').trim();
    if (!pw) return;
    setUnlockingId(docId);
    setErr(null);
    setNotice(null);
    try {
      const res = await api.unlockLockedDocument(docId, pw);
      setPasswords((prev) => {
        const next = { ...prev };
        delete next[docId];
        return next;
      });
      const extra = Number(res.siblingUnlocked ?? 0);
      const savedNote = res.savedToVault ? ' · password saved to Vault' : '';
      setNotice(
        extra > 0
          ? `Unlocked ${1 + extra} PDF(s) (incl. ${extra} matching) · ${res.transactionsInserted} transaction(s)${savedNote}.`
          : `Unlocked PDF #${docId} (${res.transactionsInserted} transaction(s), ${res.holdingsInserted} holding(s))${savedNote}.`
      );
      await loadAll();
      onChanged?.();
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Incorrect password or unable to unlock PDF.');
    } finally {
      setUnlockingId(null);
    }
  };

  const handleAutoUnlockAll = async (bank?: string) => {
    setRunningAuto(true);
    setErr(null);
    setNotice(null);
    try {
      const targetBank = bank ?? (bankFilter !== 'ALL' ? bankFilter : undefined);
      const started = await api.autoUnlockDocuments(targetBank);
      setJobState({
        status: 'RUNNING',
        current_step: 'Unlocking…',
        progress_pct: 0,
        processed_files: 0,
        total_files: started.totalFiles,
        newly_unlocked: 0,
        still_locked: 0,
      });
    } catch (ex) {
      setRunningAuto(false);
      setErr(ex instanceof Error ? ex.message : 'Could not start auto-unlock.');
    }
  };

  const hasFilters =
    bankFilter !== 'ALL' || productFilter !== 'ALL' || search.trim() !== '' || highlightedDocId != null;

  const clearFilters = () => {
    setBankFilter('ALL');
    setProductFilter('ALL');
    setSearch('');
    setHighlightedDocId(null);
  };

  const handleStopAutoUnlock = async () => {
    try {
      await api.stopAnalysis();
      setRunningAuto(false);
      setJobState((prev) => (prev ? { ...prev, status: 'STOPPED', current_step: 'Stopped by user.' } : null));
      setNotice('Stopped.');
      void loadAll();
      onChanged?.();
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Could not stop.');
    }
  };

  const handleBulkUpload = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!uploadFiles.length) return;
    setUploadingBulk(true);
    setErr(null);
    setNotice(null);
    setBulkResult(null);
    try {
      const res = await api.bulkUploadDocuments(uploadFiles, {
        bankName: uploadBank.trim() || 'General',
        productName: uploadProduct,
        periodYm: uploadPeriod.trim(),
        password: uploadPassword.trim() || undefined,
        sendEmail: uploadSendEmail,
      });
      setBulkResult(res);
      setUploadFiles([]);
      setUploadPassword('');
      void loadAll();
      onChanged?.();
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Bulk PDF upload failed.');
    } finally {
      setUploadingBulk(false);
    }
  };

  return (
    <section id="vault-pdf-documents" className="fv-card p-5 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2.5">
          <div
            style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg"
          >
            <FileKey2 className="h-4 w-4" />
          </div>
          <h3 className="text-[15px] font-semibold text-[var(--fv-ink)]">PDF Statements</h3>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => {
              setUploadOpen((v) => !v);
              setBulkResult(null);
            }}
            className={uploadOpen ? 'fv-btn-gold inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]' : 'fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]'}
          >
            <Upload className="h-3.5 w-3.5" />
            Upload PDFs
          </button>
          {runningAuto || jobState?.status === 'RUNNING' ? (
            <button
              type="button"
              onClick={() => void handleStopAutoUnlock()}
              className="fv-btn-secondary inline-flex items-center gap-1.5 border-[var(--fv-danger)]/40 px-3 py-1.5 text-[12px] text-[var(--fv-danger)] hover:bg-[var(--fv-danger-soft)]"
            >
              <Square className="h-3.5 w-3.5" />
              Stop
            </button>
          ) : (
            <button
              type="button"
              onClick={() => void handleAutoUnlockAll()}
              disabled={totals.needs_password === 0 || !vaultUnlocked}
              className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
            >
              <Sparkles className="h-3.5 w-3.5" />
              {bankFilter !== 'ALL' ? `Auto-Unlock ${prettyBank(bankFilter)}` : 'Auto-Unlock'}
            </button>
          )}
          <button
            type="button"
            onClick={() => void loadAll()}
            disabled={loading}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
            Refresh
          </button>
        </div>
      </div>

      {uploadOpen && (
        <form onSubmit={handleBulkUpload} className="fv-subcard space-y-3 p-4 text-[12px]">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="font-semibold text-[var(--fv-ink)]">Upload FD, RD, Bank or Other PDFs</div>
            <button
              type="button"
              onClick={() => setUploadOpen(false)}
              className="text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
              aria-label="Close upload panel"
            >
              <X className="h-4 w-4" />
            </button>
          </div>
          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-4">
            <label className="space-y-1">
              <span className="text-[11px] text-[var(--fv-ink-muted)]">Document Type</span>
              <select
                value={uploadProduct}
                onChange={(e) => setUploadProduct(e.target.value)}
                className="fv-input w-full px-2.5 py-1.5 text-[12px]"
              >
                <option value="FD">Fixed Deposit (FD)</option>
                <option value="RD">Recurring Deposit (RD)</option>
                <option value="Bank_Account">Bank Statement</option>
                <option value="Credit_Card">Credit Card Statement</option>
                <option value="CAS_Portfolio">CAS / Portfolio</option>
                <option value="Other">Other Document</option>
              </select>
            </label>
            <label className="space-y-1">
              <span className="text-[11px] text-[var(--fv-ink-muted)]">Bank / Issuer</span>
              <input
                type="text"
                value={uploadBank}
                onChange={(e) => setUploadBank(e.target.value)}
                placeholder="e.g. HDFC, SBI, Axis"
                className="fv-input w-full px-2.5 py-1.5 text-[12px]"
              />
            </label>
            <label className="space-y-1">
              <span className="text-[11px] text-[var(--fv-ink-muted)]">Period (YYYY_MM)</span>
              <input
                type="text"
                value={uploadPeriod}
                onChange={(e) => setUploadPeriod(e.target.value)}
                placeholder="2026_12"
                className="fv-input w-full px-2.5 py-1.5 font-mono text-[12px]"
              />
            </label>
            <label className="space-y-1">
              <span className="text-[11px] text-[var(--fv-ink-muted)]">PDF Password (optional)</span>
              <div className="relative">
                <input
                  type={showUploadPw ? 'text' : 'password'}
                  autoComplete="off"
                  value={uploadPassword}
                  onChange={(e) => setUploadPassword(e.target.value)}
                  placeholder="Blank = auto-try Vault"
                  className="fv-input w-full py-1.5 pl-2.5 pr-8 text-[12px]"
                />
                <button
                  type="button"
                  onClick={() => setShowUploadPw((v) => !v)}
                  aria-label={showUploadPw ? 'Hide password' : 'Show password'}
                  className="absolute right-2 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  {showUploadPw ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                </button>
              </div>
            </label>
          </div>
          <div className="flex flex-wrap items-center gap-3">
            <input
              type="file"
              accept=".pdf,application/pdf"
              multiple
              onChange={(e) => setUploadFiles(Array.from(e.target.files ?? []))}
              className="text-[12px] text-[var(--fv-ink-secondary)] file:mr-2.5 file:rounded-lg file:border file:border-[var(--fv-border-strong)] file:bg-[var(--fv-elevated)] file:px-3 file:py-1.5 file:text-[11.5px] file:font-medium file:text-[var(--fv-ink)]"
            />
            {uploadFiles.length > 0 && (
              <span className="text-[11.5px] text-[var(--fv-gold)]">{uploadFiles.length} PDF(s) selected</span>
            )}
          </div>
          <div className="flex flex-wrap items-center justify-between gap-3 pt-1">
            <label className="inline-flex cursor-pointer items-center gap-2 text-[11.5px] text-[var(--fv-ink-secondary)]">
              <input
                type="checkbox"
                checked={uploadSendEmail}
                onChange={(e) => setUploadSendEmail(e.target.checked)}
                className="h-4 w-4 rounded accent-[var(--fv-gold)]"
              />
              Email unlocked PDF(s) to myself in one mail
            </label>
            <button
              type="submit"
              disabled={uploadingBulk || uploadFiles.length === 0}
              className="fv-btn-primary inline-flex items-center gap-1.5 px-4 py-1.5 text-[12px] disabled:opacity-50"
            >
              {uploadingBulk ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Upload className="h-3.5 w-3.5" />}
              {uploadingBulk ? 'Unlocking & Uploading…' : `Unlock & Add${uploadFiles.length > 1 ? ` (${uploadFiles.length})` : ''}`}
            </button>
          </div>
          {bulkResult && (
            <div className="space-y-2 border-t border-[var(--fv-border)] pt-2.5">
              <div className="flex flex-wrap gap-3 text-[11.5px] tabular-nums">
                <span style={{ color: 'var(--fv-profit)' }}><strong>{bulkResult.unlockedCount}</strong> unlocked</span>
                <span style={{ color: 'var(--fv-gold)' }}><strong>{bulkResult.lockedCount}</strong> locked</span>
                <span className="text-[var(--fv-ink-muted)]"><strong>{bulkResult.duplicateCount}</strong> duplicate</span>
                {bulkResult.errorCount > 0 && <span style={{ color: 'var(--fv-danger)' }}><strong>{bulkResult.errorCount}</strong> error</span>}
                <span className="text-[var(--fv-ink-secondary)]">{bulkResult.transactionsInserted} txn(s) · {bulkResult.holdingsInserted} holding(s)</span>
              </div>
              {bulkResult.email?.channel !== 'SKIPPED' && (
                <div
                  className="rounded-lg border px-3 py-1.5 text-[11.5px]"
                  style={
                    bulkResult.email.sent
                      ? { backgroundColor: 'var(--fv-profit-soft)', borderColor: 'var(--fv-profit)', color: 'var(--fv-profit)' }
                      : bulkResult.email.queued
                        ? { backgroundColor: 'var(--fv-gold-soft)', borderColor: 'var(--fv-gold)', color: 'var(--fv-gold)' }
                        : { backgroundColor: 'var(--fv-danger-soft)', borderColor: 'var(--fv-danger)', color: 'var(--fv-danger)' }
                  }
                >
                  {bulkResult.email.message}
                </div>
              )}
              <div className="max-h-36 space-y-1 overflow-y-auto">
                {bulkResult.results.map((r, idx) => (
                  <div key={`${r.fileName}-${idx}`} className="flex items-center justify-between gap-2 rounded bg-[var(--fv-elevated)]/60 px-2.5 py-1 text-[11px]">
                    <span className="truncate font-medium text-[var(--fv-ink)]">{r.fileName}</span>
                    <span
                      className="shrink-0"
                      style={{
                        color: r.status === 'PARSED'
                          ? 'var(--fv-profit)'
                          : r.status === 'NEEDS_PASSWORD'
                            ? 'var(--fv-gold)'
                            : r.status === 'ERROR'
                              ? 'var(--fv-danger)'
                              : 'var(--fv-ink-muted)',
                      }}
                    >
                      {r.message}
                    </span>
                  </div>
                ))}
              </div>
            </div>
          )}
        </form>
      )}

      {jobState?.status === 'RUNNING' && (
        <div className="fv-subcard space-y-1.5 px-3.5 py-2.5 text-[12px]">
          <div className="flex items-center justify-between gap-2 text-[var(--fv-ink-secondary)]">
            <span>{jobState.current_step || 'Unlocking…'}</span>
            <div className="flex items-center gap-2.5">
              <span className="tabular-nums text-[var(--fv-profit)]">
                {Number(jobState.newly_unlocked ?? 0)} unlocked
              </span>
              <button
                type="button"
                onClick={() => void handleStopAutoUnlock()}
                className="inline-flex items-center gap-1 rounded-md border border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--fv-danger)]"
              >
                <Square className="h-2.5 w-2.5" /> Stop
              </button>
            </div>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--fv-border)]">
            <div
              className="h-full rounded-full transition-all duration-300"
              style={{ width: `${Math.max(4, Number(jobState.progress_pct ?? 0))}%`, backgroundColor: 'var(--fv-profit)' }}
            />
          </div>
        </div>
      )}

      {/* Summary Strip — 3 non-overlapping totals */}
      <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Total PDFs</div>
          <div className="tabular-nums mt-0.5 text-[19px] font-semibold text-[var(--fv-ink)]">
            {Number(totals.total || 0).toLocaleString('en-IN')}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Unlocked</div>
          <div className="tabular-nums mt-0.5 text-[19px] font-semibold" style={{ color: 'var(--fv-profit)' }}>
            {Number(totals.parsed || 0).toLocaleString('en-IN')}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Locked</div>
          <div className="flex flex-wrap items-baseline gap-2.5">
            <span className="tabular-nums mt-0.5 text-[19px] font-semibold" style={{ color: totals.needs_password > 0 ? 'var(--fv-gold)' : 'var(--fv-profit)' }}>
              {Number(totals.needs_password || 0).toLocaleString('en-IN')}
            </span>
            {totals.needs_password > 0 && (
              <span className="tabular-nums text-[11px] text-[var(--fv-ink-muted)]">
                {lockedByProduct.bank} Bank · {lockedByProduct.card} Card · {lockedByProduct.cas} CAS
              </span>
            )}
          </div>
        </div>
      </div>

      {notice && (
        <div
          className="rounded-xl border px-3 py-2 text-[12px]"
          style={{
            borderColor: 'color-mix(in srgb, var(--fv-profit) 35%, transparent)',
            backgroundColor: 'var(--fv-profit-soft)',
            color: 'var(--fv-profit)',
          }}
        >
          {notice}
        </div>
      )}
      {err && (
        <div role="alert" className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-rose-500">
          {err}
        </div>
      )}

      {/* Tabs + Filters */}
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap gap-1.5">
          {([
            ['LOCKED', `Locked (${Number(totals.needs_password || 0).toLocaleString('en-IN')})`],
            ['UNLOCKED', `Unlocked (${Number(totals.parsed || 0).toLocaleString('en-IN')})`],
            ['ALL', 'All PDFs'],
            ['BREAKDOWN', 'By Bank & Type'],
          ] as Array<[DocTab, string]>).map(([key, label]) => (
            <button
              key={key}
              type="button"
              onClick={() => {
                if (key === 'LOCKED' && tab === 'LOCKED' && hasFilters) {
                  clearFilters();
                } else {
                  setTab(key);
                }
              }}
              className={tab === key ? 'fv-btn-gold px-3 py-1.5 text-[12px]' : 'fv-btn-secondary px-3 py-1.5 text-[12px]'}
            >
              {label}
            </button>
          ))}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <div className="relative">
            <Search className="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--fv-ink-muted)]" />
            <input
              type="search"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Search bank, card, subject…"
              className="fv-input pl-8 pr-3 py-1.5 text-[12px]"
            />
          </div>
          <select
            value={productFilter}
            onChange={(e) => setProductFilter(e.target.value)}
            aria-label="Filter by document type"
            className="fv-input px-2.5 py-1.5 text-[12px]"
          >
            <option value="ALL">All Types</option>
            <option value="Credit_Card">Credit Card</option>
            <option value="Bank_Account">Bank Account</option>
            <option value="CAS_Portfolio">CAS / Portfolio</option>
          </select>
          <select
            value={bankFilter}
            onChange={(e) => {
              setBankFilter(e.target.value);
              setHighlightedDocId(null);
            }}
            aria-label="Filter by bank"
            className="fv-input px-2.5 py-1.5 text-[12px]"
          >
            <option value="ALL">All Banks</option>
            {bankOptions.map((b) => (
              <option key={b} value={b}>{prettyBank(b)}</option>
            ))}
          </select>
          {hasFilters && (
            <button
              type="button"
              onClick={clearFilters}
              className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1.5 text-[12px] text-[var(--fv-gold)]"
            >
              <X className="h-3.5 w-3.5" />
              Clear
            </button>
          )}
        </div>
      </div>

      {loading && lockedDocs.length === 0 && allDocs.length === 0 ? (
        <div className="flex items-center gap-2 py-6 text-[12.5px] text-[var(--fv-ink-muted)]">
          <Loader2 className="h-4 w-4 animate-spin" /> Loading PDF status…
        </div>
      ) : tab === 'BREAKDOWN' ? (
        <div className="overflow-x-auto">
          <table className="w-full text-left text-[12px]">
            <thead className="border-b border-[var(--fv-border)] text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
              <tr>
                <th className="py-2 pr-3">Bank / Issuer</th>
                <th className="py-2 pr-3">Type</th>
                <th className="py-2 pr-3 text-right">Unlocked</th>
                <th className="py-2 pr-3 text-right">Locked</th>
                <th className="py-2 text-right">Action</th>
              </tr>
            </thead>
            <tbody>
              {breakdownRows.map((row) => (
                <tr key={`${row.bank}-${row.product}`} className="border-b border-[var(--fv-border)]/60">
                  <td className="py-2 pr-3 font-medium text-[var(--fv-ink)]">{prettyBank(row.bank)}</td>
                  <td className="py-2 pr-3 text-[var(--fv-ink-secondary)]">{prettyProduct(row.product)}</td>
                  <td className="tabular-nums py-2 pr-3 text-right font-medium" style={{ color: 'var(--fv-profit)' }}>{row.unlocked}</td>
                  <td className="tabular-nums py-2 pr-3 text-right" style={{ color: row.locked > 0 ? 'var(--fv-gold)' : 'var(--fv-ink-muted)' }}>{row.locked}</td>
                  <td className="py-2 text-right">
                    {row.locked > 0 && (
                      <button
                        type="button"
                        onClick={() => {
                          setBankFilter(row.bank);
                          setProductFilter(row.product);
                          setTab('LOCKED');
                        }}
                        className="text-[11.5px] font-semibold text-[var(--fv-gold)] hover:underline"
                      >
                        Review →
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      ) : tab === 'LOCKED' ? (
        <div ref={lockedListRef} id="vault-locked-pdf-list" className="scroll-mt-4 space-y-3">
          {filteredLocked.length === 0 ? (
            <div className="flex items-center gap-2 rounded-xl border border-[var(--fv-profit)]/30 bg-[var(--fv-profit-soft)] px-3.5 py-3 text-[12.5px] text-[var(--fv-profit)]">
              <CheckCircle2 className="h-4 w-4" />
              No locked PDFs match the current filter.
            </div>
          ) : (
            <>
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="text-[11px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">
                  {groupedLockedRows.length} group(s) · {filteredLocked.length} locked PDF(s)
                </div>
                {hasFilters && (
                  <button
                    type="button"
                    onClick={() => {
                      clearFilters();
                      document.getElementById('vault-pdf-documents')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
                    }}
                    className="fv-btn-secondary inline-flex items-center gap-1.5 px-2.5 py-1 text-[11.5px] text-[var(--fv-gold)]"
                  >
                    <ArrowLeft className="h-3.5 w-3.5" />
                    All Locked ({Number(totals.needs_password || 0).toLocaleString('en-IN')})
                  </button>
                )}
              </div>

              <div className="space-y-2.5">
                {groupedLockedRows.map((group) => {
                  const rep = group.representative;
                  const count = group.docs.length;
                  const expanded = Boolean(expandedGroups[group.key]);
                  const periodText =
                    group.minPeriod && group.maxPeriod && group.minPeriod !== group.maxPeriod
                      ? `${group.minPeriod} → ${group.maxPeriod}`
                      : group.maxPeriod || group.minPeriod;
                  return (
                    <div
                      key={group.key}
                      className="fv-subcard space-y-2.5 p-3.5 text-[12px] transition"
                      style={
                        highlightedDocId === rep.id
                          ? { borderColor: 'var(--fv-gold)', boxShadow: '0 0 0 1px color-mix(in srgb, var(--fv-gold) 40%, transparent)' }
                          : undefined
                      }
                    >
                      <div className="flex flex-wrap items-start justify-between gap-3">
                        <div className="min-w-0 flex-1 space-y-1">
                          <div className="flex flex-wrap items-center gap-2">
                            <FileLock2 className="h-3.5 w-3.5 shrink-0 text-[var(--fv-gold)]" />
                            <span className="font-semibold text-[var(--fv-ink)]">
                              {group.issuerName} · {group.cardOrAccountName}
                              {group.last4 ? ` (**${group.last4})` : ''}
                            </span>
                            <span className="rounded-full bg-[var(--fv-gold-soft)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--fv-gold)]">
                              {count} locked
                            </span>
                            {periodText && (
                              <span className="tabular-nums rounded bg-[var(--fv-elevated)] px-1.5 py-0.5 text-[10.5px] text-[var(--fv-ink-muted)]">
                                {periodText}
                              </span>
                            )}
                          </div>
                          <div className="truncate text-[11.5px] text-[var(--fv-ink-secondary)]">
                            {rep.source_subject || rep.file_name || `Statement #${rep.id}`}
                          </div>
                          {group.sampleHint && (
                            <div className="rounded-lg bg-[var(--fv-elevated)]/80 px-2.5 py-1.5 text-[11px] text-[var(--fv-ink-secondary)]">
                              <strong className="text-[var(--fv-gold)]">Hint:</strong> {group.sampleHint}
                            </div>
                          )}
                        </div>

                        <div className="flex shrink-0 flex-col items-end gap-1.5">
                          <form
                            onSubmit={(e) => {
                              e.preventDefault();
                              void handleUnlockOne(rep.id);
                            }}
                            className="flex items-center gap-1.5"
                          >
                            <div className="relative">
                              <input
                                ref={(el) => { pwInputRefs.current[rep.id] = el; }}
                                type={showPasswords[rep.id] ? 'text' : 'password'}
                                autoComplete="off"
                                value={passwords[rep.id] || ''}
                                onChange={(e) => setPasswords((prev) => ({ ...prev, [rep.id]: e.target.value }))}
                                placeholder="PDF password"
                                aria-label={`Password for ${group.issuerName} ${group.cardOrAccountName}`}
                                className="fv-input w-44 py-1 pl-2.5 pr-7 text-[11.5px]"
                              />
                              <button
                                type="button"
                                onClick={() => setShowPasswords((prev) => ({ ...prev, [rep.id]: !prev[rep.id] }))}
                                aria-label={showPasswords[rep.id] ? 'Hide password' : 'Show password'}
                                className="absolute right-2 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                              >
                                {showPasswords[rep.id] ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                              </button>
                            </div>
                            <button
                              type="submit"
                              disabled={unlockingId === rep.id || !(passwords[rep.id] || '').trim()}
                              className="fv-btn-primary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                            >
                              {unlockingId === rep.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <KeyRound className="h-3 w-3" />}
                              {count > 1 ? `Unlock All (${count})` : 'Unlock'}
                            </button>
                          </form>
                          {count > 1 && (
                            <button
                              type="button"
                              onClick={() => setExpandedGroups((prev) => ({ ...prev, [group.key]: !prev[group.key] }))}
                              className="inline-flex items-center gap-1 text-[11px] text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                            >
                              {expanded ? <ChevronUp className="h-3 w-3" /> : <ChevronDown className="h-3 w-3" />}
                              {expanded ? 'Hide files' : `Show ${count} files`}
                            </button>
                          )}
                        </div>
                      </div>

                      {expanded && count > 1 && (
                        <div className="space-y-1.5 border-t border-[var(--fv-border)]/70 pt-2">
                          {group.docs.map((doc) => (
                            <div key={doc.id} className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-[var(--fv-elevated)]/45 px-2.5 py-1.5 text-[11.5px]">
                              <div className="min-w-0 flex-1 truncate text-[var(--fv-ink-secondary)]">
                                <span className="tabular-nums mr-2 text-[var(--fv-ink-muted)]">{doc.period_ym}</span>
                                {doc.source_subject || doc.file_name || `Statement #${doc.id}`}
                              </div>
                              <form
                                onSubmit={(e) => {
                                  e.preventDefault();
                                  void handleUnlockOne(doc.id);
                                }}
                                className="flex shrink-0 items-center gap-1.5"
                              >
                                <div className="relative">
                                  <input
                                    type={showPasswords[doc.id] ? 'text' : 'password'}
                                    autoComplete="off"
                                    value={passwords[doc.id] || ''}
                                    onChange={(e) => setPasswords((prev) => ({ ...prev, [doc.id]: e.target.value }))}
                                    placeholder="Different pw"
                                    aria-label={`Password for ${doc.file_name || doc.id}`}
                                    className="fv-input w-32 py-0.5 pl-2 pr-6 text-[11px]"
                                  />
                                  <button
                                    type="button"
                                    onClick={() => setShowPasswords((prev) => ({ ...prev, [doc.id]: !prev[doc.id] }))}
                                    aria-label={showPasswords[doc.id] ? 'Hide password' : 'Show password'}
                                    className="absolute right-1.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                                  >
                                    {showPasswords[doc.id] ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                                  </button>
                                </div>
                                <button
                                  type="submit"
                                  disabled={unlockingId === doc.id || !(passwords[doc.id] || '').trim()}
                                  className="fv-btn-secondary px-2 py-0.5 text-[11px]"
                                >
                                  {unlockingId === doc.id ? '…' : 'Unlock'}
                                </button>
                              </form>
                            </div>
                          ))}
                        </div>
                      )}
                    </div>
                  );
                })}
              </div>
            </>
          )}
        </div>
      ) : allDocs.length === 0 ? (
        <div className="py-6 text-[12.5px] text-[var(--fv-ink-muted)]">No PDFs match the current filter.</div>
      ) : (
        <div className="max-h-[460px] overflow-y-auto overflow-x-auto pr-1">
          <table className="w-full text-left text-[12px]">
            <thead className="border-b border-[var(--fv-border)] text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
              <tr>
                <th className="py-2 pr-3">Status</th>
                <th className="py-2 pr-3">Bank / Issuer</th>
                <th className="py-2 pr-3">Type</th>
                <th className="py-2 pr-3">Period</th>
                <th className="py-2">Document</th>
              </tr>
            </thead>
            <tbody>
              {allDocs.map((doc) => {
                const isUnlocked = doc.status === 'PARSED';
                return (
                  <tr key={doc.id} className="border-b border-[var(--fv-border)]/60">
                    <td className="py-2 pr-3">
                      <span
                        className="inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                        style={{
                          backgroundColor: isUnlocked ? 'var(--fv-profit-soft)' : 'var(--fv-gold-soft)',
                          color: isUnlocked ? 'var(--fv-profit)' : 'var(--fv-gold)',
                        }}
                      >
                        {isUnlocked ? <Unlock className="h-3 w-3" /> : <FileLock2 className="h-3 w-3" />}
                        {isUnlocked ? 'Unlocked' : 'Locked'}
                      </span>
                    </td>
                    <td className="py-2 pr-3 font-medium text-[var(--fv-ink)]">{prettyBank(doc.bank_name)}</td>
                    <td className="py-2 pr-3 text-[var(--fv-ink-secondary)]">{prettyProduct(doc.product_name)}</td>
                    <td className="tabular-nums py-2 pr-3 text-[var(--fv-ink-muted)]">{doc.period_ym}</td>
                    <td className="max-w-[360px] truncate py-2 text-[var(--fv-ink-secondary)]">
                      <FileText className="mr-1.5 inline h-3 w-3 opacity-60" />
                      {doc.source_subject || doc.file_name || `Statement #${doc.id}`}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}

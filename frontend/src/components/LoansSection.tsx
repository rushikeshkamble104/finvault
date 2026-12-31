import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  Calculator,
  CheckCircle2,
  Copy,
  Download,
  Edit2,
  ExternalLink,
  Eye,
  EyeOff,
  FileText,
  Landmark,
  Loader2,
  Mail,
  Paperclip,
  Plus,
  RefreshCw,
  Search,
  Settings2,
  Trash2,
  Upload,
  X,
} from 'lucide-react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Legend,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api, formatCompactINR, formatINR } from '../api/client';
import { LoanAiAdvisorModal } from './LoanAiAdvisorModal';
import {
  LoanDocumentRow,
  LoanInput,
  LoanRecord,
  LoanSummary,
  LoanType,
  SelfMailConfigStatus,
  SelfMailSendResult,
} from '../types/finance';

interface LoansSectionProps {
  onChanged?: () => void;
}

const LOAN_TYPE_LABELS: Record<LoanType, string> = {
  HOME: 'Home Loan',
  CAR: 'Car / Auto Loan',
  PERSONAL: 'Personal Loan',
  EDUCATION: 'Education Loan',
  GOLD: 'Gold Loan',
  CREDIT_CARD_EMI: 'Credit Card EMI',
  OTHER: 'Other Loan',
};

const EMPTY_FORM: LoanInput = {
  lender: '',
  loanType: 'OTHER',
  accountRef: '',
  principalAmount: null,
  outstandingBalance: null,
  interestRate: null,
  emiAmount: null,
  tenureMonths: null,
  remainingMonths: null,
  startDate: null,
  nextDueDate: null,
  status: 'ACTIVE',
  needsReview: false,
  reviewReason: null,
  verifiedByUser: true,
  notes: '',
};

function numOrNull(raw: string): number | null {
  const t = raw.trim();
  if (!t) return null;
  const n = Number(t);
  return Number.isFinite(n) ? n : null;
}

type LoanDocFilterGroup = 'ALL' | 'AGREEMENT' | 'STATEMENT' | 'OTHER';

function classifyLoanDoc(doc: LoanDocumentRow): { group: Exclude<LoanDocFilterGroup, 'ALL'>; badge: string } {
  const hay = `${doc.label || ''} ${doc.source_subject || ''} ${doc.product_name || ''}`.toLowerCase();
  if (/(sanction|arrangement)/.test(hay)) return { group: 'AGREEMENT', badge: 'Sanction' };
  if (/(key fact|\bkfs\b)/.test(hay)) return { group: 'AGREEMENT', badge: 'KFS' };
  if (/(agreement|contract|mitc|terms)/.test(hay)) return { group: 'AGREEMENT', badge: 'Agreement' };
  if (/(policy|welcome|loan_document)/.test(hay)) return { group: 'AGREEMENT', badge: 'Policy' };
  if (/(amortiz|repayment|schedule)/.test(hay)) return { group: 'AGREEMENT', badge: 'Schedule' };
  if (/(no dues|\bnoc\b|closure|foreclos)/.test(hay)) return { group: 'AGREEMENT', badge: 'No Dues' };
  if (/certificate/.test(hay)) return { group: 'AGREEMENT', badge: 'Certificate' };
  if (/(statement|e-account|relationship summary|emi letter)/.test(hay)) return { group: 'STATEMENT', badge: 'Statement' };
  return { group: 'OTHER', badge: 'Document' };
}

export function LoansSection({ onChanged }: LoansSectionProps) {
  const [loans, setLoans] = useState<LoanRecord[]>([]);
  const [summary, setSummary] = useState<LoanSummary | null>(null);
  const [loading, setLoading] = useState(true);
  const [scanning, setScanning] = useState(false);
  const [notice, setNotice] = useState<{ kind: 'ok' | 'err' | 'warn'; text: string } | null>(null);

  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [form, setForm] = useState<LoanInput>(EMPTY_FORM);
  const [sendSelfMail, setSendSelfMail] = useState(true);
  const [saving, setSaving] = useState(false);

  const [mailResult, setMailResult] = useState<SelfMailSendResult | null>(null);
  const [smtpOpen, setSmtpOpen] = useState(false);
  const [smtpConfig, setSmtpConfig] = useState<SelfMailConfigStatus | null>(null);
  const [installingCli, setInstallingCli] = useState(false);
  const [smtpHost, setSmtpHost] = useState('smtp.gmail.com');
  const [smtpPort, setSmtpPort] = useState('465');
  const [smtpUser, setSmtpUser] = useState('');
  const [smtpPassword, setSmtpPassword] = useState('');
  const [smtpRecipient, setSmtpRecipient] = useState('');
  const [smtpSaving, setSmtpSaving] = useState(false);

  const [expandedDocsLoanId, setExpandedDocsLoanId] = useState<number | null>(null);
  const [loanDocsMap, setLoanDocsMap] = useState<Record<number, LoanDocumentRow[]>>({});
  const [docsLoadingId, setDocsLoadingId] = useState<number | null>(null);
  const [docFilterType, setDocFilterType] = useState<LoanDocFilterGroup>('ALL');
  const [docFilterQuery, setDocFilterQuery] = useState('');
  const [docFilterYear, setDocFilterYear] = useState('ALL');
  const [attachingLoanId, setAttachingLoanId] = useState<number | null>(null);
  const [attachPw, setAttachPw] = useState('');
  const [showAttachPw, setShowAttachPw] = useState(false);
  const attachTargetLoanIdRef = useRef<number | null>(null);
  const filePickRef = useRef<HTMLInputElement>(null);

  const [viewerDoc, setViewerDoc] = useState<{
    id: number;
    label: string;
    loanId: number;
    url: string | null;
    loading: boolean;
    locked: boolean;
    passwordHint?: string;
    error?: string;
  } | null>(null);
  const [viewerPw, setViewerPw] = useState('');
  const [showViewerPw, setShowViewerPw] = useState(false);
  const [viewerUnlocking, setViewerUnlocking] = useState(false);
  const [advisorLoan, setAdvisorLoan] = useState<LoanRecord | null>(null);

  const closeViewer = () => {
    setViewerDoc((prev) => {
      if (prev?.url) URL.revokeObjectURL(prev.url);
      return null;
    });
    setViewerPw('');
    setShowViewerPw(false);
  };

  useEffect(() => () => {
    if (viewerDoc?.url) URL.revokeObjectURL(viewerDoc.url);
  }, [viewerDoc?.url]);

  const loadDocsForLoan = async (loanId: number) => {
    setDocsLoadingId(loanId);
    try {
      const docs = await api.listLoanDocuments(loanId);
      setLoanDocsMap((prev) => ({ ...prev, [loanId]: docs }));
    } catch {
      setLoanDocsMap((prev) => ({ ...prev, [loanId]: [] }));
    } finally {
      setDocsLoadingId(null);
    }
  };

  const toggleLoanDocs = (loanId: number) => {
    if (expandedDocsLoanId === loanId) {
      setExpandedDocsLoanId(null);
      return;
    }
    setDocFilterType('ALL');
    setDocFilterQuery('');
    setDocFilterYear('ALL');
    setExpandedDocsLoanId(loanId);
    void loadDocsForLoan(loanId);
  };

  const openPdfViewer = async (loanId: number, doc: LoanDocumentRow) => {
    setViewerPw('');
    setShowViewerPw(false);
    setViewerDoc((prev) => {
      if (prev?.url) URL.revokeObjectURL(prev.url);
      return { id: doc.id, label: doc.label || doc.source_subject || `Document #${doc.id}`, loanId, url: null, loading: true, locked: false };
    });
    const res = await api.fetchDocumentPdfBlob(doc.id);
    if (res.ok) {
      const objUrl = URL.createObjectURL(res.blob);
      setViewerDoc({ id: doc.id, label: doc.label || `Document #${doc.id}`, loanId, url: objUrl, loading: false, locked: false });
    } else {
      setViewerDoc({
        id: doc.id,
        label: doc.label || `Document #${doc.id}`,
        loanId,
        url: null,
        loading: false,
        locked: res.locked,
        passwordHint: res.passwordHint,
        error: res.error,
      });
    }
  };

  const handleUnlockAndView = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!viewerDoc || !viewerPw.trim()) return;
    setViewerUnlocking(true);
    try {
      await api.unlockLockedDocument(viewerDoc.id, viewerPw.trim());
      const res = await api.fetchDocumentPdfBlob(viewerDoc.id);
      if (res.ok) {
        const objUrl = URL.createObjectURL(res.blob);
        setViewerDoc({ ...viewerDoc, url: objUrl, locked: false, error: undefined });
        void loadDocsForLoan(viewerDoc.loanId);
        void load();
      } else {
        setViewerDoc({ ...viewerDoc, error: res.error });
      }
    } catch (ex) {
      setViewerDoc({ ...viewerDoc, error: ex instanceof Error ? ex.message : 'Incorrect password.' });
    } finally {
      setViewerUnlocking(false);
    }
  };

  const handleAttachFile = async (loanId: number, file: File | null) => {
    if (!file) return;
    setAttachingLoanId(loanId);
    try {
      const res = await api.attachLoanDocument(loanId, file, { password: attachPw.trim() || undefined });
      setLoanDocsMap((prev) => ({ ...prev, [loanId]: res.documents }));
      setAttachPw('');
      setNotice({ kind: res.status === 'PARSED' ? 'ok' : 'warn', text: `${file.name}: ${res.message}` });
      void load();
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Could not attach PDF.' });
    } finally {
      setAttachingLoanId(null);
      if (filePickRef.current) filePickRef.current.value = '';
    }
  };

  const weightedRate = useMemo(() => {
    let w = 0;
    let total = 0;
    let simpleSum = 0;
    let simpleCount = 0;
    for (const l of loans) {
      if (l.status !== 'ACTIVE' || l.interest_rate == null || Number(l.interest_rate) <= 0) continue;
      const r = Number(l.interest_rate);
      const bal = Number(l.outstanding_balance ?? l.principal_amount ?? 0);
      simpleSum += r;
      simpleCount++;
      if (bal > 0) {
        w += r * bal;
        total += bal;
      }
    }
    if (total > 0) return w / total;
    return simpleCount > 0 ? simpleSum / simpleCount : null;
  }, [loans]);

  const LOAN_COLORS = ['#9E2A47', '#D8B168', '#569E7E', '#6D88C5', '#C9645B', '#8E73B8', '#C87D55'];

  const loanTotals = useMemo(() => {
    let originalTotal = 0;
    let paidTotal = 0;
    let remainingTotal = 0;
    let missingPrincipalCount = 0;
    for (const l of loans) {
      if (l.status !== 'ACTIVE') continue;
      const p = l.principal_amount != null ? Number(l.principal_amount) : null;
      const r = l.outstanding_balance != null ? Number(l.outstanding_balance) : 0;
      remainingTotal += r;
      if (p != null && p > 0) {
        originalTotal += p;
        paidTotal += Math.max(0, p - r);
      } else {
        missingPrincipalCount++;
      }
    }
    const paidPct = originalTotal > 0 ? Math.min(100, (paidTotal / originalTotal) * 100) : null;
    return { originalTotal, paidTotal, remainingTotal, missingPrincipalCount, paidPct };
  }, [loans]);

  const donutChartData = useMemo(
    () =>
      loans
        .filter((l) => l.status === 'ACTIVE' && Number(l.outstanding_balance ?? 0) > 0)
        .map((l) => ({
          name: l.account_ref || l.lender,
          value: Number(l.outstanding_balance ?? 0),
          emi: l.emi_amount != null ? Number(l.emi_amount) : null,
          rate: l.interest_rate != null ? Number(l.interest_rate) : null,
        })),
    [loans]
  );

  const balanceChartData = useMemo(
    () =>
      loans
        .filter((l) => l.status === 'ACTIVE' && (Number(l.outstanding_balance ?? 0) > 0 || Number(l.principal_amount ?? 0) > 0))
        .map((l) => {
          const hasPrincipal = l.principal_amount != null && Number(l.principal_amount) > 0;
          const principal = hasPrincipal ? Number(l.principal_amount) : 0;
          const remaining = Number(l.outstanding_balance ?? 0);
          const paid = hasPrincipal && remaining >= 0 ? Math.max(0, principal - remaining) : 0;
          const shortName = (l.account_ref || l.lender).slice(0, 18);
          return { name: shortName, Remaining: remaining, Paid: paid, hasPrincipal };
        }),
    [loans]
  );

  const emiChartData = useMemo(
    () =>
      loans
        .filter((l) => l.status === 'ACTIVE' && Number(l.emi_amount ?? 0) > 0)
        .map((l) => ({
          name: (l.account_ref || l.lender).slice(0, 18),
          EMI: Number(l.emi_amount ?? 0),
          rate: l.interest_rate != null ? Number(l.interest_rate) : null,
        })),
    [loans]
  );

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [rows, sum] = await Promise.all([api.getLoans(), api.getLoanSummary()]);
      setLoans(Array.isArray(rows) ? rows : []);
      setSummary(sum);
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Unable to load loans.' });
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const loadSmtpConfig = useCallback(async () => {
    try {
      const cfg = await api.getSelfMailConfig();
      setSmtpConfig(cfg);
      setSmtpHost(cfg.smtpHost || 'smtp.gmail.com');
      setSmtpPort(String(cfg.smtpPort || 465));
      setSmtpUser(cfg.smtpUser || cfg.recipientEmail || '');
      setSmtpRecipient(cfg.recipientEmail || '');
      setSmtpPassword('');
    } catch {
      // ignore
    }
  }, []);

  const openAdd = () => {
    setEditingId(null);
    setForm(EMPTY_FORM);
    setSendSelfMail(true);
    setModalOpen(true);
  };

  const openEdit = (l: LoanRecord) => {
    setEditingId(l.id);
    setForm({
      lender: l.lender,
      loanType: l.loan_type,
      accountRef: l.account_ref || '',
      principalAmount: l.principal_amount != null ? Number(l.principal_amount) : null,
      outstandingBalance: l.outstanding_balance != null ? Number(l.outstanding_balance) : null,
      interestRate: l.interest_rate != null ? Number(l.interest_rate) : null,
      emiAmount: l.emi_amount != null ? Number(l.emi_amount) : null,
      tenureMonths: l.tenure_months ?? null,
      remainingMonths: l.remaining_months ?? null,
      startDate: l.start_date || null,
      nextDueDate: l.next_due_date || null,
      status: l.status === 'REVIEW' ? 'ACTIVE' : l.status,
      needsReview: false,
      reviewReason: null,
      verifiedByUser: true,
      notes: l.notes || '',
    });
    setSendSelfMail(true);
    setModalOpen(true);
  };

  const handleScanMail = async () => {
    setScanning(true);
    setNotice(null);
    try {
      const res = await api.detectLoansFromMail();
      setNotice({
        kind: 'ok',
        text: `Scanned ${res.scannedEmails} loan/EMI emails · ignored ${res.skippedPromotions} promo/offer emails · updated ${res.loansDetectedOrUpdated} loan(s) · applied ${res.selfUpdatesApplied} self-mail update(s).`,
      });
      await load();
      onChanged?.();
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Loan mail scan failed.' });
    } finally {
      setScanning(false);
    }
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form.lender.trim()) {
      setNotice({ kind: 'err', text: 'Lender name is required.' });
      return;
    }
    setSaving(true);
    setNotice(null);
    try {
      const payload: LoanInput = {
        ...form,
        lender: form.lender.trim(),
        accountRef: form.accountRef?.trim() || null,
        notes: form.notes?.trim() || null,
        verifiedByUser: true,
        needsReview: false,
      };
      const saved =
        editingId != null
          ? await api.updateLoan(editingId, payload)
          : await api.createLoan(payload);
      setModalOpen(false);
      await load();
      onChanged?.();

      if (sendSelfMail) {
        try {
          const outcome = await api.sendSelfUpdateMail({ entity: 'LOAN', entityId: saved.id });
          setMailResult(outcome);
          setNotice({
            kind: outcome.sent ? 'ok' : 'warn',
            text: outcome.message,
          });
          await load();
        } catch (mailEx) {
          setNotice({
            kind: 'warn',
            text: `Loan saved, but self-update email failed: ${mailEx instanceof Error ? mailEx.message : 'unknown error'}`,
          });
        }
      } else {
        setNotice({ kind: 'ok', text: `Saved ${saved.lender}${saved.account_ref ? ` · ${saved.account_ref}` : ''}.` });
      }
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Could not save loan.' });
    } finally {
      setSaving(false);
    }
  };

  const handleVerify = async (l: LoanRecord) => {
    try {
      await api.verifyLoan(l.id);
      setNotice({ kind: 'ok', text: `Marked ${l.account_ref || l.lender} as verified.` });
      await load();
      onChanged?.();
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Could not verify loan.' });
    }
  };

  const handleSendSelfMailOnly = async (l: LoanRecord) => {
    try {
      const outcome = await api.sendSelfUpdateMail({ entity: 'LOAN', entityId: l.id });
      setMailResult(outcome);
      setNotice({ kind: outcome.sent ? 'ok' : 'warn', text: outcome.message });
      await load();
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Could not prepare self-update email.' });
    }
  };

  const handleDelete = async (l: LoanRecord) => {
    if (!window.confirm(`Delete loan "${l.account_ref || l.lender}"?`)) return;
    try {
      await api.deleteLoan(l.id);
      setNotice({ kind: 'ok', text: `Deleted ${l.account_ref || l.lender}.` });
      await load();
      onChanged?.();
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Could not delete loan.' });
    }
  };

  const downloadEml = (res: SelfMailSendResult) => {
    const blob = new Blob([res.emlContent], { type: 'message/rfc822;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    a.href = url;
    a.download = res.emlFileName || 'finvault-update.eml';
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    URL.revokeObjectURL(url);
  };

  const handleSaveSmtp = async (e: React.FormEvent) => {
    e.preventDefault();
    setSmtpSaving(true);
    try {
      const updated = await api.saveSelfMailConfig({
        smtpHost: smtpHost.trim(),
        smtpPort: Number(smtpPort) || 465,
        smtpUser: smtpUser.trim(),
        smtpPassword: smtpPassword.trim() || undefined,
        recipientEmail: smtpRecipient.trim() || smtpUser.trim(),
      });
      setSmtpConfig(updated);
      setSmtpPassword('');
      setNotice({ kind: 'ok', text: 'Encrypted SMTP credentials saved for automatic self-update emails.' });
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Failed to save SMTP config.' });
    } finally {
      setSmtpSaving(false);
    }
  };

  const handleTestSmtp = async () => {
    setSmtpSaving(true);
    try {
      const res = await api.testSelfMailConfig();
      setMailResult(res);
      setNotice({ kind: res.sent ? 'ok' : 'warn', text: res.message });
    } catch (ex) {
      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'SMTP test failed.' });
    } finally {
      setSmtpSaving(false);
    }
  };

  return (
    <section id="portfolio-loans" className="fv-card scroll-mt-5 p-5 space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="flex items-start gap-2.5">
          <div
            style={{ backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)' }}
            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg"
          >
            <Landmark className="h-4 w-4" />
          </div>
          <div>
            <h2 className="text-[15px] font-semibold text-[var(--fv-ink)]">Loans &amp; Liabilities</h2>
            <p className="text-[12px] text-[var(--fv-ink-muted)]">
              Tracks active loans &amp; EMIs deducting from Net Worth. Ambiguous mail entries are flagged for review — missing numbers are never guessed.
            </p>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            onClick={() => void handleScanMail()}
            disabled={scanning}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            {scanning ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
            Detect from Mail
          </button>
          <button
            type="button"
            onClick={() => {
              setSmtpOpen(true);
              void loadSmtpConfig();
            }}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <Settings2 className="h-3.5 w-3.5" />
            Self-Mail Setup
          </button>
          <button
            type="button"
            onClick={openAdd}
            className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <Plus className="h-3.5 w-3.5" />
            Add Loan
          </button>
        </div>
      </div>

      {/* KPI Strip — clearly separates Original Loan Amount, Principal Paid, and Remaining Balance */}
      <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3 lg:grid-cols-5">
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Total Loan Amount</div>
          <div className="tabular-nums mt-0.5 text-[18px] font-semibold text-[var(--fv-ink)]">
            {loanTotals.originalTotal > 0 ? formatINR(loanTotals.originalTotal) : '—'}
          </div>
          {loanTotals.missingPrincipalCount > 0 && (
            <div className="mt-0.5 text-[10px] text-[var(--fv-gold)]">
              {loanTotals.missingPrincipalCount} loan missing principal
            </div>
          )}
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Principal Paid</div>
          <div
            className="tabular-nums mt-0.5 text-[18px] font-semibold"
            style={{ color: loanTotals.paidTotal > 0 ? 'var(--fv-profit)' : 'var(--fv-ink-muted)' }}
          >
            {loanTotals.originalTotal > 0 ? formatINR(loanTotals.paidTotal) : '—'}
          </div>
          {loanTotals.paidPct != null && (
            <div className="mt-0.5 text-[10px] font-medium text-[var(--fv-profit)] tabular-nums">
              {loanTotals.paidPct.toFixed(1)}% repaid
            </div>
          )}
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Remaining Balance</div>
          <div
            className="tabular-nums mt-0.5 text-[18px] font-semibold"
            style={{ color: Number(summary?.totalLiabilities ?? 0) > 0 ? 'var(--fv-danger)' : 'var(--fv-ink)' }}
          >
            {formatINR(summary?.totalLiabilities ?? 0)}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Monthly EMI</div>
          <div className="tabular-nums mt-0.5 text-[18px] font-semibold text-[var(--fv-ink)]">
            {formatINR(summary?.totalMonthlyEmi ?? 0)}
          </div>
          {weightedRate != null && (
            <div className="mt-0.5 text-[10px] text-[var(--fv-gold)] tabular-nums">
              Avg {weightedRate.toFixed(2)}% p.a.
            </div>
          )}
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Active / Review</div>
          <div className="tabular-nums mt-0.5 text-[18px] font-semibold text-[var(--fv-ink)]">
            {summary?.activeLoans ?? 0}
            {(summary?.needsReviewCount ?? 0) > 0 && (
              <span className="ml-1.5 text-[12px] font-medium text-[var(--fv-gold)]">
                ({summary?.needsReviewCount} review)
              </span>
            )}
          </div>
        </div>
      </div>

      {/* Loan Analytics Charts: Circle/Donut Share + Paid vs Remaining + EMI Comparison */}
      {(donutChartData.length > 0 || balanceChartData.length > 0 || emiChartData.length > 0) && (
        <div className="grid grid-cols-1 gap-3 lg:grid-cols-2 xl:grid-cols-3">
          {donutChartData.length > 0 && (
            <div className="fv-subcard p-3.5">
              <div className="mb-2 text-[11px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                All Loans Share (Remaining)
              </div>
              <div className="h-52">
                <ResponsiveContainer width="100%" height="100%">
                  <PieChart>
                    <Pie
                      data={donutChartData}
                      dataKey="value"
                      nameKey="name"
                      cx="50%"
                      cy="50%"
                      innerRadius={48}
                      outerRadius={74}
                      paddingAngle={2}
                      stroke="none"
                    >
                      {donutChartData.map((_, idx) => (
                        <Cell key={idx} fill={LOAN_COLORS[idx % LOAN_COLORS.length]} />
                      ))}
                    </Pie>
                    <Tooltip
                      formatter={(val: number, name: string, item) => {
                        const total = donutChartData.reduce((s, d) => s + d.value, 0);
                        const share = total > 0 ? ((val / total) * 100).toFixed(1) : '0.0';
                        const r = item?.payload?.rate;
                        return [`${formatINR(val)} (${share}%)${r != null ? ` · ${r}% p.a.` : ''}`, name];
                      }}
                      contentStyle={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)', borderRadius: 10, fontSize: 12 }}
                    />
                    <Legend wrapperStyle={{ fontSize: 10.5 }} />
                  </PieChart>
                </ResponsiveContainer>
              </div>
            </div>
          )}
          {balanceChartData.length > 0 && (
            <div className="fv-subcard p-3.5">
              <div className="mb-2 text-[11px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                Paid vs Outstanding Balance
              </div>
              <div className="h-52">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={balanceChartData} margin={{ top: 6, right: 8, left: 0, bottom: 4 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                    <XAxis dataKey="name" tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} />
                    <YAxis tickFormatter={(v) => formatCompactINR(v)} tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} width={58} />
                    <Tooltip
                      formatter={(val: number, key: string, item) => {
                        if (key === 'Paid' && !item?.payload?.hasPrincipal) return ['Principal not set', key];
                        return [formatINR(val), key];
                      }}
                      contentStyle={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)', borderRadius: 10, fontSize: 12 }}
                    />
                    <Legend wrapperStyle={{ fontSize: 11 }} />
                    <Bar dataKey="Paid" stackId="a" fill="var(--fv-profit)" radius={[0, 0, 0, 0]} />
                    <Bar dataKey="Remaining" stackId="a" fill="var(--fv-danger)" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          )}
          {emiChartData.length > 0 && (
            <div className="fv-subcard p-3.5">
              <div className="mb-2 text-[11px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                Monthly EMI &amp; Rate Comparison
              </div>
              <div className="h-52">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={emiChartData} margin={{ top: 6, right: 8, left: 0, bottom: 4 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                    <XAxis dataKey="name" tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} />
                    <YAxis tickFormatter={(v) => formatCompactINR(v)} tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} width={58} />
                    <Tooltip
                      formatter={(val: number, _name, item) => {
                        const r = item?.payload?.rate;
                        return [r != null ? `${formatINR(val)} / mo (${r}% p.a.)` : `${formatINR(val)} / mo`, 'EMI'];
                      }}
                      contentStyle={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)', borderRadius: 10, fontSize: 12 }}
                    />
                    <Bar dataKey="EMI" radius={[6, 6, 0, 0]}>
                      {emiChartData.map((_, idx) => (
                        <Cell key={idx} fill={LOAN_COLORS[idx % LOAN_COLORS.length]} />
                      ))}
                    </Bar>
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </div>
          )}
        </div>
      )}

      {notice && (
        <div
          className="rounded-xl border px-3.5 py-2.5 text-[12px]"
          style={{
            borderColor:
              notice.kind === 'ok'
                ? 'var(--fv-profit)'
                : notice.kind === 'warn'
                  ? 'var(--fv-gold)'
                  : 'var(--fv-danger)',
            backgroundColor:
              notice.kind === 'ok'
                ? 'var(--fv-profit-soft)'
                : notice.kind === 'warn'
                  ? 'var(--fv-gold-soft)'
                  : 'var(--fv-danger-soft)',
            color:
              notice.kind === 'ok'
                ? 'var(--fv-profit)'
                : notice.kind === 'warn'
                  ? 'var(--fv-gold)'
                  : 'var(--fv-danger)',
          }}
        >
          {notice.text}
        </div>
      )}

      {/* Honest Self-Mail Action Bar */}
      {mailResult && (
        <div className="fv-subcard flex flex-wrap items-center justify-between gap-2.5 p-3 text-[12px]">
          <div className="min-w-0 flex-1 space-y-0.5">
            <div className="flex items-center gap-1.5 font-semibold text-[var(--fv-ink)]">
              <Mail className="h-3.5 w-3.5 text-[var(--fv-gold)]" />
              {mailResult.sent
                ? 'Sent via MailCraft'
                : mailResult.queued
                  ? 'Queued in MailCraft Outbox'
                  : mailResult.mailcraftOpen
                    ? 'Close MailCraft to send'
                    : 'MailCraft Self-Update'}
            </div>
            <div className="truncate text-[11.5px] text-[var(--fv-ink-muted)]">
              To: {mailResult.recipient} · {mailResult.subject}
            </div>
          </div>
          <div className="flex flex-wrap items-center gap-1.5">
            {mailResult.needsCliInstall && (
              <button
                type="button"
                disabled={installingCli}
                onClick={async () => {
                  setInstallingCli(true);
                  try {
                    await api.installMailCraft('cli');
                    setNotice({ kind: 'ok', text: 'Installing MailCraft CLI… try Self-Mail again in ~10s.' });
                  } catch (ex) {
                    setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Install failed.' });
                  } finally {
                    setInstallingCli(false);
                  }
                }}
                className="fv-btn-primary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
              >
                {installingCli ? <Loader2 className="h-3 w-3 animate-spin" /> : null}
                Install MailCraft CLI
              </button>
            )}
            <button
              type="button"
              onClick={() => {
                void api.openMailCraft().catch(() => {
                  window.location.href = mailResult.mailtoUrl;
                });
              }}
              className="fv-btn-primary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
            >
              <ExternalLink className="h-3 w-3" /> Open MailCraft
            </button>
            <button
              type="button"
              onClick={() => downloadEml(mailResult)}
              className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
            >
              <Download className="h-3 w-3" /> .eml
            </button>
            <button
              type="button"
              onClick={() => {
                void navigator.clipboard?.writeText(mailResult.emlContent);
                setNotice({ kind: 'ok', text: 'Copied self-update email payload.' });
              }}
              className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
            >
              <Copy className="h-3 w-3" /> Copy
            </button>
            <button
              type="button"
              onClick={() => setMailResult(null)}
              className="rounded p-1 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
              aria-label="Dismiss mail bar"
            >
              <X className="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      )}

      {/* Loans List */}
      {loading ? (
        <div className="flex items-center gap-2 py-5 text-[12.5px] text-[var(--fv-ink-muted)]">
          <Loader2 className="h-4 w-4 animate-spin" /> Loading loans…
        </div>
      ) : loans.length === 0 ? (
        <div className="rounded-xl border border-dashed border-[var(--fv-border-strong)] p-5 text-center text-[12.5px] text-[var(--fv-ink-muted)]">
          No loans recorded yet. Click <strong className="text-[var(--fv-ink)]">Detect from Mail</strong> to scan real loan bills &amp; EMIs (ignoring promotional offers) or add one manually.
        </div>
      ) : (
        <div className="space-y-2.5">
          {loans.map((l) => (
            <div key={l.id} className="fv-subcard space-y-2 p-3.5 text-[12.5px]">
              <div className="flex flex-wrap items-start justify-between gap-2">
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-semibold text-[var(--fv-ink)]">
                      {l.lender}
                      {l.account_ref ? ` · ${l.account_ref}` : ''}
                    </span>
                    <span className="rounded-full bg-[var(--fv-elevated)] px-2 py-0.5 text-[10.5px] text-[var(--fv-ink-secondary)]">
                      {LOAN_TYPE_LABELS[l.loan_type] || l.loan_type}
                    </span>
                    {l.status === 'CLOSED' ? (
                      <span className="rounded-full bg-[var(--fv-elevated)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--fv-ink-muted)]">
                        Closed
                      </span>
                    ) : l.needs_review ? (
                      <span className="inline-flex items-center gap-1 rounded-full bg-[var(--fv-gold-soft)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--fv-gold)]">
                        <AlertTriangle className="h-3 w-3" /> Needs Review
                      </span>
                    ) : (
                      <span className="inline-flex items-center gap-1 rounded-full bg-[var(--fv-profit-soft)] px-2 py-0.5 text-[10.5px] font-semibold text-[var(--fv-profit)]">
                        <CheckCircle2 className="h-3 w-3" /> Verified
                      </span>
                    )}
                    {l.source === 'SELF_MAIL_UPDATE' && (
                      <span className="rounded-full bg-[var(--fv-accent-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--fv-accent)]">
                        Self-Mail Synced
                      </span>
                    )}
                  </div>

                  <div className="flex flex-wrap gap-x-5 gap-y-1 text-[11.5px] text-[var(--fv-ink-secondary)] tabular-nums">
                    <span>
                      Outstanding:{' '}
                      <strong className="text-[var(--fv-ink)]">
                        {l.outstanding_balance != null ? formatINR(l.outstanding_balance) : 'Needs review'}
                      </strong>
                    </span>
                    <span>
                      EMI:{' '}
                      <strong className="text-[var(--fv-ink)]">
                        {l.emi_amount != null ? formatINR(l.emi_amount) : '—'}
                      </strong>
                    </span>
                    <span>
                      Rate:{' '}
                      <strong className="text-[var(--fv-ink)]">
                        {l.interest_rate != null ? `${Number(l.interest_rate)}% p.a.` : '—'}
                      </strong>
                    </span>
                    {l.principal_amount != null ? (
                      <span>Loan Amount: {formatINR(l.principal_amount)}</span>
                    ) : (
                      <span className="text-[var(--fv-gold)]">Loan Amount: Not set</span>
                    )}
                    {l.principal_amount != null && l.outstanding_balance != null && Number(l.principal_amount) > 0 && (
                      <span style={{ color: 'var(--fv-profit)' }}>
                        Paid: {formatINR(Math.max(0, Number(l.principal_amount) - Number(l.outstanding_balance)))}
                      </span>
                    )}
                    {l.tenure_months != null && (
                      <span>Tenure: {l.tenure_months} mo{l.remaining_months != null ? ` (${l.remaining_months} left)` : ''}</span>
                    )}
                    {l.start_date && <span>Started: {l.start_date}</span>}
                    {l.next_due_date && <span>{l.status === 'CLOSED' ? 'Ended' : 'Due / Finish'}: {l.next_due_date}</span>}
                  </div>
                  {(() => {
                    const pctDone =
                      l.tenure_months && l.tenure_months > 0 && l.remaining_months != null
                        ? Math.min(100, Math.max(0, Math.round(((l.tenure_months - l.remaining_months) / l.tenure_months) * 100)))
                        : l.principal_amount && Number(l.principal_amount) > 0 && l.outstanding_balance != null
                          ? Math.min(100, Math.max(0, Math.round(((Number(l.principal_amount) - Number(l.outstanding_balance)) / Number(l.principal_amount)) * 100)))
                          : null;
                    if (pctDone == null) return null;
                    return (
                      <div className="flex items-center gap-2 pt-0.5">
                        <div className="h-1.5 w-40 overflow-hidden rounded-full bg-[var(--fv-border)]">
                          <div className="h-full rounded-full" style={{ width: `${pctDone}%`, backgroundColor: 'var(--fv-profit)' }} />
                        </div>
                        <span className="tabular-nums text-[10.5px] font-medium text-[var(--fv-profit)]">{pctDone}% completed</span>
                      </div>
                    );
                  })()}
                </div>

                <div className="flex shrink-0 flex-wrap items-center gap-1.5">
                  {l.status === 'ACTIVE' && (
                    <button
                      type="button"
                      onClick={() => setAdvisorLoan(l)}
                      className="fv-btn-primary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                      title="Open Prepayment Calculator & Local AI Loan Audit"
                    >
                      <Calculator className="h-3.5 w-3.5" />
                      AI &amp; Calc
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => toggleLoanDocs(l.id)}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                    title="View or attach loan policy / statement PDFs"
                  >
                    <Paperclip className="h-3.5 w-3.5 text-[var(--fv-gold)]" />
                    PDFs{Number(l.document_count ?? 0) > 0 ? ` (${l.document_count})` : ''}
                  </button>
                  {l.needs_review && (
                    <button
                      type="button"
                      onClick={() => void handleVerify(l)}
                      className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px] text-[var(--fv-profit)]"
                      title="Mark extracted numbers as verified"
                    >
                      <CheckCircle2 className="h-3.5 w-3.5" /> Verify
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => void handleSendSelfMailOnly(l)}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                    title="Send [FinVault Update] email to self so future mail sync preserves this"
                  >
                    <Mail className="h-3.5 w-3.5" /> Self-Mail
                  </button>
                  <button
                    type="button"
                    onClick={() => openEdit(l)}
                    className="rounded-md p-1.5 text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
                    title="Edit & Review"
                  >
                    <Edit2 className="h-3.5 w-3.5" />
                  </button>
                  <button
                    type="button"
                    onClick={() => void handleDelete(l)}
                    className="rounded-md p-1.5 text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-danger-soft)] hover:text-[var(--fv-danger)]"
                    title="Delete"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              </div>

              {l.review_reason && (
                <div className="rounded-lg border border-[var(--fv-gold)]/30 bg-[var(--fv-gold-soft)] px-3 py-1.5 text-[11.5px] text-[var(--fv-gold)]">
                  {l.review_reason}
                </div>
              )}
              {l.self_mail_status && (
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">
                  Last self-mail status: {l.self_mail_status}
                  {l.self_mail_sent_at ? ` · ${new Date(l.self_mail_sent_at).toLocaleString('en-IN')}` : ''}
                </div>
              )}

              {expandedDocsLoanId === l.id && (
                <div className="space-y-2 border-t border-[var(--fv-border)]/70 pt-2.5 text-[11.5px]">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="font-semibold text-[var(--fv-ink-secondary)]">Attached Policy &amp; Statement PDFs</span>
                    <div className="flex flex-wrap items-center gap-1.5">
                      <div className="relative">
                        <input
                          type={showAttachPw ? 'text' : 'password'}
                          autoComplete="off"
                          value={attachPw}
                          onChange={(e) => setAttachPw(e.target.value)}
                          placeholder="PDF pw (optional)"
                          className="fv-input w-32 py-1 pl-2 pr-6 text-[11px]"
                        />
                        <button
                          type="button"
                          onClick={() => setShowAttachPw((v) => !v)}
                          className="absolute right-1.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)]"
                          aria-label={showAttachPw ? 'Hide password' : 'Show password'}
                        >
                          {showAttachPw ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                        </button>
                      </div>
                      <button
                        type="button"
                        disabled={attachingLoanId === l.id}
                        onClick={() => {
                          attachTargetLoanIdRef.current = l.id;
                          filePickRef.current?.click();
                        }}
                        className="fv-btn-gold inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                      >
                        {attachingLoanId === l.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <Upload className="h-3 w-3" />}
                        Attach PDF
                      </button>
                    </div>
                  </div>
                  {docsLoadingId === l.id ? (
                    <div className="flex items-center gap-1.5 text-[var(--fv-ink-muted)]">
                      <Loader2 className="h-3 w-3 animate-spin" /> Loading PDFs…
                    </div>
                  ) : (loanDocsMap[l.id]?.length ?? 0) === 0 ? (
                    <div className="text-[var(--fv-ink-muted)]">No PDFs attached yet. Click <strong>Attach PDF</strong> to add a loan policy, sanction letter, or repayment schedule.</div>
                  ) : (() => {
                    const allDocs = loanDocsMap[l.id] ?? [];
                    const classified = allDocs.map((doc) => ({ doc, ...classifyLoanDoc(doc) }));
                    const counts = {
                      ALL: allDocs.length,
                      AGREEMENT: classified.filter((c) => c.group === 'AGREEMENT').length,
                      STATEMENT: classified.filter((c) => c.group === 'STATEMENT').length,
                      OTHER: classified.filter((c) => c.group === 'OTHER').length,
                    };
                    const years = Array.from(
                      new Set(
                        allDocs
                          .map((d) => String(d.period_ym || '').slice(0, 4))
                          .filter((y) => /^\d{4}$/.test(y))
                      )
                    ).sort((a, b) => b.localeCompare(a));
                    const needle = docFilterQuery.trim().toLowerCase();
                    const filtered = classified.filter(({ doc, group, badge }) => {
                      if (docFilterType !== 'ALL' && group !== docFilterType) return false;
                      if (docFilterYear !== 'ALL' && !String(doc.period_ym || '').startsWith(docFilterYear)) return false;
                      if (needle) {
                        const hay = `${doc.label || ''} ${doc.source_subject || ''} ${doc.period_ym || ''} ${badge}`.toLowerCase();
                        if (!hay.includes(needle)) return false;
                      }
                      return true;
                    });
                    const chips: Array<{ id: LoanDocFilterGroup; label: string; count: number }> = [
                      { id: 'ALL', label: 'All', count: counts.ALL },
                      { id: 'AGREEMENT', label: 'Agreements & Policies', count: counts.AGREEMENT },
                      { id: 'STATEMENT', label: 'Statements', count: counts.STATEMENT },
                      ...(counts.OTHER > 0 ? [{ id: 'OTHER' as const, label: 'Other', count: counts.OTHER }] : []),
                    ];
                    return (
                      <div className="space-y-2">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <div className="flex flex-wrap items-center gap-1.5">
                            {chips.map((chip) => {
                              const active = docFilterType === chip.id;
                              return (
                                <button
                                  key={chip.id}
                                  type="button"
                                  onClick={() => setDocFilterType(chip.id)}
                                  className="rounded-full border px-2.5 py-0.5 text-[10.5px] font-medium transition-colors"
                                  style={
                                    active
                                      ? {
                                          borderColor: 'var(--fv-gold)',
                                          backgroundColor: 'var(--fv-gold-soft)',
                                          color: 'var(--fv-gold)',
                                        }
                                      : {
                                          borderColor: 'var(--fv-border)',
                                          backgroundColor: 'transparent',
                                          color: 'var(--fv-ink-secondary)',
                                        }
                                  }
                                >
                                  {chip.label} ({chip.count})
                                </button>
                              );
                            })}
                          </div>
                          <span className="tabular-nums text-[10.5px] text-[var(--fv-ink-muted)]">
                            Showing {filtered.length} of {allDocs.length}
                          </span>
                        </div>

                        {(allDocs.length > 3 || docFilterQuery || docFilterYear !== 'ALL') && (
                          <div className="flex flex-wrap items-center gap-2">
                            <div className="relative min-w-[160px] flex-1">
                              <Search className="pointer-events-none absolute left-2 top-1/2 h-3 w-3 -translate-y-1/2 text-[var(--fv-ink-muted)]" />
                              <input
                                type="text"
                                value={docFilterQuery}
                                onChange={(e) => setDocFilterQuery(e.target.value)}
                                placeholder="Search PDFs by name or month…"
                                className="fv-input w-full py-1 pl-7 pr-6 text-[11px]"
                              />
                              {docFilterQuery && (
                                <button
                                  type="button"
                                  onClick={() => setDocFilterQuery('')}
                                  className="absolute right-1.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                                  aria-label="Clear PDF search"
                                >
                                  <X className="h-3 w-3" />
                                </button>
                              )}
                            </div>
                            {years.length > 1 && (
                              <select
                                value={docFilterYear}
                                onChange={(e) => setDocFilterYear(e.target.value)}
                                className="fv-input py-1 pl-2 pr-6 text-[11px]"
                                aria-label="Filter PDFs by year"
                              >
                                <option value="ALL">All years</option>
                                {years.map((y) => (
                                  <option key={y} value={y}>{y}</option>
                                ))}
                              </select>
                            )}
                          </div>
                        )}

                        {filtered.length === 0 ? (
                          <div className="rounded-lg border border-dashed border-[var(--fv-border-strong)] px-3 py-2.5 text-[11.5px] text-[var(--fv-ink-muted)]">
                            {docFilterType === 'AGREEMENT' && counts.AGREEMENT === 0
                              ? <>No loan agreement, sanction letter, or KFS attached yet. Click <strong className="text-[var(--fv-ink)]">Attach PDF</strong> above to upload it so AI &amp; Calc can audit its terms.</>
                              : 'No PDFs match the current filter.'}
                          </div>
                        ) : (
                          <div className="max-h-64 space-y-1 overflow-y-auto pr-1">
                            {filtered.map(({ doc, group, badge }) => (
                              <div key={doc.id} className="flex items-center justify-between gap-2 rounded-lg bg-[var(--fv-elevated)]/65 px-2.5 py-1.5">
                                <div className="flex min-w-0 items-center gap-2">
                                  <FileText
                                    className="h-3.5 w-3.5 shrink-0"
                                    style={{ color: group === 'AGREEMENT' ? 'var(--fv-profit)' : 'var(--fv-gold)' }}
                                  />
                                  <span className="truncate text-[var(--fv-ink)]">{doc.label || doc.source_subject || `Document #${doc.id}`}</span>
                                  <span
                                    className="shrink-0 rounded-full px-1.5 py-0.5 text-[9.5px] font-medium"
                                    style={
                                      group === 'AGREEMENT'
                                        ? { backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }
                                        : { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
                                    }
                                  >
                                    {badge}
                                  </span>
                                  <span className="tabular-nums shrink-0 text-[10px] text-[var(--fv-ink-muted)]">{doc.period_ym}</span>
                                </div>
                                <div className="flex shrink-0 items-center gap-1">
                                  <button
                                    type="button"
                                    onClick={() => void openPdfViewer(l.id, doc)}
                                    className="fv-btn-secondary inline-flex items-center gap-1 px-2 py-0.5 text-[11px] text-[var(--fv-gold)]"
                                    title="View PDF"
                                  >
                                    <Eye className="h-3.5 w-3.5" /> View
                                  </button>
                                  <button
                                    type="button"
                                    onClick={async () => {
                                      await api.detachLoanDocument(l.id, doc.id);
                                      void loadDocsForLoan(l.id);
                                      void load();
                                    }}
                                    className="rounded p-1 text-[var(--fv-ink-muted)] hover:text-[var(--fv-danger)]"
                                    title="Unlink PDF"
                                  >
                                    <Trash2 className="h-3 w-3" />
                                  </button>
                                </div>
                              </div>
                            ))}
                          </div>
                        )}
                      </div>
                    );
                  })()}
                </div>
              )}
            </div>
          ))}
        </div>
      )}

      {/* Prepayment Calculator & Local AI Advisor Modal */}
      {advisorLoan && (
        <LoanAiAdvisorModal loan={advisorLoan} onClose={() => setAdvisorLoan(null)} />
      )}

      {/* Shared hidden PDF picker for per-loan Attach PDF buttons */}
      <input
        ref={filePickRef}
        type="file"
        accept=".pdf,application/pdf"
        className="hidden"
        onChange={(e) => {
          const targetId = attachTargetLoanIdRef.current;
          const file = e.target.files?.[0] ?? null;
          if (targetId != null) {
            void handleAttachFile(targetId, file);
          }
          attachTargetLoanIdRef.current = null;
        }}
      />

      {/* Inline PDF Viewer Modal */}
      {viewerDoc && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-sm"
          onClick={(e) => {
            if (e.target === e.currentTarget) closeViewer();
          }}
        >
          <div className="fv-card flex h-[86vh] w-full max-w-4xl flex-col overflow-hidden p-4 shadow-2xl">
            <div className="mb-3 flex items-center justify-between gap-3 border-b border-[var(--fv-border)] pb-2.5">
              <div className="flex min-w-0 items-center gap-2">
                <FileText className="h-4 w-4 shrink-0 text-[var(--fv-gold)]" />
                <span className="truncate text-[14px] font-semibold text-[var(--fv-ink)]">{viewerDoc.label}</span>
              </div>
              <div className="flex shrink-0 items-center gap-2">
                {viewerDoc.url && (
                  <a
                    href={viewerDoc.url}
                    download={`${viewerDoc.label.replace(/[^a-zA-Z0-9._-]/g, '_')}.pdf`}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                  >
                    <Download className="h-3.5 w-3.5" /> Download
                  </a>
                )}
                <button
                  type="button"
                  onClick={closeViewer}
                  className="rounded-lg p-1.5 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
                  aria-label="Close PDF viewer"
                >
                  <X className="h-4 w-4" />
                </button>
              </div>
            </div>
            {viewerDoc.loading ? (
              <div className="flex flex-1 items-center justify-center gap-2 text-[13px] text-[var(--fv-ink-muted)]">
                <Loader2 className="h-5 w-5 animate-spin" /> Loading PDF…
              </div>
            ) : viewerDoc.url ? (
              <iframe title={viewerDoc.label} src={viewerDoc.url} className="w-full flex-1 rounded-lg border border-[var(--fv-border)] bg-[var(--fv-elevated)]" />
            ) : viewerDoc.locked ? (
              <div className="flex flex-1 flex-col items-center justify-center gap-3 p-6 text-center">
                <p className="max-w-md text-[13px] text-[var(--fv-ink-secondary)]">
                  {viewerDoc.error || 'This PDF is password-protected.'}
                </p>
                {viewerDoc.passwordHint && (
                  <p className="max-w-md rounded-lg bg-[var(--fv-gold-soft)] px-3 py-1.5 text-[11.5px] text-[var(--fv-gold)]">
                    <strong>Hint:</strong> {viewerDoc.passwordHint}
                  </p>
                )}
                <form onSubmit={handleUnlockAndView} className="flex items-center gap-2">
                  <div className="relative">
                    <input
                      type={showViewerPw ? 'text' : 'password'}
                      autoComplete="off"
                      value={viewerPw}
                      onChange={(e) => setViewerPw(e.target.value)}
                      placeholder="Enter PDF password"
                      className="fv-input w-56 py-2 pl-3 pr-9 text-[12.5px]"
                    />
                    <button
                      type="button"
                      onClick={() => setShowViewerPw((v) => !v)}
                      className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)]"
                    >
                      {showViewerPw ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                    </button>
                  </div>
                  <button type="submit" disabled={viewerUnlocking || !viewerPw.trim()} className="fv-btn-primary px-4 py-2 text-[12.5px]">
                    {viewerUnlocking ? 'Unlocking…' : 'Unlock & View'}
                  </button>
                </form>
              </div>
            ) : (
              <div className="flex flex-1 items-center justify-center text-[13px] text-[var(--fv-danger)]">
                {viewerDoc.error || 'Unable to display PDF.'}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Add / Edit / Review Loan Modal */}
      {modalOpen && (
        <div className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4 backdrop-blur-sm">
          <div className="fv-card animate-modal-pop max-h-[92vh] w-full max-w-xl overflow-y-auto p-5">
            <div className="flex items-center justify-between">
              <h3 className="text-[16px] font-semibold text-[var(--fv-ink)]">
                {editingId != null ? 'Review & Update Loan' : 'Add Loan / EMI'}
              </h3>
              <button
                type="button"
                onClick={() => setModalOpen(false)}
                className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <form onSubmit={handleSave} className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Lender</label>
                <input
                  required
                  value={form.lender}
                  onChange={(e) => setForm((f) => ({ ...f, lender: e.target.value }))}
                  placeholder="e.g. SBI, HDFC Bank, Axis Bank"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Loan Type</label>
                <select
                  value={form.loanType}
                  onChange={(e) => setForm((f) => ({ ...f, loanType: e.target.value as LoanType }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                >
                  {Object.entries(LOAN_TYPE_LABELS).map(([k, lbl]) => (
                    <option key={k} value={k}>{lbl}</option>
                  ))}
                </select>
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Account Reference</label>
                <input
                  value={form.accountRef ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, accountRef: e.target.value }))}
                  placeholder="e.g. SBI Loan 1657"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Status</label>
                <select
                  value={form.status}
                  onChange={(e) => setForm((f) => ({ ...f, status: e.target.value as 'ACTIVE' | 'CLOSED' }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                >
                  <option value="ACTIVE">Active (counts toward Net Worth)</option>
                  <option value="CLOSED">Closed / Paid Off</option>
                </select>
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Outstanding Balance (INR)</label>
                <input
                  type="number"
                  step="0.01"
                  value={form.outstandingBalance ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, outstandingBalance: numOrNull(e.target.value) }))}
                  placeholder="Leave blank if unknown"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Monthly EMI (INR)</label>
                <input
                  type="number"
                  step="0.01"
                  value={form.emiAmount ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, emiAmount: numOrNull(e.target.value) }))}
                  placeholder="e.g. 20929"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Original Principal (INR)</label>
                <input
                  type="number"
                  step="0.01"
                  value={form.principalAmount ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, principalAmount: numOrNull(e.target.value) }))}
                  placeholder="Optional"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Interest Rate (% p.a.)</label>
                <input
                  type="number"
                  step="0.001"
                  value={form.interestRate ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, interestRate: numOrNull(e.target.value) }))}
                  placeholder="e.g. 8.85"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Total Tenure (months)</label>
                <input
                  type="number"
                  value={form.tenureMonths ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, tenureMonths: numOrNull(e.target.value) }))}
                  placeholder="Optional"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Remaining Months</label>
                <input
                  type="number"
                  value={form.remainingMonths ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, remainingMonths: numOrNull(e.target.value) }))}
                  placeholder="Optional"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Start Date</label>
                <input
                  type="date"
                  value={form.startDate ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, startDate: e.target.value || null }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Next / Latest Due Date</label>
                <input
                  type="date"
                  value={form.nextDueDate ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, nextDueDate: e.target.value || null }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div className="sm:col-span-2">
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Notes</label>
                <input
                  value={form.notes ?? ''}
                  onChange={(e) => setForm((f) => ({ ...f, notes: e.target.value }))}
                  placeholder="Optional notes (never enter PAN, CVV, PIN, or passwords)"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>

              <label className="flex items-start gap-2 rounded-xl border border-[var(--fv-border)] bg-[var(--fv-elevated)]/60 p-3 text-[12px] sm:col-span-2">
                <input
                  type="checkbox"
                  checked={sendSelfMail}
                  onChange={(e) => setSendSelfMail(e.target.checked)}
                  className="mt-0.5"
                />
                <span>
                  <strong className="text-[var(--fv-ink)]">Send [FinVault Update] email to self</strong>
                  <span className="block text-[11px] text-[var(--fv-ink-muted)]">
                    Dispatches via encrypted SMTP if configured, or opens a prefilled MailCraft / mail draft + .eml so future Mail Sync preserves these verified numbers.
                  </span>
                </span>
              </label>

              <div className="mt-1 flex justify-end gap-2 sm:col-span-2">
                <button type="button" onClick={() => setModalOpen(false)} className="fv-btn-secondary px-4 py-2 text-[12.5px]">
                  Cancel
                </button>
                <button type="submit" disabled={saving} className="fv-btn-primary px-4 py-2 text-[12.5px]">
                  {saving ? 'Saving…' : editingId != null ? 'Save & Verify Loan' : 'Save Loan'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}

      {/* Self-Mail Setup Modal — MailCraft First (no App Password needed) */}
      {smtpOpen && (
        <div className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4 backdrop-blur-sm">
          <div className="fv-card animate-modal-pop w-full max-w-md p-5 space-y-4">
            <div className="flex items-center justify-between">
              <h3 className="text-[15px] font-semibold text-[var(--fv-ink)]">Self-Mail (MailCraft)</h3>
              <button
                type="button"
                onClick={() => setSmtpOpen(false)}
                className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            <div className="fv-subcard space-y-2 p-3.5 text-[12px]">
              <div className="flex items-center justify-between gap-2">
                <span className="font-semibold text-[var(--fv-ink)]">MailCraft Direct Send</span>
                <span
                  className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                  style={{
                    backgroundColor: smtpConfig?.mailcraftCliInstalled && smtpConfig?.mailcraftMailboxFound ? 'var(--fv-profit-soft)' : 'var(--fv-gold-soft)',
                    color: smtpConfig?.mailcraftCliInstalled && smtpConfig?.mailcraftMailboxFound ? 'var(--fv-profit)' : 'var(--fv-gold)',
                  }}
                >
                  {smtpConfig?.mailcraftCliInstalled && smtpConfig?.mailcraftMailboxFound ? 'Ready' : 'Setup Needed'}
                </span>
              </div>
              <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Uses your existing MailCraft sign-in — no App Password required. Close MailCraft Desktop before clicking Self-Mail if it is open.
              </p>
              {!smtpConfig?.mailcraftCliInstalled && (
                <button
                  type="button"
                  disabled={installingCli}
                  onClick={async () => {
                    setInstallingCli(true);
                    try {
                      await api.installMailCraft('cli');
                      setNotice({ kind: 'ok', text: 'Installing MailCraft CLI… click Refresh/reopen in ~10s.' });
                      window.setTimeout(() => void loadSmtpConfig(), 6000);
                    } catch (ex) {
                      setNotice({ kind: 'err', text: ex instanceof Error ? ex.message : 'Install failed.' });
                    } finally {
                      setInstallingCli(false);
                    }
                  }}
                  className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
                >
                  {installingCli && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                  Install MailCraft CLI
                </button>
              )}
            </div>

            <details className="rounded-xl border border-[var(--fv-border)] p-3">
              <summary className="cursor-pointer text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                Advanced: Custom SMTP (optional)
              </summary>
              <form onSubmit={handleSaveSmtp} className="mt-3 space-y-3">
                <div className="grid grid-cols-3 gap-2">
                  <div className="col-span-2">
                    <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">SMTP Host</label>
                    <input required value={smtpHost} onChange={(e) => setSmtpHost(e.target.value)} className="fv-input w-full px-3 py-1.5 text-[12px]" />
                  </div>
                  <div>
                    <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Port</label>
                    <input required type="number" value={smtpPort} onChange={(e) => setSmtpPort(e.target.value)} className="fv-input w-full px-3 py-1.5 text-[12px]" />
                  </div>
                </div>
                <div>
                  <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Sender Email</label>
                  <input required type="email" value={smtpUser} onChange={(e) => setSmtpUser(e.target.value)} className="fv-input w-full px-3 py-1.5 text-[12px]" />
                </div>
                <div>
                  <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">
                    App Password {smtpConfig?.smtpConfigured ? '(leave blank to keep saved)' : ''}
                  </label>
                  <input
                    type="password"
                    autoComplete="off"
                    required={!smtpConfig?.smtpConfigured}
                    value={smtpPassword}
                    onChange={(e) => setSmtpPassword(e.target.value)}
                    placeholder="Optional"
                    className="fv-input w-full px-3 py-1.5 text-[12px]"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Send Updates To</label>
                  <input required type="email" value={smtpRecipient} onChange={(e) => setSmtpRecipient(e.target.value)} className="fv-input w-full px-3 py-1.5 text-[12px]" />
                </div>
                <div className="flex flex-wrap justify-between gap-2 pt-1">
                  {smtpConfig?.smtpConfigured ? (
                    <button
                      type="button"
                      disabled={smtpSaving}
                      onClick={() => void handleTestSmtp()}
                      className="fv-btn-secondary px-3 py-1.5 text-[12px]"
                    >
                      Send Test Email
                    </button>
                  ) : (
                    <span />
                  )}
                  <button type="submit" disabled={smtpSaving} className="fv-btn-primary px-3 py-1.5 text-[12px]">
                    {smtpSaving ? 'Saving…' : 'Save SMTP'}
                  </button>
                </div>
              </form>
            </details>

            <div className="flex justify-end">
              <button type="button" onClick={() => setSmtpOpen(false)} className="fv-btn-secondary px-3 py-1.5 text-[12px]">Close</button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}

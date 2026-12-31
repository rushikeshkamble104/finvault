import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  CheckCircle2,
  Copy,
  Download,
  Edit2,
  ExternalLink,
  Landmark,
  Loader2,
  Mail,
  Plus,
  RefreshCw,
  Settings2,
  Trash2,
  X,
} from 'lucide-react';
import { api, formatINR } from '../api/client';
import {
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

      {/* KPI Strip */}
      <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Total Liabilities</div>
          <div
            className="tabular-nums mt-0.5 text-[19px] font-semibold"
            style={{ color: Number(summary?.totalLiabilities ?? 0) > 0 ? 'var(--fv-danger)' : 'var(--fv-ink)' }}
          >
            {formatINR(summary?.totalLiabilities ?? 0)}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Monthly EMI</div>
          <div className="tabular-nums mt-0.5 text-[19px] font-semibold text-[var(--fv-ink)]">
            {formatINR(summary?.totalMonthlyEmi ?? 0)}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Active Loans</div>
          <div className="tabular-nums mt-0.5 text-[19px] font-semibold text-[var(--fv-ink)]">
            {summary?.activeLoans ?? 0}
          </div>
        </div>
        <div className="fv-subcard px-3.5 py-2.5">
          <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Needs Review</div>
          <div
            className="tabular-nums mt-0.5 text-[19px] font-semibold"
            style={{ color: (summary?.needsReviewCount ?? 0) > 0 ? 'var(--fv-gold)' : 'var(--fv-profit)' }}
          >
            {summary?.needsReviewCount ?? 0}
          </div>
        </div>
      </div>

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
                    {l.principal_amount != null && (
                      <span>Principal: {formatINR(l.principal_amount)}</span>
                    )}
                    {l.tenure_months != null && (
                      <span>Tenure: {l.tenure_months} mo{l.remaining_months != null ? ` (${l.remaining_months} left)` : ''}</span>
                    )}
                    {l.next_due_date && <span>Next/Last Due: {l.next_due_date}</span>}
                  </div>
                </div>

                <div className="flex shrink-0 flex-wrap items-center gap-1.5">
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
            </div>
          ))}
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

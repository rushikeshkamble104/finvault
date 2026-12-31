import { useCallback, useEffect, useState } from 'react';
import {
  AlertTriangle,
  Calculator,
  CheckCircle2,
  Info,
  Loader2,
  Sparkles,
  X,
} from 'lucide-react';
import {
  Area,
  AreaChart,
  CartesianGrid,
  Legend,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api, formatCompactINR, formatINR } from '../api/client';
import { LoanRecord } from '../types/finance';

interface LoanAiAdvisorModalProps {
  loan: LoanRecord;
  onClose: () => void;
}

interface CalcReport {
  valid: boolean;
  error?: string;
  balance?: number;
  statedRatePct?: number;
  effectiveRatePct?: number;
  isCreditCardEmi?: boolean;
  emi?: number;
  baseline?: {
    months: number;
    totalInterest: number;
    gstOnInterest: number;
    totalInterestPlusGst: number;
    totalPayable: number;
    payoffDate: string;
  };
  custom?: {
    extraMonthly: number;
    extraAnnual: number;
    lumpSum: number;
    months: number;
    monthsSaved: number;
    totalInterest: number;
    gstOnInterest: number;
    interestSaved: number;
    payoffDate: string;
  };
  foreclosure?: {
    penaltyPct: number;
    penaltyFee: number;
    gstOnPenalty: number;
    totalClosurePayable: number;
    netSavingsVsHolding: number;
    worthClosing: boolean;
    breakEvenPostTaxYieldPct: number;
  };
  presets?: Array<{
    label: string;
    extraMonthly: number;
    extraAnnual: number;
    lumpSum: number;
    months: number;
    monthsSaved: number;
    interestSaved: number;
    payoffDate: string;
  }>;
  curve?: Array<{ month: number; label: string; Baseline: number; Accelerated: number }>;
  documentAudit?: Array<{ severity: string; title: string; detail: string }>;
}

interface AiAnalysis {
  provider: string;
  ollamaAvailable: boolean;
  snippetsScanned: number;
  analysis: {
    verdict: string;
    bestStrategy: string;
    clauseFindings: Array<{ severity: string; title: string; detail: string }>;
    closureAdvice: string;
    nextSteps: string[];
  };
}

function severityStyle(sev: string) {
  const s = (sev || '').toLowerCase();
  if (s === 'high') return { bg: 'var(--fv-danger-soft)', color: 'var(--fv-danger)', Icon: AlertTriangle };
  if (s === 'medium') return { bg: 'var(--fv-gold-soft)', color: 'var(--fv-gold)', Icon: AlertTriangle };
  if (s === 'info' || s === 'low') return { bg: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', Icon: Info };
  return { bg: 'var(--fv-elevated)', color: 'var(--fv-ink-secondary)', Icon: CheckCircle2 };
}

export function LoanAiAdvisorModal({ loan, onClose }: LoanAiAdvisorModalProps) {
  const isCardEmi = loan.loan_type === 'CREDIT_CARD_EMI';
  const [extraMonthly, setExtraMonthly] = useState(0);
  const [extraAnnual, setExtraAnnual] = useState(0);
  const [lumpSum, setLumpSum] = useState(0);
  const [penaltyPct, setPenaltyPct] = useState(isCardEmi ? 3 : 0);

  const [report, setReport] = useState<CalcReport | null>(null);
  const [calcLoading, setCalcLoading] = useState(true);
  const [aiResult, setAiResult] = useState<AiAnalysis | null>(null);
  const [aiLoading, setAiLoading] = useState(false);
  const [aiElapsed, setAiElapsed] = useState(0);
  const [aiError, setAiError] = useState<string | null>(null);

  const fetchCalc = useCallback(async () => {
    setCalcLoading(true);
    try {
      const data = (await api.calculateLoanSavings(loan.id, {
        extraMonthly,
        extraAnnual,
        lumpSum,
        penaltyPct,
      })) as unknown as CalcReport;
      setReport(data);
    } catch (ex) {
      setReport({ valid: false, error: ex instanceof Error ? ex.message : 'Calculation failed.' });
    } finally {
      setCalcLoading(false);
    }
  }, [loan.id, extraMonthly, extraAnnual, lumpSum, penaltyPct]);

  useEffect(() => {
    const t = window.setTimeout(() => void fetchCalc(), 160);
    return () => window.clearTimeout(t);
  }, [fetchCalc]);

  useEffect(() => {
    if (!aiLoading) {
      setAiElapsed(0);
      return;
    }
    const id = window.setInterval(() => setAiElapsed((s) => s + 1), 1000);
    return () => window.clearInterval(id);
  }, [aiLoading]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !aiLoading) onClose();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [aiLoading, onClose]);

  const runLocalAi = async () => {
    setAiLoading(true);
    setAiError(null);
    try {
      const res = await api.analyzeLoanWithAi(loan.id, {
        extraMonthly,
        extraAnnual,
        lumpSum,
        penaltyPct,
      });
      setAiResult({
        provider: res.provider,
        ollamaAvailable: res.ollamaAvailable,
        snippetsScanned: res.snippetsScanned,
        analysis: res.analysis,
      });
      if (res.calculator) {
        setReport(res.calculator as unknown as CalcReport);
      }
    } catch (ex) {
      setAiError(ex instanceof Error ? ex.message : 'Local AI analysis failed.');
    } finally {
      setAiLoading(false);
    }
  };

  const emiVal = Number(loan.emi_amount ?? report?.emi ?? 0);
  const findings = aiResult?.analysis?.clauseFindings?.length
    ? aiResult.analysis.clauseFindings
    : (report?.documentAudit ?? []);

  return (
    <div
      className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-sm"
      onClick={(e) => {
        if (e.target === e.currentTarget && !aiLoading) onClose();
      }}
    >
      <div className="fv-card animate-modal-pop flex max-h-[92vh] w-full max-w-4xl flex-col overflow-hidden p-5 shadow-2xl">
        {/* Header */}
        <div className="flex items-start justify-between gap-3 border-b border-[var(--fv-border)] pb-3">
          <div>
            <div className="inline-flex items-center gap-1.5 text-[10.5px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-gold)]">
              <Calculator className="h-3.5 w-3.5" />
              Prepayment Calculator &amp; Local AI Audit
            </div>
            <h3 className="mt-0.5 text-[17px] font-semibold text-[var(--fv-ink)]">
              {loan.lender}
              {loan.account_ref ? ` · ${loan.account_ref}` : ''}
            </h3>
            <div className="mt-0.5 flex flex-wrap gap-x-4 text-[11.5px] text-[var(--fv-ink-secondary)] tabular-nums">
              <span>Remaining: <strong className="text-[var(--fv-ink)]">{loan.outstanding_balance != null ? formatINR(loan.outstanding_balance) : '—'}</strong></span>
              <span>EMI: <strong className="text-[var(--fv-ink)]">{loan.emi_amount != null ? formatINR(loan.emi_amount) : '—'}</strong></span>
              <span>
                Rate: <strong className="text-[var(--fv-ink)]">{loan.interest_rate != null ? `${loan.interest_rate}% p.a.` : '—'}</strong>
                {report?.isCreditCardEmi && report.effectiveRatePct != null && (
                  <span className="ml-1 text-[var(--fv-danger)]">({report.effectiveRatePct}% incl. 18% GST)</span>
                )}
              </span>
            </div>
          </div>
          <button
            type="button"
            onClick={onClose}
            className="rounded-lg p-1.5 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
            aria-label="Close calculator"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        {/* Scrollable body */}
        <div className="mt-4 flex-1 space-y-4 overflow-y-auto pr-1">
          {/* Presets */}
          {emiVal > 0 && (
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="mr-1 text-[11px] font-medium text-[var(--fv-ink-muted)]">Quick presets:</span>
              <button
                type="button"
                onClick={() => { setExtraMonthly(0); setExtraAnnual(Math.round(emiVal)); setLumpSum(0); }}
                className="fv-btn-secondary px-2.5 py-1 text-[11px]"
              >
                +1 Extra EMI / yr ({formatCompactINR(emiVal)})
              </button>
              <button
                type="button"
                onClick={() => { setExtraMonthly(Math.round(emiVal * 0.1)); setExtraAnnual(0); setLumpSum(0); }}
                className="fv-btn-secondary px-2.5 py-1 text-[11px]"
              >
                +10% EMI / mo
              </button>
              <button
                type="button"
                onClick={() => { setExtraMonthly(Math.round(emiVal * 0.2)); setExtraAnnual(0); setLumpSum(0); }}
                className="fv-btn-secondary px-2.5 py-1 text-[11px]"
              >
                +20% EMI / mo
              </button>
              {Number(loan.outstanding_balance ?? 0) >= 50000 && (
                <button
                  type="button"
                  onClick={() => {
                    setExtraMonthly(0);
                    setExtraAnnual(0);
                    setLumpSum(Math.min(100000, Math.round(Number(loan.outstanding_balance ?? 0) * 0.25)));
                  }}
                  className="fv-btn-secondary px-2.5 py-1 text-[11px]"
                >
                  Part Pay {formatCompactINR(Math.min(100000, Math.round(Number(loan.outstanding_balance ?? 0) * 0.25)))}
                </button>
              )}
              <button
                type="button"
                onClick={() => { setExtraMonthly(0); setExtraAnnual(0); setLumpSum(0); }}
                className="px-2 py-1 text-[11px] text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
              >
                Reset
              </button>
            </div>
          )}

          {/* Calculator Inputs */}
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
            <label className="fv-subcard block p-3 text-[11px] text-[var(--fv-ink-muted)]">
              Extra Monthly (₹/mo)
              <input
                type="number"
                min={0}
                step={500}
                value={extraMonthly || ''}
                placeholder="0"
                onChange={(e) => setExtraMonthly(Math.max(0, Number(e.target.value) || 0))}
                className="fv-input tabular-nums mt-1.5 w-full px-2.5 py-1.5 text-[13px] text-[var(--fv-ink)]"
              />
            </label>
            <label className="fv-subcard block p-3 text-[11px] text-[var(--fv-ink-muted)]">
              Extra Annual (₹/yr)
              <input
                type="number"
                min={0}
                step={1000}
                value={extraAnnual || ''}
                placeholder="0"
                onChange={(e) => setExtraAnnual(Math.max(0, Number(e.target.value) || 0))}
                className="fv-input tabular-nums mt-1.5 w-full px-2.5 py-1.5 text-[13px] text-[var(--fv-ink)]"
              />
            </label>
            <label className="fv-subcard block p-3 text-[11px] text-[var(--fv-ink-muted)]">
              One-Time Part Pay (₹)
              <input
                type="number"
                min={0}
                step={5000}
                value={lumpSum || ''}
                placeholder="0"
                onChange={(e) => setLumpSum(Math.max(0, Number(e.target.value) || 0))}
                className="fv-input tabular-nums mt-1.5 w-full px-2.5 py-1.5 text-[13px] text-[var(--fv-ink)]"
              />
            </label>
            <label className="fv-subcard block p-3 text-[11px] text-[var(--fv-ink-muted)]">
              Foreclosure Fee (%)
              <input
                type="number"
                min={0}
                max={15}
                step={0.5}
                value={penaltyPct}
                onChange={(e) => setPenaltyPct(Math.max(0, Math.min(15, Number(e.target.value) || 0)))}
                className="fv-input tabular-nums mt-1.5 w-full px-2.5 py-1.5 text-[13px] text-[var(--fv-ink)]"
              />
            </label>
          </div>

          {calcLoading && !report ? (
            <div className="flex items-center gap-2 py-4 text-[12.5px] text-[var(--fv-ink-muted)]">
              <Loader2 className="h-4 w-4 animate-spin" /> Calculating exact amortization…
            </div>
          ) : report && !report.valid ? (
            <div className="rounded-xl border border-[var(--fv-gold)]/40 bg-[var(--fv-gold-soft)] p-3 text-[12.5px] text-[var(--fv-gold)]">
              {report.error || 'Missing balance, interest rate, or EMI.'}
            </div>
          ) : report?.baseline && report.custom && report.foreclosure ? (
            <>
              {/* Result KPI Cards */}
              <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4 tabular-nums">
                <div className="fv-subcard p-3">
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Interest Saved</div>
                  <div className="mt-0.5 text-[18px] font-semibold" style={{ color: report.custom.interestSaved > 0 ? 'var(--fv-profit)' : 'var(--fv-ink)' }}>
                    {formatINR(report.custom.interestSaved)}
                  </div>
                  <div className="text-[10.5px] text-[var(--fv-ink-muted)]">
                    of {formatINR(report.baseline.totalInterestPlusGst)} left
                  </div>
                </div>
                <div className="fv-subcard p-3">
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Months Saved</div>
                  <div className="mt-0.5 text-[18px] font-semibold" style={{ color: report.custom.monthsSaved > 0 ? 'var(--fv-profit)' : 'var(--fv-ink)' }}>
                    {report.custom.monthsSaved} mo
                  </div>
                  <div className="text-[10.5px] text-[var(--fv-ink-muted)]">
                    {report.custom.months} vs {report.baseline.months} mo
                  </div>
                </div>
                <div className="fv-subcard p-3">
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">New Payoff Date</div>
                  <div className="mt-0.5 text-[16px] font-semibold text-[var(--fv-ink)]">
                    {report.custom.payoffDate}
                  </div>
                  <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Base: {report.baseline.payoffDate}</div>
                </div>
                <div className="fv-subcard p-3">
                  <div className="text-[10px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Full Closure Net</div>
                  <div
                    className="mt-0.5 text-[18px] font-semibold"
                    style={{ color: report.foreclosure.netSavingsVsHolding > 0 ? 'var(--fv-profit)' : 'var(--fv-danger)' }}
                  >
                    {report.foreclosure.netSavingsVsHolding > 0 ? '+' : ''}
                    {formatINR(report.foreclosure.netSavingsVsHolding)}
                  </div>
                  <div className="text-[10.5px] text-[var(--fv-ink-muted)]">
                    Fee+GST: {formatINR(report.foreclosure.penaltyFee + report.foreclosure.gstOnPenalty)}
                  </div>
                </div>
              </div>

              {/* Payoff Curve */}
              {report.curve && report.curve.length > 1 && (
                <div className="fv-subcard p-3.5">
                  <div className="mb-2 text-[11px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                    Remaining Balance Curve: Baseline vs Extra Payments
                  </div>
                  <div className="h-44">
                    <ResponsiveContainer width="100%" height="100%">
                      <AreaChart data={report.curve} margin={{ top: 6, right: 8, left: 0, bottom: 2 }}>
                        <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                        <XAxis dataKey="label" tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} />
                        <YAxis tickFormatter={(v) => formatCompactINR(v)} tick={{ fill: 'var(--fv-axis)', fontSize: 10 }} width={56} />
                        <Tooltip
                          formatter={(val: number) => formatINR(val)}
                          contentStyle={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)', borderRadius: 10, fontSize: 12 }}
                        />
                        <Legend wrapperStyle={{ fontSize: 11 }} />
                        <Area type="monotone" dataKey="Baseline" stroke="var(--fv-danger)" fill="var(--fv-danger-soft)" strokeWidth={2} />
                        <Area type="monotone" dataKey="Accelerated" stroke="var(--fv-profit)" fill="var(--fv-profit-soft)" strokeWidth={2} />
                      </AreaChart>
                    </ResponsiveContainer>
                  </div>
                </div>
              )}

              {/* Presets comparison table */}
              {report.presets && report.presets.length > 0 && (
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-3 tabular-nums">
                  {report.presets.map((p) => (
                    <div key={p.label} className="fv-subcard p-2.5 text-[11.5px]">
                      <div className="font-semibold text-[var(--fv-ink)]">{p.label}</div>
                      <div className="mt-0.5 font-semibold" style={{ color: 'var(--fv-profit)' }}>
                        Save {formatINR(p.interestSaved)} · {p.monthsSaved} mo faster
                      </div>
                      <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Done by {p.payoffDate}</div>
                    </div>
                  ))}
                </div>
              )}
            </>
          ) : null}

          {/* Local AI Audit Trigger */}
          <div className="fv-subcard space-y-3 p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div>
                <div className="flex items-center gap-1.5 text-[12px] font-semibold text-[var(--fv-ink)]">
                  <Sparkles className="h-4 w-4 text-[var(--fv-gold)]" />
                  T&amp;C, Hidden Charges &amp; Strategy Audit
                </div>
                <div className="text-[11px] text-[var(--fv-ink-muted)]">
                  Checks attached PDFs for GST on EMI interest, foreclosure fees, penal clauses, and ROI mismatches using your local Ollama model.
                </div>
              </div>
              <button
                type="button"
                disabled={aiLoading}
                onClick={() => void runLocalAi()}
                className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]"
              >
                {aiLoading ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
                {aiLoading ? `Analyzing (${aiElapsed}s)…` : aiResult ? 'Re-run Local AI' : 'Analyze with Local AI'}
              </button>
            </div>

            {aiError && <div className="text-[12px] text-[var(--fv-danger)]">{aiError}</div>}

            {aiResult && (
              <div className="space-y-2.5 rounded-xl border border-[var(--fv-border)] bg-[var(--fv-surface)] p-3.5 text-[12px]">
                <div className="flex items-center justify-between gap-2">
                  <span className="font-semibold text-[var(--fv-ink)]">AI Verdict</span>
                  <span className="rounded-full bg-[var(--fv-accent-soft)] px-2 py-0.5 text-[10px] font-semibold text-[var(--fv-accent)]">
                    {aiResult.provider}{aiResult.snippetsScanned > 0 ? ` · ${aiResult.snippetsScanned} PDF lines scanned` : ''}
                  </span>
                </div>
                <p className="text-[var(--fv-ink-secondary)]">{aiResult.analysis.verdict}</p>
                <div className="rounded-lg bg-[var(--fv-profit-soft)] p-2.5 text-[var(--fv-profit)]">
                  <strong>Best Interest-Saving Move:</strong> {aiResult.analysis.bestStrategy}
                </div>
                <p className="text-[var(--fv-ink-secondary)]">
                  <strong className="text-[var(--fv-ink)]">Closure vs Part-Pay:</strong> {aiResult.analysis.closureAdvice}
                </p>
                {aiResult.analysis.nextSteps?.length > 0 && (
                  <ul className="list-disc space-y-1 pl-4 text-[11.5px] text-[var(--fv-ink-secondary)]">
                    {aiResult.analysis.nextSteps.map((step, i) => (
                      <li key={i}>{step}</li>
                    ))}
                  </ul>
                )}
              </div>
            )}

            {findings.length > 0 && (
              <div className="space-y-1.5">
                {findings.map((f, i) => {
                  const st = severityStyle(f.severity);
                  const Icon = st.Icon;
                  return (
                    <div
                      key={i}
                      className="flex items-start gap-2 rounded-lg px-3 py-2 text-[11.5px]"
                      style={{ backgroundColor: st.bg }}
                    >
                      <Icon className="mt-0.5 h-3.5 w-3.5 shrink-0" style={{ color: st.color }} />
                      <div>
                        <div className="font-semibold" style={{ color: st.color }}>{f.title}</div>
                        <div className="text-[var(--fv-ink-secondary)]">{f.detail}</div>
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}

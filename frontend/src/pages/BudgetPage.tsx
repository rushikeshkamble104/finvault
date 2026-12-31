import { useEffect, useMemo, useState } from 'react';
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  ArrowUpDown,
  Bot,
  CalendarCheck,
  CheckCircle2,
  Clock,
  Loader2,
  Plus,
  RefreshCw,
  RotateCcw,
  Save,
  Search,
  Sparkles,
  Square,
  Trash2,
  Wallet,
} from 'lucide-react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  ComposedChart,
  Legend,
  Line,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api, formatCompactINR, formatINR } from '../api/client';
import { BudgetAiPanel } from '../components/BudgetAiPanel';
import { BudgetLineItem, BudgetSummary } from '../types/finance';

const PIE_COLORS = ['#9E2A47', '#D8B168', '#6E839B', '#B87D56', '#72263C', '#C96864', '#9A7880', '#5A6D7E'];

const PRESETS: Array<{ label: string; n: number; w: number; i: number }> = [
  { label: '50 / 30 / 20', n: 50, w: 30, i: 20 },
  { label: '60 / 20 / 20', n: 60, w: 20, i: 20 },
  { label: '40 / 20 / 40', n: 40, w: 20, i: 40 },
];

const EMPTY_ITEM = {
  bucket: 'NEEDS' as 'NEEDS' | 'WANTS' | 'INVESTMENTS',
  label: '',
  plannedAmount: '',
  actualAmount: '',
};

function formatMonthLabel(ym: string) {
  if (!/^\d{4}-\d{2}$/.test(ym)) return ym;
  const [y, m] = ym.split('-');
  const names = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
  return `${names[Number(m) - 1] ?? m} ${y}`;
}

function formatDuration(totalSeconds: number): string {
  const sec = Math.max(0, Math.floor(totalSeconds));
  if (sec < 60) return `${sec}s`;
  const mins = Math.floor(sec / 60);
  const remSec = sec % 60;
  if (mins < 60) return remSec > 0 ? `${mins}m ${remSec}s` : `${mins}m`;
  const hrs = Math.floor(mins / 60);
  const remMin = mins % 60;
  return remMin > 0 ? `${hrs}h ${remMin}m` : `${hrs}h`;
}

export function BudgetPage({ onChanged }: { onChanged?: () => void } = {}) {
  const [summary, setSummary] = useState<BudgetSummary | null>(null);
  const [selectedMonth, setSelectedMonth] = useState('');
  const [income, setIncome] = useState('');
  const [needsPct, setNeedsPct] = useState(50);
  const [wantsPct, setWantsPct] = useState(30);
  const [invPct, setInvPct] = useState(20);
  const [needsSpent, setNeedsSpent] = useState('');
  const [wantsSpent, setWantsSpent] = useState('');
  const [invSpent, setInvSpent] = useState('');
  const [notes, setNotes] = useState('');
  const [lineItems, setLineItems] = useState<BudgetLineItem[]>([]);
  const [newItem, setNewItem] = useState(EMPTY_ITEM);
  const [insightsRefreshKey, setInsightsRefreshKey] = useState(0);
  const [loading, setLoading] = useState(false);
  const [saving, setSaving] = useState(false);
  const [syncingSalaries, setSyncingSalaries] = useState(false);
  const [runningRules, setRunningRules] = useState(false);
  const [aiHealth, setAiHealth] = useState<{ connected: boolean; selectedModel?: string } | null>(null);
  const [aiStatus, setAiStatus] = useState<{
    status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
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
    failedBatches?: number;
    currentMerchant?: string;
    currentStage?: string;
    elapsedSec?: number;
    recentMappings: Array<{ merchant: string; category: string; txns: number }>;
    error?: string | null;
  } | null>(null);
  const [msg, setMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);

  const flash = (kind: 'ok' | 'err', text: string) => {
    setMsg({ kind, text });
    window.setTimeout(() => setMsg(null), 5000);
  };

  const applySummary = (s: BudgetSummary) => {
    setSummary(s);
    const b = s.currentBudget;
    setSelectedMonth(b.monthKey);
    setIncome(String(b.monthlyIncome || 0));
    setNeedsPct(Number(b.needsPct ?? 50));
    setWantsPct(Number(b.wantsPct ?? 30));
    setInvPct(Number(b.investmentsPct ?? 20));
    setNeedsSpent(String(b.needsSpent || 0));
    setWantsSpent(String(b.wantsSpent || 0));
    setInvSpent(String(b.investmentsSpent || 0));
    setNotes(b.notes || '');
    setLineItems(b.lineItems || []);
  };

  const load = async (m?: string) => {
    setLoading(true);
    try {
      const s = await api.getBudgetSummary(m);
      applySummary(s);
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Unable to load budget summary.');
    } finally {
      setLoading(false);
    }
  };

  const [highlightCategorizer, setHighlightCategorizer] = useState(false);

  useEffect(() => {
    void load();
    api.getOllamaCategorizerHealth().then(setAiHealth).catch(() => {});
    api.getOllamaCategorizerStatus().then(setAiStatus).catch(() => {});
    try {
      if (window.sessionStorage.getItem('fv_focus_ai_categorizer') === '1') {
        window.sessionStorage.removeItem('fv_focus_ai_categorizer');
        setHighlightCategorizer(true);
        window.setTimeout(() => {
          document.getElementById('fv-ai-categorizer')?.scrollIntoView({ behavior: 'smooth', block: 'center' });
        }, 120);
        window.setTimeout(() => setHighlightCategorizer(false), 3200);
      }
    } catch {
      // ignore storage errors
    }
  }, []);

  useEffect(() => {
    if (aiStatus?.status !== 'RUNNING') return;
    const t = window.setInterval(() => {
      api
        .getOllamaCategorizerStatus()
        .then((st) => {
          setAiStatus(st);
          if (st.status !== 'RUNNING') {
            void load(selectedMonth || undefined);
            setInsightsRefreshKey((k) => k + 1);
            onChanged?.();
            if (st.status === 'COMPLETED') {
              flash('ok', `AI categorization finished (${st.txnsUpdated} transaction(s) updated across ${st.merchantsProcessed} merchant(s)).`);
            } else if (st.status === 'STOPPED') {
              flash('ok', `AI categorization stopped (${st.txnsUpdated} transaction(s) updated so far).`);
            }
          }
        })
        .catch(() => {});
    }, 500);
    return () => window.clearInterval(t);
  }, [aiStatus?.status, selectedMonth, onChanged]);

  const b = summary?.currentBudget;
  const salaryCheck = summary?.salaryCheck;
  const salaryHistory = summary?.salaryHistory ?? [];
  const latestSalary = summary?.latestSalary;
  const avgSalary = Number(summary?.avgSalary ?? 0);

  // Month-End Salary History filters & sorting
  const [salSearch, setSalSearch] = useState('');
  const [salYear, setSalYear] = useState('');
  const [salStatus, setSalStatus] = useState<'ALL' | 'CREDITED' | 'PENDING_MONTH_END' | 'NOT_DETECTED'>('ALL');
  const [salMatch, setSalMatch] = useState<'ALL' | 'SALARY_MAIL' | 'MONTH_END_CREDIT'>('ALL');
  const [salSortBy, setSalSortBy] = useState<'month' | 'checkDate' | 'salaryDate' | 'merchant' | 'amount' | 'status'>('month');
  const [salSortDir, setSalSortDir] = useState<'asc' | 'desc'>('desc');

  const salaryYears = useMemo(() => {
    const yrs = new Set<string>();
    salaryHistory.forEach((r) => {
      if (r.monthKey && /^\d{4}/.test(r.monthKey)) yrs.add(r.monthKey.slice(0, 4));
    });
    return Array.from(yrs).sort((a, b) => b.localeCompare(a));
  }, [salaryHistory]);

  const hasSalFilters = Boolean(
    salSearch.trim() || salYear || salStatus !== 'ALL' || salMatch !== 'ALL' || salSortBy !== 'month' || salSortDir !== 'desc'
  );

  const filteredSalaryHistory = useMemo(() => {
    const q = salSearch.trim().toLowerCase();
    const filtered = salaryHistory.filter((r) => {
      if (salYear && !r.monthKey.startsWith(salYear)) return false;
      if (salStatus !== 'ALL' && r.status !== salStatus) return false;
      if (salMatch !== 'ALL' && r.matchReason !== salMatch) return false;
      if (q) {
        const hay = [r.monthKey, formatMonthLabel(r.monthKey), r.merchant, r.source, r.salaryDate, r.checkDate]
          .filter(Boolean)
          .join(' ')
          .toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });
    const mult = salSortDir === 'asc' ? 1 : -1;
    const statusRank = (s: string) => (s === 'CREDITED' ? 3 : s === 'PENDING_MONTH_END' ? 2 : 1);
    return [...filtered].sort((a, b) => {
      if (salSortBy === 'amount') return (Number(a.salaryAmount ?? 0) - Number(b.salaryAmount ?? 0)) * mult;
      if (salSortBy === 'checkDate') return String(a.checkDate || '').localeCompare(String(b.checkDate || '')) * mult;
      if (salSortBy === 'salaryDate') return String(a.salaryDate || '').localeCompare(String(b.salaryDate || '')) * mult;
      if (salSortBy === 'merchant') return String(a.merchant || '').localeCompare(String(b.merchant || '')) * mult;
      if (salSortBy === 'status') return (statusRank(a.status) - statusRank(b.status)) * mult;
      return String(a.monthKey || '').localeCompare(String(b.monthKey || '')) * mult;
    });
  }, [salaryHistory, salSearch, salYear, salStatus, salMatch, salSortBy, salSortDir]);

  const salaryTotals = useMemo(() => {
    const creditedRows = filteredSalaryHistory.filter((r) => Number(r.salaryAmount ?? 0) > 0);
    const total = creditedRows.reduce((s, r) => s + Number(r.salaryAmount ?? 0), 0);
    const avg = creditedRows.length > 0 ? total / creditedRows.length : 0;
    const max = creditedRows.reduce((m, r) => Math.max(m, Number(r.salaryAmount ?? 0)), 0);
    return {
      total,
      avg,
      max,
      creditedCount: creditedRows.length,
      rowCount: filteredSalaryHistory.length,
    };
  }, [filteredSalaryHistory]);

  const toggleSalSort = (col: typeof salSortBy) => {
    if (salSortBy === col) {
      setSalSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setSalSortBy(col);
      setSalSortDir(col === 'merchant' ? 'asc' : 'desc');
    }
  };

  const salSortIcon = (col: typeof salSortBy) => {
    if (salSortBy !== col) return <ArrowUpDown className="h-3 w-3 opacity-45" />;
    return salSortDir === 'asc'
      ? <ArrowUp className="h-3 w-3 text-[var(--fv-gold)]" />
      : <ArrowDown className="h-3 w-3 text-[var(--fv-gold)]" />;
  };

  const resetSalFilters = () => {
    setSalSearch('');
    setSalYear('');
    setSalStatus('ALL');
    setSalMatch('ALL');
    setSalSortBy('month');
    setSalSortDir('desc');
  };
  const categories = summary?.categoryBreakdown ?? [];
  const detectedRecurring = summary?.detectedRecurring ?? [];
  const history = summary?.monthlyHistory ?? [];
  const uncatCount = Number(summary?.uncategorizedTxnCount ?? 0);
  const detectedUncat = Number(b?.detectedUncategorized ?? 0);
  const coveragePct = b?.categorizedCoveragePct;
  const cardExcluded = Number(b?.cardPaymentsAndTransfers ?? 0);

  const liveIncome = Number(income) || 0;
  const liveNeedsSpent = Number(needsSpent) || 0;
  const liveWantsSpent = Number(wantsSpent) || 0;
  const liveInvSpent = Number(invSpent) || 0;
  const pctSum = needsPct + wantsPct + invPct;
  const liveNeedsTarget = (liveIncome * needsPct) / 100;
  const liveWantsTarget = (liveIncome * wantsPct) / 100;
  const liveInvTarget = (liveIncome * invPct) / 100;
  const totalExpenses = liveNeedsSpent + liveWantsSpent + detectedUncat;
  const totalOutflow = totalExpenses + liveInvSpent;
  const cashBalance = liveIncome - totalOutflow;
  const savingsRate = liveIncome > 0 ? ((liveIncome - totalExpenses) / liveIncome) * 100 : 0;

  const targetVsActualData = useMemo(
    () => [
      { bucket: 'Needs', Target: Number(liveNeedsTarget.toFixed(0)), Actual: liveNeedsSpent },
      { bucket: 'Wants', Target: Number(liveWantsTarget.toFixed(0)), Actual: liveWantsSpent },
      { bucket: 'Investments', Target: Number(liveInvTarget.toFixed(0)), Actual: liveInvSpent },
    ],
    [liveNeedsTarget, liveWantsTarget, liveInvTarget, liveNeedsSpent, liveWantsSpent, liveInvSpent]
  );

  const pieData = useMemo(
    () =>
      categories.slice(0, 8).map((c) => ({
        name: c.category,
        value: Number(c.total || 0),
        txns: c.txn_count,
      })),
    [categories]
  );

  const trendData = useMemo(
    () =>
      history.map((h) => ({
        month: formatMonthLabel(h.monthKey).replace(' 20', " '"),
        Income: Number(h.income || 0),
        Salary: Number(h.salary || 0),
        Outflow: Number(h.outflow || 0),
        Savings: Number(h.savings || 0),
      })),
    [history]
  );

  const monthOptions = useMemo(() => {
    const keys = new Set<string>();
    if (selectedMonth) keys.add(selectedMonth);
    salaryHistory.forEach((s) => keys.add(s.monthKey));
    (summary?.availableMonths ?? []).forEach((m) => keys.add(m.month_key));
    return Array.from(keys).sort((a, b) => b.localeCompare(a));
  }, [selectedMonth, salaryHistory, summary?.availableMonths]);

  const bucketTotals = useMemo(() => {
    const totals = { NEEDS: 0, WANTS: 0, INVESTMENTS: 0 };
    for (const item of lineItems) {
      totals[item.bucket] += Number(item.plannedAmount || 0);
    }
    return totals;
  }, [lineItems]);

  const handleSave = async (e?: React.FormEvent) => {
    e?.preventDefault();
    if (Math.abs(pctSum - 100) > 0.01) {
      flash('err', `Needs + Wants + Investments must total 100% (currently ${pctSum}%).`);
      return;
    }
    setSaving(true);
    try {
      await api.saveBudget({
        monthKey: selectedMonth,
        monthlyIncome: liveIncome,
        needsPct,
        wantsPct,
        investmentsPct: invPct,
        needsSpent: liveNeedsSpent,
        wantsSpent: liveWantsSpent,
        investmentsSpent: liveInvSpent,
        userVerified: true,
        source: 'MANUAL',
        notes: notes.trim() || undefined,
        lineItems: lineItems.map((it) => ({
          ...it,
          itemKey: it.itemKey || it.label.toLowerCase().replace(/[^a-z0-9]+/g, '_'),
          plannedAmount: Number(it.plannedAmount || 0),
          actualAmount: Number(it.actualAmount || 0),
        })),
      });
      flash('ok', `Saved budget plan for ${formatMonthLabel(selectedMonth)}.`);
      await load(selectedMonth);
      setInsightsRefreshKey((k) => k + 1);
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Unable to save budget plan.');
    } finally {
      setSaving(false);
    }
  };

  const handleAutoSyncSalaries = async () => {
    setSyncingSalaries(true);
    try {
      const res = await api.autoSyncSalaryBudgets();
      flash(
        'ok',
        `Auto-built ${res.syncedMonths} month(s) from detected month-end salary credits (${res.skippedVerified} verified plan(s) kept).`
      );
      await load(selectedMonth || undefined);
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Could not auto-sync salary months.');
    } finally {
      setSyncingSalaries(false);
    }
  };

  const handleAddLineItem = () => {
    if (!newItem.label.trim()) return;
    setLineItems((prev) => [
      ...prev,
      {
        bucket: newItem.bucket,
        itemKey: `${newItem.bucket.toLowerCase()}_${Date.now()}`,
        label: newItem.label.trim(),
        plannedAmount: Number(newItem.plannedAmount) || 0,
        actualAmount: Number(newItem.actualAmount) || 0,
        paid: false,
        detectedFromMail: false,
        userVerified: true,
        matchedTxnCount: 0,
      },
    ]);
    setNewItem(EMPTY_ITEM);
  };

  const tooltipStyle = {
    backgroundColor: 'var(--fv-tooltip-bg)',
    borderColor: 'var(--fv-tooltip-border)',
    borderRadius: 10,
    fontSize: 12,
  };

  return (
    <div className="space-y-6">
      {/* Header Bar */}
      <div className="fv-card flex flex-wrap items-center justify-between gap-4 p-5">
        <div className="flex items-start gap-3">
          <div
            style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
          >
            <Wallet className="h-5 w-5" />
          </div>
          <div>
            <div className="text-[10.5px] font-semibold uppercase tracking-[0.14em] text-[var(--fv-gold)]">
              Salary-Aware Planner
            </div>
            <h1 className="mt-0.5 text-[22px] font-semibold tracking-tight text-[var(--fv-ink)]">
              Budget Tracker · {selectedMonth ? formatMonthLabel(selectedMonth) : 'Current'}
            </h1>
            <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
              Tracks month-end salary credits, compares 50/30/20 targets against real mail debits, and saves monthly line items.
            </p>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <select
            aria-label="Select budget month"
            value={selectedMonth}
            onChange={(e) => void load(e.target.value)}
            className="fv-input px-3 py-2 text-[12.5px] font-medium"
          >
            {monthOptions.map((mk) => (
              <option key={mk} value={mk}>
                {formatMonthLabel(mk)}
              </option>
            ))}
          </select>
          <button
            type="button"
            disabled={syncingSalaries}
            onClick={() => void handleAutoSyncSalaries()}
            className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <CalendarCheck className="h-3.5 w-3.5" />
            {syncingSalaries ? 'Syncing…' : 'Auto-Sync Salary Months'}
          </button>
          <button
            type="button"
            disabled={loading}
            onClick={() => void load(selectedMonth || undefined)}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} /> Refresh
          </button>
        </div>
      </div>

      {msg && (
        <div
          className={`rounded-xl border px-4 py-2.5 text-[12.5px] font-medium ${
            msg.kind === 'ok'
              ? 'border-[var(--fv-accent)]/40 bg-[var(--fv-accent-soft)] text-[var(--fv-accent)]'
              : 'border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] text-[var(--fv-danger)]'
          }`}
        >
          {msg.text}
        </div>
      )}

      {/* Month-End Salary Check Card */}
      <div className="fv-card p-5">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              {salaryCheck?.status === 'CREDITED' ? (
                <span
                  style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
                  className="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-semibold"
                >
                  <CheckCircle2 className="h-3.5 w-3.5" /> Salary Credited
                </span>
              ) : salaryCheck?.status === 'PENDING_MONTH_END' ? (
                <span
                  style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                  className="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-semibold"
                >
                  <Clock className="h-3.5 w-3.5" /> Awaiting Last-Day Check
                </span>
              ) : (
                <span
                  style={{ backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink-muted)' }}
                  className="inline-flex items-center gap-1 rounded-full px-2.5 py-0.5 text-[11px] font-semibold"
                >
                  <AlertTriangle className="h-3.5 w-3.5" /> Not Detected
                </span>
              )}
              <span className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Month-end check date: <strong className="text-[var(--fv-ink)]">{salaryCheck?.checkDate ?? '—'}</strong>
              </span>
            </div>

            {salaryCheck?.detected ? (
              <div className="flex flex-wrap items-baseline gap-2.5 pt-1">
                <span className="tabular-nums text-[22px] font-semibold text-[var(--fv-ink)]">
                  {formatINR(Number(salaryCheck.salaryAmount || 0))}
                </span>
                <span className="text-[12.5px] text-[var(--fv-ink-secondary)]">
                  credited on <strong>{salaryCheck.salaryDate}</strong> · {salaryCheck.merchant}
                </span>
                {salaryCheck.varianceVsAvg != null && Math.abs(Number(salaryCheck.varianceVsAvg)) >= 1 && (
                  <span
                    className="tabular-nums text-[11.5px] font-medium"
                    style={{ color: Number(salaryCheck.varianceVsAvg) >= 0 ? 'var(--fv-profit)' : 'var(--fv-warn)' }}
                  >
                    ({Number(salaryCheck.varianceVsAvg) >= 0 ? '+' : ''}
                    {formatINR(Number(salaryCheck.varianceVsAvg))} vs median)
                  </span>
                )}
              </div>
            ) : (
              <p className="pt-1 text-[12.5px] text-[var(--fv-ink-secondary)]">
                {salaryCheck?.status === 'PENDING_MONTH_END'
                  ? `Waiting for salary credit mail on ${salaryCheck.checkDate}.`
                  : 'No matching month-end salary credit found in synced mail for this month.'}
                {latestSalary?.salaryAmount ? (
                  <>
                    {' '}Latest credited salary:{' '}
                    <strong className="text-[var(--fv-ink)]">{formatINR(Number(latestSalary.salaryAmount))}</strong> on{' '}
                    {latestSalary.salaryDate} (Median: {formatINR(avgSalary)}).
                  </>
                ) : null}
              </p>
            )}
          </div>

          <div className="flex flex-wrap gap-2">
            {salaryCheck?.detected && salaryCheck.salaryAmount ? (
              <button
                type="button"
                onClick={() => setIncome(String(salaryCheck.salaryAmount))}
                className="fv-btn-secondary px-3 py-1.5 text-[12px]"
              >
                Use {formatCompactINR(Number(salaryCheck.salaryAmount))} as Income
              </button>
            ) : latestSalary?.salaryAmount ? (
              <button
                type="button"
                onClick={() => setIncome(String(latestSalary.salaryAmount))}
                className="fv-btn-secondary px-3 py-1.5 text-[12px]"
              >
                Prefill Latest ({formatCompactINR(Number(latestSalary.salaryAmount))})
              </button>
            ) : null}
          </div>
        </div>

        {/* Clickable 12-Month Salary Check Strip */}
        {salaryHistory.length > 0 && (
          <div className="mt-4 flex flex-wrap gap-1.5 border-t border-[var(--fv-border)] pt-3.5">
            {salaryHistory.slice(0, 12).map((s) => {
              const active = s.monthKey === selectedMonth;
              return (
                <button
                  key={s.monthKey}
                  type="button"
                  onClick={() => void load(s.monthKey)}
                  style={
                    active
                      ? { backgroundColor: 'var(--fv-accent)', color: '#FAF9F6', borderColor: 'var(--fv-accent)' }
                      : s.status === 'CREDITED'
                        ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', borderColor: 'transparent' }
                        : s.status === 'PENDING_MONTH_END'
                          ? { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)', borderColor: 'transparent' }
                          : undefined
                  }
                  className="inline-flex items-center gap-1 rounded-full border border-[var(--fv-border)] px-2.5 py-1 text-[11px] font-medium transition"
                  title={`${formatMonthLabel(s.monthKey)} · Check ${s.checkDate}${s.salaryAmount ? ` · ${formatINR(Number(s.salaryAmount))}` : ''}`}
                >
                  {s.status === 'CREDITED' ? <CheckCircle2 className="h-3 w-3" /> : s.status === 'PENDING_MONTH_END' ? <Clock className="h-3 w-3" /> : null}
                  {formatMonthLabel(s.monthKey)}
                </button>
              );
            })}
          </div>
        )}
      </div>

      <div
        id="fv-ai-categorizer"
        style={highlightCategorizer ? { borderColor: 'var(--fv-gold)', boxShadow: '0 0 0 3px var(--fv-gold-soft)' } : undefined}
        className="fv-card p-5 transition-all"
      >
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="space-y-1">
            <div className="flex flex-wrap items-center gap-2">
              <span className="inline-flex items-center gap-1.5 text-[13.5px] font-semibold text-[var(--fv-ink)]">
                <Bot className="h-4 w-4 text-[var(--fv-accent)]" /> Smart Mail &amp; AI Categorization
              </span>
              <span
                className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                style={
                  aiHealth?.connected
                    ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }
                    : { backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink-muted)' }
                }
              >
                {aiHealth?.connected ? `Local AI · ${aiHealth.selectedModel || 'Ollama'}` : 'Rules Mode'}
              </span>
              <span
                className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold tabular-nums"
                style={{
                  backgroundColor: uncatCount > 0 ? 'var(--fv-gold-soft)' : 'var(--fv-accent-soft)',
                  color: uncatCount > 0 ? 'var(--fv-gold)' : 'var(--fv-accent)',
                }}
              >
                {uncatCount.toLocaleString('en-IN')} uncategorized
              </span>
            </div>
            <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
              Automatically separates Mutual Funds, FD/RD Deposits, Gold, Stocks, EMI, Rent &amp; Card Payments (preventing double-counting).
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <button
              type="button"
              disabled={runningRules || aiStatus?.status === 'RUNNING'}
              onClick={async () => {
                setRunningRules(true);
                try {
                  const res = await api.recategorizeTransactions();
                  flash(
                    'ok',
                    `Rules categorized ${res.recategorized} txn(s) (${res.investmentsCategorized ?? 0} investments). ${res.remainingUncategorized} left.`
                  );
                  await load(selectedMonth || undefined);
                  setInsightsRefreshKey((k) => k + 1);
                } catch (err) {
                  flash('err', err instanceof Error ? err.message : 'Rules categorization failed.');
                } finally {
                  setRunningRules(false);
                }
              }}
              className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
            >
              {runningRules ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
              Run Rules Pass
            </button>
            {aiStatus?.status === 'RUNNING' ? (
              <button
                type="button"
                onClick={() => api.stopOllamaCategorize().then(() => api.getOllamaCategorizerStatus().then(setAiStatus))}
                className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
              >
                <Square className="h-3 w-3" /> Stop AI
              </button>
            ) : (
              <button
                type="button"
                onClick={async () => {
                  try {
                    await api.startOllamaCategorize(undefined, 0);
                    const st = await api.getOllamaCategorizerStatus();
                    setAiStatus(st);
                  } catch (err) {
                    flash('err', err instanceof Error ? err.message : 'Could not start AI categorizer.');
                  }
                }}
                className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
              >
                <Bot className="h-3.5 w-3.5" /> Analyze All with Local AI
              </button>
            )}
          </div>
        </div>

        {aiStatus && (aiStatus.status === 'RUNNING' || aiStatus.status === 'STOPPED' || aiStatus.status === 'COMPLETED' || aiStatus.txnsUpdated > 0 || aiStatus.error) && (
          <div className="mt-3 space-y-2 border-t border-[var(--fv-border)] pt-3 text-[11.5px]">
            <div className="flex flex-wrap items-center justify-between gap-2 tabular-nums">
              <span className="font-medium text-[var(--fv-ink)]">
                Status: <strong>{aiStatus.status}</strong>
                {aiStatus.model ? ` · ${aiStatus.model}` : ''}
                {aiStatus.status === 'RUNNING' && aiStatus.currentStage ? ` · ${aiStatus.currentStage}` : ''}
                {(aiStatus.elapsedSec ?? 0) > 0 ? ` · ${formatDuration(aiStatus.elapsedSec ?? 0)}` : ''}
              </span>
              <span className="text-[var(--fv-ink-secondary)]">
                <strong style={{ color: 'var(--fv-gold)' }}>{aiStatus.progressPct ?? 0}%</strong>
                {' · '}Merchants <strong>{aiStatus.merchantsProcessed.toLocaleString('en-IN')}/{aiStatus.merchantsTotal.toLocaleString('en-IN')}</strong>
                {(aiStatus.actionableTxnsTotal ?? 0) > 0 && (
                  <>
                    {' · '}Txns <strong>{(aiStatus.txnsProcessed ?? 0).toLocaleString('en-IN')}/{(aiStatus.actionableTxnsTotal ?? 0).toLocaleString('en-IN')}</strong>
                  </>
                )}
                {' · '}Updated <strong style={{ color: 'var(--fv-accent)' }}>{aiStatus.txnsUpdated.toLocaleString('en-IN')}</strong>
              </span>
            </div>
            {(aiStatus.status === 'RUNNING' || aiStatus.status === 'COMPLETED' || aiStatus.status === 'STOPPED') && (
              <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--fv-elevated)]">
                <div
                  className="h-full rounded-full transition-[width] duration-200"
                  style={{
                    width: `${aiStatus.status === 'COMPLETED' ? 100 : Math.max(1, aiStatus.progressPct ?? 0)}%`,
                    background: aiStatus.status === 'STOPPED' ? 'var(--fv-warn)' : 'linear-gradient(90deg, var(--fv-accent), var(--fv-gold))',
                  }}
                />
              </div>
            )}
            <div className="flex flex-wrap items-center justify-between gap-2 text-[10.5px] tabular-nums text-[var(--fv-ink-muted)]">
              <span>
                {aiStatus.currentMerchant && aiStatus.status === 'RUNNING'
                  ? `Now analyzing: ${aiStatus.currentMerchant}`
                  : aiStatus.currentStage || ''}
              </span>
              <span>
                {(aiStatus.totalUncatStart ?? 0) > 0 ? `Started: ${(aiStatus.totalUncatStart ?? 0).toLocaleString('en-IN')} uncat · ` : ''}
                {(aiStatus.rulesUpdated ?? 0) > 0 ? `Rules: ${aiStatus.rulesUpdated} · ` : ''}
                Generic/opaque moved to Other: <strong>{aiStatus.skippedNoise.toLocaleString('en-IN')}</strong>
                {(aiStatus.skippedUncertain ?? 0) > 0 ? ` · Uncertain: ${(aiStatus.skippedUncertain ?? 0).toLocaleString('en-IN')}` : ''}
                {(aiStatus.failedBatches ?? 0) > 0 ? ` · Failed batches: ${aiStatus.failedBatches}` : ''}
              </span>
            </div>
            {aiStatus.skippedNoise > 0 && (
              <p className="text-[10.5px] text-[var(--fv-ink-muted)]">
                {aiStatus.skippedNoise.toLocaleString('en-IN')} generic/opaque alert(s) (no merchant name or masked/QR UPI handle) were moved once to Other Expense / Other Income so you won&apos;t keep reviewing them.
              </p>
            )}
            {aiStatus.error && (
              <p className="text-[11.5px] text-[var(--fv-warn)]">{aiStatus.error}</p>
            )}
            {aiStatus.recentMappings.length > 0 && (
              <div className="flex flex-wrap gap-1.5">
                {aiStatus.recentMappings.slice(0, 8).map((m, idx) => (
                  <span
                    key={`${m.merchant}_${idx}`}
                    className="rounded-md bg-[var(--fv-elevated)] px-2 py-0.5 text-[10.5px] text-[var(--fv-ink-secondary)]"
                  >
                    <strong className="text-[var(--fv-ink)]">{m.merchant.slice(0, 22)}</strong> → {m.category} ({m.txns})
                  </span>
                ))}
              </div>
            )}
          </div>
        )}
      </div>

      {/* 4 KPI Summary Cards */}
      <div className="grid grid-cols-2 gap-4 xl:grid-cols-4">
        <div className="fv-card p-5">
          <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">Monthly Income</div>
          <div className="tabular-nums mt-2 text-[22px] font-semibold text-[var(--fv-ink)]">{formatINR(liveIncome)}</div>
          <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
            {b?.detectedIncome ? `Mail credits: ${formatCompactINR(b.detectedIncome)}` : 'Set or auto-fill from salary'}
          </div>
        </div>
        <div className="fv-card p-5">
          <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">Total Outflow</div>
          <div className="tabular-nums mt-2 text-[22px] font-semibold text-[var(--fv-ink)]">{formatINR(totalOutflow)}</div>
          <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
            Categorized {formatCompactINR(liveNeedsSpent + liveWantsSpent)}
            {detectedUncat > 0 ? ` · Uncat ${formatCompactINR(detectedUncat)}` : ''}
            {` · Inv ${formatCompactINR(liveInvSpent)}`}
            {cardExcluded > 0 ? ` · Excl. ${formatCompactINR(cardExcluded)} card bills` : ''}
          </div>
        </div>
        <div className="fv-card p-5">
          <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">Cash Balance</div>
          <div
            style={{ color: cashBalance > 0 ? 'var(--fv-profit)' : cashBalance < 0 ? 'var(--fv-danger)' : 'var(--fv-ink)' }}
            className="tabular-nums mt-2 text-[22px] font-semibold"
          >
            {formatINR(cashBalance)}
          </div>
          <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
            {liveIncome > 0 ? `${((totalOutflow / liveIncome) * 100).toFixed(1)}% of income allocated` : 'Add income to measure'}
          </div>
        </div>
        <div className="fv-card p-5">
          <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">Savings Rate</div>
          <div
            style={{ color: savingsRate >= 20 ? 'var(--fv-profit)' : savingsRate >= 0 ? 'var(--fv-gold)' : 'var(--fv-danger)' }}
            className="tabular-nums mt-2 text-[22px] font-semibold"
          >
            {liveIncome > 0 ? `${savingsRate.toFixed(1)}%` : '—'}
          </div>
          <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
            Target ≥ 20% ({formatCompactINR(liveInvTarget)} inv goal)
          </div>
        </div>
      </div>

      {/* Budget Intelligence & AI Spend Coach (mirrors PortfolioAiPanel) */}
      {selectedMonth && (
        <BudgetAiPanel monthKey={selectedMonth} refreshKey={insightsRefreshKey} />
      )}

      {/* Charts Row: Target vs Actual + Category Donut */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
        <div className="fv-card p-5">
          <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            {needsPct}/{wantsPct}/{invPct} Target vs Actual Spent
          </h2>
          <div className="h-64">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={targetVsActualData} margin={{ top: 8, right: 12, left: 0, bottom: 4 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" vertical={false} />
                <XAxis dataKey="bucket" tick={{ fill: 'var(--fv-axis)', fontSize: 12 }} />
                <YAxis tickFormatter={formatCompactINR} width={60} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                <Legend wrapperStyle={{ fontSize: 12 }} />
                <Bar dataKey="Target" fill="#8A8379" radius={[5, 5, 0, 0]} maxBarSize={44} />
                <Bar dataKey="Actual" fill="#9E2A47" radius={[5, 5, 0, 0]} maxBarSize={44} />
              </BarChart>
            </ResponsiveContainer>
          </div>
          {detectedUncat > 0 && (
            <p className="mt-2 text-[11px] text-[var(--fv-warn)]">
              {formatINR(detectedUncat)} in Uncategorized debits is excluded from Wants ({coveragePct ?? 0}% of month debits categorized).
            </p>
          )}
        </div>

        <div className="fv-card p-5">
          <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            Actual Debit Spend by Category ({selectedMonth ? formatMonthLabel(selectedMonth) : 'Month'})
          </h2>
          {pieData.length === 0 ? (
            <div className="flex h-64 items-center justify-center text-[12.5px] text-[var(--fv-ink-muted)]">
              No debit transactions recorded for {selectedMonth || 'this month'}.
            </div>
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <PieChart>
                  <Pie data={pieData} dataKey="value" nameKey="name" innerRadius={52} outerRadius={84} paddingAngle={3}>
                    {pieData.map((entry, idx) => (
                      <Cell key={entry.name} fill={PIE_COLORS[idx % PIE_COLORS.length]} />
                    ))}
                  </Pie>
                  <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                  <Legend wrapperStyle={{ fontSize: 11 }} />
                </PieChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>
      </div>

      {/* 12-Month Salary vs Outflow & Savings Trend */}
      {trendData.length > 0 && (
        <div className="fv-card p-5">
          <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            12-Month Salary, Outflow &amp; Savings Trend
          </h2>
          <div className="h-64">
            <ResponsiveContainer width="100%" height="100%">
              <ComposedChart data={trendData} margin={{ top: 8, right: 16, left: 0, bottom: 4 }}>
                <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" vertical={false} />
                <XAxis dataKey="month" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                <YAxis tickFormatter={formatCompactINR} width={60} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                <Legend wrapperStyle={{ fontSize: 12 }} />
                <Bar dataKey="Salary" fill="#C69C4E" radius={[4, 4, 0, 0]} maxBarSize={24} />
                <Bar dataKey="Outflow" fill="#C47560" radius={[4, 4, 0, 0]} maxBarSize={24} />
                <Line type="monotone" dataKey="Savings" stroke="#D8B168" strokeWidth={2.3} dot={{ r: 3 }} />
              </ComposedChart>
            </ResponsiveContainer>
          </div>
        </div>
      )}

      {/* Smart Budget Builder + Planned Bills/SIPs */}
      <div className="grid grid-cols-1 gap-5 xl:grid-cols-2">
        <form onSubmit={handleSave} className="fv-card space-y-4 p-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Monthly Allocation Builder</h2>
              <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Customize split percentages and override detected actuals if needed.
              </p>
            </div>
            <div className="flex gap-1.5">
              {PRESETS.map((p) => (
                <button
                  key={p.label}
                  type="button"
                  onClick={() => {
                    setNeedsPct(p.n);
                    setWantsPct(p.w);
                    setInvPct(p.i);
                  }}
                  className="fv-btn-secondary px-2 py-1 text-[11px]"
                >
                  {p.label}
                </button>
              ))}
            </div>
          </div>

          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Month (YYYY-MM)</label>
              <input value={selectedMonth} onChange={(e) => setSelectedMonth(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" />
            </div>
            <div>
              <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Monthly Income / Salary (INR)</label>
              <input type="number" step="0.01" value={income} onChange={(e) => setIncome(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" />
            </div>
          </div>

          <div className="grid grid-cols-3 gap-2.5">
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Needs % ({formatCompactINR(liveNeedsTarget)})</label>
              <input type="number" min={0} max={100} value={needsPct} onChange={(e) => setNeedsPct(Number(e.target.value))} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Wants % ({formatCompactINR(liveWantsTarget)})</label>
              <input type="number" min={0} max={100} value={wantsPct} onChange={(e) => setWantsPct(Number(e.target.value))} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Inv % ({formatCompactINR(liveInvTarget)})</label>
              <input type="number" min={0} max={100} value={invPct} onChange={(e) => setInvPct(Number(e.target.value))} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
          </div>
          {Math.abs(pctSum - 100) > 0.01 && (
            <p className="text-[11.5px] font-medium text-[var(--fv-danger)]">Split must total 100% (currently {pctSum}%).</p>
          )}

          <div className="grid grid-cols-3 gap-2.5">
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Needs Actual</label>
              <input type="number" step="0.01" value={needsSpent} onChange={(e) => setNeedsSpent(e.target.value)} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Wants Actual</label>
              <input type="number" step="0.01" value={wantsSpent} onChange={(e) => setWantsSpent(e.target.value)} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
            <div>
              <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Investments Actual</label>
              <input type="number" step="0.01" value={invSpent} onChange={(e) => setInvSpent(e.target.value)} className="fv-input w-full px-2.5 py-2 text-[12.5px]" />
            </div>
          </div>

          <div>
            <label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Notes</label>
            <input value={notes} onChange={(e) => setNotes(e.target.value)} placeholder="Optional month note (bonus, rent hike, festival spend…)" className="fv-input w-full px-3 py-2 text-[12.5px]" />
          </div>

          <button type="submit" disabled={saving} className="fv-btn-primary inline-flex w-full items-center justify-center gap-2 py-2.5 text-[12.5px]">
            <Save className="h-4 w-4" /> {saving ? 'Saving…' : `Save ${formatMonthLabel(selectedMonth)} Plan`}
          </button>
        </form>

        {/* Planned Bills, EMIs & SIPs */}
        <div className="fv-card flex flex-col p-5">
          <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Planned Bills, EMIs &amp; SIPs</h2>
          <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
            Break down your monthly targets into line items (click Save Plan to persist).
          </p>

          <div className="mt-3 grid grid-cols-3 gap-2 text-[11px]">
            <div className="fv-subcard p-2.5">
              <div className="text-[var(--fv-ink-muted)]">Needs Planned</div>
              <div className="tabular-nums mt-0.5 font-semibold">{formatCompactINR(bucketTotals.NEEDS)} / {formatCompactINR(liveNeedsTarget)}</div>
            </div>
            <div className="fv-subcard p-2.5">
              <div className="text-[var(--fv-ink-muted)]">Wants Planned</div>
              <div className="tabular-nums mt-0.5 font-semibold">{formatCompactINR(bucketTotals.WANTS)} / {formatCompactINR(liveWantsTarget)}</div>
            </div>
            <div className="fv-subcard p-2.5">
              <div className="text-[var(--fv-ink-muted)]">Inv Planned</div>
              <div className="tabular-nums mt-0.5 font-semibold text-[var(--fv-accent)]">{formatCompactINR(bucketTotals.INVESTMENTS)} / {formatCompactINR(liveInvTarget)}</div>
            </div>
          </div>

          <div className="mt-3 grid grid-cols-[110px_1fr_92px_auto] gap-2">
            <select
              value={newItem.bucket}
              onChange={(e) => setNewItem((n) => ({ ...n, bucket: e.target.value as typeof newItem.bucket }))}
              className="fv-input px-2 py-1.5 text-[12px]"
            >
              <option value="NEEDS">Needs</option>
              <option value="WANTS">Wants</option>
              <option value="INVESTMENTS">Invest</option>
            </select>
            <input
              value={newItem.label}
              onChange={(e) => setNewItem((n) => ({ ...n, label: e.target.value }))}
              placeholder="e.g. Rent, SIP Nifty 50"
              className="fv-input px-2.5 py-1.5 text-[12px]"
            />
            <input
              type="number"
              value={newItem.plannedAmount}
              onChange={(e) => setNewItem((n) => ({ ...n, plannedAmount: e.target.value }))}
              placeholder="₹ Plan"
              className="fv-input px-2.5 py-1.5 text-[12px]"
            />
            <button type="button" onClick={handleAddLineItem} className="fv-btn-secondary inline-flex items-center justify-center px-2.5">
              <Plus className="h-4 w-4" />
            </button>
          </div>

          <div className="mt-3 max-h-56 flex-1 divide-y divide-[var(--fv-border)]/70 overflow-y-auto">
            {lineItems.length === 0 ? (
              <p className="py-8 text-center text-[12px] text-[var(--fv-ink-muted)]">
                No line items yet — add recurring rent, EMIs, groceries, or SIPs above, or add detected mail items below.
              </p>
            ) : (
              lineItems.map((item, idx) => (
                <div key={item.itemKey || idx} className="flex items-center gap-2 py-2 text-[12px]">
                  <input
                    type="checkbox"
                    checked={Boolean(item.paid)}
                    onChange={(e) =>
                      setLineItems((prev) =>
                        prev.map((row, i) => (i === idx ? { ...row, paid: e.target.checked } : row))
                      )
                    }
                    className="h-3.5 w-3.5 accent-[var(--fv-accent)]"
                    title="Mark paid"
                  />
                  <span className="rounded bg-[var(--fv-elevated)] px-1.5 py-0.5 text-[10px] font-semibold uppercase text-[var(--fv-ink-muted)]">
                    {item.bucket}
                  </span>
                  <span className={`min-w-0 flex-1 truncate ${item.paid ? 'line-through opacity-60' : 'text-[var(--fv-ink)]'}`}>
                    {item.label}
                  </span>
                  <span className="tabular-nums font-semibold text-[var(--fv-ink)]">
                    {formatINR(Number(item.plannedAmount || 0))}
                  </span>
                  <button
                    type="button"
                    onClick={() => setLineItems((prev) => prev.filter((_, i) => i !== idx))}
                    className="rounded p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-danger-soft)] hover:text-[var(--fv-danger)]"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                </div>
              ))
            )}
          </div>

          {detectedRecurring.length > 0 && (
            <div className="mt-4 border-t border-[var(--fv-border)] pt-3">
              <div className="mb-2 flex items-center justify-between gap-2">
                <span className="text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--fv-accent)]">
                  Detected Investments &amp; Spends ({detectedRecurring.length})
                </span>
                <button
                  type="button"
                  onClick={() => {
                    setLineItems((prev) => {
                      const existingLabels = new Set(prev.map((x) => x.label.toLowerCase()));
                      const additions = detectedRecurring
                        .filter((d) => !existingLabels.has(d.label.toLowerCase()))
                        .map((d, i) => ({
                          bucket: d.bucket,
                          itemKey: `mail_${d.bucket.toLowerCase()}_${i}_${Date.now()}`,
                          label: d.label,
                          plannedAmount: Number(d.amount || 0),
                          actualAmount: Number(d.amount || 0),
                          paid: true,
                          detectedFromMail: true,
                          userVerified: false,
                          matchedTxnCount: Number(d.txn_count || 1),
                          sourceNote: `Auto-detected (${d.category})`,
                        }));
                      return [...prev, ...additions];
                    });
                    flash('ok', 'Added detected mail investments & spends to your plan. Click Save Plan to persist.');
                  }}
                  className="fv-btn-secondary px-2 py-0.5 text-[11px]"
                >
                  + Add All to Plan
                </button>
              </div>
              <div className="flex flex-wrap gap-1.5">
                {detectedRecurring.slice(0, 10).map((d, idx) => (
                  <button
                    key={`${d.category}_${d.label}_${idx}`}
                    type="button"
                    onClick={() => {
                      setLineItems((prev) => {
                        if (prev.some((x) => x.label.toLowerCase() === d.label.toLowerCase())) return prev;
                        return [
                          ...prev,
                          {
                            bucket: d.bucket,
                            itemKey: `mail_${idx}_${Date.now()}`,
                            label: d.label,
                            plannedAmount: Number(d.amount || 0),
                            actualAmount: Number(d.amount || 0),
                            paid: true,
                            detectedFromMail: true,
                            userVerified: false,
                            matchedTxnCount: Number(d.txn_count || 1),
                            sourceNote: `Auto-detected (${d.category})`,
                          },
                        ];
                      });
                    }}
                    className="rounded-md border border-[var(--fv-border)] bg-[var(--fv-elevated)] px-2 py-1 text-[10.5px] text-[var(--fv-ink-secondary)] hover:border-[var(--fv-accent)] hover:text-[var(--fv-ink)]"
                    title={`${d.category} · ${d.txn_count} txn(s) — click to add`}
                  >
                    + {d.label.slice(0, 20)} · <strong className="tabular-nums">{formatCompactINR(Number(d.amount))}</strong>
                  </button>
                ))}
              </div>
            </div>
          )}
        </div>
      </div>

      {/* Month-End Salary Check History (Full Width with Totals, Filters & Sorting) */}
      <div>
        <div className="fv-card overflow-hidden p-5">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">
              Month-End Salary Check History ({filteredSalaryHistory.length})
            </h2>
            {hasSalFilters && (
              <button
                type="button"
                onClick={resetSalFilters}
                className="inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--fv-gold)] hover:underline"
              >
                <RotateCcw className="h-3 w-3" /> Reset
              </button>
            )}
          </div>

          {/* Live Totals Strip (tracks active filters) */}
          <div className="mb-3 grid grid-cols-2 gap-2 sm:grid-cols-4">
            <div className="fv-subcard px-3 py-2">
              <div className="text-[10px] uppercase tracking-wider text-[var(--fv-ink-muted)]">Total Credited</div>
              <div className="tabular-nums mt-0.5 text-[14px] font-semibold text-[var(--fv-gold)]">
                {formatINR(salaryTotals.total)}
              </div>
            </div>
            <div className="fv-subcard px-3 py-2">
              <div className="text-[10px] uppercase tracking-wider text-[var(--fv-ink-muted)]">Credited Months</div>
              <div className="tabular-nums mt-0.5 text-[14px] font-semibold text-[var(--fv-ink)]">
                {salaryTotals.creditedCount} / {salaryTotals.rowCount}
              </div>
            </div>
            <div className="fv-subcard px-3 py-2">
              <div className="text-[10px] uppercase tracking-wider text-[var(--fv-ink-muted)]">Filtered Avg</div>
              <div className="tabular-nums mt-0.5 text-[14px] font-semibold text-[var(--fv-ink)]">
                {salaryTotals.avg > 0 ? formatINR(salaryTotals.avg) : '—'}
              </div>
            </div>
            <div className="fv-subcard px-3 py-2">
              <div className="text-[10px] uppercase tracking-wider text-[var(--fv-ink-muted)]">Highest Credit</div>
              <div className="tabular-nums mt-0.5 text-[14px] font-semibold text-[var(--fv-ink)]">
                {salaryTotals.max > 0 ? formatINR(salaryTotals.max) : '—'}
              </div>
            </div>
          </div>

          {/* Filters & Sort Controls */}
          <div className="mb-3 grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-5">
            <div className="relative sm:col-span-2 lg:col-span-1">
              <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-[var(--fv-ink-muted)]" />
              <input
                type="text"
                aria-label="Search salary history"
                value={salSearch}
                onChange={(e) => setSalSearch(e.target.value)}
                placeholder="Search month or bank…"
                className="fv-input w-full py-1.5 pl-8 pr-2.5 text-[11.5px]"
              />
            </div>
            <select
              aria-label="Filter salary history by year"
              value={salYear}
              onChange={(e) => setSalYear(e.target.value)}
              className="fv-input px-2.5 py-1.5 text-[11.5px]"
            >
              <option value="">All Years</option>
              {salaryYears.map((y) => (
                <option key={y} value={y}>{y}</option>
              ))}
            </select>
            <select
              aria-label="Filter salary history by status"
              value={salStatus}
              onChange={(e) => setSalStatus(e.target.value as typeof salStatus)}
              className="fv-input px-2.5 py-1.5 text-[11.5px]"
            >
              <option value="ALL">All Statuses</option>
              <option value="CREDITED">Credited</option>
              <option value="PENDING_MONTH_END">Pending</option>
              <option value="NOT_DETECTED">Not Found</option>
            </select>
            <select
              aria-label="Filter salary history by match source"
              value={salMatch}
              onChange={(e) => setSalMatch(e.target.value as typeof salMatch)}
              className="fv-input px-2.5 py-1.5 text-[11.5px]"
            >
              <option value="ALL">All Sources</option>
              <option value="SALARY_MAIL">Salary Mail</option>
              <option value="MONTH_END_CREDIT">Month-End Credit</option>
            </select>
            <select
              aria-label="Sort salary history"
              value={`${salSortBy}:${salSortDir}`}
              onChange={(e) => {
                const [col, dir] = e.target.value.split(':') as [typeof salSortBy, typeof salSortDir];
                setSalSortBy(col);
                setSalSortDir(dir);
              }}
              className="fv-input px-2.5 py-1.5 text-[11.5px]"
            >
              <option value="month:desc">Sort: Newest Month</option>
              <option value="month:asc">Sort: Oldest Month</option>
              <option value="amount:desc">Sort: Highest Amount</option>
              <option value="amount:asc">Sort: Lowest Amount</option>
              <option value="salaryDate:desc">Sort: Latest Credit Date</option>
              <option value="salaryDate:asc">Sort: Earliest Credit Date</option>
              <option value="merchant:asc">Sort: Bank A–Z</option>
              <option value="status:desc">Sort: Status</option>
            </select>
          </div>

          <div className="max-h-72 overflow-x-auto overflow-y-auto">
            <table className="w-full min-w-[580px] text-left text-[12px]">
              <thead className="sticky top-0 z-10 bg-[var(--fv-elevated)] text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
                <tr>
                  <th className="px-3 py-2.5">
                    <button type="button" onClick={() => toggleSalSort('month')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Month {salSortIcon('month')}
                    </button>
                  </th>
                  <th className="px-3 py-2.5">
                    <button type="button" onClick={() => toggleSalSort('checkDate')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Last-Day Check {salSortIcon('checkDate')}
                    </button>
                  </th>
                  <th className="px-3 py-2.5">
                    <button type="button" onClick={() => toggleSalSort('salaryDate')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Credited Date {salSortIcon('salaryDate')}
                    </button>
                  </th>
                  <th className="px-3 py-2.5">
                    <button type="button" onClick={() => toggleSalSort('merchant')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Bank / Mail {salSortIcon('merchant')}
                    </button>
                  </th>
                  <th className="px-3 py-2.5 text-right">
                    <button type="button" onClick={() => toggleSalSort('amount')} className="ml-auto inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Amount {salSortIcon('amount')}
                    </button>
                  </th>
                  <th className="px-3 py-2.5 text-right">
                    <button type="button" onClick={() => toggleSalSort('status')} className="ml-auto inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                      Status {salSortIcon('status')}
                    </button>
                  </th>
                </tr>
              </thead>
              <tbody className="divide-y divide-[var(--fv-border)]/70 tabular-nums">
                {filteredSalaryHistory.length === 0 ? (
                  <tr>
                    <td colSpan={6} className="px-3 py-6 text-center text-[var(--fv-ink-muted)]">
                      No salary check records match the selected filters.
                    </td>
                  </tr>
                ) : (
                  filteredSalaryHistory.map((row) => (
                    <tr
                      key={row.monthKey}
                      onClick={() => void load(row.monthKey)}
                      className="cursor-pointer transition-colors hover:bg-[var(--fv-elevated)]/60"
                    >
                      <td className="px-3 py-2 font-medium text-[var(--fv-ink)]">{formatMonthLabel(row.monthKey)}</td>
                      <td className="px-3 py-2 text-[var(--fv-ink-secondary)]">{row.checkDate}</td>
                      <td className="px-3 py-2 text-[var(--fv-ink-secondary)]">{row.salaryDate || '—'}</td>
                      <td className="max-w-[160px] truncate px-3 py-2 text-[var(--fv-ink-muted)]">{row.merchant || '—'}</td>
                      <td className="px-3 py-2 text-right font-semibold text-[var(--fv-ink)]">
                        {row.salaryAmount ? formatINR(Number(row.salaryAmount)) : '—'}
                      </td>
                      <td className="px-3 py-2 text-right">
                        <span
                          className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                          style={
                            row.status === 'CREDITED'
                              ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }
                              : row.status === 'PENDING_MONTH_END'
                                ? { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
                                : { backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink-muted)' }
                          }
                        >
                          {row.status === 'CREDITED'
                            ? 'Credited'
                            : row.status === 'PENDING_MONTH_END'
                              ? 'Pending'
                              : 'Not Found'}
                        </span>
                      </td>
                    </tr>
                  ))
                )}
              </tbody>
              {filteredSalaryHistory.length > 0 && (
                <tfoot className="sticky bottom-0 border-t border-[var(--fv-border-strong)] bg-[var(--fv-elevated)] font-semibold tabular-nums">
                  <tr>
                    <td colSpan={4} className="px-3 py-2.5 text-[var(--fv-ink)]">
                      Total ({salaryTotals.creditedCount} credited of {salaryTotals.rowCount} month{salaryTotals.rowCount === 1 ? '' : 's'})
                    </td>
                    <td className="px-3 py-2.5 text-right text-[var(--fv-gold)]">
                      {formatINR(salaryTotals.total)}
                    </td>
                    <td className="px-3 py-2.5 text-right text-[11px] text-[var(--fv-ink-muted)]">
                      Avg {salaryTotals.avg > 0 ? formatCompactINR(salaryTotals.avg) : '—'}
                    </td>
                  </tr>
                </tfoot>
              )}
            </table>
          </div>
        </div>
      </div>
    </div>
  );
}

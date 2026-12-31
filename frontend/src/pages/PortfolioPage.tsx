import { type ComponentType, useEffect, useMemo, useRef, useState } from 'react';
import * as XLSX from 'xlsx';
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
import {
  ArrowRight,
  Coins,
  Download,
  Edit2,
  History,
  Landmark,
  Loader2,
  Plus,
  RefreshCw,
  Search,
  Sparkles,
  Trash2,
  Undo2,
  Upload,
  Wallet,
  X,
} from 'lucide-react';
import { api, formatCompactINR, formatINR, humanizeCode, SecurityAuditEvent } from '../api/client';
import { CardStack } from '../components/CardStack';
import { PortfolioAiPanel } from '../components/PortfolioAiPanel';
import MaturityCalendarRaw from '../diy/portfolio/MaturityCalendar';

const MaturityCalendar = MaturityCalendarRaw as unknown as ComponentType<{
  assets?: Array<{
    name?: string;
    bankName?: string;
    category?: string;
    actual?: number;
    currentBalance?: number;
    interestRate?: number;
    maturityDate?: string | null;
  }>;
}>;
import {
  ASSET_FILTER_OPTIONS,
  filterAssetsForOverview,
  sortAssetsForOverview,
} from '../diy/portfolio/assetTableUtils';
import '../diy/theme-overrides.css';
import {
  AssetType,
  BudgetSummary,
  DetectedCard,
  GoldSummary,
  Holding,
  HoldingInput,
  NavSection,
  PortfolioSummary,
} from '../types/finance';

interface PortfolioPageProps {
  summary: PortfolioSummary | null;
  holdings?: Holding[];
  cards: DetectedCard[];
  budgetSummary?: BudgetSummary | null;
  goldSummary?: GoldSummary | null;
  onNavigate?: (section: NavSection) => void;
  onOpenTrends?: (intent: { category?: string; allTime?: boolean; scrollToLedger?: boolean }) => void;
  onChanged?: () => void;
}

const COLORS: Record<string, string> = {
  BANK: '#6E839B',
  FD: '#9E2A47',
  RD: '#6D1D33',
  STOCK: '#B87D56',
  MF: '#D8B168',
  GOLD: '#E5C47B',
};

const CATEGORY_LABEL: Record<AssetType, string> = {
  BANK: 'Savings Account',
  FD: 'Fixed Deposit',
  RD: 'Recurring Deposit',
  STOCK: 'Stocks',
  MF: 'Mutual Funds',
};

function mapRawType(raw: string): AssetType {
  const t = String(raw || '').toUpperCase().replace(/[\s-]/g, '_');
  if (t.includes('FIXED') || t === 'FD') return 'FD';
  if (t.includes('RECURRING') || t === 'RD') return 'RD';
  if (t.includes('STOCK')) return 'STOCK';
  if (t.includes('MUTUAL') || t === 'MF') return 'MF';
  return 'BANK';
}

const EMPTY_FORM: HoldingInput = {
  assetType: 'BANK',
  institution: '',
  name: '',
  accountRef: '',
  currentValue: 0,
  investedValue: 0,
  interestRate: null,
  maturityDate: null,
};

export function PortfolioPage({
  summary,
  holdings = [],
  cards,
  budgetSummary,
  goldSummary,
  onNavigate,
  onOpenTrends,
  onChanged,
}: PortfolioPageProps) {
  const [search, setSearch] = useState('');
  const [categoryFilter, setCategoryFilter] = useState('all');
  const [reviewFocus, setReviewFocus] = useState<'MISSING_RATE' | 'OUTDATED_MATURITY' | 'INCOMPLETE_BASIS' | 'POSSIBLE_DUPLICATE' | null>(null);
  const [sortBy, setSortBy] = useState<'category' | 'value-desc' | 'name' | 'maturity'>('category');
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [form, setForm] = useState<HoldingInput>(EMPTY_FORM);
  const [saving, setSaving] = useState(false);
  const [statusMsg, setStatusMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busyExcel, setBusyExcel] = useState(false);
  const [logsOpen, setLogsOpen] = useState(false);
  const [editLogs, setEditLogs] = useState<SecurityAuditEvent[]>([]);
  const [logsLoading, setLogsLoading] = useState(false);
  const [aiCmd, setAiCmd] = useState('');
  const [aiBusy, setAiBusy] = useState(false);
  const [aiResult, setAiResult] = useState<{
    applied: boolean;
    previewOnly: boolean;
    engine: string;
    elapsedMs: number;
    summary: string;
    commandText: string;
    changes: Array<{ holdingId: number; assetType: string; institution: string; name: string; summary: string }>;
    ambiguous: Array<{ clause: string; candidates: Array<{ id: number; assetType: string; institution: string; name: string; currentValue: number }> }>;
    unresolved: string[];
    undoToken?: string | null;
  } | null>(null);
  const [undoing, setUndoing] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);
  const ledgerRef = useRef<HTMLDivElement>(null);

  const holdingsNetWorth = Number(summary?.netWorth ?? 0);
  const holdingsInvested = Number(summary?.totalInvested ?? 0);
  const totalLiabilities = Number(summary?.totalLiabilities ?? 0);
  const totalMonthlyEmi = Number(summary?.totalMonthlyEmi ?? 0);
  const loansNeedingReview = Number(summary?.loansNeedingReview ?? 0);
  const goldCurrentValue = Number(goldSummary?.currentValue ?? 0);
  // Gold is tracked strictly separately in Gold Inventory (Portfolio AI may still reference it).
  const grossAssets = holdingsNetWorth;
  const netWorth = grossAssets - totalLiabilities;
  const invested = holdingsInvested;
  const gain = holdingsNetWorth - holdingsInvested;

  const monthlyIncome = Number(summary?.cashflow.monthly_income ?? 0);
  const monthlySpend = Number(summary?.cashflow.monthly_spend ?? 0);
  const cashflowMonth = summary?.cashflow.cashflow_month;
  const isCurrentMonth = summary?.cashflow.is_current_month ?? true;
  const savingsRate = monthlyIncome > 0 ? ((monthlyIncome - monthlySpend) / monthlyIncome) * 100 : 0;

  const ccLimit = Number(summary?.creditUtilization.total_limit ?? 0);
  const ccDue = Number(summary?.creditUtilization.total_due ?? 0);
  const ccAvailable = Number(summary?.creditUtilization.available_limit ?? Math.max(0, ccLimit - ccDue));
  const fyLabel = summary?.creditUtilization.fy_label ?? 'FY';
  const fyCycles = Number(summary?.creditUtilization.fy_cycles ?? 0);
  const fyPct = Number(summary?.creditUtilization.fy_utilization_pct ?? 0);
  const fyPeakPct = Number(summary?.creditUtilization.fy_peak_pct ?? 0);
  const currentUtilNum = Number(
    summary?.creditUtilization.current_utilization_pct ?? (ccLimit > 0 ? (ccDue / ccLimit) * 100 : 0)
  );
  const utilPct = currentUtilNum.toFixed(1);
  const utilBarColor =
    currentUtilNum >= 60 ? 'var(--fv-danger)' : currentUtilNum >= 30 ? 'var(--fv-gold)' : 'var(--fv-profit)';

  const mailCount = holdings.filter((h) => h.source !== 'MANUAL').length;
  const manualCount = holdings.filter((h) => h.source === 'MANUAL').length;

  const allocationData = useMemo(
    () =>
      (summary?.allocation ?? []).map((item) => ({
        name: item.asset_type,
        value: Number(item.current_value),
        invested: Number(item.invested_value),
        count: item.count,
      })),
    [summary]
  );

  const bankTotal = useMemo(
    () => holdings.filter((h) => h.assetType === 'BANK').reduce((s, h) => s + Number(h.currentValue || 0), 0),
    [holdings]
  );
  const fdTotal = useMemo(
    () => holdings.filter((h) => h.assetType === 'FD').reduce((s, h) => s + Number(h.currentValue || 0), 0),
    [holdings]
  );
  const rdTotal = useMemo(
    () => holdings.filter((h) => h.assetType === 'RD').reduce((s, h) => s + Number(h.currentValue || 0), 0),
    [holdings]
  );
  const depositHoldings = useMemo(
    () => holdings.filter((h) => h.assetType === 'FD' || h.assetType === 'RD'),
    [holdings]
  );
  const depositWeightedYield = useMemo(() => {
    let w = 0;
    let total = 0;
    for (const d of depositHoldings) {
      const val = Number(d.currentValue || 0);
      const r = Number(d.interestRate || 0);
      if (r > 0 && val > 0) {
        w += val * r;
        total += val;
      }
    }
    return total > 0 ? w / total : 0;
  }, [depositHoldings]);
  const projectedAnnualInterest = useMemo(
    () =>
      depositHoldings.reduce((s, d) => {
        const val = Number(d.currentValue || 0);
        const r = Number(d.interestRate || 0);
        return r > 0 ? s + (val * r) / 100 : s;
      }, 0),
    [depositHoldings]
  );

  const invHoldings = useMemo(
    () => holdings.filter((h) => h.assetType === 'STOCK' || h.assetType === 'MF'),
    [holdings]
  );

  const mfStockTotals = useMemo(() => {
    const investedSum = invHoldings.reduce((s, h) => s + Number(h.investedValue || 0), 0);
    const currentSum = invHoldings.reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const pnl = currentSum - investedSum;
    const pct = investedSum > 0 ? (pnl / investedSum) * 100 : null;
    return { investedSum, currentSum, pnl, pct };
  }, [invHoldings]);

  const invBreakdown = useMemo(
    () =>
      invHoldings
        .map((h) => {
          const investedVal = Number(h.investedValue || 0);
          const currentVal = Number(h.currentValue || 0);
          const ret = currentVal - investedVal;
          return {
            name: h.name.length > 16 ? `${h.name.slice(0, 15)}…` : h.name,
            Invested: investedVal,
            Current: currentVal,
            Return: ret,
            ReturnPct: investedVal > 0 ? (ret / investedVal) * 100 : null,
          };
        })
        .slice(0, 8),
    [invHoldings]
  );

  const targetVsActualData = useMemo(
    () =>
      holdings
        .map((h) => ({
          name: h.name.length > 16 ? `${h.name.slice(0, 15)}…` : h.name,
          Current: Number(h.currentValue || 0),
          Invested: Number(h.investedValue || h.currentValue || 0),
        }))
        .slice(0, 10),
    [holdings]
  );

  const calendarAssets = useMemo(
    () =>
      holdings.map((h) => ({
        name: h.name,
        category: CATEGORY_LABEL[h.assetType] || h.assetType,
        actual: Number(h.currentValue || 0),
        interestRate: h.interestRate != null ? Number(h.interestRate) : 0,
        maturityDate: h.maturityDate || null,
      })),
    [holdings]
  );

  const filteredHoldings = useMemo(() => {
    const todayIso = new Date().toISOString().slice(0, 10);
    const adapted = holdings.map((h) => ({
      ...h,
      category: CATEGORY_LABEL[h.assetType] || h.assetType,
      bankName: h.institution,
    }));
    let filtered = filterAssetsForOverview(adapted, { search, category: categoryFilter });
    if (reviewFocus === 'MISSING_RATE') {
      filtered = filtered.filter((h) => (h.assetType === 'FD' || h.assetType === 'RD') && (!h.interestRate || Number(h.interestRate) <= 0));
    } else if (reviewFocus === 'OUTDATED_MATURITY') {
      filtered = filtered.filter((h) => (h.assetType === 'FD' || h.assetType === 'RD') && Boolean(h.maturityDate) && String(h.maturityDate) < todayIso);
    } else if (reviewFocus === 'INCOMPLETE_BASIS') {
      filtered = filtered.filter((h) => Number(h.currentValue || 0) <= 0 || Number(h.investedValue || 0) <= 0);
    }
    if (sortBy === 'value-desc') {
      return [...filtered].sort((a, b) => Number(b.currentValue || 0) - Number(a.currentValue || 0));
    }
    if (sortBy === 'name') {
      return [...filtered].sort((a, b) => a.name.localeCompare(b.name));
    }
    if (sortBy === 'maturity') {
      return [...filtered].sort((a, b) =>
        String(a.maturityDate || '9999-12-31').localeCompare(String(b.maturityDate || '9999-12-31'))
      );
    }
    return sortAssetsForOverview(filtered);
  }, [holdings, search, categoryFilter, sortBy, reviewFocus]);

  const handleReviewAnomaly = (anomaly: { code: string; title: string; targetSection?: string }) => {
    if (anomaly.code === 'LOANS_NEED_REVIEW') {
      onNavigate?.('loans');
      return;
    }
    if (anomaly.code === 'LOCKED_PDFS') {
      try {
        window.sessionStorage.setItem('fv_focus_vault_docs', 'LOCKED');
      } catch {
        // ignore storage errors
      }
      onNavigate?.('vault');
      return;
    }
    if (anomaly.code === 'UNCATEGORIZED_TXNS') {
      try {
        window.sessionStorage.setItem('fv_focus_ai_categorizer', '1');
      } catch {
        // ignore storage errors
      }
      onNavigate?.('budget');
      return;
    }
    if (anomaly.code === 'GOLD_RATE_MISSING' || anomaly.code === 'GOLD_RATE_STALE' || anomaly.targetSection === 'gold') {
      onNavigate?.('gold');
      return;
    }
    if (
      anomaly.code === 'MISSING_RATE' ||
      anomaly.code === 'OUTDATED_MATURITY' ||
      anomaly.code === 'INCOMPLETE_BASIS' ||
      anomaly.code === 'POSSIBLE_DUPLICATE'
    ) {
      setSearch('');
      setCategoryFilter('all');
      setReviewFocus(anomaly.code);
      window.setTimeout(() => {
        ledgerRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      }, 40);
      return;
    }
    if (anomaly.targetSection === 'trends') {
      onNavigate?.('trends');
    } else if (anomaly.targetSection && anomaly.targetSection !== 'portfolio') {
      onNavigate?.(anomaly.targetSection as NavSection);
    } else {
      ledgerRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
  };

  const curBudget = budgetSummary?.currentBudget;

  const openAdd = () => {
    setEditingId(null);
    setForm(EMPTY_FORM);
    setModalOpen(true);
  };

  const openEdit = (h: Holding) => {
    setEditingId(h.id);
    setForm({
      assetType: h.assetType,
      institution: h.institution,
      name: h.name,
      accountRef: h.accountRef || '',
      currentValue: Number(h.currentValue || 0),
      investedValue: Number(h.investedValue || 0),
      interestRate: h.interestRate != null ? Number(h.interestRate) : null,
      maturityDate: h.maturityDate || null,
    });
    setModalOpen(true);
  };

  const flash = (kind: 'ok' | 'err', text: string) => {
    setStatusMsg({ kind, text });
    window.setTimeout(() => setStatusMsg(null), 4500);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!form.name.trim() || !form.institution.trim()) {
      flash('err', 'Institution and Account/Asset name are required.');
      return;
    }
    setSaving(true);
    try {
      const isMarketAsset = form.assetType === 'STOCK' || form.assetType === 'MF';
      const payload: HoldingInput = {
        ...form,
        institution: form.institution.trim(),
        name: form.name.trim(),
        accountRef: form.accountRef?.trim() || undefined,
        currentValue: Number(form.currentValue) || 0,
        investedValue: Number(form.investedValue) > 0 ? Number(form.investedValue) : Number(form.currentValue) || 0,
        interestRate: !isMarketAsset && form.interestRate != null && Number(form.interestRate) > 0 ? Number(form.interestRate) : null,
        maturityDate: !isMarketAsset ? form.maturityDate?.trim() || null : null,
      };
      if (editingId != null) {
        await api.updateHolding(editingId, payload);
        if (reviewFocus) {
          setReviewFocus(null);
          flash('ok', `Updated ${payload.name} — showing all holdings again.`);
        } else {
          flash('ok', `Updated ${payload.name}.`);
        }
      } else {
        await api.createHolding(payload);
        flash('ok', `Added ${payload.name}.`);
      }
      setModalOpen(false);
      onChanged?.();
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Could not save asset.');
    } finally {
      setSaving(false);
    }
  };

  useEffect(() => {
    if (!reviewFocus || holdings.length === 0) return;
    const todayIso = new Date().toISOString().slice(0, 10);
    const stillHasIssue = holdings.some((h) => {
      if (reviewFocus === 'MISSING_RATE') {
        return (h.assetType === 'FD' || h.assetType === 'RD') && (!h.interestRate || Number(h.interestRate) <= 0);
      }
      if (reviewFocus === 'OUTDATED_MATURITY') {
        return (h.assetType === 'FD' || h.assetType === 'RD') && Boolean(h.maturityDate) && String(h.maturityDate) < todayIso;
      }
      if (reviewFocus === 'INCOMPLETE_BASIS') {
        return Number(h.currentValue || 0) <= 0 || Number(h.investedValue || 0) <= 0;
      }
      return true;
    });
    if (!stillHasIssue) {
      setReviewFocus(null);
    }
  }, [holdings, reviewFocus]);

  const runAiCommand = async (previewOnly: boolean, holdingIdHint?: number, overrideText?: string) => {
    const cmdText = (overrideText ?? aiCmd).trim();
    if (!cmdText) return;
    setAiBusy(true);
    try {
      const res = await api.runHoldingAiCommand(cmdText, { previewOnly, holdingIdHint });
      setAiResult({ ...res, commandText: cmdText });
      if (res.applied) {
        onChanged?.();
      }
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'AI update failed.');
    } finally {
      setAiBusy(false);
    }
  };

  const handleUndoAi = async () => {
    if (!aiResult?.undoToken) return;
    setUndoing(true);
    try {
      const res = await api.undoHoldingAiCommand(aiResult.undoToken);
      setAiResult((prev) => (prev ? { ...prev, applied: false, undoToken: null, summary: res.summary } : null));
      onChanged?.();
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Could not undo AI update.');
    } finally {
      setUndoing(false);
    }
  };

  const openLogs = async () => {
    setLogsOpen(true);
    setLogsLoading(true);
    try {
      const rows = await api.getHoldingLogs(50);
      setEditLogs(rows);
    } catch {
      setEditLogs([]);
    } finally {
      setLogsLoading(false);
    }
  };

  const handleDelete = async (h: Holding) => {
    try {
      await api.deleteHolding(h.id);
      flash('ok', `Deleted ${h.name}.`);
      onChanged?.();
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Could not delete asset.');
    }
  };

  const handleExportExcel = async () => {
    setBusyExcel(true);
    try {
      const filename = await api.downloadReportFile('/api/reports/export/assets', 'finvault_assets.xlsx');
      flash('ok', `Exported ${filename}.`);
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Excel export failed.');
    } finally {
      setBusyExcel(false);
    }
  };

  const handleImportExcel = async (file: File | null) => {
    if (!file) return;
    setBusyExcel(true);
    try {
      const buf = await file.arrayBuffer();
      const wb = XLSX.read(buf, { type: 'array' });
      const sheet = wb.Sheets['Holdings & Assets'] ?? wb.Sheets[wb.SheetNames[0]];
      const rows = XLSX.utils.sheet_to_json<Record<string, unknown>>(sheet, { defval: '' });
      let count = 0;
      for (const r of rows) {
        const name = String(r.Name ?? r.name ?? r['Account Name'] ?? r.Asset ?? '').trim();
        const inst = String(r.Institution ?? r.Bank ?? r['Bank Name'] ?? r.bankName ?? name).trim();
        const rawType = String(r.Type ?? r.Category ?? r.assetType ?? r['Asset Type'] ?? 'BANK').trim();
        const cur = Number(String(r['Current Value'] ?? r.currentBalance ?? r.Actual ?? r.Amount ?? r.Balance ?? 0).replace(/[₹,\s]/g, ''));
        const inv = Number(String(r['Invested Value'] ?? r.investedAmount ?? r.Target ?? cur).replace(/[₹,\s]/g, ''));
        if (!name || !Number.isFinite(cur)) continue;
        await api.createHolding({
          assetType: mapRawType(rawType),
          institution: inst || name,
          name,
          currentValue: cur,
          investedValue: Number.isFinite(inv) ? inv : cur,
          interestRate: r['Interest Rate'] || r.interestRate ? Number(r['Interest Rate'] || r.interestRate) : null,
          maturityDate: r['Maturity Date'] || r.maturityDate ? String(r['Maturity Date'] || r.maturityDate).slice(0, 10) : null,
        });
        count++;
      }
      flash('ok', `Imported ${count} asset row(s) from ${file.name}.`);
      onChanged?.();
    } catch (err) {
      flash('err', err instanceof Error ? err.message : 'Excel import failed.');
    } finally {
      setBusyExcel(false);
      if (fileRef.current) fileRef.current.value = '';
    }
  };

  return (
    <div className="space-y-6">
      {/* Unified Portfolio Command Header */}
      <div className="fv-hero flex flex-wrap items-center justify-between gap-4 p-6">
        <div>
          <div className="text-[10.5px] font-semibold uppercase tracking-[0.14em] text-[var(--fv-gold)]">
            Wealth Command Center
          </div>
          <h1 className="mt-0.5 text-[24px] font-semibold tracking-tight text-[var(--fv-ink)]">Portfolio</h1>
          <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
            {holdings.length} account{holdings.length === 1 ? '' : 's'} · {cards.length} card{cards.length === 1 ? '' : 's'}
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button type="button" onClick={openAdd} className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px]">
            <Plus className="h-4 w-4" /> Add Asset
          </button>
          <input
            ref={fileRef}
            type="file"
            accept=".xlsx,.xls"
            className="hidden"
            onChange={(e) => handleImportExcel(e.target.files?.[0] ?? null)}
          />
          <button
            type="button"
            disabled={busyExcel}
            onClick={() => fileRef.current?.click()}
            className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <Upload className="h-3.5 w-3.5" /> Import Excel
          </button>
          <button
            type="button"
            disabled={busyExcel}
            onClick={handleExportExcel}
            title="Export Holdings, Gold Inventory & Summary to Excel"
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <Download className="h-3.5 w-3.5" /> Export Excel
          </button>
          <button
            type="button"
            onClick={() => onChanged?.()}
            title="Refresh portfolio"
            className="fv-btn-secondary inline-flex items-center justify-center p-2"
          >
            <RefreshCw className="h-3.5 w-3.5" />
          </button>
        </div>
      </div>

      {statusMsg && (
        <div
          className={`rounded-xl border px-4 py-2.5 text-[12.5px] font-medium ${
            statusMsg.kind === 'ok'
              ? 'border-[var(--fv-accent)]/40 bg-[var(--fv-accent-soft)] text-[var(--fv-accent)]'
              : 'border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] text-[var(--fv-danger)]'
          }`}
        >
          {statusMsg.text}
        </div>
      )}

      {/* Single Executive 4-KPI Strip */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard
          label="Total Net Worth"
          value={formatINR(netWorth)}
          sub={
            totalLiabilities > 0
              ? `Assets ${formatCompactINR(grossAssets)} · Loans −${formatCompactINR(totalLiabilities)}${totalMonthlyEmi > 0 ? ` · EMI ${formatCompactINR(totalMonthlyEmi)}/mo` : ''}${loansNeedingReview > 0 ? ` (${loansNeedingReview} review)` : ''}`
              : `Basis ${formatINR(invested)}`
          }
        />
        <StatCard
          label="Total P&L"
          value={`${gain > 0 ? '+' : ''}${formatINR(gain)}`}
          tone={gain > 0 ? 'profit' : gain < 0 ? 'danger' : 'neutral'}
          sub={
            gain === 0 && invested > 0 && invested === grossAssets
              ? 'Edit invested amount on MF / Stocks to track returns'
              : invested > 0
                ? `${gain > 0 ? '+' : ''}${((gain / invested) * 100).toFixed(2)}% overall${
                    mfStockTotals.investedSum > 0 && mfStockTotals.pnl !== 0
                      ? ` · MF/Stocks ${mfStockTotals.pnl > 0 ? '+' : ''}${formatCompactINR(mfStockTotals.pnl)} (${mfStockTotals.pnl > 0 ? '+' : ''}${(mfStockTotals.pct ?? 0).toFixed(2)}%)`
                      : ''
                  }`
                : 'Add holdings to track'
          }
        />
        <StatCard
          label={isCurrentMonth ? 'Cashflow & Savings' : 'Latest Cashflow'}
          value={formatINR(monthlyIncome - monthlySpend)}
          tone={monthlyIncome - monthlySpend > 0 ? 'profit' : monthlyIncome - monthlySpend < 0 ? 'danger' : 'neutral'}
          sub={`${cashflowMonth ? `${humanizeCode(cashflowMonth)} · ` : ''}${monthlyIncome > 0 ? `${savingsRate.toFixed(0)}% saved · ` : ''}In ${formatCompactINR(monthlyIncome)} · Out ${formatCompactINR(monthlySpend)}`}
        />
        <div className="fv-card p-5">
          <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            {`Yield & Credit (${fyLabel})`}
          </div>
          <div className="tabular-nums mt-2 text-[22px] font-semibold tracking-tight text-[var(--fv-ink)]">
            {depositWeightedYield > 0 ? `${depositWeightedYield.toFixed(2)}% p.a.` : `${utilPct}% util`}
          </div>
          <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
            {depositWeightedYield > 0
              ? `~${formatINR(projectedAnnualInterest)}/yr interest · Util ${utilPct}%`
              : `${formatINR(ccDue)} used of ${formatINR(ccLimit)}`}
          </div>
          {ccLimit > 0 && (
            <div className="mt-2.5 space-y-1">
              <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--fv-border)]">
                <div
                  className="h-full rounded-full transition-[width] duration-300"
                  style={{ width: `${Math.min(100, Math.max(0, currentUtilNum))}%`, backgroundColor: utilBarColor }}
                />
              </div>
              <div className="tabular-nums flex flex-wrap items-center justify-between gap-1 text-[10.5px] text-[var(--fv-ink-muted)]">
                <span>
                  Avail <strong className="text-[var(--fv-profit)]">{formatCompactINR(ccAvailable)}</strong> / {formatCompactINR(ccLimit)}
                </span>
                {fyCycles > 0 && (
                  <span>FY avg {fyPct.toFixed(1)}%{fyPeakPct > 0 ? ` · pk ${fyPeakPct.toFixed(0)}%` : ''}</span>
                )}
              </div>
            </div>
          )}
        </div>
      </div>

      {/* Linked Vault Pillars */}
      <div className="grid grid-cols-1 gap-4 md:grid-cols-3">
        <button
          onClick={() => onNavigate?.('budget')}
          className="fv-card group flex items-center justify-between p-5 text-left transition-colors hover:border-[var(--fv-accent)]"
        >
          <div className="flex items-start gap-3.5">
            <div
              style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
            >
              <Wallet className="h-5 w-5" />
            </div>
            <div>
              <div className="whitespace-nowrap text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                Budget Tracker · {curBudget?.monthKey ?? 'Current'}
              </div>
              <div className="tabular-nums mt-1 text-[17px] font-semibold text-[var(--fv-ink)]">
                {curBudget ? `${formatINR(curBudget.totalOutflow)} / ${formatINR(curBudget.monthlyIncome)}` : 'Configure Monthly Plan'}
              </div>
              <div className="mt-0.5 text-[12px] text-[var(--fv-ink-secondary)]">
                {curBudget
                  ? `${curBudget.needsPct}/${curBudget.wantsPct}/${curBudget.investmentsPct} split · ${curBudget.userVerified ? 'Verified' : 'Needs review'}`
                  : 'Set up monthly targets'}
              </div>
            </div>
          </div>
          <ArrowRight className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--fv-accent)]" />
        </button>

        <button
          onClick={() => onNavigate?.('gold')}
          className="fv-card group flex items-center justify-between p-5 text-left transition-colors hover:border-[var(--fv-gold)]"
        >
          <div className="flex items-start gap-3.5">
            <div
              style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
            >
              <Coins className="h-5 w-5" />
            </div>
            <div>
              <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                Gold Inventory
              </div>
              <div className="tabular-nums mt-1 text-[17px] font-semibold text-[var(--fv-ink)]">
                {Number(goldSummary?.netWeightGrams ?? 0).toLocaleString('en-IN', { maximumFractionDigits: 4 })} g
                {goldCurrentValue > 0 && (
                  <span className="ml-2 text-[14px] font-medium text-[var(--fv-gold)]">
                    {formatINR(goldCurrentValue)}
                  </span>
                )}
              </div>
              <div className="mt-0.5 text-[12px] text-[var(--fv-ink-secondary)]">
                Tracked separately · {goldSummary?.holdingsCount ?? 0} entries
                {(goldSummary?.unverifiedCount ?? 0) > 0 ? ` · ${goldSummary!.unverifiedCount} to review` : ''}
              </div>
            </div>
          </div>
          <ArrowRight className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--fv-gold)]" />
        </button>

        <button
          onClick={() => onNavigate?.('loans')}
          className="fv-card group flex items-center justify-between p-5 text-left transition-colors hover:border-[var(--fv-danger)]"
        >
          <div className="flex items-start gap-3.5">
            <div
              style={{ backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)' }}
              className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
            >
              <Landmark className="h-5 w-5" />
            </div>
            <div>
              <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                Loans &amp; EMIs
              </div>
              <div
                className="tabular-nums mt-1 text-[17px] font-semibold"
                style={{ color: totalLiabilities > 0 ? 'var(--fv-danger)' : 'var(--fv-ink)' }}
              >
                {formatINR(totalLiabilities)}
              </div>
              <div className="mt-0.5 text-[12px] text-[var(--fv-ink-secondary)]">
                {totalMonthlyEmi > 0 ? `EMI ${formatCompactINR(totalMonthlyEmi)}/mo` : 'No active EMIs'}
                {loansNeedingReview > 0 ? ` · ${loansNeedingReview} review` : ''}
              </div>
            </div>
          </div>
          <ArrowRight className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--fv-danger)]" />
        </button>
      </div>

      {/* Inline AI Intelligence & Suggestions (replaces floating Smart AI button) */}
      <PortfolioAiPanel
        holdings={holdings}
        summary={summary}
        goldSummary={goldSummary}
        onNavigate={onNavigate}
        onReviewAnomaly={handleReviewAnomaly}
        onChanged={onChanged}
      />

      {/* Analytics Grid: Allocation Pie, Category Breakdown + Investments Chart, Maturity Calendar */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2 xl:grid-cols-[minmax(0,1fr)_minmax(0,1.2fr)_300px]">
        {/* Allocation Mix */}
        <div className="fv-card p-5">
          <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            Asset Allocation
          </h2>
          {allocationData.length === 0 ? (
            <div className="flex h-60 items-center justify-center text-center text-[12.5px] text-[var(--fv-ink-muted)]">
              Sync mail or add Bank, FD, RD, Stock, or MF entries to see allocation mix.
            </div>
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <PieChart>
                  <Pie data={allocationData} dataKey="value" nameKey="name" innerRadius={54} outerRadius={84} paddingAngle={3}>
                    {allocationData.map((entry) => (
                      <Cell key={entry.name} fill={COLORS[entry.name] ?? '#8A8379'} />
                    ))}
                  </Pie>
                  <Tooltip
                    formatter={(val: number) => formatINR(val)}
                    contentStyle={{
                      backgroundColor: 'var(--fv-tooltip-bg)',
                      borderColor: 'var(--fv-tooltip-border)',
                      borderRadius: 10,
                    }}
                  />
                  <Legend verticalAlign="bottom" height={28} wrapperStyle={{ fontSize: 11.5 }} />
                </PieChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>

        {/* Category Breakdown & Equity Invested vs Current */}
        <div className="fv-card flex flex-col justify-between p-5">
          <div>
            <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
              Category Breakdown
            </h2>
            <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Bank Balance</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">{formatCompactINR(bankTotal)}</div>
              </div>
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Fixed Deposits</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">{formatCompactINR(fdTotal)}</div>
              </div>
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Recurring Deposits</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">{formatCompactINR(rdTotal)}</div>
              </div>
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Annual Interest</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-accent)]">{formatCompactINR(projectedAnnualInterest)}</div>
              </div>
            </div>
          </div>

          <div className="mt-4">
            {invBreakdown.length > 0 && (
              <div className="mb-1.5 flex flex-wrap items-center justify-between gap-2 text-[11.5px]">
                <span className="font-semibold uppercase tracking-[0.06em] text-[var(--fv-ink-muted)]">
                  Stocks &amp; MF Returns
                </span>
                <span
                  className="tabular-nums font-semibold"
                  style={{
                    color:
                      mfStockTotals.pnl > 0
                        ? 'var(--fv-profit)'
                        : mfStockTotals.pnl < 0
                          ? 'var(--fv-danger)'
                          : 'var(--fv-ink-muted)',
                  }}
                >
                  {mfStockTotals.pnl > 0 ? '+' : ''}
                  {formatINR(mfStockTotals.pnl)}
                  {mfStockTotals.pct != null ? ` (${mfStockTotals.pnl > 0 ? '+' : ''}${mfStockTotals.pct.toFixed(2)}%)` : ''}
                </span>
              </div>
            )}
            <div className="h-44">
            {invBreakdown.length === 0 ? (
              <div className="flex h-full items-center justify-center rounded-xl border border-dashed border-[var(--fv-border-strong)] text-[12px] text-[var(--fv-ink-muted)]">
                Add Stocks or Mutual Funds to track Invested vs Current &amp; Returns.
              </div>
            ) : (
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={invBreakdown} margin={{ top: 4, right: 6, left: -12, bottom: 0 }}>
                  <CartesianGrid stroke="var(--fv-grid)" strokeDasharray="3 3" vertical={false} />
                  <XAxis dataKey="name" tick={{ fill: 'var(--fv-axis)', fontSize: 10.5 }} axisLine={false} tickLine={false} />
                  <YAxis tickFormatter={formatCompactINR} tick={{ fill: 'var(--fv-axis)', fontSize: 10.5 }} axisLine={false} tickLine={false} />
                  <Tooltip
                    content={({ active, payload, label }) => {
                      if (!active || !payload?.length) return null;
                      const d = payload[0]?.payload as { Invested: number; Current: number; Return: number; ReturnPct: number | null };
                      const tone = d.Return > 0 ? 'var(--fv-profit)' : d.Return < 0 ? 'var(--fv-danger)' : 'var(--fv-ink-muted)';
                      return (
                        <div
                          className="rounded-lg border p-2.5 text-[11.5px] shadow-md tabular-nums"
                          style={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)' }}
                        >
                          <div className="mb-1 font-semibold text-[var(--fv-ink)]">{label}</div>
                          <div className="text-[var(--fv-ink-secondary)]">Invested: {formatINR(d.Invested)}</div>
                          <div className="text-[var(--fv-ink)]">Current: {formatINR(d.Current)}</div>
                          <div className="mt-0.5 font-semibold" style={{ color: tone }}>
                            Returns: {d.Return > 0 ? '+' : ''}
                            {formatINR(d.Return)}
                            {d.ReturnPct != null ? ` (${d.Return > 0 ? '+' : ''}${d.ReturnPct.toFixed(2)}%)` : ''}
                          </div>
                        </div>
                      );
                    }}
                  />
                  <Bar dataKey="Invested" fill="#7D6B71" radius={[4, 4, 0, 0]} />
                  <Bar dataKey="Current" fill="#9E2A47" radius={[4, 4, 0, 0]} />
                </BarChart>
              </ResponsiveContainer>
            )}
            </div>
          </div>
        </div>

        {/* Maturity Calendar (7-column + iCal export) */}
        <div className="bt-workspace lg:col-span-2 xl:col-span-1">
          <MaturityCalendar assets={calendarAssets} />
        </div>
      </div>

      {/* Invested vs Current Value */}
      {targetVsActualData.length > 0 && (
        <div className="fv-card p-5">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                Invested vs Current Value
              </h2>
              <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Compare current standing against invested cost basis across your top holdings.
              </p>
            </div>
          </div>
          <div className="h-64">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={targetVsActualData} margin={{ top: 8, right: 12, left: 0, bottom: 8 }}>
                <CartesianGrid stroke="var(--fv-grid)" strokeDasharray="3 3" vertical={false} />
                <XAxis dataKey="name" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} axisLine={false} tickLine={false} />
                <YAxis tickFormatter={formatCompactINR} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} axisLine={false} tickLine={false} />
                <Tooltip
                  formatter={(val: number) => formatINR(val)}
                  contentStyle={{
                    backgroundColor: 'var(--fv-tooltip-bg)',
                    borderColor: 'var(--fv-tooltip-border)',
                    borderRadius: 10,
                  }}
                />
                <Legend wrapperStyle={{ fontSize: 12 }} />
                <Bar dataKey="Invested" fill="#7D6B71" radius={[5, 5, 0, 0]} />
                <Bar dataKey="Current" fill="#D8B168" radius={[5, 5, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>
      )}

      {/* Unified Assets & Accounts Ledger */}
      <div ref={ledgerRef} id="fv-assets-ledger" className="fv-card scroll-mt-5 p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Assets &amp; Accounts Ledger</h2>
            <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
              Individual accounts and deposits (FD &amp; RD kept separate). All manual edits are recorded in Edit Logs.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              onClick={() => void openLogs()}
              className="fv-btn-secondary inline-flex items-center gap-1.5 px-2.5 py-1.5 text-[12px]"
            >
              <History className="h-3.5 w-3.5" /> Edit Logs
            </button>
            <div className="relative">
              <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-[var(--fv-ink-muted)]" />
              <input
                type="text"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                placeholder="Search account or bank…"
                className="fv-input py-1.5 pl-8 pr-3 text-[12px]"
              />
            </div>
            <select
              value={categoryFilter}
              onChange={(e) => {
                setReviewFocus(null);
                setCategoryFilter(e.target.value);
              }}
              className="fv-input px-2.5 py-1.5 text-[12px]"
            >
              {ASSET_FILTER_OPTIONS.map((opt) => (
                <option key={opt.value} value={opt.value}>
                  {opt.label}
                </option>
              ))}
            </select>
            <select
              value={sortBy}
              onChange={(e) => setSortBy(e.target.value as typeof sortBy)}
              className="fv-input px-2.5 py-1.5 text-[12px]"
            >
              <option value="category">Sort: Category</option>
              <option value="value-desc">Sort: Highest Value</option>
              <option value="name">Sort: Name</option>
              <option value="maturity">Sort: Maturity Date</option>
            </select>
          </div>
        </div>

        <div className="mt-3 rounded-xl border border-[var(--fv-accent)]/25 bg-[var(--fv-elevated)]/65 p-3">
          <form
            onSubmit={(e) => {
              e.preventDefault();
              void runAiCommand(false);
            }}
            className="flex flex-wrap items-center gap-2"
          >
            <div className="flex min-w-[260px] flex-1 items-center gap-2">
              <Sparkles className="h-4 w-4 shrink-0 text-[var(--fv-accent)]" />
              <input
                type="text"
                aria-label="Quick AI portfolio update command"
                value={aiCmd}
                onChange={(e) => setAiCmd(e.target.value)}
                placeholder='Quick AI Edit — e.g. "update IDFC bank balance to 80000 and target to 500000 and IDFC 50000 FD rate to 7%"'
                className="fv-input w-full px-3 py-1.5 text-[12px]"
              />
            </div>
            <button
              type="button"
              disabled={aiBusy || !aiCmd.trim()}
              onClick={() => void runAiCommand(true)}
              className="fv-btn-secondary px-3 py-1.5 text-[12px]"
            >
              Preview
            </button>
            <button
              type="submit"
              disabled={aiBusy || !aiCmd.trim()}
              className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]"
            >
              {aiBusy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
              {aiBusy ? 'Updating…' : 'Update'}
            </button>
          </form>

          {aiResult && (
            <div className="mt-2.5 space-y-2 rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2.5 text-[12px]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-semibold text-[var(--fv-ink)]">{aiResult.summary}</span>
                  <span
                    style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
                    className="rounded-full px-2 py-0.5 text-[10px] font-semibold"
                  >
                    {aiResult.engine === 'fast-rules'
                      ? `Instant · ${aiResult.elapsedMs}ms · 0 tokens`
                      : `${aiResult.engine} · ${aiResult.elapsedMs}ms`}
                  </span>
                </div>
                <div className="flex items-center gap-2">
                  {aiResult.previewOnly && aiResult.changes.length > 0 && (
                    <button
                      type="button"
                      disabled={aiBusy}
                      onClick={() => void runAiCommand(false, undefined, aiResult.commandText)}
                      className="fv-btn-primary px-2.5 py-1 text-[11px]"
                    >
                      Apply Changes
                    </button>
                  )}
                  {aiResult.undoToken && (
                    <button
                      type="button"
                      disabled={undoing}
                      onClick={() => void handleUndoAi()}
                      className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                    >
                      <Undo2 className="h-3 w-3" />
                      {undoing ? 'Reverting…' : 'Undo'}
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => setAiResult(null)}
                    className="text-[11px] text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                  >
                    Dismiss
                  </button>
                </div>
              </div>

              {aiResult.changes.length > 0 && (
                <ul className="space-y-1 text-[11.5px] text-[var(--fv-ink-secondary)]">
                  {aiResult.changes.map((c) => (
                    <li key={c.holdingId} className="flex flex-wrap items-center justify-between gap-2 rounded bg-[var(--fv-elevated)]/70 px-2.5 py-1">
                      <span className="font-medium text-[var(--fv-ink)]">
                        {c.assetType} · {c.institution} — {c.name}
                      </span>
                      <span className="tabular-nums font-mono text-[11px] text-[var(--fv-accent)]">{c.summary}</span>
                    </li>
                  ))}
                </ul>
              )}

              {aiResult.ambiguous.length > 0 && (
                <div className="space-y-1.5 text-[11.5px]">
                  {aiResult.ambiguous.map((a, idx) => (
                    <div key={idx} className="rounded bg-[var(--fv-gold-soft)]/50 px-2.5 py-2">
                      <div className="mb-1 text-[var(--fv-gold)]">Multiple matches for “{a.clause}” — choose one:</div>
                      <div className="flex flex-wrap gap-1.5">
                        {a.candidates.map((cand) => (
                          <button
                            key={cand.id}
                            type="button"
                            onClick={() => void runAiCommand(aiResult.previewOnly, cand.id, a.clause)}
                            className="fv-btn-secondary px-2 py-1 text-[11px]"
                          >
                            {cand.assetType} · {cand.institution} — {cand.name} ({formatINR(cand.currentValue)})
                          </button>
                        ))}
                      </div>
                    </div>
                  ))}
                </div>
              )}

              {aiResult.unresolved.length > 0 && (
                <div className="text-[11px] text-[var(--fv-ink-muted)]">
                  Could not match: {aiResult.unresolved.join(' · ')}
                </div>
              )}
            </div>
          )}
        </div>

        {reviewFocus && (
          <div
            style={{
              backgroundColor: 'var(--fv-gold-soft)',
              borderColor: 'color-mix(in srgb, var(--fv-gold) 35%, transparent)',
              color: 'var(--fv-gold)',
            }}
            className="mt-3 flex flex-wrap items-center justify-between gap-2 rounded-xl border px-3.5 py-2 text-[12px]"
          >
            <span>
              {reviewFocus === 'MISSING_RATE' && 'Showing FD/RD deposit(s) missing an interest rate — click the Edit icon on a row to add its p.a. rate.'}
              {reviewFocus === 'OUTDATED_MATURITY' && 'Showing FD/RD deposit(s) past maturity date — review renewal date or close.'}
              {reviewFocus === 'INCOMPLETE_BASIS' && 'Showing holding(s) with zero current or invested value.'}
              {reviewFocus === 'POSSIBLE_DUPLICATE' && 'Reviewing all holdings for possible duplicate mail/manual entries.'}
            </span>
            <button
              type="button"
              onClick={() => setReviewFocus(null)}
              className="font-semibold underline underline-offset-2 hover:opacity-80"
            >
              Show all
            </button>
          </div>
        )}

        <div className="mt-4 overflow-x-auto">
          {filteredHoldings.length === 0 ? (
            <div className="rounded-xl border border-dashed border-[var(--fv-border-strong)] p-8 text-center">
              <p className="text-[13px] font-medium text-[var(--fv-ink)]">No matching assets yet.</p>
              <p className="mt-1 text-[12px] text-[var(--fv-ink-muted)]">
                Sync bank/CAS statements via Settings → Mail Sync, import an Excel workbook, or click Add Asset.
              </p>
              <div className="mt-3 flex flex-wrap justify-center gap-2">
                <button type="button" onClick={openAdd} className="fv-btn-primary px-3.5 py-1.5 text-[12px]">
                  + Add Asset
                </button>
              </div>
            </div>
          ) : (
            <table className="w-full min-w-[660px] border-collapse text-left text-[12.5px]">
              <thead>
                <tr className="border-b border-[var(--fv-border)] text-[11px] uppercase tracking-[0.06em] text-[var(--fv-ink-muted)]">
                  <th className="py-2.5 pr-3">Account / Holding</th>
                  <th className="py-2.5 pr-3">Institution</th>
                  <th className="py-2.5 pr-3">Type</th>
                  <th className="py-2.5 pr-3 text-right">Invested / Basis</th>
                  <th className="py-2.5 pr-3 text-right">Current Value</th>
                  <th className="py-2.5 pr-3 text-right">Returns / Rate</th>
                  <th className="py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody>
                {filteredHoldings.map((h) => {
                  const isMarket = h.assetType === 'STOCK' || h.assetType === 'MF';
                  const inv = Number(h.investedValue || 0);
                  const cur = Number(h.currentValue || 0);
                  const ret = cur - inv;
                  const retPct = inv > 0 ? (ret / inv) * 100 : null;
                  const retColor = ret > 0 ? 'var(--fv-profit)' : ret < 0 ? 'var(--fv-danger)' : 'var(--fv-ink-muted)';
                  return (
                  <tr
                    key={h.id}
                    style={reviewFocus ? { backgroundColor: 'color-mix(in srgb, var(--fv-gold-soft) 45%, transparent)' } : undefined}
                    className="border-b border-[var(--fv-border)]/70 transition-colors hover:bg-[var(--fv-elevated)]/60"
                  >
                    <td className="py-2.5 pr-3 font-medium text-[var(--fv-ink)]">{h.name}</td>
                    <td className="py-2.5 pr-3 text-[var(--fv-ink-secondary)]">{h.institution}</td>
                    <td className="py-2.5 pr-3">
                      <span
                        className="inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-medium"
                        style={{ backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink)' }}
                      >
                        <span className="h-2 w-2 rounded-full" style={{ backgroundColor: COLORS[h.assetType] ?? '#8A8379' }} />
                        {h.assetType}
                      </span>
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right text-[var(--fv-ink-secondary)]">
                      {formatINR(h.investedValue)}
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right font-semibold text-[var(--fv-ink)]">
                      {formatINR(h.currentValue)}
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right text-[11.5px] text-[var(--fv-ink-secondary)]">
                      {isMarket ? (
                        inv > 0 ? (
                          <div className="font-semibold" style={{ color: retColor }}>
                            {ret > 0 ? '+' : ''}
                            {formatINR(ret)}
                            {retPct != null && (
                              <span className="block text-[10.5px]">
                                {ret > 0 ? '+' : ''}
                                {retPct.toFixed(2)}%
                              </span>
                            )}
                          </div>
                        ) : (
                          '—'
                        )
                      ) : (
                        <>
                          {h.interestRate ? `${h.interestRate}%` : '—'}
                          {h.maturityDate ? ` · ${h.maturityDate}` : ''}
                        </>
                      )}
                    </td>
                    <td className="py-2.5 text-right">
                      <div className="inline-flex items-center gap-1">
                        <button
                          type="button"
                          onClick={() => openEdit(h)}
                          className="rounded-md p-1.5 text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
                          title="Edit"
                        >
                          <Edit2 className="h-3.5 w-3.5" />
                        </button>
                        <button
                          type="button"
                          onClick={() => handleDelete(h)}
                          className="rounded-md p-1.5 text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-danger-soft)] hover:text-[var(--fv-danger)]"
                          title="Delete"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    </td>
                  </tr>
                  );
                })}
              </tbody>
            </table>
          )}
        </div>
      </div>

      {cards.length > 0 && <CardStack cards={cards} title="Credit Cards" />}

      {/* Manual Edit Audit Log Modal */}
      {logsOpen && (
        <div className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4 backdrop-blur-sm">
          <div className="fv-card animate-modal-pop w-full max-w-2xl p-5">
            <div className="flex items-center justify-between">
              <div>
                <h3 className="text-[16px] font-semibold text-[var(--fv-ink)]">Asset Edit History</h3>
                <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                  Recorded manual additions, edits, and deletions on your accounts &amp; holdings.
                </p>
              </div>
              <button
                type="button"
                onClick={() => setLogsOpen(false)}
                className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            <div className="mt-4 max-h-[60vh] overflow-y-auto">
              {logsLoading ? (
                <p className="py-8 text-center text-[12.5px] text-[var(--fv-ink-muted)]">Loading edit history…</p>
              ) : editLogs.length === 0 ? (
                <p className="py-8 text-center text-[12.5px] text-[var(--fv-ink-muted)]">
                  No manual edits logged yet. Every Add, Edit, or Delete action will appear here automatically.
                </p>
              ) : (
                <div className="divide-y divide-[var(--fv-border)]/70">
                  {editLogs.map((log) => (
                    <div key={log.id} className="flex flex-col gap-1 py-2.5 text-[12px]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span
                          className="rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide"
                          style={{
                            backgroundColor:
                              log.event_type === 'HOLDING_DELETED'
                                ? 'var(--fv-danger-soft)'
                                : log.event_type === 'HOLDING_CREATED'
                                  ? 'var(--fv-accent-soft)'
                                  : 'var(--fv-gold-soft)',
                            color:
                              log.event_type === 'HOLDING_DELETED'
                                ? 'var(--fv-danger)'
                                : log.event_type === 'HOLDING_CREATED'
                                  ? 'var(--fv-accent)'
                                  : 'var(--fv-gold)',
                          }}
                        >
                          {log.event_type.replace('HOLDING_', '')}
                        </span>
                        <span className="tabular-nums text-[11px] text-[var(--fv-ink-muted)]">
                          {new Date(log.created_at).toLocaleString('en-IN')} · {log.client_mode || 'WEB'}
                        </span>
                      </div>
                      <div className="text-[var(--fv-ink)]">{log.detail}</div>
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>
        </div>
      )}

      {/* Add / Edit Asset Modal */}
      {modalOpen && (
        <div className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4 backdrop-blur-sm">
          <div className="fv-card animate-modal-pop w-full max-w-lg p-5">
            <div className="flex items-center justify-between">
              <h3 className="text-[16px] font-semibold text-[var(--fv-ink)]">
                {editingId != null ? 'Edit Asset / Account' : 'Add Asset / Account'}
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
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Type</label>
                <select
                  value={form.assetType}
                  onChange={(e) => setForm((f) => ({ ...f, assetType: e.target.value as AssetType }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                >
                  <option value="BANK">Bank Account</option>
                  <option value="FD">Fixed Deposit (FD)</option>
                  <option value="RD">Recurring Deposit (RD)</option>
                  <option value="STOCK">Stocks</option>
                  <option value="MF">Mutual Funds</option>
                </select>
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Institution / Bank</label>
                <input
                  required
                  value={form.institution}
                  onChange={(e) => setForm((f) => ({ ...f, institution: e.target.value }))}
                  placeholder="e.g. HDFC, SBI, Zerodha"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div className="sm:col-span-2">
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Account / Asset Name</label>
                <input
                  required
                  value={form.name}
                  onChange={(e) => setForm((f) => ({ ...f, name: e.target.value }))}
                  placeholder="e.g. Emergency FD, Nifty 50 Index Fund"
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Current Value (INR)</label>
                <input
                  required
                  type="number"
                  step="0.01"
                  value={form.currentValue || ''}
                  onChange={(e) => setForm((f) => ({ ...f, currentValue: Number(e.target.value) }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">
                  {form.assetType === 'STOCK' || form.assetType === 'MF' ? 'Invested Amount (INR)' : 'Basis / Principal (INR)'}
                </label>
                <input
                  type="number"
                  step="0.01"
                  value={form.investedValue || ''}
                  onChange={(e) => setForm((f) => ({ ...f, investedValue: Number(e.target.value) }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
              {form.assetType === 'STOCK' || form.assetType === 'MF' ? (
                (() => {
                  const inv = Number(form.investedValue || 0);
                  const cur = Number(form.currentValue || 0);
                  const ret = cur - inv;
                  const pct = inv > 0 ? (ret / inv) * 100 : null;
                  const color = ret > 0 ? 'var(--fv-profit)' : ret < 0 ? 'var(--fv-danger)' : 'var(--fv-ink-muted)';
                  const bg = ret > 0 ? 'var(--fv-profit-soft)' : ret < 0 ? 'var(--fv-danger-soft)' : 'var(--fv-elevated)';
                  return (
                    <div
                      className="sm:col-span-2 flex items-center justify-between rounded-lg px-3 py-2 text-[12px] tabular-nums"
                      style={{ backgroundColor: bg, color }}
                    >
                      <span className="font-medium">Returns (P&amp;L)</span>
                      <span className="font-semibold">
                        {inv > 0
                          ? `${ret > 0 ? '+' : ''}${formatINR(ret)}${pct != null ? ` (${ret > 0 ? '+' : ''}${pct.toFixed(2)}%)` : ''}`
                          : 'Enter invested amount'}
                      </span>
                    </div>
                  );
                })()
              ) : (
                <>
                  <div>
                    <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Interest Rate (% p.a.)</label>
                    <input
                      type="number"
                      step="0.01"
                      value={form.interestRate ?? ''}
                      onChange={(e) =>
                        setForm((f) => ({ ...f, interestRate: e.target.value === '' ? null : Number(e.target.value) }))
                      }
                      placeholder="Optional for FD/RD"
                      className="fv-input w-full px-3 py-2 text-[12.5px]"
                    />
                  </div>
                  <div>
                    <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Maturity Date</label>
                    <input
                      type="date"
                      value={form.maturityDate ?? ''}
                      onChange={(e) =>
                        setForm((f) => ({ ...f, maturityDate: e.target.value === '' ? null : e.target.value }))
                      }
                      className="fv-input w-full px-3 py-2 text-[12.5px]"
                    />
                  </div>
                </>
              )}
              <div className="mt-2 flex justify-end gap-2 sm:col-span-2">
                <button type="button" onClick={() => setModalOpen(false)} className="fv-btn-secondary px-4 py-2 text-[12.5px]">
                  Cancel
                </button>
                <button type="submit" disabled={saving} className="fv-btn-primary px-4 py-2 text-[12.5px]">
                  {saving ? 'Saving…' : editingId != null ? 'Update Asset' : 'Save Asset'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}

function StatCard({
  label,
  value,
  sub,
  tone = 'neutral',
}: {
  label: string;
  value: string;
  sub: string;
  tone?: 'neutral' | 'accent' | 'profit' | 'danger';
}) {
  const color =
    tone === 'profit'
      ? 'var(--fv-profit)'
      : tone === 'accent'
        ? 'var(--fv-accent)'
        : tone === 'danger'
          ? 'var(--fv-danger)'
          : 'var(--fv-ink)';

  return (
    <div className="fv-card p-5">
      <div className="text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">{label}</div>
      <div style={{ color }} className="tabular-nums mt-2 text-[22px] font-semibold tracking-tight">
        {value}
      </div>
      <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">{sub}</div>
    </div>
  );
}

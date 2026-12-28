import { type ComponentType, useMemo, useRef, useState } from 'react';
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
  Mail,
  Plus,
  RefreshCw,
  Search,
  Trash2,
  Upload,
  Wallet,
  X,
} from 'lucide-react';
import { api, formatCompactINR, formatINR, humanizeCode } from '../api/client';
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
  onChanged?: () => void;
}

const COLORS: Record<string, string> = {
  BANK: '#6B7C8D',
  FD: '#4E8C6E',
  RD: '#3D7559',
  STOCK: '#8B7259',
  MF: '#C69C4E',
  GOLD: '#D3AE62',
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
  onChanged,
}: PortfolioPageProps) {
  const [search, setSearch] = useState('');
  const [categoryFilter, setCategoryFilter] = useState('all');
  const [sortBy, setSortBy] = useState<'category' | 'value-desc' | 'name' | 'maturity'>('category');
  const [modalOpen, setModalOpen] = useState(false);
  const [editingId, setEditingId] = useState<number | null>(null);
  const [form, setForm] = useState<HoldingInput>(EMPTY_FORM);
  const [saving, setSaving] = useState(false);
  const [statusMsg, setStatusMsg] = useState<{ kind: 'ok' | 'err'; text: string } | null>(null);
  const [busyExcel, setBusyExcel] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);

  const holdingsNetWorth = Number(summary?.netWorth ?? 0);
  const holdingsInvested = Number(summary?.totalInvested ?? 0);
  const goldCurrentValue = Number(goldSummary?.currentValue ?? 0);
  const goldActiveBasis =
    Number(goldSummary?.netWeightGrams ?? 0) > 0
      ? Math.max(0, Number(goldSummary?.goldOnlyCostBasis ?? 0) - Number(goldSummary?.sellProceeds ?? 0))
      : 0;
  const goldTotalPnl =
    goldSummary?.profitLoss !== null && goldSummary?.profitLoss !== undefined
      ? Number(goldSummary.profitLoss)
      : 0;
  const netWorth = holdingsNetWorth + goldCurrentValue;
  const invested = holdingsInvested + goldActiveBasis;
  const gain = holdingsNetWorth - holdingsInvested + goldTotalPnl;

  const monthlyIncome = Number(summary?.cashflow.monthly_income ?? 0);
  const monthlySpend = Number(summary?.cashflow.monthly_spend ?? 0);
  const cashflowMonth = summary?.cashflow.cashflow_month;
  const isCurrentMonth = summary?.cashflow.is_current_month ?? true;
  const savingsRate = monthlyIncome > 0 ? ((monthlyIncome - monthlySpend) / monthlyIncome) * 100 : 0;

  const ccLimit = Number(summary?.creditUtilization.total_limit ?? 0);
  const ccDue = Number(summary?.creditUtilization.total_due ?? 0);
  const fyLabel = summary?.creditUtilization.fy_label ?? 'FY';
  const fyCycles = Number(summary?.creditUtilization.fy_cycles ?? 0);
  const fyPct = Number(summary?.creditUtilization.fy_utilization_pct ?? 0);
  const latestPct = ccLimit > 0 ? ((ccDue / ccLimit) * 100).toFixed(1) : '0.0';
  const utilPct = fyCycles > 0 ? fyPct.toFixed(1) : latestPct;

  const mailCount = holdings.filter((h) => h.source !== 'MANUAL').length;
  const manualCount = holdings.filter((h) => h.source === 'MANUAL').length;

  const allocationData = useMemo(
    () => [
      ...(summary?.allocation ?? []).map((item) => ({
        name: item.asset_type,
        value: Number(item.current_value),
        invested: Number(item.invested_value),
        count: item.count,
      })),
      ...(goldCurrentValue > 0
        ? [
            {
              name: 'GOLD',
              value: goldCurrentValue,
              invested: Number(goldSummary?.goldOnlyCostBasis ?? 0),
              count: Number(goldSummary?.holdingsCount ?? 0),
            },
          ]
        : []),
    ],
    [summary, goldCurrentValue, goldSummary]
  );

  const bankTotal = useMemo(
    () => holdings.filter((h) => h.assetType === 'BANK').reduce((s, h) => s + Number(h.currentValue || 0), 0),
    [holdings]
  );
  const depositHoldings = useMemo(
    () => holdings.filter((h) => h.assetType === 'FD' || h.assetType === 'RD'),
    [holdings]
  );
  const depositTotal = useMemo(
    () => depositHoldings.reduce((s, h) => s + Number(h.currentValue || 0), 0),
    [depositHoldings]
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

  const invBreakdown = useMemo(
    () =>
      holdings
        .filter((h) => h.assetType === 'STOCK' || h.assetType === 'MF')
        .map((h) => ({
          name: h.name.length > 16 ? `${h.name.slice(0, 15)}…` : h.name,
          Invested: Number(h.investedValue || 0),
          Current: Number(h.currentValue || 0),
        }))
        .slice(0, 8),
    [holdings]
  );

  const targetVsActualData = useMemo(
    () =>
      holdings
        .map((h) => ({
          name: h.name.length > 16 ? `${h.name.slice(0, 15)}…` : h.name,
          Actual: Number(h.currentValue || 0),
          Basis: Number(h.investedValue || h.currentValue || 0),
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
    const adapted = holdings.map((h) => ({
      ...h,
      category: CATEGORY_LABEL[h.assetType] || h.assetType,
      bankName: h.institution,
    }));
    const filtered = filterAssetsForOverview(adapted, { search, category: categoryFilter });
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
  }, [holdings, search, categoryFilter, sortBy]);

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
      const payload: HoldingInput = {
        ...form,
        institution: form.institution.trim(),
        name: form.name.trim(),
        accountRef: form.accountRef?.trim() || undefined,
        currentValue: Number(form.currentValue) || 0,
        investedValue: Number(form.investedValue) > 0 ? Number(form.investedValue) : Number(form.currentValue) || 0,
        interestRate: form.interestRate != null && Number(form.interestRate) > 0 ? Number(form.interestRate) : null,
        maturityDate: form.maturityDate?.trim() || null,
      };
      if (editingId != null) {
        await api.updateHolding(editingId, payload);
        flash('ok', `Updated ${payload.name}.`);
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
      const sheet = wb.Sheets[wb.SheetNames[0]];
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
      <div className="fv-card flex flex-wrap items-center justify-between gap-4 p-5">
        <div>
          <div className="text-[10.5px] font-semibold uppercase tracking-[0.14em] text-[var(--fv-gold)]">
            Wealth Command Center
          </div>
          <h1 className="mt-0.5 text-[24px] font-semibold tracking-tight text-[var(--fv-ink)]">Portfolio</h1>
          <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
            {mailCount} mail/PDF-synced · {manualCount} manual · {goldSummary?.holdingsCount ?? 0} gold · {cards.length} card{cards.length === 1 ? '' : 's'}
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
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <Download className="h-3.5 w-3.5" /> Export
          </button>
          <button
            type="button"
            onClick={() => onNavigate?.('sync')}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-2 text-[12.5px]"
          >
            <Mail className="h-3.5 w-3.5" /> Mail Sync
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
          sub={goldCurrentValue > 0 ? `Holdings + ${formatINR(goldCurrentValue)} gold` : `Basis ${formatINR(invested)}`}
        />
        <StatCard
          label="Total P&L"
          value={formatINR(gain)}
          tone={gain >= 0 ? 'accent' : 'danger'}
          sub={
            goldTotalPnl !== 0
              ? `Includes ${formatINR(goldTotalPnl)} gold P&L`
              : invested > 0
                ? `${((gain / invested) * 100).toFixed(1)}% vs invested basis`
                : 'Add holdings to track'
          }
        />
        <StatCard
          label={isCurrentMonth ? 'Cashflow & Savings' : 'Latest Cashflow'}
          value={formatINR(monthlyIncome - monthlySpend)}
          tone={monthlyIncome - monthlySpend >= 0 ? 'neutral' : 'danger'}
          sub={`${cashflowMonth ? `${humanizeCode(cashflowMonth)} · ` : ''}${monthlyIncome > 0 ? `${savingsRate.toFixed(0)}% saved · ` : ''}In ${formatCompactINR(monthlyIncome)} · Out ${formatCompactINR(monthlySpend)}`}
        />
        <StatCard
          label={`Yield & Credit (${fyLabel})`}
          value={depositWeightedYield > 0 ? `${depositWeightedYield.toFixed(2)}% p.a.` : `${utilPct}% util`}
          sub={
            depositWeightedYield > 0
              ? `~${formatINR(projectedAnnualInterest)}/yr · Card util ${utilPct}%`
              : `${formatINR(ccDue)} / ${formatINR(ccLimit)} card limit`
          }
        />
      </div>

      {/* Linked Vault Pillars */}
      <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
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
                {goldSummary?.holdingsCount ?? 0} entries
                {(goldSummary?.unverifiedCount ?? 0) > 0 ? ` · ${goldSummary!.unverifiedCount} to review` : ' · Live rates active'}
              </div>
            </div>
          </div>
          <ArrowRight className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--fv-gold)]" />
        </button>
      </div>

      {/* Inline AI Intelligence & Suggestions (replaces floating Smart AI button) */}
      <PortfolioAiPanel holdings={holdings} summary={summary} goldSummary={goldSummary} onNavigate={onNavigate} />

      {/* Analytics Grid: Allocation Pie, Category Breakdown + Investments Chart, Maturity Calendar */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2 xl:grid-cols-[minmax(0,1fr)_minmax(0,1.2fr)_300px]">
        {/* Allocation Mix */}
        <div className="fv-card p-5">
          <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            Asset Allocation
          </h2>
          {allocationData.length === 0 ? (
            <div className="flex h-60 items-center justify-center text-center text-[12.5px] text-[var(--fv-ink-muted)]">
              Sync mail or add Bank, FD, RD, Stock, MF, or Gold entries to see allocation mix.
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
            <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3">
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Bank Balance</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">{formatCompactINR(bankTotal)}</div>
              </div>
              <div className="fv-subcard p-3">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">FD / RD Total</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-ink)]">{formatCompactINR(depositTotal)}</div>
              </div>
              <div className="fv-subcard col-span-2 p-3 sm:col-span-1">
                <div className="text-[10.5px] text-[var(--fv-ink-muted)]">Annual Interest</div>
                <div className="tabular-nums mt-1 text-[14px] font-semibold text-[var(--fv-accent)]">{formatCompactINR(projectedAnnualInterest)}</div>
              </div>
            </div>
          </div>

          <div className="mt-4 h-44">
            {invBreakdown.length === 0 ? (
              <div className="flex h-full items-center justify-center rounded-xl border border-dashed border-[var(--fv-border-strong)] text-[12px] text-[var(--fv-ink-muted)]">
                Add Stocks or Mutual Funds to compare Invested vs Current value.
              </div>
            ) : (
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={invBreakdown} margin={{ top: 4, right: 6, left: -12, bottom: 0 }}>
                  <CartesianGrid stroke="var(--fv-grid)" strokeDasharray="3 3" vertical={false} />
                  <XAxis dataKey="name" tick={{ fill: 'var(--fv-axis)', fontSize: 10.5 }} axisLine={false} tickLine={false} />
                  <YAxis tickFormatter={formatCompactINR} tick={{ fill: 'var(--fv-axis)', fontSize: 10.5 }} axisLine={false} tickLine={false} />
                  <Tooltip
                    formatter={(val: number) => formatINR(val)}
                    contentStyle={{
                      backgroundColor: 'var(--fv-tooltip-bg)',
                      borderColor: 'var(--fv-tooltip-border)',
                      borderRadius: 10,
                    }}
                  />
                  <Bar dataKey="Invested" fill="#8A8379" radius={[4, 4, 0, 0]} />
                  <Bar dataKey="Current" fill="#4E8C6E" radius={[4, 4, 0, 0]} />
                </BarChart>
              </ResponsiveContainer>
            )}
          </div>
        </div>

        {/* Maturity Calendar (7-column + iCal export) */}
        <div className="bt-workspace lg:col-span-2 xl:col-span-1">
          <MaturityCalendar assets={calendarAssets} />
        </div>
      </div>

      {/* Target / Basis vs Actual Balance */}
      {targetVsActualData.length > 0 && (
        <div className="fv-card p-5">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div>
              <h2 className="text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                Basis / Target vs Actual Balance
              </h2>
              <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Compare current standing against invested/target value across your top holdings.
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
                <Bar dataKey="Basis" fill="#8A8379" radius={[5, 5, 0, 0]} />
                <Bar dataKey="Actual" fill="#4E8C6E" radius={[5, 5, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
        </div>
      )}

      {/* Unified Assets & Accounts Ledger */}
      <div className="fv-card p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Assets &amp; Accounts Ledger</h2>
            <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
              Combined view of Mail/CAS-synced and manually added accounts.
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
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
              onChange={(e) => setCategoryFilter(e.target.value)}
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

        <div className="mt-4 overflow-x-auto">
          {filteredHoldings.length === 0 ? (
            <div className="rounded-xl border border-dashed border-[var(--fv-border-strong)] p-8 text-center">
              <p className="text-[13px] font-medium text-[var(--fv-ink)]">No matching assets yet.</p>
              <p className="mt-1 text-[12px] text-[var(--fv-ink-muted)]">
                Sync bank/CAS statements via Mail Sync, import an Excel workbook, or click Add Asset.
              </p>
              <div className="mt-3 flex flex-wrap justify-center gap-2">
                <button type="button" onClick={openAdd} className="fv-btn-primary px-3.5 py-1.5 text-[12px]">
                  + Add Asset
                </button>
                <button type="button" onClick={() => onNavigate?.('sync')} className="fv-btn-secondary px-3.5 py-1.5 text-[12px]">
                  Go to Mail Sync
                </button>
              </div>
            </div>
          ) : (
            <table className="w-full min-w-[720px] border-collapse text-left text-[12.5px]">
              <thead>
                <tr className="border-b border-[var(--fv-border)] text-[11px] uppercase tracking-[0.06em] text-[var(--fv-ink-muted)]">
                  <th className="py-2.5 pr-3">Account / Holding</th>
                  <th className="py-2.5 pr-3">Institution</th>
                  <th className="py-2.5 pr-3">Type</th>
                  <th className="py-2.5 pr-3">Source</th>
                  <th className="py-2.5 pr-3 text-right">Basis / Target</th>
                  <th className="py-2.5 pr-3 text-right">Current Value</th>
                  <th className="py-2.5 pr-3 text-right">Rate / Maturity</th>
                  <th className="py-2.5 text-right">Actions</th>
                </tr>
              </thead>
              <tbody>
                {filteredHoldings.map((h) => (
                  <tr key={h.id} className="border-b border-[var(--fv-border)]/70 transition-colors hover:bg-[var(--fv-elevated)]/60">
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
                    <td className="py-2.5 pr-3">
                      <span
                        className="rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide"
                        style={{
                          backgroundColor: h.source === 'MANUAL' ? 'var(--fv-gold-soft)' : 'var(--fv-accent-soft)',
                          color: h.source === 'MANUAL' ? 'var(--fv-gold)' : 'var(--fv-accent)',
                        }}
                      >
                        {humanizeCode(h.source)}
                      </span>
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right text-[var(--fv-ink-secondary)]">
                      {formatINR(h.investedValue)}
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right font-semibold text-[var(--fv-ink)]">
                      {formatINR(h.currentValue)}
                    </td>
                    <td className="tabular-nums py-2.5 pr-3 text-right text-[11.5px] text-[var(--fv-ink-secondary)]">
                      {h.interestRate ? `${h.interestRate}%` : '—'}
                      {h.maturityDate ? ` · ${h.maturityDate}` : ''}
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
                ))}
              </tbody>
            </table>
          )}
        </div>
      </div>

      {cards.length > 0 && <CardStack cards={cards} title="Credit Cards" />}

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
                <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">Invested / Target Basis (INR)</label>
                <input
                  type="number"
                  step="0.01"
                  value={form.investedValue || ''}
                  onChange={(e) => setForm((f) => ({ ...f, investedValue: Number(e.target.value) }))}
                  className="fv-input w-full px-3 py-2 text-[12.5px]"
                />
              </div>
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
  tone?: 'neutral' | 'accent' | 'danger';
}) {
  const color =
    tone === 'accent'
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

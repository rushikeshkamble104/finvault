import { useEffect, useMemo, useRef, useState } from 'react';
import { ArrowDown, ArrowUp, ArrowUpDown, Calendar, Filter, Loader2, RotateCcw, Search } from 'lucide-react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Legend,
  Line,
  LineChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { api, formatCompactINR, formatINR, humanizeCode } from '../api/client';
import { NavSection, TransactionRow, TrendsOverview } from '../types/finance';

interface TrendsIntent {
  seq: number;
  category?: string;
  allTime?: boolean;
  scrollToLedger?: boolean;
}

interface TrendsPageProps {
  trends: TrendsOverview | null;
  initialIntent?: TrendsIntent | null;
  onNavigate?: (section: NavSection) => void;
}

const MONTH_NAMES: Record<string, string> = {
  '01': 'Jan',
  '02': 'Feb',
  '03': 'Mar',
  '04': 'Apr',
  '05': 'May',
  '06': 'Jun',
  '07': 'Jul',
  '08': 'Aug',
  '09': 'Sep',
  '10': 'Oct',
  '11': 'Nov',
  '12': 'Dec',
};

const COMPARE_PALETTE = ['#9E2A47', '#D8B168', '#6E839B', '#C96864', '#B87D56', '#72263C'];

type MomViewMode = 'combined' | 'compare_spend' | 'compare_income';
type MomRange = '3' | '6' | '12' | '24' | '60' | 'ALL';

const MOM_RANGES: Array<{ id: MomRange; label: string }> = [
  { id: '3', label: '3M' },
  { id: '6', label: '6M' },
  { id: '12', label: '1Y' },
  { id: '24', label: '2Y' },
  { id: '60', label: '5Y' },
  { id: 'ALL', label: 'All' },
];

export function TrendsPage({ trends, initialIntent, onNavigate }: TrendsPageProps) {
  // Independent Graph filters
  const [chartBank, setChartBank] = useState('');
  const [chartAccountType, setChartAccountType] = useState('');
  const [chartCard, setChartCard] = useState('');
  const [chartYear, setChartYear] = useState('');
  const [chartMonth, setChartMonth] = useState('');
  const [momMode, setMomMode] = useState<MomViewMode>('combined');
  const [momRange, setMomRange] = useState<MomRange>('12');

  // Independent Ledger filters (default to current month for fast rendering)
  const nowDate = useMemo(() => new Date(), []);
  const currentYearStr = String(nowDate.getFullYear());
  const currentMonthStr = String(nowDate.getMonth() + 1).padStart(2, '0');

  const [ledgerBank, setLedgerBank] = useState('');
  const [ledgerAccountType, setLedgerAccountType] = useState('');
  const [ledgerCard, setLedgerCard] = useState('');
  const [ledgerYear, setLedgerYear] = useState(currentYearStr);
  const [ledgerMonth, setLedgerMonth] = useState(currentMonthStr);
  const [txnType, setTxnType] = useState('');
  const [categoryFilter, setCategoryFilter] = useState('');
  const [sourceFilter, setSourceFilter] = useState('');
  const [merchantFilter, setMerchantFilter] = useState('');
  const [searchText, setSearchText] = useState('');
  const [debouncedSearch, setDebouncedSearch] = useState('');
  const [dateFrom, setDateFrom] = useState('');
  const [dateTo, setDateTo] = useState('');
  const [sortBy, setSortBy] = useState<'date' | 'amount' | 'merchant' | 'category' | 'source' | 'type'>('date');
  const [sortDir, setSortDir] = useState<'asc' | 'desc'>('desc');
  const [rowLimit, setRowLimit] = useState<number>(500);
  const [allCategories, setAllCategories] = useState<string[]>([]);
  const [ledgerLoading, setLedgerLoading] = useState(false);
  const [ledgerError, setLedgerError] = useState<string | null>(null);
  const fromDateRef = useRef<HTMLInputElement>(null);
  const toDateRef = useRef<HTMLInputElement>(null);
  const ledgerRef = useRef<HTMLDivElement>(null);
  const lastIntentSeqRef = useRef<number | null>(null);

  useEffect(() => {
    if (!initialIntent || lastIntentSeqRef.current === initialIntent.seq) return;
    lastIntentSeqRef.current = initialIntent.seq;
    if (initialIntent.category !== undefined) {
      setCategoryFilter(initialIntent.category);
    }
    if (initialIntent.allTime) {
      setLedgerYear('');
      setLedgerMonth('');
      setDateFrom('');
      setDateTo('');
    }
    if (initialIntent.scrollToLedger) {
      window.setTimeout(() => {
        ledgerRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      }, 90);
    }
  }, [initialIntent]);

  const [filteredTrends, setFilteredTrends] = useState<TrendsOverview | null>(trends);
  const [rawTxns, setRawTxns] = useState<TransactionRow[]>([]);

  useEffect(() => {
    const t = window.setTimeout(() => setDebouncedSearch(searchText.trim()), 180);
    return () => window.clearTimeout(t);
  }, [searchText]);

  useEffect(() => {
    api.getTransactionCategories().then(setAllCategories).catch(() => {});
  }, []);

  const hasCustomDateRange = Boolean(dateFrom || dateTo);
  const hasChartFilters = Boolean(chartBank || chartAccountType || chartCard || chartYear || chartMonth);
  const hasLedgerFilters = Boolean(
    ledgerBank ||
      ledgerAccountType ||
      ledgerCard ||
      ledgerYear !== currentYearStr ||
      ledgerMonth !== currentMonthStr ||
      txnType ||
      categoryFilter ||
      sourceFilter ||
      merchantFilter ||
      searchText ||
      dateFrom ||
      dateTo ||
      sortBy !== 'date' ||
      sortDir !== 'desc' ||
      rowLimit !== 500
  );

  useEffect(() => {
    if (!hasChartFilters) {
      setFilteredTrends(trends);
      return;
    }
    let cancelled = false;
    api
      .getTrendsOverview({
        bank: chartBank || undefined,
        accountType: chartAccountType || undefined,
        card: chartCard || undefined,
        year: chartYear || undefined,
        month: chartMonth || undefined,
      })
      .then((res) => {
        if (!cancelled) setFilteredTrends(res);
      })
      .catch(() => {
        if (!cancelled) setFilteredTrends(null);
      });
    return () => {
      cancelled = true;
    };
  }, [chartBank, chartAccountType, chartCard, chartYear, chartMonth, hasChartFilters, trends]);

  useEffect(() => {
    const effectiveYear = hasCustomDateRange ? '' : ledgerYear;
    const effectiveMonth = hasCustomDateRange ? '' : ledgerMonth;
    let cancelled = false;
    setLedgerLoading(true);
    setLedgerError(null);
    api
      .getTransactions({
        search: debouncedSearch || undefined,
        txnType: txnType || undefined,
        category: categoryFilter || undefined,
        source: sourceFilter || undefined,
        bank: ledgerBank || undefined,
        accountType: ledgerAccountType || undefined,
        card: ledgerCard || undefined,
        year: effectiveYear || undefined,
        month: effectiveMonth || undefined,
        dateFrom: dateFrom || undefined,
        dateTo: dateTo || undefined,
        sortBy,
        sortDir,
        limit: rowLimit,
      })
      .then((rows) => {
        if (!cancelled) setRawTxns(rows);
      })
      .catch((err) => {
        if (!cancelled) {
          setRawTxns([]);
          setLedgerError(err instanceof Error ? err.message : 'Unable to load transactions.');
        }
      })
      .finally(() => {
        if (!cancelled) setLedgerLoading(false);
      });
    return () => {
      cancelled = true;
    };
  }, [
    debouncedSearch,
    txnType,
    categoryFilter,
    sourceFilter,
    ledgerBank,
    ledgerAccountType,
    ledgerCard,
    ledgerYear,
    ledgerMonth,
    dateFrom,
    dateTo,
    hasCustomDateRange,
    sortBy,
    sortDir,
    rowLimit,
  ]);

  const activeData = filteredTrends ?? trends;
  const monthlyAll = activeData?.monthly ?? [];
  const monthly = useMemo(() => {
    const sorted = [...monthlyAll].sort((a, b) => a.month.localeCompare(b.month));
    if (momRange === 'ALL') return sorted;
    return sorted.slice(-Number(momRange));
  }, [monthlyAll, momRange]);

  const yearly = activeData?.yearly ?? [];
  const categories = activeData?.categories ?? [];
  const ccHistory = activeData?.creditUtilizationHistory ?? [];
  const bySourceMonthly = activeData?.bySourceMonthly ?? [];
  const filterOptions = activeData?.filterOptions ?? trends?.filterOptions;

  const availableBanks = filterOptions?.banks ?? [];
  const allCardOptions = filterOptions?.cards ?? [];

  const chartCardOptions = useMemo(
    () =>
      allCardOptions.filter((c) => {
        if (chartBank && c.bank_name !== chartBank) return false;
        if (chartAccountType === 'CREDIT_CARD' && !c.is_credit_card) return false;
        if (chartAccountType === 'BANK_ACCOUNT' && c.is_credit_card) return false;
        return true;
      }),
    [allCardOptions, chartBank, chartAccountType]
  );

  const ledgerCardOptions = useMemo(
    () =>
      allCardOptions.filter((c) => {
        if (ledgerBank && c.bank_name !== ledgerBank) return false;
        if (ledgerAccountType === 'CREDIT_CARD' && !c.is_credit_card) return false;
        if (ledgerAccountType === 'BANK_ACCOUNT' && c.is_credit_card) return false;
        return true;
      }),
    [allCardOptions, ledgerBank, ledgerAccountType]
  );

  const availableYears = filterOptions?.years ?? [];
  const calendarYears = useMemo(
    () => availableYears.filter((y) => /^\d{4}$/.test(y)),
    [availableYears]
  );
  const availableMonths = filterOptions?.months ?? Object.keys(MONTH_NAMES);

  const categoryOptions = useMemo(() => {
    const set = new Set<string>(allCategories);
    categories.forEach((c) => c.category && set.add(c.category));
    rawTxns.forEach((t) => t.category && set.add(t.category));
    return Array.from(set).sort((a, b) => a.localeCompare(b));
  }, [allCategories, categories, rawTxns]);

  const merchantOptions = useMemo(() => {
    const counts = new Map<string, number>();
    rawTxns.forEach((t) => {
      if (!t.merchant) return;
      counts.set(t.merchant, (counts.get(t.merchant) ?? 0) + 1);
    });
    if (merchantFilter && !counts.has(merchantFilter)) {
      counts.set(merchantFilter, 0);
    }
    return Array.from(counts.entries())
      .sort((a, b) => b[1] - a[1])
      .slice(0, 80)
      .map(([name]) => name);
  }, [rawTxns, merchantFilter]);

  const visibleTxns = useMemo(() => {
    const filtered = rawTxns.filter((t) => {
      if (merchantFilter && t.merchant !== merchantFilter) return false;
      return true;
    });
    // Guarantee deterministic client-side sort order matches active header/dropdown
    const mult = sortDir === 'asc' ? 1 : -1;
    return [...filtered].sort((a, b) => {
      if (sortBy === 'amount') return (Number(a.amount || 0) - Number(b.amount || 0)) * mult;
      if (sortBy === 'merchant') return String(a.merchant || '').localeCompare(String(b.merchant || '')) * mult;
      if (sortBy === 'category') return String(a.category || '').localeCompare(String(b.category || '')) * mult;
      if (sortBy === 'source') return String(a.source_label || a.source || '').localeCompare(String(b.source_label || b.source || '')) * mult;
      if (sortBy === 'type') return String(a.txn_type || '').localeCompare(String(b.txn_type || '')) * mult;
      const cmp = String(a.txn_date || '').localeCompare(String(b.txn_date || ''));
      return cmp !== 0 ? cmp * mult : (Number(a.id || 0) - Number(b.id || 0)) * mult;
    });
  }, [rawTxns, merchantFilter, sortBy, sortDir]);

  const ledgerTotals = useMemo(() => {
    let inflow = 0;
    let outflow = 0;
    for (const t of visibleTxns) {
      const amt = Number(t.amount || 0);
      if (t.txn_type === 'CREDIT') inflow += amt;
      else outflow += amt;
    }
    return { inflow, outflow, net: inflow - outflow };
  }, [visibleTxns]);

  const toggleSort = (col: typeof sortBy) => {
    if (sortBy === col) {
      setSortDir((d) => (d === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortBy(col);
      setSortDir(col === 'merchant' || col === 'category' || col === 'source' ? 'asc' : 'desc');
    }
  };

  const sortIcon = (col: typeof sortBy) => {
    if (sortBy !== col) return <ArrowUpDown className="h-3 w-3 opacity-45" />;
    return sortDir === 'asc' ? <ArrowUp className="h-3 w-3 text-[var(--fv-accent)]" /> : <ArrowDown className="h-3 w-3 text-[var(--fv-accent)]" />;
  };

  const { compareSeriesKeys, compareChartData } = useMemo(() => {
    if (momMode === 'combined' || bySourceMonthly.length === 0) {
      return { compareSeriesKeys: [] as string[], compareChartData: [] as Array<Record<string, string | number>> };
    }
    const field = momMode === 'compare_income' ? 'income' : 'spend';
    const totals = new Map<string, number>();
    bySourceMonthly.forEach((row) => {
      const k = row.source_label || row.bank_name;
      totals.set(k, (totals.get(k) ?? 0) + Number(row[field] ?? 0));
    });
    const keys = Array.from(totals.entries())
      .sort((a, b) => b[1] - a[1])
      .slice(0, 5)
      .map(([k]) => k);
    const byMonth = new Map<string, Record<string, string | number>>();
    bySourceMonthly.forEach((row) => {
      const k = row.source_label || row.bank_name;
      if (!keys.includes(k)) return;
      const entry = byMonth.get(row.month) ?? { month: row.month };
      entry[k] = Number(entry[k] ?? 0) + Number(row[field] ?? 0);
      byMonth.set(row.month, entry);
    });
    const sorted = Array.from(byMonth.values()).sort((a, b) => String(a.month).localeCompare(String(b.month)));
    return {
      compareSeriesKeys: keys,
      compareChartData: momRange === 'ALL' ? sorted : sorted.slice(-Number(momRange)),
    };
  }, [momMode, bySourceMonthly, momRange]);

  const utilizationChart = useMemo(() => {
    const map = new Map<string, { period: string; due: number; limit: number }>();
    ccHistory.forEach((r) => {
      const cur = map.get(r.period_ym) ?? { period: r.period_ym, due: 0, limit: 0 };
      cur.due += Number(r.statement_due ?? 0);
      cur.limit += Number(r.credit_limit ?? 0);
      map.set(r.period_ym, cur);
    });
    return Array.from(map.values())
      .sort((a, b) => a.period.localeCompare(b.period))
      .map((x) => ({
        period: x.period.replace('_', '-'),
        utilization: x.limit > 0 ? Number(((x.due / x.limit) * 100).toFixed(1)) : 0,
      }));
  }, [ccHistory]);

  const resetGraphFilters = () => {
    setChartBank('');
    setChartAccountType('');
    setChartCard('');
    setChartYear('');
    setChartMonth('');
  };

  const resetLedgerFilters = () => {
    setLedgerBank('');
    setLedgerAccountType('');
    setLedgerCard('');
    setLedgerYear(currentYearStr);
    setLedgerMonth(currentMonthStr);
    setTxnType('');
    setCategoryFilter('');
    setSourceFilter('');
    setMerchantFilter('');
    setSearchText('');
    setDebouncedSearch('');
    setDateFrom('');
    setDateTo('');
    setSortBy('date');
    setSortDir('desc');
    setRowLimit(500);
  };

  const tooltipStyle = {
    backgroundColor: 'var(--fv-tooltip-bg)',
    borderColor: 'var(--fv-tooltip-border)',
    borderRadius: 10,
    fontSize: 12,
  };

  return (
    <div className="space-y-8">
      <h1 className="text-[26px] font-semibold tracking-tight text-[var(--fv-ink)]">Trends &amp; Ledger</h1>

      {/* SECTION 1: GRAPH FILTERS + GRAPHS (Independent from Ledger) */}
      <div className="space-y-6">
        <div className="fv-card p-5">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2 text-[11px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
              <Filter className="h-3.5 w-3.5 text-[var(--fv-accent)]" />
              Graph Filters
            </div>
            {hasChartFilters && (
              <button
                type="button"
                onClick={resetGraphFilters}
                className="inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--fv-accent)] hover:underline"
              >
                <RotateCcw className="h-3 w-3" /> Reset Graphs
              </button>
            )}
          </div>
          <div className="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-5">
            <select
              aria-label="Filter graphs by bank"
              value={chartBank}
              onChange={(e) => {
                setChartBank(e.target.value);
                setChartCard('');
              }}
              className="fv-input px-3 py-2 text-[12.5px]"
            >
              <option value="">All Banks</option>
              {availableBanks.map((b) => (
                <option key={b} value={b}>{humanizeCode(b)}</option>
              ))}
            </select>

            <select
              aria-label="Filter graphs by account type"
              value={chartAccountType}
              onChange={(e) => {
                setChartAccountType(e.target.value);
                setChartCard('');
              }}
              className="fv-input px-3 py-2 text-[12.5px]"
            >
              <option value="">All Accounts &amp; Cards</option>
              <option value="CREDIT_CARD">Credit Cards</option>
              <option value="BANK_ACCOUNT">Bank Accounts</option>
            </select>

            <select
              aria-label="Filter graphs by card or account"
              value={chartCard}
              onChange={(e) => setChartCard(e.target.value)}
              className="fv-input px-3 py-2 text-[12.5px]"
            >
              <option value="">All Cards / Accounts</option>
              {chartCardOptions.map((c) => (
                <option key={`c_${c.bank_name}_${c.source_label}`} value={c.source_label}>
                  {humanizeCode(c.bank_name)} · {humanizeCode(c.source_label)}
                </option>
              ))}
            </select>

            <select
              aria-label="Filter graphs by year"
              value={chartYear}
              onChange={(e) => setChartYear(e.target.value)}
              className="fv-input px-3 py-2 text-[12.5px]"
            >
              <option value="">All Years</option>
              {availableYears.map((y) => (
                <option key={`cy_${y}`} value={y}>{y}</option>
              ))}
            </select>

            <select
              aria-label="Filter graphs by month"
              value={chartMonth}
              onChange={(e) => setChartMonth(e.target.value)}
              className="fv-input px-3 py-2 text-[12.5px]"
            >
              <option value="">All Months</option>
              {availableMonths.map((m) => (
                <option key={`cm_${m}`} value={m}>{MONTH_NAMES[m] ?? m}</option>
              ))}
            </select>
          </div>
        </div>

        <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
          <div className="fv-card p-6">
            <div className="mb-5 flex flex-wrap items-center justify-between gap-2.5">
              <div className="flex flex-wrap items-center gap-2.5">
                <h2 className="text-[12.5px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                  Month-on-Month
                </h2>
                <div className="inline-flex rounded-lg border border-[var(--fv-border)] bg-[var(--fv-elevated)] p-0.5 text-[10.5px]">
                  {MOM_RANGES.map((r) => (
                    <button
                      key={r.id}
                      type="button"
                      onClick={() => setMomRange(r.id)}
                      style={
                        momRange === r.id ? { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' } : undefined
                      }
                      className="rounded-md px-2 py-0.5 font-medium text-[var(--fv-ink-secondary)] transition-colors"
                    >
                      {r.label}
                    </button>
                  ))}
                </div>
              </div>
              <div className="inline-flex rounded-lg border border-[var(--fv-border)] bg-[var(--fv-elevated)] p-0.5 text-[11px]">
                {(
                  [
                    { id: 'combined', label: 'Combined' },
                    { id: 'compare_spend', label: 'Spend by Source' },
                    { id: 'compare_income', label: 'Credits by Source' },
                  ] as const
                ).map((opt) => (
                  <button
                    key={opt.id}
                    type="button"
                    onClick={() => setMomMode(opt.id)}
                    style={
                      momMode === opt.id ? { backgroundColor: 'var(--fv-accent)', color: '#FAF9F6' } : undefined
                    }
                    className="rounded-md px-2.5 py-1 font-medium text-[var(--fv-ink-secondary)] transition-colors"
                  >
                    {opt.label}
                  </button>
                ))}
              </div>
            </div>

            {momMode === 'combined' ? (
              monthly.length === 0 ? (
                <EmptyChart message="No monthly data matches these graph filters." />
              ) : (
                <div className="h-80">
                  <ResponsiveContainer width="100%" height="100%">
                    <LineChart data={monthly} margin={{ top: 12, right: 20, left: 6, bottom: 12 }}>
                      <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                      <XAxis dataKey="month" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} tickMargin={10} />
                      <YAxis tickFormatter={formatCompactINR} width={66} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                      <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                      <Legend wrapperStyle={{ paddingTop: 12, fontSize: 12 }} />
                      <Line type="monotone" dataKey="income" name="Credits" stroke="#D8B168" strokeWidth={2.2} dot={{ r: 2.5 }} />
                      <Line type="monotone" dataKey="spend" name="Spend" stroke="#B33756" strokeWidth={2.2} dot={{ r: 2.5 }} />
                    </LineChart>
                  </ResponsiveContainer>
                </div>
              )
            ) : compareChartData.length === 0 ? (
              <EmptyChart message="No source breakdown matches these graph filters." />
            ) : (
              <div className="h-80">
                <ResponsiveContainer width="100%" height="100%">
                  <LineChart data={compareChartData} margin={{ top: 12, right: 20, left: 6, bottom: 12 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                    <XAxis dataKey="month" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} tickMargin={10} />
                    <YAxis tickFormatter={formatCompactINR} width={66} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                    <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                    <Legend wrapperStyle={{ paddingTop: 12, fontSize: 12 }} />
                    {compareSeriesKeys.map((seriesKey, idx) => (
                      <Line
                        key={seriesKey}
                        type="monotone"
                        dataKey={seriesKey}
                        name={humanizeCode(seriesKey)}
                        stroke={COMPARE_PALETTE[idx % COMPARE_PALETTE.length]}
                        strokeWidth={2}
                        dot={false}
                      />
                    ))}
                  </LineChart>
                </ResponsiveContainer>
              </div>
            )}
          </div>

          <div className="fv-card p-6">
            <h2 className="mb-5 text-[12.5px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
              Year-on-Year
            </h2>
            {yearly.length === 0 ? (
              <EmptyChart message="No annual data matches these graph filters." />
            ) : (
              <div className="h-80">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={yearly} margin={{ top: 12, right: 20, left: 6, bottom: 12 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                    <XAxis dataKey="year" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} tickMargin={10} />
                    <YAxis tickFormatter={formatCompactINR} width={66} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                    <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                    <Legend wrapperStyle={{ paddingTop: 12, fontSize: 12 }} />
                    <Bar dataKey="income" name="Credits" fill="#D8B168" radius={[5, 5, 0, 0]} maxBarSize={44} />
                    <Bar dataKey="spend" name="Spend" fill="#9E2A47" radius={[5, 5, 0, 0]} maxBarSize={44} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            )}
          </div>
        </div>

        <div className="grid grid-cols-1 gap-6 xl:grid-cols-2">
          <div className="fv-card p-6">
            <h2 className="mb-5 text-[12.5px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
              Top Spend Categories
            </h2>
            {categories.length === 0 ? (
              <EmptyChart message="No categories match these graph filters." />
            ) : (
              <div className="h-72">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart
                    data={categories.slice(0, 8)}
                    layout="vertical"
                    margin={{ top: 6, right: 24, left: 16, bottom: 6 }}
                  >
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" horizontal={false} />
                    <XAxis type="number" tickFormatter={formatCompactINR} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                    <YAxis type="category" dataKey="category" width={115} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                    <Tooltip formatter={(val: number) => formatINR(val)} contentStyle={tooltipStyle} />
                    <Bar dataKey="total_spend" name="Spend" fill="#C69C4E" radius={[0, 5, 5, 0]} maxBarSize={22} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            )}
          </div>

          <div className="fv-card p-6">
            <h2 className="mb-5 text-[12.5px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
              Credit Utilization (%)
            </h2>
            {utilizationChart.length === 0 ? (
              <EmptyChart message="No utilization cycles match these graph filters." />
            ) : (
              <div className="h-72">
                <ResponsiveContainer width="100%" height="100%">
                  <LineChart data={utilizationChart} margin={{ top: 12, right: 20, left: 0, bottom: 10 }}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
                    <XAxis dataKey="period" tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} tickMargin={10} />
                    <YAxis tickFormatter={(v) => `${v}%`} width={48} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
                    <Tooltip formatter={(v: number) => `${v}%`} contentStyle={tooltipStyle} />
                    <Line type="monotone" dataKey="utilization" name="Utilization" stroke="#C69C4E" strokeWidth={2.2} dot={{ r: 3 }} />
                  </LineChart>
                </ResponsiveContainer>
              </div>
            )}
          </div>
        </div>
      </div>

      {/* SECTION 2: TRANSACTIONS LEDGER (Completely separate filters, defaults to current month) */}
      <div ref={ledgerRef} id="fv-trends-ledger" className="fv-card scroll-mt-5 overflow-hidden">
        <div className="space-y-4 border-b border-[var(--fv-border)] p-5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-3">
              <h2 className="text-[13px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-ink-muted)]">
                Transactions Ledger ({visibleTxns.length.toLocaleString('en-IN')})
              </h2>
              {categoryFilter === 'Uncategorized' && onNavigate && (
                <button
                  type="button"
                  onClick={() => onNavigate('budget')}
                  style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                  className="rounded-full px-2.5 py-0.5 text-[11px] font-semibold hover:underline"
                >
                  Auto-categorize in Budget →
                </button>
              )}
              {ledgerLoading && <Loader2 className="h-3.5 w-3.5 animate-spin text-[var(--fv-accent)]" />}
              <span className="tabular-nums text-[11.5px] text-[var(--fv-ink-secondary)]">
                In <strong style={{ color: 'var(--fv-profit)' }}>{formatCompactINR(ledgerTotals.inflow)}</strong>
                {' · '}Out <strong style={{ color: 'var(--fv-danger)' }}>{formatCompactINR(ledgerTotals.outflow)}</strong>
                {' · '}Net <strong style={{ color: ledgerTotals.net > 0 ? 'var(--fv-profit)' : ledgerTotals.net < 0 ? 'var(--fv-danger)' : 'var(--fv-ink)' }}>{ledgerTotals.net > 0 ? '+' : ''}{formatCompactINR(ledgerTotals.net)}</strong>
              </span>
            </div>
            <div className="flex flex-wrap items-center gap-3 text-[12px]">
              {hasLedgerFilters && (
                <button
                  type="button"
                  onClick={resetLedgerFilters}
                  className="inline-flex items-center gap-1 text-[11.5px] font-medium text-[var(--fv-accent)] hover:underline"
                >
                  <RotateCcw className="h-3 w-3" /> Reset Ledger
                </button>
              )}
              <select
                aria-label="Sort ledger transactions"
                value={`${sortBy}:${sortDir}`}
                onChange={(e) => {
                  const [col, dir] = e.target.value.split(':') as [typeof sortBy, typeof sortDir];
                  setSortBy(col);
                  setSortDir(dir);
                }}
                className="fv-input px-2.5 py-1 text-[12px]"
              >
                <option value="date:desc">Sort: Newest Date</option>
                <option value="date:asc">Sort: Oldest Date</option>
                <option value="amount:desc">Sort: Highest Amount</option>
                <option value="amount:asc">Sort: Lowest Amount</option>
                <option value="merchant:asc">Sort: Merchant A–Z</option>
                <option value="merchant:desc">Sort: Merchant Z–A</option>
                <option value="category:asc">Sort: Category A–Z</option>
              </select>
              <div className="flex items-center gap-2">
                <span className="text-[var(--fv-ink-muted)]">Show</span>
                <select
                  aria-label="Ledger row limit"
                  value={rowLimit}
                  onChange={(e) => setRowLimit(Number(e.target.value))}
                  className="fv-input px-2.5 py-1 text-[12px]"
                >
                  <option value={500}>500 rows</option>
                  <option value={100}>100 rows</option>
                  <option value={1000}>1,000 rows</option>
                  <option value={5000}>5,000 rows</option>
                  <option value={10000}>10,000 rows</option>
                  <option value={0}>All available</option>
                </select>
              </div>
            </div>
          </div>

          {ledgerError && (
            <div className="rounded-lg border border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] px-3 py-2 text-[12px] text-[var(--fv-danger)]">
              {ledgerError}
            </div>
          )}

          <div className="relative">
            <Search className="pointer-events-none absolute left-3 top-2.5 h-3.5 w-3.5 text-[var(--fv-ink-muted)]" />
            <input
              type="text"
              aria-label="Search merchant, description, or category"
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder="Search merchant, description, UPI handle, or category…"
              className="fv-input w-full py-2 pl-9 pr-3 text-[12.5px]"
            />
          </div>

          <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-5">
            <select
              aria-label="Ledger bank filter"
              value={ledgerBank}
              onChange={(e) => {
                setLedgerBank(e.target.value);
                setLedgerCard('');
              }}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Banks</option>
              {availableBanks.map((b) => (
                <option key={`lb_${b}`} value={b}>{humanizeCode(b)}</option>
              ))}
            </select>

            <select
              aria-label="Ledger account type filter"
              value={ledgerAccountType}
              onChange={(e) => {
                setLedgerAccountType(e.target.value);
                setLedgerCard('');
              }}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Accounts &amp; Cards</option>
              <option value="CREDIT_CARD">Credit Cards</option>
              <option value="BANK_ACCOUNT">Bank Accounts</option>
            </select>

            <select
              aria-label="Ledger card or account filter"
              value={ledgerCard}
              onChange={(e) => setLedgerCard(e.target.value)}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Cards &amp; Accounts</option>
              {ledgerCardOptions.map((c) => (
                <option key={`lc_${c.bank_name}_${c.source_label}`} value={c.source_label}>
                  {humanizeCode(c.bank_name)} · {humanizeCode(c.source_label)}
                </option>
              ))}
            </select>

            <select
              aria-label="Ledger source filter"
              value={sourceFilter}
              onChange={(e) => setSourceFilter(e.target.value)}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">Fetched Via: All</option>
              <option value="PDF">PDF Statement</option>
              <option value="EMAIL_BODY">Email Alert</option>
              <option value="MANUAL">Manual Entry</option>
            </select>

            <div className="grid grid-cols-2 gap-2" title={hasCustomDateRange ? 'Year/Month paused while From/To date range is set' : undefined}>
              <select
                aria-label="Ledger year filter"
                disabled={hasCustomDateRange}
                value={ledgerYear}
                onChange={(e) => setLedgerYear(e.target.value)}
                className="fv-input px-2.5 py-2 text-[12px] disabled:opacity-45"
              >
                <option value="">All Years</option>
                {calendarYears.map((y) => (
                  <option key={`l_${y}`} value={y}>{y}</option>
                ))}
              </select>

              <select
                aria-label="Ledger month filter"
                disabled={hasCustomDateRange}
                value={ledgerMonth}
                onChange={(e) => setLedgerMonth(e.target.value)}
                className="fv-input px-2.5 py-2 text-[12px] disabled:opacity-45"
              >
                <option value="">All Months</option>
                {availableMonths.map((m) => (
                  <option key={`lm_${m}`} value={m}>{MONTH_NAMES[m] ?? m}</option>
                ))}
              </select>
            </div>

            <div className="flex items-center gap-1.5">
              <span className="shrink-0 text-[11px] font-medium text-[var(--fv-ink-muted)]">From</span>
              <div className="relative flex-1">
                <input
                  ref={fromDateRef}
                  type="date"
                  aria-label="From date"
                  value={dateFrom}
                  onChange={(e) => setDateFrom(e.target.value)}
                  onClick={(e) => e.currentTarget.showPicker?.()}
                  className="fv-input w-full py-2 pl-2.5 pr-7 text-[12px]"
                />
                <button
                  type="button"
                  aria-label="Open From calendar"
                  onClick={() => fromDateRef.current?.showPicker?.()}
                  className="absolute right-2 top-2.5 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  <Calendar className="h-3.5 w-3.5" />
                </button>
              </div>
            </div>

            <div className="flex items-center gap-1.5">
              <span className="shrink-0 text-[11px] font-medium text-[var(--fv-ink-muted)]">To</span>
              <div className="relative flex-1">
                <input
                  ref={toDateRef}
                  type="date"
                  aria-label="To date"
                  value={dateTo}
                  onChange={(e) => setDateTo(e.target.value)}
                  onClick={(e) => e.currentTarget.showPicker?.()}
                  className="fv-input w-full py-2 pl-2.5 pr-7 text-[12px]"
                />
                <button
                  type="button"
                  aria-label="Open To calendar"
                  onClick={() => toDateRef.current?.showPicker?.()}
                  className="absolute right-2 top-2.5 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  <Calendar className="h-3.5 w-3.5" />
                </button>
              </div>
            </div>

            <select
              aria-label="Ledger type filter"
              value={txnType}
              onChange={(e) => setTxnType(e.target.value)}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Types</option>
              <option value="DEBIT">Debit</option>
              <option value="CREDIT">Credit</option>
            </select>

            <select
              aria-label="Ledger category filter"
              value={categoryFilter}
              onChange={(e) => setCategoryFilter(e.target.value)}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Categories</option>
              {categoryOptions.map((c) => (
                <option key={c} value={c}>{c}</option>
              ))}
            </select>

            <select
              aria-label="Ledger merchant filter"
              value={merchantFilter}
              onChange={(e) => setMerchantFilter(e.target.value)}
              className="fv-input px-3 py-2 text-[12px]"
            >
              <option value="">All Merchants</option>
              {merchantOptions.map((m) => (
                <option key={m} value={m}>{m}</option>
              ))}
            </select>
          </div>
        </div>

        <div className="max-h-[460px] overflow-auto">
          <table className="w-full text-left text-[12.5px]">
            <thead className="sticky top-0 z-10 bg-[var(--fv-elevated)] text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
              <tr>
                <th className="whitespace-nowrap px-4 py-3 font-medium">
                  <button type="button" onClick={() => toggleSort('date')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                    Date {sortIcon('date')}
                  </button>
                </th>
                <th className="px-3 py-3 font-medium">
                  <button type="button" onClick={() => toggleSort('merchant')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                    Merchant {sortIcon('merchant')}
                  </button>
                </th>
                <th className="whitespace-nowrap px-3 py-3 font-medium">
                  <button type="button" onClick={() => toggleSort('category')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                    Category {sortIcon('category')}
                  </button>
                </th>
                <th className="whitespace-nowrap px-3 py-3 font-medium">
                  <button type="button" onClick={() => toggleSort('source')} className="inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                    Fetched From {sortIcon('source')}
                  </button>
                </th>
                <th className="whitespace-nowrap px-4 py-3 text-right font-medium">
                  <button type="button" onClick={() => toggleSort('amount')} className="ml-auto inline-flex items-center gap-1 hover:text-[var(--fv-ink)]">
                    Amount {sortIcon('amount')}
                  </button>
                </th>
              </tr>
            </thead>
            <tbody className="divide-y divide-[var(--fv-border)] tabular-nums">
              {visibleTxns.length === 0 ? (
                <tr>
                  <td colSpan={5} className="px-4 py-10 text-center text-[var(--fv-ink-muted)]">
                    No transactions match the selected filters.
                  </td>
                </tr>
              ) : (
                visibleTxns.map((t) => (
                  <tr key={t.id} className="hover:bg-[var(--fv-elevated)]/45">
                    <td className="whitespace-nowrap px-4 py-2.5 text-[var(--fv-ink-secondary)]">{t.txn_date}</td>
                    <td className="max-w-[260px] truncate px-3 py-2.5 font-medium text-[var(--fv-ink)]">{t.merchant}</td>
                    <td className="whitespace-nowrap px-3 py-2.5 text-[var(--fv-ink-secondary)]">{t.category}</td>
                    <td className="whitespace-nowrap px-3 py-2.5 text-[var(--fv-ink-muted)]">
                      {t.source_label || (t.source === 'EMAIL_BODY' ? 'Bank Alert' : humanizeCode(t.source))}
                      {t.source_label && t.source && t.source !== 'EMAIL_BODY' ? ` (${t.source === 'PDF' ? 'PDF' : 'Manual'})` : ''}
                    </td>
                    <td
                      style={{ color: t.txn_type === 'CREDIT' ? 'var(--fv-profit)' : 'var(--fv-danger)' }}
                      className="whitespace-nowrap px-4 py-2.5 text-right font-semibold"
                    >
                      {t.txn_type === 'CREDIT' ? '+' : '-'}{formatINR(t.amount)}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

function EmptyChart({ message }: { message: string }) {
  return (
    <div className="flex h-72 items-center justify-center text-center text-[13px] text-[var(--fv-ink-muted)]">
      {message}
    </div>
  );
}

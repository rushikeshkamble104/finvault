import { useEffect, useMemo, useState } from 'react';
import { CreditCard, Filter, Landmark, RotateCcw } from 'lucide-react';
import { Bar, BarChart, CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { api, formatCompactINR, formatINR, humanizeCode } from '../api/client';
import { TransactionRow, TrendsOverview } from '../types/finance';

interface TrendsPageProps {
  trends: TrendsOverview | null;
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

const COMPARE_PALETTE = ['#10b981', '#3b82f6', '#f59e0b', '#ec4899', '#8b5cf6', '#14b8a6'];

type MomViewMode = 'combined' | 'compare_spend' | 'compare_income';

export function TrendsPage({ trends }: TrendsPageProps) {
  const [bank, setBank] = useState('');
  const [accountType, setAccountType] = useState('');
  const [card, setCard] = useState('');
  const [year, setYear] = useState('');
  const [month, setMonth] = useState('');
  const [momMode, setMomMode] = useState<MomViewMode>('combined');

  const [filteredTrends, setFilteredTrends] = useState<TrendsOverview | null>(trends);
  const [txns, setTxns] = useState<TransactionRow[]>([]);
  const [search, setSearch] = useState('');
  const [txnType, setTxnType] = useState('');

  const hasActiveFilters = Boolean(bank || accountType || card || year || month);

  // Sync baseline data from App props when unfiltered
  useEffect(() => {
    if (!hasActiveFilters) {
      setFilteredTrends(trends);
    }
  }, [trends, hasActiveFilters]);

  // Fetch filtered Trends data whenever any top filter changes
  useEffect(() => {
    if (!hasActiveFilters) {
      setFilteredTrends(trends);
      return;
    }
    let cancelled = false;
    api
      .getTrendsOverview({
        bank: bank || undefined,
        accountType: accountType || undefined,
        card: card || undefined,
        year: year || undefined,
        month: month || undefined,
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
  }, [bank, accountType, card, year, month, hasActiveFilters, trends]);

  // Fetch synchronized Transactions Ledger
  useEffect(() => {
    let cancelled = false;
    api
      .getTransactions({
        search: search || undefined,
        txnType: txnType || undefined,
        bank: bank || undefined,
        accountType: accountType || undefined,
        card: card || undefined,
        year: year || undefined,
        month: month || undefined,
      })
      .then((rows) => {
        if (!cancelled) setTxns(rows);
      })
      .catch(() => {
        if (!cancelled) setTxns([]);
      });
    return () => {
      cancelled = true;
    };
  }, [search, txnType, bank, accountType, card, year, month]);

  const activeData = filteredTrends ?? trends;
  const monthly = activeData?.monthly ?? [];
  const yearly = activeData?.yearly ?? [];
  const categories = activeData?.categories ?? [];
  const ccHistory = activeData?.creditUtilizationHistory ?? [];
  const bySourceMonthly = activeData?.bySourceMonthly ?? [];
  const cardsAndAccounts = activeData?.cardsAndAccounts ?? trends?.cardsAndAccounts ?? [];
  const filterOptions = activeData?.filterOptions ?? trends?.filterOptions;

  const availableBanks = filterOptions?.banks ?? [];
  const availableCards = useMemo(() => {
    const all = filterOptions?.cards ?? [];
    return all.filter((c) => {
      if (bank && c.bank_name !== bank) return false;
      if (accountType === 'CREDIT_CARD' && !c.is_credit_card) return false;
      if (accountType === 'BANK_ACCOUNT' && c.is_credit_card) return false;
      return true;
    });
  }, [filterOptions, bank, accountType]);
  const availableYears = filterOptions?.years ?? [];
  const availableMonths = filterOptions?.months ?? [];

  // Pivot bySourceMonthly into Recharts-friendly { month, [source_label]: number }
  const { compareSeriesKeys, compareChartData } = useMemo(() => {
    const keySet = new Set<string>();
    const byMonth = new Map<string, Record<string, string | number>>();
    for (const row of bySourceMonthly) {
      const label = row.source_label;
      keySet.add(label);
      const existing = byMonth.get(row.month) ?? { month: row.month };
      existing[label] = Number(momMode === 'compare_income' ? row.income : row.spend);
      byMonth.set(row.month, existing);
    }
    const keys = Array.from(keySet);
    const data = Array.from(byMonth.values()).map((entry) => {
      for (const k of keys) {
        if (entry[k] === undefined) entry[k] = 0;
      }
      return entry;
    });
    return { compareSeriesKeys: keys, compareChartData: data };
  }, [bySourceMonthly, momMode]);

  const peakUtil = useMemo(
    () => ccHistory.reduce((max, r) => Math.max(max, Number(r.utilization_pct ?? 0)), 0),
    [ccHistory]
  );
  const avgUtil = useMemo(() => {
    const totalLimit = ccHistory.reduce((s, r) => s + Number(r.credit_limit ?? 0), 0);
    const totalDue = ccHistory.reduce((s, r) => s + Number(r.statement_due ?? 0), 0);
    return totalLimit > 0 ? (totalDue / totalLimit) * 100 : 0;
  }, [ccHistory]);

  const activeScopeSummary = useMemo(() => {
    const parts: string[] = [];
    if (bank) parts.push(humanizeCode(bank));
    if (accountType === 'CREDIT_CARD') parts.push('Credit Cards');
    if (accountType === 'BANK_ACCOUNT') parts.push('Bank Accounts');
    if (card) parts.push(humanizeCode(card));
    if (year) parts.push(year);
    if (month) parts.push(MONTH_NAMES[month] ?? month);
    return parts.length > 0 ? parts.join(' · ') : 'All Banks & Cards';
  }, [bank, accountType, card, year, month]);

  const resetFilters = () => {
    setBank('');
    setAccountType('');
    setCard('');
    setYear('');
    setMonth('');
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Trends</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Year-on-Year (YoY) and Month-on-Month (MoM) income, spend, bank &amp; card breakdown, utilization, and ledger history.
          </p>
        </div>
        <div className="flex items-center gap-2">
          <span className="rounded-lg border border-slate-200 bg-slate-50 px-3 py-1.5 text-xs font-medium text-slate-600 dark:border-slate-800 dark:bg-slate-900 dark:text-slate-300">
            Scope: {activeScopeSummary}
          </span>
          {hasActiveFilters && (
            <button
              type="button"
              onClick={resetFilters}
              className="inline-flex items-center gap-1 rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-800 dark:text-slate-200 dark:hover:bg-slate-700"
            >
              <RotateCcw className="h-3.5 w-3.5" />
              Reset All
            </button>
          )}
        </div>
      </div>

      {/* Unified Trends Filter Controls */}
      <div className="rounded-xl border border-slate-200 bg-white p-4 dark:border-slate-800 dark:bg-slate-900">
        <div className="mb-3 flex items-center gap-2 text-xs font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
          <Filter className="h-3.5 w-3.5 text-emerald-500" />
          Filter Trends Across All Banks, Credit Cards &amp; Periods
        </div>
        <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-5">
          <select
            aria-label="Filter trends by bank"
            value={bank}
            onChange={(e) => {
              setBank(e.target.value);
              setCard('');
            }}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-slate-700 dark:bg-slate-800"
          >
            <option value="">All Banks ({availableBanks.length})</option>
            {availableBanks.map((b) => (
              <option key={b} value={b}>
                {humanizeCode(b)}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter trends by account type"
            value={accountType}
            onChange={(e) => {
              setAccountType(e.target.value);
              setCard('');
            }}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-slate-700 dark:bg-slate-800"
          >
            <option value="">All Cards &amp; Bank Accounts</option>
            <option value="CREDIT_CARD">Credit Cards Only</option>
            <option value="BANK_ACCOUNT">Bank Accounts Only</option>
          </select>

          <select
            aria-label="Filter trends by card or account"
            value={card}
            onChange={(e) => {
              const selected = e.target.value;
              setCard(selected);
              if (selected) {
                const match = availableCards.find((c) => c.source_label === selected);
                if (match && !bank) setBank(match.bank_name);
              }
            }}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-slate-700 dark:bg-slate-800"
          >
            <option value="">All Cards / Accounts ({availableCards.length})</option>
            {availableCards.map((c) => (
              <option key={`${c.bank_name}_${c.source_label}`} value={c.source_label}>
                {humanizeCode(c.bank_name)} · {humanizeCode(c.source_label)}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter trends by year or FY"
            value={year}
            onChange={(e) => setYear(e.target.value)}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-slate-700 dark:bg-slate-800"
          >
            <option value="">All Years (Up to 5Y)</option>
            {availableYears.map((y) => (
              <option key={y} value={y}>
                {y}
              </option>
            ))}
          </select>

          <select
            aria-label="Filter trends by month"
            value={month}
            onChange={(e) => setMonth(e.target.value)}
            className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-slate-700 dark:bg-slate-800"
          >
            <option value="">All Months</option>
            {availableMonths.map((m) => (
              <option key={m} value={m}>
                {MONTH_NAMES[m] ?? m}
              </option>
            ))}
          </select>
        </div>

        {/* Clickable Bank & Card Overview Strip */}
        {cardsAndAccounts.length > 0 && (
          <div className="mt-4 grid grid-cols-1 gap-2.5 sm:grid-cols-2 xl:grid-cols-4">
            {cardsAndAccounts.map((item) => {
              const isSelected = card === item.source_label && (!bank || bank === item.bank_name);
              return (
                <button
                  key={`${item.bank_name}::${item.source_label}`}
                  type="button"
                  onClick={() => {
                    if (isSelected) {
                      setCard('');
                      setBank('');
                      setAccountType('');
                    } else {
                      setBank(item.bank_name);
                      setAccountType(item.is_credit_card ? 'CREDIT_CARD' : 'BANK_ACCOUNT');
                      setCard(item.source_label);
                    }
                  }}
                  className={`rounded-xl border p-3 text-left transition-all ${
                    isSelected
                      ? 'border-emerald-500 bg-emerald-500/10 ring-1 ring-emerald-500/40'
                      : 'border-slate-200 bg-slate-50/70 hover:border-slate-300 dark:border-slate-800 dark:bg-slate-800/40 dark:hover:border-slate-700'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="flex items-center gap-1.5 text-xs font-semibold">
                      {item.is_credit_card ? (
                        <CreditCard className="h-3.5 w-3.5 text-emerald-500" />
                      ) : (
                        <Landmark className="h-3.5 w-3.5 text-sky-500" />
                      )}
                      <span>{humanizeCode(item.bank_name)}</span>
                    </div>
                    <span className="rounded bg-slate-200/80 px-1.5 py-0.5 text-[10px] font-medium text-slate-600 dark:bg-slate-700 dark:text-slate-300">
                      {item.is_credit_card ? 'Credit Card' : 'Bank Account'} · {item.txn_count} txns
                    </span>
                  </div>
                  <div className="mt-1 truncate text-xs font-medium text-slate-700 dark:text-slate-200">
                    {humanizeCode(item.source_label)}
                  </div>
                  <div className="mt-2 flex items-center justify-between text-[11px] text-slate-500 dark:text-slate-400">
                    <span>Spend {formatINR(item.total_spend)}</span>
                    <span>
                      {item.is_credit_card && item.credit_limit > 0
                        ? `Limit ${formatCompactINR(item.credit_limit)}`
                        : `Credits ${formatINR(item.total_income)}`}
                    </span>
                  </div>
                </button>
              );
            })}
          </div>
        )}
      </div>

      {/* Main MoM & YoY Charts */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
              Month-on-Month Income vs Spend
            </h2>
            <div className="inline-flex rounded-lg border border-slate-200 bg-slate-50 p-0.5 text-[11px] dark:border-slate-700 dark:bg-slate-800">
              <button
                type="button"
                onClick={() => setMomMode('combined')}
                className={`rounded-md px-2 py-1 font-medium transition-colors ${
                  momMode === 'combined'
                    ? 'bg-emerald-600 text-white'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-300 dark:hover:text-white'
                }`}
              >
                Income vs Spend
              </button>
              <button
                type="button"
                onClick={() => setMomMode('compare_spend')}
                className={`rounded-md px-2 py-1 font-medium transition-colors ${
                  momMode === 'compare_spend'
                    ? 'bg-emerald-600 text-white'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-300 dark:hover:text-white'
                }`}
              >
                By Card / Bank (Spend)
              </button>
              <button
                type="button"
                onClick={() => setMomMode('compare_income')}
                className={`rounded-md px-2 py-1 font-medium transition-colors ${
                  momMode === 'compare_income'
                    ? 'bg-emerald-600 text-white'
                    : 'text-slate-600 hover:text-slate-900 dark:text-slate-300 dark:hover:text-white'
                }`}
              >
                By Card / Bank (Credits)
              </button>
            </div>
          </div>

          {momMode === 'combined' ? (
            monthly.length === 0 ? (
              <EmptyChart message="No monthly cashflow matches the selected filters." />
            ) : (
              <div className="h-64">
                <ResponsiveContainer width="100%" height="100%">
                  <LineChart data={monthly}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
                    <XAxis dataKey="month" />
                    <YAxis tickFormatter={formatCompactINR} width={64} />
                    <Tooltip formatter={(val: number) => formatINR(val)} />
                    <Legend />
                    <Line type="monotone" dataKey="income" name="Income / Credits" stroke="#10b981" strokeWidth={2} />
                    <Line type="monotone" dataKey="spend" name="Spend / Debits" stroke="#f43f5e" strokeWidth={2} />
                  </LineChart>
                </ResponsiveContainer>
              </div>
            )
          ) : compareChartData.length === 0 ? (
            <EmptyChart message="No card or bank breakdown matches the selected filters." />
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={compareChartData}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
                  <XAxis dataKey="month" />
                  <YAxis tickFormatter={formatCompactINR} width={64} />
                  <Tooltip formatter={(val: number) => formatINR(val)} />
                  <Legend />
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

        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Year-on-Year Summary (Up to 5 Years)
          </h2>
          {yearly.length === 0 ? (
            <EmptyChart message="No annual transaction rollups match the selected bank/card filter." />
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={yearly}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
                  <XAxis dataKey="year" />
                  <YAxis tickFormatter={formatCompactINR} width={64} />
                  <Tooltip formatter={(val: number) => formatINR(val)} />
                  <Legend />
                  <Bar dataKey="income" name="Income / Credits" fill="#10b981" radius={[4, 4, 0, 0]} />
                  <Bar dataKey="spend" name="Spend / Debits" fill="#f43f5e" radius={[4, 4, 0, 0]} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>
      </div>

      {/* Categories & Credit Utilization */}
      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Top Spend Categories
          </h2>
          {categories.length === 0 ? (
            <p className="text-sm text-slate-500">No spend categories match the selected filters.</p>
          ) : (
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              {categories.map((c) => (
                <div key={c.category} className="flex items-center justify-between rounded-lg bg-slate-50 px-3 py-2 text-sm dark:bg-slate-800/60">
                  <span className="font-medium">{c.category}</span>
                  <span className="font-semibold">{formatINR(c.total_spend)}</span>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
              Credit Card Utilization History ({ccHistory.length})
            </h2>
            {ccHistory.length > 0 && (
              <span className="rounded-md bg-slate-100 px-2 py-0.5 text-[11px] font-medium text-slate-600 dark:bg-slate-800 dark:text-slate-300">
                Avg {avgUtil.toFixed(1)}% · Peak {peakUtil.toFixed(1)}%
              </span>
            )}
          </div>

          {ccHistory.length === 0 ? (
            <p className="text-xs text-slate-500">No credit card utilization cycles match the selected bank, card, type, year, or month.</p>
          ) : (
            <div className="max-h-60 space-y-2 overflow-y-auto pr-1">
              {ccHistory.map((row, idx) => (
                <div key={idx} className="flex items-center justify-between rounded-lg bg-slate-50 px-3 py-2 text-xs dark:bg-slate-800/60">
                  <div>
                    <span className="font-semibold">{humanizeCode(row.bank_name)}</span> · {humanizeCode(row.card_name)} ({humanizeCode(row.period_ym)})
                  </div>
                  <div>
                    {formatINR(row.statement_due)} / {formatINR(row.credit_limit)} (<strong>{row.utilization_pct}%</strong>)
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      {/* Transactions Ledger */}
      <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <h2 className="text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Transactions Ledger ({txns.length})
          </h2>
          <div className="flex flex-wrap gap-2">
            <input
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Search merchant..."
              className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-800"
            />
            <select
              aria-label="Filter transactions by type"
              value={txnType}
              onChange={(e) => setTxnType(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-800"
            >
              <option value="">All Types</option>
              <option value="DEBIT">Debit</option>
              <option value="CREDIT">Credit</option>
            </select>
          </div>
        </div>
        <div className="max-h-72 overflow-y-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 bg-slate-50 uppercase text-slate-500 dark:border-slate-800 dark:bg-slate-800/50 dark:text-slate-400">
              <tr>
                <th className="px-3 py-2.5">Date</th>
                <th className="px-3 py-2.5">Merchant</th>
                <th className="px-3 py-2.5">Category</th>
                <th className="px-3 py-2.5">Account / Card</th>
                <th className="px-3 py-2.5 text-right">Amount</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
              {txns.length === 0 ? (
                <tr>
                  <td colSpan={5} className="px-3 py-6 text-center text-slate-500">
                    No transactions match the selected filters.
                  </td>
                </tr>
              ) : (
                txns.map((t) => (
                  <tr key={t.id} className="hover:bg-slate-50 dark:hover:bg-slate-800/40">
                    <td className="px-3 py-2.5">{t.txn_date}</td>
                    <td className="px-3 py-2.5 font-medium">{t.merchant}</td>
                    <td className="px-3 py-2.5">{t.category}</td>
                    <td className="px-3 py-2.5 text-slate-500">{t.source_label || humanizeCode(t.source)}</td>
                    <td
                      className={`px-3 py-2.5 text-right font-semibold ${
                        t.txn_type === 'CREDIT' ? 'text-emerald-500' : 'text-rose-500'
                      }`}
                    >
                      {t.txn_type === 'CREDIT' ? '+' : '-'}
                      {formatINR(t.amount)}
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
  return <div className="flex h-64 items-center justify-center text-center text-sm text-slate-500">{message}</div>;
}

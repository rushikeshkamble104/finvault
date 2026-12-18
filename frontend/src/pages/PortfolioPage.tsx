import { Cell, Legend, Pie, PieChart, ResponsiveContainer, Tooltip } from 'recharts';
import { formatINR, humanizeCode } from '../api/client';
import { CardStack } from '../components/CardStack';
import { DetectedCard, PortfolioSummary } from '../types/finance';

interface PortfolioPageProps {
  summary: PortfolioSummary | null;
  cards: DetectedCard[];
}

const COLORS: Record<string, string> = {
  BANK: '#0ea5e9',
  FD: '#10b981',
  RD: '#14b8a6',
  STOCK: '#6366f1',
  MF: '#f59e0b',
};

export function PortfolioPage({ summary, cards }: PortfolioPageProps) {
  const netWorth = Number(summary?.netWorth ?? 0);
  const invested = Number(summary?.totalInvested ?? 0);
  const gain = netWorth - invested;
  const monthlyIncome = Number(summary?.cashflow.monthly_income ?? 0);
  const monthlySpend = Number(summary?.cashflow.monthly_spend ?? 0);
  const cashflowMonth = summary?.cashflow.cashflow_month;
  const isCurrentMonth = summary?.cashflow.is_current_month ?? true;
  const ccLimit = Number(summary?.creditUtilization.total_limit ?? 0);
  const ccDue = Number(summary?.creditUtilization.total_due ?? 0);
  const fyLabel = summary?.creditUtilization.fy_label ?? 'FY';
  const fyCycles = Number(summary?.creditUtilization.fy_cycles ?? 0);
  const fyDue = Number(summary?.creditUtilization.fy_total_due ?? 0);
  const fyPeak = Number(summary?.creditUtilization.fy_peak_pct ?? 0);
  const fyPct = Number(summary?.creditUtilization.fy_utilization_pct ?? 0);
  const latestPct = ccLimit > 0 ? ((ccDue / ccLimit) * 100).toFixed(1) : '0.0';
  const displayUtilPct = fyCycles > 0 ? fyPct.toFixed(1) : latestPct;

  const allocationData = (summary?.allocation ?? []).map((item) => ({
    name: item.asset_type,
    value: Number(item.current_value),
  }));

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Portfolio</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Consolidated local net worth, monthly cashflow, and credit utilization.
        </p>
      </div>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard label="Net Worth" value={formatINR(netWorth)} sub={`Invested ${formatINR(invested)}`} />
        <StatCard
          label="Unrealized P&L"
          value={formatINR(gain)}
          tone={gain >= 0 ? 'emerald' : 'rose'}
          sub={invested > 0 ? `${((gain / invested) * 100).toFixed(1)}% overall` : 'Add holdings to track'}
        />
        <StatCard
          label={isCurrentMonth ? 'This Month Cashflow' : 'Latest Month Cashflow'}
          value={`${formatINR(monthlyIncome - monthlySpend)}`}
          sub={`${cashflowMonth ? `${humanizeCode(cashflowMonth)} · ` : ''}In ${formatINR(monthlyIncome)} · Out ${formatINR(monthlySpend)}`}
        />
        <StatCard
          label={`Credit Utilization (${fyLabel})`}
          value={`${displayUtilPct}%`}
          sub={
            fyCycles > 0
              ? `${formatINR(fyDue)} across ${fyCycles} cycles · Peak ${fyPeak.toFixed(1)}% · Current limit ${formatINR(ccLimit)}`
              : `${formatINR(ccDue)} / ${formatINR(ccLimit)} limit`
          }
        />
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Asset Allocation
          </h2>
          {allocationData.length === 0 ? (
            <div className="flex h-60 items-center justify-center text-sm text-slate-500">
              No holdings yet. Add Bank, FD, RD, Stock, or Mutual Fund entries in Accounts &amp; Holdings.
            </div>
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <PieChart>
                  <Pie data={allocationData} dataKey="value" nameKey="name" innerRadius={55} outerRadius={85} paddingAngle={3}>
                    {allocationData.map((entry) => (
                      <Cell key={entry.name} fill={COLORS[entry.name] ?? '#64748b'} />
                    ))}
                  </Pie>
                  <Tooltip formatter={(val: number) => formatINR(val)} />
                  <Legend verticalAlign="bottom" height={28} />
                </PieChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Asset Class Breakdown
          </h2>
          <div className="space-y-3">
            {(summary?.allocation ?? []).length === 0 ? (
              <p className="text-sm text-slate-500">Your asset class breakdown will appear once holdings are recorded.</p>
            ) : (
              summary!.allocation.map((row) => (
                <div key={row.asset_type} className="flex items-center justify-between rounded-lg bg-slate-50 px-3 py-2.5 dark:bg-slate-800/60">
                  <div className="flex items-center gap-2.5">
                    <span className="h-2.5 w-2.5 rounded-full" style={{ backgroundColor: COLORS[row.asset_type] ?? '#64748b' }} />
                    <span className="text-sm font-medium">{row.asset_type}</span>
                    <span className="text-xs text-slate-500">({row.count})</span>
                  </div>
                  <div className="text-right">
                    <div className="text-sm font-semibold">{formatINR(row.current_value)}</div>
                    <div className="text-xs text-slate-500">Invested {formatINR(row.invested_value)}</div>
                  </div>
                </div>
              ))
            )}
          </div>
        </div>
      </div>

      {cards.length > 0 && <CardStack cards={cards} title="Credit Card Wallet (Auto-Detected from Statements)" />}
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
  tone?: 'neutral' | 'emerald' | 'rose';
}) {
  const toneClass =
    tone === 'emerald'
      ? 'text-emerald-600 dark:text-emerald-400'
      : tone === 'rose'
        ? 'text-rose-600 dark:text-rose-400'
        : 'text-slate-900 dark:text-white';

  return (
    <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
      <div className="text-xs font-medium uppercase tracking-wider text-slate-500 dark:text-slate-400">{label}</div>
      <div className={`mt-2 text-2xl font-bold tracking-tight ${toneClass}`}>{value}</div>
      <div className="mt-1 text-xs text-slate-500 dark:text-slate-400">{sub}</div>
    </div>
  );
}

import { Cell, Legend, Pie, PieChart, ResponsiveContainer, Tooltip } from 'recharts';
import { ArrowRight, Coins, Wallet } from 'lucide-react';
import { formatINR, humanizeCode } from '../api/client';
import { CardStack } from '../components/CardStack';
import { BudgetSummary, DetectedCard, GoldSummary, NavSection, PortfolioSummary } from '../types/finance';

interface PortfolioPageProps {
  summary: PortfolioSummary | null;
  cards: DetectedCard[];
  budgetSummary?: BudgetSummary | null;
  goldSummary?: GoldSummary | null;
  onNavigate?: (section: NavSection) => void;
}

const COLORS: Record<string, string> = {
  BANK: '#6B7C8D',
  FD: '#4E8C6E',
  RD: '#3D7559',
  STOCK: '#8B7259',
  MF: '#C69C4E',
  GOLD: '#D3AE62',
};

export function PortfolioPage({ summary, cards, budgetSummary, goldSummary, onNavigate }: PortfolioPageProps) {
  const holdingsNetWorth = Number(summary?.netWorth ?? 0);
  const holdingsInvested = Number(summary?.totalInvested ?? 0);
  const goldCurrentValue = Number(goldSummary?.currentValue ?? 0);
  const goldActiveBasis = Number(goldSummary?.netWeightGrams ?? 0) > 0
    ? Math.max(0, Number(goldSummary?.goldOnlyCostBasis ?? 0) - Number(goldSummary?.sellProceeds ?? 0))
    : 0;
  const goldTotalPnl = goldSummary?.profitLoss !== null && goldSummary?.profitLoss !== undefined
    ? Number(goldSummary.profitLoss)
    : 0;
  const netWorth = holdingsNetWorth + goldCurrentValue;
  const invested = holdingsInvested + goldActiveBasis;
  const gain = (holdingsNetWorth - holdingsInvested) + goldTotalPnl;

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

  const allocationData = [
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
  ];

  const curBudget = budgetSummary?.currentBudget;

  return (
    <div className="space-y-6">
      <h1 className="text-[26px] font-semibold tracking-tight text-[var(--fv-ink)]">Portfolio</h1>

      <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard
          label="Net Worth"
          value={formatINR(netWorth)}
          sub={goldCurrentValue > 0 ? `Holdings + ${formatINR(goldCurrentValue)} gold` : `Invested ${formatINR(invested)}`}
        />
        <StatCard
          label="Total P&L"
          value={formatINR(gain)}
          tone={gain >= 0 ? 'accent' : 'danger'}
          sub={
            goldTotalPnl !== 0
              ? `Includes ${formatINR(goldTotalPnl)} gold P&L`
              : invested > 0
                ? `${((gain / invested) * 100).toFixed(1)}% vs basis`
                : 'Add holdings to track'
          }
        />
        <StatCard
          label={isCurrentMonth ? 'This Month Cashflow' : 'Latest Month Cashflow'}
          value={formatINR(monthlyIncome - monthlySpend)}
          sub={`${cashflowMonth ? `${humanizeCode(cashflowMonth)} · ` : ''}In ${formatINR(monthlyIncome)} · Out ${formatINR(monthlySpend)}`}
        />
        <StatCard
          label={`Credit Utilization (${fyLabel})`}
          value={`${displayUtilPct}%`}
          sub={
            fyCycles > 0
              ? `${formatINR(fyDue)} / ${fyCycles} cycles · Peak ${fyPeak.toFixed(1)}%`
              : `${formatINR(ccDue)} / ${formatINR(ccLimit)} limit`
          }
        />
      </div>

      {/* Integrated Budget & Gold Snapshot Cards */}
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
                Personal Budget · {curBudget?.monthKey ?? 'Current'}
              </div>
              <div className="tabular-nums mt-1 text-[18px] font-semibold text-[var(--fv-ink)]">
                {curBudget ? `${formatINR(curBudget.totalOutflow)} / ${formatINR(curBudget.monthlyIncome)}` : 'Configure Monthly Plan'}
              </div>
              <div className="mt-0.5 text-[12px] text-[var(--fv-ink-secondary)]">
                {curBudget
                  ? `${curBudget.needsPct}/${curBudget.wantsPct}/${curBudget.investmentsPct} split · ${curBudget.userVerified ? 'Verified' : 'Needs review'}`
                  : 'Set up monthly plan'}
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
              <div className="tabular-nums mt-1 text-[18px] font-semibold text-[var(--fv-ink)]">
                {Number(goldSummary?.netWeightGrams ?? 0).toLocaleString('en-IN', { maximumFractionDigits: 4 })} g
                {goldCurrentValue > 0 && <span className="ml-2 text-[14px] font-medium text-[var(--fv-gold)]">{formatINR(goldCurrentValue)}</span>}
              </div>
              <div className="mt-0.5 text-[12px] text-[var(--fv-ink-secondary)]">
                {goldSummary?.holdingsCount ?? 0} entries
                {(goldSummary?.unverifiedCount ?? 0) > 0
                  ? ` · ${goldSummary!.unverifiedCount} to review`
                  : ''}
              </div>
            </div>
          </div>
          <ArrowRight className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--fv-gold)]" />
        </button>
      </div>

      {/* Allocation Chart & Breakdown */}
      <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
        <div className="fv-card p-5">
          <h2 className="mb-4 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            Asset Allocation
          </h2>
          {allocationData.length === 0 ? (
            <div className="flex h-60 items-center justify-center text-[13px] text-[var(--fv-ink-muted)]">
              No holdings yet. Add Bank, FD, RD, Stock, MF, or Gold entries.
            </div>
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <PieChart>
                  <Pie data={allocationData} dataKey="value" nameKey="name" innerRadius={56} outerRadius={86} paddingAngle={3}>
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
                  <Legend verticalAlign="bottom" height={28} wrapperStyle={{ fontSize: 12 }} />
                </PieChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>

        <div className="fv-card p-5">
          <h2 className="mb-4 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
            Asset Class Breakdown
          </h2>
          <div className="space-y-2.5">
            {allocationData.length === 0 ? (
              <p className="text-[13px] text-[var(--fv-ink-muted)]">Your breakdown will appear once holdings are recorded.</p>
            ) : (
              allocationData.map((row) => (
                <div key={row.name} className="fv-subcard flex items-center justify-between px-3.5 py-2.5">
                  <div className="flex items-center gap-2.5">
                    <span className="h-2.5 w-2.5 rounded-full" style={{ backgroundColor: COLORS[row.name] ?? '#8A8379' }} />
                    <span className="text-[13px] font-medium text-[var(--fv-ink)]">{row.name}</span>
                    <span className="text-[11.5px] text-[var(--fv-ink-muted)]">({row.count})</span>
                  </div>
                  <div className="tabular-nums text-right">
                    <div className="text-[13px] font-semibold text-[var(--fv-ink)]">{formatINR(row.value)}</div>
                    <div className="text-[11px] text-[var(--fv-ink-muted)]">Basis {formatINR(row.invested)}</div>
                  </div>
                </div>
              ))
            )}
          </div>
        </div>
      </div>

      {cards.length > 0 && <CardStack cards={cards} title="Credit Cards" />}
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
      <div style={{ color }} className="tabular-nums mt-2 text-[24px] font-semibold tracking-tight">
        {value}
      </div>
      <div className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">{sub}</div>
    </div>
  );
}

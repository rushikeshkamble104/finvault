import { useEffect, useState } from 'react';
import { RefreshCw, Save, Wallet } from 'lucide-react';
import { api, formatINR } from '../api/client';
import { BudgetSummary } from '../types/finance';

export function BudgetPage() {
  const [summary, setSummary] = useState<BudgetSummary | null>(null);
  const [monthKey, setMonthKey] = useState('');
  const [income, setIncome] = useState('');
  const [needsSpent, setNeedsSpent] = useState('');
  const [wantsSpent, setWantsSpent] = useState('');
  const [investmentsSpent, setInvestmentsSpent] = useState('');
  const [msg, setMsg] = useState<string | null>(null);

  const load = (m?: string) => {
    api.getBudgetSummary(m).then((s) => {
      setSummary(s);
      const b = s.currentBudget;
      setMonthKey(b.monthKey);
      setIncome(String(b.monthlyIncome || 0));
      setNeedsSpent(String(b.needsSpent || 0));
      setWantsSpent(String(b.wantsSpent || 0));
      setInvestmentsSpent(String(b.investmentsSpent || 0));
    }).catch(() => {});
  };

  useEffect(() => {
    load();
  }, []);

  const b = summary?.currentBudget;

  return (
    <div className="space-y-5">
      <div className="fv-card p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <Wallet className="h-5 w-5 text-[var(--fv-accent)]" />
            <div>
              <h2 className="text-[16px] font-semibold">Personal 50/30/20 Budget Tracker ({b?.monthKey || 'Current'})</h2>
              <p className="text-[12px] text-[var(--fv-ink-muted)]">Compare auto-detected bank &amp; card cashflows against monthly targets.</p>
            </div>
          </div>
          <button onClick={() => load(monthKey || undefined)} className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
            <RefreshCw className="h-3.5 w-3.5" /> Refresh
          </button>
        </div>

        {b && (
          <div className="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-4">
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Monthly Income</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{formatINR(b.monthlyIncome)}</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Needs ({b.needsPct}%)</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{formatINR(b.needsSpent)}</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Wants ({b.wantsPct}%)</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{formatINR(b.wantsSpent)}</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Investments ({b.investmentsPct}%)</div><div className="mt-1 text-[16px] font-semibold tabular-nums text-[var(--fv-accent)]">{formatINR(b.investmentsSpent)}</div></div>
          </div>
        )}
      </div>

      {msg && <div className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-2 text-[12.5px] text-emerald-500">{msg}</div>}

      <form
        onSubmit={async (e) => {
          e.preventDefault();
          await api.saveBudget({
            monthKey,
            monthlyIncome: Number(income) || 0,
            needsPct: 50,
            wantsPct: 30,
            investmentsPct: 20,
            needsSpent: Number(needsSpent) || 0,
            wantsSpent: Number(wantsSpent) || 0,
            investmentsSpent: Number(investmentsSpent) || 0,
            userVerified: true,
            source: 'MANUAL',
          });
          setMsg(`Saved budget plan for ${monthKey}.`);
          load(monthKey);
        }}
        className="fv-card grid grid-cols-1 gap-3 p-5 sm:grid-cols-5"
      >
        <div><label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Month (YYYY-MM)</label><input value={monthKey} onChange={(e) => setMonthKey(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" /></div>
        <div><label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Income (INR)</label><input type="number" value={income} onChange={(e) => setIncome(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" /></div>
        <div><label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Needs Spent</label><input type="number" value={needsSpent} onChange={(e) => setNeedsSpent(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" /></div>
        <div><label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Wants Spent</label><input type="number" value={wantsSpent} onChange={(e) => setWantsSpent(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" /></div>
        <div><label className="mb-1 block text-[11px] text-[var(--fv-ink-muted)]">Investments</label><input type="number" value={investmentsSpent} onChange={(e) => setInvestmentsSpent(e.target.value)} className="fv-input w-full px-3 py-2 text-[12.5px]" /></div>
        <button type="submit" className="fv-btn-primary sm:col-span-5 inline-flex items-center justify-center gap-2 py-2 text-[12.5px]">
          <Save className="h-4 w-4" /> Save Monthly Plan
        </button>
      </form>
    </div>
  );
}

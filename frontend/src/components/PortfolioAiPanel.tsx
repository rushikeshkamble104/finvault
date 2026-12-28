import { useMemo, useState } from 'react';
import {
  AlertTriangle,
  CalendarClock,
  CheckCircle2,
  CreditCard,
  Loader2,
  PiggyBank,
  Send,
  ShieldCheck,
  Sparkles,
  TrendingUp,
} from 'lucide-react';
import { api, formatINR } from '../api/client';
import { GoldSummary, Holding, NavSection, PortfolioSummary } from '../types/finance';

interface PortfolioAiPanelProps {
  holdings: Holding[];
  summary: PortfolioSummary | null;
  goldSummary?: GoldSummary | null;
  onNavigate?: (section: NavSection) => void;
}

interface InsightCard {
  id: string;
  title: string;
  metric: string;
  detail: string;
  tone: 'accent' | 'gold' | 'warn' | 'danger' | 'neutral';
  icon: typeof Sparkles;
  actionLabel?: string;
  actionSection?: NavSection;
}

function getIndianFyRange(now = new Date()) {
  const y = now.getMonth() >= 3 ? now.getFullYear() : now.getFullYear() - 1;
  return {
    label: `FY ${y}-${String(y + 1).slice(-2)}`,
    start: new Date(y, 3, 1),
    end: new Date(y + 1, 2, 31),
  };
}

export function PortfolioAiPanel({ holdings, summary, goldSummary, onNavigate }: PortfolioAiPanelProps) {
  const [question, setQuestion] = useState('');
  const [loading, setLoading] = useState(false);
  const [briefing, setBriefing] = useState<{ answer: string; provider: string; grounded: boolean } | null>(null);

  const metrics = useMemo(() => {
    const bank = holdings.filter((h) => h.assetType === 'BANK').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const fd = holdings.filter((h) => h.assetType === 'FD').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const rd = holdings.filter((h) => h.assetType === 'RD').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const stocks = holdings.filter((h) => h.assetType === 'STOCK').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const mf = holdings.filter((h) => h.assetType === 'MF').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const gold = Number(goldSummary?.currentValue ?? 0);
    const total = bank + fd + rd + stocks + mf + gold;

    const mailCount = holdings.filter((h) => h.source !== 'MANUAL').length;
    const manualCount = holdings.filter((h) => h.source === 'MANUAL').length;

    const equity = stocks + mf;
    const fixedIncome = fd + rd;
    const equityPct = total > 0 ? (equity / total) * 100 : 0;
    const liquidPct = total > 0 ? (bank / total) * 100 : 0;
    const fixedPct = total > 0 ? (fixedIncome / total) * 100 : 0;
    const goldPct = total > 0 ? (gold / total) * 100 : 0;

    // Weighted FD/RD yield & FY interest estimate
    const deposits = holdings.filter((h) => h.assetType === 'FD' || h.assetType === 'RD');
    let weightedSum = 0;
    let ratedDepositTotal = 0;
    let annualInterest = 0;
    let missingRateCount = 0;
    const upcoming30: Holding[] = [];
    const today = new Date();
    today.setHours(0, 0, 0, 0);
    const in30 = new Date(today);
    in30.setDate(today.getDate() + 30);

    for (const d of deposits) {
      const val = Number(d.currentValue || 0);
      const rate = Number(d.interestRate || 0);
      if (rate > 0) {
        weightedSum += val * rate;
        ratedDepositTotal += val;
        annualInterest += (val * rate) / 100;
      } else {
        missingRateCount++;
      }
      if (d.maturityDate) {
        const dt = new Date(d.maturityDate);
        if (!Number.isNaN(dt.getTime()) && dt >= today && dt <= in30) {
          upcoming30.push(d);
        }
      }
    }
    const weightedYield = ratedDepositTotal > 0 ? weightedSum / ratedDepositTotal : 0;

    // Top institution concentration
    const byInst = new Map<string, number>();
    for (const h of holdings) {
      const k = h.institution || h.name;
      byInst.set(k, (byInst.get(k) || 0) + Number(h.currentValue || 0));
    }
    let topInstName = '';
    let topInstVal = 0;
    byInst.forEach((v, k) => {
      if (v > topInstVal) {
        topInstVal = v;
        topInstName = k;
      }
    });
    const topInstPct = total > 0 ? (topInstVal / total) * 100 : 0;

    // Best returning equity/MF holding
    const invHoldings = holdings
      .filter((h) => (h.assetType === 'STOCK' || h.assetType === 'MF') && Number(h.investedValue || 0) > 0)
      .map((h) => {
        const cur = Number(h.currentValue || 0);
        const inv = Number(h.investedValue || 0);
        return { h, gain: cur - inv, pct: ((cur - inv) / inv) * 100 };
      })
      .sort((a, b) => b.pct - a.pct);

    const monthlyIncome = Number(summary?.cashflow.monthly_income ?? 0);
    const monthlySpend = Number(summary?.cashflow.monthly_spend ?? 0);
    const netCashflow = monthlyIncome - monthlySpend;
    const savingsRate = monthlyIncome > 0 ? (netCashflow / monthlyIncome) * 100 : 0;
    const runwayMonths = monthlySpend > 0 ? bank / monthlySpend : 0;

    const ccLimit = Number(summary?.creditUtilization.total_limit ?? 0);
    const ccDue = Number(summary?.creditUtilization.total_due ?? 0);
    const fyUtil = Number(summary?.creditUtilization.fy_utilization_pct ?? (ccLimit > 0 ? (ccDue / ccLimit) * 100 : 0));

    return {
      bank,
      fd,
      rd,
      stocks,
      mf,
      gold,
      total,
      mailCount,
      manualCount,
      equityPct,
      liquidPct,
      fixedPct,
      goldPct,
      weightedYield,
      annualInterest,
      missingRateCount,
      upcoming30,
      topInstName,
      topInstPct,
      bestInv: invHoldings[0] ?? null,
      monthlyIncome,
      monthlySpend,
      netCashflow,
      savingsRate,
      runwayMonths,
      fyUtil,
      ccDue,
      ccLimit,
      fy: getIndianFyRange(),
    };
  }, [holdings, summary, goldSummary]);

  const insights = useMemo<InsightCard[]>(() => {
    const cards: InsightCard[] = [];

    // 1. Allocation & Diversification
    if (metrics.total <= 0) {
      cards.push({
        id: 'alloc',
        title: 'Build Your Baseline',
        metric: 'No holdings yet',
        detail: 'Sync statements from Mail Sync or add Bank, FD, Stock, MF, or Gold entries manually to unlock live allocation insights.',
        tone: 'neutral',
        icon: Sparkles,
        actionLabel: 'Sync Mail',
        actionSection: 'sync',
      });
    } else if (metrics.liquidPct > 45) {
      cards.push({
        id: 'alloc',
        title: 'High Idle Cash Ratio',
        metric: `${metrics.liquidPct.toFixed(1)}% liquid`,
        detail: `${formatINR(metrics.bank)} sits in bank accounts. Consider shifting surplus beyond a 6-month reserve into FDs, SIPs, or Gold.`,
        tone: 'warn',
        icon: PiggyBank,
      });
    } else if (metrics.equityPct > 65) {
      cards.push({
        id: 'alloc',
        title: 'Growth-Heavy Allocation',
        metric: `${metrics.equityPct.toFixed(1)}% equity`,
        detail: `Equities lead your portfolio (${formatINR(metrics.stocks + metrics.mf)}). Keep ${metrics.runwayMonths > 0 ? `${metrics.runwayMonths.toFixed(1)} mo` : '6 mo'} liquid runway in Bank/FD.`,
        tone: 'gold',
        icon: TrendingUp,
      });
    } else {
      cards.push({
        id: 'alloc',
        title: 'Balanced Asset Mix',
        metric: `${metrics.equityPct.toFixed(0)}E · ${metrics.fixedPct.toFixed(0)}F · ${metrics.liquidPct.toFixed(0)}L · ${metrics.goldPct.toFixed(0)}G`,
        detail: 'Spread across Equity, Fixed Income, Liquid Cash, and Gold keeps volatility balanced across market cycles.',
        tone: 'accent',
        icon: ShieldCheck,
      });
    }

    // 2. Maturities & Fixed Income Yield
    if (metrics.upcoming30.length > 0) {
      const sum = metrics.upcoming30.reduce((s, d) => s + Number(d.currentValue || 0), 0);
      cards.push({
        id: 'maturities',
        title: 'Upcoming Renewals (30d)',
        metric: `${metrics.upcoming30.length} · ${formatINR(sum)}`,
        detail: `Compare renewal rates before auto-rollover. Current weighted yield: ${metrics.weightedYield.toFixed(2)}% p.a.`,
        tone: 'warn',
        icon: CalendarClock,
      });
    } else {
      cards.push({
        id: 'maturities',
        title: `Fixed Income (${metrics.fy.label})`,
        metric: metrics.annualInterest > 0 ? `${formatINR(metrics.annualInterest)} / yr` : 'No rated deposits',
        detail:
          metrics.missingRateCount > 0
            ? `${metrics.missingRateCount} FD/RD entry missing interest rate. Edit inline to project annual yield accurately.`
            : metrics.weightedYield > 0
              ? `Weighted average deposit yield is ${metrics.weightedYield.toFixed(2)}% p.a. No renewals due in the next 30 days.`
              : 'Add FD or RD entries (or sync bank statements) to track renewal timelines and yield.',
        tone: metrics.missingRateCount > 0 ? 'warn' : 'neutral',
        icon: CalendarClock,
      });
    }

    // 3. Cashflow / Savings Velocity (from Mail Sync)
    if (metrics.monthlyIncome > 0 || metrics.monthlySpend > 0) {
      const positive = metrics.netCashflow >= 0;
      cards.push({
        id: 'cashflow',
        title: 'Cashflow Velocity',
        metric: `${positive ? '+' : ''}${formatINR(metrics.netCashflow)}`,
        detail: positive
          ? `${metrics.savingsRate.toFixed(1)}% savings rate from synced mail transactions (${formatINR(metrics.monthlyIncome)} in, ${formatINR(metrics.monthlySpend)} out).`
          : `Outflow exceeded inflow by ${formatINR(Math.abs(metrics.netCashflow))} this period. Review category trends to rebalance.`,
        tone: positive ? 'accent' : 'danger',
        icon: positive ? CheckCircle2 : AlertTriangle,
        actionLabel: 'Trends',
        actionSection: 'trends',
      });
    } else {
      cards.push({
        id: 'cashflow',
        title: 'Mail Cashflow Feed',
        metric: `${metrics.mailCount} synced · ${metrics.manualCount} manual`,
        detail: 'Connect MailCraft or import bank/card PDFs to automatically populate monthly cashflow, savings rate, and card cycles.',
        tone: 'neutral',
        icon: CheckCircle2,
        actionLabel: 'Mail Sync',
        actionSection: 'sync',
      });
    }

    // 4. Credit Utilization & Top Risk
    if (metrics.ccLimit > 0 || metrics.ccDue > 0) {
      const high = metrics.fyUtil >= 30;
      cards.push({
        id: 'credit',
        title: 'Credit Health',
        metric: `${metrics.fyUtil.toFixed(1)}% utilized`,
        detail: high
          ? `Above the recommended 30% threshold. Paying down ${formatINR(Math.max(0, metrics.ccDue - metrics.ccLimit * 0.3))} helps protect credit score.`
          : `Healthy utilization (${formatINR(metrics.ccDue)} due across ${formatINR(metrics.ccLimit)} total limit).`,
        tone: high ? 'danger' : 'accent',
        icon: CreditCard,
      });
    } else if (metrics.bestInv) {
      const pos = metrics.bestInv.gain >= 0;
      cards.push({
        id: 'performer',
        title: 'Top Market Performer',
        metric: `${pos ? '+' : ''}${metrics.bestInv.pct.toFixed(1)}%`,
        detail: `${metrics.bestInv.h.name} (${pos ? '+' : ''}${formatINR(metrics.bestInv.gain)} vs invested basis).`,
        tone: pos ? 'accent' : 'danger',
        icon: TrendingUp,
      });
    } else if (metrics.topInstPct > 60 && metrics.topInstName) {
      cards.push({
        id: 'concentration',
        title: 'Concentration Watch',
        metric: `${metrics.topInstPct.toFixed(0)}% at ${metrics.topInstName}`,
        detail: 'Most of your tracked capital sits with one institution. Consider diversifying across banks, FDs, mutual funds, or gold.',
        tone: 'gold',
        icon: AlertTriangle,
      });
    } else {
      cards.push({
        id: 'gold',
        title: 'Precious Metals Hedge',
        metric: `${metrics.goldPct.toFixed(1)}% Gold`,
        detail:
          metrics.gold > 0
            ? `Current live gold holding: ${formatINR(metrics.gold)} (${Number(goldSummary?.netWeightGrams ?? 0).toLocaleString('en-IN', { maximumFractionDigits: 3 })} g).`
            : 'Track physical or digital gold receipts in Gold Inventory for live mark-to-market hedge sizing.',
        tone: 'gold',
        icon: Sparkles,
        actionLabel: 'Gold Desk',
        actionSection: 'gold',
      });
    }

    return cards;
  }, [metrics, goldSummary]);

  const buildLocalBriefing = (q: string) => {
    const lines = [
      `Grounded Portfolio Snapshot (${metrics.fy.label}):`,
      `• Net Worth (incl. Gold): ${formatINR(metrics.total)} — Equity ${metrics.equityPct.toFixed(1)}%, Fixed Income ${metrics.fixedPct.toFixed(1)}%, Liquid Bank ${metrics.liquidPct.toFixed(1)}%, Gold ${metrics.goldPct.toFixed(1)}%.`,
      `• Data Sources: ${metrics.mailCount} mail/PDF-synced holdings, ${metrics.manualCount} manual holdings, ${goldSummary?.holdingsCount ?? 0} gold entries.`,
    ];
    if (metrics.monthlyIncome > 0 || metrics.monthlySpend > 0) {
      lines.push(`• Cashflow: ${formatINR(metrics.monthlyIncome)} in, ${formatINR(metrics.monthlySpend)} out (${metrics.savingsRate.toFixed(1)}% savings rate).`);
    }
    if (metrics.runwayMonths > 0) {
      lines.push(`• Emergency Runway: ~${metrics.runwayMonths.toFixed(1)} months of liquid bank cash at current monthly spend.`);
    }
    if (metrics.annualInterest > 0) {
      lines.push(`• Fixed Income: ~${formatINR(metrics.annualInterest)}/yr projected interest at ${metrics.weightedYield.toFixed(2)}% weighted yield (${metrics.upcoming30.length} maturing in 30d).`);
    }
    if (metrics.ccLimit > 0) {
      lines.push(`• Credit Utilization: ${metrics.fyUtil.toFixed(1)}% (${formatINR(metrics.ccDue)} due / ${formatINR(metrics.ccLimit)} limit).`);
    }
    if (q.toLowerCase().includes('excess') || q.toLowerCase().includes('cash')) {
      const sixMo = metrics.monthlySpend * 6;
      const excess = metrics.bank - sixMo;
      lines.push(
        metrics.monthlySpend > 0
          ? excess > 0
            ? `• Cash Suggestion: You hold ~${formatINR(excess)} above a 6-month buffer (${formatINR(sixMo)}). Consider laddering it into FDs, SIPs, or sovereign/physical gold.`
            : `• Cash Suggestion: Your bank balance (${formatINR(metrics.bank)}) is below a 6-month buffer (${formatINR(sixMo)}). Prioritize liquidity first.`
          : `• Cash Suggestion: Sync bank/card transactions from Mail Sync so FinVault can compute your exact 6-month reserve.`
      );
    }
    return lines.join('\n');
  };

  const askAdvisor = async (promptText?: string) => {
    const q = (promptText ?? question).trim() || 'Give me a concise executive briefing and top 3 actionable suggestions for my portfolio.';
    setLoading(true);
    try {
      const res = await api.askAgent(q);
      if (res.grounded && res.answer) {
        setBriefing({ answer: res.answer, provider: res.provider, grounded: true });
      } else {
        setBriefing({
          answer: buildLocalBriefing(q),
          provider: 'deterministic-local',
          grounded: true,
        });
      }
      if (!promptText) setQuestion('');
    } catch {
      setBriefing({
        answer: buildLocalBriefing(q),
        provider: 'deterministic-local',
        grounded: true,
      });
    } finally {
      setLoading(false);
    }
  };

  const toneStyles: Record<InsightCard['tone'], { bg: string; color: string; border: string }> = {
    accent: { bg: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', border: 'rgba(78, 140, 110, 0.25)' },
    gold: { bg: 'var(--fv-gold-soft)', color: 'var(--fv-gold)', border: 'rgba(198, 156, 78, 0.28)' },
    warn: { bg: 'var(--fv-warn-soft)', color: 'var(--fv-warn)', border: 'rgba(211, 163, 84, 0.28)' },
    danger: { bg: 'var(--fv-danger-soft)', color: 'var(--fv-danger)', border: 'rgba(201, 100, 91, 0.28)' },
    neutral: { bg: 'var(--fv-elevated)', color: 'var(--fv-ink-secondary)', border: 'var(--fv-border)' },
  };

  const quickPrompts = [
    'Analyze my allocation',
    'Where is excess cash?',
    'Upcoming FD renewals',
    'Credit utilization check',
  ];

  return (
    <section className="fv-card p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2.5">
          <div
            style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
            className="flex h-8 w-8 items-center justify-center rounded-lg"
          >
            <Sparkles className="h-4 w-4" />
          </div>
          <div>
            <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Portfolio Intelligence &amp; AI Suggestions</h2>
            <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
              Live diagnostics computed across mail-synced statements, manual entries, credit cards &amp; gold.
            </p>
          </div>
        </div>
        <button
          type="button"
          onClick={() => askAdvisor()}
          disabled={loading}
          className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
        >
          {loading ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
          Generate AI Briefing
        </button>
      </div>

      {/* Deterministic Inline Insight Grid */}
      <div className="mt-4 grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-4">
        {insights.map((card) => {
          const Icon = card.icon;
          const st = toneStyles[card.tone];
          return (
            <div
              key={card.id}
              style={{ borderColor: st.border }}
              className="fv-subcard flex flex-col justify-between gap-2.5 p-3.5"
            >
              <div>
                <div className="flex items-center justify-between gap-2">
                  <span className="text-[10.5px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                    {card.title}
                  </span>
                  <span style={{ color: st.color, backgroundColor: st.bg }} className="rounded-md p-1">
                    <Icon className="h-3.5 w-3.5" />
                  </span>
                </div>
                <div style={{ color: card.tone === 'neutral' ? 'var(--fv-ink)' : st.color }} className="tabular-nums mt-1.5 text-[15px] font-semibold">
                  {card.metric}
                </div>
                <p className="mt-1 text-[11.5px] leading-relaxed text-[var(--fv-ink-secondary)]">
                  {card.detail}
                </p>
              </div>
              {card.actionLabel && card.actionSection && onNavigate && (
                <button
                  type="button"
                  onClick={() => onNavigate(card.actionSection!)}
                  style={{ color: st.color }}
                  className="self-start text-[11.5px] font-semibold hover:underline"
                >
                  Open {card.actionLabel} →
                </button>
              )}
            </div>
          );
        })}
      </div>

      {/* Inline AI Question Bar (no floating popup / Smart AI button) */}
      <div className="mt-4 border-t border-[var(--fv-border)] pt-4">
        <div className="flex flex-wrap items-center gap-2">
          {quickPrompts.map((p) => (
            <button
              key={p}
              type="button"
              onClick={() => askAdvisor(p)}
              disabled={loading}
              className="fv-btn-secondary px-2.5 py-1 text-[11px]"
            >
              {p}
            </button>
          ))}
        </div>
        <form
          onSubmit={(e) => {
            e.preventDefault();
            askAdvisor();
          }}
          className="mt-2.5 flex items-center gap-2"
        >
          <input
            type="text"
            value={question}
            onChange={(e) => setQuestion(e.target.value)}
            placeholder="Ask your local portfolio advisor (e.g. How balanced is my equity vs FD mix?)…"
            className="fv-input flex-1 px-3 py-2 text-[12.5px]"
          />
          <button
            type="submit"
            disabled={loading || !question.trim()}
            className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px]"
          >
            {loading ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
            Ask
          </button>
        </form>

        {briefing && (
          <div className="fv-subcard mt-3 p-3.5">
            <div className="mb-1.5 flex items-center justify-between text-[11px] text-[var(--fv-ink-muted)]">
              <span className="font-semibold text-[var(--fv-accent)]">
                {briefing.provider === 'deterministic-local' ? 'Instant Local Math Engine' : `Local AI (${briefing.provider})`}
              </span>
              <button type="button" onClick={() => setBriefing(null)} className="hover:text-[var(--fv-ink)]">
                Dismiss
              </button>
            </div>
            <pre className="whitespace-pre-wrap font-sans text-[12.5px] leading-relaxed text-[var(--fv-ink)]">
              {briefing.answer}
            </pre>
          </div>
        )}
      </div>
    </section>
  );
}

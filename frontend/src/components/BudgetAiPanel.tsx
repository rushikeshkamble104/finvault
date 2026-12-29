import { useCallback, useEffect, useRef, useState } from 'react';
import {
  AlertTriangle,
  ArrowDownRight,
  ArrowUpRight,
  Loader2,
  PiggyBank,
  Repeat,
  Scissors,
  Send,
  ShieldCheck,
  Sparkles,
  Square,
  TrendingUp,
  Wallet,
} from 'lucide-react';
import { api, BudgetDeepInsights, formatCompactINR, formatINR } from '../api/client';

interface BudgetAiPanelProps {
  monthKey: string;
  refreshKey?: number;
}

type DetailTab = 'improve' | 'spikes' | 'recurring' | 'investments';

export function BudgetAiPanel({ monthKey, refreshKey = 0 }: BudgetAiPanelProps) {
  const [data, setData] = useState<BudgetDeepInsights | null>(null);
  const [loading, setLoading] = useState(false);
  const [coaching, setCoaching] = useState(false);
  const [elapsedSec, setElapsedSec] = useState(0);
  const [tab, setTab] = useState<DetailTab>('improve');
  const [question, setQuestion] = useState('');
  const [asking, setAsking] = useState(false);
  const [reply, setReply] = useState<{ answer: string; provider: string } | null>(null);
  const timerRef = useRef<number | null>(null);

  const load = useCallback(async () => {
    if (!monthKey) return;
    setLoading(true);
    try {
      const res = await api.getBudgetDeepInsights(monthKey);
      setData(res);
    } catch {
      // keep previous state on transient failure
    } finally {
      setLoading(false);
    }
  }, [monthKey]);

  useEffect(() => {
    setReply(null);
    void load();
  }, [load, refreshKey]);

  useEffect(() => () => {
    if (timerRef.current != null) window.clearInterval(timerRef.current);
  }, []);

  const runCoach = async () => {
    if (!monthKey || coaching) return;
    setCoaching(true);
    setElapsedSec(0);
    const start = Date.now();
    timerRef.current = window.setInterval(() => {
      setElapsedSec(Math.floor((Date.now() - start) / 1000));
    }, 500);
    try {
      const res = await api.runBudgetAiCoach(monthKey);
      setData(res);
    } catch {
      // graceful fallback keeps deterministic insights visible
    } finally {
      if (timerRef.current != null) {
        window.clearInterval(timerRef.current);
        timerRef.current = null;
      }
      setCoaching(false);
    }
  };

  const stopCoach = async () => {
    try {
      await api.stopBudgetAiCoach();
    } finally {
      if (timerRef.current != null) {
        window.clearInterval(timerRef.current);
        timerRef.current = null;
      }
      setCoaching(false);
    }
  };

  const askCoach = async (promptText?: string) => {
    const q = (promptText ?? question).trim();
    if (!q || !monthKey) return;
    setAsking(true);
    try {
      const res = await api.askBudgetAssistant(monthKey, q);
      setReply({ answer: res.answer, provider: res.provider || 'deterministic-deep' });
      if (!promptText) setQuestion('');
    } catch {
      setReply({ answer: 'Unable to run budget coach query right now.', provider: 'deterministic-deep' });
    } finally {
      setAsking(false);
    }
  };

  const toneStyles: Record<string, { bg: string; color: string; border: string }> = {
    accent: { bg: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', border: 'rgba(179, 55, 86, 0.30)' },
    profit: { bg: 'var(--fv-profit-soft)', color: 'var(--fv-profit)', border: 'rgba(60, 195, 140, 0.32)' },
    gold: { bg: 'var(--fv-gold-soft)', color: 'var(--fv-gold)', border: 'rgba(216, 177, 104, 0.35)' },
    warn: { bg: 'var(--fv-warn-soft)', color: 'var(--fv-warn)', border: 'rgba(224, 180, 98, 0.32)' },
    danger: { bg: 'var(--fv-danger-soft)', color: 'var(--fv-danger)', border: 'rgba(224, 107, 101, 0.34)' },
    neutral: { bg: 'var(--fv-elevated)', color: 'var(--fv-ink-secondary)', border: 'var(--fv-border)' },
  };

  const pillarIcons = [Wallet, Scissors, TrendingUp, ShieldCheck];
  const spikeCount = (data?.categoryDeltas ?? []).filter((c) => c.status === 'SPIKE').length;

  return (
    <section className="fv-hero space-y-4 p-5">
      {/* Header */}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-2.5">
          <div
            style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-gold)' }}
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl border border-[rgba(216,177,104,0.3)]"
          >
            <Sparkles className="h-4 w-4" />
          </div>
          <div>
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-[15px] font-semibold text-[var(--fv-ink)]">
                Budget Intelligence &amp; AI Spend Coach
              </h2>
              {data && (
                <span
                  style={{
                    backgroundColor:
                      data.healthScore == null || data.lowConfidence
                        ? 'var(--fv-warn-soft)'
                        : data.healthScore >= 65
                          ? 'var(--fv-gold-soft)'
                          : 'var(--fv-danger-soft)',
                    color:
                      data.healthScore == null || data.lowConfidence
                        ? 'var(--fv-warn)'
                        : data.healthScore >= 65
                          ? 'var(--fv-gold)'
                          : 'var(--fv-danger)',
                  }}
                  className="rounded-full px-2.5 py-0.5 text-[10.5px] font-semibold tabular-nums"
                >
                  {data.healthScore == null || data.lowConfidence
                    ? `${data.healthGrade} · ${data.categorizedCoveragePct ?? 0}% categorized`
                    : `Score ${data.healthScore}/100 · ${data.healthGrade}`}
                </span>
              )}
              <span
                style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
                className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
              >
                {coaching
                  ? `Coaching (${elapsedSec}s)…`
                  : data?.ollamaAvailable
                    ? `Local AI · ${data.detectedModel}`
                    : 'Deterministic Deep Engine'}
              </span>
            </div>
            <p className="mt-0.5 text-[11.5px] text-[var(--fv-ink-muted)]">
              Multi-month spend baselines, spikes vs 3M avg, recurring subscriptions, investment gap &amp; 10Y compounding analysis.
            </p>
          </div>
        </div>
        <div className="flex items-center gap-2">
          {coaching && (
            <button
              type="button"
              onClick={() => void stopCoach()}
              style={{ backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)', borderColor: 'rgba(224,107,101,0.4)' }}
              className="inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-[12px] font-semibold"
            >
              <Square className="h-3 w-3 fill-current" /> Stop
            </button>
          )}
          <button
            type="button"
            disabled={coaching || !monthKey}
            onClick={() => void runCoach()}
            className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]"
          >
            {coaching ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
            {coaching ? 'Analyzing…' : 'Run AI Coach'}
          </button>
        </div>
      </div>

      {loading && !data ? (
        <div className="flex items-center gap-2 py-6 text-[12.5px] text-[var(--fv-ink-muted)]">
          <Loader2 className="h-4 w-4 animate-spin text-[var(--fv-gold)]" /> Computing deep budget analytics…
        </div>
      ) : data && (
        <>
          {/* Low-coverage honesty notice when Uncategorized alerts dominate the month */}
          {data.lowConfidence && (
            <div
              style={{ borderColor: 'rgba(224, 180, 98, 0.4)', backgroundColor: 'rgba(224, 180, 98, 0.09)' }}
              className="flex flex-wrap items-start gap-2.5 rounded-xl border px-4 py-3 text-[12px]"
            >
              <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0 text-[var(--fv-warn)]" />
              <div className="space-y-0.5 text-[var(--fv-ink-secondary)]">
                <div className="font-semibold text-[var(--fv-warn)]">
                  Uncategorized Alerts Separated ({data.categorizedCoveragePct ?? 0}% debit coverage)
                </div>
                <p>
                  <strong className="text-[var(--fv-ink)]">{formatINR(data.uncategorizedAmount ?? 0)}</strong> across{' '}
                  {data.uncategorizedCount} uncategorized debit(s) is kept out of <em>Wants</em> so no fake overruns or scores are shown.
                  {(data.placeholderMerchantCount ?? 0) > 0 && (
                    <>
                      {' '}<strong>{data.placeholderMerchantCount}</strong> row(s) have generic alert labels (e.g. AU Bank Card, customer, every step) because older email bodies were purged — re-sync mail in <strong>Settings → Mail Sync</strong> to extract real merchant names.
                    </>
                  )}
                </p>
              </div>
            </div>
          )}

          {/* Headline + Score Breakdown Strip */}
          <div className="fv-subcard flex flex-wrap items-center justify-between gap-3 px-4 py-3">
            <p className="max-w-3xl text-[12.5px] leading-relaxed text-[var(--fv-ink)]">{data.headline}</p>
            <div className="flex flex-wrap items-center gap-2 text-[10.5px] tabular-nums text-[var(--fv-ink-secondary)]">
              <span className="rounded bg-[var(--fv-surface)] px-2 py-1">Needs <strong className="text-[var(--fv-ink)]">{data.scoreBreakdown.needs == null ? '—' : `${data.scoreBreakdown.needs}/25`}</strong></span>
              <span className="rounded bg-[var(--fv-surface)] px-2 py-1">Wants <strong className="text-[var(--fv-ink)]">{data.scoreBreakdown.wants == null ? '—' : `${data.scoreBreakdown.wants}/25`}</strong></span>
              <span className="rounded bg-[var(--fv-surface)] px-2 py-1">Invest <strong className="text-[var(--fv-gold)]">{data.scoreBreakdown.investments}/25</strong></span>
              <span className="rounded bg-[var(--fv-surface)] px-2 py-1">Cash <strong className="text-[var(--fv-ink)]">{data.scoreBreakdown.cashflow}/15</strong></span>
              <span className="rounded bg-[var(--fv-surface)] px-2 py-1">Data <strong className="text-[var(--fv-ink)]">{data.scoreBreakdown.hygiene}/10</strong></span>
            </div>
          </div>

          {/* 4 Executive Pillar Cards (mirrors PortfolioAiPanel) */}
          <div className="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-4">
            {data.pillars.map((p, idx) => {
              const Icon = pillarIcons[idx] ?? PiggyBank;
              const isPositiveSurplus = p.title === 'Surplus & Runway' && p.metric.startsWith('+') && p.metric !== '+₹0';
              const st = isPositiveSurplus ? toneStyles.profit : (toneStyles[p.tone] ?? toneStyles.neutral);
              return (
                <div key={p.title} style={{ borderColor: st.border }} className="fv-subcard flex flex-col justify-between gap-2 p-3.5">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-[10.5px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
                      {p.title}
                    </span>
                    <span style={{ backgroundColor: st.bg, color: st.color }} className="rounded-md p-1">
                      <Icon className="h-3.5 w-3.5" />
                    </span>
                  </div>
                  <div style={{ color: st.color }} className="tabular-nums text-[17px] font-semibold">
                    {p.metric}
                  </div>
                  <p className="text-[11.5px] leading-relaxed text-[var(--fv-ink-secondary)]">{p.detail}</p>
                </div>
              );
            })}
          </div>

          {/* Two-Column Action Workspace */}
          <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
            {/* LEFT: What to Cut Down + 10Y Compounding Impact */}
            <div className="fv-subcard space-y-3 p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-1.5 text-[11.5px] font-semibold uppercase tracking-[0.07em] text-[var(--fv-danger)]">
                  <Scissors className="h-3.5 w-3.5" /> What to Cut Down ({data.cutDownPlan.length})
                </div>
                {data.totalPotentialMonthlySaving > 0 && (
                  <span
                    style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                    className="rounded-full px-2.5 py-0.5 text-[10.5px] font-semibold tabular-nums"
                  >
                    Save {formatINR(data.totalPotentialMonthlySaving)}/mo · {formatCompactINR(data.totalPotentialAnnualSaving)}/yr
                  </span>
                )}
              </div>

              {data.totalPotentialMonthlySaving > 0 && (
                <div
                  style={{ borderColor: 'rgba(216,177,104,0.3)', backgroundColor: 'rgba(216,177,104,0.08)' }}
                  className="flex flex-wrap items-center justify-between gap-2 rounded-xl border px-3 py-2 text-[11.5px]"
                >
                  <span className="text-[var(--fv-ink-secondary)]">
                    Redirecting these cuts into a 12% p.a. equity SIP for 10 years:
                  </span>
                  <strong className="tabular-nums text-[var(--fv-gold)]">
                    ~{formatINR(data.tenYearSipValueAt12Pct)}
                  </strong>
                </div>
              )}

              {data.cutDownPlan.length === 0 ? (
                <p className="py-4 text-[12px] text-[var(--fv-ink-muted)]">
                  {data.lowConfidence
                    ? `Cut-down targets are paused until more of ${data.monthKey}'s debits are classified (currently ${data.categorizedCoveragePct ?? 0}%). Re-sync mail or categorize Uncategorized alerts so real discretionary spends can be identified.`
                    : `No major discretionary overruns or category spikes detected in categorized spends for ${data.monthKey}.`}
                </p>
              ) : (
                <div className="max-h-72 space-y-2 overflow-y-auto pr-1">
                  {data.cutDownPlan.map((cut, i) => (
                    <div key={`${cut.target}_${i}`} className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2.5 text-[12px]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-semibold text-[var(--fv-ink)]">{cut.target}</span>
                        <span className="tabular-nums text-[11.5px] font-semibold text-[var(--fv-gold)]">
                          Save {formatINR(cut.monthlySaving)}/mo
                        </span>
                      </div>
                      <div className="mt-1 flex flex-wrap items-center gap-2 text-[10.5px] tabular-nums text-[var(--fv-ink-muted)]">
                        <span>Now {formatINR(cut.currentSpend)} → Target {formatINR(cut.suggestedTarget)}</span>
                        <span
                          className="rounded px-1.5 py-0.5 uppercase tracking-wide"
                          style={{
                            backgroundColor: cut.severity === 'high' ? 'var(--fv-danger-soft)' : 'var(--fv-warn-soft)',
                            color: cut.severity === 'high' ? 'var(--fv-danger)' : 'var(--fv-warn)',
                          }}
                        >
                          {cut.kind.replace(/_/g, ' ')}
                        </span>
                      </div>
                      <p className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">{cut.reason}</p>
                    </div>
                  ))}
                </div>
              )}
            </div>

            {/* RIGHT: Tabbed Deep Analytics (Improve / Spikes vs 3M / Recurring / Investments) */}
            <div className="fv-subcard space-y-3 p-4">
              <div className="flex flex-wrap gap-1.5 border-b border-[var(--fv-border)] pb-2.5 text-[11px]">
                {(
                  [
                    { id: 'improve', label: `Improve (${data.improvements.length})` },
                    { id: 'spikes', label: `vs 3M Avg${spikeCount > 0 ? ` (${spikeCount}↑)` : ''}` },
                    { id: 'recurring', label: `Recurring (${data.recurringCharges.length})` },
                    { id: 'investments', label: 'Investments' },
                  ] as const
                ).map((t) => (
                  <button
                    key={t.id}
                    type="button"
                    onClick={() => setTab(t.id)}
                    style={tab === t.id ? { backgroundColor: 'var(--fv-accent)', color: '#FBF6EF' } : undefined}
                    className={`rounded-md px-2.5 py-1 font-medium transition ${
                      tab === t.id ? '' : 'bg-[var(--fv-surface)] text-[var(--fv-ink-secondary)] hover:text-[var(--fv-ink)]'
                    }`}
                  >
                    {t.label}
                  </button>
                ))}
              </div>

              {tab === 'improve' && (
                <div className="max-h-72 space-y-2 overflow-y-auto pr-1">
                  {data.improvements.map((imp, i) => (
                    <div key={i} className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2.5 text-[12px]">
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-semibold text-[var(--fv-ink)]">{imp.title}</span>
                        <span
                          className="rounded px-1.5 py-0.5 text-[9.5px] uppercase tracking-wider"
                          style={{
                            backgroundColor: imp.priority === 'high' ? 'var(--fv-danger-soft)' : imp.priority === 'medium' ? 'var(--fv-gold-soft)' : 'var(--fv-accent-soft)',
                            color: imp.priority === 'high' ? 'var(--fv-danger)' : imp.priority === 'medium' ? 'var(--fv-gold)' : 'var(--fv-accent)',
                          }}
                        >
                          {imp.priority}
                        </span>
                      </div>
                      <p className="mt-1 text-[11.5px] text-[var(--fv-ink-secondary)]">{imp.detail}</p>
                    </div>
                  ))}
                </div>
              )}

              {tab === 'spikes' && (
                <div className="max-h-72 overflow-y-auto">
                  {data.categoryDeltas.length === 0 ? (
                    <p className="py-4 text-[12px] text-[var(--fv-ink-muted)]">No categorized debits for {data.monthKey}.</p>
                  ) : (
                    <table className="w-full text-left text-[11.5px] tabular-nums">
                      <thead className="sticky top-0 bg-[var(--fv-elevated)] text-[10px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
                        <tr>
                          <th className="px-2 py-1.5">Category</th>
                          <th className="px-2 py-1.5 text-right">Now</th>
                          <th className="px-2 py-1.5 text-right">3M Avg</th>
                          <th className="px-2 py-1.5 text-right">Delta</th>
                        </tr>
                      </thead>
                      <tbody className="divide-y divide-[var(--fv-border)]/70">
                        {data.categoryDeltas.map((c) => (
                          <tr key={c.category}>
                            <td className="px-2 py-2 font-medium text-[var(--fv-ink)]">{c.category}</td>
                            <td className="px-2 py-2 text-right">{formatINR(c.amount)}</td>
                            <td className="px-2 py-2 text-right text-[var(--fv-ink-muted)]">{c.avg3m > 0 ? formatINR(c.avg3m) : '—'}</td>
                            <td className="px-2 py-2 text-right">
                              {c.deltaPct == null ? (
                                <span className="text-[var(--fv-ink-muted)]">—</span>
                              ) : (
                                <span
                                  style={{
                                    color: c.status === 'SPIKE' ? 'var(--fv-danger)' : c.status === 'SAVED' ? 'var(--fv-profit)' : 'var(--fv-ink-secondary)',
                                  }}
                                  className="inline-flex items-center gap-0.5 font-semibold"
                                >
                                  {c.deltaPct > 0 ? <ArrowUpRight className="h-3 w-3" /> : <ArrowDownRight className="h-3 w-3" />}
                                  {c.deltaPct > 0 ? '+' : ''}{c.deltaPct}%
                                </span>
                              )}
                            </td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  )}
                </div>
              )}

              {tab === 'recurring' && (
                <div className="max-h-72 space-y-2 overflow-y-auto pr-1">
                  {data.recurringCharges.length === 0 ? (
                    <p className="py-4 text-[12px] text-[var(--fv-ink-muted)]">No recurring subscriptions or repeated charges detected over the last 4 months.</p>
                  ) : (
                    data.recurringCharges.map((r, i) => (
                      <div key={`${r.merchant}_${i}`} className="flex items-center justify-between gap-2 rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2 text-[12px]">
                        <div className="min-w-0">
                          <div className="flex items-center gap-1.5 font-medium text-[var(--fv-ink)]">
                            <Repeat className="h-3 w-3 shrink-0 text-[var(--fv-gold)]" />
                            <span className="truncate">{r.merchant}</span>
                          </div>
                          <div className="text-[10.5px] text-[var(--fv-ink-muted)]">
                            {r.category} · seen in {r.monthsSeen} months{r.steadySubscription ? ' · steady charge' : ''}
                          </div>
                        </div>
                        <div className="shrink-0 text-right tabular-nums">
                          <div className="font-semibold text-[var(--fv-ink)]">{formatINR(r.avgAmount)}/mo</div>
                          <div className="text-[10.5px] text-[var(--fv-gold)]">{formatCompactINR(r.annualized)}/yr</div>
                        </div>
                      </div>
                    ))
                  )}
                </div>
              )}

              {tab === 'investments' && (
                <div className="space-y-3 text-[12px]">
                  <div className="grid grid-cols-3 gap-2 tabular-nums">
                    <div className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] p-2.5">
                      <div className="text-[10px] uppercase text-[var(--fv-ink-muted)]">Invested</div>
                      <div className="mt-0.5 font-semibold text-[var(--fv-gold)]">{formatINR(data.investmentStats.currentInvested)}</div>
                    </div>
                    <div className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] p-2.5">
                      <div className="text-[10px] uppercase text-[var(--fv-ink-muted)]">Target Gap</div>
                      <div className="mt-0.5 font-semibold text-[var(--fv-ink)]">{formatINR(data.investmentStats.gap)}</div>
                    </div>
                    <div className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] p-2.5">
                      <div className="text-[10px] uppercase text-[var(--fv-ink-muted)]">6M Streak</div>
                      <div className="mt-0.5 font-semibold text-[var(--fv-ink)]">
                        {data.investmentStats.monthsInvested6m} / {data.investmentStats.activeMonths6m} mo
                      </div>
                    </div>
                  </div>
                  {data.investmentStats.breakdown.length === 0 ? (
                    <div className="flex items-center gap-2 rounded-lg border border-dashed border-[var(--fv-border-strong)] p-3 text-[11.5px] text-[var(--fv-ink-muted)]">
                      <AlertTriangle className="h-3.5 w-3.5 text-[var(--fv-gold)]" />
                      No investment debits detected in {data.monthKey}. Run the Rules Pass or AI Categorizer below to detect MF/RD/FD/Gold transfers.
                    </div>
                  ) : (
                    <div className="space-y-1.5 tabular-nums">
                      {data.investmentStats.breakdown.map((b) => (
                        <div key={b.category} className="flex items-center justify-between rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2">
                          <span className="font-medium text-[var(--fv-ink)]">{b.category} <span className="text-[10.5px] text-[var(--fv-ink-muted)]">({b.txnCount})</span></span>
                          <span className="font-semibold text-[var(--fv-gold)]">{formatINR(b.amount)}</span>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              )}
            </div>
          </div>

          {/* Local Ollama Coach Notes (shown after running AI Coach) */}
          {(data.aiNotes.length > 0 || data.aiActionPlan.length > 0) && (
            <div className="fv-subcard space-y-2.5 border-[rgba(216,177,104,0.3)] p-4">
              <div className="flex items-center justify-between text-[11px]">
                <span className="font-semibold uppercase tracking-[0.07em] text-[var(--fv-gold)]">
                  AI Coach Notes ({data.provider})
                </span>
                {data.aiAnalyzedAt && (
                  <span className="text-[var(--fv-ink-muted)]">
                    {new Date(data.aiAnalyzedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
                  </span>
                )}
              </div>
              {data.aiNotes.length > 0 && (
                <ul className="list-disc space-y-1 pl-4 text-[12px] text-[var(--fv-ink-secondary)]">
                  {data.aiNotes.map((n, i) => <li key={i}>{n}</li>)}
                </ul>
              )}
              {data.aiActionPlan.length > 0 && (
                <div className="grid grid-cols-1 gap-2 pt-1 md:grid-cols-2">
                  {data.aiActionPlan.map((a, i) => (
                    <div key={i} className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2 text-[11.5px]">
                      <div className="flex items-center justify-between gap-2 font-semibold text-[var(--fv-ink)]">
                        <span>{a.title}</span>
                        {a.impact && <span className="text-[10.5px] text-[var(--fv-gold)]">{a.impact}</span>}
                      </div>
                      <p className="mt-0.5 text-[var(--fv-ink-secondary)]">{a.detail}</p>
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}

          {/* Inline Spend Coach Q&A Bar */}
          <div className="border-t border-[var(--fv-border)] pt-3">
            <div className="flex flex-wrap gap-1.5">
              {['Where should I cut down?', 'Explain my investments', 'Check recurring charges', 'How can I improve my budget?'].map((p) => (
                <button key={p} type="button" disabled={asking} onClick={() => void askCoach(p)} className="fv-btn-secondary px-2.5 py-1 text-[11px]">
                  {p}
                </button>
              ))}
            </div>
            <form
              onSubmit={(e) => {
                e.preventDefault();
                void askCoach();
              }}
              className="mt-2.5 flex items-center gap-2"
            >
              <input
                type="text"
                value={question}
                onChange={(e) => setQuestion(e.target.value)}
                placeholder="Ask your budget coach about spends, cuts, investments, or savings…"
                className="fv-input flex-1 px-3 py-2 text-[12.5px]"
              />
              <button type="submit" disabled={asking || !question.trim()} className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px]">
                {asking ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
                Ask
              </button>
            </form>
            {reply && (
              <div className="fv-subcard mt-2.5 p-3">
                <div className="mb-1 flex items-center justify-between text-[10.5px] text-[var(--fv-ink-muted)]">
                  <span className="font-semibold text-[var(--fv-gold)]">{reply.provider}</span>
                  <button type="button" onClick={() => setReply(null)} className="hover:text-[var(--fv-ink)]">Dismiss</button>
                </div>
                <pre className="whitespace-pre-wrap font-sans text-[12px] leading-relaxed text-[var(--fv-ink)]">{reply.answer}</pre>
              </div>
            )}
          </div>
        </>
      )}
    </section>
  );
}

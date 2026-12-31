import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertTriangle,
  CalendarClock,
  CheckCircle2,
  CreditCard,
  Loader2,
  PiggyBank,
  RefreshCw,
  Send,
  ShieldCheck,
  Sparkles,
  Square,
  TrendingUp,
  Undo2,
  Wrench,
  X,
} from 'lucide-react';
import { api, formatINR } from '../api/client';
import { GoldSummary, Holding, HoldingReviewPrompt, NavSection, PortfolioSummary } from '../types/finance';

interface PortfolioAiPanelProps {
  holdings: Holding[];
  summary: PortfolioSummary | null;
  goldSummary?: GoldSummary | null;
  onNavigate?: (section: NavSection) => void;
  onReviewAnomaly?: (anomaly: { code: string; title: string; targetSection?: string }) => void;
  onChanged?: () => void;
}

interface BgInsights {
  status: 'IDLE' | 'RUNNING' | 'COMPLETED' | 'STOPPED' | 'FAILED';
  progressPct: number;
  currentStep: string;
  provider?: string | null;
  ollamaAvailable: boolean;
  detectedModel?: string | null;
  isStale: boolean;
  summaryText?: string | null;
  suggestions: Array<{ title: string; detail: string; priority: 'high' | 'medium' | 'low'; source?: string }>;
  anomalies: Array<{ code: string; severity: 'high' | 'medium' | 'low'; title: string; detail: string; targetSection?: string }>;
  dismissedItems?: Array<{ itemKey: string; itemKind: 'ANOMALY' | 'SUGGESTION'; title: string; createdAt?: string | null }>;
  proposedFixes: Array<{ id: string; kind: string; title: string; detail: string; merchant?: string; category?: string }>;
  errorMessage?: string | null;
  analyzedAt?: string | null;
  updatedAt?: string | null;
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
  return { label: `FY ${y}-${String(y + 1).slice(-2)}` };
}

export function PortfolioAiPanel({ holdings, summary, goldSummary, onNavigate, onReviewAnomaly, onChanged }: PortfolioAiPanelProps) {
  const [question, setQuestion] = useState('');
  const [asking, setAsking] = useState(false);
  const [briefing, setBriefing] = useState<{ answer: string; provider: string; grounded: boolean; undoToken?: string | null } | null>(null);
  const [bg, setBg] = useState<BgInsights | null>(null);
  const [stopping, setStopping] = useState(false);
  const [elapsedSec, setElapsedSec] = useState(0);
  const [applyingId, setApplyingId] = useState<string | null>(null);
  const [dismissBusyKey, setDismissBusyKey] = useState<string | null>(null);
  const [showResolved, setShowResolved] = useState(false);
  const [fixNotice, setFixNotice] = useState<string | null>(null);
  const [reviewPrompts, setReviewPrompts] = useState<HoldingReviewPrompt[]>([]);
  const [activePrompt, setActivePrompt] = useState<HoldingReviewPrompt | null>(null);
  const [promptCurVal, setPromptCurVal] = useState('');
  const [promptInvVal, setPromptInvVal] = useState('');
  const [promptRate, setPromptRate] = useState('');
  const [promptMaturity, setPromptMaturity] = useState('');
  const [promptSaving, setPromptSaving] = useState(false);
  const [promptErr, setPromptErr] = useState<string | null>(null);
  const runStartMsRef = useRef<number | null>(null);
  const prevBgStatusRef = useRef<string | null>(null);

  const loadPrompts = useCallback(async () => {
    try {
      const list = await api.getHoldingReviewPrompts();
      setReviewPrompts(Array.isArray(list) ? list : []);
    } catch {
      setReviewPrompts([]);
    }
  }, []);

  const openPromptPopup = (p: HoldingReviewPrompt) => {
    setActivePrompt(p);
    setPromptCurVal(String(p.currentValue ?? ''));
    setPromptInvVal(String(p.investedValue ?? ''));
    setPromptRate(p.interestRate != null ? String(p.interestRate) : '');
    setPromptMaturity(p.maturityDate ?? '');
    setPromptErr(null);
  };

  const submitPrompt = async (action: 'KEEP_PREVIOUS' | 'APPLY_MAIL' | 'SAVE') => {
    if (!activePrompt) return;
    setPromptSaving(true);
    setPromptErr(null);
    try {
      const payload: {
        action: 'KEEP_PREVIOUS' | 'APPLY_MAIL' | 'SAVE';
        currentValue?: number | null;
        investedValue?: number | null;
        interestRate?: number | null;
        maturityDate?: string | null;
      } = { action };
      if (action === 'SAVE') {
        if (activePrompt.missingFields.includes('currentValue') || promptCurVal.trim() !== '') {
          const n = Number(promptCurVal);
          if (!Number.isFinite(n) || n < 0) throw new Error('Enter a valid current value.');
          payload.currentValue = n;
        }
        if (activePrompt.missingFields.includes('investedValue')) {
          const n = Number(promptInvVal);
          if (!Number.isFinite(n) || n < 0) throw new Error('Enter a valid invested amount.');
          payload.investedValue = n;
        }
        if (activePrompt.missingFields.includes('interestRate') || promptRate.trim() !== '') {
          if (promptRate.trim() !== '') {
            const r = Number(promptRate);
            if (!Number.isFinite(r) || r <= 0 || r > 100) throw new Error('Enter an interest rate between 0 and 100%.');
            payload.interestRate = r;
          }
        }
        if (activePrompt.missingFields.includes('maturityDate') || promptMaturity.trim() !== '') {
          if (promptMaturity.trim() !== '') payload.maturityDate = promptMaturity.trim();
        }
      }
      await api.resolveHoldingReview(activePrompt.holdingId, payload);
      setFixNotice(
        action === 'APPLY_MAIL'
          ? `Confirmed mail value for ${activePrompt.name}.`
          : action === 'KEEP_PREVIOUS'
            ? `Kept previous value for ${activePrompt.name}.`
            : `Updated ${activePrompt.name}.`
      );
      setActivePrompt(null);
      await loadPrompts();
      await loadBg();
      onChanged?.();
    } catch (ex) {
      setPromptErr(ex instanceof Error ? ex.message : 'Unable to save update.');
    } finally {
      setPromptSaving(false);
    }
  };

  const loadBg = useCallback(async () => {
    try {
      const data = await api.getPortfolioInsights();
      const prevStatus = prevBgStatusRef.current;
      prevBgStatusRef.current = data.status;
      setBg(data);
      if (data.status !== 'RUNNING') {
        runStartMsRef.current = null;
        setElapsedSec(0);
        setStopping(false);
        if (prevStatus === 'RUNNING') {
          onChanged?.();
        }
      } else if (runStartMsRef.current == null) {
        runStartMsRef.current = Date.now();
      }
      return data;
    } catch {
      return null;
    }
  }, [onChanged]);

  const startBgAudit = useCallback(async () => {
    try {
      setStopping(false);
      runStartMsRef.current = Date.now();
      setElapsedSec(0);
      await api.runPortfolioInsights();
      await loadBg();
    } catch {
      runStartMsRef.current = null;
    }
  }, [loadBg]);

  const stopBgAudit = useCallback(async () => {
    setStopping(true);
    try {
      await api.stopPortfolioInsights();
      await loadBg();
    } catch {
      setStopping(false);
    }
  }, [loadBg]);

  // Load persisted intelligence on mount and refresh live anomaly counts when holdings/loans change.
  // Analysis itself runs strictly after Mail Sync completes or when the user clicks "Analyze Portfolio".
  useEffect(() => {
    if (prevBgStatusRef.current === 'RUNNING') return;
    void loadBg();
    void loadPrompts();
  }, [loadBg, loadPrompts, holdings.length, summary?.loansNeedingReview, summary?.totalLiabilities]);

  // Live poll and elapsed timer while background local AI audit is RUNNING
  useEffect(() => {
    if (bg?.status !== 'RUNNING') return;
    if (runStartMsRef.current == null) {
      runStartMsRef.current = Date.now();
    }
    const timer = window.setInterval(() => {
      loadBg();
      if (runStartMsRef.current != null) {
        setElapsedSec(Math.max(0, Math.floor((Date.now() - runStartMsRef.current) / 1000)));
      }
    }, 650);
    return () => window.clearInterval(timer);
  }, [bg?.status, loadBg]);

  const metrics = useMemo(() => {
    const bank = holdings.filter((h) => h.assetType === 'BANK').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const fd = holdings.filter((h) => h.assetType === 'FD').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const rd = holdings.filter((h) => h.assetType === 'RD').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const stocks = holdings.filter((h) => h.assetType === 'STOCK').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const mf = holdings.filter((h) => h.assetType === 'MF').reduce((s, h) => s + Number(h.currentValue || 0), 0);
    const gold = Number(goldSummary?.currentValue ?? 0);
    // Keep Gold separate from Portfolio allocation totals; AI still references goldSummary separately.
    const total = bank + fd + rd + stocks + mf;

    const mailCount = holdings.filter((h) => h.source !== 'MANUAL').length;
    const manualCount = holdings.filter((h) => h.source === 'MANUAL').length;
    const equity = stocks + mf;
    const fixedIncome = fd + rd;
    const equityPct = total > 0 ? (equity / total) * 100 : 0;
    const liquidPct = total > 0 ? (bank / total) * 100 : 0;
    const fixedPct = total > 0 ? (fixedIncome / total) * 100 : 0;
    const combinedWealth = total + gold;
    const goldPct = combinedWealth > 0 ? (gold / combinedWealth) * 100 : 0;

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
        if (!Number.isNaN(dt.getTime()) && dt >= today && dt <= in30) upcoming30.push(d);
      }
    }
    const weightedYield = ratedDepositTotal > 0 ? weightedSum / ratedDepositTotal : 0;

    const monthlyIncome = Number(summary?.cashflow.monthly_income ?? 0);
    const monthlySpend = Number(summary?.cashflow.monthly_spend ?? 0);
    const netCashflow = monthlyIncome - monthlySpend;
    const savingsRate = monthlyIncome > 0 ? (netCashflow / monthlyIncome) * 100 : 0;
    const runwayMonths = monthlySpend > 0 ? bank / monthlySpend : 0;
    const ccLimit = Number(summary?.creditUtilization.total_limit ?? 0);
    const ccDue = Number(summary?.creditUtilization.total_due ?? 0);
    const fyUtil = Number(summary?.creditUtilization.fy_utilization_pct ?? (ccLimit > 0 ? (ccDue / ccLimit) * 100 : 0));

    return {
      bank, fd, rd, stocks, mf, gold, total, mailCount, manualCount,
      equityPct, liquidPct, fixedPct, goldPct, weightedYield, annualInterest,
      missingRateCount, upcoming30, monthlyIncome, monthlySpend, netCashflow,
      savingsRate, runwayMonths, fyUtil, ccDue, ccLimit, fy: getIndianFyRange(),
    };
  }, [holdings, summary, goldSummary]);

  const insights = useMemo<InsightCard[]>(() => {
    const cards: InsightCard[] = [];
    if (metrics.total <= 0) {
      cards.push({
        id: 'alloc', title: 'Build Your Baseline', metric: 'No holdings yet',
        detail: 'Sync statements from Settings → Mail Sync or add Bank, FD, Stock, MF, or Gold entries manually to unlock live allocation insights.',
        tone: 'neutral', icon: Sparkles,
      });
    } else if (metrics.liquidPct > 45) {
      cards.push({
        id: 'alloc', title: 'High Idle Cash Ratio', metric: `${metrics.liquidPct.toFixed(1)}% liquid`,
        detail: `${formatINR(metrics.bank)} sits in bank accounts. Consider shifting surplus beyond a 6-month reserve into FDs, SIPs, or Gold.`,
        tone: 'warn', icon: PiggyBank,
      });
    } else if (metrics.equityPct > 65) {
      cards.push({
        id: 'alloc', title: 'Growth-Heavy Allocation', metric: `${metrics.equityPct.toFixed(1)}% equity`,
        detail: `Equities lead (${formatINR(metrics.stocks + metrics.mf)}). Keep ${metrics.runwayMonths > 0 ? `${metrics.runwayMonths.toFixed(1)} mo` : '6 mo'} liquid runway in Bank/FD.`,
        tone: 'gold', icon: TrendingUp,
      });
    } else {
      cards.push({
        id: 'alloc', title: 'Balanced Asset Mix',
        metric: `${metrics.equityPct.toFixed(0)}E · ${metrics.fixedPct.toFixed(0)}F · ${metrics.liquidPct.toFixed(0)}L`,
        detail: metrics.gold > 0
          ? `Portfolio mix across Equity, Fixed Income & Cash. Gold (${formatINR(metrics.gold)}) tracked separately.`
          : 'Spread across Equity, Fixed Income, and Liquid Cash keeps volatility balanced.',
        tone: 'accent', icon: ShieldCheck,
      });
    }

    if (metrics.upcoming30.length > 0) {
      const sum = metrics.upcoming30.reduce((s, d) => s + Number(d.currentValue || 0), 0);
      cards.push({
        id: 'maturities', title: 'Upcoming Renewals (30d)', metric: `${metrics.upcoming30.length} · ${formatINR(sum)}`,
        detail: `Compare renewal rates before auto-rollover. Current weighted yield: ${metrics.weightedYield.toFixed(2)}% p.a.`,
        tone: 'warn', icon: CalendarClock,
      });
    } else {
      cards.push({
        id: 'maturities', title: `Fixed Income (${metrics.fy.label})`,
        metric: metrics.annualInterest > 0 ? `${formatINR(metrics.annualInterest)} / yr` : 'No rated deposits',
        detail: metrics.missingRateCount > 0
          ? `${metrics.missingRateCount} FD/RD entry missing interest rate. Edit inline to project yield accurately.`
          : metrics.weightedYield > 0
            ? `Weighted yield is ${metrics.weightedYield.toFixed(2)}% p.a. No renewals due in next 30 days.`
            : 'Add FD or RD entries (or sync bank statements) to track renewal timelines and yield.',
        tone: metrics.missingRateCount > 0 ? 'warn' : 'neutral', icon: CalendarClock,
      });
    }

    if (metrics.monthlyIncome > 0 || metrics.monthlySpend > 0) {
      const positive = metrics.netCashflow >= 0;
      cards.push({
        id: 'cashflow', title: 'Cashflow Velocity', metric: `${positive ? '+' : ''}${formatINR(metrics.netCashflow)}`,
        detail: positive
          ? `${metrics.savingsRate.toFixed(1)}% savings rate from synced mail (${formatINR(metrics.monthlyIncome)} in, ${formatINR(metrics.monthlySpend)} out).`
          : `Outflow exceeded inflow by ${formatINR(Math.abs(metrics.netCashflow))} this period.`,
        tone: positive ? 'accent' : 'danger', icon: positive ? CheckCircle2 : AlertTriangle,
        actionLabel: 'Trends', actionSection: 'trends',
      });
    } else {
      cards.push({
        id: 'cashflow', title: 'Mail Cashflow Feed', metric: `${metrics.mailCount} synced · ${metrics.manualCount} manual`,
        detail: 'Connect MailCraft in the sidebar or import bank/card PDFs to populate monthly cashflow, savings rate, and card cycles.',
        tone: 'neutral', icon: CheckCircle2,
      });
    }

    if (metrics.ccLimit > 0 || metrics.ccDue > 0) {
      const high = metrics.fyUtil >= 30;
      cards.push({
        id: 'credit', title: 'Credit Health', metric: `${metrics.fyUtil.toFixed(1)}% utilized`,
        detail: high
          ? `Above 30% guideline. Paying down ${formatINR(Math.max(0, metrics.ccDue - metrics.ccLimit * 0.3))} helps credit score.`
          : `Healthy utilization (${formatINR(metrics.ccDue)} due across ${formatINR(metrics.ccLimit)} limit).`,
        tone: high ? 'danger' : 'accent', icon: CreditCard,
      });
    } else {
      cards.push({
        id: 'gold', title: 'Precious Metals Hedge', metric: `${metrics.goldPct.toFixed(1)}% Gold`,
        detail: metrics.gold > 0
          ? `Tracked separately from Portfolio net worth: ${formatINR(metrics.gold)} (${Number(goldSummary?.netWeightGrams ?? 0).toLocaleString('en-IN', { maximumFractionDigits: 3 })} g).`
          : 'Track gold receipts in Gold Inventory for live mark-to-market hedge sizing.',
        tone: 'gold', icon: Sparkles, actionLabel: 'Gold Desk', actionSection: 'gold',
      });
    }
    return cards;
  }, [metrics, goldSummary]);

  const looksLikeUpdate = (text: string) => {
    const lower = text.toLowerCase();
    return (
      /\b(update|set|change|edit|modify|make|adjust|mark|put|bump|correct|fix|raise|lower|reset)\b/.test(lower) &&
      /\d/.test(lower) &&
      /\b(balance|bal|target|basis|invested|interest|rate|roi|maturity|fd|rd|bank|savings|stock|mf|mutual)\b/.test(lower)
    );
  };

  const askAdvisor = async (promptText?: string) => {
    const q = (promptText ?? question).trim() || 'Give me a concise portfolio briefing and top 3 actionable suggestions.';
    setAsking(true);
    try {
      if (!promptText && looksLikeUpdate(q)) {
        const res = await api.runHoldingAiCommand(q, { previewOnly: false });
        const lines = res.changes.map((c) => `• ${c.assetType} · ${c.institution} — ${c.name}: ${c.summary}`);
        const answer = [res.summary, ...lines].join('\n');
        setBriefing({
          answer,
          provider: res.engine === 'fast-rules' ? `fast-rules (${res.elapsedMs}ms · 0 tokens)` : `${res.engine} (${res.elapsedMs}ms)`,
          grounded: res.applied,
          undoToken: res.undoToken ?? null,
        });
        setQuestion('');
        if (res.applied) onChanged?.();
        return;
      }
      const res = await api.askAgent(q);
      setBriefing({ answer: res.answer, provider: res.provider, grounded: res.grounded, undoToken: null });
      if (!promptText) setQuestion('');
    } catch {
      setBriefing({ answer: 'Unable to reach local advisor right now. Check background audit insights above.', provider: 'deterministic-local', grounded: false });
    } finally {
      setAsking(false);
    }
  };

  const handleApplyFix = async (fix: BgInsights['proposedFixes'][number]) => {
    setApplyingId(fix.id);
    try {
      const res = await api.applyPortfolioFix(fix);
      setFixNotice(`Applied: ${fix.title}${res.transactionsUpdated != null ? ` (${res.transactionsUpdated} txns updated)` : ''}`);
      window.setTimeout(() => setFixNotice(null), 4000);
      await loadBg();
    } catch (e) {
      setFixNotice(e instanceof Error ? e.message : 'Could not apply fix.');
    } finally {
      setApplyingId(null);
    }
  };

  const handleDismiss = async (itemKind: 'ANOMALY' | 'SUGGESTION', itemKey: string, title: string) => {
    setDismissBusyKey(itemKey);
    try {
      const next = await api.dismissPortfolioInsight({ itemKind, itemKey, title });
      setBg(next as unknown as BgInsights);
      setFixNotice(`Marked as known / resolved: "${title}"`);
      window.setTimeout(() => setFixNotice(null), 3500);
    } catch (e) {
      setFixNotice(e instanceof Error ? e.message : 'Could not mark item resolved.');
    } finally {
      setDismissBusyKey(null);
    }
  };

  const handleRestore = async (itemKey?: string) => {
    setDismissBusyKey(itemKey || '__ALL__');
    try {
      const next = await api.restorePortfolioInsight(itemKey);
      setBg(next as unknown as BgInsights);
    } catch {
      // ignore
    } finally {
      setDismissBusyKey(null);
    }
  };

  const toneStyles: Record<InsightCard['tone'], { bg: string; color: string; border: string }> = {
    accent: { bg: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', border: 'rgba(179, 55, 86, 0.30)' },
    gold: { bg: 'var(--fv-gold-soft)', color: 'var(--fv-gold)', border: 'rgba(198, 156, 78, 0.28)' },
    warn: { bg: 'var(--fv-warn-soft)', color: 'var(--fv-warn)', border: 'rgba(211, 163, 84, 0.28)' },
    danger: { bg: 'var(--fv-danger-soft)', color: 'var(--fv-danger)', border: 'rgba(201, 100, 91, 0.28)' },
    neutral: { bg: 'var(--fv-elevated)', color: 'var(--fv-ink-secondary)', border: 'var(--fv-border)' },
  };

  const running = bg?.status === 'RUNNING';
  const stopped = bg?.status === 'STOPPED';
  const displayedPct = running
    ? (bg.progressPct === 20 ? Math.min(92, 20 + Math.floor(elapsedSec * 0.6)) : bg.progressPct)
    : bg?.progressPct ?? 0;

  // Live-filter stale persisted anomalies against current holdings so resolved items disappear immediately
  const liveAnomalies = useMemo(() => {
    const todayIso = new Date().toISOString().slice(0, 10);
    const hasMissingRate = holdings.some(
      (h) => (h.assetType === 'FD' || h.assetType === 'RD') && (!h.interestRate || Number(h.interestRate) <= 0)
    );
    const hasMatured = holdings.some(
      (h) => (h.assetType === 'FD' || h.assetType === 'RD') && Boolean(h.maturityDate) && String(h.maturityDate) < todayIso
    );
    const hasZeroBasis = holdings.some((h) => Number(h.currentValue || 0) <= 0 || Number(h.investedValue || 0) <= 0);
    const hasGoldRate = Boolean(goldSummary?.ratesSnapshot?.available);

    return (bg?.anomalies ?? []).filter((a) => {
      if (a.code === 'MISSING_RATE') return hasMissingRate;
      if (a.code === 'OUTDATED_MATURITY') return hasMatured;
      if (a.code === 'INCOMPLETE_BASIS') return hasZeroBasis;
      if (a.code === 'GOLD_RATE_MISSING') return !hasGoldRate;
      return true;
    });
  }, [bg?.anomalies, holdings, goldSummary]);

  const badgeText = running
    ? `Analyzing ${displayedPct}%…`
    : stopped
      ? 'Stopped — click to re-run'
      : bg?.isStale
        ? 'Outdated — ready to refresh'
        : bg?.ollamaAvailable
          ? `Local AI · ${bg.detectedModel}`
          : 'Baseline Engine';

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
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-[14px] font-semibold text-[var(--fv-ink)]">Portfolio Intelligence</h2>
              <span
                className="rounded-full px-2 py-0.5 text-[10.5px] font-semibold"
                style={{
                  backgroundColor: stopped
                    ? 'var(--fv-danger-soft)'
                    : running || bg?.isStale
                      ? 'var(--fv-gold-soft)'
                      : 'var(--fv-accent-soft)',
                  color: stopped
                    ? 'var(--fv-danger)'
                    : running || bg?.isStale
                      ? 'var(--fv-gold)'
                      : 'var(--fv-accent)',
                }}
              >
                {badgeText}
              </span>
            </div>
            <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
              Instant deterministic math baseline refined by local Ollama (never mutates balances without approval).
            </p>
          </div>
        </div>
        <div className="flex items-center gap-2">
          {running && (
            <button
              type="button"
              onClick={stopBgAudit}
              disabled={stopping}
              style={{
                backgroundColor: 'var(--fv-danger-soft)',
                borderColor: 'color-mix(in srgb, var(--fv-danger) 45%, transparent)',
                color: 'var(--fv-danger)',
              }}
              className="inline-flex items-center gap-1.5 rounded-lg border px-3 py-1.5 text-[12px] font-semibold transition hover:brightness-110 disabled:opacity-50"
            >
              {stopping ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Square className="h-3 w-3 fill-current" />}
              {stopping ? 'Stopping…' : 'Stop'}
            </button>
          )}
          <button
            type="button"
            onClick={startBgAudit}
            disabled={running}
            className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            {running ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
            {running ? `Analyzing ${displayedPct}%` : 'Analyze Portfolio'}
          </button>
        </div>
      </div>

      {/* Live progress bar during AI analysis */}
      {running && (
        <div className="fv-subcard mt-3 p-3">
          <div className="mb-1.5 flex items-center justify-between gap-2 text-[11.5px]">
            <span className="text-[var(--fv-ink-secondary)]">
              {bg.currentStep}
              {elapsedSec > 0 && (
                <span className="ml-2 tabular-nums text-[var(--fv-ink-muted)]">
                  ({elapsedSec >= 60 ? `${Math.floor(elapsedSec / 60)}m ${elapsedSec % 60}s` : `${elapsedSec}s`} elapsed)
                </span>
              )}
            </span>
            <span className="tabular-nums font-semibold text-[var(--fv-accent)]">{displayedPct}%</span>
          </div>
          <div className="h-1.5 w-full overflow-hidden rounded-full bg-[var(--fv-border)]">
            <div
              className="h-full rounded-full bg-[var(--fv-accent)] transition-all duration-300"
              style={{ width: `${Math.max(4, Math.min(100, displayedPct))}%` }}
            />
          </div>
        </div>
      )}

      {stopped && bg?.currentStep && (
        <div
          style={{
            backgroundColor: 'var(--fv-danger-soft)',
            borderColor: 'color-mix(in srgb, var(--fv-danger) 30%, transparent)',
            color: 'var(--fv-danger)',
          }}
          className="mt-3 rounded-xl border px-3 py-2 text-[11.5px]"
        >
          {bg.currentStep}
        </div>
      )}

      {/* Instant Deterministic 4-Card Strip */}
      <div className="mt-4 grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-4">
        {insights.map((card) => {
          const Icon = card.icon;
          const st = toneStyles[card.tone];
          return (
            <div key={card.id} style={{ borderColor: st.border }} className="fv-subcard flex flex-col justify-between gap-2.5 p-3.5">
              <div>
                <div className="flex items-center justify-between gap-2">
                  <span className="text-[10.5px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">{card.title}</span>
                  <span style={{ color: st.color, backgroundColor: st.bg }} className="rounded-md p-1"><Icon className="h-3.5 w-3.5" /></span>
                </div>
                <div style={{ color: card.tone === 'neutral' ? 'var(--fv-ink)' : st.color }} className="tabular-nums mt-1.5 text-[15px] font-semibold">
                  {card.metric}
                </div>
                <p className="mt-1 text-[11.5px] leading-relaxed text-[var(--fv-ink-secondary)]">{card.detail}</p>
              </div>
              {card.actionLabel && card.actionSection && onNavigate && (
                <button type="button" onClick={() => onNavigate(card.actionSection!)} style={{ color: st.color }} className="self-start text-[11.5px] font-semibold hover:underline">
                  Open {card.actionLabel} →
                </button>
              )}
            </div>
          );
        })}
      </div>

      {/* Persisted Background AI Summary, Suggestions & Flagged Outdated/Wrong Data */}
      {bg && (bg.summaryText || liveAnomalies.length > 0 || bg.proposedFixes.length > 0) && (
        <div className="mt-4 grid grid-cols-1 gap-3 lg:grid-cols-2">
          <div className="fv-subcard p-3.5">
            <div className="mb-1.5 flex items-center justify-between text-[11px] text-[var(--fv-ink-muted)]">
              <span className="font-semibold uppercase tracking-[0.06em] text-[var(--fv-accent)]">
                AI Portfolio Brief ({bg.provider || 'baseline'})
              </span>
              {bg.analyzedAt && <span>{new Date(bg.analyzedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}</span>}
            </div>
            {bg.summaryText && <p className="text-[12.5px] leading-relaxed text-[var(--fv-ink)]">{bg.summaryText}</p>}
            {bg.suggestions.length > 0 && (
              <ul className="mt-2.5 space-y-1.5">
                {bg.suggestions.map((s, i) => {
                  const sKey = `SUGGESTION:${s.title.trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 140)}`;
                  return (
                    <li key={i} className="rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2 text-[12px]">
                      <div className="flex items-center justify-between gap-2 font-semibold text-[var(--fv-ink)]">
                        <span className="min-w-0 flex-1">{s.title}</span>
                        <div className="flex shrink-0 items-center gap-1.5">
                          <span className="rounded px-1.5 py-0.5 text-[9.5px] uppercase tracking-wider" style={{
                            backgroundColor: s.priority === 'high' ? 'var(--fv-danger-soft)' : s.priority === 'medium' ? 'var(--fv-gold-soft)' : 'var(--fv-accent-soft)',
                            color: s.priority === 'high' ? 'var(--fv-danger)' : s.priority === 'medium' ? 'var(--fv-gold)' : 'var(--fv-accent)',
                          }}>{s.priority}</span>
                          <button
                            type="button"
                            disabled={dismissBusyKey === sKey}
                            onClick={() => handleDismiss('SUGGESTION', sKey, s.title)}
                            className="rounded px-1.5 py-0.5 text-[10px] font-medium text-[var(--fv-profit)] hover:bg-[var(--fv-profit-soft)] disabled:opacity-50"
                            title="Mark as known / expected so it won't show again"
                          >
                            {dismissBusyKey === sKey ? '…' : 'Mark Known'}
                          </button>
                        </div>
                      </div>
                      <p className="mt-0.5 text-[11.5px] text-[var(--fv-ink-secondary)]">{s.detail}</p>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>

          <div className="fv-subcard p-3.5">
            <div className="mb-1.5 flex items-center justify-between gap-2 text-[11px] text-[var(--fv-ink-muted)]">
              <span className="font-semibold uppercase tracking-[0.06em] text-[var(--fv-gold)]">
                Data Quality &amp; Outdated Items ({liveAnomalies.length})
              </span>
              {(bg.dismissedItems?.length ?? 0) > 0 && (
                <button
                  type="button"
                  onClick={() => setShowResolved((v) => !v)}
                  className="text-[11px] font-medium text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)] hover:underline"
                >
                  {showResolved ? 'Hide resolved' : `Resolved (${bg.dismissedItems?.length})`}
                </button>
              )}
            </div>
            {fixNotice && (
              <div className="mb-2 rounded-lg bg-[var(--fv-profit-soft)] px-2.5 py-1.5 text-[11.5px] text-[var(--fv-profit)]">{fixNotice}</div>
            )}
            {reviewPrompts.length > 0 && (
              <div className="mb-2.5 space-y-2">
                {reviewPrompts.map((p) => (
                  <div
                    key={`${p.holdingId}-${p.kind}`}
                    className="flex items-start justify-between gap-2 rounded-lg border px-3 py-2 text-[12px]"
                    style={{
                      borderColor: p.kind === 'MAIL_VALUE_CHANGED' ? 'var(--fv-danger)' : 'var(--fv-gold)',
                      backgroundColor: p.kind === 'MAIL_VALUE_CHANGED' ? 'var(--fv-danger-soft)' : 'var(--fv-gold-soft)',
                    }}
                  >
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-1.5 font-semibold text-[var(--fv-ink)]">
                        <Sparkles className="h-3.5 w-3.5 shrink-0 text-[var(--fv-gold)]" />
                        <span>{p.title}</span>
                      </div>
                      <div className="mt-0.5 text-[11.5px] text-[var(--fv-ink-secondary)]">{p.question}</div>
                    </div>
                    <button
                      type="button"
                      onClick={() => openPromptPopup(p)}
                      className="fv-btn-primary shrink-0 px-2.5 py-1 text-[11px]"
                    >
                      {p.kind === 'MAIL_VALUE_CHANGED' ? 'Review' : 'Update'}
                    </button>
                  </div>
                ))}
              </div>
            )}
            {liveAnomalies.length === 0 && bg.proposedFixes.length === 0 ? (
              <p className="text-[12px] text-[var(--fv-ink-muted)]">All tracked holdings, maturities, and gold rates look clean and up to date.</p>
            ) : (
              <div className="space-y-2">
                {liveAnomalies.map((a, i) => {
                  const aKey = `ANOMALY:${a.code.toUpperCase()}`;
                  return (
                    <div key={i} className="flex items-start justify-between gap-2 rounded-lg border border-[var(--fv-border)] bg-[var(--fv-surface)] px-3 py-2 text-[12px]">
                      <div className="min-w-0 flex-1">
                        <div className="font-semibold text-[var(--fv-ink)]">{a.title}</div>
                        <div className="text-[11.5px] text-[var(--fv-ink-secondary)]">{a.detail}</div>
                      </div>
                      <div className="flex shrink-0 items-center gap-1">
                        <button
                          type="button"
                          disabled={dismissBusyKey === aKey}
                          onClick={() => handleDismiss('ANOMALY', aKey, a.title)}
                          className="rounded-md px-2 py-0.5 text-[10.5px] font-medium text-[var(--fv-profit)] transition hover:bg-[var(--fv-profit-soft)] disabled:opacity-50"
                          title="Mark as known / resolved"
                        >
                          {dismissBusyKey === aKey ? '…' : 'Mark Known'}
                        </button>
                        {(onReviewAnomaly || (a.targetSection && onNavigate)) && (
                          <button
                            type="button"
                            onClick={() => {
                              const match = reviewPrompts.find(
                                (p) =>
                                  (a.code === 'MAIL_UPDATE_REVIEW' && p.kind === 'MAIL_VALUE_CHANGED') ||
                                  (a.code === 'MISSING_RATE' && p.missingFields.includes('interestRate')) ||
                                  (a.code === 'OUTDATED_MATURITY' && p.kind === 'OUTDATED_MATURITY') ||
                                  (a.code === 'INCOMPLETE_BASIS' && p.missingFields.includes('investedValue'))
                              );
                              if (match) {
                                openPromptPopup(match);
                                return;
                              }
                              if (onReviewAnomaly) onReviewAnomaly(a);
                              else if (a.targetSection && onNavigate) onNavigate(a.targetSection as NavSection);
                            }}
                            className="rounded-md px-2 py-0.5 text-[11px] font-semibold text-[var(--fv-gold)] transition hover:bg-[var(--fv-gold-soft)] hover:underline"
                          >
                            Review
                          </button>
                        )}
                      </div>
                    </div>
                  );
                })}
                {bg.proposedFixes.map((fix) => (
                  <div key={fix.id} className="flex items-center justify-between gap-2 rounded-lg border border-[var(--fv-accent)]/30 bg-[var(--fv-accent-soft)]/40 px-3 py-2 text-[12px]">
                    <div>
                      <div className="flex items-center gap-1.5 font-semibold text-[var(--fv-ink)]"><Wrench className="h-3.5 w-3.5 text-[var(--fv-accent)]" /> {fix.title}</div>
                      <div className="text-[11px] text-[var(--fv-ink-secondary)]">{fix.detail}</div>
                    </div>
                    <button
                      type="button"
                      disabled={applyingId === fix.id}
                      onClick={() => handleApplyFix(fix)}
                      className="fv-btn-primary shrink-0 px-2.5 py-1 text-[11px]"
                    >
                      {applyingId === fix.id ? 'Applying…' : 'Apply Fix'}
                    </button>
                  </div>
                ))}
              </div>
            )}
            {showResolved && (bg.dismissedItems?.length ?? 0) > 0 && (
              <div className="mt-2.5 space-y-1.5 border-t border-[var(--fv-border)] pt-2">
                <div className="flex items-center justify-between text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
                  <span>Marked Known / Resolved</span>
                  <button
                    type="button"
                    onClick={() => handleRestore()}
                    className="text-[var(--fv-gold)] hover:underline"
                  >
                    Restore all
                  </button>
                </div>
                {bg.dismissedItems!.map((d) => (
                  <div key={d.itemKey} className="flex items-center justify-between gap-2 rounded-md bg-[var(--fv-elevated)] px-2.5 py-1.5 text-[11px]">
                    <span className="truncate text-[var(--fv-ink-secondary)]">{d.title}</span>
                    <button
                      type="button"
                      disabled={dismissBusyKey === d.itemKey}
                      onClick={() => handleRestore(d.itemKey)}
                      className="shrink-0 text-[var(--fv-gold)] hover:underline"
                    >
                      Restore
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Inline Question Bar */}
      <div className="mt-4 border-t border-[var(--fv-border)] pt-4">
        <div className="flex flex-wrap items-center gap-2">
          {['Analyze my allocation', 'Where is excess cash?', 'Upcoming FD renewals', 'Credit utilization check'].map((p) => (
            <button key={p} type="button" onClick={() => askAdvisor(p)} disabled={asking} className="fv-btn-secondary px-2.5 py-1 text-[11px]">
              {p}
            </button>
          ))}
        </div>
        <form onSubmit={(e) => { e.preventDefault(); askAdvisor(); }} className="mt-2.5 flex items-center gap-2">
          <input
            type="text"
            value={question}
            onChange={(e) => setQuestion(e.target.value)}
            placeholder="Ask your local portfolio advisor (auto-uses Ollama when running)…"
            className="fv-input flex-1 px-3 py-2 text-[12.5px]"
          />
          <button type="submit" disabled={asking || !question.trim()} className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px]">
            {asking ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Send className="h-3.5 w-3.5" />}
            Ask
          </button>
        </form>
        {briefing && (
          <div className="fv-subcard mt-3 p-3.5">
            <div className="mb-1.5 flex items-center justify-between gap-2 text-[11px] text-[var(--fv-ink-muted)]">
              <span className="font-semibold text-[var(--fv-accent)]">{briefing.provider}</span>
              <div className="flex items-center gap-2">
                {briefing.undoToken && (
                  <button
                    type="button"
                    onClick={async () => {
                      try {
                        const r = await api.undoHoldingAiCommand(briefing.undoToken!);
                        setBriefing({ answer: r.summary, provider: 'undo', grounded: true, undoToken: null });
                        onChanged?.();
                      } catch {
                        // ignore
                      }
                    }}
                    className="inline-flex items-center gap-1 font-semibold text-[var(--fv-gold)] hover:underline"
                  >
                    <Undo2 className="h-3 w-3" /> Undo
                  </button>
                )}
                <button type="button" onClick={() => setBriefing(null)} className="hover:text-[var(--fv-ink)]">Dismiss</button>
              </div>
            </div>
            <pre className="whitespace-pre-wrap font-sans text-[12.5px] leading-relaxed text-[var(--fv-ink)]">{briefing.answer}</pre>
          </div>
        )}
      </div>

      {/* Smart Intelligence Pop-up Modal — inline updates directly from Portfolio main screen */}
      {activePrompt && (
        <div
          className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
          onClick={(e) => {
            if (e.target === e.currentTarget && !promptSaving) setActivePrompt(null);
          }}
        >
          <div className="fv-card animate-modal-pop w-full max-w-md space-y-4 p-5 shadow-2xl">
            <div className="flex items-start justify-between gap-3">
              <div>
                <div className="inline-flex items-center gap-1.5 text-[10.5px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-gold)]">
                  <Sparkles className="h-3.5 w-3.5" />
                  Portfolio Intelligence
                </div>
                <h3 className="mt-0.5 text-[15.5px] font-semibold text-[var(--fv-ink)]">
                  {activePrompt.institution} · {activePrompt.name}
                </h3>
                <p className="mt-1 text-[12px] text-[var(--fv-ink-secondary)]">{activePrompt.question}</p>
              </div>
              <button
                type="button"
                disabled={promptSaving}
                onClick={() => setActivePrompt(null)}
                className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
                aria-label="Close popup"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            {activePrompt.kind === 'MAIL_VALUE_CHANGED' && (
              <div className="grid grid-cols-2 gap-2.5 text-[12px]">
                <button
                  type="button"
                  disabled={promptSaving}
                  onClick={() => void submitPrompt('KEEP_PREVIOUS')}
                  className="fv-subcard flex flex-col items-start gap-0.5 border border-[var(--fv-border-strong)] p-3 text-left transition hover:border-[var(--fv-profit)]"
                >
                  <span className="text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">Keep Manual</span>
                  <span className="tabular-nums text-[15px] font-semibold text-[var(--fv-ink)]">
                    {formatINR(activePrompt.previousValue ?? activePrompt.currentValue)}
                  </span>
                </button>
                <button
                  type="button"
                  disabled={promptSaving}
                  onClick={() => void submitPrompt('APPLY_MAIL')}
                  className="fv-subcard flex flex-col items-start gap-0.5 border border-[var(--fv-gold)]/50 p-3 text-left transition hover:border-[var(--fv-gold)]"
                >
                  <span className="text-[10.5px] uppercase tracking-wider text-[var(--fv-gold)]">
                    Use Mail {activePrompt.periodYm ? `(${activePrompt.periodYm})` : ''}
                  </span>
                  <span className="tabular-nums text-[15px] font-semibold text-[var(--fv-gold)]">
                    {formatINR(activePrompt.mailValue ?? activePrompt.currentValue)}
                  </span>
                </button>
              </div>
            )}

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              {(activePrompt.missingFields.includes('currentValue') || activePrompt.kind === 'MAIL_VALUE_CHANGED') && (
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Current Value (₹)
                  <input
                    type="number"
                    step="0.01"
                    value={promptCurVal}
                    onChange={(e) => setPromptCurVal(e.target.value)}
                    className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
              )}
              {activePrompt.missingFields.includes('investedValue') && (
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Invested Amount (₹)
                  <input
                    type="number"
                    step="0.01"
                    value={promptInvVal}
                    onChange={(e) => setPromptInvVal(e.target.value)}
                    className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
              )}
              {activePrompt.missingFields.includes('interestRate') && (
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Interest Rate (% p.a.)
                  <input
                    type="number"
                    step="0.01"
                    placeholder="e.g. 7.00"
                    value={promptRate}
                    onChange={(e) => setPromptRate(e.target.value)}
                    className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
              )}
              {activePrompt.missingFields.includes('maturityDate') && (
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Maturity Date
                  <input
                    type="date"
                    value={promptMaturity}
                    onChange={(e) => setPromptMaturity(e.target.value)}
                    className="fv-input mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
              )}
            </div>

            {promptErr && <div className="text-[12px] text-[var(--fv-danger)]">{promptErr}</div>}

            <div className="flex justify-end gap-2 pt-1">
              <button
                type="button"
                disabled={promptSaving}
                onClick={() => setActivePrompt(null)}
                className="fv-btn-secondary px-3.5 py-1.5 text-[12px]"
              >
                Later
              </button>
              <button
                type="button"
                disabled={promptSaving}
                onClick={() => void submitPrompt('SAVE')}
                className="fv-btn-primary inline-flex items-center gap-1.5 px-4 py-1.5 text-[12px]"
              >
                {promptSaving && <Loader2 className="h-3.5 w-3.5 animate-spin" />}
                Save &amp; Update
              </button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}

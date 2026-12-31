import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Loader2,
  Square,
  Terminal,
} from 'lucide-react';
import { api, AuthStatus, setUnauthorizedHandler } from './api/client';
import { AuthGate } from './components/AuthGate';
import { AppUpdateBanner } from './components/AppUpdateCard';
import { ErrorBoundary } from './components/ErrorBoundary';
import { Sidebar } from './components/Sidebar';
import { AgentPage } from './pages/AgentPage';
import { BudgetPage } from './pages/BudgetPage';
import { GoldPage } from './pages/GoldPage';
import { HoldingsPage } from './pages/HoldingsPage';
import { LoansPage } from './pages/LoansPage';
import { PortfolioPage } from './pages/PortfolioPage';
import { ReportsPage } from './pages/ReportsPage';
import { SettingsPage } from './pages/SettingsPage';
import { TrendsPage } from './pages/TrendsPage';
import { VaultPage } from './pages/VaultPage';
import { normalizePalette, ThemePalette } from './theme/palettes';
import {
  AnalysisStatus,
  BudgetSummary,
  DetectedCard,
  GoldSummary,
  Holding,
  NavSection,
  PortfolioSummary,
  SyncJobRow,
  SystemHealth,
  TrendsOverview,
  VaultReadiness,
} from './types/finance';

const SECTION_TITLES: Record<NavSection, string> = {
  portfolio: 'Portfolio',
  holdings: 'Accounts & Holdings',
  budget: 'Budget Tracker',
  gold: 'Gold Inventory',
  loans: 'Loans & EMIs',
  trends: 'Trends & Ledger',
  vault: 'Vault',
  sync: 'Settings / Mail Sync',
  agent: 'Finance Agent',
  reports: 'Reports & Excel',
  settings: 'Settings',
};

const VALID_SECTIONS = new Set<NavSection>([
  'portfolio',
  'holdings',
  'budget',
  'gold',
  'loans',
  'trends',
  'vault',
  'sync',
  'agent',
  'reports',
  'settings',
]);

function readInitialSection(): NavSection {
  try {
    const saved = window.localStorage.getItem('finvault_last_section') as NavSection | null;
    if (saved && VALID_SECTIONS.has(saved)) return saved;
  } catch {
    // ignore
  }
  return 'portfolio';
}

export function App() {
  const [auth, setAuth] = useState<AuthStatus | null>(null);
  const [authLoading, setAuthLoading] = useState(true);
  const [section, setSection] = useState<NavSection>(readInitialSection);
  const [dark, setDark] = useState(() => {
    const saved = window.localStorage.getItem('finvault_theme');
    return saved ? saved === 'dark' : true;
  });
  const [palette, setPalette] = useState<ThemePalette>(() => {
    try {
      return normalizePalette(window.localStorage.getItem('finvault_palette'));
    } catch {
      return 'maroon';
    }
  });

  const [health, setHealth] = useState<SystemHealth | null>(null);
  const [readiness, setReadiness] = useState<VaultReadiness | null>(null);
  const [summary, setSummary] = useState<PortfolioSummary | null>(null);
  const [budgetSummary, setBudgetSummary] = useState<BudgetSummary | null>(null);
  const [goldSummary, setGoldSummary] = useState<GoldSummary | null>(null);
  const [trends, setTrends] = useState<TrendsOverview | null>(null);
  const [holdings, setHoldings] = useState<Holding[]>([]);
  const [cards, setCards] = useState<DetectedCard[]>([]);
  const [syncJobs, setSyncJobs] = useState<SyncJobRow[]>([]);
  const [analysisStatus, setAnalysisStatus] = useState<AnalysisStatus | null>(null);
  const [showLogs, setShowLogs] = useState(false);
  const [backendError, setBackendError] = useState<string | null>(null);
  const [trendsIntent, setTrendsIntent] = useState<{
    seq: number;
    category?: string;
    allTime?: boolean;
    scrollToLedger?: boolean;
  } | null>(null);

  const mainRef = useRef<HTMLElement>(null);
  const skipNextScrollTopRef = useRef(false);

  useEffect(() => {
    document.documentElement.classList.toggle('dark', dark);
    window.localStorage.setItem('finvault_theme', dark ? 'dark' : 'light');
    window.finvaultDesktop?.saveAppState?.({ theme: dark ? 'dark' : 'light' });
  }, [dark]);

  useEffect(() => {
    document.documentElement.dataset.palette = palette;
    try {
      window.localStorage.setItem('finvault_palette', palette);
    } catch {
      // ignore
    }
    window.finvaultDesktop?.saveAppState?.({ palette });
  }, [palette]);

  // Resume last section from Desktop app-state.json when available
  useEffect(() => {
    window.finvaultDesktop?.getAppState?.().then((st) => {
      if (st?.lastSection && VALID_SECTIONS.has(st.lastSection as NavSection)) {
        setSection(st.lastSection as NavSection);
      }
      if (st?.theme === 'light' || st?.theme === 'dark') {
        setDark(st.theme === 'dark');
      }
      if (st?.palette) {
        setPalette(normalizePalette(st.palette));
      }
    }).catch(() => {});
  }, []);

  // Persist active section so killing & restarting picks up where the user left off
  useEffect(() => {
    try {
      window.localStorage.setItem('finvault_last_section', section);
    } catch {
      // ignore
    }
    window.finvaultDesktop?.saveAppState?.({ lastSection: section });
  }, [section]);

  useEffect(() => {
    if (skipNextScrollTopRef.current) {
      skipNextScrollTopRef.current = false;
      return;
    }
    mainRef.current?.scrollTo({ top: 0 });
  }, [section]);

  const refreshAll = useCallback(async () => {
    try {
      const [h, r, p, t, list, jobs, aStat, detected, bSum, gSum] = await Promise.all([
        api.getHealth(),
        api.getVaultReadiness().catch(() => null),
        api.getPortfolioSummary(),
        api.getTrendsOverview(),
        api.getHoldings(),
        api.getGmailJobs(),
        api.getAnalysisStatus(),
        api.getDetectedCards(),
        api.getBudgetSummary().catch(() => null),
        api.getGoldSummary().catch(() => null),
      ]);
      setHealth(h);
      setReadiness(r);
      setSummary(p);
      setTrends(t);
      setHoldings(list);
      setSyncJobs(jobs);
      setAnalysisStatus(aStat);
      setCards(detected);
      setBudgetSummary(bSum);
      setGoldSummary(gSum);
      setBackendError(null);
    } catch {
      setBackendError('Unable to reach the server. Please try again.');
    }
  }, []);

  const checkAuth = useCallback(async () => {
    try {
      const st = await api.getAuthStatus();
      const hint = st.email || st.username || '';
      if (hint) {
        window.localStorage.setItem('finvault_last_identifier', hint);
      }
      setAuth(st);
      setBackendError(null);
    } catch {
      setBackendError('Unable to reach the server. Please try again.');
    } finally {
      setAuthLoading(false);
    }
  }, []);

  useEffect(() => {
    checkAuth();
    setUnauthorizedHandler(() => {
      setAuth((prev) => ({
        hasAccount: prev?.hasAccount ?? true,
        authenticated: false,
        username: prev?.username,
        email: prev?.email,
        displayName: prev?.displayName,
        hasPin: prev?.hasPin,
        clientMode: prev?.clientMode,
        preferredMailSource: prev?.preferredMailSource,
      }));
    });
    return () => setUnauthorizedHandler(null);
  }, [checkAuth]);

  const handleLockSession = useCallback(async () => {
    try {
      await api.logout();
    } catch {
      // Ignore if session already expired
    }
    setAuth((prev) => ({
      hasAccount: true,
      authenticated: false,
      username: prev?.username,
      email: prev?.email,
      displayName: prev?.displayName,
      hasPin: prev?.hasPin,
      clientMode: prev?.clientMode,
      preferredMailSource: prev?.preferredMailSource,
    }));
    setHealth(null);
    setReadiness(null);
    setSummary(null);
    setHoldings([]);
    setCards([]);
    setTrends(null);
  }, []);

  const handleAccountDeleted = useCallback(async () => {
    window.localStorage.removeItem('finvault_last_identifier');
    setHealth(null);
    setReadiness(null);
    setSummary(null);
    setBudgetSummary(null);
    setGoldSummary(null);
    setTrends(null);
    setHoldings([]);
    setCards([]);
    setSyncJobs([]);
    setAnalysisStatus(null);
    setShowLogs(false);
    setBackendError(null);
    setSection('portfolio');
    setAuth(null);
    setAuthLoading(true);
    await checkAuth();
  }, [checkAuth]);

  // Only fetch financial data after strict server authentication succeeds
  useEffect(() => {
    if (auth?.authenticated) {
      refreshAll();
    }
  }, [auth?.authenticated, refreshAll]);

  // Idle auto-lock (15 min default from server)
  useEffect(() => {
    if (!auth?.authenticated) return;
    const timeoutMs = (auth.idleTimeoutSeconds ?? 900) * 1000;
    let timer = window.setTimeout(handleLockSession, timeoutMs);
    const reset = () => {
      window.clearTimeout(timer);
      timer = window.setTimeout(handleLockSession, timeoutMs);
    };
    window.addEventListener('mousemove', reset);
    window.addEventListener('keydown', reset);
    window.addEventListener('click', reset);
    return () => {
      window.clearTimeout(timer);
      window.removeEventListener('mousemove', reset);
      window.removeEventListener('keydown', reset);
      window.removeEventListener('click', reset);
    };
  }, [auth?.authenticated, auth?.idleTimeoutSeconds, handleLockSession]);

  const runningSync = syncJobs.find((j) => j.status === 'RUNNING');
  const isAnalyzing = analysisStatus?.status === 'RUNNING';
  const wasSyncRunningRef = useRef(false);
  const wasAnalyzingRef = useRef(false);

  useEffect(() => {
    if (runningSync) {
      wasSyncRunningRef.current = true;
      const timer = window.setInterval(refreshAll, 600);
      return () => window.clearInterval(timer);
    }
    if (wasSyncRunningRef.current) {
      wasSyncRunningRef.current = false;
      void refreshAll();
    }
  }, [runningSync?.id, refreshAll]);

  useEffect(() => {
    if (isAnalyzing) {
      wasAnalyzingRef.current = true;
      const timer = window.setInterval(() => {
        api
          .getAnalysisStatus()
          .then((st) => {
            setAnalysisStatus(st);
            if (st.status !== 'RUNNING') {
              wasAnalyzingRef.current = false;
              void refreshAll();
            }
          })
          .catch(() => {});
      }, 450);
      return () => window.clearInterval(timer);
    }
    if (wasAnalyzingRef.current) {
      wasAnalyzingRef.current = false;
      void refreshAll();
    }
  }, [isAnalyzing, refreshAll]);

  const handleStartAnalysis = async () => {
    if (!readiness?.unlocked || !readiness?.ready) {
      setSection('vault');
      return;
    }
    setShowLogs(true);
    try {
      await api.startAnalysis();
      const st = await api.getAnalysisStatus();
      setAnalysisStatus(st);
    } catch (err) {
      setBackendError(err instanceof Error ? err.message : 'Unable to start analysis');
    }
  };

  const displayName =
    (readiness?.unlocked && readiness?.firstName) || auth?.displayName || auth?.username || 'Account';

  if (authLoading) {
    return (
      <div
        style={{ backgroundColor: 'var(--fv-bg)', color: 'var(--fv-ink-muted)' }}
        className="flex h-screen items-center justify-center text-[13px]"
      >
        <Loader2 className="mr-2 h-4 w-4 animate-spin" /> Loading…
      </div>
    );
  }

  if (!auth?.authenticated) {
    return (
      <div className="relative">
        {backendError && (
          <div
            role="alert"
            style={{
              backgroundColor: 'var(--fv-danger-soft)',
              borderColor: 'var(--fv-danger)',
              color: 'var(--fv-danger)',
            }}
            className="fixed left-1/2 top-4 z-50 w-[min(440px,calc(100%-2rem))] -translate-x-1/2 rounded-xl border px-4 py-2.5 text-center text-[12.5px] shadow-lg"
          >
            {backendError}
          </div>
        )}
        <AuthGate
          status={auth ?? { hasAccount: true, authenticated: false }}
          onAuthenticated={(next) => {
            setAuth(next);
            setBackendError(null);
          }}
        />
      </div>
    );
  }

  return (
    <div
      style={{ backgroundColor: 'var(--fv-bg)', color: 'var(--fv-ink)' }}
      className="flex h-screen overflow-hidden"
    >
      <Sidebar
        active={section}
        onSelect={setSection}
        userName={displayName}
        onSignOut={handleLockSession}
      />

      <main ref={mainRef} className="flex-1 overflow-y-auto px-6 py-5 lg:px-8 lg:py-6">
        <div className="mx-auto max-w-[1220px] space-y-5">
          {/* Minimal Breadcrumb Bar */}
          <div className="flex items-center gap-3 border-b border-[var(--fv-border)] pb-3">
            <span className="text-[12.5px] font-medium text-[var(--fv-ink-muted)]">FinVault</span>
            <span className="text-[var(--fv-border-strong)]">/</span>
            <span className="text-[13px] font-semibold text-[var(--fv-ink)]">{SECTION_TITLES[section]}</span>
            {runningSync && (() => {
              const total = runningSync.total_messages ?? 0;
              const pct = runningSync.progress_pct ?? (total > 0 ? Math.min(100, Math.floor((runningSync.messages_scanned * 100) / total)) : 0);
              return (
                <div className="inline-flex items-center gap-1.5">
                  <button
                    onClick={() => setSection('sync')}
                    style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                    className="inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-[11px] font-medium tabular-nums"
                  >
                    <Loader2 className="h-3 w-3 animate-spin" />
                    Syncing · {total > 0 ? `${runningSync.messages_scanned}/${total} (${pct}%)` : `${runningSync.messages_scanned} (${pct}%)`}
                  </button>
                  <button
                    type="button"
                    onClick={() => void api.stopSyncJob(runningSync.id).then(refreshAll)}
                    className="inline-flex items-center gap-1 rounded-full border border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--fv-danger)]"
                  >
                    <Square className="h-2.5 w-2.5" /> Stop
                  </button>
                </div>
              );
            })()}
            {isAnalyzing && (() => {
              const done = analysisStatus?.processed_files ?? 0;
              const total = analysisStatus?.total_files ?? 0;
              const pct = analysisStatus?.progress_pct ?? (total > 0 ? Math.min(100, Math.floor((done * 100) / total)) : 0);
              return (
                <div className="inline-flex items-center gap-1.5">
                  <span
                    style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
                    className="inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 text-[11px] font-medium tabular-nums"
                  >
                    <Loader2 className="h-3 w-3 animate-spin" />
                    Unlocking · {total > 0 ? `${done}/${total} (${pct}%)` : `${pct}%`}
                  </span>
                  <button
                    type="button"
                    onClick={() => void api.stopAnalysis().then(refreshAll)}
                    className="inline-flex items-center gap-1 rounded-full border border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] px-2 py-0.5 text-[10.5px] font-medium text-[var(--fv-danger)]"
                  >
                    <Square className="h-2.5 w-2.5" /> Stop
                  </button>
                </div>
              );
            })()}
          </div>

          {/* Live Analysis Status & Logs Panel (only visible when running or triggered) */}
          <AppUpdateBanner />
          {(showLogs || isAnalyzing) && analysisStatus && analysisStatus.status !== 'IDLE' && (() => {
            const done = analysisStatus.processed_files ?? 0;
            const total = analysisStatus.total_files ?? 0;
            const pct = analysisStatus.status === 'COMPLETED'
              ? 100
              : (analysisStatus.progress_pct ?? (total > 0 ? Math.min(100, Math.floor((done * 100) / total)) : 0));
            return (
              <div className="fv-card space-y-2.5 p-4 text-xs">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 font-semibold text-[var(--fv-accent)]">
                    {isAnalyzing ? <Loader2 className="h-4 w-4 animate-spin" /> : <Terminal className="h-4 w-4" />}
                    <span>
                      Analysis ({analysisStatus.status}): {analysisStatus.current_step}
                    </span>
                  </div>
                  <div className="flex items-center gap-3 text-[11px] text-[var(--fv-ink-muted)] tabular-nums">
                    <span>Progress: <strong className="text-[var(--fv-accent)]">{pct}%</strong></span>
                    <span>Processed: <strong className="text-[var(--fv-ink)]">{done}/{total}</strong></span>
                    <span>Unlocked: <strong style={{ color: 'var(--fv-profit)' }}>{analysisStatus.newly_unlocked ?? 0}</strong></span>
                    <span>Locked: <strong style={{ color: 'var(--fv-warn)' }}>{analysisStatus.still_locked ?? 0}</strong></span>
                    <span>Txns: <strong style={{ color: 'var(--fv-gold)' }}>{analysisStatus.txns_inserted ?? 0}</strong></span>
                    {isAnalyzing ? (
                      <button
                        type="button"
                        onClick={() => void api.stopAnalysis().then(refreshAll)}
                        className="inline-flex items-center gap-1 rounded-md border border-[var(--fv-danger)]/40 bg-[var(--fv-danger-soft)] px-2 py-0.5 font-medium text-[var(--fv-danger)]"
                      >
                        <Square className="h-2.5 w-2.5" /> Stop
                      </button>
                    ) : (
                      <button onClick={() => setShowLogs(false)} className="hover:text-[var(--fv-ink)]">
                        Hide
                      </button>
                    )}
                  </div>
                </div>
                <div className="h-2 w-full overflow-hidden rounded-full" style={{ backgroundColor: 'var(--fv-elevated)' }}>
                  <div
                    className="h-full rounded-full transition-[width] duration-150"
                    style={{ width: `${Math.max(0, Math.min(100, pct))}%`, backgroundColor: 'var(--fv-accent)' }}
                  />
                </div>
                <pre
                  style={{ backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink-secondary)' }}
                  className="max-h-36 overflow-y-auto rounded-lg p-3 font-mono text-[11px] leading-relaxed"
                >
                  {analysisStatus.logs_text || 'Waiting for logs…'}
                </pre>
              </div>
            );
          })()}

          {backendError && (
            <div
              style={{
                backgroundColor: 'var(--fv-danger-soft)',
                borderColor: 'var(--fv-danger)',
                color: 'var(--fv-danger)',
              }}
              className="rounded-xl border px-4 py-3 text-[13px]"
            >
              {backendError}
            </div>
          )}

          {section === 'portfolio' && (
            <PortfolioPage
              summary={summary}
              holdings={holdings}
              cards={cards}
              budgetSummary={budgetSummary}
              goldSummary={goldSummary}
              onNavigate={setSection}
              onOpenTrends={(intent) => {
                skipNextScrollTopRef.current = Boolean(intent.scrollToLedger);
                setTrendsIntent({ seq: Date.now(), ...intent });
                setSection('trends');
              }}
              onChanged={refreshAll}
            />
          )}
          {section === 'holdings' && <HoldingsPage holdings={holdings} onChanged={refreshAll} />}
          {section === 'budget' && <BudgetPage onChanged={refreshAll} />}
          {section === 'gold' && (
            <ErrorBoundary scope="Gold Inventory">
              <GoldPage
                user={auth}
                defaultOwner={readiness?.unlocked ? readiness.fullName || readiness.firstName : auth?.displayName}
                onNavigate={setSection}
              />
            </ErrorBoundary>
          )}
          {section === 'loans' && (
            <ErrorBoundary scope="Loans & EMIs">
              <LoansPage onChanged={refreshAll} />
            </ErrorBoundary>
          )}
          {section === 'trends' && (
            <TrendsPage
              trends={trends}
              initialIntent={trendsIntent}
              onNavigate={setSection}
            />
          )}
          {section === 'vault' && (
            <VaultPage
              vaultInitialized={health?.components.vault.initialized ?? false}
              vaultUnlocked={health?.components.vault.unlocked ?? false}
              readiness={readiness}
              cards={cards}
              onDataChanged={refreshAll}
            />
          )}
          {section === 'agent' && <AgentPage />}
          {section === 'reports' && <ReportsPage onDataChanged={refreshAll} />}
          {(section === 'settings' || section === 'sync') && (
            <SettingsPage
              dark={dark}
              palette={palette}
              hasPin={Boolean(auth?.hasPin)}
              initialTab={section === 'sync' ? 'mail-sync' : 'general'}
              syncJobs={syncJobs}
              userEmail={auth?.email}
              preferredMailSource={auth?.preferredMailSource}
              onToggleTheme={() => setDark((d) => !d)}
              onSelectPalette={setPalette}
              onPinUpdated={(hasPin: boolean) => setAuth((prev) => (prev ? { ...prev, hasPin } : prev))}
              onLockdown={handleLockSession}
              onAccountDeleted={handleAccountDeleted}
              onJobsChanged={refreshAll}
              onStartAnalysis={handleStartAnalysis}
            />
          )}
        </div>
      </main>
    </div>
  );
}

export default App;

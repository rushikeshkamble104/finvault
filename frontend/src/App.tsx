import { useCallback, useEffect, useRef, useState } from 'react';
import { FileText, Loader2, Lock, Play, RefreshCw, Terminal, Unlock, UserCircle2 } from 'lucide-react';
import { api } from './api/client';
import { LockedFilesModal } from './components/LockedFilesModal';
import { Sidebar } from './components/Sidebar';
import { SyncVaultModal } from './components/SyncVaultModal';
import { VaultBanner } from './components/VaultBanner';
import { VaultProfileModal } from './components/VaultProfileModal';
import { AgentPage } from './pages/AgentPage';
import { HoldingsPage } from './pages/HoldingsPage';
import { PortfolioPage } from './pages/PortfolioPage';
import { TrendsPage } from './pages/TrendsPage';
import {
  AnalysisStatus,
  DetectedCard,
  DocumentSummary,
  Holding,
  NavSection,
  PortfolioSummary,
  SyncJobRow,
  SystemHealth,
  TrendsOverview,
  VaultPendingRequest,
  VaultReadiness,
} from './types/finance';

export function App() {
  const [section, setSection] = useState<NavSection>('portfolio');
  const [dark, setDark] = useState(true);
  const [syncModalOpen, setSyncModalOpen] = useState(false);
  const [syncModalTab, setSyncModalTab] = useState<'gmail' | 'files' | 'pii' | 'import'>('gmail');
  const [profileModalOpen, setProfileModalOpen] = useState(false);
  const [autoRunAfterProfile, setAutoRunAfterProfile] = useState(false);
  const [beginnerPromptDismissed, setBeginnerPromptDismissed] = useState(false);
  const [isFirstRunPrompt, setIsFirstRunPrompt] = useState(false);
  const [lockedModalOpen, setLockedModalOpen] = useState(false);
  const [pendingVaultReq, setPendingVaultReq] = useState<VaultPendingRequest | null>(null);

  const [health, setHealth] = useState<SystemHealth | null>(null);
  const [readiness, setReadiness] = useState<VaultReadiness | null>(null);
  const [summary, setSummary] = useState<PortfolioSummary | null>(null);
  const [trends, setTrends] = useState<TrendsOverview | null>(null);
  const [holdings, setHoldings] = useState<Holding[]>([]);
  const [cards, setCards] = useState<DetectedCard[]>([]);
  const [docSummary, setDocSummary] = useState<DocumentSummary | null>(null);
  const [syncJobs, setSyncJobs] = useState<SyncJobRow[]>([]);
  const [analysisStatus, setAnalysisStatus] = useState<AnalysisStatus | null>(null);
  const [showLogs, setShowLogs] = useState(false);
  const [backendError, setBackendError] = useState<string | null>(null);

  const mainRef = useRef<HTMLElement>(null);
  const prevAnalysisStatusRef = useRef<string | undefined>(undefined);

  useEffect(() => {
    document.documentElement.classList.toggle('dark', dark);
  }, [dark]);

  useEffect(() => {
    mainRef.current?.scrollTo({ top: 0 });
  }, [section]);

  const refreshAll = useCallback(async () => {
    try {
      const [h, r, p, t, list, dSum, jobs, aStat, detected] = await Promise.all([
        api.getHealth(),
        api.getVaultReadiness().catch(() => null),
        api.getPortfolioSummary(),
        api.getTrendsOverview(),
        api.getHoldings(),
        api.getDocumentSummary(),
        api.getGmailJobs(),
        api.getAnalysisStatus(),
        api.getDetectedCards(),
      ]);
      setHealth(h);
      setReadiness(r);
      setSummary(p);
      setTrends(t);
      setHoldings(list);
      setDocSummary(dSum);
      setSyncJobs(jobs);
      setAnalysisStatus(aStat);
      setCards(detected);
      setBackendError(null);
    } catch {
      setBackendError('Backend API (http://127.0.0.1:8085) is not reachable yet. Start PostgreSQL + Spring Boot to load live data.');
    }
  }, []);

  useEffect(() => {
    refreshAll();
  }, [refreshAll]);

  // First-time user check: only auto-open Vault setup wizard if user is brand new (vault uninitialized or no name saved yet)
  useEffect(() => {
    if (!health || beginnerPromptDismissed || profileModalOpen || syncModalOpen || lockedModalOpen) {
      return;
    }
    const isFirstTimeUser =
      !health.components.vault.initialized ||
      (health.components.vault.unlocked && readiness !== null && !readiness.hasName);
    if (isFirstTimeUser) {
      setIsFirstRunPrompt(true);
      setProfileModalOpen(true);
    }
  }, [health, readiness, beginnerPromptDismissed, profileModalOpen, syncModalOpen, lockedModalOpen]);

  const runningSync = syncJobs.find((j) => j.status === 'RUNNING');
  const isAnalyzing = analysisStatus?.status === 'RUNNING';

  useEffect(() => {
    if (!runningSync) return;
    const timer = window.setInterval(refreshAll, 2000);
    return () => window.clearInterval(timer);
  }, [runningSync?.id, refreshAll]);

  useEffect(() => {
    if (!isAnalyzing) return;
    const timer = window.setInterval(() => {
      api
        .getAnalysisStatus()
        .then((st) => {
          setAnalysisStatus(st);
          if (st.status !== 'RUNNING') {
            refreshAll();
            if (prevAnalysisStatusRef.current === 'RUNNING' && (st.still_locked ?? 0) > 0) {
              setLockedModalOpen(true);
            }
          }
          prevAnalysisStatusRef.current = st.status;
        })
        .catch(() => {});
    }, 750);
    return () => window.clearInterval(timer);
  }, [isAnalyzing, refreshAll]);

  const runAnalysisNow = async () => {
    setShowLogs(true);
    prevAnalysisStatusRef.current = 'RUNNING';
    try {
      await api.startAnalysis();
      const st = await api.getAnalysisStatus();
      setAnalysisStatus(st);
    } catch (err) {
      setBackendError(err instanceof Error ? err.message : 'Unable to start analysis');
    }
  };

  const handleStartAnalysis = async () => {
    if (!readiness?.unlocked || !readiness?.ready) {
      setAutoRunAfterProfile(true);
      setProfileModalOpen(true);
      return;
    }
    await runAnalysisNow();
  };

  const openModal = (tab: 'gmail' | 'files' | 'pii' | 'import') => {
    setSyncModalTab(tab);
    setSyncModalOpen(true);
  };

  const totalFiles = docSummary?.totals.total ?? 0;
  const unlockedFiles = docSummary?.totals.parsed ?? 0;
  const lockedFiles = docSummary?.totals.needs_password ?? 0;

  return (
    <div className="flex h-screen overflow-hidden bg-slate-50 text-slate-900 dark:bg-slate-950 dark:text-slate-100">
      <Sidebar
        active={section}
        onSelect={setSection}
        dark={dark}
        onToggleTheme={() => setDark((d) => !d)}
      />
      <main ref={mainRef} className="flex-1 overflow-y-auto p-6 lg:p-8">
        <div className="mx-auto max-w-6xl space-y-5">
          {/* Top Action & File Counts Bar */}
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-slate-200 bg-white p-3.5 dark:border-slate-800 dark:bg-slate-900">
            <div className="flex flex-wrap items-center gap-2 text-xs">
              <button
                onClick={() => openModal('files')}
                className="inline-flex items-center gap-1.5 rounded-lg bg-slate-100 px-3 py-1.5 font-medium text-slate-700 hover:bg-slate-200 dark:bg-slate-800 dark:text-slate-200"
              >
                <FileText className="h-3.5 w-3.5 text-slate-400" />
                Total Files: <strong>{totalFiles}</strong>
              </button>
              <button
                onClick={() => openModal('files')}
                className="inline-flex items-center gap-1.5 rounded-lg bg-emerald-500/15 px-3 py-1.5 font-medium text-emerald-600 hover:bg-emerald-500/25 dark:text-emerald-400"
              >
                <Unlock className="h-3.5 w-3.5" />
                Unlocked: <strong>{unlockedFiles}</strong>
              </button>
              <button
                onClick={() => setLockedModalOpen(true)}
                className="inline-flex items-center gap-1.5 rounded-lg bg-amber-500/15 px-3 py-1.5 font-medium text-amber-700 hover:bg-amber-500/25 dark:text-amber-400"
              >
                <Lock className="h-3.5 w-3.5" />
                Locked: <strong>{lockedFiles}</strong>
              </button>
              {runningSync && (
                <span className="inline-flex items-center gap-1.5 rounded-lg bg-sky-500/15 px-2.5 py-1.5 text-sky-500">
                  <Loader2 className="h-3.5 w-3.5 animate-spin" />
                  Gmail Sync: {runningSync.pdfs_saved} PDFs
                </span>
              )}
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <button
                onClick={() => {
                  setAutoRunAfterProfile(false);
                  setProfileModalOpen(true);
                }}
                className="rounded-lg border border-slate-300 bg-white px-3.5 py-2 text-xs font-medium transition-colors hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-900 dark:hover:bg-slate-800"
              >
                Vault
              </button>
              <button
                onClick={() => openModal('gmail')}
                className="inline-flex items-center gap-2 rounded-lg border border-slate-300 bg-white px-3.5 py-2 text-xs font-medium transition-colors hover:bg-slate-100 dark:border-slate-700 dark:bg-slate-900 dark:hover:bg-slate-800"
              >
                <RefreshCw className={`h-3.5 w-3.5 text-emerald-500 ${runningSync ? 'animate-spin' : ''}`} />
                Gmail Sync
              </button>
              <button
                onClick={handleStartAnalysis}
                disabled={isAnalyzing}
                className="inline-flex items-center gap-2 rounded-lg bg-indigo-600 px-3.5 py-2 text-xs font-medium text-white transition-colors hover:bg-indigo-700 disabled:opacity-50"
              >
                {isAnalyzing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Play className="h-3.5 w-3.5" />}
                {isAnalyzing ? 'Analyzing...' : 'Start Analysis'}
              </button>
              <button
                onClick={() => {
                  setAutoRunAfterProfile(false);
                  setProfileModalOpen(true);
                }}
                title="Open Profile & Vault"
                className="inline-flex items-center gap-2 rounded-full border border-slate-300 bg-slate-100/80 py-1.5 pl-2 pr-3 text-xs font-medium text-slate-800 transition-colors hover:bg-slate-200 dark:border-slate-700 dark:bg-slate-800/80 dark:text-slate-100 dark:hover:bg-slate-800"
              >
                <UserCircle2 className="h-4 w-4 text-emerald-500" />
                <span>{readiness?.unlocked && readiness?.firstName ? readiness.firstName : 'Profile'}</span>
              </button>
            </div>
          </div>

          {/* Live Analysis Status & Logs Panel */}
          {(showLogs || isAnalyzing) && analysisStatus && analysisStatus.status !== 'IDLE' && (
            <div className="rounded-xl border border-indigo-500/30 bg-slate-900 p-4 text-xs text-slate-200 shadow-lg">
              <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2 font-semibold text-indigo-300">
                  {isAnalyzing ? <Loader2 className="h-4 w-4 animate-spin" /> : <Terminal className="h-4 w-4" />}
                  <span>
                    Analysis ({analysisStatus.status}): {analysisStatus.current_step}
                  </span>
                </div>
                <div className="flex items-center gap-3 text-[11px] text-slate-400">
                  <span>Processed: <strong className="text-white">{analysisStatus.processed_files ?? 0}/{analysisStatus.total_files ?? 0}</strong></span>
                  <span>Unlocked: <strong className="text-emerald-400">{analysisStatus.newly_unlocked ?? 0}</strong></span>
                  <span>Locked: <strong className="text-amber-400">{analysisStatus.still_locked ?? 0}</strong></span>
                  <span>Txns: <strong className="text-sky-400">{analysisStatus.txns_inserted ?? 0}</strong></span>
                  {!isAnalyzing && (
                    <button onClick={() => setShowLogs(false)} className="text-slate-400 hover:text-white">
                      Hide
                    </button>
                  )}
                </div>
              </div>
              <pre className="max-h-40 overflow-y-auto rounded-lg bg-slate-950 p-3 font-mono text-[11px] leading-relaxed text-emerald-300">
                {analysisStatus.logs_text || 'Waiting for logs...'}
              </pre>
            </div>
          )}

          {backendError && (
            <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-4 py-3 text-sm text-rose-700 dark:text-rose-300">
              {backendError}
            </div>
          )}

          {health && (
            <VaultBanner
              initialized={health.components.vault.initialized}
              unlocked={health.components.vault.unlocked}
              onRefresh={refreshAll}
            />
          )}

          {section === 'portfolio' && <PortfolioPage summary={summary} cards={cards} />}
          {section === 'holdings' && <HoldingsPage holdings={holdings} onChanged={refreshAll} />}
          {section === 'trends' && <TrendsPage trends={trends} />}
          {section === 'agent' && <AgentPage />}
        </div>
      </main>

      <SyncVaultModal
        open={syncModalOpen}
        initialTab={syncModalTab}
        vaultUnlocked={health?.components.vault.unlocked ?? false}
        onClose={() => setSyncModalOpen(false)}
        onDataChanged={refreshAll}
        onStartAnalysis={handleStartAnalysis}
      />

      <VaultProfileModal
        open={profileModalOpen}
        vaultInitialized={health?.components.vault.initialized ?? false}
        vaultUnlocked={health?.components.vault.unlocked ?? false}
        autoRunAnalysisAfterSave={autoRunAfterProfile}
        isFirstRunPrompt={isFirstRunPrompt}
        initialPendingRequest={pendingVaultReq}
        onSkipForNow={() => {
          setBeginnerPromptDismissed(true);
          setIsFirstRunPrompt(false);
          setProfileModalOpen(false);
          setPendingVaultReq(null);
        }}
        onClose={() => {
          setBeginnerPromptDismissed(true);
          setIsFirstRunPrompt(false);
          setProfileModalOpen(false);
          setAutoRunAfterProfile(false);
          setPendingVaultReq(null);
        }}
        onDataChanged={refreshAll}
        onProceedAnalysis={runAnalysisNow}
      />

      <LockedFilesModal
        open={lockedModalOpen}
        vaultUnlocked={health?.components.vault.unlocked ?? false}
        onClose={() => setLockedModalOpen(false)}
        onUnlockedOne={refreshAll}
        onOpenVaultForPending={(req) => {
          setPendingVaultReq(req);
          setIsFirstRunPrompt(false);
          setProfileModalOpen(true);
        }}
      />
    </div>
  );
}

export default App;

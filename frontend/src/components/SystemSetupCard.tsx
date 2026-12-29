import { useCallback, useEffect, useState } from 'react';
import {
  CheckCircle2,
  Cpu,
  Download,
  ExternalLink,
  Loader2,
  Power,
  RefreshCw,
  Wrench,
} from 'lucide-react';
import { api, RequirementsReport } from '../api/client';

const GITHUB_SETUP_URL =
  'https://github.com/rushikeshkamble104/finvault/blob/feature/mailcraft-integration/docs/SETUP.md';

export function SystemSetupCard() {
  const isDesktop = Boolean(window.finvaultDesktop?.checkRequirements);
  const [report, setReport] = useState<RequirementsReport | null>(null);
  const [ollamaOk, setOllamaOk] = useState<boolean | null>(null);
  const [launchAtLogin, setLaunchAtLogin] = useState(false);
  const [loading, setLoading] = useState(false);
  const [installingId, setInstallingId] = useState<string | null>(null);
  const [installLog, setInstallLog] = useState('');
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true);
    setError(null);
    try {
      if (isDesktop) {
        const [reqReport, appState] = await Promise.all([
          window.finvaultDesktop!.checkRequirements!(),
          window.finvaultDesktop?.getAppState?.() ?? Promise.resolve(null),
        ]);
        if (reqReport) setReport(reqReport);
        if (appState) setLaunchAtLogin(Boolean(appState.launchAtLogin));
      } else {
        const h = await api.getHealth().catch(() => null);
        setOllamaOk(h?.components?.ollama?.status === 'UP');
      }
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Unable to check system requirements');
    } finally {
      setLoading(false);
    }
  }, [isDesktop]);

  useEffect(() => {
    load();
  }, [load]);

  useEffect(() => {
    const off = window.finvaultDesktop?.onSetupLog?.((chunk) => {
      setInstallLog((prev) => `${prev}${chunk}`);
    });
    return () => {
      off?.();
    };
  }, []);

  const openDocs = (url: string) => {
    if (window.finvaultDesktop?.openExternalDocs) {
      window.finvaultDesktop.openExternalDocs(url);
    } else {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  };

  const handleInstall = async (id: string) => {
    if (!window.finvaultDesktop?.installRequirement) return;
    setInstallingId(id);
    setInstallLog('');
    setError(null);
    try {
      const res = await window.finvaultDesktop.installRequirement(id);
      if (!res.ok && !res.cancelled && res.error) {
        setError(res.error);
      }
      await load();
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Install failed');
    } finally {
      setInstallingId(null);
    }
  };

  const handleToggleLogin = async () => {
    if (!window.finvaultDesktop?.setLaunchAtLogin) return;
    const next = !launchAtLogin;
    setLaunchAtLogin(next);
    await window.finvaultDesktop.setLaunchAtLogin(next);
  };

  return (
    <div className="fv-card space-y-4 p-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <div className="flex items-center gap-2 text-[14.5px] font-semibold">
            <Wrench className="h-4 w-4 text-[var(--fv-gold)]" /> System Setup, Local AI &amp; Startup
          </div>
          <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
            {isDesktop
              ? 'FinVault resumes your last page and window size automatically. Check or install optional tools like Ollama AI anytime.'
              : 'Resumes your last page automatically across reloads. Open the GitHub Setup Guide for desktop app installation.'}
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            type="button"
            onClick={() => openDocs(report?.setupDocUrl || GITHUB_SETUP_URL)}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <ExternalLink className="h-3.5 w-3.5" /> GitHub Setup Guide
          </button>
          <button
            type="button"
            onClick={load}
            disabled={loading}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-2.5 py-1.5 text-[12px]"
            aria-label="Re-check requirements"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
          </button>
        </div>
      </div>

      {error && (
        <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-500">
          {error}
        </div>
      )}

      {isDesktop && (
        <div className="fv-subcard flex items-center justify-between gap-3 px-4 py-3 text-[12.5px]">
          <div className="flex items-center gap-2.5">
            <Power className="h-4 w-4 text-[var(--fv-accent)]" />
            <div>
              <div className="font-semibold text-[var(--fv-ink)]">Launch FinVault at Login</div>
              <div className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Automatically start FinVault when you sign in to macOS or Windows.
              </div>
            </div>
          </div>
          <button
            type="button"
            role="switch"
            aria-checked={launchAtLogin}
            aria-label="Launch FinVault at Login"
            onClick={handleToggleLogin}
            style={{
              backgroundColor: launchAtLogin ? 'var(--fv-accent)' : 'var(--fv-elevated)',
              borderColor: launchAtLogin ? 'var(--fv-accent)' : 'var(--fv-border-strong)',
            }}
            className="relative inline-flex h-6 w-11 shrink-0 cursor-pointer items-center rounded-full border transition-colors"
          >
            <span
              className={`inline-block h-4 w-4 transform rounded-full bg-[#fff8f2] shadow transition-transform ${
                launchAtLogin ? 'translate-x-5' : 'translate-x-1'
              }`}
            />
          </button>
        </div>
      )}

      {report ? (
        <div className="space-y-2">
          {report.items.map((item) => (
            <div key={item.id} className="fv-subcard flex flex-wrap items-center justify-between gap-3 px-3.5 py-2.5 text-[12px]">
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2 font-semibold text-[var(--fv-ink)]">
                  <span>{item.name}</span>
                  <span
                    style={
                      item.installed
                        ? { backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }
                        : item.required
                          ? { backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)' }
                          : { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
                    }
                    className="rounded-full px-2 py-0.5 text-[10px] font-semibold"
                  >
                    {item.installed ? 'Ready' : item.required ? 'Required' : 'Optional'}
                  </span>
                </div>
                <div className="mt-0.5 text-[11.5px] text-[var(--fv-ink-muted)]">{item.detail}</div>
                {!item.installed && item.manualSteps && (
                  <div className="mt-0.5 text-[11px] text-[var(--fv-ink-secondary)]">{item.manualSteps}</div>
                )}
              </div>
              {!item.installed && (
                <div className="flex items-center gap-1.5">
                  {item.installable && (
                    <button
                      type="button"
                      disabled={installingId !== null}
                      onClick={() => handleInstall(item.id)}
                      className="fv-btn-gold inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                    >
                      {installingId === item.id ? (
                        <Loader2 className="h-3 w-3 animate-spin" />
                      ) : (
                        <Download className="h-3 w-3" />
                      )}
                      {installingId === item.id ? 'Installing…' : 'Install'}
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={() => openDocs(item.docUrl || report.setupDocUrl)}
                    className="fv-btn-secondary px-2.5 py-1 text-[11px]"
                  >
                    Guide
                  </button>
                </div>
              )}
            </div>
          ))}
          {installLog && (
            <pre
              style={{ backgroundColor: '#0d0509', color: '#e8d5cd' }}
              className="max-h-40 overflow-auto rounded-xl border border-[var(--fv-border)] p-3 font-mono text-[11px] whitespace-pre-wrap"
            >
              {installLog}
            </pre>
          )}
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2 text-[12px]">
          <div className="fv-subcard flex items-center gap-2.5 px-3.5 py-2.5">
            <CheckCircle2 className="h-4 w-4 shrink-0 text-[var(--fv-profit)]" />
            <div>
              <div className="font-semibold">Resume Last Page</div>
              <div className="text-[11px] text-[var(--fv-ink-muted)]">Active — restarts reopen your previous tab</div>
            </div>
          </div>
          <div className="fv-subcard flex items-center gap-2.5 px-3.5 py-2.5">
            <Cpu className="h-4 w-4 shrink-0 text-[var(--fv-gold)]" />
            <div>
              <div className="font-semibold">Local AI (Ollama)</div>
              <div className="text-[11px] text-[var(--fv-ink-muted)]">
                {ollamaOk === null ? 'Checking…' : ollamaOk ? 'Connected on 127.0.0.1:11434' : 'Optional — install from ollama.com'}
              </div>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

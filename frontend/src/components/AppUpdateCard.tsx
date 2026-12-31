import { useEffect, useState } from 'react';
import { ArrowDownCircle, CheckCircle2, ChevronDown, ChevronUp, ExternalLink, KeyRound, Loader2, RefreshCw, X } from 'lucide-react';
import type { DesktopUpdateState } from '../api/client';

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(0)} KB`;
  return `${bytes} B`;
}

function useDesktopUpdates() {
  const bridge = window.finvaultDesktop;
  const available = Boolean(bridge?.checkForUpdates);
  const [state, setState] = useState<DesktopUpdateState | null>(null);

  useEffect(() => {
    if (!available || !bridge) return undefined;
    let active = true;
    bridge.getUpdateState?.().then((initial) => {
      if (active && initial) setState(initial);
    }).catch(() => {});
    const unsubscribe = bridge.onUpdateStatus?.((next) => {
      if (active && next) setState(next);
    });
    return () => {
      active = false;
      unsubscribe?.();
    };
  }, [available, bridge]);

  const check = async () => {
    const next = await bridge?.checkForUpdates?.();
    if (next) setState(next);
  };

  const install = async () => {
    const next = await bridge?.installUpdate?.();
    if (next) setState(next);
  };

  const toggleAuto = async (enabled: boolean) => {
    const next = await bridge?.setAutoUpdateEnabled?.(enabled);
    if (next) setState(next);
  };

  const saveToken = async (token: string) => {
    const next = await bridge?.setUpdateToken?.(token);
    if (next) setState(next);
  };

  const openReleases = () => {
    bridge?.openReleasePage?.();
  };

  return { available, state, check, install, toggleAuto, saveToken, openReleases };
}

export function AppUpdateCard() {
  const { available, state, check, install, toggleAuto, saveToken, openReleases } = useDesktopUpdates();
  const [tokenOpen, setTokenOpen] = useState(false);
  const [tokenDraft, setTokenDraft] = useState('');
  if (!available) return null;

  const busy = state?.status === 'checking' || state?.status === 'downloading' || state?.status === 'verifying' || state?.status === 'installing';
  const showProgress = state?.status === 'downloading' || state?.status === 'verifying' || state?.status === 'installing';
  const canInstall = state?.status === 'available' || (state?.status === 'error' && Boolean(state.latestVersion && state.assetName));

  return (
    <div className="fv-card space-y-3 p-5">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <div className="flex items-center gap-2">
            <h2 className="text-[15px] font-semibold">App Updates</h2>
            {state?.currentVersion && (
              <span
                style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                className="rounded-full px-2 py-0.5 text-[11px] font-semibold"
              >
                v{state.currentVersion}
              </span>
            )}
          </div>
          <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
            Checks for new releases and installs verified updates automatically.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={busy}
            onClick={check}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px] disabled:opacity-50"
          >
            {state?.status === 'checking' ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <RefreshCw className="h-3.5 w-3.5" />}
            Check for Updates
          </button>

          {canInstall && (
            <button
              type="button"
              disabled={busy}
              onClick={install}
              className="fv-btn-gold inline-flex items-center gap-1.5 px-3.5 py-2 text-[12.5px] disabled:opacity-50"
            >
              <ArrowDownCircle className="h-3.5 w-3.5" />
              Update &amp; Restart
            </button>
          )}
        </div>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--fv-border)] pt-3 text-[12px]">
        <label className="inline-flex cursor-pointer items-center gap-2 text-[var(--fv-ink-secondary)]">
          <input
            type="checkbox"
            checked={Boolean(state?.autoCheck ?? true)}
            onChange={(e) => toggleAuto(e.target.checked)}
            className="h-4 w-4 rounded border-[var(--fv-border-strong)] accent-[var(--fv-gold)]"
          />
          Automatically check for updates on launch
        </label>

        <div className="flex items-center gap-3 text-[var(--fv-ink-muted)]">
          {state?.lastCheckedAt && (
            <span>Last checked: {new Date(state.lastCheckedAt).toLocaleString('en-IN')}</span>
          )}
          <button
            type="button"
            onClick={openReleases}
            className="inline-flex items-center gap-1 text-[var(--fv-gold)] hover:underline"
          >
            Releases <ExternalLink className="h-3 w-3" />
          </button>
        </div>
      </div>

      {state?.message && (
        <div
          style={
            state.status === 'error'
              ? { backgroundColor: 'var(--fv-danger-soft)', borderColor: 'var(--fv-danger)', color: 'var(--fv-danger)' }
              : state.status === 'up-to-date'
                ? { backgroundColor: 'var(--fv-profit-soft, rgba(60,195,140,0.12))', borderColor: 'var(--fv-profit)', color: 'var(--fv-profit)' }
                : { backgroundColor: 'var(--fv-gold-soft)', borderColor: 'var(--fv-gold)', color: 'var(--fv-gold)' }
          }
          className="flex items-center gap-2 rounded-xl border px-3.5 py-2 text-[12px]"
        >
          {state.status === 'up-to-date' && <CheckCircle2 className="h-4 w-4 shrink-0" />}
          {busy && <Loader2 className="h-4 w-4 shrink-0 animate-spin" />}
          <span>{state.message}</span>
        </div>
      )}

      {showProgress && (
        <div className="space-y-1.5">
          <div className="h-2 w-full overflow-hidden rounded-full bg-[var(--fv-elevated)]">
            <div
              className="h-full rounded-full transition-all duration-150"
              style={{ width: `${Math.max(2, state?.progressPct ?? 0)}%`, backgroundColor: 'var(--fv-gold)' }}
            />
          </div>
          <div className="flex justify-between text-[11px] tabular-nums text-[var(--fv-ink-muted)]">
            <span>
              {state?.status === 'downloading'
                ? `${formatBytes(state.transferredBytes)} / ${formatBytes(state.totalBytes)}`
                : state?.status === 'verifying'
                  ? 'Verifying update…'
                  : 'Swapping bundle & relaunching…'}
            </span>
            <span>{state?.progressPct ?? 0}%</span>
          </div>
        </div>
      )}

      {window.finvaultDesktop?.setUpdateToken && (
        <div className="border-t border-[var(--fv-border)] pt-2.5">
          <button
            type="button"
            onClick={() => setTokenOpen((o) => !o)}
            className="inline-flex items-center gap-1.5 text-[11.5px] font-medium text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
          >
            <KeyRound className="h-3.5 w-3.5" />
            Private Repo Token (optional)
            {state?.hasUpdateToken && (
              <span
                style={{ backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }}
                className="rounded-full px-1.5 py-0.5 text-[10px] font-semibold"
              >
                {state.tokenSource === 'env' ? 'Env' : 'Saved'}
              </span>
            )}
            {tokenOpen ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
          </button>
          {tokenOpen && (
            <form
              onSubmit={async (e) => {
                e.preventDefault();
                await saveToken(tokenDraft.trim());
                setTokenDraft('');
              }}
              className="mt-2 flex flex-wrap items-center gap-2"
            >
              <input
                type="password"
                autoComplete="off"
                value={tokenDraft}
                onChange={(e) => setTokenDraft(e.target.value)}
                placeholder="GitHub fine-grained read-only token (Contents: Read)"
                className="fv-input min-w-[240px] flex-1 px-3 py-1.5 text-[12px]"
              />
              <button type="submit" disabled={!tokenDraft.trim()} className="fv-btn-secondary px-3 py-1.5 text-[12px] disabled:opacity-45">
                Save Token
              </button>
              {state?.tokenSource === 'saved' && (
                <button
                  type="button"
                  onClick={async () => {
                    await saveToken('');
                    setTokenDraft('');
                  }}
                  className="fv-btn-secondary px-3 py-1.5 text-[12px] text-[var(--fv-danger)]"
                >
                  Clear
                </button>
              )}
            </form>
          )}
        </div>
      )}
    </div>
  );
}

export function AppUpdateBanner() {
  const { available, state, install } = useDesktopUpdates();
  const [dismissedKey, setDismissedKey] = useState<string>('');

  if (!available || !state) return null;
  const showStatuses = new Set(['available', 'downloading', 'verifying', 'installing']);
  if (!showStatuses.has(state.status)) return null;

  const key = `${state.latestVersion}|${state.assetName}`;
  if (state.status === 'available' && dismissedKey === key) return null;
  const busy = state.status === 'downloading' || state.status === 'verifying' || state.status === 'installing';

  return (
    <div
      style={{
        backgroundColor: 'var(--fv-gold-soft)',
        borderColor: 'var(--fv-gold)',
        color: 'var(--fv-gold)',
      }}
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-[12.5px]"
    >
      <div className="flex items-center gap-2">
        {busy ? <Loader2 className="h-4 w-4 shrink-0 animate-spin" /> : <ArrowDownCircle className="h-4 w-4 shrink-0" />}
        <span className="font-medium">
          {state.message || `FinVault ${state.latestVersion} is ready to install.`}
        </span>
      </div>
      <div className="flex items-center gap-2">
        {!busy && (
          <button
            type="button"
            onClick={install}
            className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            Update &amp; Restart
          </button>
        )}
        {!busy && (
          <button
            type="button"
            aria-label="Dismiss update notice"
            onClick={() => setDismissedKey(key)}
            className="rounded-lg p-1 hover:bg-black/10"
          >
            <X className="h-3.5 w-3.5" />
          </button>
        )}
      </div>
    </div>
  );
}

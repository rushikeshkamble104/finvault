import { useState } from 'react';
import { KeyRound, Lock, Unlock } from 'lucide-react';
import { api } from '../api/client';

interface VaultBannerProps {
  initialized: boolean;
  unlocked: boolean;
  onRefresh: () => void;
}

export function VaultBanner({ initialized, unlocked, onRefresh }: VaultBannerProps) {
  const [passphrase, setPassphrase] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      if (initialized) {
        await api.unlockVault(passphrase);
      } else {
        await api.initVault(passphrase);
      }
      setPassphrase('');
      onRefresh();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Vault action failed');
    } finally {
      setBusy(false);
    }
  };

  const handleLock = async () => {
    await api.lockVault();
    onRefresh();
  };

  if (unlocked) {
    return (
      <div className="flex items-center justify-between rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-3 text-sm">
        <div className="flex items-center gap-2 text-emerald-700 dark:text-emerald-300">
          <Unlock className="h-4 w-4" />
          <span>AES-256-GCM Vault unlocked in memory. PII &amp; Gmail tokens remain local.</span>
        </div>
        <button
          onClick={handleLock}
          className="inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg border border-emerald-600/30 px-3 py-1 text-xs font-medium text-emerald-700 hover:bg-emerald-500/10 dark:text-emerald-300"
        >
          <Lock className="h-3.5 w-3.5" />
          Lock Vault
        </button>
      </div>
    );
  }

  return (
    <form
      onSubmit={handleSubmit}
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-amber-500/30 bg-amber-500/10 px-4 py-3"
    >
      <div className="flex items-center gap-2 text-sm text-amber-800 dark:text-amber-300">
        <KeyRound className="h-4 w-4 shrink-0" />
        <span>
          {initialized
            ? 'Vault is locked. Enter your master passphrase to unlock PII & Gmail sync.'
            : 'First-time setup: create a master passphrase (8+ chars) for your local encrypted vault.'}
        </span>
      </div>
      <div className="flex items-center gap-2">
        <input
          type="password"
          value={passphrase}
          onChange={(e) => setPassphrase(e.target.value)}
          placeholder="Master passphrase"
          minLength={8}
          required
          className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-sm text-slate-900 dark:border-slate-700 dark:bg-slate-900 dark:text-slate-100"
        />
        <button
          type="submit"
          disabled={busy}
          className="rounded-lg bg-amber-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-amber-700 disabled:opacity-50"
        >
          {busy ? 'Working...' : initialized ? 'Unlock' : 'Initialize Vault'}
        </button>
      </div>
      {error && <div className="w-full text-xs text-rose-600 dark:text-rose-400">{error}</div>}
    </form>
  );
}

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
      <div
        style={{
          backgroundColor: 'var(--fv-accent-soft)',
          borderColor: 'rgba(78, 140, 110, 0.28)',
        }}
        className="flex items-center justify-between rounded-xl border px-4 py-2.5 text-[12.5px]"
      >
        <div className="flex items-center gap-2 text-[var(--fv-accent)]">
          <Unlock className="h-3.5 w-3.5" />
          <span>AES-256-GCM Vault unlocked locally. Identity, cards &amp; tokens stay on this device.</span>
        </div>
        <button
          onClick={handleLock}
          style={{ borderColor: 'rgba(78, 140, 110, 0.35)', color: 'var(--fv-accent)' }}
          className="inline-flex shrink-0 items-center gap-1.5 whitespace-nowrap rounded-lg border px-2.5 py-1 text-[11.5px] font-medium hover:opacity-80"
        >
          <Lock className="h-3 w-3" />
          Lock
        </button>
      </div>
    );
  }

  return (
    <form
      onSubmit={handleSubmit}
      style={{
        backgroundColor: 'var(--fv-warn-soft)',
        borderColor: 'rgba(198, 156, 78, 0.38)',
      }}
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-2.5"
    >
      <div className="flex items-center gap-2 text-[12.5px] text-[var(--fv-gold)]">
        <KeyRound className="h-4 w-4 shrink-0" />
        <span>
          {initialized
            ? 'Vault is locked. Enter your master passphrase to unlock credentials & PDF parsing.'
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
          className="fv-input px-3 py-1.5 text-[12.5px]"
        />
        <button type="submit" disabled={busy} className="fv-btn-gold px-3 py-1.5 text-[12px]">
          {busy ? 'Working…' : initialized ? 'Unlock' : 'Initialize'}
        </button>
      </div>
      {error && <div className="w-full text-[11.5px] text-[var(--fv-danger)]">{error}</div>}
    </form>
  );
}

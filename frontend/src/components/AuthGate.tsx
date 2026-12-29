import { useEffect, useMemo, useState } from 'react';
import {
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  Loader2,
  Lock,
  Mail,
  Shield,
  Sparkles,
  UserPlus,
} from 'lucide-react';
import { api, AuthStatus } from '../api/client';
import { generateWrappedUserDataKey } from '../crypto/e2eeVault';

interface AuthGateProps {
  status: AuthStatus;
  onAuthenticated: (next: AuthStatus) => void;
}

type AuthMode = 'pin' | 'password' | 'register';

const LAST_IDENTIFIER_KEY = 'finvault_last_identifier';

function measurePasswordStrength(pw: string): { label: string; score: number; tone: string } {
  if (!pw) return { label: '', score: 0, tone: 'var(--fv-border)' };
  let score = 0;
  if (pw.length >= 8) score += 1;
  if (pw.length >= 12) score += 1;
  if (/[A-Z]/.test(pw) && /[a-z]/.test(pw)) score += 1;
  if (/\d/.test(pw) && /[^a-zA-Z0-9]/.test(pw)) score += 1;
  if (score <= 1) return { label: 'Weak — use 12+ chars with numbers & symbols', score: 1, tone: 'var(--fv-danger)' };
  if (score === 2) return { label: 'Fair — add mixed case & symbols', score: 2, tone: 'var(--fv-warn)' };
  if (score === 3) return { label: 'Good', score: 3, tone: 'var(--fv-gold)' };
  return { label: 'Strong', score: 4, tone: 'var(--fv-accent)' };
}

function parseCooldownSeconds(message: string): number {
  const m = message.match(/(\d+)\s*s\b/i);
  return m ? Math.min(300, Math.max(1, Number(m[1]))) : 0;
}

export function AuthGate({ status, onAuthenticated }: AuthGateProps) {
  const remembered = useMemo(
    () => status.email || status.username || window.localStorage.getItem(LAST_IDENTIFIER_KEY) || '',
    [status.email, status.username]
  );

  const initialMode: AuthMode = !status.hasAccount
    ? 'register'
    : status.hasPin
      ? 'pin'
      : 'password';

  const [mode, setMode] = useState<AuthMode>(initialMode);
  const [identifier, setIdentifier] = useState(remembered);
  const [displayName, setDisplayName] = useState(status.displayName || '');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [pin, setPin] = useState('');
  const [showPin, setShowPin] = useState(false);
  const [clientMode, setClientMode] = useState<'APP' | 'PORTAL'>(status.clientMode || 'APP');
  const [mailSource, setMailSource] = useState<'MAILCRAFT' | 'GMAIL_OAUTH'>(status.preferredMailSource || 'MAILCRAFT');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [cooldownSec, setCooldownSec] = useState(0);

  useEffect(() => {
    const serverHint = status.email || status.username || '';
    if (serverHint) {
      window.localStorage.setItem(LAST_IDENTIFIER_KEY, serverHint);
    }
    if (remembered && !identifier) {
      setIdentifier(remembered);
    }
  }, [status.email, status.username, remembered, identifier]);

  useEffect(() => {
    if (!status.hasAccount) {
      setMode('register');
    } else if (status.hasPin && mode !== 'password' && mode !== 'register') {
      setMode('pin');
    }
  }, [status.hasAccount, status.hasPin]);

  useEffect(() => {
    if (cooldownSec <= 0) return;
    const t = window.setInterval(() => {
      setCooldownSec((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => window.clearInterval(t);
  }, [cooldownSec]);

  const pwStrength = measurePasswordStrength(password);

  const persistIdentifier = (id: string) => {
    if (id.trim()) {
      window.localStorage.setItem(LAST_IDENTIFIER_KEY, id.trim());
    }
  };

  const handlePasswordLogin = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const next = await api.loginPassword(identifier.trim(), password, clientMode);
      persistIdentifier(next.email || identifier);
      setPassword('');
      onAuthenticated(next);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to sign in');
    } finally {
      setBusy(false);
    }
  };

  const handlePinUnlock = async (e: React.FormEvent) => {
    e.preventDefault();
    if (cooldownSec > 0) return;
    setBusy(true);
    setError(null);
    try {
      const next = await api.loginPin(identifier.trim(), pin.trim());
      persistIdentifier(next.email || identifier);
      setPin('');
      onAuthenticated(next);
    } catch (err) {
      const msg = err instanceof Error ? err.message : 'Invalid PIN';
      const cd = parseCooldownSeconds(msg);
      if (cd > 0) setCooldownSec(cd);
      setError(msg);
      setPin('');
    } finally {
      setBusy(false);
    }
  };

  const handleRegister = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      let wrappedKey: string | undefined;
      let kdfParams: string | undefined;
      if (typeof crypto !== 'undefined' && crypto.subtle) {
        const keyMaterial = await generateWrappedUserDataKey(password);
        wrappedKey = keyMaterial.wrappedKey;
        kdfParams = keyMaterial.kdfParams;
      }
      const next = await api.registerOwner({
        email: identifier.trim(),
        displayName: displayName.trim() || identifier.trim(),
        password,
        pin: pin.trim() || undefined,
        preferredMailSource: mailSource,
        clientMode,
        wrappedKey,
        kdfParams,
      });
      persistIdentifier(next.email || identifier);
      setPassword('');
      setPin('');
      onAuthenticated(next);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to create account');
    } finally {
      setBusy(false);
    }
  };

  const switchMode = (nextMode: AuthMode) => {
    setError(null);
    setPin('');
    setPassword('');
    setMode(nextMode);
  };

  return (
    <div
      style={{ backgroundColor: 'var(--fv-bg)', color: 'var(--fv-ink)' }}
      className="flex min-h-screen items-center justify-center px-4 py-10"
    >
      <div className="fv-card w-full max-w-[440px] p-6 sm:p-7">
        {/* Header */}
        <div className="mb-5 flex items-center gap-3.5">
          <div
            style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
            className="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl border border-[var(--fv-border-strong)]"
          >
            {mode === 'pin' ? <Lock className="h-5 w-5" /> : <Shield className="h-5 w-5" />}
          </div>
          <div className="min-w-0">
            <h1 className="text-[17px] font-semibold tracking-tight">
              {mode === 'register'
                ? 'Set Up FinVault Account'
                : mode === 'pin'
                  ? `Quick PIN Unlock`
                  : 'Sign In to FinVault'}
            </h1>
            <p className="truncate text-[12px] text-[var(--fv-ink-muted)]">
              {mode === 'register'
                ? 'Private personal finance & secure vault'
                : mode === 'pin' && identifier
                  ? `Account: ${identifier}`
                  : 'Encrypted local & multi-device wealth hub'}
            </p>
          </div>
        </div>

        {/* Mode Switcher */}
        <div
          style={{ backgroundColor: 'var(--fv-elevated)', borderColor: 'var(--fv-border)' }}
          className="mb-5 grid grid-cols-3 gap-1 rounded-xl border p-1 text-[12px]"
        >
          <button
            type="button"
            disabled={!status.hasAccount}
            onClick={() => switchMode('pin')}
            className={`rounded-lg py-1.5 font-medium transition disabled:opacity-40 ${
              mode === 'pin'
                ? 'bg-[var(--fv-surface)] text-[var(--fv-ink)] shadow-sm'
                : 'text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]'
            }`}
          >
            Quick PIN
          </button>
          <button
            type="button"
            disabled={!status.hasAccount}
            onClick={() => switchMode('password')}
            className={`rounded-lg py-1.5 font-medium transition disabled:opacity-40 ${
              mode === 'password'
                ? 'bg-[var(--fv-surface)] text-[var(--fv-ink)] shadow-sm'
                : 'text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]'
            }`}
          >
            Password
          </button>
          <button
            type="button"
            onClick={() => switchMode('register')}
            className={`rounded-lg py-1.5 font-medium transition ${
              mode === 'register'
                ? 'bg-[var(--fv-surface)] text-[var(--fv-ink)] shadow-sm'
                : 'text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]'
            }`}
          >
            New Account
          </button>
        </div>

        {error && (
          <div
            role="alert"
            style={{
              backgroundColor: 'var(--fv-danger-soft)',
              borderColor: 'var(--fv-danger)',
              color: 'var(--fv-danger)',
            }}
            className="mb-4 rounded-xl border px-3.5 py-2.5 text-[12.5px]"
          >
            {error}
          </div>
        )}

        {/* PIN Quick-Unlock Form */}
        {mode === 'pin' && (
          <form onSubmit={handlePinUnlock} className="space-y-4">
            <div>
              <label className="mb-1.5 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                Email or Username
              </label>
              <input
                type="text"
                autoComplete="username"
                value={identifier}
                onChange={(e) => setIdentifier(e.target.value)}
                placeholder="you@example.com (optional if single user)"
                className="fv-input w-full px-3 py-2 text-[13px]"
              />
            </div>
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <label className="text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                  4–8 Digit Quick PIN
                </label>
                <button
                  type="button"
                  onClick={() => setShowPin((v) => !v)}
                  className="inline-flex items-center gap-1 text-[11px] text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  {showPin ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                  {showPin ? 'Hide' : 'Show'}
                </button>
              </div>
              <input
                required
                autoFocus
                type={showPin ? 'text' : 'password'}
                inputMode="numeric"
                pattern="\d{4,8}"
                maxLength={8}
                value={pin}
                onChange={(e) => setPin(e.target.value.replace(/\D/g, ''))}
                placeholder="••••"
                className="fv-input w-full px-3 py-3 text-center font-mono text-[20px] tracking-[0.45em]"
              />
            </div>
            <button
              type="submit"
              disabled={busy || cooldownSec > 0 || pin.length < 4}
              className="fv-btn-primary flex w-full items-center justify-center gap-2 py-2.5 text-[13px]"
            >
              {busy ? (
                <Loader2 className="h-4 w-4 animate-spin" />
              ) : (
                <KeyRound className="h-4 w-4" />
              )}
              {cooldownSec > 0 ? `Locked (${cooldownSec}s)` : 'Unlock with PIN'}
            </button>
            <div className="text-center">
              <button
                type="button"
                onClick={() => switchMode('password')}
                className="text-[12px] text-[var(--fv-accent)] hover:underline"
              >
                Forgot PIN? Sign in with Password instead
              </button>
            </div>
          </form>
        )}

        {/* Password Sign-In Form */}
        {mode === 'password' && (
          <form onSubmit={handlePasswordLogin} className="space-y-4">
            <div>
              <label className="mb-1.5 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                Email or Username
              </label>
              <input
                required
                autoFocus={!identifier}
                autoComplete="username"
                value={identifier}
                onChange={(e) => setIdentifier(e.target.value)}
                placeholder="you@example.com"
                className="fv-input w-full px-3 py-2 text-[13px]"
              />
            </div>
            <div>
              <label className="mb-1.5 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                Password
              </label>
              <div className="relative">
                <input
                  required
                  autoFocus={Boolean(identifier)}
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="current-password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="••••••••••••"
                  className="fv-input w-full py-2 pl-3 pr-10 text-[13px]"
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((v) => !v)}
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                  className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  {showPassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                </button>
              </div>
            </div>
            <div className="flex items-center justify-between text-[12px]">
              <span className="text-[var(--fv-ink-muted)]">Session Mode:</span>
              <div className="flex gap-1.5">
                {(['APP', 'PORTAL'] as const).map((m) => (
                  <button
                    key={m}
                    type="button"
                    onClick={() => setClientMode(m)}
                    className={`rounded-md border px-2.5 py-1 text-[11px] font-medium transition ${
                      clientMode === m
                        ? 'border-[var(--fv-accent)] bg-[var(--fv-accent-soft)] text-[var(--fv-accent)]'
                        : 'border-[var(--fv-border)] text-[var(--fv-ink-muted)]'
                    }`}
                  >
                    {m === 'APP' ? 'Desktop / App' : 'Web Portal'}
                  </button>
                ))}
              </div>
            </div>
            <button
              type="submit"
              disabled={busy || !identifier.trim() || !password}
              className="fv-btn-primary flex w-full items-center justify-center gap-2 py-2.5 text-[13px]"
            >
              {busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <KeyRound className="h-4 w-4" />}
              Sign In
            </button>
          </form>
        )}

        {/* Owner Registration Form */}
        {mode === 'register' && (
          <form onSubmit={handleRegister} className="space-y-3.5">
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                  Email / Username
                </label>
                <input
                  required
                  autoComplete="username"
                  value={identifier}
                  onChange={(e) => setIdentifier(e.target.value)}
                  placeholder="aarav@example.com"
                  className="fv-input w-full px-3 py-2 text-[13px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                  Display Name
                </label>
                <input
                  value={displayName}
                  onChange={(e) => setDisplayName(e.target.value)}
                  placeholder="Aarav Verma"
                  className="fv-input w-full px-3 py-2 text-[13px]"
                />
              </div>
            </div>

            <div>
              <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                Password (8+ chars)
              </label>
              <div className="relative">
                <input
                  required
                  minLength={8}
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="new-password"
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="Strong passphrase"
                  className="fv-input w-full py-2 pl-3 pr-10 text-[13px]"
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((v) => !v)}
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                  className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                >
                  {showPassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                </button>
              </div>
              {pwStrength.label && (
                <div className="mt-1.5 flex items-center gap-2 text-[11px]" style={{ color: pwStrength.tone }}>
                  <div className="flex flex-1 gap-1">
                    {[1, 2, 3, 4].map((step) => (
                      <span
                        key={step}
                        className="h-1 flex-1 rounded-full"
                        style={{
                          backgroundColor: step <= pwStrength.score ? pwStrength.tone : 'var(--fv-border)',
                        }}
                      />
                    ))}
                  </div>
                  <span>{pwStrength.label}</span>
                </div>
              )}
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                  Quick PIN (4–8 digits)
                </label>
                <input
                  inputMode="numeric"
                  pattern="\d{4,8}"
                  maxLength={8}
                  type="password"
                  value={pin}
                  onChange={(e) => setPin(e.target.value.replace(/\D/g, ''))}
                  placeholder="Optional (e.g. 2468)"
                  className="fv-input w-full px-3 py-2 text-[13px]"
                />
              </div>
              <div>
                <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                  Mail Source
                </label>
                <select
                  value={mailSource}
                  onChange={(e) => setMailSource(e.target.value as 'MAILCRAFT' | 'GMAIL_OAUTH')}
                  className="fv-input w-full px-2.5 py-2 text-[12.5px]"
                >
                  <option value="MAILCRAFT">MailCraft / Direct IMAP</option>
                  <option value="GMAIL_OAUTH">Gmail OAuth2 API</option>
                </select>
              </div>
            </div>

            <div
              style={{ backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)' }}
              className="flex items-start gap-2 rounded-xl px-3 py-2 text-[11.5px]"
            >
              <Sparkles className="mt-0.5 h-3.5 w-3.5 shrink-0" />
              <span>
                Your data and vault are encrypted privately for your account.
              </span>
            </div>

            <button
              type="submit"
              disabled={busy || identifier.trim().length < 3 || password.length < 8}
              className="fv-btn-primary flex w-full items-center justify-center gap-2 py-2.5 text-[13px]"
            >
              {busy ? <Loader2 className="h-4 w-4 animate-spin" /> : <UserPlus className="h-4 w-4" />}
              Create Account &amp; Initialize Vault
            </button>
          </form>
        )}

        <div className="mt-5 flex items-center justify-center gap-4 border-t border-[var(--fv-border)] pt-3.5 text-[11px] text-[var(--fv-ink-muted)]">
          <span className="inline-flex items-center gap-1">
            <CheckCircle2 className="h-3 w-3 text-[var(--fv-accent)]" /> HttpOnly Cookie
          </span>
          <span className="inline-flex items-center gap-1">
            <Mail className="h-3 w-3 text-[var(--fv-gold)]" /> 15m Idle Auto-Lock
          </span>
        </div>
      </div>
    </div>
  );
}

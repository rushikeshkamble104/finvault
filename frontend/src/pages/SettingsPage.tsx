import { useEffect, useState } from 'react';
import { AlertTriangle, Archive, Check, Eye, EyeOff, KeyRound, Loader2, Mail, Moon, ShieldAlert, Sun, Trash2, X } from 'lucide-react';
import { api, EncryptedBackupRow, SecurityAuditEvent } from '../api/client';
import { AppUpdateCard } from '../components/AppUpdateCard';
import { DeviceSyncCard } from '../components/DeviceSyncCard';
import { SystemSetupCard } from '../components/SystemSetupCard';
import { THEME_PALETTES, ThemePalette } from '../theme/palettes';
import { SyncJobRow } from '../types/finance';
import { SyncPage } from './SyncPage';

export type SettingsTab = 'general' | 'mail-sync';

interface SettingsPageProps {
  dark: boolean;
  palette: ThemePalette;
  hasPin: boolean;
  initialTab?: SettingsTab;
  syncJobs?: SyncJobRow[];
  userEmail?: string;
  preferredMailSource?: 'MAILCRAFT' | 'GMAIL_OAUTH';
  onToggleTheme: () => void;
  onSelectPalette: (palette: ThemePalette) => void;
  onPinUpdated: (hasPin: boolean) => void;
  onLockdown: () => void;
  onAccountDeleted: () => void;
  onJobsChanged?: () => Promise<void>;
  onStartAnalysis?: () => Promise<void>;
}

export function SettingsPage({
  dark,
  palette,
  hasPin,
  initialTab = 'general',
  syncJobs,
  userEmail,
  preferredMailSource,
  onToggleTheme,
  onSelectPalette,
  onPinUpdated,
  onLockdown,
  onAccountDeleted,
  onJobsChanged,
  onStartAnalysis,
}: SettingsPageProps) {
  const [tab, setTab] = useState<SettingsTab>(initialTab);
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPin, setNewPin] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [audit, setAudit] = useState<SecurityAuditEvent[]>([]);
  const [backups, setBackups] = useState<EncryptedBackupRow[]>([]);
  const [msg, setMsg] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [deletePassword, setDeletePassword] = useState('');
  const [showDeletePassword, setShowDeletePassword] = useState(false);
  const [deleteConfirmText, setDeleteConfirmText] = useState('');
  const [deleteBusy, setDeleteBusy] = useState(false);
  const [deleteErr, setDeleteErr] = useState<string | null>(null);

  const closeDeleteModal = () => {
    if (deleteBusy) return;
    setDeleteOpen(false);
    setDeletePassword('');
    setShowDeletePassword(false);
    setDeleteConfirmText('');
    setDeleteErr(null);
  };

  useEffect(() => {
    if (!deleteOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') closeDeleteModal();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [deleteOpen, deleteBusy]);

  useEffect(() => {
    setTab(initialTab);
  }, [initialTab]);

  const loadMeta = () => {
    api.getSecurityAudit(30).then(setAudit).catch(() => {});
    api.listEncryptedBackups().then(setBackups).catch(() => {});
  };

  useEffect(() => {
    loadMeta();
  }, []);

  return (
    <div className="space-y-5">
      <div className="flex flex-wrap gap-2 border-b border-[var(--fv-border)] pb-3">
        <button
          type="button"
          onClick={() => setTab('general')}
          style={
            tab === 'general'
              ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', borderColor: 'var(--fv-accent)' }
              : undefined
          }
          className={`inline-flex items-center gap-1.5 rounded-lg border px-3.5 py-2 text-[12.5px] font-medium transition ${
            tab === 'general'
              ? ''
              : 'border-transparent text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]'
          }`}
        >
          <KeyRound className="h-3.5 w-3.5" /> General &amp; Security
        </button>
        <button
          type="button"
          onClick={() => setTab('mail-sync')}
          style={
            tab === 'mail-sync'
              ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', borderColor: 'var(--fv-accent)' }
              : undefined
          }
          className={`inline-flex items-center gap-1.5 rounded-lg border px-3.5 py-2 text-[12.5px] font-medium transition ${
            tab === 'mail-sync'
              ? ''
              : 'border-transparent text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]'
          }`}
        >
          <Mail className="h-3.5 w-3.5" /> Mail Sync
        </button>
      </div>

      {tab === 'mail-sync' ? (
        <SyncPage
          syncJobs={syncJobs}
          userEmail={userEmail}
          preferredMailSource={preferredMailSource}
          onJobsChanged={onJobsChanged}
          onStartAnalysis={onStartAnalysis}
        />
      ) : (
        <>
          {msg && <div className="rounded-xl border border-[var(--fv-gold)]/35 bg-[var(--fv-gold-soft)] px-4 py-2.5 text-[12.5px] text-[var(--fv-gold)]">{msg}</div>}
          {err && <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-4 py-2.5 text-[12.5px] text-rose-500">{err}</div>}

          <div className="fv-card space-y-4 p-5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div>
                <h2 className="text-[15px] font-semibold">Appearance</h2>
                <p className="text-[12px] text-[var(--fv-ink-muted)]">Choose your color theme and Light / Dark mode.</p>
              </div>
              <button onClick={onToggleTheme} className="fv-btn-secondary inline-flex items-center gap-2 px-3.5 py-2 text-[12.5px]">
                {dark ? <Sun className="h-4 w-4 text-[var(--fv-gold)]" /> : <Moon className="h-4 w-4" />}
                {dark ? 'Switch to Light' : 'Switch to Dark'}
              </button>
            </div>
            <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-3 lg:grid-cols-6">
              {THEME_PALETTES.map((item) => {
                const selected = palette === item.id;
                return (
                  <button
                    key={item.id}
                    type="button"
                    aria-pressed={selected}
                    onClick={() => onSelectPalette(item.id)}
                    style={
                      selected
                        ? {
                            borderColor: 'var(--fv-gold)',
                            backgroundColor: 'var(--fv-accent-soft)',
                          }
                        : undefined
                    }
                    className={`flex items-center gap-2.5 rounded-xl border px-3 py-2 text-left text-[12px] font-medium transition ${
                      selected
                        ? 'text-[var(--fv-ink)]'
                        : 'border-[var(--fv-border)] bg-[var(--fv-elevated)] text-[var(--fv-ink-secondary)] hover:border-[var(--fv-border-strong)] hover:text-[var(--fv-ink)]'
                    }`}
                  >
                    <span
                      className="relative flex h-5 w-5 shrink-0 items-center justify-center rounded-full border border-white/25 shadow-sm"
                      style={{ backgroundColor: item.swatch }}
                    >
                      {selected ? (
                        <Check className="h-3 w-3 text-white" strokeWidth={2.8} />
                      ) : (
                        <span
                          className="h-1.5 w-1.5 rounded-full"
                          style={{ backgroundColor: item.accentDot }}
                        />
                      )}
                    </span>
                    <span className="truncate">{item.label}</span>
                  </button>
                );
              })}
            </div>
          </div>

          <AppUpdateCard />

          <DeviceSyncCard />

          <SystemSetupCard />

          <div className="grid grid-cols-1 gap-5 lg:grid-cols-2">
            <form
              onSubmit={async (e) => {
                e.preventDefault();
                setErr(null);
                try {
                  const res = await api.updatePin(currentPassword, newPin.trim());
                  onPinUpdated(res.hasPin);
                  setMsg(res.hasPin ? 'Quick PIN updated.' : 'Quick PIN cleared.');
                  setNewPin('');
                  loadMeta();
                } catch (ex) {
                  setErr(ex instanceof Error ? ex.message : 'Unable to update PIN');
                }
              }}
              className="fv-card space-y-3 p-5"
            >
              <div className="flex items-center gap-2 text-[14px] font-semibold">
                <KeyRound className="h-4 w-4 text-[var(--fv-accent)]" /> Quick Unlock PIN ({hasPin ? 'Enabled' : 'Not Set'})
              </div>
              <input required type="password" value={currentPassword} onChange={(e) => setCurrentPassword(e.target.value)} placeholder="Current Account Password" className="fv-input w-full px-3 py-2 text-[12.5px]" />
              <input inputMode="numeric" pattern="\d{4,8}" maxLength={8} value={newPin} onChange={(e) => setNewPin(e.target.value.replace(/\D/g, ''))} placeholder="New 4–8 digit PIN (leave blank to clear)" className="fv-input w-full px-3 py-2 text-[12.5px]" />
              <button type="submit" className="fv-btn-primary px-4 py-2 text-[12.5px]">Update PIN</button>
            </form>

            <form
              onSubmit={async (e) => {
                e.preventDefault();
                setErr(null);
                try {
                  await api.changePassword(currentPassword, newPassword);
                  setMsg('Password updated. Signing out all sessions…');
                  setNewPassword('');
                  onLockdown();
                } catch (ex) {
                  setErr(ex instanceof Error ? ex.message : 'Unable to change password');
                }
              }}
              className="fv-card space-y-3 p-5"
            >
              <div className="text-[14px] font-semibold">Rotate Account Password</div>
              <input required type="password" value={currentPassword} onChange={(e) => setCurrentPassword(e.target.value)} placeholder="Current Password" className="fv-input w-full px-3 py-2 text-[12.5px]" />
              <input required minLength={8} type="password" value={newPassword} onChange={(e) => setNewPassword(e.target.value)} placeholder="New Password (8+ chars)" className="fv-input w-full px-3 py-2 text-[12.5px]" />
              <button type="submit" className="fv-btn-primary px-4 py-2 text-[12.5px]">Change Password</button>
            </form>
          </div>

          <div className="fv-card flex flex-wrap items-center justify-between gap-3 p-5">
            <div>
              <div className="flex items-center gap-2 text-[14px] font-semibold">
                <Archive className="h-4 w-4 text-[var(--fv-gold)]" /> Encrypted Backups &amp; Emergency Lockdown
              </div>
              <p className="text-[12px] text-[var(--fv-ink-muted)]">Save an encrypted backup or sign out of all active devices immediately.</p>
            </div>
            <div className="flex gap-2">
              <button
                onClick={async () => {
                  try {
                    const res = await api.createEncryptedBackup('vault');
                    setMsg(`Created ${res.fileName} (${res.sizeBytes} bytes)`);
                    loadMeta();
                  } catch (ex) {
                    setErr(ex instanceof Error ? ex.message : 'Backup failed (unlock Vault first)');
                  }
                }}
                className="fv-btn-secondary px-3.5 py-2 text-[12px]"
              >
                Create Server Backup
              </button>
              <button
                onClick={() => api.emergencyLockdown().then(onLockdown)}
                className="fv-btn-gold inline-flex items-center gap-1.5 px-3.5 py-2 text-[12px]"
              >
                <ShieldAlert className="h-4 w-4" /> Emergency Lockdown
              </button>
            </div>
          </div>

          {backups.length > 0 && (
            <div className="fv-card p-5">
              <div className="mb-2 text-[13px] font-semibold">Stored Encrypted Backups</div>
              <div className="space-y-1.5 text-[12px]">
                {backups.map((b) => (
                  <div key={b.fileName} className="fv-subcard flex justify-between px-3 py-2">
                    <span>{b.fileName}</span>
                    <span className="text-[var(--fv-ink-muted)]">{b.sizeBytes} B · SHA {b.sha256Prefix}…</span>
                  </div>
                ))}
              </div>
            </div>
          )}

          {audit.length > 0 && (
            <div className="fv-card p-5">
              <div className="mb-2 text-[13px] font-semibold">Recent Security Audit Log</div>
              <div className="max-h-56 space-y-1.5 overflow-y-auto text-[11.5px]">
                {audit.map((ev) => (
                  <div key={ev.id} className="fv-subcard flex flex-wrap justify-between gap-2 px-3 py-2">
                    <span><strong>{ev.event_type}</strong> · {ev.actor} — {ev.detail}</span>
                    <span className="text-[var(--fv-ink-muted)]">{new Date(ev.created_at).toLocaleString()}</span>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div
            style={{ borderColor: 'color-mix(in srgb, var(--fv-danger) 40%, var(--fv-border))' }}
            className="fv-card flex flex-wrap items-center justify-between gap-4 border p-5"
          >
            <div className="space-y-1">
              <div className="flex items-center gap-2 text-[14px] font-semibold" style={{ color: 'var(--fv-danger)' }}>
                <AlertTriangle className="h-4 w-4" /> Danger Zone
              </div>
              <p className="max-w-xl text-[12px] text-[var(--fv-ink-muted)]">
                Permanently delete your FinVault account, credentials, synced emails, transactions, holdings, credit cards,
                gold inventory, budget plans, AI insights, stored PDF statements, backups, and vault data. This cannot be undone.
              </p>
            </div>
            <button
              type="button"
              onClick={() => {
                setDeleteErr(null);
                setDeletePassword('');
                setDeleteConfirmText('');
                setShowDeletePassword(false);
                setDeleteOpen(true);
              }}
              style={{
                backgroundColor: 'var(--fv-danger-soft)',
                borderColor: 'color-mix(in srgb, var(--fv-danger) 45%, transparent)',
                color: 'var(--fv-danger)',
              }}
              className="inline-flex items-center gap-1.5 rounded-lg border px-4 py-2 text-[12.5px] font-semibold transition hover:brightness-110"
            >
              <Trash2 className="h-4 w-4" /> Delete Account
            </button>
          </div>

          {deleteOpen && (
            <div
              className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
              onClick={(e) => {
                if (e.target === e.currentTarget) closeDeleteModal();
              }}
            >
              <div
                role="dialog"
                aria-modal="true"
                aria-labelledby="fv-delete-account-title"
                className="fv-card w-full max-w-[460px] space-y-4 p-6 shadow-2xl"
              >
                <div className="flex items-start justify-between gap-3">
                  <div className="flex items-center gap-2.5">
                    <div
                      style={{ backgroundColor: 'var(--fv-danger-soft)', color: 'var(--fv-danger)' }}
                      className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
                    >
                      <AlertTriangle className="h-5 w-5" />
                    </div>
                    <div>
                      <h3 id="fv-delete-account-title" className="text-[15.5px] font-semibold">
                        Delete Account Permanently
                      </h3>
                      <p className="text-[12px] text-[var(--fv-ink-muted)]">
                        {userEmail ? `Account: ${userEmail}` : 'This action is irreversible'}
                      </p>
                    </div>
                  </div>
                  <button
                    type="button"
                    onClick={closeDeleteModal}
                    disabled={deleteBusy}
                    aria-label="Close modal"
                    className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)] disabled:opacity-40"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </div>

                <div
                  style={{
                    backgroundColor: 'var(--fv-danger-soft)',
                    borderColor: 'color-mix(in srgb, var(--fv-danger) 35%, transparent)',
                    color: 'var(--fv-danger)',
                  }}
                  className="space-y-1.5 rounded-xl border px-3.5 py-3 text-[12px]"
                >
                  <p className="font-semibold">Everything associated with your account will be erased:</p>
                  <ul className="list-disc space-y-0.5 pl-4 text-[11.5px]">
                    <li>Account credentials, PIN, active sessions &amp; encryption keys</li>
                    <li>Synced mail archives, transactions, holdings &amp; credit card cycles</li>
                    <li>Gold inventory, budget plans, salary history &amp; AI insights</li>
                    <li>Stored PDF statements, encrypted backups &amp; security audit logs</li>
                    <li>Master Vault secrets &amp; settings when removing the last account</li>
                  </ul>
                </div>

                {deleteErr && (
                  <div
                    role="alert"
                    style={{
                      backgroundColor: 'var(--fv-danger-soft)',
                      borderColor: 'var(--fv-danger)',
                      color: 'var(--fv-danger)',
                    }}
                    className="rounded-xl border px-3.5 py-2 text-[12px]"
                  >
                    {deleteErr}
                  </div>
                )}

                <form
                  onSubmit={async (e) => {
                    e.preventDefault();
                    if (!deletePassword || deleteConfirmText.trim().toUpperCase() !== 'DELETE') return;
                    setDeleteBusy(true);
                    setDeleteErr(null);
                    try {
                      await api.deleteAccount(deletePassword, deleteConfirmText.trim());
                      setDeleteOpen(false);
                      setDeletePassword('');
                      setDeleteConfirmText('');
                      onAccountDeleted();
                    } catch (ex) {
                      setDeleteErr(ex instanceof Error ? ex.message : 'Unable to delete account');
                    } finally {
                      setDeleteBusy(false);
                    }
                  }}
                  className="space-y-3"
                >
                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                      Current Account Password
                    </label>
                    <div className="relative">
                      <input
                        required
                        autoFocus
                        autoComplete="current-password"
                        type={showDeletePassword ? 'text' : 'password'}
                        value={deletePassword}
                        onChange={(e) => setDeletePassword(e.target.value)}
                        placeholder="Enter your password to authorize deletion"
                        className="fv-input w-full py-2 pl-3 pr-10 text-[12.5px]"
                      />
                      <button
                        type="button"
                        onClick={() => setShowDeletePassword((v) => !v)}
                        aria-label={showDeletePassword ? 'Hide password' : 'Show password'}
                        className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
                      >
                        {showDeletePassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                      </button>
                    </div>
                  </div>

                  <div>
                    <label className="mb-1 block text-[12px] font-medium text-[var(--fv-ink-secondary)]">
                      Type <strong className="font-mono text-[var(--fv-ink)]">DELETE</strong> to confirm
                    </label>
                    <input
                      required
                      type="text"
                      value={deleteConfirmText}
                      onChange={(e) => setDeleteConfirmText(e.target.value)}
                      placeholder="DELETE"
                      autoComplete="off"
                      spellCheck={false}
                      className="fv-input w-full px-3 py-2 font-mono text-[12.5px] tracking-wider"
                    />
                  </div>

                  <div className="flex items-center justify-end gap-2 pt-2">
                    <button
                      type="button"
                      onClick={closeDeleteModal}
                      disabled={deleteBusy}
                      className="fv-btn-secondary px-4 py-2 text-[12.5px] disabled:opacity-40"
                    >
                      Cancel
                    </button>
                    <button
                      type="submit"
                      disabled={deleteBusy || !deletePassword || deleteConfirmText.trim().toUpperCase() !== 'DELETE'}
                      style={{
                        backgroundColor: 'var(--fv-danger)',
                        color: '#ffffff',
                      }}
                      className="inline-flex items-center gap-1.5 rounded-lg px-4 py-2 text-[12.5px] font-semibold transition hover:brightness-110 disabled:cursor-not-allowed disabled:opacity-45"
                    >
                      {deleteBusy ? <Loader2 className="h-4 w-4 animate-spin" /> : <Trash2 className="h-4 w-4" />}
                      {deleteBusy ? 'Deleting Everything…' : 'Permanently Delete Everything'}
                    </button>
                  </div>
                </form>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}

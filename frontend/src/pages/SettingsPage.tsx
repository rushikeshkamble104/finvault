import { useEffect, useState } from 'react';
import { Archive, KeyRound, Moon, ShieldAlert, Sun } from 'lucide-react';
import { api, EncryptedBackupRow, SecurityAuditEvent } from '../api/client';

interface SettingsPageProps {
  dark: boolean;
  hasPin: boolean;
  onToggleTheme: () => void;
  onPinUpdated: (hasPin: boolean) => void;
  onLockdown: () => void;
}

export function SettingsPage({ dark, hasPin, onToggleTheme, onPinUpdated, onLockdown }: SettingsPageProps) {
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPin, setNewPin] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [audit, setAudit] = useState<SecurityAuditEvent[]>([]);
  const [backups, setBackups] = useState<EncryptedBackupRow[]>([]);
  const [msg, setMsg] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);

  const loadMeta = () => {
    api.getSecurityAudit(30).then(setAudit).catch(() => {});
    api.listEncryptedBackups().then(setBackups).catch(() => {});
  };

  useEffect(() => {
    loadMeta();
  }, []);

  return (
    <div className="space-y-5">
      {msg && <div className="rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-4 py-2.5 text-[12.5px] text-emerald-500">{msg}</div>}
      {err && <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-4 py-2.5 text-[12.5px] text-rose-500">{err}</div>}

      <div className="fv-card flex items-center justify-between p-5">
        <div>
          <h2 className="text-[15px] font-semibold">Appearance</h2>
          <p className="text-[12px] text-[var(--fv-ink-muted)]">Switch between warm editorial Light &amp; Dark themes.</p>
        </div>
        <button onClick={onToggleTheme} className="fv-btn-secondary inline-flex items-center gap-2 px-3.5 py-2 text-[12.5px]">
          {dark ? <Sun className="h-4 w-4 text-[var(--fv-gold)]" /> : <Moon className="h-4 w-4" />}
          {dark ? 'Switch to Light' : 'Switch to Dark'}
        </button>
      </div>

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
          <p className="text-[12px] text-[var(--fv-ink-muted)]">Save an encrypted `.fvault` snapshot or revoke all active device sessions immediately.</p>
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
    </div>
  );
}

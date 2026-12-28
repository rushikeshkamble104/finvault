import { useEffect, useState } from 'react';
import { CreditCard, Download, Eye, EyeOff, KeyRound, Lock, RefreshCw, ShieldCheck, Trash2, Unlock } from 'lucide-react';
import { api, humanizeCode } from '../api/client';
import { DetectedCard, VaultReadiness, VaultSecretLabel } from '../types/finance';

interface VaultPageProps {
  vaultInitialized: boolean;
  vaultUnlocked: boolean;
  readiness: VaultReadiness | null;
  cards: DetectedCard[];
  onDataChanged: () => void;
}

export function VaultPage({ vaultInitialized, vaultUnlocked, readiness, cards, onDataChanged }: VaultPageProps) {
  const [passphrase, setPassphrase] = useState('');
  const [secrets, setSecrets] = useState<VaultSecretLabel[]>([]);
  const [revealed, setRevealed] = useState<Record<number, string>>({});
  const [fullName, setFullName] = useState('');
  const [dob, setDob] = useState('');
  const [pan, setPan] = useState('');
  const [mobile, setMobile] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const loadSecrets = () => {
    if (vaultUnlocked) api.getVaultSecrets().then(setSecrets).catch(() => setSecrets([]));
    else setSecrets([]);
  };

  useEffect(() => {
    loadSecrets();
  }, [vaultUnlocked]);

  const handleUnlockOrInit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErr(null);
    setMsg(null);
    try {
      if (vaultInitialized) await api.unlockVault(passphrase);
      else await api.initVault(passphrase);
      setPassphrase('');
      onDataChanged();
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Vault action failed');
    } finally {
      setBusy(false);
    }
  };

  const handleExport = async () => {
    try {
      const bundle = await api.exportEncryptedVault();
      const json = JSON.stringify(bundle, null, 2);
      if (window.finvaultDesktop?.saveVaultBundle) {
        const res = await window.finvaultDesktop.saveVaultBundle(json);
        if (res.saved) setMsg(`Saved encrypted backup ${res.path || 'finvault-backup.fvault'}`);
      } else {
        const blob = new Blob([json], { type: 'application/json' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'finvault-backup.fvault';
        a.click();
        URL.revokeObjectURL(url);
        setMsg('Exported encrypted .fvault-v1 bundle.');
      }
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Export failed');
    }
  };

  return (
    <div className="space-y-5">
      <div className="fv-card p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            {vaultUnlocked ? <Unlock className="h-5 w-5 text-[var(--fv-accent)]" /> : <Lock className="h-5 w-5 text-[var(--fv-gold)]" />}
            <div>
              <h2 className="text-[16px] font-semibold">AES-256-GCM Credentials &amp; Identity Vault</h2>
              <p className="text-[12px] text-[var(--fv-ink-muted)]">
                {vaultUnlocked ? 'Unlocked in RAM only (PBKDF2 600k iterations, 15m idle auto-lock).' : 'Unlock with your master passphrase to unlock PDFs and manage secrets.'}
              </p>
            </div>
          </div>
          {vaultUnlocked && (
            <div className="flex gap-2">
              <button onClick={() => api.scanVaultFromMail().then((r) => { setMsg(`Synced ${r.pdfsSyncedToVaultDb} PDFs & ${r.cardsDiscovered} cards.`); onDataChanged(); })} className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
                <RefreshCw className="h-3.5 w-3.5" /> Scan From Mail
              </button>
              <button onClick={handleExport} className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
                <Download className="h-3.5 w-3.5" /> Export .fvault
              </button>
              <button onClick={() => api.lockVault().then(onDataChanged)} className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
                <Lock className="h-3.5 w-3.5" /> Lock Vault
              </button>
            </div>
          )}
        </div>

        {msg && <div className="mt-3 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-[12px] text-emerald-500">{msg}</div>}
        {err && <div className="mt-3 rounded-xl border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-rose-500">{err}</div>}

        {!vaultUnlocked && (
          <form onSubmit={handleUnlockOrInit} className="mt-4 flex flex-wrap gap-2">
            <input required minLength={8} type="password" value={passphrase} onChange={(e) => setPassphrase(e.target.value)} placeholder="Master Passphrase (8+ chars)" className="fv-input min-w-[260px] flex-1 px-3 py-2 text-[13px]" />
            <button type="submit" disabled={busy} className="fv-btn-primary inline-flex items-center gap-2 px-4 py-2 text-[13px]">
              <KeyRound className="h-4 w-4" /> {vaultInitialized ? 'Unlock Vault' : 'Initialize Vault'}
            </button>
          </form>
        )}
      </div>

      {vaultUnlocked && (
        <>
          <div className="fv-card p-5">
            <div className="mb-3 flex items-center justify-between">
              <div className="flex items-center gap-2 text-[14px] font-semibold">
                <ShieldCheck className="h-4 w-4 text-[var(--fv-accent)]" /> Personal Identity (for Statement Unlocking)
              </div>
              {readiness?.hasName && (
                <span className="text-[12px] text-[var(--fv-accent)]">{readiness.fullName} · DOB {readiness.dobMasked} · Mobile {readiness.mobileMasked}</span>
              )}
            </div>
            <form
              onSubmit={async (e) => {
                e.preventDefault();
                await api.saveVaultSecret({
                  label: 'PERSONAL_IDENTITY',
                  bankName: 'ALL',
                  productName: 'IDENTITY',
                  secretJson: JSON.stringify({ fullName, dob, pan, mobileNumber: mobile }),
                });
                setMsg('Saved Personal Identity to encrypted vault.');
                setFullName(''); setDob(''); setPan(''); setMobile('');
                loadSecrets(); onDataChanged();
              }}
              className="grid grid-cols-1 gap-2.5 sm:grid-cols-4"
            >
              <input required value={fullName} onChange={(e) => setFullName(e.target.value)} placeholder="Full Name" className="fv-input px-3 py-2 text-[12.5px]" />
              <input required value={dob} onChange={(e) => setDob(e.target.value)} placeholder="DOB (DDMMYYYY)" className="fv-input px-3 py-2 text-[12.5px]" />
              <input value={pan} onChange={(e) => setPan(e.target.value.toUpperCase())} placeholder="PAN (optional)" className="fv-input px-3 py-2 text-[12.5px]" />
              <input value={mobile} onChange={(e) => setMobile(e.target.value)} placeholder="Mobile Number" className="fv-input px-3 py-2 text-[12.5px]" />
              <button type="submit" className="fv-btn-primary sm:col-span-4 py-2 text-[12.5px]">Encrypt &amp; Save Identity</button>
            </form>
          </div>

          {cards.length > 0 && (
            <div className="fv-card p-5">
              <div className="mb-3 flex items-center gap-2 text-[14px] font-semibold">
                <CreditCard className="h-4 w-4 text-[var(--fv-gold)]" /> Detected Cards ({cards.length})
              </div>
              <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                {cards.map((c, i) => (
                  <div key={i} className="fv-subcard p-3 text-[12px]">
                    <div className="font-semibold">{humanizeCode(c.issuer)} · **{c.last4}</div>
                    <div className="text-[11px] text-[var(--fv-ink-muted)]">{c.cardName || 'Credit Card'} · {c.periodYm || ''}</div>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className="fv-card p-5">
            <div className="mb-3 text-[14px] font-semibold">Stored Encrypted Secrets ({secrets.length})</div>
            <div className="space-y-2">
              {secrets.map((s) => (
                <div key={s.id} className="fv-subcard flex items-center justify-between gap-2 px-3.5 py-2.5 text-[12.5px]">
                  <div className="min-w-0">
                    <div className="font-medium">{s.label}</div>
                    {revealed[s.id] ? (
                      <pre className="mt-1 overflow-x-auto text-[11px]">{revealed[s.id]}</pre>
                    ) : (
                      <div className="text-[11px] text-[var(--fv-ink-muted)]">{s.bank_name} · {s.product_name}</div>
                    )}
                  </div>
                  <div className="flex shrink-0 gap-1.5">
                    <button
                      onClick={async () => {
                        if (revealed[s.id]) {
                          setRevealed((p) => { const n = { ...p }; delete n[s.id]; return n; });
                        } else {
                          const r = await api.revealVaultSecret(s.id);
                          setRevealed((p) => ({ ...p, [s.id]: JSON.stringify(r.fields, null, 2) }));
                        }
                      }}
                      className="fv-btn-secondary p-1.5"
                    >
                      {revealed[s.id] ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    </button>
                    <button onClick={() => api.deleteVaultSecret(s.id).then(loadSecrets)} className="fv-btn-secondary p-1.5 text-rose-500">
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  </div>
                </div>
              ))}
            </div>
          </div>
        </>
      )}
    </div>
  );
}

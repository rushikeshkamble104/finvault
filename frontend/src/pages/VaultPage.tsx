import { useEffect, useMemo, useState } from 'react';
import { CreditCard, Download, Eye, EyeOff, KeyRound, Loader2, Lock, ShieldCheck, Trash2, Unlock, X } from 'lucide-react';
import { api } from '../api/client';
import { CardStack } from '../components/CardStack';
import { DetectedCard, VaultReadiness, VaultSecretLabel } from '../types/finance';

interface VaultPageProps {
  vaultInitialized: boolean;
  vaultUnlocked: boolean;
  readiness: VaultReadiness | null;
  cards: DetectedCard[];
  onDataChanged: () => void;
}

interface CardFormState {
  existingLabel: string | null;
  existingExtra: Record<string, unknown>;
  issuer: string;
  cardName: string;
  cardholderName: string;
  network: string;
  cardNumber: string;
  cardLast4: string;
  expiry: string;
  cvv: string;
  pin: string;
  creditLimit: string;
  billingDay: string;
  customPassword: string;
}

const KNOWN_ISSUERS = [
  'HDFC_Bank',
  'Axis_Bank',
  'ICICI_Bank',
  'AU_Bank',
  'HSBC',
  'IDFC_FIRST',
  'SBI',
  'Federal_Bank_Scapia',
  'Kotak_Bank',
  'SBM_Bank',
];

function sanitizeSegment(raw: string): string {
  return raw.trim().replace(/[^a-zA-Z0-9]+/g, '_').replace(/^_+|_+$/g, '') || 'CARD';
}

function formatCardDigits(raw: string): string {
  const digits = raw.replace(/\D/g, '').slice(0, 19);
  return digits.replace(/(.{4})/g, '$1 ').trim();
}

function formatExpiry(raw: string): string {
  const digits = raw.replace(/\D/g, '').slice(0, 4);
  if (digits.length <= 2) return digits;
  return `${digits.slice(0, 2)}/${digits.slice(2)}`;
}

function isCardSecret(s: VaultSecretLabel): boolean {
  const prod = (s.product_name || '').toUpperCase();
  const lbl = (s.label || '').toUpperCase();
  return prod === 'CREDIT_CARD' || prod === 'DEBIT_CARD' || prod === 'CARD' || lbl.startsWith('CARD_');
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

  const [cardModalOpen, setCardModalOpen] = useState(false);
  const [cardForm, setCardForm] = useState<CardFormState | null>(null);
  const [cardSaving, setCardSaving] = useState(false);
  const [cardErr, setCardErr] = useState<string | null>(null);
  const [showCvv, setShowCvv] = useState(false);
  const [showPin, setShowPin] = useState(false);
  const [showPdfPw, setShowPdfPw] = useState(false);

  const loadSecrets = () => {
    if (vaultUnlocked) api.getVaultSecrets().then(setSecrets).catch(() => setSecrets([]));
    else {
      setSecrets([]);
      setRevealed({});
      setCardModalOpen(false);
      setCardForm(null);
    }
  };

  useEffect(() => {
    loadSecrets();
  }, [vaultUnlocked]);

  useEffect(() => {
    if (!cardModalOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !cardSaving) {
        setCardModalOpen(false);
        setCardForm(null);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [cardModalOpen, cardSaving]);

  const { walletCards, secretIdMap } = useMemo(() => {
    const idMap: Record<string, number> = {};
    const cardSecrets = secrets.filter(isCardSecret);
    const matchedSecretIds = new Set<number>();

    const merged: DetectedCard[] = cards.map((c) => {
      const bankNorm = sanitizeSegment(c.issuer || '').toLowerCase();
      const match = cardSecrets.find((s) => {
        const sBank = sanitizeSegment(s.bank_name || '').toLowerCase();
        const sLast4 = s.summary?.cardLast4 || '';
        return sBank === bankNorm && Boolean(c.last4) && sLast4 === c.last4;
      });
      if (!match) return c;
      matchedSecretIds.add(match.id);
      idMap[`${c.issuer}_${c.last4}`] = match.id;
      return {
        ...c,
        secretId: match.id,
        autoSaved: true,
        cardName: c.cardName || match.summary?.cardName,
        network: c.network || match.summary?.network,
        hasFullCard: Boolean(match.summary?.hasFullCard),
        hasExpiry: Boolean(match.summary?.hasExpiry),
        hasCvv: Boolean(match.summary?.hasCvv),
        creditLimit: Number(c.creditLimit ?? 0) > 0 ? c.creditLimit : match.summary?.creditLimit,
      };
    });

    for (const s of cardSecrets) {
      if (matchedSecretIds.has(s.id)) continue;
      const issuer = s.bank_name || 'Other_Bank';
      const last4 = s.summary?.cardLast4 || '';
      idMap[`${issuer}_${last4}`] = s.id;
      merged.push({
        issuer,
        last4,
        cardName: s.summary?.cardName || s.label,
        secretId: s.id,
        network: s.summary?.network,
        creditLimit: s.summary?.creditLimit,
        hasFullCard: Boolean(s.summary?.hasFullCard),
        hasExpiry: Boolean(s.summary?.hasExpiry),
        hasCvv: Boolean(s.summary?.hasCvv),
        autoSaved: true,
        source: 'VAULT_MANUAL',
      });
    }

    // Show saved Vault cards first, then statement-backed cards, then locked/unparsed cards
    merged.sort((a, b) => {
      const score = (c: DetectedCard) =>
        (c.autoSaved ? 4 : 0) + (c.source === 'STATEMENT' ? 2 : 0) + (Number(c.creditLimit ?? 0) > 0 ? 1 : 0);
      return score(b) - score(a);
    });

    return { walletCards: merged, secretIdMap: idMap };
  }, [cards, secrets]);

  const openAddCardModal = () => {
    setCardErr(null);
    setShowCvv(false);
    setShowPin(false);
    setShowPdfPw(false);
    setCardForm({
      existingLabel: null,
      existingExtra: {},
      issuer: 'HDFC_Bank',
      cardName: '',
      cardholderName: readiness?.fullName || '',
      network: 'Visa',
      cardNumber: '',
      cardLast4: '',
      expiry: '',
      cvv: '',
      pin: '',
      creditLimit: '',
      billingDay: '',
      customPassword: '',
    });
    setCardModalOpen(true);
  };

  const openEditCardModal = (card: DetectedCard, secretId?: number, fields?: Record<string, string>) => {
    setCardErr(null);
    setShowCvv(false);
    setShowPin(false);
    setShowPdfPw(false);
    const existingSecret = secretId ? secrets.find((s) => s.id === secretId) : undefined;
    const knownKeys = new Set([
      'cardNumber', 'cardLast4', 'cardName', 'cardholderName', 'network',
      'expiry', 'cvv', 'pin', 'creditLimit', 'billingDay', 'customPassword',
    ]);
    const extra: Record<string, unknown> = {};
    if (fields) {
      Object.entries(fields).forEach(([k, v]) => {
        if (!knownKeys.has(k)) extra[k] = v;
      });
    }
    const rawNum = fields?.cardNumber ? String(fields.cardNumber) : '';
    setCardForm({
      existingLabel: existingSecret?.label ?? null,
      existingExtra: extra,
      issuer: existingSecret?.bank_name || card.issuer || 'Other_Bank',
      cardName: fields?.cardName || card.cardName || '',
      cardholderName: fields?.cardholderName || readiness?.fullName || '',
      network: fields?.network || card.network || 'Visa',
      cardNumber: formatCardDigits(rawNum),
      cardLast4: fields?.cardLast4 || card.last4 || '',
      expiry: fields?.expiry ? formatExpiry(String(fields.expiry)) : '',
      cvv: fields?.cvv ? String(fields.cvv) : '',
      pin: fields?.pin ? String(fields.pin) : '',
      creditLimit: fields?.creditLimit != null && String(fields.creditLimit) !== ''
        ? String(fields.creditLimit)
        : (Number(card.creditLimit ?? 0) > 0 ? String(card.creditLimit) : ''),
      billingDay: fields?.billingDay != null ? String(fields.billingDay) : '',
      customPassword: fields?.customPassword ? String(fields.customPassword) : '',
    });
    setCardModalOpen(true);
  };

  const handleSaveCard = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!cardForm) return;
    const issuerClean = cardForm.issuer.trim() || 'Other_Bank';
    const digits = cardForm.cardNumber.replace(/\D/g, '');
    const last4 = digits.length >= 4 ? digits.slice(-4) : cardForm.cardLast4.replace(/\D/g, '').slice(-4);
    const expClean = cardForm.expiry.trim();
    const cvvDigits = cardForm.cvv.replace(/\D/g, '');

    if (digits && digits.length < 12) {
      setCardErr('Enter a valid card number (12–19 digits), or leave it blank and enter just the last 4 digits.');
      return;
    }
    if (expClean && !/^(0[1-9]|1[0-2])\/\d{2}$/.test(expClean)) {
      setCardErr('Expiry must be in MM/YY format (e.g. 08/29).');
      return;
    }
    if (cvvDigits && (cvvDigits.length < 3 || cvvDigits.length > 4)) {
      setCardErr('CVV must be 3 or 4 digits.');
      return;
    }

    const label = cardForm.existingLabel
      || `CARD_${sanitizeSegment(issuerClean).toUpperCase()}_${last4 || sanitizeSegment(cardForm.cardName || 'NEW').toUpperCase()}`;

    const payload: Record<string, unknown> = { ...cardForm.existingExtra };
    if (cardForm.cardName.trim()) payload.cardName = cardForm.cardName.trim();
    if (cardForm.cardholderName.trim()) payload.cardholderName = cardForm.cardholderName.trim();
    if (cardForm.network.trim()) payload.network = cardForm.network.trim();
    if (digits) payload.cardNumber = digits;
    if (last4) payload.cardLast4 = last4;
    if (expClean) payload.expiry = expClean;
    if (cvvDigits) payload.cvv = cvvDigits;
    if (cardForm.pin.replace(/\D/g, '')) payload.pin = cardForm.pin.replace(/\D/g, '');
    if (cardForm.creditLimit.trim() && Number(cardForm.creditLimit) > 0) {
      payload.creditLimit = Number(cardForm.creditLimit);
    }
    if (cardForm.billingDay.trim()) {
      const bd = Number(cardForm.billingDay);
      if (Number.isFinite(bd) && bd >= 1 && bd <= 31) payload.billingDay = Math.round(bd);
    }
    if (cardForm.customPassword.trim()) payload.customPassword = cardForm.customPassword.trim();

    setCardSaving(true);
    setCardErr(null);
    try {
      await api.saveVaultSecret({
        label,
        bankName: issuerClean,
        productName: 'CREDIT_CARD',
        secretJson: JSON.stringify(payload),
      });
      setCardModalOpen(false);
      setCardForm(null);
      setMsg(`Encrypted & saved ${cardForm.cardName.trim() || issuerClean}${last4 ? ` (**${last4})` : ''} to Vault.`);
      loadSecrets();
      onDataChanged();
    } catch (ex) {
      setCardErr(ex instanceof Error ? ex.message : 'Unable to save card to Vault');
    } finally {
      setCardSaving(false);
    }
  };

  const handleDeleteCard = async (secretId: number, label: string) => {
    if (!window.confirm(`Remove saved Vault details for "${label}"? Your statement history stays intact.`)) return;
    try {
      await api.deleteVaultSecret(secretId);
      setMsg(`Removed saved Vault entry for ${label}.`);
      loadSecrets();
      onDataChanged();
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Unable to delete card secret');
    }
  };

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

  const nonCardSecrets = secrets.filter((s) => !isCardSecret(s));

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
              <button onClick={handleExport} className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
                <Download className="h-3.5 w-3.5" /> Export .fvault
              </button>
              <button onClick={() => api.lockVault().then(onDataChanged)} className="fv-btn-gold inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
                <Lock className="h-3.5 w-3.5" /> Lock Vault
              </button>
            </div>
          )}
        </div>

        {msg && <div className="mt-3 rounded-xl border border-[var(--fv-gold)]/35 bg-[var(--fv-gold-soft)] px-3 py-2 text-[12px] text-[var(--fv-gold)]">{msg}</div>}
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
            <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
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

          <CardStack
            cards={walletCards}
            title="Vault Card Wallet"
            secretIdMap={secretIdMap}
            allowReveal
            onAddCard={openAddCardModal}
            onEditCard={openEditCardModal}
            onDeleteCard={handleDeleteCard}
          />

          <div className="fv-card p-5">
            <div className="mb-3 flex items-center justify-between">
              <div className="text-[14px] font-semibold">Other Encrypted Secrets ({nonCardSecrets.length})</div>
              <span className="text-[11.5px] text-[var(--fv-ink-muted)]">Cards are managed in Vault Card Wallet above ({secrets.length - nonCardSecrets.length} saved)</span>
            </div>
            {nonCardSecrets.length === 0 ? (
              <div className="text-[12px] text-[var(--fv-ink-muted)]">No non-card secrets stored yet.</div>
            ) : (
              <div className="space-y-2">
                {nonCardSecrets.map((s) => (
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
            )}
          </div>
        </>
      )}

      {/* Full Card Details Modal */}
      {cardModalOpen && cardForm && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4 backdrop-blur-sm"
          onClick={(e) => {
            if (e.target === e.currentTarget && !cardSaving) {
              setCardModalOpen(false);
              setCardForm(null);
            }
          }}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-labelledby="fv-card-modal-title"
            className="fv-card max-h-[90vh] w-full max-w-[540px] space-y-4 overflow-y-auto p-6 shadow-2xl"
          >
            <div className="flex items-start justify-between gap-3">
              <div className="flex items-center gap-2.5">
                <div
                  style={{ backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }}
                  className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl"
                >
                  <CreditCard className="h-5 w-5" />
                </div>
                <div>
                  <h3 id="fv-card-modal-title" className="text-[15.5px] font-semibold">
                    {cardForm.existingLabel ? 'Edit Saved Card Details' : 'Save Card to Vault'}
                  </h3>
                  <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                    Encrypted with AES-256-GCM before saving. Plaintext stays in RAM only while unlocked.
                  </p>
                </div>
              </div>
              <button
                type="button"
                onClick={() => { if (!cardSaving) { setCardModalOpen(false); setCardForm(null); } }}
                aria-label="Close modal"
                className="rounded-lg p-1 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>

            {cardErr && (
              <div
                role="alert"
                style={{ backgroundColor: 'var(--fv-danger-soft)', borderColor: 'var(--fv-danger)', color: 'var(--fv-danger)' }}
                className="rounded-xl border px-3.5 py-2 text-[12px]"
              >
                {cardErr}
              </div>
            )}

            <form onSubmit={handleSaveCard} className="space-y-3 text-[12.5px]">
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Issuer / Bank</label>
                  <input
                    required
                    list="fv-card-issuers"
                    value={cardForm.issuer}
                    onChange={(e) => setCardForm({ ...cardForm, issuer: e.target.value })}
                    placeholder="HDFC_Bank"
                    className="fv-input w-full px-3 py-2"
                  />
                  <datalist id="fv-card-issuers">
                    {KNOWN_ISSUERS.map((b) => <option key={b} value={b} />)}
                  </datalist>
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Card Name</label>
                  <input
                    required
                    value={cardForm.cardName}
                    onChange={(e) => setCardForm({ ...cardForm, cardName: e.target.value })}
                    placeholder="e.g. Tata Neu Plus"
                    className="fv-input w-full px-3 py-2"
                  />
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <div className="sm:col-span-2">
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Cardholder Name</label>
                  <input
                    value={cardForm.cardholderName}
                    onChange={(e) => setCardForm({ ...cardForm, cardholderName: e.target.value })}
                    placeholder="Name printed on card"
                    className="fv-input w-full px-3 py-2"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Network</label>
                  <select
                    value={cardForm.network}
                    onChange={(e) => setCardForm({ ...cardForm, network: e.target.value })}
                    className="fv-input w-full px-2.5 py-2"
                  >
                    <option value="Visa">Visa</option>
                    <option value="Mastercard">Mastercard</option>
                    <option value="RuPay">RuPay</option>
                    <option value="Amex">Amex</option>
                    <option value="Diners">Diners</option>
                  </select>
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-4">
                <div className="sm:col-span-3">
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Full Card Number</label>
                  <input
                    autoComplete="off"
                    inputMode="numeric"
                    value={cardForm.cardNumber}
                    onChange={(e) => {
                      const formatted = formatCardDigits(e.target.value);
                      const digits = formatted.replace(/\D/g, '');
                      setCardForm({
                        ...cardForm,
                        cardNumber: formatted,
                        cardLast4: digits.length >= 4 ? digits.slice(-4) : cardForm.cardLast4,
                      });
                    }}
                    placeholder="4532 •••• •••• ••••"
                    className="fv-input w-full px-3 py-2 font-mono tracking-wider"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Last 4</label>
                  <input
                    maxLength={4}
                    inputMode="numeric"
                    value={cardForm.cardLast4}
                    onChange={(e) => setCardForm({ ...cardForm, cardLast4: e.target.value.replace(/\D/g, '').slice(0, 4) })}
                    placeholder="1234"
                    className="fv-input w-full px-3 py-2 font-mono"
                  />
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Expiry (MM/YY)</label>
                  <input
                    autoComplete="off"
                    inputMode="numeric"
                    maxLength={5}
                    value={cardForm.expiry}
                    onChange={(e) => setCardForm({ ...cardForm, expiry: formatExpiry(e.target.value) })}
                    placeholder="08/29"
                    className="fv-input w-full px-3 py-2 font-mono"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">CVV (3–4 digits)</label>
                  <div className="relative">
                    <input
                      autoComplete="off"
                      inputMode="numeric"
                      maxLength={4}
                      type={showCvv ? 'text' : 'password'}
                      value={cardForm.cvv}
                      onChange={(e) => setCardForm({ ...cardForm, cvv: e.target.value.replace(/\D/g, '').slice(0, 4) })}
                      placeholder="•••"
                      className="fv-input w-full py-2 pl-3 pr-9 font-mono"
                    />
                    <button type="button" onClick={() => setShowCvv((v) => !v)} className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]">
                      {showCvv ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    </button>
                  </div>
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Card PIN (optional)</label>
                  <div className="relative">
                    <input
                      autoComplete="off"
                      inputMode="numeric"
                      maxLength={6}
                      type={showPin ? 'text' : 'password'}
                      value={cardForm.pin}
                      onChange={(e) => setCardForm({ ...cardForm, pin: e.target.value.replace(/\D/g, '').slice(0, 6) })}
                      placeholder="••••"
                      className="fv-input w-full py-2 pl-3 pr-9 font-mono"
                    />
                    <button type="button" onClick={() => setShowPin((v) => !v)} className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]">
                      {showPin ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    </button>
                  </div>
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Credit Limit (₹)</label>
                  <input
                    inputMode="numeric"
                    value={cardForm.creditLimit}
                    onChange={(e) => setCardForm({ ...cardForm, creditLimit: e.target.value.replace(/[^\d.]/g, '') })}
                    placeholder="Optional"
                    className="fv-input w-full px-3 py-2"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">Billing Day (1–31)</label>
                  <input
                    inputMode="numeric"
                    maxLength={2}
                    value={cardForm.billingDay}
                    onChange={(e) => setCardForm({ ...cardForm, billingDay: e.target.value.replace(/\D/g, '').slice(0, 2) })}
                    placeholder="Optional"
                    className="fv-input w-full px-3 py-2"
                  />
                </div>
                <div>
                  <label className="mb-1 block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">PDF Password (opt.)</label>
                  <div className="relative">
                    <input
                      autoComplete="off"
                      type={showPdfPw ? 'text' : 'password'}
                      value={cardForm.customPassword}
                      onChange={(e) => setCardForm({ ...cardForm, customPassword: e.target.value })}
                      placeholder="Statement unlock"
                      className="fv-input w-full py-2 pl-3 pr-9"
                    />
                    <button type="button" onClick={() => setShowPdfPw((v) => !v)} className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]">
                      {showPdfPw ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    </button>
                  </div>
                </div>
              </div>

              <div className="flex items-center justify-end gap-2 border-t border-[var(--fv-border)] pt-3">
                <button
                  type="button"
                  disabled={cardSaving}
                  onClick={() => { setCardModalOpen(false); setCardForm(null); }}
                  className="fv-btn-secondary px-4 py-2 text-[12.5px]"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  disabled={cardSaving}
                  className="fv-btn-primary inline-flex items-center gap-1.5 px-4 py-2 text-[12.5px]"
                >
                  {cardSaving ? <Loader2 className="h-4 w-4 animate-spin" /> : <Lock className="h-3.5 w-3.5" />}
                  {cardSaving ? 'Encrypting…' : 'Encrypt & Save Card'}
                </button>
              </div>
            </form>
          </div>
        </div>
      )}
    </div>
  );
}

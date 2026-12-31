import { useEffect, useMemo, useState } from 'react';
import { CreditCard, Download, Eye, EyeOff, FileText, KeyRound, Loader2, Lock, ShieldCheck, Trash2, Unlock, User, Wifi, X } from 'lucide-react';
import { api } from '../api/client';
import { CardStack, getCardTheme } from '../components/CardStack';
import { VaultDocumentsPanel } from '../components/VaultDocumentsPanel';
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
  const lbl = (s.label || '').toUpperCase();
  if (lbl.startsWith('PDF_PW_') || lbl === 'PERSONAL_IDENTITY' || lbl === 'PRIMARY_PROFILE') {
    return false;
  }
  const prod = (s.product_name || '').toUpperCase();
  return prod === 'CREDIT_CARD' || prod === 'DEBIT_CARD' || prod === 'CARD' || lbl.startsWith('CARD_');
}

function isPersonalIdentitySecret(s: VaultSecretLabel): boolean {
  return (s.label || '').toUpperCase() === 'PERSONAL_IDENTITY';
}

const SECRET_FIELD_LABELS: Record<string, string> = {
  fullName: 'Full Name',
  dob: 'Date of Birth',
  pan: 'PAN',
  mobileNumber: 'Mobile Number',
  customerId: 'Customer ID',
  accountNumber: 'Account Number',
  accountLast4: 'Account Last 4',
  cardNumber: 'Card Number',
  cardLast4: 'Card Last 4',
  customPassword: 'Password',
  customPasswords: 'Passwords',
};

function prettySecretKey(key: string): string {
  if (SECRET_FIELD_LABELS[key]) return SECRET_FIELD_LABELS[key];
  return key
    .replace(/_/g, ' ')
    .replace(/([a-z])([A-Z])/g, '$1 $2')
    .replace(/\b\w/g, (ch) => ch.toUpperCase());
}

function formatSecretValue(key: string, value: unknown): string {
  if (value == null) return '—';
  if (Array.isArray(value)) return value.map((v) => String(v)).join(', ');
  const s = String(value).trim();
  if (!s) return '—';
  if (key === 'dob' && /^\d{8}$/.test(s)) {
    return `${s.slice(0, 2)} / ${s.slice(2, 4)} / ${s.slice(4, 8)}`;
  }
  return s;
}

export function VaultPage({ vaultInitialized, vaultUnlocked, readiness, cards, onDataChanged }: VaultPageProps) {
  const [passphrase, setPassphrase] = useState('');
  const [showPassphrase, setShowPassphrase] = useState(false);
  const [secrets, setSecrets] = useState<VaultSecretLabel[]>([]);
  const [revealed, setRevealed] = useState<Record<number, Record<string, unknown>>>({});
  const [identityRevealed, setIdentityRevealed] = useState<Record<string, unknown> | null>(null);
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
  const [activeTab, setActiveTab] = useState<'WALLET' | 'DOCUMENTS' | 'PERSONAL'>('WALLET');
  const [docsInitialTab, setDocsInitialTab] = useState<'LOCKED' | 'UNLOCKED' | 'ALL' | 'BREAKDOWN'>('LOCKED');

  useEffect(() => {
    try {
      const focus = window.sessionStorage.getItem('fv_focus_vault_docs');
      if (focus) {
        window.sessionStorage.removeItem('fv_focus_vault_docs');
        setActiveTab('DOCUMENTS');
        if (focus === 'LOCKED' || focus === 'UNLOCKED' || focus === 'ALL' || focus === 'BREAKDOWN') {
          setDocsInitialTab(focus);
        }
      }
    } catch {
      // ignore storage errors
    }
  }, []);

  const loadSecrets = () => {
    if (vaultUnlocked) api.getVaultSecrets().then(setSecrets).catch(() => setSecrets([]));
    else {
      setSecrets([]);
      setRevealed({});
      setIdentityRevealed(null);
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
        setMsg('Encrypted vault backup exported.');
      }
    } catch (ex) {
      setErr(ex instanceof Error ? ex.message : 'Export failed');
    }
  };

  const personalIdentitySecret = secrets.find(isPersonalIdentitySecret);
  const nonCardSecrets = secrets.filter((s) => !isCardSecret(s) && !isPersonalIdentitySecret(s));

  return (
    <div className="space-y-5">
      <div className="fv-card p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-3">
            {vaultUnlocked ? <Unlock className="h-5 w-5 text-[var(--fv-profit)]" /> : <Lock className="h-5 w-5 text-[var(--fv-gold)]" />}
            <div>
              <h2 className="text-[16px] font-semibold">Vault</h2>
              <p className="text-[12px] text-[var(--fv-ink-muted)]">
                {vaultUnlocked ? 'Unlocked' : 'Locked'}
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
            <div className="relative min-w-[260px] flex-1">
              <input
                required
                minLength={8}
                type={showPassphrase ? 'text' : 'password'}
                value={passphrase}
                onChange={(e) => setPassphrase(e.target.value)}
                placeholder="Master Passphrase (8+ chars)"
                className="fv-input w-full py-2 pl-3 pr-9 text-[13px]"
              />
              <button
                type="button"
                onClick={() => setShowPassphrase((v) => !v)}
                aria-label={showPassphrase ? 'Hide passphrase' : 'Show passphrase'}
                className="absolute right-2.5 top-1/2 -translate-y-1/2 text-[var(--fv-ink-muted)] hover:text-[var(--fv-ink)]"
              >
                {showPassphrase ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
              </button>
            </div>
            <button type="submit" disabled={busy} className="fv-btn-primary inline-flex items-center gap-2 px-4 py-2 text-[13px]">
              <KeyRound className="h-4 w-4" /> {vaultInitialized ? 'Unlock Vault' : 'Initialize Vault'}
            </button>
          </form>
        )}
      </div>

      {/* Vault Section Selector */}
      <div role="tablist" aria-label="Vault sections" className="fv-card flex flex-wrap gap-1.5 p-1.5 w-fit">
        {([
          ['WALLET', 'Wallet', CreditCard],
          ['DOCUMENTS', 'Documents', FileText],
          ['PERSONAL', 'Personal Details', User],
        ] as const).map(([key, label, Icon]) => {
          const active = activeTab === key;
          return (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => setActiveTab(key)}
              className={`inline-flex items-center gap-2 rounded-xl px-4 py-2 text-[13px] font-medium transition ${
                active
                  ? 'bg-[var(--fv-gold-soft)] text-[var(--fv-gold)] ring-1 ring-[var(--fv-gold)]/40'
                  : 'text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]'
              }`}
            >
              <Icon className="h-4 w-4" />
              {label}
            </button>
          );
        })}
      </div>

      {activeTab === 'WALLET' && (
        vaultUnlocked ? (
          <CardStack
            cards={walletCards}
            title="Wallet"
            secretIdMap={secretIdMap}
            allowReveal
            onAddCard={openAddCardModal}
            onEditCard={openEditCardModal}
            onDeleteCard={handleDeleteCard}
          />
        ) : (
          <div className="fv-card flex items-center gap-3 p-5">
            <Lock className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)]" />
            <span className="text-[13px] text-[var(--fv-ink-muted)]">Unlock Vault to view cards.</span>
          </div>
        )
      )}

      {activeTab === 'DOCUMENTS' && (
        <VaultDocumentsPanel
          vaultUnlocked={vaultUnlocked}
          initialTab={docsInitialTab}
          onChanged={onDataChanged}
        />
      )}

      {activeTab === 'PERSONAL' && (
        vaultUnlocked ? (
          <div className="space-y-4">
            <div className="fv-card space-y-4 p-5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2 text-[14px] font-semibold">
                  <ShieldCheck className="h-4 w-4 text-[var(--fv-accent)]" /> Personal Identity
                </div>
                {personalIdentitySecret && (
                  <div className="flex items-center gap-1.5">
                    <button
                      type="button"
                      onClick={async () => {
                        if (identityRevealed) {
                          setIdentityRevealed(null);
                        } else {
                          const r = await api.revealVaultSecret(personalIdentitySecret.id);
                          setIdentityRevealed((r.fields ?? {}) as Record<string, unknown>);
                        }
                      }}
                      className="fv-btn-secondary inline-flex items-center gap-1.5 px-2.5 py-1 text-[12px]"
                    >
                      {identityRevealed ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                      {identityRevealed ? 'Hide' : 'View'}
                    </button>
                  </div>
                )}
              </div>

              {(readiness?.hasName || identityRevealed) && (
                <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-4">
                  <div className="fv-subcard px-3.5 py-2.5">
                    <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Full Name</div>
                    <div className="mt-0.5 text-[13px] font-medium text-[var(--fv-ink)]">
                      {identityRevealed ? formatSecretValue('fullName', identityRevealed.fullName) : (readiness?.fullName || '—')}
                    </div>
                  </div>
                  <div className="fv-subcard px-3.5 py-2.5">
                    <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Date of Birth</div>
                    <div className="tabular-nums mt-0.5 text-[13px] font-medium text-[var(--fv-ink)]">
                      {identityRevealed ? formatSecretValue('dob', identityRevealed.dob) : (readiness?.dobMasked || '—')}
                    </div>
                  </div>
                  <div className="fv-subcard px-3.5 py-2.5">
                    <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">PAN</div>
                    <div className="tabular-nums mt-0.5 text-[13px] font-medium text-[var(--fv-ink)]">
                      {identityRevealed ? formatSecretValue('pan', identityRevealed.pan) : (readiness?.panMasked || '—')}
                    </div>
                  </div>
                  <div className="fv-subcard px-3.5 py-2.5">
                    <div className="text-[10.5px] font-semibold uppercase tracking-wider text-[var(--fv-ink-muted)]">Mobile Number</div>
                    <div className="tabular-nums mt-0.5 text-[13px] font-medium text-[var(--fv-ink)]">
                      {identityRevealed ? formatSecretValue('mobileNumber', identityRevealed.mobileNumber) : (readiness?.mobileMasked || '—')}
                    </div>
                  </div>
                </div>
              )}

              <form
                onSubmit={async (e) => {
                  e.preventDefault();
                  await api.saveVaultSecret({
                    label: 'PERSONAL_IDENTITY',
                    bankName: 'ALL',
                    productName: 'IDENTITY',
                    secretJson: JSON.stringify({ fullName, dob, pan, mobileNumber: mobile }),
                  });
                  setFullName(''); setDob(''); setPan(''); setMobile('');
                  setIdentityRevealed(null);
                  try {
                    await api.autoUnlockDocuments();
                  } catch {
                    // non-blocking auto-unlock
                  }
                  setMsg('Personal Identity saved.');
                  loadSecrets(); onDataChanged();
                }}
                className="grid grid-cols-1 gap-2.5 sm:grid-cols-4"
              >
                <input required value={fullName} onChange={(e) => setFullName(e.target.value)} placeholder="Full Name" className="fv-input px-3 py-2 text-[12.5px]" />
                <input required value={dob} onChange={(e) => setDob(e.target.value)} placeholder="DOB (DDMMYYYY)" className="fv-input px-3 py-2 text-[12.5px]" />
                <input value={pan} onChange={(e) => setPan(e.target.value.toUpperCase())} placeholder="PAN (optional)" className="fv-input px-3 py-2 text-[12.5px]" />
                <input value={mobile} onChange={(e) => setMobile(e.target.value)} placeholder="Mobile Number" className="fv-input px-3 py-2 text-[12.5px]" />
                <button type="submit" className="fv-btn-primary sm:col-span-4 py-2 text-[12.5px]">Save Identity</button>
              </form>
            </div>

            {nonCardSecrets.length > 0 && (
              <div className="fv-card p-5">
                <div className="mb-3 text-[14px] font-semibold">Other Secrets ({nonCardSecrets.length})</div>
                <div className="space-y-2">
                  {nonCardSecrets.map((s) => (
                    <div key={s.id} className="fv-subcard flex items-start justify-between gap-3 px-3.5 py-2.5 text-[12.5px]">
                      <div className="min-w-0 flex-1 space-y-1.5">
                        <div className="font-medium text-[var(--fv-ink)]">{s.label.replace(/_/g, ' ')}</div>
                        {revealed[s.id] ? (
                          <div className="grid grid-cols-1 gap-x-6 gap-y-1.5 pt-1 sm:grid-cols-2">
                            {Object.entries(revealed[s.id]).map(([k, v]) => (
                              <div key={k} className="text-[12px]">
                                <span className="text-[var(--fv-ink-muted)]">{prettySecretKey(k)}: </span>
                                <span className="font-medium text-[var(--fv-ink)] tabular-nums">{formatSecretValue(k, v)}</span>
                              </div>
                            ))}
                          </div>
                        ) : (
                          <div className="text-[11px] text-[var(--fv-ink-muted)]">
                            {(s.bank_name || 'General').replace(/_/g, ' ')} · {(s.product_name || 'Secret').replace(/_/g, ' ')}
                          </div>
                        )}
                      </div>
                      <div className="flex shrink-0 gap-1.5">
                        <button
                          type="button"
                          onClick={async () => {
                            if (revealed[s.id]) {
                              setRevealed((p) => { const n = { ...p }; delete n[s.id]; return n; });
                            } else {
                              const r = await api.revealVaultSecret(s.id);
                              setRevealed((p) => ({ ...p, [s.id]: (r.fields ?? {}) as Record<string, unknown> }));
                            }
                          }}
                          className="fv-btn-secondary p-1.5"
                          aria-label={revealed[s.id] ? 'Hide details' : 'View details'}
                        >
                          {revealed[s.id] ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                        </button>
                        <button
                          type="button"
                          onClick={() => api.deleteVaultSecret(s.id).then(loadSecrets)}
                          className="fv-btn-secondary p-1.5 text-rose-500"
                          aria-label="Delete secret"
                        >
                          <Trash2 className="h-3.5 w-3.5" />
                        </button>
                      </div>
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        ) : (
          <div className="fv-card flex items-center gap-3 p-5">
            <Lock className="h-4 w-4 shrink-0 text-[var(--fv-ink-muted)]" />
            <span className="text-[13px] text-[var(--fv-ink-muted)]">Unlock Vault to view personal details.</span>
          </div>
        )
      )}

      {/* Full Card Details Modal */}
      {cardModalOpen && cardForm && (() => {
        const themeIdx = Math.max(0, KNOWN_ISSUERS.indexOf(cardForm.issuer));
        const modalTheme = getCardTheme(cardForm.issuer, themeIdx);
        return (
          <div
            className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-md"
            onClick={(e) => {
              if (e.target === e.currentTarget && !cardSaving) {
                setCardModalOpen(false);
                setCardForm(null);
              }
            }}
          >
            <form
              role="dialog"
              aria-modal="true"
              aria-labelledby="fv-card-modal-title"
              onSubmit={handleSaveCard}
              className="animate-modal-pop max-h-[94vh] w-full max-w-[490px] space-y-4 overflow-y-auto"
            >
              {/* Top bar matching Eye Reveal modal */}
              <div className="flex items-center justify-between px-1 text-[12px] text-amber-100/90">
                <span
                  id="fv-card-modal-title"
                  className="inline-flex items-center gap-1.5 rounded-full border border-amber-300/30 bg-black/45 px-3 py-1 font-medium backdrop-blur-sm"
                >
                  <Lock className="h-3 w-3 text-amber-300" />
                  {cardForm.existingLabel ? 'Editing Vault Card' : 'New Vault Card'}
                </span>
                <button
                  type="button"
                  onClick={() => { if (!cardSaving) { setCardModalOpen(false); setCardForm(null); } }}
                  aria-label="Close modal"
                  className="inline-flex items-center gap-1 rounded-full border border-white/20 bg-black/45 px-3 py-1 text-[11.5px] font-medium text-white backdrop-blur-sm transition hover:bg-black/70"
                >
                  <X className="h-3.5 w-3.5" /> Close
                </button>
              </div>

              {cardErr && (
                <div
                  role="alert"
                  className="rounded-xl border border-[#E06B65]/60 bg-[#2C1119]/90 px-3.5 py-2 text-[12px] text-[#FFD4D1] backdrop-blur-sm"
                >
                  {cardErr}
                </div>
              )}

              {/* Big Editable Luxury Metal Card — same size & look as Eye Reveal */}
              <div
                className={`relative aspect-[1.586/1] w-full overflow-hidden rounded-[26px] border bg-gradient-to-br ${modalTheme} p-5 text-white shadow-[0_28px_70px_rgba(0,0,0,0.72),0_0_40px_rgba(216,177,104,0.2)] ring-1 ring-amber-200/45 sm:p-6`}
              >
                <div
                  aria-hidden="true"
                  className="pointer-events-none absolute inset-0"
                  style={{
                    background:
                      'linear-gradient(120deg, rgba(255,255,255,0.14) 0%, rgba(255,255,255,0.03) 30%, transparent 52%, rgba(216,177,104,0.12) 100%)',
                  }}
                />
                <div
                  aria-hidden="true"
                  className="pointer-events-none absolute -right-14 -top-14 h-52 w-52 rounded-full bg-amber-300/10 blur-2xl"
                />

                <div className="relative flex h-full flex-col justify-between">
                  {/* Top Row: Bank / Issuer + Card Name + Network */}
                  <div className="flex items-start justify-between gap-3">
                    <div className="min-w-0 flex-1 space-y-1">
                      <input
                        required
                        aria-label="Issuer / Bank"
                        list="fv-card-issuers"
                        value={cardForm.issuer}
                        onChange={(e) => setCardForm({ ...cardForm, issuer: e.target.value })}
                        placeholder="BANK ISSUER"
                        className="w-full rounded border border-transparent bg-transparent px-1 py-0 text-[11px] font-semibold uppercase tracking-[0.18em] text-amber-200/90 placeholder-amber-200/45 outline-none transition hover:border-white/20 hover:bg-white/5 focus:border-amber-300/60 focus:bg-black/30"
                      />
                      <datalist id="fv-card-issuers">
                        {KNOWN_ISSUERS.map((b) => <option key={b} value={b} />)}
                      </datalist>
                      <input
                        required
                        aria-label="Card Name"
                        value={cardForm.cardName}
                        onChange={(e) => setCardForm({ ...cardForm, cardName: e.target.value })}
                        placeholder="Card Name (e.g. Tata Neu Plus)"
                        className="w-full rounded border border-transparent bg-transparent px-1 py-0.5 text-[17px] font-semibold tracking-tight text-[#FBF6EF] placeholder-white/40 outline-none transition hover:border-white/20 hover:bg-white/5 focus:border-amber-300/60 focus:bg-black/30 sm:text-[19px]"
                      />
                    </div>
                    <div className="flex shrink-0 items-center gap-2 pt-1">
                      <Wifi className="h-5 w-5 rotate-90 text-amber-100/60" />
                      <select
                        aria-label="Network"
                        value={cardForm.network}
                        onChange={(e) => setCardForm({ ...cardForm, network: e.target.value })}
                        className="cursor-pointer rounded-md border border-amber-200/35 bg-black/35 px-2 py-0.5 text-[11px] font-bold uppercase tracking-wider text-amber-100 outline-none hover:border-amber-300/60 focus:border-amber-300"
                      >
                        <option value="Visa" className="bg-[#1D1216] text-white">Visa</option>
                        <option value="Mastercard" className="bg-[#1D1216] text-white">Mastercard</option>
                        <option value="RuPay" className="bg-[#1D1216] text-white">RuPay</option>
                        <option value="Amex" className="bg-[#1D1216] text-white">Amex</option>
                        <option value="Diners" className="bg-[#1D1216] text-white">Diners</option>
                      </select>
                    </div>
                  </div>

                  {/* Middle Row: Gold EMV Chip + Full Card Number directly on card */}
                  <div className="space-y-2.5 sm:space-y-3">
                    <div className="flex items-center justify-between gap-3">
                      <div className="h-8 w-11 rounded-lg border border-amber-200/60 bg-gradient-to-br from-[#F4DC9F] via-[#D8B168] to-[#987028] shadow-inner" />
                      <span className="text-[10px] font-medium text-amber-100/65">
                        Click fields on card to edit
                      </span>
                    </div>
                    <input
                      autoComplete="off"
                      inputMode="numeric"
                      aria-label="Full Card Number"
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
                      className="w-full rounded-lg border border-white/15 bg-black/25 px-2.5 py-1.5 font-mono text-[18px] font-semibold tracking-[0.14em] text-[#FBF6EF] placeholder-white/35 outline-none backdrop-blur-sm transition hover:border-amber-200/40 focus:border-amber-300/75 focus:bg-black/40 sm:text-[21px]"
                    />
                  </div>

                  {/* Bottom Row: Cardholder Name + Valid Thru (Expiry) + CVV */}
                  <div className="flex items-end justify-between gap-3">
                    <div className="min-w-0 flex-1">
                      <div className="px-1 text-[9px] uppercase tracking-[0.18em] text-amber-100/60">Cardholder</div>
                      <input
                        aria-label="Cardholder Name"
                        value={cardForm.cardholderName}
                        onChange={(e) => setCardForm({ ...cardForm, cardholderName: e.target.value })}
                        placeholder="NAME ON CARD"
                        className="mt-0.5 w-full rounded border border-white/10 bg-black/20 px-1.5 py-1 font-mono text-[12.5px] font-semibold uppercase tracking-[0.11em] text-amber-50 placeholder-white/35 outline-none hover:border-amber-200/35 focus:border-amber-300/70 focus:bg-black/35 sm:text-[13.5px]"
                      />
                    </div>

                    <div className="flex shrink-0 items-end gap-2.5">
                      <div className="w-[78px]">
                        <div className="px-1 text-[9px] uppercase tracking-[0.15em] text-amber-100/60">Valid Thru</div>
                        <input
                          autoComplete="off"
                          inputMode="numeric"
                          maxLength={5}
                          aria-label="Expiry (MM/YY)"
                          value={cardForm.expiry}
                          onChange={(e) => setCardForm({ ...cardForm, expiry: formatExpiry(e.target.value) })}
                          placeholder="MM/YY"
                          className="mt-0.5 w-full rounded border border-white/15 bg-black/25 px-2 py-1 text-center font-mono text-[14px] font-semibold tracking-wider text-amber-50 placeholder-white/35 outline-none hover:border-amber-200/40 focus:border-amber-300/75 focus:bg-black/40"
                        />
                      </div>

                      <div className="w-[82px]">
                        <div className="px-1 text-[9px] uppercase tracking-[0.15em] text-amber-100/60">CVV</div>
                        <div className="relative mt-0.5">
                          <input
                            autoComplete="off"
                            inputMode="numeric"
                            maxLength={4}
                            aria-label="CVV (3–4 digits)"
                            type={showCvv ? 'text' : 'password'}
                            value={cardForm.cvv}
                            onChange={(e) => setCardForm({ ...cardForm, cvv: e.target.value.replace(/\D/g, '').slice(0, 4) })}
                            placeholder="•••"
                            className="w-full rounded border border-white/15 bg-black/25 py-1 pl-2 pr-6 text-center font-mono text-[14px] font-semibold tracking-widest text-amber-50 placeholder-white/35 outline-none hover:border-amber-200/40 focus:border-amber-300/75 focus:bg-black/40"
                          />
                          <button
                            type="button"
                            onClick={() => setShowCvv((v) => !v)}
                            aria-label={showCvv ? 'Hide CVV' : 'Show CVV'}
                            className="absolute right-1.5 top-1/2 -translate-y-1/2 text-amber-100/65 hover:text-white"
                          >
                            {showCvv ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                          </button>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              </div>

              {/* Compact Optional Pills Below Card */}
              <div className="grid grid-cols-2 gap-2 sm:grid-cols-4">
                <div className="relative">
                  <input
                    autoComplete="off"
                    inputMode="numeric"
                    maxLength={6}
                    aria-label="Card PIN (optional)"
                    type={showPin ? 'text' : 'password'}
                    value={cardForm.pin}
                    onChange={(e) => setCardForm({ ...cardForm, pin: e.target.value.replace(/\D/g, '').slice(0, 6) })}
                    placeholder="PIN (opt.)"
                    className="w-full rounded-xl border border-white/15 bg-black/55 py-2 pl-3 pr-8 font-mono text-[11.5px] text-amber-50 placeholder-amber-100/45 outline-none backdrop-blur-sm focus:border-amber-300/65"
                  />
                  <button
                    type="button"
                    onClick={() => setShowPin((v) => !v)}
                    aria-label={showPin ? 'Hide PIN' : 'Show PIN'}
                    className="absolute right-2.5 top-1/2 -translate-y-1/2 text-amber-100/60 hover:text-white"
                  >
                    {showPin ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                  </button>
                </div>
                <input
                  inputMode="numeric"
                  aria-label="Credit Limit (₹)"
                  value={cardForm.creditLimit}
                  onChange={(e) => setCardForm({ ...cardForm, creditLimit: e.target.value.replace(/[^\d.]/g, '') })}
                  placeholder="Limit ₹ (opt.)"
                  className="w-full rounded-xl border border-white/15 bg-black/55 px-3 py-2 text-[11.5px] text-amber-50 placeholder-amber-100/45 outline-none backdrop-blur-sm focus:border-amber-300/65"
                />
                <input
                  inputMode="numeric"
                  maxLength={2}
                  aria-label="Billing Day (1–31)"
                  value={cardForm.billingDay}
                  onChange={(e) => setCardForm({ ...cardForm, billingDay: e.target.value.replace(/\D/g, '').slice(0, 2) })}
                  placeholder="Bill day (1–31)"
                  className="w-full rounded-xl border border-white/15 bg-black/55 px-3 py-2 text-[11.5px] text-amber-50 placeholder-amber-100/45 outline-none backdrop-blur-sm focus:border-amber-300/65"
                />
                <div className="relative">
                  <input
                    autoComplete="off"
                    aria-label="PDF Password (opt.)"
                    type={showPdfPw ? 'text' : 'password'}
                    value={cardForm.customPassword}
                    onChange={(e) => setCardForm({ ...cardForm, customPassword: e.target.value })}
                    placeholder="PDF PW (opt.)"
                    className="w-full rounded-xl border border-white/15 bg-black/55 py-2 pl-3 pr-8 text-[11.5px] text-amber-50 placeholder-amber-100/45 outline-none backdrop-blur-sm focus:border-amber-300/65"
                  />
                  <button
                    type="button"
                    onClick={() => setShowPdfPw((v) => !v)}
                    aria-label={showPdfPw ? 'Hide PDF password' : 'Show PDF password'}
                    className="absolute right-2.5 top-1/2 -translate-y-1/2 text-amber-100/60 hover:text-white"
                  >
                    {showPdfPw ? <EyeOff className="h-3 w-3" /> : <Eye className="h-3 w-3" />}
                  </button>
                </div>
              </div>

              {/* Action Bar */}
              <div className="flex items-center justify-between gap-2 px-1">
                <span className="font-mono text-[11px] text-amber-100/65">
                  Last 4:{' '}
                  <input
                    maxLength={4}
                    inputMode="numeric"
                    aria-label="Last 4"
                    value={cardForm.cardLast4}
                    onChange={(e) => setCardForm({ ...cardForm, cardLast4: e.target.value.replace(/\D/g, '').slice(0, 4) })}
                    placeholder="••••"
                    className="w-12 rounded border border-white/15 bg-black/45 px-1.5 py-0.5 text-center font-mono text-[11px] text-amber-100 outline-none focus:border-amber-300/65"
                  />
                </span>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    disabled={cardSaving}
                    onClick={() => { setCardModalOpen(false); setCardForm(null); }}
                    className="fv-btn-secondary px-4 py-2 text-[12px]"
                  >
                    Cancel
                  </button>
                  <button
                    type="submit"
                    disabled={cardSaving}
                    className="fv-btn-primary inline-flex items-center gap-1.5 px-4 py-2 text-[12px]"
                  >
                    {cardSaving ? <Loader2 className="h-4 w-4 animate-spin" /> : <Lock className="h-3.5 w-3.5" />}
                    {cardSaving ? 'Encrypting…' : 'Encrypt & Save Card'}
                  </button>
                </div>
              </div>
            </form>
          </div>
        );
      })()}
    </div>
  );
}

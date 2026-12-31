import { useEffect, useMemo, useRef, useState } from 'react';
import {
  AlertCircle,
  ArrowRight,
  CheckCircle2,
  CreditCard,
  Eye,
  EyeOff,
  KeyRound,
  Landmark,
  Lock,
  Pencil,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Unlock,
  UserCheck,
  UserCircle2,
  X,
} from 'lucide-react';
import { api, humanizeCode } from '../api/client';
import {
  AskedField,
  DetectedCard,
  PendingUnlockGroup,
  VaultPendingRequest,
  VaultReadiness,
  VaultSecretLabel,
} from '../types/finance';
import { BankStack, secretToUnifiedBank } from './BankStack';
import { CardStack } from './CardStack';

interface VaultProfileModalProps {
  open: boolean;
  vaultInitialized: boolean;
  vaultUnlocked: boolean;
  autoRunAnalysisAfterSave?: boolean;
  isFirstRunPrompt?: boolean;
  initialPendingRequest?: VaultPendingRequest | null;
  onSkipForNow?: () => void;
  onClose: () => void;
  onDataChanged: () => void;
  onProceedAnalysis?: () => void;
}

const CARD_ISSUERS = [
  { id: 'HSBC', label: 'HSBC' },
  { id: 'HDFC_Bank', label: 'HDFC Bank' },
  { id: 'ICICI_Bank', label: 'ICICI Bank' },
  { id: 'Axis_Bank', label: 'Axis Bank' },
  { id: 'SBI', label: 'SBI Card' },
  { id: 'AU_Bank', label: 'AU Small Finance Bank' },
  { id: 'Kotak_Bank', label: 'Kotak Mahindra Bank' },
  { id: 'IDFC_FIRST', label: 'IDFC FIRST Bank' },
  { id: 'Federal_Bank_Scapia', label: 'Federal Bank (Scapia)' },
  { id: 'Other_Bank', label: 'Other Issuer' },
];

const BANK_BROKERS = [
  { id: 'SBI', label: 'State Bank of India (SBI)' },
  { id: 'HDFC_Bank', label: 'HDFC Bank' },
  { id: 'ICICI_Bank', label: 'ICICI Bank' },
  { id: 'Axis_Bank', label: 'Axis Bank' },
  { id: 'HSBC', label: 'HSBC' },
  { id: 'IDFC_FIRST', label: 'IDFC FIRST Bank' },
  { id: 'Kotak_Bank', label: 'Kotak Mahindra Bank' },
  { id: 'CDSL_NSDL', label: 'CDSL / NSDL CAS' },
  { id: 'Other_Bank', label: 'Other Bank / Broker' },
];

function resolveBankOption(rawBank: string, list: Array<{ id: string; label: string }>) {
  const norm = rawBank.replace(/[^a-zA-Z0-9]/g, '').toUpperCase();
  const match = list.find((item) => {
    const iNorm = item.id.replace(/[^a-zA-Z0-9]/g, '').toUpperCase();
    return iNorm === norm || iNorm.includes(norm) || norm.includes(iNorm);
  });
  return match ? match.id : rawBank || list[0].id;
}

export function VaultProfileModal({
  open,
  vaultInitialized,
  vaultUnlocked,
  autoRunAnalysisAfterSave = false,
  isFirstRunPrompt = false,
  initialPendingRequest = null,
  onSkipForNow,
  onClose,
  onDataChanged,
  onProceedAnalysis,
}: VaultProfileModalProps) {
  const [readiness, setReadiness] = useState<VaultReadiness | null>(null);
  const [secrets, setSecrets] = useState<VaultSecretLabel[]>([]);
  const [detectedCards, setDetectedCards] = useState<DetectedCard[]>([]);
  const [pendingUnlocks, setPendingUnlocks] = useState<PendingUnlockGroup[]>([]);
  const [activeAskedFields, setActiveAskedFields] = useState<AskedField[]>([]);
  const [activePendingNote, setActivePendingNote] = useState<string | null>(null);

  // Vault unlock passphrase
  const [passphrase, setPassphrase] = useState('');
  const [showPassphrase, setShowPassphrase] = useState(false);

  // Guided conversational onboarding step: 'name' | 'details' | 'profile'
  const [step, setStep] = useState<'name' | 'details' | 'profile'>('name');
  const [editingIdentity, setEditingIdentity] = useState(false);
  const [revealIdentity, setRevealIdentity] = useState(false);

  // Identity fields
  const [fullName, setFullName] = useState('');
  const [dob, setDob] = useState('');
  const [pan, setPan] = useState('');
  const [mobileNumber, setMobileNumber] = useState('');

  // Card add/edit form
  const [showCardForm, setShowCardForm] = useState(false);
  const [cardIssuer, setCardIssuer] = useState('HSBC');
  const [cardNumberInput, setCardNumberInput] = useState('');
  const [cardNameInput, setCardNameInput] = useState('');

  // Bank add/edit form
  const [showBankForm, setShowBankForm] = useState(false);
  const [accountBank, setAccountBank] = useState('SBI');
  const [bankMobileInput, setBankMobileInput] = useState('');
  const [accountNumberInput, setAccountNumberInput] = useState('');
  const [customerId, setCustomerId] = useState('');
  const [customPassword, setCustomPassword] = useState('');

  const cardSectionRef = useRef<HTMLDivElement>(null);
  const bankSectionRef = useRef<HTMLDivElement>(null);
  const bankMobileRef = useRef<HTMLInputElement>(null);
  const cardNumberRef = useRef<HTMLInputElement>(null);

  const [busy, setBusy] = useState(false);
  const [hydrating, setHydrating] = useState(false);
  const [statusMsg, setStatusMsg] = useState<string | null>(null);
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  const matchingBankPending = useMemo(
    () => pendingUnlocks.find((g) => g.targetSection === 'BANK' && resolveBankOption(g.bank_name, BANK_BROKERS) === accountBank),
    [pendingUnlocks, accountBank]
  );

  const effectiveBankAskedFields = activeAskedFields.some((f) => f.suggestedTarget !== 'CARD')
    ? activeAskedFields
    : (matchingBankPending?.askedFields ?? []);
  const effectiveBankAskedKeys = new Set(
    effectiveBankAskedFields.filter((f) => f.required !== false).map((f) => f.key)
  );
  const isMobileRequired = effectiveBankAskedKeys.has('mobileNumber');
  const isAccountRequired = effectiveBankAskedKeys.has('accountNumber');
  const isCustomerIdRequired = effectiveBankAskedKeys.has('customerId');
  const effectiveBankPendingNote = activePendingNote ?? matchingBankPending?.note ?? null;

  const scrollToPendingTarget = (targetSection: 'CARD' | 'BANK') => {
    window.setTimeout(() => {
      if (targetSection === 'CARD') {
        cardSectionRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
        cardNumberRef.current?.focus();
      } else {
        bankSectionRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
        bankMobileRef.current?.focus();
      }
    }, 80);
  };

  const applyPendingFocus = async (req: VaultPendingRequest) => {
    setErrorMsg(null);
    setActiveAskedFields(req.askedFields ?? []);
    setActivePendingNote(req.note || null);
    if (req.targetSection === 'CARD') {
      const resolved = resolveBankOption(req.bankName, CARD_ISSUERS);
      setCardIssuer(resolved);
      if (req.last4) setCardNumberInput(req.last4);
      setShowCardForm(true);
      setShowBankForm(false);
      scrollToPendingTarget('CARD');
    } else {
      const resolved = resolveBankOption(req.bankName, BANK_BROKERS);
      setAccountBank(resolved);
      setShowBankForm(true);
      setShowCardForm(false);
      const existing = bankSecrets.find((b) => b.bank_name === resolved || b.label === `BANK_${resolved}`);
      if (existing) {
        try {
          const rev = await api.revealVaultSecret(existing.id);
          setBankMobileInput(rev.fields?.mobileNumber || '');
          setAccountNumberInput(rev.fields?.accountNumber || '');
          setCustomerId(rev.fields?.customerId || '');
          setCustomPassword(rev.fields?.customPassword || '');
        } catch {
          // ignore if locked
        }
      }
      scrollToPendingTarget('BANK');
    }
  };

  const loadAll = async () => {
    setHydrating(true);
    try {
      const [r, pending] = await Promise.all([
        api.getVaultReadiness(),
        api.getPendingUnlocks().catch(() => [] as PendingUnlockGroup[]),
      ]);
      setReadiness(r);
      setPendingUnlocks(pending);
      if (r.unlocked) {
        const [secs, detected] = await Promise.all([api.getVaultSecrets(), api.getDetectedCards()]);
        setSecrets(secs);
        setDetectedCards(detected);

        const identityRow =
          secs.find((s) => s.label === 'PERSONAL_IDENTITY') ??
          secs.find((s) => s.label === 'PRIMARY_PROFILE');
        if (identityRow) {
          try {
            const rev = await api.revealVaultSecret(identityRow.id);
            setFullName(rev.fields?.fullName || r.fullName || '');
            setDob(rev.fields?.dob || '');
            setPan(rev.fields?.pan || '');
            setMobileNumber(rev.fields?.mobileNumber || '');
          } catch {
            // ignore
          }
        }
        if (r.ready) {
          setStep('profile');
        } else if (r.hasName) {
          setStep('details');
        } else {
          setStep('name');
        }
      }
    } catch {
      // Backend offline
    } finally {
      setHydrating(false);
    }
  };

  useEffect(() => {
    if (open) {
      setErrorMsg(null);
      setStatusMsg(null);
      setEditingIdentity(false);
      setRevealIdentity(false);
      if (initialPendingRequest) {
        applyPendingFocus(initialPendingRequest);
      } else {
        setShowCardForm(false);
        setShowBankForm(false);
        setActiveAskedFields([]);
        setActivePendingNote(null);
      }
      loadAll();
    }
  }, [open, vaultUnlocked, vaultInitialized, initialPendingRequest]);

  const personalSecret = useMemo(
    () =>
      secrets.find((s) => s.label === 'PERSONAL_IDENTITY') ??
      secrets.find((s) => s.label === 'PRIMARY_PROFILE'),
    [secrets]
  );

  const cardSecrets = useMemo(
    () =>
      secrets.filter((s) => {
        const lbl = (s.label || '').toUpperCase();
        if (lbl.startsWith('PDF_PW_') || lbl === 'PERSONAL_IDENTITY' || lbl === 'PRIMARY_PROFILE') return false;
        return s.product_name === 'Credit_Card' || s.product_name === 'Debit_Card' || lbl.startsWith('CARD_');
      }),
    [secrets]
  );

  const bankSecrets = useMemo(
    () =>
      secrets.filter(
        (s) =>
          s.label !== 'PERSONAL_IDENTITY' &&
          s.label !== 'PRIMARY_PROFILE' &&
          !(s.label || '').toUpperCase().startsWith('PDF_PW_') &&
          s.product_name !== 'Credit_Card'
      ),
    [secrets]
  );

  const mergedCards: DetectedCard[] = useMemo(() => {
    const map = new Map<string, DetectedCard>();
    for (const c of detectedCards) {
      map.set(`${c.issuer}_${c.last4}`, c);
    }
    for (const s of cardSecrets) {
      const issuer = s.bank_name || 'Other_Bank';
      const last4 = s.summary?.cardLast4 || '0000';
      const key = `${issuer}_${last4}`;
      if (!map.has(key)) {
        map.set(key, {
          issuer,
          last4,
          cardName: s.summary?.cardName || `${humanizeCode(issuer)} Card **${last4}`,
          autoSaved: true,
        });
      }
    }
    return Array.from(map.values());
  }, [detectedCards, cardSecrets]);

  const secretIdMap = useMemo(() => {
    const map: Record<string, number> = {};
    for (const s of cardSecrets) {
      const key = `${s.bank_name || 'Other_Bank'}_${s.summary?.cardLast4 || '0000'}`;
      map[key] = s.id;
    }
    return map;
  }, [cardSecrets]);

  if (!open) return null;

  const firstName = (() => {
    const w = (fullName || readiness?.fullName || '').trim().split(/\s+/)[0];
    return w ? w.charAt(0).toUpperCase() + w.slice(1).toLowerCase() : 'there';
  })();

  const handlePassphraseSubmit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setErrorMsg(null);
    try {
      if (vaultInitialized) {
        await api.unlockVault(passphrase);
        setStatusMsg('Vault unlocked in local memory.');
      } else {
        await api.initVault(passphrase);
        setStatusMsg('Master passphrase initialized & unlocked.');
      }
      setPassphrase('');
      onDataChanged();
      await loadAll();
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Unable to unlock vault');
    } finally {
      setBusy(false);
    }
  };

  const handleLockVault = async () => {
    await api.lockVault();
    onDataChanged();
    setSecrets([]);
    setReadiness(null);
  };

  const handleContinueFromName = (e: React.FormEvent) => {
    e.preventDefault();
    if (!fullName.trim() || fullName.trim().length < 2) {
      setErrorMsg('Please enter your full name as printed on your bank statements.');
      return;
    }
    setErrorMsg(null);
    setStep('details');
  };

  const handleSaveIdentity = async (e: React.FormEvent) => {
    e.preventDefault();
    const cleanDob = dob.replace(/[^0-9]/g, '');
    const cleanMob = mobileNumber.replace(/[^0-9]/g, '');
    if (cleanDob.length !== 8) {
      setErrorMsg('Date of Birth must be 8 digits in DDMMYYYY format (e.g. 15081996).');
      return;
    }
    if (cleanMob.length < 10) {
      setErrorMsg('Please enter your 10-digit registered Mobile Number (needed for SBI & Experian PDFs).');
      return;
    }
    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: 'PERSONAL_IDENTITY',
        bankName: 'ALL',
        productName: 'IDENTITY',
        secretJson: JSON.stringify({
          fullName: fullName.trim(),
          dob: cleanDob,
          pan: pan.trim().toUpperCase(),
          mobileNumber: cleanMob,
        }),
      });
      setStatusMsg(`Profile encrypted & saved for ${firstName}.`);
      setEditingIdentity(false);
      await loadAll();
      setStep('profile');
      onDataChanged();
      if (autoRunAnalysisAfterSave && onProceedAnalysis) {
        onClose();
        onProceedAnalysis();
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save identity');
    } finally {
      setBusy(false);
    }
  };

  const saveCardSecret = async (runAnalysis: boolean) => {
    const digits = cardNumberInput.replace(/[^0-9]/g, '');
    if (digits.length < 4) {
      setErrorMsg('Enter at least the last 4 digits (or last 6 / full 16 digits for HSBC).');
      return;
    }
    const last4 = digits.slice(-4);
    const payload: Record<string, string> = { cardLast4: last4 };
    if (digits.length > 4) payload.cardNumber = digits;
    if (cardNameInput.trim()) payload.cardName = cardNameInput.trim();

    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: `CARD_${cardIssuer}_${last4}`,
        bankName: cardIssuer,
        productName: 'Credit_Card',
        secretJson: JSON.stringify(payload),
      });
      setStatusMsg(`Saved ${humanizeCode(cardIssuer)} card (**${last4}) in stack.`);
      setShowCardForm(false);
      setCardNumberInput('');
      setCardNameInput('');
      setActiveAskedFields([]);
      setActivePendingNote(null);
      await loadAll();
      onDataChanged();
      if (runAnalysis && onProceedAnalysis) {
        onClose();
        onProceedAnalysis();
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save card');
    } finally {
      setBusy(false);
    }
  };

  const handleSaveCard = async (e: React.FormEvent) => {
    e.preventDefault();
    await saveCardSecret(Boolean(onProceedAnalysis && pendingUnlocks.length > 0));
  };

  const saveBankSecret = async (runAnalysis: boolean) => {
    const acctDigits = accountNumberInput.replace(/[^0-9]/g, '');
    const mobDigits = bankMobileInput.replace(/[^0-9]/g, '');
    const hasCustom = Boolean(customPassword.trim());
    if (!acctDigits && !mobDigits && !customerId.trim() && !hasCustom) {
      const reqNames = [
        isMobileRequired ? 'Registered Mobile Number' : null,
        isAccountRequired ? 'Account Number' : null,
        isCustomerIdRequired ? 'Customer ID / CIF' : null,
      ].filter(Boolean);
      setErrorMsg(
        reqNames.length > 0
          ? `${reqNames.join(' or ')} is required to unlock ${humanizeCode(accountBank)} PDFs (or enter a direct Custom Password).`
          : 'Enter at least one field (Mobile Number, Account Number, Customer ID, or Custom Password).'
      );
      return;
    }
    if (!hasCustom) {
      if (isAccountRequired && acctDigits.length < 4) {
        setErrorMsg(`Account Number is required by ${humanizeCode(accountBank)} PDFs (or enter Custom Password).`);
        return;
      }
      if (isCustomerIdRequired && !customerId.trim()) {
        setErrorMsg(`Customer ID / CIF is required by ${humanizeCode(accountBank)} PDFs (or enter Custom Password).`);
        return;
      }
      if (mobDigits.length > 0 && mobDigits.length < 5) {
        setErrorMsg('Enter at least the last 5 digits (or full 10 digits) of your registered Mobile Number.');
        return;
      }
    }
    const payload: Record<string, string> = {};
    if (mobDigits) {
      payload.mobileNumber = mobDigits;
    }
    if (acctDigits) {
      payload.accountNumber = acctDigits;
      if (acctDigits.length >= 4) payload.accountLast4 = acctDigits.slice(-4);
    }
    if (customerId.trim()) payload.customerId = customerId.trim();
    if (customPassword.trim()) payload.customPassword = customPassword.trim();

    setBusy(true);
    setErrorMsg(null);
    try {
      await api.saveVaultSecret({
        label: `BANK_${accountBank}`,
        bankName: accountBank,
        productName: 'Bank_Account',
        secretJson: JSON.stringify(payload),
      });
      setStatusMsg(`Saved ${humanizeCode(accountBank)} account in Bank Stack.`);
      setShowBankForm(false);
      setBankMobileInput('');
      setAccountNumberInput('');
      setCustomerId('');
      setCustomPassword('');
      setActiveAskedFields([]);
      setActivePendingNote(null);
      await loadAll();
      onDataChanged();
      if (runAnalysis && onProceedAnalysis) {
        onClose();
        onProceedAnalysis();
      }
    } catch (err) {
      setErrorMsg(err instanceof Error ? err.message : 'Failed to save bank account');
    } finally {
      setBusy(false);
    }
  };

  const handleSaveBank = async (e: React.FormEvent) => {
    e.preventDefault();
    await saveBankSecret(Boolean(onProceedAnalysis && pendingUnlocks.length > 0));
  };

  const handleDeleteSecret = async (id: number) => {
    await api.deleteVaultSecret(id);
    await loadAll();
    onDataChanged();
  };

  return (
    <div
      className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/65 p-4 backdrop-blur-sm"
      role="dialog"
      aria-modal="true"
      aria-labelledby="vault-profile-title"
    >
      <div className="animate-modal-pop max-h-[88vh] min-h-[440px] w-full max-w-3xl overflow-y-auto rounded-2xl border border-slate-200 bg-white p-6 shadow-2xl dark:border-obsidian-700 dark:bg-obsidian-850 sm:p-7">
        <div className="mb-5 flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 pb-4 dark:border-obsidian-700">
          <div className="flex items-center gap-3">
            <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-emerald-500/15 text-emerald-500">
              <ShieldCheck className="h-5 w-5" />
            </div>
            <div>
              <h2 id="vault-profile-title" className="text-lg font-semibold">
                Vault
              </h2>
              <p className="text-xs text-slate-500">
                Protected local vault · Unlocks your bank &amp; credit card PDFs
              </p>
            </div>
          </div>
          <div className="flex items-center gap-2">
            {vaultUnlocked && (fullName || readiness?.fullName) && (
              <div className="inline-flex items-center gap-1.5 rounded-full border border-emerald-500/30 bg-emerald-500/10 py-1 pl-2 pr-3 text-xs font-medium text-emerald-600 dark:text-emerald-300">
                <UserCircle2 className="h-4 w-4 text-emerald-500" />
                <span>{fullName || readiness?.fullName}</span>
              </div>
            )}
            {isFirstRunPrompt && onSkipForNow && (
              <button
                type="button"
                onClick={onSkipForNow}
                className="rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs text-slate-500 transition-colors hover:bg-slate-100 dark:border-obsidian-600 dark:hover:bg-slate-800"
              >
                Skip for now
              </button>
            )}
            {vaultUnlocked && (
              <button
                type="button"
                onClick={handleLockVault}
                className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs font-medium text-slate-600 transition-colors hover:bg-slate-100 dark:border-obsidian-600 dark:text-slate-300 dark:hover:bg-slate-800"
              >
                <Lock className="h-3.5 w-3.5 text-amber-500" />
                Lock Vault
              </button>
            )}
            <button
              onClick={onClose}
              aria-label="Close vault"
              className="rounded-lg p-1.5 text-slate-400 transition-colors hover:bg-slate-800 hover:text-white"
            >
              <X className="h-5 w-5" />
            </button>
          </div>
        </div>

        {statusMsg && (
          <div className="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-emerald-500/30 bg-emerald-500/10 px-3.5 py-2.5 text-xs text-emerald-700 dark:text-emerald-300">
            <span>{statusMsg}</span>
            {onProceedAnalysis && pendingUnlocks.length > 0 && (
              <button
                type="button"
                onClick={() => {
                  onClose();
                  onProceedAnalysis();
                }}
                className="rounded-lg bg-sage-700 px-3 py-1 font-semibold text-white hover:bg-sage-800"
              >
                Unlock &amp; Parse Now
              </button>
            )}
          </div>
        )}
        {errorMsg && (
          <div className="mb-4 rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2.5 text-xs text-rose-700 dark:text-rose-300">
            {errorMsg}
          </div>
        )}

        {/* Gate 1: Passphrase Unlock / Init */}
        {!vaultUnlocked ? (
          <div className="animate-fade-in mx-auto w-full max-w-lg space-y-5 rounded-2xl border border-amber-500/30 bg-amber-500/5 p-6 sm:p-7">
            <div className="flex items-center gap-2 text-sm font-semibold text-amber-600 dark:text-amber-400">
              <KeyRound className="h-5 w-5" />
              <span>
                {vaultInitialized
                  ? 'Unlock Your Local Vault With Master Passphrase'
                  : 'Create Your Local Vault Master Passphrase'}
              </span>
            </div>
            <p className="text-xs leading-relaxed text-slate-500 dark:text-slate-400">
              {vaultInitialized
                ? 'Your identity, cards, and account details are safely encrypted. Enter your passphrase to unlock for this session.'
                : 'Choose a master passphrase to encrypt your personal details locally. Nothing ever leaves your device.'}
            </p>
            <form onSubmit={handlePassphraseSubmit} className="space-y-3">
              <div className="relative">
                <input
                  type={showPassphrase ? 'text' : 'password'}
                  required
                  value={passphrase}
                  onChange={(e) => setPassphrase(e.target.value)}
                  placeholder="Enter master passphrase..."
                  className="w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 pr-10 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
                />
                <button
                  type="button"
                  onClick={() => setShowPassphrase((v) => !v)}
                  className="absolute right-2.5 top-2.5 text-slate-400 hover:text-slate-200"
                >
                  {showPassphrase ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                </button>
              </div>
              <button
                type="submit"
                disabled={busy}
                className="inline-flex w-full items-center justify-center gap-2 rounded-xl bg-sage-600 px-4 py-2.5 text-sm font-semibold text-white hover:bg-sage-700 disabled:opacity-50"
              >
                <Unlock className="h-4 w-4" />
                {vaultInitialized ? 'Unlock Vault' : 'Initialize & Unlock Vault'}
              </button>
            </form>
          </div>
        ) : hydrating ? (
          <div className="py-10 text-center text-xs text-slate-500">
            Loading your encrypted profile...
          </div>
        ) : step === 'name' ? (
          /* Conversational Step 1: Ask Full Name */
          <form
            onSubmit={handleContinueFromName}
            className="animate-fade-in mx-auto w-full max-w-xl space-y-5 rounded-2xl border border-emerald-500/30 bg-emerald-500/5 p-6 sm:p-7"
          >
            <div className="inline-flex items-center gap-1.5 rounded-full bg-emerald-500/15 px-3 py-1 text-xs font-medium text-emerald-500">
              <Sparkles className="h-3.5 w-3.5" />
              Step 1 of 2 · Required for Statement Unlocking
            </div>
            <h3 className="text-xl font-semibold">
              Welcome to FinVault! What&apos;s your full name?
            </h3>
            <p className="text-xs leading-relaxed text-slate-500 dark:text-slate-400">
              Many Indian banks and credit cards build PDF passwords from the first 4 letters of your name. Enter your name exactly as printed on your statements.
            </p>
            <input
              required
              autoFocus
              value={fullName}
              onChange={(e) => setFullName(e.target.value)}
              placeholder="e.g. Rushikesh Shravan Kamble"
              className="w-full rounded-xl border border-slate-300 bg-white px-4 py-3 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
            />
            <button
              type="submit"
              className="inline-flex w-full items-center justify-center gap-2 rounded-xl bg-sage-600 px-4 py-2.5 text-sm font-semibold text-white hover:bg-sage-700"
            >
              Continue
              <ArrowRight className="h-4 w-4" />
            </button>
          </form>
        ) : step === 'details' || editingIdentity ? (
          /* Conversational Step 2 (or Profile Identity Edit) */
          <form
            onSubmit={handleSaveIdentity}
            className="animate-fade-in mx-auto w-full max-w-2xl space-y-5 rounded-2xl border border-indigo-500/30 bg-indigo-500/5 p-6 sm:p-7"
          >
            <div className="flex items-center justify-between">
              <div className="inline-flex items-center gap-1.5 rounded-full bg-indigo-500/15 px-3 py-1 text-xs font-medium text-indigo-400">
                <UserCheck className="h-3.5 w-3.5" />
                {editingIdentity ? 'Edit Your Identity' : 'Step 2 of 2 · Required Identity Details'}
              </div>
              {personalSecret && (
                <button
                  type="button"
                  onClick={() => {
                    setEditingIdentity(false);
                    setStep('profile');
                  }}
                  className="text-xs text-slate-400 hover:text-white"
                >
                  Cancel
                </button>
              )}
            </div>

            <div>
              <h3 className="text-xl font-semibold">Hello {firstName}!</h3>
              <p className="mt-1 text-xs leading-relaxed text-slate-500 dark:text-slate-400">
                This information is required locally so FinVault can automatically unlock your encrypted bank, credit card, and CDSL statements without asking every time.
              </p>
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div className="sm:col-span-2">
                <label className="mb-1 block text-xs font-medium text-slate-500">Full Name *</label>
                <input
                  required
                  value={fullName}
                  onChange={(e) => setFullName(e.target.value)}
                  placeholder="Full Name as on statements"
                  className="w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
                />
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-500">
                  Date of Birth (DDMMYYYY) *
                </label>
                <input
                  required
                  value={dob}
                  onChange={(e) => setDob(e.target.value)}
                  placeholder="e.g. 15081996"
                  className="w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
                />
                <span className="mt-1 block text-[11px] text-slate-500">Used by HSBC, IDFC, SBM &amp; SBI</span>
              </div>
              <div>
                <label className="mb-1 block text-xs font-medium text-slate-500">
                  Registered Mobile Number *
                </label>
                <input
                  required
                  value={mobileNumber}
                  onChange={(e) => setMobileNumber(e.target.value)}
                  placeholder="10-digit mobile number"
                  className="w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm dark:border-obsidian-600 dark:bg-obsidian-800"
                />
                <span className="mt-1 block text-[11px] text-slate-500">Required for SBI &amp; Experian PDFs</span>
              </div>
              <div className="sm:col-span-2">
                <label className="mb-1 block text-xs font-medium text-slate-500">
                  PAN Card Number (Required for Mutual Funds / CAS)
                </label>
                <input
                  value={pan}
                  onChange={(e) => setPan(e.target.value.toUpperCase())}
                  placeholder="e.g. ABCDE1234F"
                  className="w-full rounded-xl border border-slate-300 bg-white px-3.5 py-2.5 text-sm uppercase dark:border-obsidian-600 dark:bg-obsidian-800"
                />
              </div>
            </div>

            <button
              type="submit"
              disabled={busy}
              className="inline-flex w-full items-center justify-center gap-2 rounded-xl bg-sage-600 px-4 py-2.5 text-sm font-semibold text-white hover:bg-sage-700 disabled:opacity-50"
            >
              <CheckCircle2 className="h-4 w-4" />
              {autoRunAnalysisAfterSave ? 'Save Identity & Start Analysis' : 'Save Encrypted Identity'}
            </button>
          </form>
        ) : (
          /* Profile Overview + Interactive Credit Card Stack + Bank Stack */
          <div className="space-y-6">
            {/* Personal Identity Card */}
            <div className="rounded-2xl border border-slate-200 bg-slate-50/70 p-5 dark:border-obsidian-700 dark:bg-obsidian-800/40">
              <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2.5">
                  <UserCheck className="h-5 w-5 text-emerald-500" />
                  <div>
                    <div className="text-sm font-semibold">Hello {firstName} — Personal Identity</div>
                    <div className="text-xs text-slate-500">
                      Used automatically to unlock statements from SBI, HSBC &amp; your saved banks
                    </div>
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <button
                    type="button"
                    onClick={() => setRevealIdentity((v) => !v)}
                    className="inline-flex items-center gap-1 rounded-lg border border-slate-300 px-2.5 py-1.5 text-xs font-medium hover:bg-white dark:border-obsidian-600 dark:hover:bg-slate-800"
                  >
                    {revealIdentity ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    {revealIdentity ? 'Hide' : 'Show'}
                  </button>
                  <button
                    type="button"
                    onClick={() => setEditingIdentity(true)}
                    className="inline-flex items-center gap-1 rounded-lg bg-sage-700 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-800"
                  >
                    <Pencil className="h-3.5 w-3.5" />
                    Edit Profile
                  </button>
                </div>
              </div>

              <div className="grid grid-cols-1 gap-3 sm:grid-cols-4">
                <IdentityPill label="Full Name" value={fullName || 'Missing'} />
                <IdentityPill
                  label="Date of Birth"
                  value={revealIdentity ? dob || 'Missing' : readiness?.dobMasked || 'Missing'}
                />
                <IdentityPill
                  label="Mobile Number"
                  value={revealIdentity ? mobileNumber || 'Missing' : readiness?.mobileMasked || 'Missing'}
                  warn={!readiness?.hasMobile}
                />
                <IdentityPill
                  label="PAN Number"
                  value={revealIdentity ? pan || 'Not set' : readiness?.panMasked || 'Not set'}
                />
              </div>
            </div>

            {/* Pending Unlocks from Remaining Locked PDFs */}
            {pendingUnlocks.length > 0 && (
              <div className="space-y-3 rounded-2xl border border-amber-500/40 bg-amber-500/10 p-5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex items-center gap-2 text-sm font-semibold text-amber-800 dark:text-amber-300">
                    <ShieldAlert className="h-4 w-4 text-amber-500" />
                    <span>
                      Pending for Remaining Locked PDFs ({pendingUnlocks.reduce((s, g) => s + g.lockedCount, 0)})
                    </span>
                  </div>
                  <div className="flex items-center gap-2">
                    <span className="text-[11px] text-amber-700/80 dark:text-amber-300/80">
                      Vault detected which fields each PDF hint asks for
                    </span>
                    {onProceedAnalysis && (
                      <button
                        type="button"
                        onClick={() => {
                          onClose();
                          onProceedAnalysis();
                        }}
                        className="rounded-lg bg-sage-700 px-3 py-1.5 text-xs font-semibold text-white hover:bg-sage-800"
                      >
                        Unlock &amp; Parse All
                      </button>
                    )}
                  </div>
                </div>

                <div className="space-y-2.5">
                  {pendingUnlocks.map((grp) => (
                    <div
                      key={`${grp.bank_name}_${grp.targetSection}_${grp.last4 || ''}`}
                      className="rounded-xl border border-amber-500/30 bg-white/80 p-3.5 text-xs dark:bg-obsidian-850/85"
                    >
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div>
                          <div className="flex flex-wrap items-center gap-2 font-semibold">
                            <span>{grp.issuerName}</span>
                            <span className="rounded bg-slate-200 px-2 py-0.5 text-[11px] dark:bg-obsidian-800">
                              {grp.cardOrAccountName}
                            </span>
                            {grp.last4 && (
                              <span className="rounded bg-indigo-500/15 px-2 py-0.5 font-mono text-[11px] text-indigo-500">
                                **{grp.last4}
                              </span>
                            )}
                            <span className="rounded bg-amber-500/20 px-2 py-0.5 text-[11px] text-amber-700 dark:text-amber-300">
                              {grp.lockedCount} pending
                            </span>
                          </div>
                          {grp.periods.length > 0 && (
                            <div className="mt-1 text-[11px] text-slate-500">
                              Periods: {grp.periods[0]}
                              {grp.periods.length > 1 ? ` – ${grp.periods[grp.periods.length - 1]}` : ''}
                            </div>
                          )}
                        </div>
                        <button
                          type="button"
                          onClick={() =>
                            applyPendingFocus({
                              targetSection: grp.targetSection,
                              bankName: grp.bank_name,
                              last4: grp.last4,
                              askedFields: grp.askedFields,
                              note: grp.note,
                            })
                          }
                          className="rounded-lg bg-amber-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-amber-700"
                        >
                          Add / Update {humanizeCode(grp.bank_name)} {grp.targetSection === 'CARD' ? 'Card' : 'Bank'}
                        </button>
                      </div>

                      <div className="mt-2.5 flex flex-wrap gap-1.5">
                        {grp.askedFields.map((f) => (
                          <span
                            key={f.key}
                            title={f.reason}
                            className={`inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium ${
                              f.inVault
                                ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                                : 'bg-amber-500/20 text-amber-700 dark:text-amber-300'
                            }`}
                          >
                            {f.inVault ? <CheckCircle2 className="h-3 w-3" /> : <AlertCircle className="h-3 w-3" />}
                            Asked: {f.label}
                            {f.currentMasked ? ` (${f.currentMasked})` : ''}
                          </span>
                        ))}
                      </div>
                      <p className="mt-2 text-[11px] text-slate-600 dark:text-slate-400">{grp.note}</p>
                    </div>
                  ))}
                </div>
              </div>
            )}

            {/* Credit Cards Section — Stacked Wallet */}
            <div
              ref={cardSectionRef}
              className={`space-y-4 rounded-2xl border p-5 transition-all ${
                showCardForm && activePendingNote
                  ? 'border-amber-500/60 ring-2 ring-amber-500/30'
                  : 'border-slate-200 dark:border-obsidian-700'
              }`}
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2 text-sm font-semibold">
                  <CreditCard className="h-4 w-4 text-emerald-500" />
                  <span>Credit Cards Stack</span>
                </div>
                <button
                  type="button"
                  onClick={() => setShowCardForm((v) => !v)}
                  className="rounded-lg bg-sage-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-700"
                >
                  {showCardForm ? 'Close Form' : '+ Add / Update Card'}
                </button>
              </div>

              {showCardForm && (
                <form onSubmit={handleSaveCard} className="space-y-3 rounded-xl bg-slate-50 p-3.5 dark:bg-obsidian-800/60">
                  {activePendingNote && activeAskedFields.some((f) => f.suggestedTarget === 'CARD') && (
                    <div className="rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-[11px] text-amber-800 dark:text-amber-200">
                      <span className="font-semibold">Locked PDF asks for: </span>
                      {activeAskedFields.map((f) => f.label).join(' · ')}
                    </div>
                  )}
                  <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
                    <select
                      value={cardIssuer}
                      onChange={(e) => setCardIssuer(e.target.value)}
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    >
                      {CARD_ISSUERS.map((c) => (
                        <option key={c.id} value={c.id}>
                          {c.label}
                        </option>
                      ))}
                    </select>
                    <input
                      ref={cardNumberRef}
                      required
                      value={cardNumberInput}
                      onChange={(e) => setCardNumberInput(e.target.value)}
                      placeholder="Full card no. (for HSBC last 6) or last 4"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    <input
                      value={cardNameInput}
                      onChange={(e) => setCardNameInput(e.target.value)}
                      placeholder="Card nickname (e.g. HSBC Platinum)"
                      className="rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <button
                      type="submit"
                      disabled={busy}
                      className="rounded-lg bg-sage-600 px-3.5 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      {onProceedAnalysis && pendingUnlocks.length > 0 ? 'Save & Parse Locked PDFs' : 'Save Card'}
                    </button>
                    {onProceedAnalysis && pendingUnlocks.length > 0 && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => saveCardSecret(false)}
                        className="rounded-lg border border-slate-300 bg-white px-3.5 py-2 text-xs font-medium text-slate-700 hover:bg-slate-100 disabled:opacity-50 dark:border-obsidian-600 dark:bg-obsidian-800 dark:text-slate-200 dark:hover:bg-slate-700"
                      >
                        Save Only
                      </button>
                    )}
                  </div>
                </form>
              )}

              {mergedCards.length > 0 ? (
                <CardStack
                  cards={mergedCards}
                  title="Your Credit Cards"
                  secretIdMap={secretIdMap}
                  allowReveal
                  onEditCard={(card, _sid, revealed) => {
                    setCardIssuer(card.issuer);
                    setCardNumberInput(revealed?.cardNumber || card.last4);
                    setCardNameInput(revealed?.cardName || card.cardName || '');
                    setShowCardForm(true);
                  }}
                  onDeleteCard={handleDeleteSecret}
                />
              ) : (
                <p className="text-xs text-slate-500">
                  No credit cards saved yet. Add your HSBC credit card above (full number or last 6+ digits) so HSBC statements unlock automatically.
                </p>
              )}
            </div>

            {/* Bank Accounts Section — Stacked Wallet */}
            <div
              ref={bankSectionRef}
              className={`space-y-4 rounded-2xl border p-5 transition-all ${
                showBankForm && activePendingNote
                  ? 'border-amber-500/60 ring-2 ring-amber-500/30'
                  : 'border-slate-200 dark:border-obsidian-700'
              }`}
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="flex items-center gap-2 text-sm font-semibold">
                  <Landmark className="h-4 w-4 text-emerald-500" />
                  <span>Bank &amp; Demat Accounts Stack</span>
                </div>
                <button
                  type="button"
                  onClick={() => setShowBankForm((v) => !v)}
                  className="rounded-lg bg-sage-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-700"
                >
                  {showBankForm ? 'Close Form' : '+ Add / Update Bank'}
                </button>
              </div>

              {showBankForm && (
                <form onSubmit={handleSaveBank} className="space-y-3 rounded-xl bg-slate-50 p-3.5 dark:bg-obsidian-800/60">
                  {effectiveBankPendingNote && effectiveBankAskedFields.length > 0 && (
                    <div className="rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-[11px] text-amber-800 dark:text-amber-200">
                      <span className="font-semibold">Locked PDF asks for: </span>
                      {effectiveBankAskedFields.map((f) => f.label).join(' · ')}
                      <span className="mt-0.5 block text-slate-600 dark:text-slate-300">{effectiveBankPendingNote}</span>
                    </div>
                  )}
                  <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                    <div>
                      <label className="mb-1 block text-[11px] font-medium text-slate-500">
                        Bank / Institution
                      </label>
                      <select
                        aria-label="Select bank or broker"
                        value={accountBank}
                        onChange={(e) => {
                          setAccountBank(e.target.value);
                          setActiveAskedFields([]);
                          setActivePendingNote(null);
                        }}
                        className="w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                      >
                        {BANK_BROKERS.map((b) => (
                          <option key={b.id} value={b.id}>
                            {b.label}
                          </option>
                        ))}
                      </select>
                    </div>

                    <div>
                      <label className="mb-1 flex items-center justify-between text-[11px] font-medium">
                        <span className={isMobileRequired ? 'text-amber-600 dark:text-amber-300' : 'text-slate-500'}>
                          {isMobileRequired && readiness?.hasMobile
                            ? 'Previous / Alternate Mobile No. *'
                            : `Registered / Alternate Mobile No.${isMobileRequired ? ' *' : ''}`}
                        </span>
                        <span className="text-[10px] text-slate-400">
                          {isMobileRequired
                            ? (readiness?.hasMobile ? `Current ${readiness.mobileMasked} didn't match` : 'Asked by PDF')
                            : 'Optional'}
                        </span>
                      </label>
                      <input
                        ref={bankMobileRef}
                        value={bankMobileInput}
                        onChange={(e) => setBankMobileInput(e.target.value)}
                        placeholder={
                          isMobileRequired
                            ? 'Enter earlier / alternate mobile registered then (last 5 or 10 digits)'
                            : 'Registered mobile (optional)'
                        }
                        className={`w-full rounded-lg border bg-white px-3 py-2 text-xs dark:bg-obsidian-800 ${
                          isMobileRequired
                            ? 'border-amber-500 ring-1 ring-amber-500/40'
                            : 'border-slate-300 dark:border-obsidian-600'
                        }`}
                      />
                    </div>

                    <div>
                      <label className="mb-1 flex items-center justify-between text-[11px] font-medium">
                        <span className={isAccountRequired ? 'text-amber-600 dark:text-amber-300' : 'text-slate-500'}>
                          Account Number{isAccountRequired ? ' *' : ''}
                        </span>
                        <span className="text-[10px] text-slate-400">
                          {isAccountRequired ? 'Required by PDF' : `Not asked by ${humanizeCode(accountBank)} PDF`}
                        </span>
                      </label>
                      <input
                        value={accountNumberInput}
                        onChange={(e) => setAccountNumberInput(e.target.value)}
                        placeholder={isAccountRequired ? 'Required: Bank Account Number *' : 'Account number (optional — not asked by PDF)'}
                        className={`w-full rounded-lg border bg-white px-3 py-2 text-xs dark:bg-obsidian-800 ${
                          isAccountRequired
                            ? 'border-amber-500 ring-1 ring-amber-500/40'
                            : 'border-slate-300 dark:border-obsidian-600'
                        }`}
                      />
                    </div>

                    <div>
                      <label className="mb-1 flex items-center justify-between text-[11px] font-medium">
                        <span className={isCustomerIdRequired ? 'text-amber-600 dark:text-amber-300' : 'text-slate-500'}>
                          Customer ID / CIF{isCustomerIdRequired ? ' *' : ''}
                        </span>
                        <span className="text-[10px] text-slate-400">
                          {isCustomerIdRequired ? 'Required by PDF' : `Not asked by ${humanizeCode(accountBank)} PDF`}
                        </span>
                      </label>
                      <input
                        value={customerId}
                        onChange={(e) => setCustomerId(e.target.value)}
                        placeholder={isCustomerIdRequired ? 'Required: Customer ID / CIF *' : 'Customer ID / CIF (optional — not asked by PDF)'}
                        className={`w-full rounded-lg border bg-white px-3 py-2 text-xs dark:bg-obsidian-800 ${
                          isCustomerIdRequired
                            ? 'border-amber-500 ring-1 ring-amber-500/40'
                            : 'border-slate-300 dark:border-obsidian-600'
                        }`}
                      />
                    </div>

                    <div className="sm:col-span-2">
                      <label className="mb-1 flex items-center justify-between text-[11px] font-medium text-slate-500">
                        <span>Custom PDF Password(s)</span>
                        <span className="text-[10px] text-slate-400">Direct unlock override (comma-separated)</span>
                      </label>
                      <input
                        type="password"
                        value={customPassword}
                        onChange={(e) => setCustomPassword(e.target.value)}
                        placeholder="Direct PDF password override if you know the exact statement password"
                        className="w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                      />
                    </div>
                  </div>
                  {errorMsg && (
                    <div className="rounded-lg border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-xs text-rose-600 dark:text-rose-300">
                      {errorMsg}
                    </div>
                  )}
                  <div className="flex flex-wrap gap-2">
                    <button
                      type="submit"
                      disabled={busy}
                      className="rounded-lg bg-sage-600 px-3.5 py-2 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      {onProceedAnalysis && pendingUnlocks.length > 0 ? 'Save & Parse Locked PDFs' : 'Save Bank Account'}
                    </button>
                    {onProceedAnalysis && pendingUnlocks.length > 0 && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => saveBankSecret(false)}
                        className="rounded-lg border border-slate-300 bg-white px-3.5 py-2 text-xs font-medium text-slate-700 hover:bg-slate-100 disabled:opacity-50 dark:border-obsidian-600 dark:bg-obsidian-800 dark:text-slate-200 dark:hover:bg-slate-700"
                      >
                        Save Only
                      </button>
                    )}
                  </div>
                </form>
              )}

              {bankSecrets.length > 0 ? (
                <BankStack
                  banks={bankSecrets.map(secretToUnifiedBank)}
                  vaultUnlocked={vaultUnlocked}
                  title="Your Bank & Demat Stack"
                  onEditBank={(bank, revealed) => {
                    setAccountBank(bank.bankName || 'SBI');
                    setBankMobileInput(revealed?.mobileNumber || '');
                    setAccountNumberInput(revealed?.accountNumber || '');
                    setCustomerId(revealed?.customerId || '');
                    setCustomPassword(revealed?.customPassword || '');
                    setShowBankForm(true);
                  }}
                  onDeleteBank={handleDeleteSecret}
                />
              ) : (
                <p className="text-xs text-slate-500">
                  No bank-specific overrides saved yet. Add SBI or another bank above if it uses a Customer ID, Account Number, or custom password.
                </p>
              )}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}

function IdentityPill({ label, value, warn = false }: { label: string; value: string; warn?: boolean }) {
  return (
    <div
      className={`rounded-xl border px-3 py-2.5 text-xs ${
        warn
          ? 'border-amber-500/40 bg-amber-500/10 text-amber-600 dark:text-amber-300'
          : 'border-slate-200 bg-white dark:border-obsidian-600 dark:bg-obsidian-850'
      }`}
    >
      <div className="text-[11px] text-slate-500">{label}</div>
      <div className="mt-0.5 truncate font-semibold">{value}</div>
    </div>
  );
}

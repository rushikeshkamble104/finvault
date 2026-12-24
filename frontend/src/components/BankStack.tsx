import { useState } from 'react';
import { CheckCircle2, Eye, EyeOff, Landmark, Pencil, Trash2 } from 'lucide-react';
import { api, humanizeCode } from '../api/client';
import { VaultSecretLabel } from '../types/finance';

export interface UnifiedBankItem {
  key: string;
  secretId?: number;
  label?: string;
  bankName: string;
  accountName: string;
  accountType: string;
  accountLast4?: string;
  ifsc?: string;
  balance?: number;
  hasAccountNumber?: boolean;
  hasCustomerId?: boolean;
  hasUpi?: boolean;
  hasCustomPassword?: boolean;
  mobileMasked?: string;
  inVault: boolean;
}

export function secretToUnifiedBank(sec: VaultSecretLabel): UnifiedBankItem {
  const bankName = sec.bank_name || 'Other_Bank';
  return {
    key: `${bankName}_${sec.id}`,
    secretId: sec.id,
    label: sec.label,
    bankName,
    accountName: humanizeCode(bankName),
    accountType: sec.summary?.accountType || (sec.product_name === 'Demat_CAS' ? 'Demat' : 'Savings'),
    accountLast4: sec.summary?.accountLast4 || '',
    ifsc: sec.summary?.ifsc || '',
    hasAccountNumber: sec.summary?.hasAccountNumber,
    hasCustomerId: sec.summary?.hasCustomerId,
    hasUpi: sec.summary?.hasUpi,
    hasCustomPassword: sec.summary?.hasCustomPassword,
    mobileMasked: sec.summary?.mobileMasked,
    inVault: true,
  };
}

interface BankStackProps {
  banks: UnifiedBankItem[];
  vaultUnlocked: boolean;
  title?: string;
  onEditBank?: (bank: UnifiedBankItem, revealedFields?: Record<string, string>) => void;
  onDeleteBank?: (id: number) => void;
}

const BANK_THEMES: Record<string, string> = {
  SBI: 'from-sky-950 via-blue-900 to-slate-900 border-sky-500/30',
  HDFC_Bank: 'from-slate-900 via-indigo-950 to-rose-950 border-rose-500/30',
  ICICI_Bank: 'from-amber-900 via-orange-950 to-slate-900 border-amber-500/30',
  Axis_Bank: 'from-rose-950 via-fuchsia-950 to-slate-900 border-fuchsia-500/30',
  HSBC: 'from-zinc-900 via-neutral-900 to-red-950 border-red-500/30',
  IDFC_FIRST: 'from-rose-950 via-slate-900 to-zinc-950 border-rose-500/30',
  Kotak_Bank: 'from-red-950 via-slate-900 to-zinc-950 border-red-500/30',
  Federal_Bank: 'from-blue-950 via-amber-950 to-slate-900 border-amber-500/30',
  Standard_Chartered: 'from-emerald-950 via-sky-950 to-slate-900 border-emerald-500/30',
  AU_Bank: 'from-violet-950 via-purple-950 to-slate-900 border-violet-500/30',
  DCB_Bank: 'from-teal-950 via-slate-900 to-zinc-950 border-teal-500/30',
  SBM_Bank: 'from-indigo-950 via-slate-900 to-zinc-950 border-indigo-500/30',
  Bank_of_Maharashtra: 'from-sky-950 via-slate-900 to-zinc-950 border-sky-500/30',
  CDSL_NSDL: 'from-emerald-950 via-teal-950 to-slate-900 border-emerald-500/30',
};

export function BankStack({
  banks,
  vaultUnlocked,
  title = 'Banks & Demat',
  onEditBank,
  onDeleteBank,
}: BankStackProps) {
  const [activeIdx, setActiveIdx] = useState(0);
  const [revealedKey, setRevealedKey] = useState<string | null>(null);
  const [revealedFields, setRevealedFields] = useState<Record<string, string> | null>(null);

  if (banks.length === 0) {
    return null;
  }

  const active = banks[activeIdx] ?? banks[0];
  const isShowing = Boolean(vaultUnlocked && active.secretId && revealedKey === active.key && revealedFields);

  const handleToggleReveal = async () => {
    if (!vaultUnlocked || !active.secretId) return;
    if (isShowing) {
      setRevealedKey(null);
      setRevealedFields(null);
      return;
    }
    try {
      const res = await api.revealVaultSecret(active.secretId);
      setRevealedFields(res.fields || {});
      setRevealedKey(active.key);
    } catch {
      // Vault locked
    }
  };

  const handleEdit = async () => {
    if (!onEditBank) return;
    if (vaultUnlocked && active.secretId) {
      try {
        const res = await api.revealVaultSecret(active.secretId);
        onEditBank(active, res.fields || {});
        return;
      } catch {
        // Fallback without revealed fields
      }
    }
    onEditBank(active);
  };

  const stacked = [...banks.filter((_, idx) => idx !== activeIdx).slice(0, 6), active];

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--fv-ink)]">
          <Landmark className="h-4 w-4 text-[var(--fv-accent)]" />
          <span>
            {title} ({banks.length})
          </span>
        </div>
        <span className="text-xs text-[var(--fv-ink-muted)]">Click any bank card to bring it forward</span>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Stacked Wallet */}
        <div className="lg:col-span-6">
          <div className="relative space-y-[-102px] pb-2 pt-1">
            {stacked.map((bank, pos) => {
              const origIndex = banks.findIndex((b) => b.key === bank.key);
              const gradient =
                BANK_THEMES[bank.bankName] ?? 'from-zinc-900 via-stone-900 to-neutral-950 border-stone-600/30';
              const isFront = pos === stacked.length - 1;
              const acctRef =
                isFront && isShowing && revealedFields?.accountNumber
                  ? revealedFields.accountNumber
                  : bank.accountLast4
                    ? `•••• ${bank.accountLast4}`
                    : bank.hasCustomerId
                      ? 'Customer ID saved'
                      : 'Not configured';

              return (
                <button
                  key={bank.key}
                  type="button"
                  onClick={() => {
                    setActiveIdx(origIndex >= 0 ? origIndex : 0);
                    setRevealedKey(null);
                    setRevealedFields(null);
                  }}
                  style={{ zIndex: 10 + pos }}
                  className={`relative block w-full rounded-2xl border bg-gradient-to-br ${gradient} p-5 text-left text-white shadow-xl transition-all duration-200 ${
                    isFront ? 'ring-2 ring-[var(--fv-accent)]/70' : 'opacity-95 hover:-translate-y-2'
                  }`}
                >
                  <div className="flex items-center justify-between gap-2">
                    <div className="min-w-0">
                      <div className="text-[10.5px] uppercase tracking-widest text-white/70">
                        {bank.accountType || 'Savings'}
                      </div>
                      <div className="truncate text-[15px] font-semibold tracking-tight">
                        {humanizeCode(bank.bankName)}
                        {bank.accountLast4 ? ` ····${bank.accountLast4}` : ''}
                      </div>
                    </div>
                    <span
                      className={`shrink-0 inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10px] font-medium ${
                        bank.inVault
                          ? 'bg-emerald-500/20 text-emerald-300'
                          : 'bg-white/10 text-white/75'
                      }`}
                    >
                      {bank.inVault && <CheckCircle2 className="h-3 w-3" />}
                      {bank.inVault ? 'In Vault' : 'Detected'}
                    </span>
                  </div>

                  <div className="mt-7 flex items-end justify-between gap-2">
                    <div className="font-mono text-sm tracking-widest text-white/95">{acctRef}</div>
                    <div className="text-right font-mono text-[11px] text-white/75">
                      {isFront && isShowing ? revealedFields?.ifsc || bank.ifsc || '' : bank.ifsc || ''}
                    </div>
                  </div>
                </button>
              );
            })}
          </div>
        </div>

        {/* Full Reveal Details Panel */}
        <div className="fv-card flex flex-col justify-between p-5 lg:col-span-6">
          <div className="space-y-4">
            <div className="flex items-center justify-between border-b border-[var(--fv-border)] pb-3">
              <div>
                <div className="text-[11px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
                  {active.accountType || 'Bank Account'}
                </div>
                <div className="text-[17px] font-semibold text-[var(--fv-ink)]">
                  {humanizeCode(active.bankName)}
                </div>
              </div>
              <div className="flex items-center gap-1.5">
                {vaultUnlocked && active.secretId && (
                  <button
                    type="button"
                    onClick={handleToggleReveal}
                    title={isShowing ? 'Hide bank details' : 'Reveal all saved bank details'}
                    aria-label={isShowing ? 'Hide bank details' : 'Reveal all saved bank details'}
                    className="fv-subcard inline-flex items-center gap-1 px-2.5 py-1.5 text-[11.5px] font-medium hover:border-[var(--fv-accent)]"
                  >
                    {isShowing ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                    {isShowing ? 'Hide' : 'Reveal'}
                  </button>
                )}
                {onEditBank && (
                  <button
                    type="button"
                    onClick={handleEdit}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1.5 text-[11.5px]"
                  >
                    <Pencil className="h-3 w-3" />
                    {active.inVault ? 'Edit' : 'Save'}
                  </button>
                )}
                {onDeleteBank && active.secretId && (
                  <button
                    type="button"
                    onClick={() => onDeleteBank(active.secretId!)}
                    title="Remove account"
                    className="fv-subcard p-1.5 text-[var(--fv-ink-muted)] hover:text-[var(--fv-danger)]"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            </div>

            <div className="grid grid-cols-2 gap-2.5 text-[12px]">
              <DetailCell
                label="Account Number"
                value={
                  isShowing
                    ? revealedFields?.accountNumber || '—'
                    : active.accountLast4
                      ? `•••• •••• ${active.accountLast4}`
                      : active.hasAccountNumber
                        ? '•••• Saved'
                        : 'Not set'
                }
              />
              <DetailCell
                label="Customer ID / CRN"
                value={
                  isShowing
                    ? revealedFields?.customerId || '—'
                    : active.hasCustomerId
                      ? '•••• Saved'
                      : 'Not set'
                }
              />
              <DetailCell
                label="IFSC Code"
                value={isShowing ? revealedFields?.ifsc || active.ifsc || '—' : active.ifsc || 'Not set'}
              />
              <DetailCell
                label="Registered Mobile"
                value={
                  isShowing
                    ? revealedFields?.mobileNumber || '—'
                    : active.mobileMasked || 'Profile'
                }
              />
              <DetailCell
                label="UPI ID"
                value={
                  isShowing
                    ? revealedFields?.upiId || '—'
                    : active.hasUpi
                      ? '•••• Saved'
                      : 'Not set'
                }
              />
              <DetailCell
                label="PDF Password Override"
                value={
                  isShowing
                    ? revealedFields?.customPassword || '—'
                    : active.hasCustomPassword
                      ? '•••• Saved'
                      : 'Default rules'
                }
              />
            </div>

            {!vaultUnlocked && (
              <p className="text-[11.5px] text-[var(--fv-ink-muted)]">
                Unlock Vault above to reveal account numbers, Customer IDs, IFSC codes, and passwords.
              </p>
            )}
          </div>

          <div className="mt-4 flex flex-wrap gap-1.5 border-t border-[var(--fv-border)] pt-3">
            {banks.map((b, idx) => (
              <button
                key={b.key}
                type="button"
                onClick={() => {
                  setActiveIdx(idx);
                  setRevealedKey(null);
                  setRevealedFields(null);
                }}
                style={
                  idx === activeIdx
                    ? { backgroundColor: 'var(--fv-accent)', color: '#FAF9F6' }
                    : undefined
                }
                className={`rounded-md px-2.5 py-1 text-[11px] font-medium transition-colors ${
                  idx === activeIdx
                    ? ''
                    : 'bg-[var(--fv-elevated)] text-[var(--fv-ink-secondary)] hover:text-[var(--fv-ink)]'
                }`}
              >
                {humanizeCode(b.bankName)}
                {b.accountLast4 ? ` ·${b.accountLast4}` : ''}
              </button>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

function DetailCell({ label, value }: { label: string; value: string }) {
  return (
    <div className="fv-subcard p-3">
      <div className="text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">{label}</div>
      <div className="mt-1 truncate font-mono text-[12.5px] font-semibold text-[var(--fv-ink)]">{value}</div>
    </div>
  );
}

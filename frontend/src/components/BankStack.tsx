import { useState } from 'react';
import { CheckCircle2, Eye, EyeOff, Landmark, Pencil, Trash2 } from 'lucide-react';
import { api, humanizeCode } from '../api/client';
import { VaultSecretLabel } from '../types/finance';

interface BankStackProps {
  banks: VaultSecretLabel[];
  title?: string;
  onEditBank?: (bank: VaultSecretLabel, revealedFields?: Record<string, string>) => void;
  onDeleteBank?: (id: number) => void;
}

const BANK_THEMES: Record<string, string> = {
  SBI: 'from-sky-950 via-blue-900 to-slate-900 border-sky-500/30',
  HDFC_Bank: 'from-slate-900 via-indigo-950 to-rose-950 border-rose-500/30',
  ICICI_Bank: 'from-amber-900 via-orange-950 to-slate-900 border-amber-500/30',
  Axis_Bank: 'from-rose-950 via-fuchsia-950 to-slate-900 border-fuchsia-500/30',
  HSBC: 'from-zinc-900 via-neutral-900 to-red-950 border-red-500/30',
  IDFC_FIRST: 'from-rose-950 via-slate-900 to-zinc-950 border-rose-500/30',
  CDSL_NSDL: 'from-emerald-950 via-teal-950 to-slate-900 border-emerald-500/30',
};

export function BankStack({
  banks,
  title = 'Your Bank & Demat Stack',
  onEditBank,
  onDeleteBank,
}: BankStackProps) {
  const [activeIdx, setActiveIdx] = useState(0);
  const [revealedId, setRevealedId] = useState<number | null>(null);
  const [revealedFields, setRevealedFields] = useState<Record<string, string> | null>(null);

  if (banks.length === 0) {
    return null;
  }

  const active = banks[activeIdx] ?? banks[0];
  const isShowing = revealedId === active.id && Boolean(revealedFields);

  const handleToggleReveal = async () => {
    if (isShowing) {
      setRevealedId(null);
      setRevealedFields(null);
      return;
    }
    try {
      const res = await api.revealVaultSecret(active.id);
      setRevealedFields(res.fields);
      setRevealedId(active.id);
    } catch {
      // Locked
    }
  };

  const handleEdit = async () => {
    if (!onEditBank) return;
    try {
      const res = await api.revealVaultSecret(active.id);
      onEditBank(active, res.fields);
    } catch {
      onEditBank(active);
    }
  };

  const stacked = [...banks.filter((_, idx) => idx !== activeIdx).slice(0, 5), active];

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2 text-sm font-semibold">
          <Landmark className="h-4 w-4 text-emerald-500" />
          <span>
            {title} ({banks.length})
          </span>
        </div>
        <span className="text-xs text-slate-500">Click any bank card to bring it forward</span>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        <div className="lg:col-span-6">
          <div className="relative space-y-[-118px] pb-2 pt-1">
            {stacked.map((bank, pos) => {
              const origIndex = banks.findIndex((b) => b.id === bank.id);
              const bankKey = bank.bank_name || 'Other_Bank';
              const gradient =
                BANK_THEMES[bankKey] ?? 'from-slate-800 via-slate-900 to-zinc-950 border-slate-600/30';
              const isFront = pos === stacked.length - 1;
              const acctRef = bank.summary?.accountLast4
                ? `•••• ${bank.summary.accountLast4}`
                : bank.summary?.hasCustomerId
                  ? 'Customer ID Saved'
                  : 'Vault Linked';

              return (
                <button
                  key={bank.id}
                  type="button"
                  onClick={() => {
                    setActiveIdx(origIndex >= 0 ? origIndex : 0);
                    setRevealedId(null);
                  }}
                  style={{ zIndex: 10 + pos }}
                  className={`relative block w-full rounded-2xl border bg-gradient-to-br ${gradient} p-5 text-left text-white shadow-xl transition-all duration-200 ${
                    isFront ? 'ring-2 ring-emerald-400/60' : 'opacity-95 hover:-translate-y-2'
                  }`}
                >
                  <div className="flex items-center justify-between">
                    <div>
                      <div className="text-[11px] uppercase tracking-widest text-white/70">
                        {humanizeCode(bank.product_name || 'Bank_Account')}
                      </div>
                      <div className="text-base font-semibold tracking-tight">{humanizeCode(bankKey)}</div>
                    </div>
                    <span className="inline-flex items-center gap-1 rounded-full bg-emerald-500/20 px-2 py-0.5 text-[10px] font-medium text-emerald-300">
                      <CheckCircle2 className="h-3 w-3" />
                      In Vault
                    </span>
                  </div>

                  <div className="mt-7 flex items-end justify-between">
                    <div className="font-mono text-sm tracking-widest text-white/95">
                      {isFront && isShowing && revealedFields?.accountNumber
                        ? revealedFields.accountNumber
                        : acctRef}
                    </div>
                    <div className="text-right text-[11px] text-white/70">
                      {bank.summary?.hasCustomPassword ? 'Custom PDF Pass' : 'Identity Rules'}
                    </div>
                  </div>
                </button>
              );
            })}
          </div>
        </div>

        <div className="flex flex-col justify-between rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900 lg:col-span-6">
          <div className="space-y-3">
            <div className="flex items-center justify-between border-b border-slate-200 pb-3 dark:border-slate-800">
              <div>
                <div className="text-xs uppercase tracking-wider text-slate-500">
                  {humanizeCode(active.product_name || 'Bank_Account')}
                </div>
                <div className="text-lg font-semibold">{humanizeCode(active.bank_name)}</div>
              </div>
              <div className="flex items-center gap-1.5">
                <button
                  type="button"
                  onClick={handleToggleReveal}
                  title={isShowing ? 'Hide bank credentials' : 'Reveal bank credentials'}
                  className="rounded-lg border border-slate-200 p-1.5 text-slate-500 hover:bg-slate-100 dark:border-slate-700 dark:hover:bg-slate-800"
                >
                  {isShowing ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                </button>
                {onEditBank && (
                  <button
                    type="button"
                    onClick={handleEdit}
                    className="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2 py-1 text-xs font-medium text-slate-600 hover:bg-slate-100 dark:border-slate-700 dark:text-slate-300 dark:hover:bg-slate-800"
                  >
                    <Pencil className="h-3 w-3" />
                    Edit
                  </button>
                )}
                {onDeleteBank && (
                  <button
                    type="button"
                    onClick={() => onDeleteBank(active.id)}
                    title="Remove account"
                    className="rounded-lg border border-slate-200 p-1.5 text-slate-400 hover:text-rose-500 dark:border-slate-700"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                )}
              </div>
            </div>

            <div className="grid grid-cols-3 gap-2.5 text-xs">
              <div className="rounded-lg bg-slate-50 p-3 dark:bg-slate-800/60">
                <div className="text-slate-500">Account No.</div>
                <div className="mt-1 truncate font-mono font-semibold">
                  {isShowing
                    ? revealedFields?.accountNumber || '—'
                    : active.summary?.accountLast4
                      ? `•••• ${active.summary.accountLast4}`
                      : 'Not set'}
                </div>
              </div>
              <div className="rounded-lg bg-slate-50 p-3 dark:bg-slate-800/60">
                <div className="text-slate-500">Customer ID</div>
                <div className="mt-1 truncate font-mono font-semibold">
                  {isShowing
                    ? revealedFields?.customerId || '—'
                    : active.summary?.hasCustomerId
                      ? 'Saved (••••)'
                      : 'Not set'}
                </div>
              </div>
              <div className="rounded-lg bg-slate-50 p-3 dark:bg-slate-800/60">
                <div className="text-slate-500">Reg. Mobile</div>
                <div className="mt-1 truncate font-mono font-semibold">
                  {isShowing
                    ? revealedFields?.mobileNumber || '—'
                    : active.summary?.mobileMasked || 'Profile'}
                </div>
              </div>
            </div>
          </div>

          <div className="mt-4 flex flex-wrap gap-1.5 border-t border-slate-200 pt-3 dark:border-slate-800">
            {banks.map((b, idx) => (
              <button
                key={b.id}
                type="button"
                onClick={() => {
                  setActiveIdx(idx);
                  setRevealedId(null);
                }}
                className={`rounded-md px-2.5 py-1 text-[11px] font-medium ${
                  idx === activeIdx
                    ? 'bg-emerald-600 text-white'
                    : 'bg-slate-100 text-slate-600 hover:bg-slate-200 dark:bg-slate-800 dark:text-slate-300'
                }`}
              >
                {humanizeCode(b.bank_name)}
              </button>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

import { useState } from 'react';
import { CheckCircle2, CreditCard, Eye, EyeOff, Pencil, Trash2, Wifi } from 'lucide-react';
import { api, formatINR, humanizeCode } from '../api/client';
import { DetectedCard } from '../types/finance';

interface CardStackProps {
  cards: DetectedCard[];
  title?: string;
  secretIdMap?: Record<string, number>;
  allowReveal?: boolean;
  onEditCard?: (card: DetectedCard, secretId?: number, revealedFields?: Record<string, string>) => void;
  onDeleteCard?: (secretId: number) => void;
}

const CARD_THEMES: Record<string, string> = {
  HDFC_Bank: 'from-slate-900 via-blue-950 to-rose-950 border-rose-500/30',
  ICICI_Bank: 'from-amber-900 via-orange-950 to-slate-900 border-amber-500/30',
  Axis_Bank: 'from-rose-950 via-fuchsia-950 to-slate-900 border-fuchsia-500/30',
  AU_Bank: 'from-violet-950 via-indigo-950 to-slate-900 border-violet-500/30',
  HSBC: 'from-zinc-900 via-neutral-900 to-red-950 border-red-500/30',
  SBI: 'from-sky-950 via-blue-900 to-slate-900 border-sky-500/30',
};

export function CardStack({ cards, title = 'Your Credit Cards', secretIdMap, allowReveal = false, onEditCard, onDeleteCard }: CardStackProps) {
  const [activeIdx, setActiveIdx] = useState(0);
  const [revealedCardNum, setRevealedCardNum] = useState<string | null>(null);
  const [revealedSecretId, setRevealedSecretId] = useState<number | null>(null);

  if (cards.length === 0) {
    return null;
  }

  const active = cards[activeIdx] ?? cards[0];
  const activeKey = `${active.issuer}_${active.last4}`;
  const activeSecretId = secretIdMap?.[activeKey] ?? active.secretId;
  const isShowingFull = allowReveal && Boolean(activeSecretId) && revealedSecretId === activeSecretId && Boolean(revealedCardNum);

  const handleToggleReveal = async () => {
    if (!allowReveal || !activeSecretId) return;
    if (isShowingFull) {
      setRevealedSecretId(null);
      setRevealedCardNum(null);
      return;
    }
    try {
      const res = await api.revealVaultSecret(activeSecretId);
      const num = res.fields?.cardNumber || res.fields?.cardLast4 || '';
      setRevealedCardNum(num);
      setRevealedSecretId(activeSecretId);
    } catch {
      // Ignore if locked
    }
  };

  const handleEdit = async () => {
    if (!onEditCard) return;
    if (activeSecretId) {
      try {
        const res = await api.revealVaultSecret(activeSecretId);
        onEditCard(active, activeSecretId, res.fields);
        return;
      } catch {
        // fallback without revealed fields
      }
    }
    onEditCard(active, activeSecretId);
  };
  const stacked = [
    ...cards.filter((_, idx) => idx !== activeIdx).slice(0, 5),
    active,
  ];
  const limit = Number(active.creditLimit ?? 0);
  const due = Number(active.statementDue ?? 0);
  const util = Number(active.utilizationPct ?? (limit > 0 ? (due / limit) * 100 : 0));

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2 text-sm font-semibold">
          <CreditCard className="h-4 w-4 text-emerald-500" />
          <span>{title} ({cards.length})</span>
        </div>
        <span className="text-xs text-slate-500">Click any card in the stack to bring it forward</span>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
        {/* Stacked Wallet (Apple Wallet style: headers peek cleanly above the active front card) */}
        <div className="lg:col-span-6">
          <div className="relative space-y-[-126px] pb-2 pt-1">
            {stacked.map((card, pos) => {
              const origIndex = cards.findIndex(
                (c) => c.issuer === card.issuer && c.last4 === card.last4
              );
              const gradient = CARD_THEMES[card.issuer] ?? 'from-slate-800 via-slate-900 to-zinc-950 border-slate-600/30';
              const isFront = pos === stacked.length - 1;
              return (
                <div
                  key={`${card.issuer}_${card.last4}`}
                  role="button"
                  tabIndex={0}
                  onClick={() => setActiveIdx(origIndex >= 0 ? origIndex : 0)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault();
                      setActiveIdx(origIndex >= 0 ? origIndex : 0);
                    }
                  }}
                  style={{ zIndex: 10 + pos }}
                  className={`relative block w-full cursor-pointer rounded-2xl border bg-gradient-to-br ${gradient} p-5 text-left text-white shadow-xl transition-all duration-200 ${
                    isFront ? 'ring-2 ring-emerald-400/60' : 'opacity-95 hover:-translate-y-2'
                  }`}
                >
                  <div className="flex items-center justify-between">
                    <div>
                      <div className="text-[11px] uppercase tracking-widest text-white/70">
                        {humanizeCode(card.issuer)}
                      </div>
                      <div className="text-sm font-semibold tracking-tight">
                        {card.cardName || `Card **${card.last4}`}
                      </div>
                    </div>
                    <div className="flex items-center gap-2">
                      {card.autoSaved && (
                        <span className="inline-flex items-center gap-1 rounded-full bg-emerald-500/20 px-2 py-0.5 text-[10px] font-medium text-emerald-300">
                          <CheckCircle2 className="h-3 w-3" />
                          In Vault
                        </span>
                      )}
                      <Wifi className="h-4 w-4 rotate-90 text-white/60" />
                    </div>
                  </div>

                  {/* EMV Chip */}
                  <div className="mt-4 flex items-center gap-3">
                    <div className="h-7 w-10 rounded-md border border-amber-200/40 bg-gradient-to-br from-amber-200/80 to-amber-400/60" />
                  </div>

                  <div className="mt-4 flex items-end justify-between gap-2">
                    <div className="flex min-w-0 items-center gap-1.5">
                      <span className="whitespace-nowrap font-mono text-sm tracking-[0.15em] text-white/95">
                        {isFront && isShowingFull && revealedCardNum
                          ? revealedCardNum.replace(/(.{4})/g, '$1 ').trim()
                          : `•••• •••• •••• ${card.last4}`}
                      </span>
                      {allowReveal && isFront && activeSecretId && (
                        <button
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            handleToggleReveal();
                          }}
                          title={isShowingFull ? 'Hide card number' : 'Show full card number'}
                          aria-label={isShowingFull ? 'Hide card number' : 'Show full card number'}
                          className="shrink-0 rounded-md bg-white/10 p-1 text-white/80 transition-colors hover:bg-white/20 hover:text-white"
                        >
                          {isShowingFull ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                        </button>
                      )}
                    </div>
                    <div className="shrink-0 whitespace-nowrap text-right text-xs">
                      <div className="text-[10px] text-white/60">Latest Due</div>
                      <div className="font-semibold">{formatINR(card.statementDue ?? 0)}</div>
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        </div>

        {/* Selected Card Details */}
        <div className="flex flex-col justify-between rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900 lg:col-span-6">
          <div className="space-y-4">
            <div className="flex items-center justify-between border-b border-slate-200 pb-3 dark:border-slate-800">
              <div>
                <div className="text-xs uppercase tracking-wider text-slate-500">{humanizeCode(active.issuer)}</div>
                <div className="text-lg font-semibold">{active.cardName || `Card **${active.last4}`}</div>
              </div>
              <div className="flex items-center gap-1.5">
                {allowReveal && activeSecretId && (
                  <button
                    type="button"
                    onClick={handleToggleReveal}
                    title={isShowingFull ? 'Hide card number' : 'Reveal saved card number'}
                    className="rounded-lg border border-slate-200 p-1.5 text-slate-500 hover:bg-slate-100 dark:border-slate-700 dark:hover:bg-slate-800"
                  >
                    {isShowingFull ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                  </button>
                )}
                {onEditCard && (
                  <button
                    type="button"
                    onClick={handleEdit}
                    title="Edit card details"
                    className="inline-flex items-center gap-1 rounded-lg border border-slate-200 px-2 py-1 text-xs font-medium text-slate-600 hover:bg-slate-100 dark:border-slate-700 dark:text-slate-300 dark:hover:bg-slate-800"
                  >
                    <Pencil className="h-3 w-3" />
                    Edit
                  </button>
                )}
                {onDeleteCard && activeSecretId && (
                  <button
                    type="button"
                    onClick={() => onDeleteCard(activeSecretId)}
                    title="Remove card from Vault"
                    className="rounded-lg border border-slate-200 p-1.5 text-slate-400 hover:text-rose-500 dark:border-slate-700"
                  >
                    <Trash2 className="h-3.5 w-3.5" />
                  </button>
                )}
                <span className="rounded-lg bg-slate-100 px-2.5 py-1 font-mono text-xs dark:bg-slate-800">
                  **{active.last4}
                </span>
              </div>
            </div>

            <div className="grid grid-cols-2 gap-3 text-sm">
              <div className="rounded-lg bg-slate-50 p-3 dark:bg-slate-800/60">
                <div className="text-xs text-slate-500">Statement Due</div>
                <div className="mt-1 text-lg font-bold">{formatINR(due)}</div>
              </div>
              <div className="rounded-lg bg-slate-50 p-3 dark:bg-slate-800/60">
                <div className="text-xs text-slate-500">Credit Limit</div>
                <div className="mt-1 text-lg font-bold">{limit > 0 ? formatINR(limit) : '—'}</div>
              </div>
            </div>

            <div>
              <div className="mb-1.5 flex justify-between text-xs">
                <span className="text-slate-500">Utilization {active.periodYm ? `(${humanizeCode(active.periodYm)})` : ''}</span>
                <span className="font-semibold">{util.toFixed(1)}%</span>
              </div>
              <div className="h-2 overflow-hidden rounded-full bg-slate-200 dark:bg-slate-800">
                <div
                  className={`h-full rounded-full ${util > 30 ? 'bg-amber-500' : 'bg-emerald-500'}`}
                  style={{ width: `${Math.min(100, Math.max(2, util))}%` }}
                />
              </div>
            </div>
          </div>

          <div className="mt-4 flex flex-wrap gap-1.5 pt-3 border-t border-slate-200 dark:border-slate-800">
            {cards.map((c, idx) => (
              <button
                key={`${c.issuer}_${c.last4}_pill`}
                type="button"
                onClick={() => setActiveIdx(idx)}
                className={`rounded-md px-2.5 py-1 text-[11px] font-medium ${
                  idx === activeIdx
                    ? 'bg-emerald-600 text-white'
                    : 'bg-slate-100 text-slate-600 hover:bg-slate-200 dark:bg-slate-800 dark:text-slate-300'
                }`}
              >
                {humanizeCode(c.issuer)} **{c.last4}
              </button>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

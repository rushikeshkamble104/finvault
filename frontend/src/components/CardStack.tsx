import { useState } from 'react';
import { CheckCircle2, CreditCard, Wifi } from 'lucide-react';
import { formatINR, humanizeCode } from '../api/client';
import { DetectedCard } from '../types/finance';

interface CardStackProps {
  cards: DetectedCard[];
  title?: string;
}

const CARD_THEMES: Record<string, string> = {
  HDFC_Bank: 'from-slate-900 via-blue-950 to-rose-950 border-rose-500/30',
  ICICI_Bank: 'from-amber-900 via-orange-950 to-slate-900 border-amber-500/30',
  Axis_Bank: 'from-rose-950 via-fuchsia-950 to-slate-900 border-fuchsia-500/30',
  AU_Bank: 'from-violet-950 via-indigo-950 to-slate-900 border-violet-500/30',
  HSBC: 'from-zinc-900 via-neutral-900 to-red-950 border-red-500/30',
  SBI: 'from-sky-950 via-blue-900 to-slate-900 border-sky-500/30',
};

export function CardStack({ cards, title = 'Your Credit Cards' }: CardStackProps) {
  const [activeIdx, setActiveIdx] = useState(0);

  if (cards.length === 0) {
    return null;
  }

  const active = cards[activeIdx] ?? cards[0];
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
                <button
                  key={`${card.issuer}_${card.last4}`}
                  type="button"
                  onClick={() => setActiveIdx(origIndex >= 0 ? origIndex : 0)}
                  style={{ zIndex: 10 + pos }}
                  className={`relative block w-full rounded-2xl border bg-gradient-to-br ${gradient} p-5 text-left text-white shadow-xl transition-all duration-200 ${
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

                  <div className="mt-4 flex items-end justify-between">
                    <div className="font-mono text-base tracking-[0.22em] text-white/95">
                      •••• •••• •••• {card.last4}
                    </div>
                    <div className="text-right text-xs">
                      <div className="text-[10px] text-white/60">Latest Due</div>
                      <div className="font-semibold">{formatINR(card.statementDue ?? 0)}</div>
                    </div>
                  </div>
                </button>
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
              <span className="rounded-lg bg-slate-100 px-2.5 py-1 font-mono text-xs dark:bg-slate-800">
                **{active.last4}
              </span>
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

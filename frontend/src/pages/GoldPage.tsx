import { useEffect, useState } from 'react';
import { Coins, Plus, Trash2 } from 'lucide-react';
import { api, formatINR } from '../api/client';
import { GoldHolding, GoldSummary } from '../types/finance';

export function GoldPage({ defaultOwner }: { defaultOwner?: string }) {
  const [items, setItems] = useState<GoldHolding[]>([]);
  const [summary, setSummary] = useState<GoldSummary | null>(null);
  const [personName, setPersonName] = useState(defaultOwner || 'Owner');
  const [purchaseDate, setPurchaseDate] = useState('2026-12-01');
  const [weight, setWeight] = useState('');
  const [purity, setPurity] = useState('24K');
  const [amount, setAmount] = useState('');
  const [rate24k, setRate24k] = useState('');

  const load = () => {
    Promise.all([api.getGoldHoldings(), api.getGoldSummary()])
      .then(([list, sum]) => {
        setItems(list);
        setSummary(sum);
      })
      .catch(() => {});
  };

  useEffect(() => {
    load();
  }, []);

  return (
    <div className="space-y-5">
      <div className="fv-card p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex items-center gap-2.5">
            <Coins className="h-5 w-5 text-[var(--fv-gold)]" />
            <div>
              <h2 className="text-[16px] font-semibold">Gold Inventory &amp; Valuation</h2>
              <p className="text-[12px] text-[var(--fv-ink-muted)]">Track physical/digital gold purchases by purity &amp; live INR valuation.</p>
            </div>
          </div>
          <div className="flex items-center gap-2">
            <input type="number" value={rate24k} onChange={(e) => setRate24k(e.target.value)} placeholder="24K ₹/g rate" className="fv-input w-32 px-2.5 py-1.5 text-[12px]" />
            <button
              onClick={async () => {
                const r = Number(rate24k);
                if (r > 0) {
                  await api.saveManualGoldPrices({ '24K': r, '22K': Math.round(r * 0.916), '18K': Math.round(r * 0.75) });
                  load();
                }
              }}
              className="fv-btn-gold px-3 py-1.5 text-[12px]"
            >
              Set Rates
            </button>
          </div>
        </div>

        {summary && (
          <div className="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-4">
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Net Weight</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{summary.netWeightGrams} g</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Cost Basis</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{formatINR(summary.goldOnlyCostBasis)}</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">Current Value</div><div className="mt-1 text-[16px] font-semibold tabular-nums">{summary.currentValue != null ? formatINR(summary.currentValue) : 'Set rate'}</div></div>
            <div className="fv-subcard p-3.5"><div className="text-[11px] text-[var(--fv-ink-muted)]">P&amp;L</div><div className="mt-1 text-[16px] font-semibold tabular-nums text-[var(--fv-accent)]">{summary.profitLoss != null ? formatINR(summary.profitLoss) : '—'}</div></div>
          </div>
        )}
      </div>

      <form
        onSubmit={async (e) => {
          e.preventDefault();
          await api.createGoldHolding({
            personName,
            purchaseDate,
            purchaseWeightGrams: Number(weight),
            purity,
            purchaseAmount: Number(amount) || 0,
          });
          setWeight('');
          setAmount('');
          load();
        }}
        className="fv-card grid grid-cols-1 gap-2.5 p-5 sm:grid-cols-5"
      >
        <input value={personName} onChange={(e) => setPersonName(e.target.value)} placeholder="Owner" className="fv-input px-3 py-2 text-[12.5px]" />
        <input type="date" value={purchaseDate} onChange={(e) => setPurchaseDate(e.target.value)} className="fv-input px-3 py-2 text-[12.5px]" />
        <input required type="number" step="0.001" value={weight} onChange={(e) => setWeight(e.target.value)} placeholder="Grams (g)" className="fv-input px-3 py-2 text-[12.5px]" />
        <select value={purity} onChange={(e) => setPurity(e.target.value)} className="fv-input px-3 py-2 text-[12.5px]">
          <option value="24K">24K (999)</option>
          <option value="22K">22K (916)</option>
          <option value="18K">18K (750)</option>
        </select>
        <input required type="number" value={amount} onChange={(e) => setAmount(e.target.value)} placeholder="Total INR" className="fv-input px-3 py-2 text-[12.5px]" />
        <button type="submit" className="fv-btn-primary sm:col-span-5 inline-flex items-center justify-center gap-1.5 py-2 text-[12.5px]">
          <Plus className="h-4 w-4" /> Add Gold Entry
        </button>
      </form>

      <div className="fv-card p-5">
        <div className="space-y-2">
          {items.length === 0 ? (
            <p className="text-[12.5px] text-[var(--fv-ink-muted)]">No gold purchases recorded yet.</p>
          ) : (
            items.map((g) => (
              <div key={g.id} className="fv-subcard flex items-center justify-between px-3.5 py-2.5 text-[12.5px]">
                <div>
                  <strong>{g.purity} · {g.purchaseWeightGrams}g</strong> ({g.personName}) · {g.purchaseDate}
                  <div className="text-[11px] text-[var(--fv-ink-muted)]">Cost {formatINR(g.purchaseAmount)} {g.currentValue != null ? `· Now ${formatINR(g.currentValue)}` : ''}</div>
                </div>
                <button onClick={() => api.deleteGoldHolding(g.id).then(load)} className="text-rose-500 hover:opacity-80">
                  <Trash2 className="h-4 w-4" />
                </button>
              </div>
            ))
          )}
        </div>
      </div>
    </div>
  );
}

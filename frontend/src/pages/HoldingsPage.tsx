import { useState } from 'react';
import { Pencil, Plus, Trash2 } from 'lucide-react';
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { api, formatCompactINR, formatINR } from '../api/client';
import { AssetType, Holding, HoldingInput } from '../types/finance';

interface HoldingsPageProps {
  holdings: Holding[];
  onChanged: () => void;
}

const ASSET_TABS: Array<{ id: 'ALL' | AssetType; label: string }> = [
  { id: 'ALL', label: 'All' },
  { id: 'BANK', label: 'Bank Balances' },
  { id: 'FD', label: 'Fixed Deposits' },
  { id: 'RD', label: 'Recurring Deposits' },
  { id: 'STOCK', label: 'Stocks' },
  { id: 'MF', label: 'Mutual Funds' },
];

const EMPTY_FORM: HoldingInput = {
  assetType: 'BANK',
  institution: '',
  name: '',
  accountRef: '',
  currentValue: 0,
  investedValue: 0,
  interestRate: null,
  maturityDate: null,
};

export function HoldingsPage({ holdings, onChanged }: HoldingsPageProps) {
  const [filter, setFilter] = useState<'ALL' | AssetType>('ALL');
  const [editing, setEditing] = useState<Holding | null>(null);
  const [showForm, setShowForm] = useState(false);
  const [form, setForm] = useState<HoldingInput>(EMPTY_FORM);
  const [error, setError] = useState<string | null>(null);

  const visible = filter === 'ALL' ? holdings : holdings.filter((h) => h.assetType === filter);

  const chartData = (['BANK', 'FD', 'RD', 'STOCK', 'MF'] as AssetType[]).map((type) => ({
    type,
    value: holdings.filter((h) => h.assetType === type).reduce((acc, h) => acc + Number(h.currentValue), 0),
  }));

  const openCreate = () => {
    setEditing(null);
    setForm({ ...EMPTY_FORM, assetType: filter === 'ALL' ? 'BANK' : filter });
    setError(null);
    setShowForm(true);
  };

  const openEdit = (h: Holding) => {
    setEditing(h);
    setForm({
      assetType: h.assetType,
      institution: h.institution,
      name: h.name,
      accountRef: h.accountRef ?? '',
      currentValue: Number(h.currentValue),
      investedValue: Number(h.investedValue),
      interestRate: h.interestRate ?? null,
      maturityDate: h.maturityDate ?? null,
    });
    setError(null);
    setShowForm(true);
  };

  const handleSave = async (e: React.FormEvent) => {
    e.preventDefault();
    setError(null);
    try {
      const isMarketAsset = form.assetType === 'STOCK' || form.assetType === 'MF';
      const payload: HoldingInput = {
        ...form,
        maturityDate: !isMarketAsset && form.maturityDate ? form.maturityDate : null,
        interestRate:
          isMarketAsset || form.interestRate === null || Number.isNaN(Number(form.interestRate))
            ? null
            : Number(form.interestRate),
      };
      if (editing) {
        await api.updateHolding(editing.id, payload);
      } else {
        await api.createHolding(payload);
      }
      setShowForm(false);
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Save failed');
    }
  };

  const handleDelete = async (id: number) => {
    await api.deleteHolding(id);
    onChanged();
  };

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <h1 className="text-[26px] font-semibold tracking-tight text-[var(--fv-ink)]">
          Accounts &amp; Holdings
        </h1>
        <button onClick={openCreate} className="fv-btn-primary inline-flex items-center gap-2 px-4 py-2 text-[13px]">
          <Plus className="h-4 w-4" />
          Add Holding
        </button>
      </div>

      <div className="fv-card p-5">
        <h2 className="mb-3 text-[12px] font-semibold uppercase tracking-[0.08em] text-[var(--fv-ink-muted)]">
          Holdings by Category
        </h2>
        <div className="h-52">
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={chartData}>
              <CartesianGrid strokeDasharray="3 3" stroke="var(--fv-grid)" />
              <XAxis dataKey="type" tick={{ fill: 'var(--fv-axis)', fontSize: 12 }} />
              <YAxis tickFormatter={formatCompactINR} width={64} tick={{ fill: 'var(--fv-axis)', fontSize: 11 }} />
              <Tooltip
                formatter={(val: number) => formatINR(val)}
                contentStyle={{ backgroundColor: 'var(--fv-tooltip-bg)', borderColor: 'var(--fv-tooltip-border)', borderRadius: 10 }}
              />
              <Bar dataKey="value" name="Value" fill="#9E2A47" radius={[6, 6, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      <div className="flex flex-wrap gap-1.5 border-b border-[var(--fv-border)] pb-3">
        {ASSET_TABS.map((tab) => (
          <button
            key={tab.id}
            onClick={() => setFilter(tab.id)}
            style={
              filter === tab.id
                ? { backgroundColor: 'var(--fv-accent-soft)', color: 'var(--fv-accent)', borderColor: 'var(--fv-accent)' }
                : undefined
            }
            className={`rounded-lg border px-3 py-1.5 text-[12px] font-medium transition-colors ${
              filter === tab.id
                ? ''
                : 'border-transparent text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]'
            }`}
          >
            {tab.label}
          </button>
        ))}
      </div>

      <div className="fv-card overflow-x-auto">
        <table className="w-full text-left text-[12.5px]">
          <thead className="bg-[var(--fv-elevated)] text-[10.5px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
            <tr>
              <th className="px-4 py-3 font-medium">Type</th>
              <th className="px-4 py-3 font-medium">Institution</th>
              <th className="px-4 py-3 font-medium">Account / Security</th>
              <th className="px-4 py-3 text-right font-medium">Invested</th>
              <th className="px-4 py-3 text-right font-medium">Current Value</th>
              <th className="px-4 py-3 text-right font-medium">Returns (P&amp;L)</th>
              <th className="px-4 py-3 text-right font-medium">Rate / Maturity</th>
              <th className="px-4 py-3 text-right font-medium">Actions</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-[var(--fv-border)] tabular-nums">
            {visible.length === 0 ? (
              <tr>
                <td colSpan={8} className="px-4 py-10 text-center text-[var(--fv-ink-muted)]">
                  No holdings found for this filter.
                </td>
              </tr>
            ) : (
              visible.map((h) => {
                const isMarket = h.assetType === 'STOCK' || h.assetType === 'MF';
                const inv = Number(h.investedValue || 0);
                const cur = Number(h.currentValue || 0);
                const ret = cur - inv;
                const retPct = inv > 0 ? (ret / inv) * 100 : null;
                const retColor = ret > 0 ? 'var(--fv-profit)' : ret < 0 ? 'var(--fv-danger)' : 'var(--fv-ink-muted)';
                return (
                <tr key={h.id} className="hover:bg-[var(--fv-elevated)]/60">
                  <td className="px-4 py-2.5 font-semibold text-[var(--fv-ink)]">{h.assetType}</td>
                  <td className="px-4 py-2.5 text-[var(--fv-ink-secondary)]">{h.institution}</td>
                  <td className="max-w-[220px] truncate px-4 py-2.5">
                    <div className="truncate font-medium text-[var(--fv-ink)]">{h.name}</div>
                    {h.accountRef && <div className="truncate text-[11px] text-[var(--fv-ink-muted)]">{h.accountRef}</div>}
                  </td>
                  <td className="px-4 py-2.5 text-right text-[var(--fv-ink-secondary)]">{formatINR(h.investedValue)}</td>
                  <td className="px-4 py-2.5 text-right font-semibold text-[var(--fv-ink)]">{formatINR(h.currentValue)}</td>
                  <td className="px-4 py-2.5 text-right text-[11.5px]">
                    {isMarket && inv > 0 ? (
                      <div className="font-semibold" style={{ color: retColor }}>
                        {ret > 0 ? '+' : ''}
                        {formatINR(ret)}
                        {retPct != null && (
                          <span className="block text-[10.5px]">
                            {ret > 0 ? '+' : ''}
                            {retPct.toFixed(2)}%
                          </span>
                        )}
                      </div>
                    ) : (
                      <span className="text-[var(--fv-ink-muted)]">—</span>
                    )}
                  </td>
                  <td className="px-4 py-2.5 text-right text-[11px] text-[var(--fv-ink-muted)]">
                    {isMarket ? (
                      '—'
                    ) : (
                      <>
                        {h.interestRate ? `${h.interestRate}%` : '—'}
                        {h.maturityDate ? ` · ${h.maturityDate}` : ''}
                      </>
                    )}
                  </td>
                  <td className="px-4 py-2.5 text-right">
                    <div className="inline-flex items-center gap-1.5">
                      <button
                        onClick={() => openEdit(h)}
                        className="rounded p-1.5 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-accent)]"
                      >
                        <Pencil className="h-3.5 w-3.5" />
                      </button>
                      <button
                        onClick={() => handleDelete(h.id)}
                        className="rounded p-1.5 text-[var(--fv-ink-muted)] hover:bg-[var(--fv-danger-soft)] hover:text-[var(--fv-danger)]"
                      >
                        <Trash2 className="h-3.5 w-3.5" />
                      </button>
                    </div>
                  </td>
                </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>

      {showForm && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4">
          <form onSubmit={handleSave} className="fv-card animate-modal-pop w-full max-w-md space-y-4 p-6">
            <h3 className="text-[17px] font-semibold text-[var(--fv-ink)]">
              {editing ? 'Edit Holding' : 'Add Holding'}
            </h3>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                Type
                <select
                  value={form.assetType}
                  onChange={(e) => setForm({ ...form, assetType: e.target.value as AssetType })}
                  className="fv-input mt-1 w-full px-3 py-2 text-[13px]"
                >
                  <option value="BANK">Bank Balance</option>
                  <option value="FD">Fixed Deposit (FD)</option>
                  <option value="RD">Recurring Deposit (RD)</option>
                  <option value="STOCK">Stock</option>
                  <option value="MF">Mutual Fund</option>
                </select>
              </label>
              <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                Institution
                <input
                  required
                  value={form.institution}
                  onChange={(e) => setForm({ ...form, institution: e.target.value })}
                  placeholder="HDFC / Zerodha / SBI"
                  className="fv-input mt-1 w-full px-3 py-2 text-[13px]"
                />
              </label>
            </div>
            <label className="block text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
              Account / Fund / Stock Name
              <input
                required
                value={form.name}
                onChange={(e) => setForm({ ...form, name: e.target.value })}
                className="fv-input mt-1 w-full px-3 py-2 text-[13px]"
              />
            </label>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                Invested Value (₹)
                <input
                  type="number"
                  step="0.01"
                  required
                  value={form.investedValue ?? 0}
                  onChange={(e) => setForm({ ...form, investedValue: Number(e.target.value) })}
                  className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                />
              </label>
              <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                Current Value (₹)
                <input
                  type="number"
                  step="0.01"
                  required
                  value={form.currentValue}
                  onChange={(e) => setForm({ ...form, currentValue: Number(e.target.value) })}
                  className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                />
              </label>
            </div>
            {form.assetType === 'STOCK' || form.assetType === 'MF' ? (
              (() => {
                const inv = Number(form.investedValue || 0);
                const cur = Number(form.currentValue || 0);
                const ret = cur - inv;
                const pct = inv > 0 ? (ret / inv) * 100 : null;
                const color = ret > 0 ? 'var(--fv-profit)' : ret < 0 ? 'var(--fv-danger)' : 'var(--fv-ink-muted)';
                const bg = ret > 0 ? 'var(--fv-profit-soft)' : ret < 0 ? 'var(--fv-danger-soft)' : 'var(--fv-elevated)';
                return (
                  <div
                    className="flex items-center justify-between rounded-lg px-3 py-2 text-[12px] tabular-nums"
                    style={{ backgroundColor: bg, color }}
                  >
                    <span className="font-medium">Returns (P&amp;L)</span>
                    <span className="font-semibold">
                      {inv > 0
                        ? `${ret > 0 ? '+' : ''}${formatINR(ret)}${pct != null ? ` (${ret > 0 ? '+' : ''}${pct.toFixed(2)}%)` : ''}`
                        : 'Enter invested amount'}
                    </span>
                  </div>
                );
              })()
            ) : (
              <div className="grid grid-cols-2 gap-3">
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Interest Rate (%)
                  <input
                    type="number"
                    step="0.01"
                    value={form.interestRate ?? ''}
                    onChange={(e) =>
                      setForm({ ...form, interestRate: e.target.value ? Number(e.target.value) : null })
                    }
                    className="fv-input tabular-nums mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
                <label className="text-[11.5px] font-medium text-[var(--fv-ink-secondary)]">
                  Maturity Date
                  <input
                    type="date"
                    value={form.maturityDate ?? ''}
                    onChange={(e) => setForm({ ...form, maturityDate: e.target.value || null })}
                    className="fv-input mt-1 w-full px-3 py-2 text-[13px]"
                  />
                </label>
              </div>
            )}
            {error && <p className="text-[12px] text-[var(--fv-danger)]">{error}</p>}
            <div className="flex justify-end gap-2 pt-2">
              <button type="button" onClick={() => setShowForm(false)} className="fv-btn-secondary px-4 py-2 text-[13px]">
                Cancel
              </button>
              <button type="submit" className="fv-btn-primary px-4 py-2 text-[13px]">
                Save
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}

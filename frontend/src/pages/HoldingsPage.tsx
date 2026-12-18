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
      const payload: HoldingInput = {
        ...form,
        maturityDate: form.maturityDate ? form.maturityDate : null,
        interestRate: form.interestRate === null || Number.isNaN(Number(form.interestRate)) ? null : Number(form.interestRate),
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
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold tracking-tight">Accounts &amp; Holdings</h1>
          <p className="text-sm text-slate-500 dark:text-slate-400">
            Bank balances, FDs, RDs, Stocks, and Mutual Funds from CAS/bank PDFs and manual entries.
          </p>
        </div>
        <button
          onClick={openCreate}
          className="inline-flex items-center gap-2 rounded-lg bg-emerald-600 px-4 py-2 text-sm font-medium text-white hover:bg-emerald-700"
        >
          <Plus className="h-4 w-4" />
          Add Holding
        </button>
      </div>

      <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
        <h2 className="mb-3 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
          Holdings by Category
        </h2>
        <div className="h-52">
          <ResponsiveContainer width="100%" height="100%">
            <BarChart data={chartData}>
              <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
              <XAxis dataKey="type" />
              <YAxis tickFormatter={formatCompactINR} width={64} />
              <Tooltip formatter={(val: number) => formatINR(val)} />
              <Bar dataKey="value" name="Value" fill="#10b981" radius={[6, 6, 0, 0]} />
            </BarChart>
          </ResponsiveContainer>
        </div>
      </div>

      <div className="flex flex-wrap gap-2">
        {ASSET_TABS.map((tab) => (
          <button
            key={tab.id}
            onClick={() => setFilter(tab.id)}
            className={`rounded-lg px-3 py-1.5 text-xs font-medium transition-colors ${
              filter === tab.id
                ? 'bg-slate-900 text-white dark:bg-emerald-600'
                : 'bg-white text-slate-600 hover:bg-slate-100 dark:bg-slate-900 dark:text-slate-300 dark:hover:bg-slate-800'
            }`}
          >
            {tab.label}
          </button>
        ))}
      </div>

      <div className="overflow-x-auto rounded-xl border border-slate-200 bg-white dark:border-slate-800 dark:bg-slate-900">
        <table className="w-full text-left text-xs">
          <thead className="border-b border-slate-200 bg-slate-50 text-[11px] uppercase text-slate-500 dark:border-slate-800 dark:bg-slate-800/50 dark:text-slate-400">
            <tr>
              <th className="px-3 py-2.5">Type</th>
              <th className="px-3 py-2.5">Institution</th>
              <th className="px-3 py-2.5">Account / Security</th>
              <th className="px-3 py-2.5 text-right">Invested</th>
              <th className="px-3 py-2.5 text-right">Current Value</th>
              <th className="px-3 py-2.5 text-right">Rate / Maturity</th>
              <th className="px-3 py-2.5">Source</th>
              <th className="px-3 py-2.5 text-right">Actions</th>
            </tr>
          </thead>
          <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
            {visible.length === 0 ? (
              <tr>
                <td colSpan={8} className="px-3 py-8 text-center text-slate-500">
                  No holdings found for this filter.
                </td>
              </tr>
            ) : (
              visible.map((h) => (
                <tr key={h.id} className="hover:bg-slate-50 dark:hover:bg-slate-800/40">
                  <td className="px-3 py-2.5 font-semibold">{h.assetType}</td>
                  <td className="px-3 py-2.5">{h.institution}</td>
                  <td className="px-3 py-2.5 max-w-[200px] truncate">
                    <div className="font-medium truncate">{h.name}</div>
                    {h.accountRef && <div className="text-[11px] text-slate-500 truncate">{h.accountRef}</div>}
                  </td>
                  <td className="px-3 py-2.5 text-right">{formatINR(h.investedValue)}</td>
                  <td className="px-3 py-2.5 text-right font-semibold">{formatINR(h.currentValue)}</td>
                  <td className="px-3 py-2.5 text-right text-[11px] text-slate-500">
                    {h.interestRate ? `${h.interestRate}%` : '—'}
                    {h.maturityDate ? ` · ${h.maturityDate}` : ''}
                  </td>
                  <td className="px-3 py-2.5 text-[11px]">{h.source}</td>
                  <td className="px-3 py-2.5 text-right">
                    <div className="inline-flex items-center gap-2">
                      <button onClick={() => openEdit(h)} className="text-slate-500 hover:text-emerald-600">
                        <Pencil className="h-4 w-4" />
                      </button>
                      <button onClick={() => handleDelete(h.id)} className="text-slate-500 hover:text-rose-600">
                        <Trash2 className="h-4 w-4" />
                      </button>
                    </div>
                  </td>
                </tr>
              ))
            )}
          </tbody>
        </table>
      </div>

      {showForm && (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4">
          <form
            onSubmit={handleSave}
            className="w-full max-w-md space-y-4 rounded-xl bg-white p-6 shadow-xl dark:bg-slate-900"
          >
            <h3 className="text-lg font-semibold">{editing ? 'Edit Holding' : 'Add Holding'}</h3>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-xs font-medium">
                Type
                <select
                  value={form.assetType}
                  onChange={(e) => setForm({ ...form, assetType: e.target.value as AssetType })}
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                >
                  <option value="BANK">Bank Balance</option>
                  <option value="FD">Fixed Deposit (FD)</option>
                  <option value="RD">Recurring Deposit (RD)</option>
                  <option value="STOCK">Stock</option>
                  <option value="MF">Mutual Fund</option>
                </select>
              </label>
              <label className="text-xs font-medium">
                Institution
                <input
                  required
                  value={form.institution}
                  onChange={(e) => setForm({ ...form, institution: e.target.value })}
                  placeholder="HDFC / Zerodha / SBI"
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                />
              </label>
            </div>
            <label className="block text-xs font-medium">
              Account / Fund / Stock Name
              <input
                required
                value={form.name}
                onChange={(e) => setForm({ ...form, name: e.target.value })}
                className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
              />
            </label>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-xs font-medium">
                Invested Value (₹)
                <input
                  type="number"
                  step="0.01"
                  required
                  value={form.investedValue ?? 0}
                  onChange={(e) => setForm({ ...form, investedValue: Number(e.target.value) })}
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                />
              </label>
              <label className="text-xs font-medium">
                Current Value (₹)
                <input
                  type="number"
                  step="0.01"
                  required
                  value={form.currentValue}
                  onChange={(e) => setForm({ ...form, currentValue: Number(e.target.value) })}
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                />
              </label>
            </div>
            <div className="grid grid-cols-2 gap-3">
              <label className="text-xs font-medium">
                Interest Rate (%)
                <input
                  type="number"
                  step="0.01"
                  value={form.interestRate ?? ''}
                  onChange={(e) =>
                    setForm({ ...form, interestRate: e.target.value ? Number(e.target.value) : null })
                  }
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                />
              </label>
              <label className="text-xs font-medium">
                Maturity Date
                <input
                  type="date"
                  value={form.maturityDate ?? ''}
                  onChange={(e) => setForm({ ...form, maturityDate: e.target.value || null })}
                  className="mt-1 w-full rounded-lg border border-slate-300 bg-white px-3 py-2 text-sm dark:border-slate-700 dark:bg-slate-800"
                />
              </label>
            </div>
            {error && <p className="text-xs text-rose-500">{error}</p>}
            <div className="flex justify-end gap-2 pt-2">
              <button
                type="button"
                onClick={() => setShowForm(false)}
                className="rounded-lg border border-slate-300 px-4 py-2 text-sm dark:border-slate-700"
              >
                Cancel
              </button>
              <button
                type="submit"
                className="rounded-lg bg-emerald-600 px-4 py-2 text-sm font-medium text-white hover:bg-emerald-700"
              >
                Save
              </button>
            </div>
          </form>
        </div>
      )}
    </div>
  );
}

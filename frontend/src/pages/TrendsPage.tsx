import { useEffect, useState } from 'react';
import { Bar, BarChart, CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts';
import { api, formatCompactINR, formatINR, humanizeCode } from '../api/client';
import { TransactionRow, TrendsOverview } from '../types/finance';

interface TrendsPageProps {
  trends: TrendsOverview | null;
}

export function TrendsPage({ trends }: TrendsPageProps) {
  const monthly = trends?.monthly ?? [];
  const yearly = trends?.yearly ?? [];
  const categories = trends?.categories ?? [];
  const ccHistory = trends?.creditUtilizationHistory ?? [];

  const [txns, setTxns] = useState<TransactionRow[]>([]);
  const [search, setSearch] = useState('');
  const [txnType, setTxnType] = useState('');

  useEffect(() => {
    api
      .getTransactions({ search: search || undefined, txnType: txnType || undefined })
      .then(setTxns)
      .catch(() => setTxns([]));
  }, [search, txnType]);

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold tracking-tight">Trends</h1>
        <p className="text-sm text-slate-500 dark:text-slate-400">
          Year-on-Year (YoY) and Month-on-Month (MoM) income, spend, utilization, and ledger history.
        </p>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Month-on-Month Income vs Spend
          </h2>
          {monthly.length === 0 ? (
            <EmptyChart message="Sync statements or email alerts to populate MoM cashflow." />
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={monthly}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
                  <XAxis dataKey="month" />
                  <YAxis tickFormatter={formatCompactINR} width={64} />
                  <Tooltip formatter={(val: number) => formatINR(val)} />
                  <Legend />
                  <Line type="monotone" dataKey="income" name="Income" stroke="#10b981" strokeWidth={2} />
                  <Line type="monotone" dataKey="spend" name="Spend" stroke="#f43f5e" strokeWidth={2} />
                </LineChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Year-on-Year Summary (Up to 5 Years)
          </h2>
          {yearly.length === 0 ? (
            <EmptyChart message="No annual transaction rollups yet." />
          ) : (
            <div className="h-64">
              <ResponsiveContainer width="100%" height="100%">
                <BarChart data={yearly}>
                  <CartesianGrid strokeDasharray="3 3" stroke="#334155" opacity={0.2} />
                  <XAxis dataKey="year" />
                  <YAxis tickFormatter={formatCompactINR} width={64} />
                  <Tooltip formatter={(val: number) => formatINR(val)} />
                  <Legend />
                  <Bar dataKey="income" name="Income" fill="#10b981" radius={[4, 4, 0, 0]} />
                  <Bar dataKey="spend" name="Spend" fill="#f43f5e" radius={[4, 4, 0, 0]} />
                </BarChart>
              </ResponsiveContainer>
            </div>
          )}
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Top Spend Categories
          </h2>
          {categories.length === 0 ? (
            <p className="text-sm text-slate-500">Category breakdown appears once transactions are extracted.</p>
          ) : (
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-2">
              {categories.map((c) => (
                <div key={c.category} className="flex items-center justify-between rounded-lg bg-slate-50 px-3 py-2 text-sm dark:bg-slate-800/60">
                  <span className="font-medium">{c.category}</span>
                  <span className="font-semibold">{formatINR(c.total_spend)}</span>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
          <h2 className="mb-4 text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Credit Card Utilization History
          </h2>
          {ccHistory.length === 0 ? (
            <p className="text-sm text-slate-500">Credit card cycle utilization appears once card statements are parsed.</p>
          ) : (
            <div className="space-y-2">
              {ccHistory.map((row, idx) => (
                <div key={idx} className="flex items-center justify-between rounded-lg bg-slate-50 px-3 py-2 text-xs dark:bg-slate-800/60">
                  <div>
                    <span className="font-semibold">{humanizeCode(row.bank_name)}</span> · {humanizeCode(row.card_name)} ({humanizeCode(row.period_ym)})
                  </div>
                  <div>
                    {formatINR(row.statement_due)} / {formatINR(row.credit_limit)} (<strong>{row.utilization_pct}%</strong>)
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>

      <div className="rounded-xl border border-slate-200 bg-white p-5 dark:border-slate-800 dark:bg-slate-900">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <h2 className="text-sm font-semibold uppercase tracking-wider text-slate-500 dark:text-slate-400">
            Transactions Ledger ({txns.length})
          </h2>
          <div className="flex gap-2">
            <input
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              placeholder="Search merchant..."
              className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-800"
            />
            <select
              value={txnType}
              onChange={(e) => setTxnType(e.target.value)}
              className="rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs dark:border-slate-700 dark:bg-slate-800"
            >
              <option value="">All Types</option>
              <option value="DEBIT">Debit</option>
              <option value="CREDIT">Credit</option>
            </select>
          </div>
        </div>
        <div className="max-h-72 overflow-y-auto">
          <table className="w-full text-left text-xs">
            <thead className="border-b border-slate-200 bg-slate-50 uppercase text-slate-500 dark:border-slate-800 dark:bg-slate-800/50 dark:text-slate-400">
              <tr>
                <th className="px-3 py-2.5">Date</th>
                <th className="px-3 py-2.5">Merchant</th>
                <th className="px-3 py-2.5">Category</th>
                <th className="px-3 py-2.5">Source</th>
                <th className="px-3 py-2.5 text-right">Amount</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-200 dark:divide-slate-800">
              {txns.length === 0 ? (
                <tr>
                  <td colSpan={5} className="px-3 py-6 text-center text-slate-500">
                    No transactions recorded yet.
                  </td>
                </tr>
              ) : (
                txns.map((t) => (
                  <tr key={t.id} className="hover:bg-slate-50 dark:hover:bg-slate-800/40">
                    <td className="px-3 py-2.5">{t.txn_date}</td>
                    <td className="px-3 py-2.5 font-medium">{t.merchant}</td>
                    <td className="px-3 py-2.5">{t.category}</td>
                    <td className="px-3 py-2.5 text-slate-500">{t.source}</td>
                    <td
                      className={`px-3 py-2.5 text-right font-semibold ${
                        t.txn_type === 'CREDIT' ? 'text-emerald-500' : 'text-rose-500'
                      }`}
                    >
                      {t.txn_type === 'CREDIT' ? '+' : '-'}
                      {formatINR(t.amount)}
                    </td>
                  </tr>
                ))
              )}
            </tbody>
          </table>
        </div>
      </div>
    </div>
  );
}

function EmptyChart({ message }: { message: string }) {
  return <div className="flex h-64 items-center justify-center text-center text-sm text-slate-500">{message}</div>;
}

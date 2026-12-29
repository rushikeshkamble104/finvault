import { useState } from 'react';
import { Download, FileSpreadsheet } from 'lucide-react';
import { api } from '../api/client';

export function ReportsPage({ onDataChanged }: { onDataChanged: () => void }) {
  const [msg, setMsg] = useState<string | null>(null);
  const [err, setErr] = useState<string | null>(null);

  const handleDownload = async (kind: 'assets' | 'budget' | 'gold') => {
    setErr(null);
    setMsg(null);
    try {
      const name = await api.downloadReportFile(`/api/reports/export/${kind}`, `finvault-${kind}.xlsx`);
      setMsg(`Downloaded ${name}`);
      onDataChanged();
    } catch (e) {
      setErr(e instanceof Error ? e.message : 'Download failed');
    }
  };

  return (
    <div className="fv-card space-y-4 p-5">
      <div className="flex items-center gap-2.5">
        <FileSpreadsheet className="h-5 w-5 text-[var(--fv-gold)]" />
        <div>
          <h2 className="text-[16px] font-semibold">Excel Reports &amp; Ledger Exports</h2>
          <p className="text-[12px] text-[var(--fv-ink-muted)]">Generate `.xlsx` workbooks directly from your PostgreSQL ledger.</p>
        </div>
      </div>

      {msg && <div className="rounded-xl border border-[var(--fv-gold)]/35 bg-[var(--fv-gold-soft)] px-3 py-2 text-[12px] text-[var(--fv-gold)]">{msg}</div>}
      {err && <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3 py-2 text-[12px] text-rose-500">{err}</div>}

      <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
        <button onClick={() => handleDownload('assets')} className="fv-btn-secondary inline-flex items-center justify-center gap-2 py-3 text-[13px]">
          <Download className="h-4 w-4 text-[var(--fv-accent)]" /> Export Holdings (.xlsx)
        </button>
        <button onClick={() => handleDownload('budget')} className="fv-btn-secondary inline-flex items-center justify-center gap-2 py-3 text-[13px]">
          <Download className="h-4 w-4 text-[var(--fv-accent)]" /> Export Budget (.xlsx)
        </button>
        <button onClick={() => handleDownload('gold')} className="fv-btn-secondary inline-flex items-center justify-center gap-2 py-3 text-[13px]">
          <Download className="h-4 w-4 text-[var(--fv-gold)]" /> Export Gold (.xlsx)
        </button>
      </div>
    </div>
  );
}

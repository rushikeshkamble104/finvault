import { LoansSection } from '../components/LoansSection';

interface LoansPageProps {
  onChanged?: () => void;
}

export function LoansPage({ onChanged }: LoansPageProps) {
  return (
    <div className="space-y-5">
      <div>
        <div className="text-[10.5px] font-semibold uppercase tracking-[0.14em] text-[var(--fv-danger)]">
          Planning &amp; Liabilities
        </div>
        <h1 className="mt-0.5 text-[24px] font-semibold tracking-tight text-[var(--fv-ink)]">
          Loans &amp; EMIs
        </h1>
        <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
          Full loan principal, principal paid, remaining balance, interest rates, graphs, and attached sanction / statement PDFs.
        </p>
      </div>
      <LoansSection onChanged={onChanged} />
    </div>
  );
}

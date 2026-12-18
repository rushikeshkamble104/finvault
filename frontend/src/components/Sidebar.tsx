import { Bot, Landmark, Lock, Moon, PieChart, ShieldCheck, Sun, TrendingUp } from 'lucide-react';
import { NavSection, SystemHealth } from '../types/finance';

interface SidebarProps {
  active: NavSection;
  onSelect: (section: NavSection) => void;
  dark: boolean;
  onToggleTheme: () => void;
  health: SystemHealth | null;
}

const NAV_ITEMS: Array<{ id: NavSection; label: string; icon: typeof PieChart }> = [
  { id: 'portfolio', label: 'Portfolio', icon: PieChart },
  { id: 'holdings', label: 'Accounts & Holdings', icon: Landmark },
  { id: 'trends', label: 'Trends', icon: TrendingUp },
  { id: 'agent', label: 'Finance Agent', icon: Bot },
];

export function Sidebar({ active, onSelect, dark, onToggleTheme, health }: SidebarProps) {
  const vaultUnlocked = health?.components.vault.unlocked ?? false;

  return (
    <aside className="flex h-screen w-64 shrink-0 flex-col justify-between border-r border-slate-800 bg-slate-900 text-slate-100">
      <div>
        <div className="flex items-center gap-3 border-b border-slate-800 px-5 py-5">
          <div className="flex h-9 w-9 items-center justify-center rounded-lg bg-emerald-500/20 text-emerald-400">
            <ShieldCheck className="h-5 w-5" />
          </div>
          <div>
            <div className="text-sm font-semibold tracking-tight text-white">FinVault</div>
            <div className="text-xs text-slate-400">100% Local Ledger</div>
          </div>
        </div>

        <nav className="mt-4 space-y-1 px-3">
          {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
            const isActive = active === id;
            return (
              <button
                key={id}
                onClick={() => onSelect(id)}
                className={`flex w-full items-center gap-3 rounded-lg px-3 py-2.5 text-left text-sm font-medium transition-colors ${
                  isActive
                    ? 'bg-emerald-500/15 text-emerald-400'
                    : 'text-slate-300 hover:bg-slate-800/70 hover:text-white'
                }`}
              >
                <Icon className="h-4 w-4 shrink-0" />
                <span>{label}</span>
              </button>
            );
          })}
        </nav>
      </div>

      <div className="space-y-3 border-t border-slate-800 p-4">
        <div className="rounded-lg bg-slate-800/70 p-3 text-xs">
          <div className="mb-2 flex items-center justify-between text-slate-300">
            <span className="font-medium">Local Stack</span>
            <span className={`inline-flex items-center gap-1 ${vaultUnlocked ? 'text-emerald-400' : 'text-amber-400'}`}>
              <Lock className="h-3 w-3" />
              {vaultUnlocked ? 'Unlocked' : 'Locked'}
            </span>
          </div>
          <div className="grid grid-cols-3 gap-1.5 text-[11px]">
            <StatusPill label="DB" up={health?.components.postgres.status === 'UP'} />
            <StatusPill label="PDF" up={health?.components.worker.status === 'UP'} />
            <StatusPill label="AI" up={health?.components.ollama.status === 'UP'} />
          </div>
        </div>

        <button
          onClick={onToggleTheme}
          className="flex w-full items-center justify-center gap-2 rounded-lg border border-slate-700 px-3 py-2 text-xs font-medium text-slate-300 hover:bg-slate-800 hover:text-white"
        >
          {dark ? <Sun className="h-3.5 w-3.5" /> : <Moon className="h-3.5 w-3.5" />}
          <span>{dark ? 'Light Mode' : 'Dark Mode'}</span>
        </button>
      </div>
    </aside>
  );
}

function StatusPill({ label, up }: { label: string; up: boolean }) {
  return (
    <div
      className={`rounded px-1.5 py-0.5 text-center font-medium ${
        up ? 'bg-emerald-500/15 text-emerald-400' : 'bg-slate-700 text-slate-400'
      }`}
    >
      {label}
    </div>
  );
}

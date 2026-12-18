import { Bot, Landmark, Moon, PieChart, ShieldCheck, Sun, TrendingUp } from 'lucide-react';
import { NavSection } from '../types/finance';

interface SidebarProps {
  active: NavSection;
  onSelect: (section: NavSection) => void;
  dark: boolean;
  onToggleTheme: () => void;
}

const NAV_ITEMS: Array<{ id: NavSection; label: string; icon: typeof PieChart }> = [
  { id: 'portfolio', label: 'Portfolio', icon: PieChart },
  { id: 'holdings', label: 'Accounts & Holdings', icon: Landmark },
  { id: 'trends', label: 'Trends', icon: TrendingUp },
  { id: 'agent', label: 'Finance Agent', icon: Bot },
];

export function Sidebar({ active, onSelect, dark, onToggleTheme }: SidebarProps) {
  return (
    <aside className="group/sidebar flex h-screen w-[68px] shrink-0 flex-col justify-between overflow-hidden border-r border-slate-800 bg-slate-900 text-slate-100 transition-[width] duration-300 ease-out hover:w-64">
      <div>
        <div className="flex h-[72px] items-center gap-3.5 border-b border-slate-800 px-4">
          <div className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg bg-emerald-500/20 text-emerald-400">
            <ShieldCheck className="h-5 w-5" />
          </div>
          <div className="whitespace-nowrap opacity-0 transition-opacity duration-200 group-hover/sidebar:opacity-100">
            <div className="text-sm font-semibold tracking-tight text-white">FinVault</div>
            <div className="text-xs text-slate-400">100% Local Ledger</div>
          </div>
        </div>

        <nav className="mt-4 space-y-1.5 px-3">
          {NAV_ITEMS.map(({ id, label, icon: Icon }) => {
            const isActive = active === id;
            return (
              <button
                key={id}
                onClick={() => onSelect(id)}
                title={label}
                className={`flex w-full items-center gap-3.5 rounded-lg px-2.5 py-2.5 text-left text-sm font-medium transition-colors ${
                  isActive
                    ? 'bg-emerald-500/15 text-emerald-400'
                    : 'text-slate-300 hover:bg-slate-800/70 hover:text-white'
                }`}
              >
                <Icon className="h-4 w-4 shrink-0" />
                <span className="whitespace-nowrap opacity-0 transition-opacity duration-200 group-hover/sidebar:opacity-100">
                  {label}
                </span>
              </button>
            );
          })}
        </nav>
      </div>

      <div className="border-t border-slate-800 p-3">
        <button
          onClick={onToggleTheme}
          title={dark ? 'Light Mode' : 'Dark Mode'}
          className="flex w-full items-center gap-3.5 rounded-lg border border-slate-700/70 px-2.5 py-2 text-xs font-medium text-slate-300 transition-colors hover:bg-slate-800 hover:text-white"
        >
          {dark ? <Sun className="h-4 w-4 shrink-0" /> : <Moon className="h-4 w-4 shrink-0" />}
          <span className="whitespace-nowrap opacity-0 transition-opacity duration-200 group-hover/sidebar:opacity-100">
            {dark ? 'Light Mode' : 'Dark Mode'}
          </span>
        </button>
      </div>
    </aside>
  );
}

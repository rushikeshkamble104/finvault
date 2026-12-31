import { useEffect, useRef, useState } from 'react';
import {
  Bot,
  ChevronUp,
  Coins,
  FileSpreadsheet,
  KeyRound,
  Landmark,
  LogOut,
  PieChart,
  Settings,
  Shield,
  TrendingUp,
  Wallet,
} from 'lucide-react';
import { NavSection } from '../types/finance';

interface SidebarProps {
  active: NavSection;
  onSelect: (section: NavSection) => void;
  userName?: string;
  onSignOut?: () => void;
}

const NAV_GROUPS: Array<{
  title: string;
  items: Array<{ id: NavSection; label: string; icon: typeof PieChart; tone?: 'gold' | 'accent' }>;
}> = [
  {
    title: 'Overview',
    items: [
      { id: 'portfolio', label: 'Portfolio', icon: PieChart },
      { id: 'holdings', label: 'Accounts & Holdings', icon: Landmark },
    ],
  },
  {
    title: 'Planning & Metals',
    items: [
      { id: 'budget', label: 'Budget Tracker', icon: Wallet },
      { id: 'gold', label: 'Gold Inventory', icon: Coins, tone: 'gold' },
      { id: 'loans', label: 'Loans & EMIs', icon: Landmark },
      { id: 'trends', label: 'Trends & Ledger', icon: TrendingUp },
    ],
  },
  {
    title: 'Security',
    items: [{ id: 'vault', label: 'Vault', icon: KeyRound }],
  },
  {
    title: 'Assistant',
    items: [{ id: 'agent', label: 'Finance Agent', icon: Bot }],
  },
];

export function Sidebar({ active, onSelect, userName, onSignOut }: SidebarProps) {
  const [menuOpen, setMenuOpen] = useState(false);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const onDocClick = (e: MouseEvent) => {
      if (menuRef.current && !menuRef.current.contains(e.target as Node)) {
        setMenuOpen(false);
      }
    };
    document.addEventListener('mousedown', onDocClick);
    return () => document.removeEventListener('mousedown', onDocClick);
  }, []);

  const displayName = userName && userName.trim() ? userName.trim() : 'Account';
  const initials = displayName.slice(0, 1).toUpperCase();

  return (
    <aside
      style={{
        backgroundColor: 'var(--fv-sidebar)',
        borderColor: 'var(--fv-border)',
      }}
      className="group/sidebar relative z-30 flex h-screen w-[68px] shrink-0 flex-col justify-between overflow-visible border-r transition-[width] duration-250 ease-out hover:w-60"
    >
      {/* Brand */}
      <div className="overflow-hidden">
        <div
          style={{ borderColor: 'var(--fv-border)' }}
          className="flex h-[64px] items-center gap-3 border-b px-4"
        >
          <div
            style={{
              background: 'var(--fv-btn-primary-bg)',
              color: 'var(--fv-gold)',
              boxShadow: '0 4px 12px rgba(158, 42, 71, 0.3)',
            }}
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-[10px] border border-[rgba(216,177,104,0.35)]"
          >
            <Shield className="h-[18px] w-[18px]" strokeWidth={1.9} />
          </div>
          <div className="whitespace-nowrap opacity-0 transition-opacity duration-150 group-hover/sidebar:opacity-100">
            <div className="text-[14px] font-semibold tracking-tight text-[var(--fv-ink)]">FinVault</div>
          </div>
        </div>

        {/* Navigation Groups */}
        <nav className="mt-4 space-y-5 px-3">
          {NAV_GROUPS.map((group) => (
            <div key={group.title}>
              <div className="mb-1.5 whitespace-nowrap px-2.5 text-[10px] font-semibold uppercase tracking-[0.09em] text-[var(--fv-ink-muted)] opacity-0 transition-opacity duration-150 group-hover/sidebar:opacity-100">
                {group.title}
              </div>
              <div className="space-y-0.5">
                {group.items.map(({ id, label, icon: Icon, tone }) => {
                  const isActive = active === id;
                  const isGold = tone === 'gold';
                  return (
                    <button
                      key={id}
                      onClick={() => onSelect(id)}
                      title={label}
                      style={
                        isActive
                          ? {
                              background: isGold
                                ? 'linear-gradient(90deg, rgba(216, 177, 104, 0.22), rgba(216, 177, 104, 0.08))'
                                : 'linear-gradient(90deg, rgba(179, 55, 86, 0.28), rgba(123, 30, 52, 0.10))',
                              color: isGold ? 'var(--fv-gold)' : 'var(--fv-ink)',
                              boxShadow: isGold
                                ? 'inset 2.5px 0 0 var(--fv-gold)'
                                : 'inset 2.5px 0 0 var(--fv-accent)',
                            }
                          : undefined
                      }
                      className={`flex w-full items-center gap-3 rounded-lg px-2.5 py-2 text-left text-[13px] font-medium transition-colors ${
                        isActive
                          ? ''
                          : 'text-[var(--fv-ink-secondary)] hover:bg-[var(--fv-elevated)] hover:text-[var(--fv-ink)]'
                      }`}
                    >
                      <Icon className="h-[17px] w-[17px] shrink-0" strokeWidth={isActive ? 2.1 : 1.75} />
                      <span className="whitespace-nowrap opacity-0 transition-opacity duration-150 group-hover/sidebar:opacity-100">
                        {label}
                      </span>
                    </button>
                  );
                })}
              </div>
            </div>
          ))}
        </nav>
      </div>

      {/* Bottom macOS-style Account Menu (Reports & Settings only — zero Vault lock clutter) */}
      <div
        ref={menuRef}
        style={{ borderColor: 'var(--fv-border)' }}
        className="relative border-t p-2.5"
      >
        {menuOpen && (
          <div
            style={{
              backgroundColor: 'var(--fv-surface)',
              borderColor: 'var(--fv-border-strong)',
              boxShadow: '0 14px 36px rgba(0, 0, 0, 0.28)',
            }}
            className="animate-modal-pop absolute bottom-[62px] left-2.5 z-50 w-56 rounded-xl border p-1.5"
          >
            <div className="border-b border-[var(--fv-border)] px-3 py-2">
              <div className="truncate text-[13px] font-semibold text-[var(--fv-ink)]">{displayName}</div>
            </div>

            <div className="py-1">
              <button
                onClick={() => {
                  onSelect('reports');
                  setMenuOpen(false);
                }}
                className={`flex w-full items-center gap-2.5 rounded-lg px-3 py-2 text-left text-[13px] transition-colors ${
                  active === 'reports'
                    ? 'bg-[var(--fv-accent-soft)] font-medium text-[var(--fv-accent)]'
                    : 'text-[var(--fv-ink)] hover:bg-[var(--fv-elevated)]'
                }`}
              >
                <FileSpreadsheet className="h-4 w-4 shrink-0 text-[var(--fv-gold)]" />
                Reports &amp; Excel
              </button>

              <button
                onClick={() => {
                  onSelect('settings');
                  setMenuOpen(false);
                }}
                className={`flex w-full items-center gap-2.5 rounded-lg px-3 py-2 text-left text-[13px] transition-colors ${
                  active === 'settings'
                    ? 'bg-[var(--fv-accent-soft)] font-medium text-[var(--fv-accent)]'
                    : 'text-[var(--fv-ink)] hover:bg-[var(--fv-elevated)]'
                }`}
              >
                <Settings className="h-4 w-4 shrink-0 text-[var(--fv-ink-secondary)]" />
                Settings
              </button>

              {onSignOut && (
                <>
                  <div className="my-1 border-t border-[var(--fv-border)]" />
                  <button
                    onClick={() => {
                      setMenuOpen(false);
                      onSignOut();
                    }}
                    className="flex w-full items-center gap-2.5 rounded-lg px-3 py-2 text-left text-[13px] text-[var(--fv-danger)] transition-colors hover:bg-[var(--fv-danger-soft)]"
                  >
                    <LogOut className="h-4 w-4 shrink-0" />
                    Sign out &amp; lock
                  </button>
                </>
              )}
            </div>
          </div>
        )}

        <button
          onClick={() => setMenuOpen((o) => !o)}
          title={`${displayName} — Reports & Settings`}
          className="flex w-full items-center gap-2.5 rounded-lg p-1.5 text-left transition-colors hover:bg-[var(--fv-elevated)]"
        >
          <div
            style={{
              background: 'linear-gradient(135deg, #AD3250 0%, #68172B 100%)',
              color: '#FBF6EF',
              border: '1px solid rgba(216, 177, 104, 0.42)',
            }}
            className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full text-[13px] font-semibold shadow-sm"
          >
            {initials}
          </div>
          <div className="min-w-0 flex-1 whitespace-nowrap opacity-0 transition-opacity duration-150 group-hover/sidebar:opacity-100">
            <div className="truncate text-[13px] font-medium text-[var(--fv-ink)]">{displayName}</div>
          </div>
          <ChevronUp
            className={`h-3.5 w-3.5 shrink-0 text-[var(--fv-ink-muted)] opacity-0 transition-all duration-150 group-hover/sidebar:opacity-100 ${
              menuOpen ? 'rotate-180' : ''
            }`}
          />
        </button>
      </div>
    </aside>
  );
}

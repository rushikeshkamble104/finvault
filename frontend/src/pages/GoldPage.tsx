import { useEffect } from 'react';
import { AuthStatus } from '../api/client';
import { NavSection } from '../types/finance';
import { setDiyBridgeContext } from '../diy/apiBridge';
import GoldInventory from '../diy/gold/GoldInventory';
import '../diy/theme-overrides.css';

interface GoldPageProps {
  user?: AuthStatus | null;
  defaultOwner?: string;
  onNavigate?: (section: NavSection) => void;
}

export function GoldPage({ user, defaultOwner, onNavigate }: GoldPageProps) {
  useEffect(() => {
    setDiyBridgeContext({
      user: user
        ? {
            id: user.id ?? user.userId ?? 1,
            email: user.email ?? '',
            displayName: defaultOwner || user.displayName || user.email || 'Owner',
          }
        : undefined,
      onNavigate,
    });
  }, [user, defaultOwner, onNavigate]);

  return (
    <div className="gold-inventory-page">
      <div className="container">
        <GoldInventory />
      </div>
    </div>
  );
}

import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Check,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  Copy,
  CreditCard,
  Eye,
  EyeOff,
  Layers,
  LayoutGrid,
  Lock,
  Pencil,
  Plus,
  Trash2,
  Wifi,
  X,
} from 'lucide-react';
import { api, formatINR, humanizeCode } from '../api/client';
import { DetectedCard } from '../types/finance';

interface CardStackProps {
  cards: DetectedCard[];
  title?: string;
  secretIdMap?: Record<string, number>;
  allowReveal?: boolean;
  onAddCard?: () => void;
  onEditCard?: (card: DetectedCard, secretId?: number, revealedFields?: Record<string, string>) => void;
  onDeleteCard?: (secretId: number, label: string) => void;
}

const CARD_THEMES: Record<string, string> = {
  HDFC_Bank: 'from-[#161E35] via-[#1C2A48] to-[#3B1726] border-amber-200/25',
  ICICI_Bank: 'from-[#3D1D14] via-[#4A2516] to-[#1D1216] border-amber-300/30',
  Axis_Bank: 'from-[#421226] via-[#2F1122] to-[#170E14] border-rose-300/30',
  AU_Bank: 'from-[#2A1940] via-[#221737] to-[#16101D] border-violet-300/30',
  HSBC: 'from-[#251A1C] via-[#1B1315] to-[#4A1219] border-rose-300/25',
  SBI: 'from-[#12263A] via-[#19304B] to-[#1A1218] border-sky-200/25',
  IDFC_FIRST: 'from-[#4C121D] via-[#34101A] to-[#1A0D12] border-amber-200/30',
  Federal_Bank_Scapia: 'from-[#3B2112] via-[#2D1A12] to-[#19110F] border-amber-300/35',
  Kotak_Bank: 'from-[#3D121C] via-[#1B1B2E] to-[#140E14] border-rose-300/25',
  SBM_Bank: 'from-[#3B1522] via-[#23141C] to-[#150E12] border-amber-200/35',
  CSB_Bank: 'from-[#2E1A26] via-[#221520] to-[#160E14] border-amber-200/25',
  City_Union_Bank: 'from-[#381C24] via-[#25141A] to-[#150E12] border-amber-200/25',
};

const FALLBACK_THEMES = [
  'from-[#3B1321] via-[#241219] to-[#140B0E] border-amber-200/25',
  'from-[#2D1824] via-[#1F141D] to-[#120C12] border-rose-200/25',
  'from-[#2C1F14] via-[#211813] to-[#140F0E] border-amber-300/30',
  'from-[#1E1C2E] via-[#221522] to-[#140E14] border-amber-200/25',
];

export function getCardTheme(issuer: string, idx: number): string {
  return CARD_THEMES[issuer] ?? FALLBACK_THEMES[idx % FALLBACK_THEMES.length];
}

function formatCardNumber(raw: string | undefined): string {
  if (!raw) return '';
  const digits = raw.replace(/\D/g, '');
  if (!digits) return raw;
  return digits.replace(/(.{4})/g, '$1 ').trim();
}

const STACK_WINDOW = 6;

export function CardStack({
  cards,
  title = 'Your Credit Cards',
  secretIdMap,
  allowReveal = false,
  onAddCard,
  onEditCard,
  onDeleteCard,
}: CardStackProps) {
  const [activeIdx, setActiveIdx] = useState(0);
  const [stackOffset, setStackOffset] = useState(0);
  const [viewMode, setViewMode] = useState<'stack' | 'grid'>('stack');
  const [revealedSecretId, setRevealedSecretId] = useState<number | null>(null);
  const [revealedFields, setRevealedFields] = useState<Record<string, string> | null>(null);
  const [revealedCardObj, setRevealedCardObj] = useState<{ card: DetectedCard; index: number } | null>(null);
  const [secondsLeft, setSecondsLeft] = useState<number>(0);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);
  const [unsavedHint, setUnsavedHint] = useState<string | null>(null);
  const remaskTimerRef = useRef<number | null>(null);
  const countdownRef = useRef<number | null>(null);

  const clearRevealed = () => {
    setRevealedSecretId(null);
    setRevealedFields(null);
    setRevealedCardObj(null);
    setSecondsLeft(0);
    setCopiedKey(null);
    setUnsavedHint(null);
    if (remaskTimerRef.current != null) {
      window.clearTimeout(remaskTimerRef.current);
      remaskTimerRef.current = null;
    }
    if (countdownRef.current != null) {
      window.clearInterval(countdownRef.current);
      countdownRef.current = null;
    }
  };

  useEffect(() => {
    if (!allowReveal) clearRevealed();
  }, [allowReveal]);

  useEffect(() => {
    if (revealedCardObj == null) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') clearRevealed();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [revealedCardObj]);

  useEffect(() => {
    if (activeIdx >= cards.length && cards.length > 0) {
      setActiveIdx(0);
      setStackOffset(0);
    }
  }, [cards.length, activeIdx]);

  useEffect(() => () => clearRevealed(), []);

  const cardUid = (c: DetectedCard, fallbackIdx?: number) =>
    `${c.secretId ?? ''}::${c.issuer}::${c.cardName || ''}::${c.last4 || fallbackIdx || ''}`;

  const getSecretId = (c: DetectedCard) => secretIdMap?.[`${c.issuer}_${c.last4}`] ?? c.secretId;

  const visibleSlice = useMemo(() => {
    if (cards.length <= STACK_WINDOW) {
      return cards.map((card, origIndex) => ({ card, origIndex }));
    }
    const maxStart = Math.max(0, cards.length - STACK_WINDOW);
    const safeStart = Math.min(stackOffset, maxStart);
    const list: Array<{ card: DetectedCard; origIndex: number }> = [];
    for (let i = safeStart; i < Math.min(cards.length, safeStart + STACK_WINDOW); i++) {
      list.push({ card: cards[i], origIndex: i });
    }
    // Always keep the selected card inside the rendered stack window
    if (!list.some((x) => x.origIndex === activeIdx) && cards[activeIdx]) {
      list[0] = { card: cards[activeIdx], origIndex: activeIdx };
    }
    return list;
  }, [cards, stackOffset, activeIdx]);

  if (cards.length === 0) {
    if (!onAddCard) return null;
    return (
      <div className="fv-hero flex flex-wrap items-center justify-between gap-3 p-5">
        <div className="flex items-center gap-2.5 text-[13px] text-[var(--fv-ink-secondary)]">
          <CreditCard className="h-4 w-4 text-[var(--fv-gold)]" />
          <span>No cards saved yet. Add your credit or debit cards to encrypt full number, expiry, and CVV inside your Vault.</span>
        </div>
        <button type="button" onClick={onAddCard} className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]">
          <Plus className="h-3.5 w-3.5" /> Add Card
        </button>
      </div>
    );
  }

  const active = cards[activeIdx] ?? cards[0];
  const activeSecretId = getSecretId(active);
  const isShowingFull = allowReveal && Boolean(activeSecretId) && revealedSecretId === activeSecretId && revealedFields != null;

  const selectCard = (idx: number) => {
    const safe = Math.max(0, Math.min(cards.length - 1, idx));
    setActiveIdx(safe);
    if (safe < stackOffset) {
      setStackOffset(safe);
    } else if (safe >= stackOffset + STACK_WINDOW) {
      setStackOffset(Math.max(0, safe - STACK_WINDOW + 1));
    }
  };

  const handleToggleReveal = async (targetSecretId?: number, targetCard?: DetectedCard, targetIndex?: number) => {
    if (!allowReveal) return;
    const secId = targetSecretId ?? activeSecretId;
    const cardObj = targetCard ?? active;
    const idx = targetIndex ?? activeIdx;
    if (!secId) {
      // Always open the big metallic card showcase on Eye click (never jump unexpectedly into a form).
      setUnsavedHint(null);
      setRevealedSecretId(null);
      setRevealedFields({});
      setRevealedCardObj({ card: cardObj, index: idx });
      setSecondsLeft(30);
      if (remaskTimerRef.current != null) window.clearTimeout(remaskTimerRef.current);
      if (countdownRef.current != null) window.clearInterval(countdownRef.current);
      countdownRef.current = window.setInterval(() => {
        setSecondsLeft((s) => (s > 1 ? s - 1 : 0));
      }, 1000);
      remaskTimerRef.current = window.setTimeout(clearRevealed, 30_000);
      return;
    }
    if (revealedSecretId === secId && revealedFields != null) {
      clearRevealed();
      return;
    }
    setUnsavedHint(null);
    try {
      const res = await api.revealVaultSecret(secId);
      setRevealedFields(res.fields ?? {});
      setRevealedSecretId(secId);
      setRevealedCardObj({ card: cardObj, index: idx });
      setSecondsLeft(30);
      if (remaskTimerRef.current != null) window.clearTimeout(remaskTimerRef.current);
      if (countdownRef.current != null) window.clearInterval(countdownRef.current);
      countdownRef.current = window.setInterval(() => {
        setSecondsLeft((s) => (s > 1 ? s - 1 : 0));
      }, 1000);
      remaskTimerRef.current = window.setTimeout(clearRevealed, 30_000);
    } catch {
      clearRevealed();
    }
  };

  const handleCopy = async (key: string, value: string | undefined) => {
    if (!value) return;
    try {
      await navigator.clipboard.writeText(value);
      setCopiedKey(key);
      window.setTimeout(() => setCopiedKey((cur) => (cur === key ? null : cur)), 1800);
    } catch {
      // Clipboard unavailable
    }
  };

  const handleEdit = async (targetCard?: DetectedCard, targetSecretId?: number) => {
    if (!onEditCard) return;
    const cardObj = targetCard ?? active;
    const secId = targetSecretId ?? activeSecretId;
    if (secId) {
      try {
        const res = await api.revealVaultSecret(secId);
        onEditCard(cardObj, secId, res.fields);
        return;
      } catch {
        // fallback without revealed fields
      }
    }
    onEditCard(cardObj, secId);
  };

  // Put non-active cards peeking behind, active card cleanly at the front
  const stacked = [
    ...visibleSlice.filter((x) => x.origIndex !== activeIdx),
    visibleSlice.find((x) => x.origIndex === activeIdx) ?? visibleSlice[visibleSlice.length - 1],
  ];

  const limit = Number(active.creditLimit ?? 0);
  const due = Number(active.statementDue ?? 0);
  const util = Number(active.utilizationPct ?? (limit > 0 ? (due / limit) * 100 : 0));

  const renderCardActions = (card: DetectedCard, origIndex: number, compact = false) => {
    if (!allowReveal) return null;
    const cSecId = getSecretId(card);
    const cShown = Boolean(cSecId) && revealedSecretId === cSecId && revealedFields != null;
    return (
      <div className="flex shrink-0 items-center gap-1">
        <button
          type="button"
          onClick={(e) => {
            e.stopPropagation();
            selectCard(origIndex);
            void handleToggleReveal(cSecId, card, origIndex);
          }}
          title={cSecId ? (cShown ? 'Hide card details' : 'Reveal number, expiry & CVV (30s)') : 'No saved details yet — click to add'}
          aria-label={cShown ? 'Hide card details' : `Reveal details for ${card.cardName || card.issuer}`}
          className={`rounded-md border border-white/15 bg-black/25 text-amber-100/90 backdrop-blur-sm transition hover:border-amber-300/50 hover:bg-black/45 hover:text-white ${compact ? 'p-1' : 'p-1.5'}`}
        >
          {cShown ? <EyeOff className={compact ? 'h-3 w-3' : 'h-3.5 w-3.5'} /> : <Eye className={compact ? 'h-3 w-3' : 'h-3.5 w-3.5'} />}
        </button>
        {onEditCard && (
          <button
            type="button"
            onClick={(e) => {
              e.stopPropagation();
              selectCard(origIndex);
              void handleEdit(card, cSecId);
            }}
            title={cSecId ? 'Edit saved card details' : 'Save full card number, expiry, CVV & PIN'}
            aria-label={`Edit ${card.cardName || card.issuer}`}
            className={`rounded-md border border-white/15 bg-black/25 text-amber-100/90 backdrop-blur-sm transition hover:border-amber-300/50 hover:bg-black/45 hover:text-white ${compact ? 'p-1' : 'p-1.5'}`}
          >
            <Pencil className={compact ? 'h-3 w-3' : 'h-3.5 w-3.5'} />
          </button>
        )}
      </div>
    );
  };

  const renderMetallicCardFace = (card: DetectedCard, origIndex: number, isFront: boolean, compact = false) => {
    const gradient = getCardTheme(card.issuer, origIndex);
    const cSecId = getSecretId(card);
    const cShown = allowReveal && Boolean(cSecId) && revealedSecretId === cSecId && revealedFields != null;
    const isPendingDoc = card.source === 'DOCUMENT' && Number(card.creditLimit ?? 0) === 0 && Number(card.statementDue ?? 0) === 0;
    const cNumText = cShown && revealedFields?.cardNumber
      ? formatCardNumber(revealedFields.cardNumber)
      : `•••• •••• •••• ${card.last4 || '••••'}`;

    return (
      <div
        className={`relative overflow-hidden rounded-2xl border bg-gradient-to-br ${gradient} text-white shadow-[0_14px_34px_rgba(0,0,0,0.48)] transition-all duration-300 ${
          compact ? 'p-4' : 'p-5'
        } ${
          isFront
            ? 'ring-1 ring-amber-300/60 shadow-[0_18px_42px_rgba(0,0,0,0.58),0_0_24px_rgba(216,177,104,0.14)]'
            : 'opacity-95'
        }`}
      >
        {/* Subtle royal diagonal metallic sheen */}
        <div
          aria-hidden="true"
          className="pointer-events-none absolute inset-0"
          style={{
            background:
              'linear-gradient(118deg, rgba(255,255,255,0.09) 0%, rgba(255,255,255,0.02) 28%, transparent 50%, rgba(216,177,104,0.08) 100%)',
          }}
        />
        <div className="relative flex items-start justify-between gap-2">
          <div className="min-w-0">
            <div className="flex flex-wrap items-center gap-1.5 text-[10.5px] font-medium uppercase tracking-[0.14em] text-amber-100/70">
              <span>{humanizeCode(card.issuer)}</span>
              {card.network && (
                <span className="rounded bg-white/10 px-1.5 py-0.5 text-[9px] font-semibold tracking-wider text-amber-100">
                  {card.network}
                </span>
              )}
            </div>
            <div className={`truncate font-semibold tracking-tight text-[#FBF6EF] ${compact ? 'text-[13.5px]' : 'text-[15px]'}`}>
              {card.cardName || `Card **${card.last4 || '••••'}`}
            </div>
          </div>

          <div className="flex shrink-0 items-center gap-1.5">
            {card.autoSaved ? (
              <span className="inline-flex items-center gap-1 rounded-full border border-amber-300/35 bg-amber-300/15 px-2 py-0.5 text-[9.5px] font-semibold text-amber-200">
                <CheckCircle2 className="h-2.5 w-2.5" />
                In Vault
              </span>
            ) : isPendingDoc ? (
              <span className="rounded-full border border-amber-300/25 bg-amber-400/15 px-2 py-0.5 text-[9.5px] font-medium text-amber-200">
                {card.lockedCount ? `${card.lockedCount} locked` : 'Detected'}
              </span>
            ) : null}
            {renderCardActions(card, origIndex, true)}
            {!compact && <Wifi className="h-4 w-4 rotate-90 text-amber-100/50" />}
          </div>
        </div>

        {/* Brushed Champagne Gold EMV Chip + Stored badges */}
        <div className={`relative flex items-center justify-between gap-3 ${compact ? 'mt-4' : 'mt-5'}`}>
          <div className="h-7 w-10 rounded-md border border-amber-200/50 bg-gradient-to-br from-[#F0D596] via-[#D8B168] to-[#9E7630] shadow-inner" />
          {card.autoSaved && (card.hasFullCard || card.hasExpiry || card.hasCvv) && (
            <div className="flex items-center gap-1 text-[9px] font-semibold uppercase tracking-wider text-amber-100/80">
              {card.hasFullCard && <span className="rounded border border-white/15 bg-black/20 px-1.5 py-0.5">Full #</span>}
              {card.hasExpiry && <span className="rounded border border-white/15 bg-black/20 px-1.5 py-0.5">Exp</span>}
              {card.hasCvv && <span className="rounded border border-white/15 bg-black/20 px-1.5 py-0.5">CVV</span>}
            </div>
          )}
        </div>

        <div className={`relative flex items-end justify-between gap-2 ${compact ? 'mt-4' : 'mt-5'}`}>
          <div className="min-w-0 font-mono text-[13px] tracking-[0.14em] text-[#FBF6EF]">
            <span className="whitespace-nowrap">{cNumText}</span>
          </div>
          <div className="flex shrink-0 items-end gap-3 whitespace-nowrap text-right text-[11px]">
            {(isFront || compact) && (allowReveal || card.hasExpiry || card.hasCvv) && (
              <>
                <div>
                  <div className="text-[8.5px] uppercase tracking-wider text-amber-100/55">Exp</div>
                  <div className="font-mono font-semibold text-amber-50">
                    {cShown ? (revealedFields?.expiry || '—') : (card.hasExpiry ? '••/••' : '—')}
                  </div>
                </div>
                <div>
                  <div className="text-[8.5px] uppercase tracking-wider text-amber-100/55">CVV</div>
                  <div className="font-mono font-semibold text-amber-50">
                    {cShown ? (revealedFields?.cvv || '—') : (card.hasCvv ? '•••' : '—')}
                  </div>
                </div>
              </>
            )}
            {!compact && (
              <div>
                <div className="text-[9px] uppercase tracking-wider text-amber-100/55">
                  {card.source === 'VAULT_MANUAL' ? 'Status' : isPendingDoc ? 'PDFs' : 'Due'}
                </div>
                <div className="font-semibold text-amber-50">
                  {card.source === 'VAULT_MANUAL' ? 'Saved' : isPendingDoc ? `${card.docCount ?? 0}` : formatINR(card.statementDue ?? 0)}
                </div>
              </div>
            )}
          </div>
        </div>
      </div>
    );
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2 text-sm font-semibold text-[var(--fv-ink)]">
          <CreditCard className="h-4 w-4 text-[var(--fv-gold)]" />
          <span>{title} ({cards.length})</span>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {allowReveal && (
            <div className="inline-flex rounded-lg border border-[var(--fv-border-strong)] bg-[var(--fv-elevated)] p-0.5 text-[11px]">
              <button
                type="button"
                onClick={() => setViewMode('stack')}
                style={viewMode === 'stack' ? { backgroundColor: 'var(--fv-accent)', color: '#FBF6EF' } : undefined}
                className="inline-flex items-center gap-1 rounded-md px-2.5 py-1 font-medium text-[var(--fv-ink-secondary)] transition"
              >
                <Layers className="h-3 w-3" /> Stack
              </button>
              <button
                type="button"
                onClick={() => setViewMode('grid')}
                style={viewMode === 'grid' ? { backgroundColor: 'var(--fv-accent)', color: '#FBF6EF' } : undefined}
                className="inline-flex items-center gap-1 rounded-md px-2.5 py-1 font-medium text-[var(--fv-ink-secondary)] transition"
              >
                <LayoutGrid className="h-3 w-3" /> All Cards
              </button>
            </div>
          )}
          {onAddCard && (
            <button type="button" onClick={onAddCard} className="fv-btn-primary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]">
              <Plus className="h-3.5 w-3.5" /> Add Card
            </button>
          )}
        </div>
      </div>

      {viewMode === 'grid' && allowReveal ? (
        <div className="grid grid-cols-1 gap-4 md:grid-cols-2 xl:grid-cols-3">
          {cards.map((card, idx) => (
            <div
              key={`${cardUid(card, idx)}_grid`}
              role="button"
              tabIndex={0}
              onClick={() => selectCard(idx)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' || e.key === ' ') {
                  e.preventDefault();
                  selectCard(idx);
                }
              }}
              className="cursor-pointer transition-transform duration-200 hover:-translate-y-1"
            >
              {renderMetallicCardFace(card, idx, idx === activeIdx, true)}
            </div>
          ))}
        </div>
      ) : (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-12">
          {/* Royal Physical Card Stack — every peeking card carries Eye & Edit controls */}
          <div className="space-y-3 lg:col-span-6">
            <div className="relative space-y-[-92px] pb-2 pt-1">
              {stacked.map(({ card, origIndex }, pos) => {
                const isFront = pos === stacked.length - 1;
                return (
                  <div
                    key={cardUid(card, origIndex)}
                    role="button"
                    tabIndex={0}
                    onClick={() => selectCard(origIndex)}
                    onKeyDown={(e) => {
                      if (e.key === 'Enter' || e.key === ' ') {
                        e.preventDefault();
                        selectCard(origIndex);
                      }
                    }}
                    style={{ zIndex: 10 + pos }}
                    className={`relative block w-full cursor-pointer transition-transform duration-250 ease-out ${
                      isFront ? 'translate-y-0' : 'hover:-translate-y-3.5 hover:scale-[1.01]'
                    }`}
                  >
                    {renderMetallicCardFace(card, origIndex, isFront, false)}
                  </div>
                );
              })}
            </div>

            {cards.length > 1 && (
              <div className="flex items-center justify-between rounded-xl border border-[var(--fv-border)] bg-[var(--fv-elevated)]/70 px-3 py-2 text-[11.5px]">
                <button
                  type="button"
                  onClick={() => selectCard((activeIdx - 1 + cards.length) % cards.length)}
                  className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                >
                  <ChevronLeft className="h-3.5 w-3.5" /> Prev
                </button>
                <span className="tabular-nums font-medium text-[var(--fv-ink-secondary)]">
                  Card <strong className="text-[var(--fv-gold)]">{activeIdx + 1}</strong> of {cards.length}
                  {cards.length > STACK_WINDOW && <span className="ml-1.5 text-[var(--fv-ink-muted)]">· Stack scrolls all cards</span>}
                </span>
                <button
                  type="button"
                  onClick={() => selectCard((activeIdx + 1) % cards.length)}
                  className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                >
                  Next <ChevronRight className="h-3.5 w-3.5" />
                </button>
              </div>
            )}
          </div>

          {/* Selected Card Details Panel */}
          <div className="fv-card flex flex-col justify-between p-5 lg:col-span-6">
            <div className="space-y-4">
              <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[var(--fv-border)] pb-3">
                <div>
                  <div className="text-[11px] uppercase tracking-wider text-[var(--fv-ink-muted)]">
                    {humanizeCode(active.issuer)}{active.network ? ` · ${active.network}` : ''}
                  </div>
                  <div className="text-[17px] font-semibold text-[var(--fv-ink)]">{active.cardName || `Card **${active.last4}`}</div>
                </div>
                <div className="flex items-center gap-1.5">
                  {allowReveal && (
                    <button
                      type="button"
                      onClick={() => void handleToggleReveal(activeSecretId, active)}
                      title={activeSecretId ? (isShowingFull ? 'Hide sensitive details' : 'Reveal card number, expiry, CVV & PIN') : 'Click to add card number, expiry & CVV'}
                      className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                    >
                      {isShowingFull ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                      {isShowingFull ? 'Hide' : 'Reveal'}
                    </button>
                  )}
                  {onEditCard && (
                    <button
                      type="button"
                      onClick={() => void handleEdit(active, activeSecretId)}
                      title="Edit or save full card details"
                      className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11.5px]"
                    >
                      <Pencil className="h-3 w-3" />
                      {activeSecretId ? 'Edit' : 'Edit / Save'}
                    </button>
                  )}
                  {onDeleteCard && activeSecretId && (
                    <button
                      type="button"
                      onClick={() => onDeleteCard(activeSecretId, active.cardName || `**${active.last4}`)}
                      title="Remove saved card from Vault"
                      className="fv-btn-secondary p-1.5 text-[var(--fv-ink-muted)] hover:text-[var(--fv-danger)]"
                    >
                      <Trash2 className="h-3.5 w-3.5" />
                    </button>
                  )}
                  <span className="rounded-lg bg-[var(--fv-elevated)] px-2.5 py-1 font-mono text-[11.5px] text-[var(--fv-ink-secondary)]">
                    {active.last4 ? `**${active.last4}` : 'Detected'}
                  </span>
                </div>
              </div>

              {allowReveal && (
                activeSecretId ? (
                  <div className="fv-subcard flex flex-wrap items-center justify-between gap-3 p-3.5 text-[12px]">
                    <div className="space-y-0.5">
                      <div className="inline-flex items-center gap-1.5 text-[11px] font-semibold uppercase tracking-[0.06em] text-[var(--fv-gold)]">
                        <Lock className="h-3 w-3" /> Encrypted Card Ready
                      </div>
                      <div className="text-[11.5px] text-[var(--fv-ink-secondary)]">
                        {[
                          active.hasFullCard ? 'Full #' : null,
                          active.hasExpiry ? 'Expiry' : null,
                          active.hasCvv ? 'CVV' : null,
                        ].filter(Boolean).join(' · ') || 'Details stored'} protected inside your Vault. Click <strong>Reveal</strong> to view on a full-size card.
                      </div>
                    </div>
                    <button
                      type="button"
                      onClick={() => void handleToggleReveal(activeSecretId, active, activeIdx)}
                      className="fv-btn-primary inline-flex shrink-0 items-center gap-1.5 px-3 py-1.5 text-[11.5px]"
                    >
                      <Eye className="h-3.5 w-3.5" /> View Full Card
                    </button>
                  </div>
                ) : (
                  <div className="rounded-xl border border-dashed border-[var(--fv-border-strong)] bg-[var(--fv-elevated)] p-3.5 text-[12px] text-[var(--fv-ink-secondary)]">
                    {unsavedHint || (
                      <>Click the <Eye className="mx-0.5 inline h-3.5 w-3.5 text-[var(--fv-gold)]" /> or <strong>Edit / Save</strong> button on any card to securely store its full number, expiry, CVV, PIN, or statement password inside your AES-256-GCM Vault.</>
                    )}
                  </div>
                )
              )}

              {active.source === 'VAULT_MANUAL' ? (
                limit > 0 && (
                  <div className="rounded-xl bg-[var(--fv-elevated)] p-3 text-sm">
                    <div className="text-xs text-[var(--fv-ink-muted)]">Credit Limit</div>
                    <div className="mt-1 text-lg font-bold">{formatINR(limit)}</div>
                  </div>
                )
              ) : active.source === 'DOCUMENT' && limit === 0 && due === 0 ? (
                <div className="rounded-xl border border-dashed border-amber-500/40 bg-amber-500/10 p-3.5 text-xs text-amber-700 dark:text-amber-300">
                  <strong>{active.docCount ?? 0}</strong> statement PDF(s) found
                  {(active.lockedCount ?? 0) > 0 ? <> (<strong>{active.lockedCount}</strong> password-locked)</> : null}.
                  Unlock your Vault with identity details and re-run statement parsing in <strong>Settings → Mail Sync</strong> to populate limit, due &amp; utilization.
                </div>
              ) : (
                <>
                  <div className="grid grid-cols-2 gap-3 text-sm">
                    <div className="rounded-xl bg-[var(--fv-elevated)] p-3">
                      <div className="text-xs text-[var(--fv-ink-muted)]">Statement Due</div>
                      <div className="mt-1 text-lg font-bold tabular-nums">{formatINR(due)}</div>
                    </div>
                    <div className="rounded-xl bg-[var(--fv-elevated)] p-3">
                      <div className="text-xs text-[var(--fv-ink-muted)]">Credit Limit</div>
                      <div className="mt-1 text-lg font-bold tabular-nums">{limit > 0 ? formatINR(limit) : '—'}</div>
                    </div>
                  </div>

                  <div>
                    <div className="mb-1.5 flex justify-between text-xs">
                      <span className="text-[var(--fv-ink-muted)]">Utilization {active.periodYm ? `(${humanizeCode(active.periodYm)})` : ''}</span>
                      <span className="font-semibold tabular-nums">{util.toFixed(1)}%</span>
                    </div>
                    <div className="h-2 overflow-hidden rounded-full bg-[var(--fv-border)]">
                      <div
                        className={`h-full rounded-full ${util > 30 ? 'bg-[var(--fv-gold)]' : 'bg-[var(--fv-accent)]'}`}
                        style={{ width: `${Math.min(100, Math.max(2, util))}%` }}
                      />
                    </div>
                  </div>
                </>
              )}
            </div>

            <div className="mt-4 flex flex-wrap gap-1.5 border-t border-[var(--fv-border)] pt-3">
              {cards.map((c, idx) => (
                <button
                  key={`${cardUid(c, idx)}_pill`}
                  type="button"
                  onClick={() => selectCard(idx)}
                  style={
                    idx === activeIdx
                      ? { backgroundColor: 'var(--fv-accent)', color: '#FBF6EF' }
                      : undefined
                  }
                  className={`rounded-md px-2.5 py-1 text-[11px] font-medium transition ${
                    idx === activeIdx
                      ? ''
                      : 'bg-[var(--fv-elevated)] text-[var(--fv-ink-secondary)] hover:text-[var(--fv-ink)]'
                  }`}
                >
                  {c.last4 ? `${humanizeCode(c.issuer)} **${c.last4}` : (c.cardName || humanizeCode(c.issuer))}
                </button>
              ))}
            </div>
          </div>
        </div>
      )}

      {/* Full-Size Realistic Card Reveal Modal (shown directly when clicking Eye / Reveal) */}
      {allowReveal && revealedCardObj && revealedFields && (() => {
        const mCard = revealedCardObj.card;
        const mTheme = getCardTheme(mCard.issuer, revealedCardObj.index);
        const mNumRaw = revealedFields.cardNumber || '';
        const mNumFormatted = mNumRaw ? formatCardNumber(mNumRaw) : `•••• •••• •••• ${mCard.last4 || '••••'}`;
        const mHolder = revealedFields.cardholderName || 'CARDHOLDER';
        const mExpiry = revealedFields.expiry || '—';
        const mCvv = revealedFields.cvv || '—';
        const mPin = revealedFields.pin || '';
        const mPdfPw = revealedFields.customPassword || '';

        return (
          <div
            role="dialog"
            aria-modal="true"
            aria-label={`${mCard.cardName || mCard.issuer} revealed card`}
            onClick={clearRevealed}
            className="animate-fade-in fixed inset-0 z-50 flex items-center justify-center bg-black/70 p-4 backdrop-blur-md"
          >
            <div
              onClick={(e) => e.stopPropagation()}
              className="animate-modal-pop w-full max-w-[490px] space-y-4"
            >
              {/* Auto-hide & Close top bar */}
              <div className="flex items-center justify-between px-1 text-[12px] text-amber-100/90">
                <span className="inline-flex items-center gap-1.5 rounded-full border border-amber-300/30 bg-black/45 px-3 py-1 font-medium backdrop-blur-sm">
                  <Lock className="h-3 w-3 text-amber-300" />
                  Auto-hides in <strong className="tabular-nums text-amber-200">{secondsLeft}s</strong>
                </span>
                <button
                  type="button"
                  onClick={clearRevealed}
                  aria-label="Hide and close card"
                  className="inline-flex items-center gap-1 rounded-full border border-white/20 bg-black/45 px-3 py-1 text-[11.5px] font-medium text-white backdrop-blur-sm transition hover:bg-black/70"
                >
                  <X className="h-3.5 w-3.5" /> Close
                </button>
              </div>

              {/* Big Luxury Metal Card Showcase */}
              <div
                className={`relative aspect-[1.586/1] w-full overflow-hidden rounded-[26px] border bg-gradient-to-br ${mTheme} p-6 sm:p-7 text-white shadow-[0_28px_70px_rgba(0,0,0,0.72),0_0_40px_rgba(216,177,104,0.2)] ring-1 ring-amber-200/45`}
              >
                {/* Brushed diagonal metallic light sheen */}
                <div
                  aria-hidden="true"
                  className="pointer-events-none absolute inset-0"
                  style={{
                    background:
                      'linear-gradient(120deg, rgba(255,255,255,0.14) 0%, rgba(255,255,255,0.03) 30%, transparent 52%, rgba(216,177,104,0.12) 100%)',
                  }}
                />
                {/* Soft inner watermark glow */}
                <div
                  aria-hidden="true"
                  className="pointer-events-none absolute -right-14 -top-14 h-52 w-52 rounded-full bg-amber-300/10 blur-2xl"
                />

                <div className="relative flex h-full flex-col justify-between">
                  {/* Top Row: Bank, Card Name & Contactless / Network */}
                  <div className="flex items-start justify-between gap-3">
                    <div className="min-w-0">
                      <div className="text-[11px] font-semibold uppercase tracking-[0.2em] text-amber-200/80">
                        {humanizeCode(mCard.issuer)}
                      </div>
                      <div className="mt-0.5 truncate text-[18px] font-semibold tracking-tight text-[#FBF6EF] sm:text-[20px]">
                        {mCard.cardName || `Card **${mCard.last4 || '••••'}`}
                      </div>
                    </div>
                    <div className="flex shrink-0 items-center gap-2">
                      <Wifi className="h-5 w-5 rotate-90 text-amber-100/65" />
                      {mCard.network && (
                        <span className="rounded-md border border-amber-200/35 bg-black/25 px-2 py-0.5 text-[11px] font-bold uppercase tracking-wider text-amber-100">
                          {mCard.network}
                        </span>
                      )}
                    </div>
                  </div>

                  {/* Middle Row: Brushed Gold EMV Chip + Full Formatted Card Number */}
                  <div className="space-y-3 sm:space-y-4">
                    <div className="h-9 w-12 rounded-lg border border-amber-200/60 bg-gradient-to-br from-[#F4DC9F] via-[#D8B168] to-[#987028] shadow-inner" />
                    <div className="flex items-center justify-between gap-2">
                      <span className="select-all font-mono text-[19px] font-semibold tracking-[0.15em] text-[#FBF6EF] drop-shadow-[0_1px_2px_rgba(0,0,0,0.65)] sm:text-[23px]">
                        {mNumFormatted}
                      </span>
                      {mNumRaw && (
                        <button
                          type="button"
                          onClick={() => void handleCopy('modal_num', mNumRaw.replace(/\D/g, ''))}
                          aria-label="Copy card number"
                          title="Copy card number"
                          className="shrink-0 rounded-lg border border-white/20 bg-black/30 p-2 text-amber-100 backdrop-blur-sm transition hover:border-amber-300/60 hover:bg-black/55"
                        >
                          {copiedKey === 'modal_num' ? <Check className="h-4 w-4 text-[#3CC38C]" /> : <Copy className="h-4 w-4" />}
                        </button>
                      )}
                    </div>
                  </div>

                  {/* Bottom Row: Cardholder Name, Valid Thru (Expiry) & CVV right on the card */}
                  <div className="flex items-end justify-between gap-4">
                    <div className="min-w-0">
                      <div className="text-[9px] uppercase tracking-[0.18em] text-amber-100/60">Cardholder</div>
                      <div className="mt-0.5 truncate font-mono text-[13px] font-semibold uppercase tracking-[0.12em] text-amber-50 sm:text-[14px]">
                        {mHolder}
                      </div>
                    </div>

                    <div className="flex shrink-0 items-end gap-5">
                      <div>
                        <div className="text-[9px] uppercase tracking-[0.16em] text-amber-100/60">Valid Thru</div>
                        <div className="mt-0.5 flex items-center gap-1.5">
                          <span className="select-all font-mono text-[15px] font-semibold tracking-wider text-amber-50 sm:text-[16px]">
                            {mExpiry}
                          </span>
                          {revealedFields.expiry && (
                            <button
                              type="button"
                              onClick={() => void handleCopy('modal_exp', revealedFields.expiry)}
                              aria-label="Copy expiry"
                              title="Copy expiry"
                              className="rounded p-1 text-amber-100/75 transition hover:bg-black/40 hover:text-white"
                            >
                              {copiedKey === 'modal_exp' ? <Check className="h-3.5 w-3.5 text-[#3CC38C]" /> : <Copy className="h-3 w-3" />}
                            </button>
                          )}
                        </div>
                      </div>

                      <div>
                        <div className="text-[9px] uppercase tracking-[0.16em] text-amber-100/60">CVV</div>
                        <div className="mt-0.5 flex items-center gap-1.5">
                          <span className="select-all font-mono text-[15px] font-semibold tracking-widest text-amber-50 sm:text-[16px]">
                            {mCvv}
                          </span>
                          {revealedFields.cvv && (
                            <button
                              type="button"
                              onClick={() => void handleCopy('modal_cvv', revealedFields.cvv)}
                              aria-label="Copy CVV"
                              title="Copy CVV"
                              className="rounded p-1 text-amber-100/75 transition hover:bg-black/40 hover:text-white"
                            >
                              {copiedKey === 'modal_cvv' ? <Check className="h-3.5 w-3.5 text-[#3CC38C]" /> : <Copy className="h-3 w-3" />}
                            </button>
                          )}
                        </div>
                      </div>
                    </div>
                  </div>
                </div>
              </div>

              {/* Optional secondary chips + quick actions below the card (NO form layout) */}
              <div className="flex flex-wrap items-center justify-between gap-2 px-1">
                <div className="flex flex-wrap items-center gap-2 text-[11.5px]">
                  {!revealedSecretId && (
                    <span className="inline-flex items-center gap-1.5 rounded-full border border-amber-300/30 bg-black/50 px-3 py-1.5 text-amber-200 backdrop-blur-sm">
                      <Lock className="h-3 w-3" /> Number, Expiry &amp; CVV not saved yet — click Edit Card to encrypt them
                    </span>
                  )}
                  {mPin && (
                    <button
                      type="button"
                      onClick={() => void handleCopy('modal_pin', mPin)}
                      className="inline-flex items-center gap-1.5 rounded-full border border-white/15 bg-black/50 px-3 py-1.5 font-mono text-amber-100 backdrop-blur-sm hover:border-amber-300/50"
                    >
                      <span className="text-amber-100/65">PIN</span>
                      <strong>{mPin}</strong>
                      {copiedKey === 'modal_pin' ? <Check className="h-3 w-3 text-[#3CC38C]" /> : <Copy className="h-3 w-3 opacity-75" />}
                    </button>
                  )}
                  {mPdfPw && (
                    <button
                      type="button"
                      onClick={() => void handleCopy('modal_pdfpw', mPdfPw)}
                      className="inline-flex items-center gap-1.5 rounded-full border border-white/15 bg-black/50 px-3 py-1.5 font-mono text-amber-100 backdrop-blur-sm hover:border-amber-300/50"
                    >
                      <span className="text-amber-100/65">PDF PW</span>
                      <strong>{mPdfPw}</strong>
                      {copiedKey === 'modal_pdfpw' ? <Check className="h-3 w-3 text-[#3CC38C]" /> : <Copy className="h-3 w-3 opacity-75" />}
                    </button>
                  )}
                </div>

                <div className="flex items-center gap-2">
                  {onEditCard && (
                    <button
                      type="button"
                      onClick={() => {
                        const sid = revealedSecretId;
                        const fieldsSnap = { ...revealedFields };
                        clearRevealed();
                        onEditCard(mCard, sid ?? undefined, fieldsSnap);
                      }}
                      className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
                    >
                      <Pencil className="h-3.5 w-3.5" /> Edit Card
                    </button>
                  )}
                  <button
                    type="button"
                    onClick={clearRevealed}
                    className="fv-btn-primary inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]"
                  >
                    <EyeOff className="h-3.5 w-3.5" /> Hide Card
                  </button>
                </div>
              </div>
            </div>
          </div>
        );
      })()}
    </div>
  );
}

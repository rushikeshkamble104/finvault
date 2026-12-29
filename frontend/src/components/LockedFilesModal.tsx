import { useEffect, useMemo, useState } from 'react';
import { AlertCircle, CheckCircle2, Eye, EyeOff, HelpCircle, KeyRound, Lock, Mail, RefreshCw, ShieldAlert, Unlock, X } from 'lucide-react';
import { api, humanizeCode } from '../api/client';
import { LockedDocumentRow, VaultPendingRequest } from '../types/finance';

interface LockedFilesModalProps {
  open: boolean;
  vaultUnlocked: boolean;
  onClose: () => void;
  onUnlockedOne: () => void;
  onOpenVaultForPending?: (req: VaultPendingRequest) => void;
}

export function LockedFilesModal({
  open,
  vaultUnlocked,
  onClose,
  onUnlockedOne,
  onOpenVaultForPending,
}: LockedFilesModalProps) {
  const [lockedDocs, setLockedDocs] = useState<LockedDocumentRow[]>([]);
  const [passwords, setPasswords] = useState<Record<number, string>>({});
  const [saveToVault, setSaveToVault] = useState<Record<number, boolean>>({});
  const [revealedSecrets, setRevealedSecrets] = useState<Record<number, boolean>>({});
  const [statusMap, setStatusMap] = useState<Record<number, string>>({});
  const [busyId, setBusyId] = useState<number | null>(null);
  const [fetchingHints, setFetchingHints] = useState(false);
  const [hintBanner, setHintBanner] = useState<string | null>(null);

  const loadLocked = () => {
    api.getLockedDocuments().then(setLockedDocs).catch(() => setLockedDocs([]));
  };

  useEffect(() => {
    if (open) {
      setHintBanner(null);
      loadLocked();
    }
  }, [open, vaultUnlocked]);

  const bankSummaryGroups = useMemo(() => {
    const map = new Map<string, { bankName: string; issuerName: string; targetSection: 'CARD' | 'BANK'; last4?: string | null; count: number; note: string; askedFields: NonNullable<LockedDocumentRow['askedFields']> }>();
    for (const d of lockedDocs) {
      const targetSection = d.targetSection ?? (d.product_name === 'Credit_Card' ? 'CARD' : 'BANK');
      const key = `${d.bank_name}::${targetSection}::${d.last4 || ''}`;
      const existing = map.get(key);
      if (existing) {
        existing.count += 1;
      } else {
        map.set(key, {
          bankName: d.bank_name,
          issuerName: d.issuerName || humanizeCode(d.bank_name),
          targetSection,
          last4: d.last4,
          count: 1,
          note: d.vaultNote || 'Add bank or card details in Vault to unlock automatically.',
          askedFields: d.askedFields ?? [],
        });
      }
    }
    return Array.from(map.values());
  }, [lockedDocs]);

  if (!open) return null;

  const handleFetchEmailHints = async () => {
    setFetchingHints(true);
    setHintBanner(null);
    try {
      const res = await api.refreshLockedHints();
      setHintBanner(`Fetched exact email subjects & password hints for ${res.updatedDocuments} locked documents.`);
      loadLocked();
    } catch (err) {
      setHintBanner(err instanceof Error ? err.message : 'Unable to fetch hints from Gmail');
    } finally {
      setFetchingHints(false);
    }
  };

  const handleUnlock = async (doc: LockedDocumentRow) => {
    const pw = (passwords[doc.id] ?? '').trim();
    if (!pw) return;
    setBusyId(doc.id);
    setStatusMap((prev) => ({ ...prev, [doc.id]: '' }));
    try {
      const res = await api.unlockLockedDocument(doc.id, pw);
      if (saveToVault[doc.id] && vaultUnlocked) {
        await api.saveVaultSecret({
          label: `CUSTOM_${doc.bank_name}_${doc.id}`,
          bankName: doc.bank_name,
          productName: doc.product_name,
          secretJson: JSON.stringify({ customPassword: pw }),
        });
      }
      setStatusMap((prev) => ({
        ...prev,
        [doc.id]: `Unlocked! (+${res.transactionsInserted} txns, +${res.holdingsInserted} holdings)`,
      }));
      loadLocked();
      onUnlockedOne();
    } catch (err) {
      setStatusMap((prev) => ({
        ...prev,
        [doc.id]: err instanceof Error ? err.message : 'Incorrect password',
      }));
    } finally {
      setBusyId(null);
    }
  };

  const maskValue = (val: string) => {
    if (val.length <= 4) return '••••';
    return '•••• •••• •••• ' + val.slice(-4);
  };

  const openVaultWithDoc = (req: VaultPendingRequest) => {
    if (!onOpenVaultForPending) return;
    onClose();
    onOpenVaultForPending(req);
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/60 p-4"
      role="dialog"
      aria-modal="true"
      aria-labelledby="locked-modal-title"
    >
      <div className="max-h-[90vh] w-full max-w-3xl overflow-y-auto rounded-2xl bg-white p-6 shadow-2xl dark:bg-obsidian-850">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 pb-3 dark:border-obsidian-700">
          <div className="flex items-center gap-2">
            <Lock className="h-5 w-5 text-amber-500" />
            <h2 id="locked-modal-title" className="text-lg font-semibold">
              Locked Statements &amp; Email Password Hints ({lockedDocs.length})
            </h2>
          </div>
          <div className="flex items-center gap-2">
            {lockedDocs.length > 0 && (
              <button
                onClick={handleFetchEmailHints}
                disabled={fetchingHints || !vaultUnlocked}
                title={vaultUnlocked ? 'Fetch original email body hints from Gmail' : 'Unlock Vault first to query Gmail'}
                className="inline-flex items-center gap-1.5 rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs font-medium hover:bg-slate-100 disabled:opacity-50 dark:border-obsidian-600 dark:bg-obsidian-800"
              >
                {fetchingHints ? <RefreshCw className="h-3.5 w-3.5 animate-spin" /> : <Mail className="h-3.5 w-3.5 text-emerald-500" />}
                {fetchingHints ? 'Fetching Email Hints...' : 'Fetch Email Hints'}
              </button>
            )}
            <button
              onClick={onClose}
              aria-label="Close locked files popup"
              className="rounded-lg p-1 text-slate-400 hover:bg-slate-800 hover:text-white"
            >
              <X className="h-5 w-5" />
            </button>
          </div>
        </div>

        {hintBanner && (
          <div className="mb-3 rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-2 text-xs text-emerald-700 dark:text-emerald-300">
            {hintBanner}
          </div>
        )}

        {bankSummaryGroups.length > 0 && (
          <div className="mb-4 space-y-2.5">
            {bankSummaryGroups.map((grp) => (
              <div
                key={`${grp.bankName}_${grp.targetSection}_${grp.last4 || ''}`}
                className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-indigo-500/30 bg-indigo-500/10 px-4 py-3 text-xs"
              >
                <div className="min-w-0 flex-1 space-y-1">
                  <div className="flex flex-wrap items-center gap-2 font-semibold text-indigo-900 dark:text-indigo-200">
                    <ShieldAlert className="h-4 w-4 text-indigo-500" />
                    <span>
                      Vault Note · {grp.issuerName} ({grp.count} locked PDF{grp.count > 1 ? 's' : ''})
                    </span>
                  </div>
                  <p className="text-slate-700 dark:text-slate-300">{grp.note}</p>
                  {grp.askedFields.length > 0 && (
                    <div className="flex flex-wrap gap-1.5 pt-1">
                      {grp.askedFields.map((f) => (
                        <span
                          key={f.key}
                          className={`inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-[11px] font-medium ${
                            f.inVault
                              ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                              : 'bg-amber-500/20 text-amber-700 dark:text-amber-300'
                          }`}
                        >
                          {f.inVault ? <CheckCircle2 className="h-3 w-3" /> : <AlertCircle className="h-3 w-3" />}
                          {f.label}
                          {f.currentMasked ? ` (${f.currentMasked})` : ''}
                        </span>
                      ))}
                    </div>
                  )}
                </div>
                {onOpenVaultForPending && (
                  <button
                    type="button"
                    onClick={() =>
                      openVaultWithDoc({
                        targetSection: grp.targetSection,
                        bankName: grp.bankName,
                        last4: grp.last4,
                        askedFields: grp.askedFields,
                        note: grp.note,
                      })
                    }
                    className="shrink-0 rounded-lg bg-sage-700 px-3 py-2 text-xs font-semibold text-white hover:bg-sage-800"
                  >
                    Add / Update {humanizeCode(grp.bankName)} {grp.targetSection === 'CARD' ? 'Card' : 'Bank'} in Vault
                  </button>
                )}
              </div>
            ))}
          </div>
        )}

        {lockedDocs.length === 0 ? (
          <div className="flex flex-col items-center justify-center py-10 text-center text-sm text-emerald-500">
            <Unlock className="mb-2 h-8 w-8" />
            <p>All downloaded PDF statements are unlocked and parsed!</p>
          </div>
        ) : (
          <div className="space-y-3">
            {lockedDocs.map((doc) => {
              const fileName = (doc.file_path_locked || '').split(/[/\\]/).pop() || `Document #${doc.id}`;
              const issuer = doc.issuerName || humanizeCode(doc.bank_name);
              const itemType = doc.cardOrAccountName || humanizeCode(doc.product_name);
              const vaultSecretValue = doc.vaultCardNumber || doc.vaultCustomerId || doc.vaultCustomPassword || null;
              const isRevealed = Boolean(revealedSecrets[doc.id]);

              return (
                <div
                  key={doc.id}
                  className="space-y-2.5 rounded-xl border border-amber-500/30 bg-amber-500/5 p-4 text-xs"
                >
                  <div className="flex flex-wrap items-start justify-between gap-2">
                    <div>
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="text-sm font-semibold">{issuer}</span>
                        <span className="rounded bg-slate-200 px-2 py-0.5 text-[11px] font-medium text-slate-700 dark:bg-obsidian-800 dark:text-slate-200">
                          {itemType}
                        </span>
                        {doc.last4 && (
                          <span className="rounded bg-indigo-500/15 px-2 py-0.5 font-mono text-[11px] font-semibold text-indigo-500">
                            **{doc.last4}
                          </span>
                        )}
                      </div>
                      <div className="mt-1 text-slate-500">
                        File: <span className="font-mono">{fileName}</span> · {humanizeCode(doc.period_ym)}
                        {doc.source_subject ? ` · "${doc.source_subject}"` : ''}
                      </div>
                    </div>
                    <span className="rounded bg-amber-500/15 px-2 py-0.5 font-medium text-amber-600 dark:text-amber-400">
                      Locked PDF
                    </span>
                  </div>

                  {/* Saved full card number / customer ID from Vault with Eye show/hide */}
                  {vaultSecretValue && (
                    <div className="flex items-center justify-between rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-2">
                      <div>
                        <span className="font-semibold text-emerald-700 dark:text-emerald-300">
                          {doc.vaultCardNumber
                            ? 'Vault Saved Card Number: '
                            : doc.vaultCustomerId
                              ? 'Vault Customer ID: '
                              : 'Vault Saved Password: '}
                        </span>
                        <span className="font-mono font-semibold text-slate-900 dark:text-white">
                          {isRevealed ? vaultSecretValue : maskValue(vaultSecretValue)}
                        </span>
                      </div>
                      <button
                        type="button"
                        onClick={() => setRevealedSecrets((prev) => ({ ...prev, [doc.id]: !prev[doc.id] }))}
                        aria-label={isRevealed ? 'Hide saved number' : 'Show saved number'}
                        className="inline-flex items-center gap-1 rounded px-2 py-1 text-[11px] font-medium text-emerald-700 hover:bg-emerald-500/20 dark:text-emerald-300"
                      >
                        {isRevealed ? <EyeOff className="h-3.5 w-3.5" /> : <Eye className="h-3.5 w-3.5" />}
                        {isRevealed ? 'Hide' : 'Show'}
                      </button>
                    </div>
                  )}

                  <div className="flex items-start gap-2 rounded-lg bg-white/80 px-3 py-2 text-slate-700 dark:bg-obsidian-850/80 dark:text-slate-300">
                    <HelpCircle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-500" />
                    <div>
                      <span className="font-semibold">Email Password Hint: </span>
                      {doc.password_hint}
                    </div>
                  </div>

                  {doc.vaultNote && (
                    <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-indigo-500/25 bg-indigo-500/5 px-3 py-2 text-[11px] text-slate-700 dark:text-slate-300">
                      <div>
                        <span className="font-semibold text-indigo-600 dark:text-indigo-400">Vault Note: </span>
                        {doc.vaultNote}
                      </div>
                      {onOpenVaultForPending && (
                        <button
                          type="button"
                          onClick={() =>
                            openVaultWithDoc({
                              targetSection: doc.targetSection ?? (doc.product_name === 'Credit_Card' ? 'CARD' : 'BANK'),
                              bankName: doc.bank_name,
                              last4: doc.last4,
                              askedFields: doc.askedFields ?? [],
                              note: doc.vaultNote || '',
                            })
                          }
                          className="rounded-md border border-indigo-500/40 px-2 py-1 font-semibold text-indigo-600 hover:bg-indigo-500/10 dark:text-indigo-300"
                        >
                          Open in Vault
                        </button>
                      )}
                    </div>
                  )}

                  <div className="flex flex-wrap items-center gap-2 pt-1">
                    <input
                      type="password"
                      value={passwords[doc.id] ?? ''}
                      onChange={(e) => setPasswords((prev) => ({ ...prev, [doc.id]: e.target.value }))}
                      placeholder="Enter PDF password"
                      className="min-w-[180px] flex-1 rounded-lg border border-slate-300 bg-white px-3 py-1.5 text-xs dark:border-obsidian-600 dark:bg-obsidian-800"
                    />
                    {vaultUnlocked && (
                      <label className="inline-flex items-center gap-1.5 text-[11px] text-slate-500">
                        <input
                          type="checkbox"
                          checked={Boolean(saveToVault[doc.id])}
                          onChange={(e) => setSaveToVault((prev) => ({ ...prev, [doc.id]: e.target.checked }))}
                        />
                        Save to Vault
                      </label>
                    )}
                    <button
                      onClick={() => handleUnlock(doc)}
                      disabled={busyId === doc.id || !(passwords[doc.id] ?? '').trim()}
                      className="inline-flex items-center gap-1 rounded-lg bg-sage-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-sage-700 disabled:opacity-50"
                    >
                      <KeyRound className="h-3.5 w-3.5" />
                      {busyId === doc.id ? 'Unlocking...' : 'Unlock & Parse'}
                    </button>
                  </div>
                  {statusMap[doc.id] && (
                    <div className="text-[11px] font-medium text-rose-500">{statusMap[doc.id]}</div>
                  )}
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}

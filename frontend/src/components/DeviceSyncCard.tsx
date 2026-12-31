import { useCallback, useEffect, useRef, useState } from 'react';
import {
  Check,
  CheckCircle2,
  Copy,
  KeyRound,
  Loader2,
  RefreshCw,
  SlidersHorizontal,
  Smartphone,
  Trash2,
  Wifi,
} from 'lucide-react';
import { api } from '../api/client';

interface PairedDeviceRow {
  id: number;
  device_id: string;
  device_name: string;
  platform: string;
  paired_at: string;
  last_synced_at?: string | null;
}

interface ActivePairing {
  protocol: string;
  pairingCode: string;
  lanIp: string;
  syncPort: number;
  expiresAt: string;
  username: string;
}

function formatRelativeTime(iso?: string | null): string {
  if (!iso) return 'Waiting for first sync';
  const sec = Math.max(0, Math.floor((Date.now() - new Date(iso).getTime()) / 1000));
  if (sec < 15) return 'Just now';
  if (sec < 60) return `${sec}s ago`;
  const min = Math.floor(sec / 60);
  if (min < 60) return `${min}m ago`;
  const hr = Math.floor(min / 60);
  if (hr < 24) return `${hr}h ago`;
  return new Date(iso).toLocaleDateString();
}

export function DeviceSyncCard() {
  const [enabled, setEnabled] = useState(true);
  const [running, setRunning] = useState(false);
  const [lanIp, setLanIp] = useState('');
  const [syncPort, setSyncPort] = useState(8086);
  const [portDraft, setPortDraft] = useState('8086');
  const [showSettings, setShowSettings] = useState(false);
  const [devices, setDevices] = useState<PairedDeviceRow[]>([]);
  const [pairing, setPairing] = useState<ActivePairing | null>(null);
  const [remainingSec, setRemainingSec] = useState(0);
  const [loading, setLoading] = useState(false);
  const [savingSettings, setSavingSettings] = useState(false);
  const [busyPair, setBusyPair] = useState(false);
  const [revokingId, setRevokingId] = useState<number | null>(null);
  const [copiedKey, setCopiedKey] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [bindError, setBindError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const prevCountRef = useRef<number | null>(null);

  const loadDevices = useCallback(async (silent = false) => {
    if (!silent) setLoading(true);
    try {
      const [cfg, devRes] = await Promise.all([
        api.getCompanionSettings(),
        api.listPairedDevices(),
      ]);
      setEnabled(cfg.enabled);
      setRunning(cfg.running);
      setBindError(cfg.bindError || null);
      setLanIp(cfg.lanIp || devRes.lanIp);
      setSyncPort(cfg.lanPort || devRes.syncPort);
      if (!silent) setPortDraft(String(cfg.lanPort || devRes.syncPort));

      if (prevCountRef.current !== null && devRes.devices.length > prevCountRef.current) {
        const newest = devRes.devices[0];
        setPairing(null);
        setNotice(`Connected to ${newest?.device_name || 'mobile device'}.`);
      }
      prevCountRef.current = devRes.devices.length;
      setDevices(devRes.devices);
      if (!cfg.enabled) setPairing(null);
      setError(null);
    } catch (ex) {
      if (!silent) {
        setError(ex instanceof Error ? ex.message : 'Unable to load mobile sync status');
      }
    } finally {
      if (!silent) setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadDevices(false);
  }, [loadDevices]);

  useEffect(() => {
    if (!enabled) return;
    const intervalMs = pairing ? 2500 : 6000;
    const timer = window.setInterval(() => {
      loadDevices(true);
    }, intervalMs);
    return () => window.clearInterval(timer);
  }, [enabled, pairing, loadDevices]);

  useEffect(() => {
    if (!pairing) {
      setRemainingSec(0);
      return;
    }
    const tick = () => {
      const left = Math.max(0, Math.floor((new Date(pairing.expiresAt).getTime() - Date.now()) / 1000));
      setRemainingSec(left);
      if (left <= 0) {
        setPairing(null);
        loadDevices(true);
      }
    };
    tick();
    const timer = window.setInterval(tick, 1000);
    return () => window.clearInterval(timer);
  }, [pairing, loadDevices]);

  const handleToggleEnabled = async () => {
    const next = !enabled;
    setSavingSettings(true);
    setError(null);
    setNotice(null);
    try {
      const res = await api.updateCompanionSettings({ enabled: next });
      setEnabled(res.enabled);
      setRunning(res.running);
      setBindError(res.bindError || null);
      setSyncPort(res.lanPort);
      setPortDraft(String(res.lanPort));
      if (!res.enabled) setPairing(null);
      setNotice(res.enabled ? `Listening over Wi-Fi on port ${res.lanPort}.` : 'Mobile sync paused — sync port closed.');
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Unable to update Mobile Sync state');
    } finally {
      setSavingSettings(false);
    }
  };

  const handleSaveSettings = async () => {
    const parsedPort = Number.parseInt(portDraft.trim(), 10);
    if (!Number.isFinite(parsedPort) || parsedPort < 1024 || parsedPort > 65535) {
      setError('Enter a port between 1024 and 65535.');
      return;
    }
    setSavingSettings(true);
    setError(null);
    setNotice(null);
    try {
      const res = await api.updateCompanionSettings({
        enabled,
        lanPort: parsedPort,
      });
      setSyncPort(res.lanPort);
      setPortDraft(String(res.lanPort));
      setRunning(res.running);
      setBindError(res.bindError || null);
      setShowSettings(false);
      setNotice(`Saved Wi-Fi sync port (${res.lanPort}).`);
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Unable to save sync settings');
    } finally {
      setSavingSettings(false);
    }
  };

  const handleGenerateCode = async () => {
    setBusyPair(true);
    setError(null);
    setNotice(null);
    try {
      const res = await api.createPairingSession();
      setLanIp(res.lanIp);
      setSyncPort(res.syncPort);
      setPairing({
        protocol: res.protocol,
        pairingCode: res.pairingCode,
        lanIp: res.lanIp,
        syncPort: res.syncPort,
        expiresAt: res.expiresAt,
        username: res.username,
      });
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Unable to create pairing code');
    } finally {
      setBusyPair(false);
    }
  };

  const handleRevoke = async (id: number) => {
    setRevokingId(id);
    setError(null);
    try {
      await api.revokePairedDevice(id);
      await loadDevices(false);
    } catch (ex) {
      setError(ex instanceof Error ? ex.message : 'Unable to disconnect device');
    } finally {
      setRevokingId(null);
    }
  };

  const copyText = (key: string, text: string) => {
    navigator.clipboard?.writeText(text).then(() => {
      setCopiedKey(key);
      window.setTimeout(() => setCopiedKey(null), 1600);
    }).catch(() => {});
  };

  const mins = Math.floor(remainingSec / 60);
  const secs = remainingSec % 60;
  const countdown = `${mins}:${String(secs).padStart(2, '0')}`;

  return (
    <div className="fv-card space-y-4 p-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0 flex-1">
          <div className="flex flex-wrap items-center gap-2 text-[14.5px] font-semibold">
            <Wifi className="h-4 w-4 text-[var(--fv-gold)]" /> Mobile Wi-Fi Sync (Android &amp; iOS)
            <span
              style={
                !enabled
                  ? { backgroundColor: 'var(--fv-elevated)', color: 'var(--fv-ink-muted)' }
                  : devices.length > 0
                    ? { backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }
                    : { backgroundColor: 'var(--fv-gold-soft)', color: 'var(--fv-gold)' }
              }
              className="rounded-full px-2.5 py-0.5 text-[10.5px] font-semibold"
            >
              {!enabled
                ? 'Off'
                : devices.length > 0
                  ? `${devices.length} Connected`
                  : running
                    ? 'Ready to Pair'
                    : 'Starting'}
            </span>
          </div>
          <p className="mt-0.5 text-[12px] text-[var(--fv-ink-muted)]">
            {enabled
              ? 'Encrypted sync over your local Wi-Fi network. Status updates automatically when a phone connects.'
              : 'Wi-Fi sync port is closed. Turn on the switch to connect Android or future iOS devices.'}
          </p>
        </div>

        <div className="flex items-center gap-2.5">
          <button
            type="button"
            onClick={() => setShowSettings((v) => !v)}
            className="fv-btn-secondary inline-flex items-center gap-1.5 px-3 py-1.5 text-[12px]"
          >
            <SlidersHorizontal className="h-3.5 w-3.5" /> Configure
          </button>
          <button
            type="button"
            onClick={() => loadDevices(false)}
            disabled={loading}
            className="fv-btn-secondary inline-flex items-center justify-center p-1.5 text-[12px]"
            aria-label="Refresh connected devices"
          >
            <RefreshCw className={`h-3.5 w-3.5 ${loading ? 'animate-spin' : ''}`} />
          </button>
          <button
            type="button"
            role="switch"
            aria-checked={enabled}
            aria-label="Mobile Wi-Fi Sync"
            disabled={savingSettings}
            onClick={handleToggleEnabled}
            style={{
              backgroundColor: enabled ? 'var(--fv-accent)' : 'var(--fv-elevated)',
              borderColor: enabled ? 'var(--fv-accent)' : 'var(--fv-border-strong)',
            }}
            className="relative inline-flex h-6 w-11 shrink-0 cursor-pointer items-center rounded-full border transition-colors disabled:opacity-50"
          >
            <span
              className={`inline-block h-4 w-4 transform rounded-full bg-[#fff8f2] shadow transition-transform ${
                enabled ? 'translate-x-5' : 'translate-x-1'
              }`}
            />
          </button>
        </div>
      </div>

      {notice && (
        <div
          style={{ backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }}
          className="flex items-center gap-2 rounded-xl border border-[var(--fv-profit)]/30 px-3.5 py-2 text-[12px] font-medium"
        >
          <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />
          {notice}
        </div>
      )}
      {error && (
        <div className="rounded-xl border border-rose-500/30 bg-rose-500/10 px-3.5 py-2 text-[12px] text-rose-500">
          {error}
        </div>
      )}
      {enabled && bindError && (
        <div
          style={{
            backgroundColor: 'var(--fv-warn-soft)',
            borderColor: 'color-mix(in srgb, var(--fv-warn) 40%, transparent)',
            color: 'var(--fv-warn)',
          }}
          className="rounded-xl border px-3.5 py-2 text-[12px]"
        >
          {bindError} Close any duplicate FinVault instance or choose a different port under <strong>Configure</strong>.
        </div>
      )}

      {showSettings && (
        <div className="fv-subcard flex flex-wrap items-end justify-between gap-3 px-4 py-3 text-[12px]">
          <div>
            <label className="mb-1 block text-[11px] font-medium text-[var(--fv-ink-muted)]">
              Wi-Fi Sync Port (1024–65535)
            </label>
            <input
              type="number"
              min={1024}
              max={65535}
              value={portDraft}
              onChange={(e) => setPortDraft(e.target.value)}
              className="fv-input w-28 px-2.5 py-1.5 font-mono text-[12px]"
            />
          </div>
          <button
            type="button"
            disabled={savingSettings}
            onClick={handleSaveSettings}
            className="fv-btn-primary px-3.5 py-1.5 text-[12px]"
          >
            Save
          </button>
        </div>
      )}

      {enabled && (
        <>
          <div className="fv-subcard flex flex-wrap items-center justify-between gap-3 px-4 py-3 text-[12px]">
            <div className="min-w-0">
              <div className="flex items-center gap-1.5 font-medium text-[var(--fv-ink)]">
                <Wifi className="h-3.5 w-3.5 text-[var(--fv-accent)]" /> Wi-Fi Sync Endpoint
              </div>
              <div className="truncate font-mono text-[12px] text-[var(--fv-ink-muted)]">
                {lanIp || 'Detecting…'}:{syncPort}
              </div>
            </div>
            <div className="flex items-center gap-2">
              {lanIp && (
                <button
                  type="button"
                  onClick={() => copyText('ip', `${lanIp}:${syncPort}`)}
                  className="fv-btn-secondary inline-flex shrink-0 items-center gap-1 px-2.5 py-1.5 text-[11px]"
                >
                  {copiedKey === 'ip' ? <Check className="h-3 w-3 text-[var(--fv-profit)]" /> : <Copy className="h-3 w-3" />}
                  {copiedKey === 'ip' ? 'Copied' : 'Copy'}
                </button>
              )}
              <button
                type="button"
                onClick={handleGenerateCode}
                disabled={busyPair}
                className="fv-btn-gold inline-flex items-center gap-1.5 px-3.5 py-1.5 text-[12px]"
              >
                {busyPair ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <KeyRound className="h-3.5 w-3.5" />}
                Pair New Device
              </button>
            </div>
          </div>

          {pairing && (
            <div
              style={{
                backgroundColor: 'var(--fv-gold-soft)',
                borderColor: 'color-mix(in srgb, var(--fv-gold) 45%, transparent)',
              }}
              className="flex flex-wrap items-center justify-between gap-4 rounded-xl border px-4 py-3.5"
            >
              <div className="space-y-1">
                <div className="text-[11.5px] font-semibold uppercase tracking-wider text-[var(--fv-gold)]">
                  6-Digit Pairing Code · Expires in {countdown}
                </div>
                <div className="flex items-center gap-3">
                  <span className="font-mono text-[28px] font-bold tracking-[0.28em] text-[var(--fv-ink)]">
                    {pairing.pairingCode}
                  </span>
                  <button
                    type="button"
                    onClick={() => copyText('code', pairing.pairingCode)}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1 text-[11px]"
                  >
                    {copiedKey === 'code' ? <Check className="h-3 w-3 text-[var(--fv-profit)]" /> : <Copy className="h-3 w-3" />}
                    {copiedKey === 'code' ? 'Copied' : 'Copy'}
                  </button>
                </div>
                <p className="text-[11.5px] text-[var(--fv-ink-secondary)]">
                  On Android: open <strong>FinVault → Vault → Pair With Mac</strong>, enter{' '}
                  <code className="font-mono">{pairing.lanIp}:{pairing.syncPort}</code> and this code.
                  This banner clears automatically once connected.
                </p>
              </div>
            </div>
          )}

          <div className="space-y-2">
            <div className="text-[12px] font-semibold text-[var(--fv-ink-secondary)]">
              Connected Devices ({devices.length})
            </div>
            {devices.length === 0 ? (
              <div className="fv-subcard px-3.5 py-3 text-[12px] text-[var(--fv-ink-muted)]">
                No devices connected yet. Click <strong>Pair New Device</strong> to generate a 6-digit code.
              </div>
            ) : (
              devices.map((d) => (
                <div key={d.id} className="fv-subcard flex flex-wrap items-center justify-between gap-3 px-4 py-3 text-[12px]">
                  <div className="flex min-w-0 items-center gap-3">
                    <span
                      style={{ backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }}
                      className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg"
                    >
                      <Smartphone className="h-4 w-4" />
                    </span>
                    <div className="min-w-0">
                      <div className="flex flex-wrap items-center gap-2 font-semibold text-[var(--fv-ink)]">
                        <span>{d.device_name}</span>
                        <span
                          style={{ backgroundColor: 'var(--fv-profit-soft)', color: 'var(--fv-profit)' }}
                          className="rounded-full px-2 py-0.5 text-[10px] font-semibold"
                        >
                          Connected
                        </span>
                        <span className="rounded bg-[var(--fv-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--fv-accent)]">
                          {d.platform}
                        </span>
                      </div>
                      <div className="text-[11px] text-[var(--fv-ink-muted)]">
                        Last synced: {formatRelativeTime(d.last_synced_at)} · Paired {new Date(d.paired_at).toLocaleDateString()}
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    disabled={revokingId === d.id}
                    onClick={() => handleRevoke(d.id)}
                    className="fv-btn-secondary inline-flex items-center gap-1 px-2.5 py-1.5 text-[11px] text-rose-400 hover:text-rose-300"
                  >
                    {revokingId === d.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <Trash2 className="h-3 w-3" />}
                    Disconnect
                  </button>
                </div>
              ))
            )}
          </div>
        </>
      )}
    </div>
  );
}

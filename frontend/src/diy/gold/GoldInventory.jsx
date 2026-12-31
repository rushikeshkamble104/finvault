import React, { useCallback, useEffect, useMemo, useState } from 'react';
import { API_BASE_URL } from '../apiBridge';
import { apiRequest } from '../apiBridge';
import { useAuth } from '../apiBridge';
import { useTheme } from '../apiBridge';
import {
  listVaultRecords,
  safeRandomUuid,
  saveVaultRecord,
  tryUnlockPersistedVault,
} from '../apiBridge';
import { parseGoldWorkbook, planGoldImport } from '../utils/goldImport';
import { exportGoldInventoryExcel } from '../utils/goldExport';
import {
  CartesianGrid,
  Cell,
  Legend,
  Line,
  LineChart,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { normalizeGoldPriceHistory } from './goldPriceHistory';
import GoldAiStudio from './GoldAiStudio';
import './GoldInventory.css';

const money = (value) => {
  if (value === null || value === undefined || value === '') return '—';
  const amount = Number(value);
  return Number.isFinite(amount)
    ? new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(amount)
    : '—';
};

const number = (value, digits = 4) => {
  if (value === null || value === undefined || value === '') return '—';
  const parsed = Number(value);
  return Number.isFinite(parsed) ? new Intl.NumberFormat('en-IN', { maximumFractionDigits: digits }).format(parsed) : '—';
};

async function responseError(response) {
  const body = await response.text();
  if (!body) return `Request failed (${response.status}).`;
  try {
    const parsed = JSON.parse(body);
    return parsed.error || parsed.message || body;
  } catch {
    return body;
  }
}

function importErrorMessage(error) {
  const message = error?.message || 'Could not import this workbook.';
  if (/ST_CellType|value\s+['"]d['"]|enumeration value.*\bd\b/i.test(message)) {
    return 'This workbook has an unsupported date encoding. Save the Purchase Date as a normal Excel date or YYYY-MM-DD text, then try again. No holdings were changed.';
  }
  return message;
}

const formatDateTime = (value) => {
  if (!value) return 'Unavailable';
  const date = new Date(value);
  if (!Number.isFinite(date.getTime())) return 'Unavailable';
  return (
    new Intl.DateTimeFormat('en-IN', {
      dateStyle: 'medium',
      timeStyle: 'short',
      timeZone: 'Asia/Kolkata',
    }).format(date) + ' IST'
  );
};

const indiaToday = () => {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Kolkata',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date());
  const part = (type) => parts.find((item) => item.type === type)?.value;
  return part('year') + '-' + part('month') + '-' + part('day');
};

const MAX_RATE_AGE_MS = 24 * 60 * 60 * 1000;
const isRateSnapshotStale = (snapshot) => {
  const timestamp = Date.parse(snapshot?.sourceUpdatedAt || '');
  return snapshot?.stale === true || !Number.isFinite(timestamp) || Date.now() - timestamp > MAX_RATE_AGE_MS;
};
const hasAvailableRateSnapshot = (snapshot) =>
  Boolean(snapshot?.rates && Object.values(snapshot.rates).some((rate) => Number.isFinite(Number(rate)) && Number(rate) > 0));
const roundMoney = (value) => Math.round(Number(value) * 100) / 100;
const valueForWeightAndRate = (weight, rate) => {
  const weightTenThousandths = Math.round(Number(weight) * 10000);
  const rateCents = Math.round(Number(rate) * 100);
  return Math.round((weightTenThousandths * rateCents) / 10000) / 100;
};

const PURITY_FACTORS = {
  '24K': 1,
  '24K995': 0.995,
  '22K': 22 / 24,
  '18K': 18 / 24,
  '14K': 14 / 24,
};

const PURITY_COLORS = {
  '24K': '#d4ac4e',
  '24K995': '#b9892a',
  '22K': '#2a9d8f',
  '18K': '#6366f1',
  '14K': '#ec4899',
  Other: '#64748b',
};

const RECEIPT_LABELS = {
  receiptNumber: 'Receipt / invoice number',
  invoiceNumber: 'Receipt / invoice number',
  docNo: 'Document number',
  sellerName: 'Seller',
  sellerGstin: 'Seller GSTIN',
  sellerAddress: 'Seller address',
  purchaseLocation: 'Seller / branch',
  buyerName: 'Customer',
  customerName: 'Customer',
  buyerAddress: 'Customer address',
  customerPhone: 'Customer phone',
  customerGstin: 'Customer GSTIN',
  customerPan: 'Customer PAN',
  goldType: 'Gold type',
  itemDescription: 'Item description',
  hsn: 'HSN / SAC',
  hsnCode: 'HSN / SAC',
  tagNumber: 'Tag number',
  barcode: 'Barcode',
  quantity: 'Quantity / pieces',
  grossWeightGrams: 'Gross weight',
  netWeightGrams: 'Net weight',
  diamondStoneWeightGrams: 'Diamond / stone weight',
  stoneWeightGrams: 'Stone weight',
  purityAsPrinted: 'Purity as printed',
  purity: 'Purity',
  purchasePricePerGram: 'Purchase rate per gram',
  purchaseRatePerGramInr: 'Purchase rate per gram',
  goldRatePerGramInr: 'Gold rate per gram',
  ratePerGram: 'Rate per gram',
  goldValueInr: 'Gold value',
  entryMethod: 'Entry method',
  goldOnlyBasisNotice: 'Gold-only basis details',
  purchaseAmountSource: 'Purchase basis source',
  purchaseAmountCalculated: 'Purchase amount calculated',
  diamondStoneValueInr: 'Diamond / stone value',
  gemstoneValueInr: 'Gemstone value',
  makingChargesInr: 'Making charges',
  valueAdditionInr: 'Value addition',
  hallmarkChargesInr: 'Hallmark charges',
  discountAmountInr: 'Discount',
  discountAmount: 'Discount',
  taxableAmountInr: 'Taxable amount',
  taxableAmount: 'Taxable amount',
  cgstAmountInr: 'CGST',
  cgstAmount: 'CGST',
  sgstAmountInr: 'SGST',
  sgstAmount: 'SGST',
  igstAmountInr: 'IGST',
  igstAmount: 'IGST',
  gstAmountInr: 'GST amount for this line',
  gstAmount: 'GST amount for this line',
  gstCalculated: 'GST calculated',
  gstRatePercent: 'GST rate',
  gstCalculationBaseInr: 'GST calculation base',
  gstCalculationNote: 'GST calculation note',
  invoiceGstInr: 'Invoice GST (printed)',
  invoiceGstAmountInr: 'Invoice GST (printed)',
  otherChargesInr: 'Other charges',
  otherCharges: 'Other charges',
  invoiceTotalInr: 'Invoice total',
  invoiceTotal: 'Invoice total',
  purchaseAmountInr: 'Gold-only purchase basis',
  goldOnlyPurchaseBasisInr: 'Gold-only purchase basis',
  billAmountInr: 'Bill amount',
  netPayableInr: 'Net payable',
  amountPaidInr: 'Amount paid',
  amountPaid: 'Amount paid',
  advancePaidInr: 'Advance paid',
  exchangeCreditInr: 'Old gold / exchange credit',
  exchangeCredit: 'Old gold / exchange credit',
  roundOffInr: 'Round off',
  paymentMethod: 'Payment method',
  paymentDetails: 'Payment details',
  invoiceNotes: 'Invoice notes',
  sourceDocument: 'Source document',
  sourcePageNumber: 'PDF page',
  sourceLineNumber: 'Receipt item line',
  reviewNotes: 'Review notes',
  purchaseDate: 'Purchase date',
  netGoldWeightGrams: 'Net gold weight',
  grossAmountInr: 'Gross amount',
  subtotalInr: 'Subtotal',
  invoiceSubtotalBeforeRoundoffInr: 'Invoice subtotal before round-off',
  schemeDiscountInr: 'Scheme discount',
  discountFestivalInr: 'Festival discount',
  discountCouponInr: 'Coupon discount',
  gstRate: 'GST rate',
  itemCount: 'Item count',
};

const isMoneyField = (key) => /(inr|amount|charges?|gst|discount|value|pricepergram|payable|credit|advance|taxable|roundoff|subtotal|total)$/i.test(key);
const isWeightField = (key) => /(weight|grams?)$/i.test(key);

function displayReceiptValue(key, value) {
  if (value === null || value === undefined || value === '') return '—';
  if (typeof value === 'object') return JSON.stringify(value);
  if (typeof value === 'number' && isMoneyField(key)) return money(value);
  if (typeof value === 'number' && isWeightField(key)) return `${number(value)} g`;
  return String(value);
}

function flattenDetails(value, prefix = '') {
  if (!value || typeof value !== 'object') return [];
  return Object.entries(value).flatMap(([key, child]) => {
    const fullKey = prefix ? `${prefix}.${key}` : key;
    if (child && typeof child === 'object' && !Array.isArray(child)) return flattenDetails(child, fullKey);
    if (child === null || child === undefined || child === '') return [];
    return [[fullKey, child]];
  });
}

function parseReceiptJson(holding) {
  if (!holding.receiptDetailsJson) return {};
  try {
    return JSON.parse(holding.receiptDetailsJson);
  } catch {
    return { rawReceiptDetails: holding.receiptDetailsJson };
  }
}

function receiptDetailsFor(holding) {
  const raw = parseReceiptJson(holding);
  const base = {
    sellerName: holding.purchaseLocation,
    sellerGstin: holding.sellerGstin,
    goldType: holding.goldType,
    itemDescription: holding.itemDescription,
    receiptNumber: holding.receiptNumber,
    grossWeightGrams: holding.grossWeightGrams,
    netWeightGrams: holding.purchaseWeightGrams,
    makingChargesInr: holding.makingCharges,
    gstAmountInr: holding.gstAmount,
    invoiceTotalInr: holding.invoiceTotal,
    sourcePageNumber: holding.sourcePageNumber,
    sourceLineNumber: holding.sourceLineNumber,
  };
  return flattenDetails({ ...base, ...raw });
}

function groupReceiptDetails(pairs) {
  const groups = {
    identity: [],
    weights: [],
    pricing: [],
    taxesAndPayment: [],
  };
  pairs.forEach(([key, value]) => {
    if (/seller|buyer|customer|receipt|invoiceNumber|docNo|source|hsn|tag|barcode|notes|review/i.test(key)) {
      groups.identity.push([key, value]);
    } else if (/weight|purity|goldType|itemDescription|quantity|itemCount/i.test(key)) {
      groups.weights.push([key, value]);
    } else if (/gst|cgst|sgst|igst|taxable|payment|advance|exchange|amountPaid|payable|roundOff/i.test(key)) {
      groups.taxesAndPayment.push([key, value]);
    } else {
      groups.pricing.push([key, value]);
    }
  });
  return [
    { title: 'Identity & Seller', items: groups.identity },
    { title: 'Weights & Item Specs', items: groups.weights },
    { title: 'Pricing & Making Charges', items: groups.pricing },
    { title: 'Taxes & Settlement', items: groups.taxesAndPayment },
  ].filter((g) => g.items.length > 0);
}

const displayPurity = (value) => (value === '24K995' ? '24K · 99.5%' : value || '—');

const purityRateKey = (purity) => {
  let key = String(purity || '').toUpperCase().replace(/[\s().%_-]/g, '');
  if (key === '995' || key === '99.5') key = '24K995';
  return key;
};

const round2 = (value) => Math.round(Number(value) * 100) / 100;

function applyGoldValuation(holding, snapshot) {
  const txnType = String(holding.transactionType || 'BUY').toUpperCase() === 'SELL' ? 'SELL' : 'BUY';
  const rates = snapshot?.rates && typeof snapshot.rates === 'object' ? snapshot.rates : null;
  const next = { ...holding, transactionType: txnType, currentGoldRate: null, currentValue: null, profitLoss: null, profitLossPercentage: null, valuationError: null, profitLossError: null };
  if (!rates || !Object.values(rates).some((rate) => Number.isFinite(Number(rate)) && Number(rate) > 0)) {
    next.valuationError = snapshot?.fetchError || 'The verified gold rate snapshot is unavailable.';
    return next;
  }
  const key = purityRateKey(holding.purity);
  const rate = Number(rates[key]);
  if (!Number.isFinite(rate) || rate <= 0) {
    next.valuationError = `The gold rate source does not publish an exact rate for purity ${holding.purity || '(blank)'}; no rate was inferred.`;
    return next;
  }
  const weight = Number(holding.purchaseWeightGrams);
  if (!Number.isFinite(weight) || weight <= 0) {
    next.valuationError = 'Current valuation is unavailable.';
    return next;
  }
  next.currentGoldRate = rate;
  if (txnType === 'SELL') {
    next.currentValue = 0;
    return next;
  }
  next.currentValue = round2(weight * rate);
  const basis = Number(holding.purchaseAmount);
  if (!Number.isFinite(basis) || basis <= 0) {
    next.profitLossError = 'A positive verified gold-only purchase basis is not recorded, so item-level profit/loss is unavailable. A bill total is not used as a substitute.';
  } else {
    next.profitLoss = round2(next.currentValue - basis);
    next.profitLossPercentage = round2((next.profitLoss / basis) * 100);
  }
  return next;
}

export default function GoldInventory() {
  const { user } = useAuth();
  const { isDark } = useTheme();
  const userId = useMemo(() => {
    const rawId = user?.id ?? user?.userId ?? user?.user_id;
    const parsed = Number(rawId);
    return Number.isSafeInteger(parsed) && parsed > 0 ? parsed : null;
  }, [user]);

  const [file, setFile] = useState(null);
  const [dragActive, setDragActive] = useState(false);
  const [holdings, setHoldings] = useState([]);
  const [importResult, setImportResult] = useState(null);
  const [status, setStatus] = useState({ state: 'idle', message: '' });
  const [loadingHoldings, setLoadingHoldings] = useState(false);
  const [rates, setRates] = useState(null);
  const [analytics, setAnalytics] = useState(null);
  const [priceHistory, setPriceHistory] = useState({ points: [], chartPoints: [], gaps: [], yDomain: [0, 1] });
  const [historyDays, setHistoryDays] = useState(30);
  const [historyState, setHistoryState] = useState('loading');
  const [historyError, setHistoryError] = useState('');
  const [loadingRates, setLoadingRates] = useState(false);
  const [updatingRates, setUpdatingRates] = useState(false);
  const [priceNotice, setPriceNotice] = useState('');
  const [priceNoticeType, setPriceNoticeType] = useState('info');
  const [expandedReceipts, setExpandedReceipts] = useState({});
  const [confirmDeleteId, setConfirmDeleteId] = useState(null);
  const [deletingId, setDeletingId] = useState(null);
  const [deleteNotice, setDeleteNotice] = useState({ type: '', message: '' });
  const [holdingsSearch, setHoldingsSearch] = useState('');
  const [txnFilter, setTxnFilter] = useState('all');
  const [purityFilter, setPurityFilter] = useState('all');
  const [typeFilter, setTypeFilter] = useState('all');
  const [sortBy, setSortBy] = useState('date-desc');
  const [manualSaving, setManualSaving] = useState(false);
  const [manualStatus, setManualStatus] = useState({ state: 'idle', message: '' });
  const [manualEntryOpen, setManualEntryOpen] = useState(false);
  const [priceAlert, setPriceAlert] = useState(() => {
    try {
      return JSON.parse(localStorage.getItem('gold_price_alert') || 'null');
    } catch {
      return null;
    }
  });
  const [alertForm, setAlertForm] = useState({ purity: '24K', direction: 'above', target: '' });
  const [alertMessage, setAlertMessage] = useState('');
  const [manualForm, setManualForm] = useState(() => ({
    transactionType: 'BUY',
    personName: user?.name || user?.fullName || user?.username || '',
    purchaseDate: '',
    netWeight: '',
    grossWeight: '',
    purity: '',
    goldType: '',
    itemDescription: '',
    receiptNumber: '',
    sellerGstin: '',
    hsnCode: '',
    tagNumber: '',
    quantity: '',
    paymentMethod: '',
    purchaseMode: 'rate',
    purchaseRate: '',
    purchaseAmount: '',
    purchaseLocation: '',
    makingCharges: '',
    discountAmount: '',
    stoneValue: '',
    otherCharges: '',
    taxableAmount: '',
    cgstAmount: '',
    sgstAmount: '',
    igstAmount: '',
    gstAmount: '',
    invoiceTotal: '',
    advancePaid: '',
    exchangeCredit: '',
    amountPaid: '',
    notes: '',
  }));
  const ratesAvailable = hasAvailableRateSnapshot(rates);

  const chartPalette = useMemo(
    () => ({
      grid: isDark ? 'rgba(148, 163, 184, 0.14)' : '#e9e3d7',
      axis: isDark ? '#94a3b8' : '#756a54',
      axisLine: isDark ? 'rgba(148, 163, 184, 0.25)' : '#ded6c4',
      line24k: isDark ? '#e5c16c' : '#9b762d',
      line22k: isDark ? '#34d399' : '#3f7060',
      tooltipBg: isDark ? '#0f172a' : '#ffffff',
      tooltipBorder: isDark ? 'rgba(229, 193, 108, 0.32)' : '#ded4bf',
      tooltipText: isDark ? '#f8fafc' : '#1f2a26',
      sliceStroke: isDark ? '#11192b' : '#ffffff',
    }),
    [isDark]
  );

  const loadHoldings = useCallback(async () => {
    if (!userId) return;
    setLoadingHoldings(true);
    try {
      const useVault = await tryUnlockPersistedVault();
      if (useVault) {
        const records = await listVaultRecords('gold-holding');
        setHoldings(records.map((record) => ({ id: record.id, recordUid: record.recordUid, ...record.data })));
      } else {
        const response = await apiRequest(`${API_BASE_URL}/gold/user/${userId}`);
        if (!response.ok) throw new Error(await responseError(response));
        const legacyRows = await response.json();
        setHoldings(Array.isArray(legacyRows) ? legacyRows : []);
      }
    } catch (error) {
      setStatus({ state: 'error', message: error.message || 'Could not load gold holdings.' });
    } finally {
      setLoadingHoldings(false);
    }
  }, [userId]);

  const loadRates = useCallback(async () => {
    setLoadingRates(true);
    try {
      const response = await apiRequest(`${API_BASE_URL}/gold/current-prices`);
      if (!response.ok) throw new Error(await responseError(response));
      const data = await response.json();
      setRates(data);
      try {
        const signalResponse = await apiRequest(`${API_BASE_URL}/gold/analytics`);
        if (signalResponse.ok) setAnalytics(await signalResponse.json());
      } catch {
        setAnalytics(null);
      }
      if (data.fetchError) {
        setPriceNoticeType('error');
        setPriceNotice(`Could not refresh gold rates: ${data.fetchError} Showing last published rate from ${formatDateTime(data.sourceUpdatedAt)}.`);
      } else if (isRateSnapshotStale(data)) {
        setPriceNoticeType('stale');
        setPriceNotice(`Using the last available source quote from ${formatDateTime(data.sourceUpdatedAt)} for valuation until a newer quote is published.`);
      } else {
        setPriceNoticeType('info');
        setPriceNotice('');
      }
    } catch (error) {
      setRates(null);
      setPriceNoticeType('error');
      setPriceNotice(error.message || 'Could not load today’s gold rates.');
    } finally {
      setLoadingRates(false);
    }
  }, []);

  const loadPriceHistory = useCallback(async () => {
    setHistoryState('loading');
    setHistoryError('');
    try {
      const response = await apiRequest(`${API_BASE_URL}/gold/price-history?days=${historyDays}`);
      if (!response.ok) throw new Error(await responseError(response));
      const data = await response.json();
      const observations = Array.isArray(data.points) ? data.points : [];
      const normalized = normalizeGoldPriceHistory(observations);
      setPriceHistory(normalized);
      setHistoryState(normalized.points.length ? 'ready' : 'empty');
    } catch (error) {
      setPriceHistory({ points: [], chartPoints: [], gaps: [], yDomain: [0, 1] });
      setHistoryError(error.message || 'Could not load recorded price history.');
      setHistoryState('error');
    }
  }, [historyDays]);

  useEffect(() => {
    loadHoldings();
    loadRates();
  }, [loadHoldings, loadRates]);

  useEffect(() => {
    loadPriceHistory();
  }, [loadPriceHistory]);

  const weeklySummary = useMemo(() => {
    const cutoff = Date.now() - 7 * 24 * 60 * 60 * 1000;
    const weekPoints = priceHistory.points.filter((point) => point.rate24K !== null && point.time >= cutoff);
    if (weekPoints.length < 2) return null;
    const prices = weekPoints.map((point) => point.rate24K);
    const lowIndex = prices.indexOf(Math.min(...prices));
    return {
      current: prices[prices.length - 1],
      change: ((prices[prices.length - 1] - prices[0]) / prices[0]) * 100,
      high: Math.max(...prices),
      low: Math.min(...prices),
      bestBuyTime: weekPoints[lowIndex]?.timestamp,
      points: prices.length,
    };
  }, [priceHistory.points]);

  useEffect(() => {
    const current = Number(rates?.rates?.[priceAlert?.purity]);
    const target = Number(priceAlert?.target);
    if (!priceAlert || !Number.isFinite(current) || !Number.isFinite(target) || target <= 0) {
      setAlertMessage('');
      return;
    }
    const hit = priceAlert.direction === 'above' ? current >= target : current <= target;
    if (!hit) {
      setAlertMessage('');
      return;
    }
    const text = `${priceAlert.purity} is ${money(current)}/g — ${priceAlert.direction === 'above' ? 'at or above' : 'at or below'} your alert of ${money(target)}/g.`;
    setAlertMessage(text);
    if (typeof Notification !== 'undefined' && Notification.permission === 'granted') {
      try {
        new Notification('Gold price alert', { body: text });
      } catch {
        // unsupported
      }
    }
  }, [rates, priceAlert]);

  const savePriceAlert = (event) => {
    event.preventDefault();
    const target = Number(alertForm.target);
    if (!Number.isFinite(target) || target <= 0) {
      setAlertMessage('Enter a valid target price per gram.');
      return;
    }
    const next = { purity: alertForm.purity, direction: alertForm.direction, target };
    setPriceAlert(next);
    try {
      localStorage.setItem('gold_price_alert', JSON.stringify(next));
    } catch {
      // ignore
    }
    if (typeof Notification !== 'undefined' && Notification.permission === 'default') {
      Notification.requestPermission().catch(() => {});
    }
    setAlertMessage('');
  };

  const clearPriceAlert = () => {
    setPriceAlert(null);
    setAlertMessage('');
    try {
      localStorage.removeItem('gold_price_alert');
    } catch {
      // ignore
    }
  };

  const downloadTemplate = async () => {
    try {
      setStatus({ state: 'loading', message: 'Preparing the Excel template…' });
      const response = await apiRequest(`${API_BASE_URL}/gold/excel-template`);
      if (!response.ok) throw new Error(await responseError(response));
      const blob = await response.blob();
      const objectUrl = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = objectUrl;
      link.download = 'gold_inventory_template.xlsx';
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(objectUrl);
      setStatus({ state: 'ok', message: 'Full receipt Excel template downloaded.' });
    } catch (error) {
      setStatus({ state: 'error', message: error.message || 'Could not download the template.' });
    }
  };

  const handleDetectFromMail = async () => {
    try {
      setStatus({ state: 'loading', message: 'Scanning mail & UPI alerts for online gold purchases and SIPs…' });
      const response = await apiRequest(`${API_BASE_URL}/gold/detect-from-mail`, { method: 'POST' });
      if (!response.ok) throw new Error(await responseError(response));
      const res = await response.json();
      await loadHoldings();
      const parts = [
        `${res.newlyDetected ?? 0} new`,
        `${res.alreadyImported ?? 0} updated/existing`,
        res.sipConsolidatedGroups ? `${res.sipConsolidatedGroups} SIP group consolidated` : null,
        res.skippedPromotions ? `${res.skippedPromotions} promo ignored` : null,
      ].filter(Boolean);
      setStatus({ state: 'ok', message: `Mail gold scan complete: ${parts.join(' · ')}.` });
    } catch (error) {
      setStatus({ state: 'error', message: error.message || 'Could not scan mail for digital gold.' });
    }
  };

  const handleExportExcel = () => {
    if (!valuedHoldings.length) {
      setStatus({ state: 'error', message: 'No saved gold holdings to export.' });
      return;
    }
    try {
      const filename = exportGoldInventoryExcel({
        holdings: valuedHoldings,
        totals,
        rates,
        filenamePrefix: 'finvault_gold_inventory',
      });
      setStatus({ state: 'ok', message: `Exported ${valuedHoldings.length} gold holding${valuedHoldings.length === 1 ? '' : 's'} to ${filename}.` });
    } catch (error) {
      setStatus({ state: 'error', message: error.message || 'Could not export gold inventory.' });
    }
  };

  const selectImportFile = (selected) => {
    setFile(selected || null);
    setImportResult(null);
    setStatus({ state: 'idle', message: '' });
  };

  const handleFileChange = (event) => {
    const selected = event.target.files?.[0] || null;
    if (selected) {
      selectImportFile(selected);
    }
  };

  const handleDesktopPickExcel = async () => {
    try {
      const picked = await window.finvaultDesktop?.pickGoldExcel?.();
      if (!picked) return;
      if (picked.error) {
        setStatus({ state: 'error', message: picked.error });
        return;
      }
      const binary = atob(picked.base64);
      const bytes = new Uint8Array(binary.length);
      for (let i = 0; i < binary.length; i += 1) {
        bytes[i] = binary.charCodeAt(i);
      }
      const chosen = new File([bytes], picked.name, { type: picked.mimeType });
      selectImportFile(chosen);
    } catch (error) {
      setStatus({ state: 'error', message: error?.message || 'Could not read the selected Excel file.' });
    }
  };

  const handleDropZoneDragOver = (event) => {
    event.preventDefault();
    event.stopPropagation();
    if (!userId || status.state === 'loading') return;
    if (!dragActive) setDragActive(true);
  };

  const handleDropZoneDragLeave = (event) => {
    event.preventDefault();
    event.stopPropagation();
    setDragActive(false);
  };

  const handleDropZoneDrop = (event) => {
    event.preventDefault();
    event.stopPropagation();
    setDragActive(false);
    if (!userId || status.state === 'loading') return;
    const dropped = event.dataTransfer?.files?.[0] || null;
    if (dropped) {
      selectImportFile(dropped);
    }
  };

  const preventPageFileNavigation = (event) => {
    if (Array.from(event.dataTransfer?.types || []).includes('Files')) {
      event.preventDefault();
    }
  };

  const importWorkbookFile = async (selectedFile) => {
    if (!userId) {
      const error = 'This account does not have a numeric user ID, so holdings cannot be assigned safely.';
      setStatus({ state: 'error', message: error });
      return { ok: false, error };
    }
    if (!selectedFile) {
      const error = 'Choose an Excel workbook to import.';
      setStatus({ state: 'error', message: error });
      return { ok: false, error };
    }
    if (!/\.(xlsx|xls)$/i.test(selectedFile.name)) {
      const error = 'Upload an .xlsx or .xls workbook.';
      setStatus({ state: 'error', message: error });
      return { ok: false, error };
    }
    if (selectedFile.size > 10 * 1024 * 1024) {
      const error = 'The Excel workbook must be 10 MB or smaller.';
      setStatus({ state: 'error', message: error });
      return { ok: false, error };
    }

    try {
      const useVault = await tryUnlockPersistedVault();
      let result;
      if (useVault) {
        setStatus({ state: 'loading', message: 'Validating and encrypting receipt details…' });
        const { rows } = await parseGoldWorkbook(selectedFile);
        const existingRecords = holdings.map((holding) => ({ recordUid: holding.recordUid, data: holding }));
        const plan = planGoldImport(rows, existingRecords);
        const rowResults = [];
        for (let index = 0; index < plan.saves.length; index += 1) {
          const save = plan.saves[index];
          const stored = await saveVaultRecord('gold-holding', save.recordUid, save.holding);
          rowResults.push({
            rowNumber: plan.results[index].rowNumber,
            status: save.updated ? 'updated' : 'imported',
            goldId: stored?.id ?? save.recordUid,
            details: save.holding?.notes ? String(save.holding.notes).trim() : undefined,
          });
        }
        result = {
          totalRows: plan.totalRows,
          importedCount: plan.importedCount,
          updatedCount: plan.updatedCount,
          skippedCount: plan.skippedCount,
          rows: rowResults,
        };
      } else {
        setStatus({ state: 'loading', message: 'Validating and importing workbook into Gold Inventory…' });
        const formData = new FormData();
        formData.append('file', selectedFile);
        formData.append('userId', String(userId));
        const response = await apiRequest(`${API_BASE_URL}/gold/excel-import`, {
          method: 'POST',
          body: formData,
        });
        if (!response.ok) throw new Error(await responseError(response));
        const data = await response.json();
        result = {
          totalRows: data.totalRows ?? (Array.isArray(data.rows) ? data.rows.length : 0),
          importedCount: data.importedCount ?? 0,
          updatedCount: data.updatedCount ?? 0,
          skippedCount: data.skippedCount ?? 0,
          rows: Array.isArray(data.rows) ? data.rows : [],
        };
      }
      setImportResult(result);
      setFile(null);
      const input = document.getElementById('gold-inventory-file');
      if (input) input.value = '';
      const parts = [];
      if (result.updatedCount) parts.push(`${result.updatedCount} existing holding${result.updatedCount === 1 ? '' : 's'} updated`);
      if (result.importedCount) parts.push(`${result.importedCount} new holding${result.importedCount === 1 ? '' : 's'} added`);
      if (result.skippedCount) parts.push(`${result.skippedCount} row${result.skippedCount === 1 ? '' : 's'} skipped`);
      setStatus({
        state: result.skippedCount > 0 ? 'warning' : 'ok',
        message: parts.length ? `${parts.join('; ')}.` : 'Workbook checked; no rows changed.',
      });
      await loadHoldings();
      return { ok: true, result };
    } catch (error) {
      const message = importErrorMessage(error);
      setStatus({ state: 'error', message });
      return { ok: false, error: message };
    }
  };

  const handleImport = async (event) => {
    event.preventDefault();
    await importWorkbookFile(file);
  };

  const valuedHoldings = useMemo(
    () => holdings.map((holding) => applyGoldValuation(holding, rates)),
    [holdings, rates]
  );

  const handlePriceUpdate = async () => {
    if (!userId) {
      setPriceNoticeType('error');
      setPriceNotice('Sign in with a registered account before updating your holdings.');
      return;
    }
    setUpdatingRates(true);
    setPriceNotice('');
    try {
      const response = await apiRequest(`${API_BASE_URL}/gold/current-prices/refresh`, { method: 'POST' });
      const data = await response.json().catch(() => ({}));
      if (!response.ok) {
        throw new Error(data?.error || `HTTP ${response.status}`);
      }
      const snapshot = data?.snapshot || data;
      if (snapshot?.rates && Object.keys(snapshot.rates).length > 0) {
        setRates(snapshot);
      }
      try {
        const signalResponse = await apiRequest(`${API_BASE_URL}/gold/analytics`);
        if (signalResponse.ok) setAnalytics(await signalResponse.json());
      } catch {
        // non-blocking
      }
      await Promise.all([loadHoldings(), loadPriceHistory()]);
      if (snapshot?.fetchError) {
        setPriceNoticeType('error');
        setPriceNotice(`Gold rate refresh failed: ${snapshot.fetchError}`);
      } else {
        const tsLabel = formatDateTime(snapshot?.sourceUpdatedAt || snapshot?.fetchedAt);
        setPriceNoticeType('ok');
        setPriceNotice(`Gold rates refreshed successfully (${tsLabel}) and all holdings were revalued.`);
      }
    } catch (error) {
      setPriceNoticeType('error');
      setPriceNotice(error.message || 'Could not update gold rates. Current valuations are unavailable until a verified source quote is available.');
    } finally {
      setUpdatingRates(false);
    }
  };

  const updateManualField = (field, value) => {
    setManualForm((current) => ({ ...current, [field]: value }));
    setManualStatus({ state: 'idle', message: '' });
  };

  const manualNumbers = useMemo(() => {
    const weight = Number(manualForm.netWeight);
    const inputValue = Number(manualForm.purchaseMode === 'rate' ? manualForm.purchaseRate : manualForm.purchaseAmount);
    const hasWeight = Number.isFinite(weight) && weight >= 0.001;
    const hasBasisInput = Number.isFinite(inputValue) && inputValue > 0;
    const basis =
      hasWeight && hasBasisInput
        ? manualForm.purchaseMode === 'rate'
          ? valueForWeightAndRate(weight, inputValue)
          : roundMoney(inputValue)
        : null;
    const candidateRate = Number(rates?.rates?.[manualForm.purity]);
    const currentRate = Number.isFinite(candidateRate) && candidateRate > 0 ? candidateRate : null;
    const currentValue = hasWeight && currentRate !== null ? valueForWeightAndRate(weight, currentRate) : null;
    const profitLoss = currentValue !== null && basis !== null ? roundMoney(currentValue - basis) : null;
    const profitLossPercentage = profitLoss !== null && basis > 0 ? (profitLoss / basis) * 100 : null;
    return {
      weight: hasWeight ? weight : null,
      historicalRate: manualForm.purchaseMode === 'rate' && hasBasisInput ? inputValue : null,
      basis,
      currentRate,
      currentValue,
      profitLoss,
      profitLossPercentage: profitLossPercentage === null ? null : roundMoney(profitLossPercentage),
    };
  }, [manualForm, rates]);

  const manualGstPreview = useMemo(() => {
    if (manualForm.gstAmount !== '') return roundMoney(Number(manualForm.gstAmount));
    const parts = ['cgstAmount', 'sgstAmount', 'igstAmount'];
    if (parts.some((field) => manualForm[field] !== '')) {
      return roundMoney(parts.reduce((sum, field) => sum + (manualForm[field] === '' ? 0 : Number(manualForm[field])), 0));
    }
    const base = manualForm.taxableAmount === '' ? manualNumbers.basis : Number(manualForm.taxableAmount);
    return base === null || !Number.isFinite(base) ? null : roundMoney(base * 0.03);
  }, [manualForm, manualNumbers.basis]);

  const handleManualSave = async (event) => {
    event.preventDefault();
    if (!userId) {
      setManualStatus({ state: 'error', message: 'Sign in with a registered account before adding a holding.' });
      return;
    }
    const weight = manualNumbers.weight;
    const basis = manualNumbers.basis;
    if (!manualForm.personName.trim() || !manualForm.purchaseDate || !manualForm.purity || !manualForm.goldType) {
      setManualStatus({ state: 'error', message: 'Enter the holder, purchase date, purity, and gold type.' });
      return;
    }
    if (manualForm.purchaseDate > indiaToday()) {
      setManualStatus({ state: 'error', message: 'Purchase date cannot be in the future.' });
      return;
    }
    if (weight === null) {
      setManualStatus({ state: 'error', message: 'Enter a net gold weight of at least 0.001 g.' });
      return;
    }
    if (basis === null || basis <= 0) {
      setManualStatus({
        state: 'error',
        message:
          manualForm.purchaseMode === 'rate'
            ? 'Enter the historical gold-only rate per gram.'
            : 'Enter the gold-only purchase amount. Do not include making charges, GST, stones, or the full invoice total.',
      });
      return;
    }
    const optionalMoneyFields = [
      'makingCharges', 'discountAmount', 'stoneValue', 'otherCharges', 'taxableAmount',
      'cgstAmount', 'sgstAmount', 'igstAmount', 'gstAmount', 'invoiceTotal',
      'advancePaid', 'exchangeCredit', 'amountPaid',
    ];
    if (optionalMoneyFields.some((field) => manualForm[field] !== '' && (!Number.isFinite(Number(manualForm[field])) || Number(manualForm[field]) < 0))) {
      setManualStatus({ state: 'error', message: 'Receipt money amounts must be zero or greater when entered.' });
      return;
    }
    if (manualForm.quantity !== '' && (!Number.isInteger(Number(manualForm.quantity)) || Number(manualForm.quantity) < 1)) {
      setManualStatus({ state: 'error', message: 'Quantity must be a positive whole number when entered.' });
      return;
    }
    if (manualForm.grossWeight !== '' && (!Number.isFinite(Number(manualForm.grossWeight)) || Number(manualForm.grossWeight) < weight)) {
      setManualStatus({ state: 'error', message: 'Gross weight must be at least the net gold weight.' });
      return;
    }
    const receiptNumber = manualForm.receiptNumber.trim();
    const itemDescription = manualForm.itemDescription.trim();
    const duplicate = holdings.some(
      (holding) =>
        (!receiptNumber || (holding.receiptNumber || '').trim().toLowerCase() === receiptNumber.toLowerCase()) &&
        holding.purchaseDate === manualForm.purchaseDate &&
        (holding.personName || '').trim().toLowerCase() === manualForm.personName.trim().toLowerCase() &&
        String(holding.goldType || '').trim().toLowerCase() === manualForm.goldType.trim().toLowerCase() &&
        (holding.itemDescription || '').trim().toLowerCase() === itemDescription.toLowerCase() &&
        Number(holding.purchaseWeightGrams) === weight &&
        String(holding.purity || '').toUpperCase() === manualForm.purity.toUpperCase() &&
        Math.abs(Number(holding.purchaseAmount) - basis) <= 0.01
    );
    if (duplicate) {
      setManualStatus({ state: 'error', message: 'This receipt, item, weight, purity, and gold-only basis already exist in the inventory.' });
      return;
    }

    const purchaseAmountSource = manualForm.purchaseMode === 'rate' ? 'manualRateTimesNetWeight' : 'manualGoldOnlyAmount';
    const componentGstFields = ['cgstAmount', 'sgstAmount', 'igstAmount'];
    const hasComponentGst = componentGstFields.some((field) => manualForm[field] !== '');
    const componentGst = componentGstFields.reduce((sum, field) => sum + (manualForm[field] === '' ? 0 : Number(manualForm[field])), 0);
    const typedGst = manualForm.gstAmount === '' ? null : Number(manualForm.gstAmount);
    if (typedGst !== null && hasComponentGst && Math.abs(typedGst - componentGst) > 0.01) {
      setManualStatus({ state: 'error', message: 'GST total must match the entered CGST, SGST, and IGST amounts within ₹0.01.' });
      return;
    }
    const gstCalculated = typedGst === null && !hasComponentGst;
    const gstBase = manualForm.taxableAmount === '' ? basis : Number(manualForm.taxableAmount);
    const gstAmount = gstCalculated ? roundMoney(gstBase * 0.03) : typedGst !== null ? typedGst : roundMoney(componentGst);

    const receiptDetails = {
      entryMethod: 'manual',
      purchaseAmountSource,
      purchaseAmountCalculated: manualForm.purchaseMode === 'rate',
      goldOnlyPurchaseBasisInr: basis,
      purchaseAmountInr: basis,
      netWeightGrams: weight,
      purityAsEntered: manualForm.purity,
      goldOnlyBasisNotice: 'Manually entered gold-only basis. Making charges, GST, stones, and invoice total are stored separately and excluded from valuation.',
      sourceVisualReviewed: false,
      receiptArithmeticReviewed: false,
      gstAmountInr: gstAmount,
      gstCalculated,
      gstAmountSource: gstCalculated ? 'calculatedAt3Percent' : typedGst !== null ? 'manuallyEnteredTotal' : 'sumOfEnteredGstComponents',
      ...(gstCalculated
        ? {
            gstRatePercent: 3,
            gstCalculationBaseInr: gstBase,
            gstCalculationNote:
              manualForm.taxableAmount === ''
                ? 'GST calculated at standard 3% of the gold-only purchase basis because no GST or taxable amount was entered.'
                : 'GST calculated at standard 3% of the explicitly entered taxable amount because no GST amount was entered.',
          }
        : {}),
    };

    if (manualNumbers.historicalRate !== null) receiptDetails.purchaseRatePerGramInr = manualNumbers.historicalRate;
    if (receiptNumber) receiptDetails.receiptNumber = receiptNumber;
    if (itemDescription) receiptDetails.itemDescription = itemDescription;
    if (manualForm.purchaseLocation.trim()) receiptDetails.sellerName = manualForm.purchaseLocation.trim();
    if (manualForm.sellerGstin.trim()) receiptDetails.sellerGstin = manualForm.sellerGstin.trim();
    if (manualForm.hsnCode.trim()) receiptDetails.hsnCode = manualForm.hsnCode.trim();
    if (manualForm.tagNumber.trim()) receiptDetails.tagNumber = manualForm.tagNumber.trim();
    if (manualForm.quantity !== '') receiptDetails.quantity = Number(manualForm.quantity);
    if (manualForm.paymentMethod.trim()) receiptDetails.paymentMethod = manualForm.paymentMethod.trim();
    if (manualForm.grossWeight !== '') receiptDetails.grossWeightGrams = Number(manualForm.grossWeight);
    if (manualForm.makingCharges !== '') receiptDetails.makingChargesInr = Number(manualForm.makingCharges);
    if (manualForm.discountAmount !== '') receiptDetails.discountAmountInr = Number(manualForm.discountAmount);
    if (manualForm.stoneValue !== '') receiptDetails.diamondStoneValueInr = Number(manualForm.stoneValue);
    if (manualForm.otherCharges !== '') receiptDetails.otherChargesInr = Number(manualForm.otherCharges);
    if (manualForm.taxableAmount !== '') receiptDetails.taxableAmountInr = Number(manualForm.taxableAmount);
    if (manualForm.cgstAmount !== '') receiptDetails.cgstAmountInr = Number(manualForm.cgstAmount);
    if (manualForm.sgstAmount !== '') receiptDetails.sgstAmountInr = Number(manualForm.sgstAmount);
    if (manualForm.igstAmount !== '') receiptDetails.igstAmountInr = Number(manualForm.igstAmount);
    if (manualForm.invoiceTotal !== '') receiptDetails.invoiceTotalInr = Number(manualForm.invoiceTotal);
    if (manualForm.advancePaid !== '') receiptDetails.advancePaidInr = Number(manualForm.advancePaid);
    if (manualForm.exchangeCredit !== '') receiptDetails.exchangeCreditInr = Number(manualForm.exchangeCredit);
    if (manualForm.amountPaid !== '') receiptDetails.amountPaidInr = Number(manualForm.amountPaid);
    if (manualForm.notes.trim()) receiptDetails.notes = manualForm.notes.trim();

    const requestBody = {
      entryMethod: 'manual',
      transactionType: manualForm.transactionType || 'BUY',
      userId,
      personName: manualForm.personName.trim(),
      purchaseDate: manualForm.purchaseDate,
      purchaseWeightGrams: weight,
      purchasePricePerGram: manualNumbers.historicalRate,
      purchaseAmount: basis,
      purity: manualForm.purity,
      goldType: manualForm.goldType,
      itemDescription: itemDescription || null,
      receiptNumber: receiptNumber || null,
      purchaseLocation: manualForm.purchaseLocation.trim() || null,
      sellerGstin: manualForm.sellerGstin.trim() || null,
      grossWeightGrams: manualForm.grossWeight === '' ? null : Number(manualForm.grossWeight),
      makingCharges: manualForm.makingCharges === '' ? null : Number(manualForm.makingCharges),
      gstAmount,
      invoiceTotal: manualForm.invoiceTotal === '' ? null : Number(manualForm.invoiceTotal),
      notes: manualForm.notes.trim() || 'Manually entered; receipt fields were not represented as visually audited.',
      receiptDetailsJson: JSON.stringify(receiptDetails),
    };

    const { userId: _storedUserId, ...storableHolding } = requestBody;
    setManualSaving(true);
    try {
      const useVault = await tryUnlockPersistedVault();
      setManualStatus({
        state: 'loading',
        message: useVault ? 'Encrypting and saving gold holding…' : 'Saving gold holding…',
      });
      let saved;
      if (useVault) {
        saved = await saveVaultRecord('gold-holding', safeRandomUuid(), storableHolding);
      } else {
        const saveResponse = await apiRequest(`${API_BASE_URL}/gold/save`, {
          method: 'POST',
          body: JSON.stringify(requestBody),
        });
        if (!saveResponse.ok) throw new Error(await responseError(saveResponse));
        saved = await saveResponse.json();
      }
      if (!saved?.id) throw new Error('The server response did not confirm a saved holding.');
      const valuation = applyGoldValuation(storableHolding, rates);
      setManualForm((current) => ({
        ...current,
        netWeight: '', grossWeight: '', itemDescription: '', receiptNumber: '',
        sellerGstin: '', hsnCode: '', tagNumber: '', quantity: '', paymentMethod: '',
        purchaseRate: '', purchaseAmount: '', makingCharges: '', discountAmount: '',
        stoneValue: '', otherCharges: '', taxableAmount: '', cgstAmount: '', sgstAmount: '',
        igstAmount: '', gstAmount: '', invoiceTotal: '', advancePaid: '', exchangeCredit: '',
        amountPaid: '', notes: '',
      }));
      setManualStatus({
        state: valuation.valuationError ? 'warning' : 'ok',
        message: valuation.valuationError
          ? 'Holding #' + saved.id + ' saved. Current value and profit / loss are unavailable: ' + valuation.valuationError
          : 'Holding #' + saved.id + (useVault ? ' saved (end-to-end encrypted).' : ' saved.') + ' Gold-only basis: ' + money(storableHolding.purchaseAmount) + '; current value uses the exact ' + storableHolding.purity + ' source rate.',
      });
      await loadHoldings();
    } catch (error) {
      setManualStatus({ state: 'error', message: error.message || 'Could not save this holding.' });
    } finally {
      setManualSaving(false);
    }
  };

  const handleDeleteHolding = async (holding) => {
    if (!holding?.id) return;
    setDeletingId(holding.id);
    setDeleteNotice({ type: '', message: '' });
    try {
      const response = await apiRequest(`${API_BASE_URL}/gold/${holding.id}`, { method: 'DELETE' });
      if (!response.ok && response.status !== 204) {
        throw new Error(await responseError(response));
      }
      setExpandedReceipts((current) => {
        const next = { ...current };
        delete next[holding.id];
        return next;
      });
      setConfirmDeleteId(null);
      setDeleteNotice({
        type: 'success',
        message: `Deleted ${holding.transactionType || 'BUY'} entry${holding.receiptNumber ? ` (${holding.receiptNumber})` : ''}.`,
      });
      await loadHoldings();
    } catch (error) {
      setDeleteNotice({ type: 'error', message: error.message || 'Could not delete this holding.' });
    } finally {
      setDeletingId(null);
    }
  };

  const totals = useMemo(() => {
    const netByPurity = new Map();
    const boughtByPurity = new Map();
    const sum = valuedHoldings.reduce(
      (result, holding) => {
        const isSell = String(holding.transactionType || 'BUY').toUpperCase() === 'SELL';
        const weight = Number(holding.purchaseWeightGrams) || 0;
        const gross = Number(holding.grossWeightGrams) || 0;
        const sign = isSell ? -1 : 1;
        const pKey = purityRateKey(holding.purity);

        result.netWeight += sign * weight;
        if (isSell) {
          result.soldWeight += weight;
        } else {
          result.boughtWeight += weight;
          result.grossWeight += gross;
          result.making += Number(holding.makingCharges) || 0;
          result.buyCount += 1;
          boughtByPurity.set(pKey, (boughtByPurity.get(pKey) || 0) + weight);
          if (ratesAvailable && holding.currentGoldRate != null) {
            result.buyValued += 1;
          }
        }

        netByPurity.set(pKey, (netByPurity.get(pKey) || 0) + sign * weight);
        const factor = PURITY_FACTORS[pKey] ?? 0;
        if (factor > 0) {
          result.pure24kEquivalent += sign * weight * factor;
        }
        if (ratesAvailable && holding.currentGoldRate != null) {
          result.valued += 1;
        }
        return result;
      },
      { netWeight: 0, boughtWeight: 0, soldWeight: 0, grossWeight: 0, pure24kEquivalent: 0, current: 0, making: 0, gst: 0, valued: 0, buyCount: 0, buyValued: 0 }
    );

    if (ratesAvailable) {
      netByPurity.forEach((purityNetWeight, pKey) => {
        const rem = Math.max(0, purityNetWeight);
        const r = Number(rates?.rates?.[pKey]);
        if (rem > 0 && Number.isFinite(r) && r > 0) {
          sum.current += round2(rem * r);
        }
      });
    }

    const receipts = new Map();
    valuedHoldings.forEach((holding) => {
      const key = holding.receiptNumber
        ? `${holding.purchaseDate || ''}|${holding.sellerGstin || ''}|${holding.receiptNumber.trim().toUpperCase()}`
        : `holding|${holding.id}`;
      if (!receipts.has(key)) receipts.set(key, []);
      receipts.get(key).push(holding);
    });

    let purchase = 0;
    let sellProceeds = 0;
    let matchedSellProceeds = 0;
    let gst = 0;
    let gstComplete = true;
    const purchaseBasisComplete = valuedHoldings.every((holding) => {
      const isSell = String(holding.transactionType || 'BUY').toUpperCase() === 'SELL';
      if (isSell) return true;
      const value = holding.purchaseAmount;
      return value !== null && value !== undefined && value !== '' && Number.isFinite(Number(value));
    });
    valuedHoldings.forEach((holding) => {
      const isSell = String(holding.transactionType || 'BUY').toUpperCase() === 'SELL';
      const val = Number(holding.purchaseAmount);
      if (!Number.isFinite(val)) return;
      if (isSell) {
        sellProceeds += val;
        const pKey = purityRateKey(holding.purity);
        if ((boughtByPurity.get(pKey) || 0) > 0) {
          matchedSellProceeds += val;
        }
      } else if (purchaseBasisComplete) {
        purchase += val;
      }
    });
    receipts.forEach((receipt) => {
      const isAllSell = receipt.every((holding) => String(holding.transactionType || 'BUY').toUpperCase() === 'SELL');
      if (receipt.every((holding) => holding.gstAmount !== null && holding.gstAmount !== undefined && holding.gstAmount !== '')) {
        gst += receipt.reduce((receiptTotal, holding) => receiptTotal + Number(holding.gstAmount), 0);
      } else if (receipt.every((holding) => holding.gstAmount === null || holding.gstAmount === undefined || holding.gstAmount === '')) {
        if (isAllSell) return; // Old gold purchase/exchange receipts carry no GST
        const details = receipt.map(parseReceiptJson);
        const invoiceGstValues = details
          .map((json) => {
            if (json.invoiceGstInr !== undefined && json.invoiceGstInr !== null) return Number(json.invoiceGstInr);
            const cgst = Number(json.invoiceCgstInr);
            const sgst = Number(json.invoiceSgstInr);
            return Number.isFinite(cgst) && Number.isFinite(sgst) ? cgst + sgst : null;
          })
          .filter((value) => value !== null);
        if (invoiceGstValues.length && invoiceGstValues.every((value) => value === invoiceGstValues[0])) gst += invoiceGstValues[0];
        else gstComplete = false;
      } else if (!isAllSell) {
        gstComplete = false;
      }
    });

    const completeValuation = ratesAvailable && sum.buyCount > 0 && sum.buyValued === sum.buyCount;
    const completeFinancialSummary = completeValuation && purchaseBasisComplete;
    const overhead = (sum.making || 0) + (gstComplete ? gst : 0);
    const allInOutlay = purchaseBasisComplete ? purchase + overhead : null;
    const netTotalReturn = completeFinancialSummary ? (sum.current + matchedSellProceeds) - purchase : null;
    const allInPnl = completeFinancialSummary && allInOutlay !== null ? (sum.current + matchedSellProceeds) - allInOutlay : null;

    return {
      ...sum,
      purchase: purchaseBasisComplete ? purchase : null,
      sellProceeds,
      matchedSellProceeds,
      gst: gstComplete ? gst : null,
      overhead,
      allInOutlay,
      allInPnl,
      overheadPct: purchaseBasisComplete && purchase > 0 ? (overhead / purchase) * 100 : null,
      profitLoss: netTotalReturn,
      purchaseBasisComplete,
      completeValuation,
      completeFinancialSummary,
      profitLossPercentage: completeFinancialSummary && purchase > 0 ? (netTotalReturn / purchase) * 100 : null,
    };
  }, [valuedHoldings, ratesAvailable, rates]);

  // Deep Portfolio Analytics (Purity Mix, Avg Buy Rate vs Spot, Tenure & Top Performer)
  const portfolioInsights = useMemo(() => {
    const byPurity = new Map();
    const byType = new Map();
    let bestPerformer = null;
    let largestHolding = null;
    let weightedDaysSum = 0;
    let weightedBasisSum = 0;
    const nowMs = Date.now();

    valuedHoldings.forEach((h) => {
      const isSell = String(h.transactionType || 'BUY').toUpperCase() === 'SELL';
      const sign = isSell ? -1 : 1;
      const pKey = purityRateKey(h.purity) || 'Other';
      const weight = Number(h.purchaseWeightGrams) || 0;
      const basis = Number(h.purchaseAmount) || 0;
      const currentVal = Number(h.currentValue) || 0;

      if (!byPurity.has(pKey)) {
        byPurity.set(pKey, {
          key: pKey,
          label: displayPurity(h.purity || pKey),
          weight: 0,
          basis: 0,
          currentVal: 0,
          spotRate: Number(rates?.rates?.[pKey]) || null,
        });
      }
      const pEntry = byPurity.get(pKey);
      pEntry.weight = Math.max(0, pEntry.weight + sign * weight);
      if (!isSell) {
        pEntry.basis += basis;
      }
      pEntry.currentVal += isSell ? 0 : currentVal;

      const tKey = h.goldType || 'Other';
      if (!byType.has(tKey)) byType.set(tKey, { label: tKey, weight: 0, currentVal: 0 });
      const tEntry = byType.get(tKey);
      tEntry.weight = Math.max(0, tEntry.weight + sign * weight);
      tEntry.currentVal += isSell ? 0 : currentVal;

      if (h.profitLossPercentage !== null && (!bestPerformer || Number(h.profitLossPercentage) > Number(bestPerformer.profitLossPercentage))) {
        bestPerformer = h;
      }
      if (!largestHolding || weight > Number(largestHolding.purchaseWeightGrams || 0)) {
        largestHolding = h;
      }

      if (h.purchaseDate && basis > 0) {
        const ms = Date.parse(h.purchaseDate);
        if (Number.isFinite(ms) && ms <= nowMs) {
          const days = Math.max(1, (nowMs - ms) / 86400000);
          weightedDaysSum += days * basis;
          weightedBasisSum += basis;
        }
      }
    });

    const purityBreakdown = [...byPurity.values()].map((item) => {
      const avgBuyRate = item.weight > 0 && item.basis > 0 ? item.basis / item.weight : null;
      const spreadPerGram = avgBuyRate !== null && item.spotRate !== null ? item.spotRate - avgBuyRate : null;
      const spreadPct = spreadPerGram !== null && avgBuyRate > 0 ? (spreadPerGram / avgBuyRate) * 100 : null;
      return {
        ...item,
        avgBuyRate,
        spreadPerGram,
        spreadPct,
        chartValue: item.currentVal > 0 ? item.currentVal : item.weight,
        color: PURITY_COLORS[item.key] || PURITY_COLORS.Other,
      };
    });

    const typeBreakdown = [...byType.values()].sort((a, b) => b.weight - a.weight);
    const avgHoldingYears = weightedBasisSum > 0 ? weightedDaysSum / weightedBasisSum / 365.25 : null;
    let annualizedReturn = null;
    if (avgHoldingYears !== null && avgHoldingYears >= 0.08 && totals.profitLossPercentage !== null) {
      const totalMultiple = 1 + totals.profitLossPercentage / 100;
      if (totalMultiple > 0) {
        annualizedReturn = (Math.pow(totalMultiple, 1 / avgHoldingYears) - 1) * 100;
      }
    }

    return {
      purityBreakdown,
      typeBreakdown,
      bestPerformer,
      largestHolding,
      avgHoldingYears,
      annualizedReturn,
    };
  }, [valuedHoldings, rates, totals.profitLossPercentage]);

  const filterOptions = useMemo(() => {
    const purities = new Set();
    const types = new Set();
    valuedHoldings.forEach((h) => {
      if (h.purity) purities.add(h.purity);
      if (h.goldType) types.add(h.goldType);
    });
    return {
      purities: [...purities],
      types: [...types],
    };
  }, [valuedHoldings]);

  const filteredHoldings = useMemo(() => {
    const query = holdingsSearch.trim().toLocaleLowerCase('en-IN');
    const filtered = valuedHoldings.filter((holding) => {
      const side = String(holding.transactionType || 'BUY').toUpperCase();
      if (txnFilter !== 'all' && side !== txnFilter) return false;
      if (purityFilter !== 'all' && holding.purity !== purityFilter) return false;
      if (typeFilter !== 'all' && holding.goldType !== typeFilter) return false;
      if (!query) return true;
      return [
        holding.personName,
        holding.purchaseDate,
        holding.goldType,
        holding.itemDescription,
        holding.receiptNumber,
        holding.purity,
        side,
      ].some((value) => String(value ?? '').toLocaleLowerCase('en-IN').includes(query));
    });

    const sorted = [...filtered];
    sorted.sort((a, b) => {
      if (sortBy === 'date-asc') return String(a.purchaseDate || '').localeCompare(String(b.purchaseDate || ''));
      if (sortBy === 'value-desc') return (Number(b.currentValue) || 0) - (Number(a.currentValue) || 0);
      if (sortBy === 'weight-desc') return (Number(b.purchaseWeightGrams) || 0) - (Number(a.purchaseWeightGrams) || 0);
      if (sortBy === 'pnl-desc') return (Number(b.profitLossPercentage) || -Infinity) - (Number(a.profitLossPercentage) || -Infinity);
      return String(b.purchaseDate || '').localeCompare(String(a.purchaseDate || ''));
    });
    return sorted;
  }, [valuedHoldings, holdingsSearch, txnFilter, purityFilter, typeFilter, sortBy]);

  const priceCards = [
    ['24K', '24K · 999'],
    ['24K995', '24K · 99.5%'],
    ['22K', '22K'],
    ['18K', '18K'],
    ['14K', '14K'],
  ];

  return (
    <div
      className="gold-inventory"
      onDragOver={preventPageFileNavigation}
      onDrop={preventPageFileNavigation}
    >
      {/* Hero Banner */}
      <div className="gold-inventory-heading">
        <div>
          <span className="gold-section-kicker">YOUR PRECIOUS METALS PORTFOLIO</span>
          <h2 className="tool-title">Gold, clearly valued.</h2>
          <p className="tool-description">
            Track physical gold holdings, receipt costs, pure 24K equivalent weight, and live mark-to-market returns in one encrypted vault.
          </p>
        </div>
        <div className="gold-header-actions">
          <button
            className="gold-btn gold-hero-ghost"
            type="button"
            onClick={() => {
              document.querySelector('.gold-ai-studio')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
            }}
          >
            AI PDF Analyser &amp; Skills
          </button>
          <button
            className="gold-btn gold-hero-cta"
            type="button"
            onClick={() => {
              setManualEntryOpen(true);
              setTimeout(() => {
                document.querySelector('.gold-manual-entry-bottom')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
              }, 60);
            }}
            disabled={!userId}
          >
            Add a holding
          </button>
          <button
            className="gold-btn gold-hero-ghost"
            type="button"
            onClick={handleDetectFromMail}
            disabled={!userId || status.state === 'loading'}
          >
            Scan Mail &amp; SIPs
          </button>
          <button
            className="gold-btn gold-hero-ghost"
            type="button"
            onClick={handleExportExcel}
            disabled={valuedHoldings.length === 0}
          >
            Export Excel
          </button>
          <button
            className="gold-btn gold-hero-ghost"
            type="button"
            onClick={downloadTemplate}
            disabled={status.state === 'loading'}
          >
            Download Excel template
          </button>
        </div>
      </div>

      {status.state !== 'idle' && (
        <div
          className={`gold-inventory-status ${status.state}`}
          role={status.state === 'error' ? 'alert' : 'status'}
          style={{ marginTop: '0.75rem' }}
        >
          {status.message}
        </div>
      )}

      {/* Live Spot Rates */}
      <section className="gold-price-widget" aria-label="Today's gold rates">
        <div className="gold-price-widget-heading">
          <div>
            <span className="gold-section-kicker">MARKET RATES</span>
            <h2>Latest available gold rates</h2>
            <p>Indian rupees per gram, updated directly from the verified rate source.</p>
          </div>
          <button
            className="gold-btn gold-btn-gold"
            type="button"
            onClick={handlePriceUpdate}
            disabled={updatingRates || loadingRates}
          >
            {updatingRates ? 'Updating…' : 'Refresh rates'}
          </button>
        </div>

        <div className="gold-rate-cards">
          {priceCards.map(([key, label]) => (
            <div className="gold-rate-card" key={key}>
              <div className="gold-rate-card-top">
                <span>{label}</span>
                {key === '24K' && weeklySummary && (
                  <span className={`gold-trend-chip ${weeklySummary.change >= 0 ? 'up' : 'down'}`}>
                    {weeklySummary.change >= 0 ? '▲' : '▼'} {number(Math.abs(weeklySummary.change), 1)}% (7d)
                  </span>
                )}
              </div>
              <strong>{rates?.rates?.[key] !== undefined ? money(rates.rates[key]) : loadingRates ? 'Loading…' : '—'}</strong>
              <small>per gram</small>
            </div>
          ))}
        </div>

        <div className="gold-price-meta">
          <span><strong>Source updated:</strong> {formatDateTime(rates?.sourceUpdatedAt || rates?.fetchedAt)}</span>
          <span><strong>Last checked:</strong> {formatDateTime(rates?.lastCheckedAt || rates?.fetchedAt)}</span>
          {rates?.source && <a href={rates.source} target="_blank" rel="noreferrer">Rate source ↗</a>}
        </div>
        {((rates && isRateSnapshotStale(rates)) || priceNotice) && (
          <div className={`gold-price-notice ${priceNoticeType}`} role={priceNoticeType === 'error' ? 'alert' : 'status'}>
            {priceNotice || `Using the last available source quote from ${formatDateTime(rates?.sourceUpdatedAt)} for valuation until a newer quote is published.`}
          </div>
        )}
      </section>

      {!userId && (
        <div className="gold-inventory-notice error" role="alert">
          The signed-in account has no numeric user ID. Sign in with a registered account to import holdings.
        </div>
      )}

      {/* 5 Executive KPI Cards */}
      <div className="gold-summary-cards" aria-label="Gold inventory totals">
        <div className="gold-summary-card">
          <span>Net Gold Weight</span>
          <strong>{number(totals.netWeight, 4)} g</strong>
          <small>
            {totals.soldWeight > 0
              ? `Bought ${number(totals.boughtWeight, 3)}g − Sold ${number(totals.soldWeight, 3)}g`
              : `Pure 24K eq: ${number(totals.pure24kEquivalent, 3)} g · ${holdings.length} item${holdings.length === 1 ? '' : 's'}`}
          </small>
        </div>
        <div className="gold-summary-card">
          <span>{totals.sellProceeds > 0 ? 'Buy Basis · Sell Proceeds' : 'Gold-Only Basis'}</span>
          <strong>{totals.purchaseBasisComplete ? money(totals.purchase) : '—'}</strong>
          <small>
            {totals.sellProceeds > 0
              ? `Realized sell proceeds: ${money(totals.sellProceeds)}`
              : totals.purchaseBasisComplete
                ? 'Excludes making & GST'
                : 'Requires verified basis on all items'}
          </small>
        </div>
        <div className="gold-summary-card">
          <span>Current Melt Value</span>
          <strong>{totals.completeValuation ? money(totals.current) : '—'}</strong>
          <small>
            {totals.buyValued < totals.buyCount
              ? `${totals.buyValued} of ${totals.buyCount} held priced`
              : totals.soldWeight > 0
                ? 'Live melt value of held gold'
                : 'Live mark-to-market value'}
          </small>
        </div>
        <div className={`gold-summary-card ${totals.profitLoss !== null && totals.profitLoss >= 0 ? 'positive' : 'negative'}`}>
          <span>Gold-Only P&amp;L</span>
          <strong>
            {totals.completeFinancialSummary
              ? `${totals.profitLoss >= 0 ? '+' : ''}${money(totals.profitLoss)}`
              : '—'}
          </strong>
          <small>
            {totals.profitLossPercentage !== null
              ? `${totals.profitLossPercentage >= 0 ? '+' : ''}${number(totals.profitLossPercentage, 2)}% on gold basis`
              : 'Unavailable until all holdings priced'}
          </small>
        </div>
        <div className={`gold-summary-card ${totals.allInPnl !== null ? (totals.allInPnl >= 0 ? 'positive' : 'negative') : ''}`}>
          <span>All-In Outlay &amp; Overhead</span>
          <strong>{totals.allInOutlay !== null ? money(totals.allInOutlay) : '—'}</strong>
          <small>
            {totals.allInPnl !== null
              ? `All-in P&L: ${totals.allInPnl >= 0 ? '+' : ''}${money(totals.allInPnl)} (Making+GST: ${money(totals.overhead)})`
              : `Making + GST: ${money(totals.overhead)}`}
          </small>
        </div>
      </div>

      {/* Market Grid: Price History + Signal/Alert Side Stack */}
      <div className="gold-market-grid">
        <section className="gold-history-widget" aria-labelledby="gold-history-title">
          <div className="gold-history-heading">
            <div>
              <span className="gold-section-kicker">OBSERVED MARKET DATA</span>
              <h2 id="gold-history-title">Gold rate history</h2>
              <p>Verified snapshots recorded in IST. Missing intervals stay blank.</p>
            </div>
            <label className="gold-history-range">
              <span>Range</span>
              <select value={historyDays} onChange={(event) => setHistoryDays(Number(event.target.value))}>
                <option value={30}>30 days</option>
                <option value={90}>90 days</option>
                <option value={180}>180 days</option>
                <option value={365}>1 year</option>
              </select>
            </label>
          </div>
          <div className="gold-history-chart" aria-label="24 karat and 22 karat gold prices per gram">
            {historyState === 'loading' ? (
              <p className="gold-history-message">Loading recorded prices…</p>
            ) : historyState === 'error' ? (
              <p className="gold-history-message error" role="alert">{historyError}</p>
            ) : historyState === 'empty' ? (
              <p className="gold-history-message">No saved rate snapshots are available in this range yet.</p>
            ) : (
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={priceHistory.chartPoints} margin={{ top: 14, right: 16, left: 4, bottom: 4 }}>
                  <CartesianGrid stroke={chartPalette.grid} strokeDasharray="4 4" />
                  <XAxis
                    type="number"
                    dataKey="time"
                    scale="time"
                    domain={
                      priceHistory.points.length === 1
                        ? [priceHistory.points[0].time - 86400000, priceHistory.points[0].time + 86400000]
                        : ['dataMin', 'dataMax']
                    }
                    tickFormatter={(value) => {
                      const date = new Date(Number(value));
                      return Number.isFinite(date.getTime())
                        ? new Intl.DateTimeFormat('en-IN', { day: 'numeric', month: 'short', timeZone: 'Asia/Kolkata' }).format(date)
                        : value;
                    }}
                    minTickGap={24}
                    tick={{ fill: chartPalette.axis, fontSize: 11 }}
                    axisLine={{ stroke: chartPalette.axisLine }}
                    tickLine={false}
                  />
                  <YAxis
                    width={76}
                    domain={priceHistory.yDomain}
                    tickFormatter={(value) => `₹${number(value, 0)}`}
                    tick={{ fill: chartPalette.axis, fontSize: 11 }}
                    axisLine={false}
                    tickLine={false}
                  />
                  <Tooltip
                    contentStyle={{
                      backgroundColor: chartPalette.tooltipBg,
                      border: `1px solid ${chartPalette.tooltipBorder}`,
                      borderRadius: '10px',
                      color: chartPalette.tooltipText,
                      fontSize: '12px',
                    }}
                    itemStyle={{ color: chartPalette.tooltipText }}
                    labelFormatter={(value) => `Market time: ${formatDateTime(new Date(Number(value)).toISOString())}`}
                    formatter={(value, name) => [money(value), name === 'rate24K' ? '24K · 999' : '22K']}
                  />
                  <Line type="linear" dataKey="rate24K" name="rate24K" stroke={chartPalette.line24k} strokeWidth={2.5} dot={priceHistory.points.length === 1} activeDot={{ r: 4 }} connectNulls={false} />
                  <Line type="linear" dataKey="rate22K" name="rate22K" stroke={chartPalette.line22k} strokeWidth={2.5} dot={priceHistory.points.length === 1} activeDot={{ r: 4 }} connectNulls={false} />
                </LineChart>
              </ResponsiveContainer>
            )}
          </div>
          {historyState === 'ready' && (
            <div className="gold-history-footnote">
              {priceHistory.points.length} snapshot{priceHistory.points.length === 1 ? '' : 's'} · INR/g
              {priceHistory.gaps.length > 0 && ` · ${priceHistory.gaps.length} gap${priceHistory.gaps.length === 1 ? '' : 's'} > 3 days`}
            </div>
          )}
        </section>

        <div className="gold-side-stack">
          {analytics?.buyScore !== undefined && (
            <div className="gold-signal-card">
              <div className="gold-signal-main">
                <span className="gold-section-kicker">MARKET SIGNAL</span>
                <strong className={analytics.buyScore >= 55 ? 'gold-signal-buy' : analytics.sellScore >= 55 ? 'gold-signal-sell' : 'gold-signal-hold'}>
                  {analytics.buyScore >= analytics.sellScore ? analytics.buyLabel : analytics.sellLabel}
                </strong>
                <small>Buy {analytics.buyScore}/100 · Sell {analytics.sellScore}/100 · {analytics.marketSession}</small>
              </div>
              <div className="gold-signal-details">
                {analytics.nearestSupport != null && <span>Support ₹{number(analytics.nearestSupport, 0)}</span>}
                {analytics.nearestResistance != null && <span>Resistance ₹{number(analytics.nearestResistance, 0)}</span>}
                {analytics.ma7 != null && <span>MA7 ₹{number(analytics.ma7, 0)}</span>}
                {analytics.ma30 != null && <span>MA30 ₹{number(analytics.ma30, 0)}</span>}
              </div>
              {Array.isArray(analytics.contributions) && analytics.contributions.length > 0 && (
                <details className="gold-signal-why">
                  <summary>Why this signal?</summary>
                  <ul>
                    {analytics.contributions.map((item) => (
                      <li key={item.name}>
                        <strong>{item.name}</strong> — {item.rawValue} · {item.influence}
                        <em>{item.reason}</em>
                      </li>
                    ))}
                  </ul>
                </details>
              )}
              {analytics.note && <small className="gold-signal-note">{analytics.note}</small>}
            </div>
          )}

          {weeklySummary && (
            <section className="gold-signal-card" aria-label="Gold price weekly summary">
              <div className="gold-signal-main">
                <span className="gold-section-kicker">7-DAY SNAPSHOT · 24K</span>
                <strong className={weeklySummary.change >= 0 ? 'gold-signal-buy' : 'gold-signal-sell'}>
                  {weeklySummary.change >= 0 ? '▲' : '▼'} {number(Math.abs(weeklySummary.change), 2)}%
                </strong>
                <small>High {money(weeklySummary.high)} · Low {money(weeklySummary.low)}</small>
              </div>
              <div className="gold-signal-details">
                <span>Now {money(weeklySummary.current)}/g</span>
                {weeklySummary.bestBuyTime && <span>Low on {formatDateTime(weeklySummary.bestBuyTime)}</span>}
              </div>
            </section>
          )}

          <section className="gold-signal-card" aria-label="Gold price alert">
            <div className="gold-signal-main">
              <span className="gold-section-kicker">PRICE ALERT</span>
              <strong>{priceAlert ? `${priceAlert.purity} ${priceAlert.direction} ${money(priceAlert.target)}/g` : 'Target Rate Alert'}</strong>
              <small>Checks live rates whenever prices refresh.</small>
            </div>
            <form className="gold-alert-form" onSubmit={savePriceAlert}>
              <label>
                Purity
                <select value={alertForm.purity} onChange={(e) => setAlertForm((f) => ({ ...f, purity: e.target.value }))}>
                  <option value="24K">24K</option>
                  <option value="22K">22K</option>
                </select>
              </label>
              <label>
                Condition
                <select value={alertForm.direction} onChange={(e) => setAlertForm((f) => ({ ...f, direction: e.target.value }))}>
                  <option value="above">At or above</option>
                  <option value="below">At or below</option>
                </select>
              </label>
              <label>
                Target ₹/g
                <input
                  type="number"
                  min="1"
                  step="0.01"
                  inputMode="decimal"
                  placeholder="e.g. 7500"
                  value={alertForm.target}
                  onChange={(e) => setAlertForm((f) => ({ ...f, target: e.target.value }))}
                />
              </label>
              <div className="flex gap-2">
                <button type="submit" className="gold-btn gold-btn-gold flex-1">{priceAlert ? 'Update' : 'Set Alert'}</button>
                {priceAlert && (
                  <button type="button" className="gold-btn" onClick={clearPriceAlert}>Clear</button>
                )}
              </div>
            </form>
            {alertMessage && <p className="gold-alert-message" role="status">{alertMessage}</p>}
          </section>
        </div>
      </div>

      {/* Portfolio Intelligence & Analytics */}
      {holdings.length > 0 && (
        <section className="gold-insights-section" aria-label="Portfolio analytics and insights">
          <div className="gold-insights-header">
            <div>
              <span className="gold-section-kicker">PORTFOLIO INTELLIGENCE</span>
              <h2>Purity Composition, Average Cost &amp; Break-Even Insights</h2>
            </div>
            {totals.overheadPct !== null && (
              <span className="gold-holding-purity">
                Making + GST Overhead: {number(totals.overheadPct, 1)}% over gold basis
              </span>
            )}
          </div>

          <div className="gold-insights-grid">
            {/* Purity Donut */}
            <div className="gold-insight-card">
              <h3>Allocation by Purity</h3>
              <div style={{ width: '100%', height: 220 }}>
                <ResponsiveContainer width="100%" height="100%">
                  <PieChart>
                    <Pie
                      data={portfolioInsights.purityBreakdown}
                      dataKey="chartValue"
                      nameKey="label"
                      cx="50%"
                      cy="50%"
                      innerRadius={48}
                      outerRadius={78}
                      paddingAngle={2}
                    >
                      {portfolioInsights.purityBreakdown.map((entry) => (
                        <Cell key={entry.key} fill={entry.color} stroke={chartPalette.sliceStroke} strokeWidth={2} />
                      ))}
                    </Pie>
                    <Tooltip
                      contentStyle={{
                        backgroundColor: chartPalette.tooltipBg,
                        border: `1px solid ${chartPalette.tooltipBorder}`,
                        borderRadius: '10px',
                        color: chartPalette.tooltipText,
                        fontSize: '12px',
                      }}
                      itemStyle={{ color: chartPalette.tooltipText }}
                      formatter={(val, _name, props) => [
                        `${number(props.payload.weight, 3)} g${props.payload.currentVal > 0 ? ` · ${money(props.payload.currentVal)}` : ''}`,
                        props.payload.label,
                      ]}
                    />
                    <Legend
                      iconType="circle"
                      iconSize={8}
                      formatter={(value) => <span style={{ color: chartPalette.axis, fontSize: '11px', fontWeight: 600 }}>{value}</span>}
                    />
                  </PieChart>
                </ResponsiveContainer>
              </div>
            </div>

            {/* Weighted Avg Buy Rate vs Live Spot */}
            <div className="gold-insight-card">
              <h3>Avg Buy Rate vs Live Spot (₹/g)</h3>
              <div className="gold-rate-compare-list">
                {portfolioInsights.purityBreakdown.map((item) => (
                  <div key={item.key} className="gold-rate-compare-row">
                    <div className="gold-rate-compare-top">
                      <strong>{item.label} · {number(item.weight, 3)} g</strong>
                      {item.spreadPct !== null && (
                        <span className={item.spreadPct >= 0 ? 'gold-positive' : 'gold-negative'} style={{ fontWeight: 700 }}>
                          {item.spreadPct >= 0 ? '+' : ''}{number(item.spreadPct, 2)}% ({item.spreadPerGram >= 0 ? '+' : ''}{money(item.spreadPerGram)}/g)
                        </span>
                      )}
                    </div>
                    <div className="gold-rate-compare-sub">
                      <span>Avg buy: {item.avgBuyRate !== null ? `${money(item.avgBuyRate)}/g` : '—'}</span>
                      <span>Spot: {item.spotRate !== null ? `${money(item.spotRate)}/g` : 'Unavailable'}</span>
                    </div>
                  </div>
                ))}
              </div>
            </div>

            {/* Performance & Form Highlights */}
            <div className="gold-insight-card">
              <h3>Performance &amp; Composition</h3>
              <div className="gold-stat-rows">
                <div className="gold-stat-row">
                  <span>Top Performer</span>
                  <strong>
                    {portfolioInsights.bestPerformer
                      ? `${portfolioInsights.bestPerformer.itemDescription || portfolioInsights.bestPerformer.goldType || 'Holding'} (${portfolioInsights.bestPerformer.profitLossPercentage >= 0 ? '+' : ''}${number(portfolioInsights.bestPerformer.profitLossPercentage, 2)}%)`
                      : '—'}
                  </strong>
                  <small>
                    {portfolioInsights.bestPerformer?.profitLoss != null
                      ? `Gain: ${money(portfolioInsights.bestPerformer.profitLoss)}`
                      : 'Requires live valuation'}
                  </small>
                </div>

                <div className="gold-stat-row">
                  <span>Weighted Holding Tenure</span>
                  <strong>
                    {portfolioInsights.avgHoldingYears !== null ? `${number(portfolioInsights.avgHoldingYears, 2)} yrs` : '—'}
                  </strong>
                  <small>
                    {portfolioInsights.annualizedReturn !== null
                      ? `Implied annualized return: ${portfolioInsights.annualizedReturn >= 0 ? '+' : ''}${number(portfolioInsights.annualizedReturn, 2)}% p.a.`
                      : 'Holdings under 30 days or missing dates'}
                  </small>
                </div>

                <div className="gold-stat-row">
                  <span>Primary Gold Form</span>
                  <strong>
                    {portfolioInsights.typeBreakdown[0]
                      ? `${portfolioInsights.typeBreakdown[0].label} (${number(portfolioInsights.typeBreakdown[0].weight, 2)} g)`
                      : '—'}
                  </strong>
                  <small>
                    {portfolioInsights.typeBreakdown
                      .slice(0, 3)
                      .map((t) => `${t.label}: ${number(t.weight, 1)}g`)
                      .join(' · ')}
                  </small>
                </div>
              </div>
            </div>
          </div>
        </section>
      )}

      {/* Holdings Section */}
      {deleteNotice.message && (
        <div
          role={deleteNotice.type === 'error' ? 'alert' : 'status'}
          style={{
            marginBottom: '0.75rem',
            padding: '0.6rem 0.9rem',
            borderRadius: '0.65rem',
            fontSize: '0.82rem',
            border: `1px solid ${deleteNotice.type === 'error' ? 'var(--gold-negative)' : 'var(--gold-positive)'}`,
            background: deleteNotice.type === 'error' ? 'var(--gold-negative-bg)' : 'var(--gold-positive-bg)',
            color: deleteNotice.type === 'error' ? 'var(--gold-negative)' : 'var(--gold-positive)',
          }}
        >
          {deleteNotice.message}
        </div>
      )}
      <div className="gold-inventory-list-heading">
        <div>
          <h3>Saved holdings</h3>
          <p>{filteredHoldings.length} of {holdings.length} gold item{holdings.length === 1 ? '' : 's'} shown</p>
        </div>
        <div className="gold-holdings-actions">
          <label className="gold-holdings-search">
            <span className="sr-only">Search holdings</span>
            <input
              type="search"
              value={holdingsSearch}
              onChange={(event) => setHoldingsSearch(event.target.value)}
              placeholder="Search owner, item, or receipt…"
            />
          </label>
          <select className="gold-filter-select" value={txnFilter} onChange={(e) => setTxnFilter(e.target.value)} aria-label="Filter by buy or sell">
            <option value="all">All BUY / SELL</option>
            <option value="BUY">BUY only</option>
            <option value="SELL">SELL only</option>
          </select>
          <select className="gold-filter-select" value={purityFilter} onChange={(e) => setPurityFilter(e.target.value)} aria-label="Filter by purity">
            <option value="all">All purities</option>
            {filterOptions.purities.map((p) => (
              <option key={p} value={p}>{displayPurity(p)}</option>
            ))}
          </select>
          <select className="gold-filter-select" value={typeFilter} onChange={(e) => setTypeFilter(e.target.value)} aria-label="Filter by gold type">
            <option value="all">All forms</option>
            {filterOptions.types.map((t) => (
              <option key={t} value={t}>{t}</option>
            ))}
          </select>
          <select className="gold-filter-select" value={sortBy} onChange={(e) => setSortBy(e.target.value)} aria-label="Sort holdings">
            <option value="date-desc">Newest first</option>
            <option value="date-asc">Oldest first</option>
            <option value="value-desc">Highest value</option>
            <option value="weight-desc">Heaviest weight</option>
            <option value="pnl-desc">Highest P&amp;L %</option>
          </select>
          <button
            className="gold-btn gold-btn-gold"
            type="button"
            onClick={handleExportExcel}
            disabled={valuedHoldings.length === 0}
          >
            Export Excel
          </button>
          <button className="gold-btn" type="button" onClick={loadHoldings} disabled={loadingHoldings || !userId}>
            {loadingHoldings ? 'Refreshing…' : 'Refresh'}
          </button>
        </div>
      </div>

      {loadingHoldings && holdings.length === 0 ? (
        <p className="gold-inventory-empty">Loading holdings…</p>
      ) : holdings.length === 0 ? (
        <div className="gold-inventory-empty">
          <span className="gold-empty-mark" aria-hidden="true">Au</span>
          <div className="flex-1">
            <strong>Your gold portfolio starts here.</strong>
            <div>Import a reviewed workbook or record a purchase with its receipt details.</div>
          </div>
          <button
            className="gold-btn gold-btn-gold"
            type="button"
            onClick={() => {
              setManualEntryOpen(true);
              setTimeout(() => {
                document.querySelector('.gold-manual-entry-bottom')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
              }, 60);
            }}
            disabled={!userId}
          >
            Add your first holding
          </button>
        </div>
      ) : filteredHoldings.length === 0 ? (
        <p className="gold-inventory-empty">No holdings match the active search or filters.</p>
      ) : (
        <>
          <div className="gold-table-wrap gold-holdings-wrap gold-holdings-desktop">
            <table className="gold-table gold-holdings-table">
              <thead>
                <tr>
                  <th>Receipt date</th>
                  <th>Owner</th>
                  <th>Form</th>
                  <th>Item description</th>
                  <th>Gross wt.</th>
                  <th>Net wt.</th>
                  <th>Purity</th>
                  <th title="An asterisk marks a rate derived from gold-only basis divided by net weight.">Buy rate</th>
                  <th>Making</th>
                  <th>GST</th>
                  <th>Gold basis</th>
                  <th>Invoice total</th>
                  <th>Spot rate</th>
                  <th>Current value</th>
                  <th>Profit / loss</th>
                  <th>P&amp;L %</th>
                  <th>Bill details</th>
                </tr>
              </thead>
              <tbody>
                {filteredHoldings.map((holding) => {
                  const pnl = Number(holding.profitLoss);
                  const detailPairs = receiptDetailsFor(holding);
                  const groups = groupReceiptDetails(detailPairs);
                  return (
                    <React.Fragment key={holding.id}>
                      <tr>
                        <td>{holding.purchaseDate || '—'}</td>
                        <td>{holding.personName || '—'}</td>
                        <td>
                          <span className={`gold-txn-badge ${(holding.transactionType || 'BUY').toLowerCase()}`}>
                            {holding.transactionType || 'BUY'}
                          </span>{' '}
                          {holding.goldType || '—'}
                        </td>
                        <td className="gold-item-description">{holding.itemDescription || '—'}</td>
                        <td>{holding.grossWeightGrams != null ? `${number(holding.grossWeightGrams)} g` : '—'}</td>
                        <td><strong>{number(holding.purchaseWeightGrams)} g</strong></td>
                        <td><span className="gold-holding-purity">{displayPurity(holding.purity)}</span></td>
                        <td>
                          {holding.purchasePricePerGram != null
                            ? `${money(holding.purchasePricePerGram)}/g`
                            : holding.purchaseAmount != null && Number(holding.purchaseWeightGrams) > 0
                              ? `${money(Number(holding.purchaseAmount) / Number(holding.purchaseWeightGrams))}/g*`
                              : '—'}
                        </td>
                        <td>{money(holding.makingCharges)}</td>
                        <td>{money(holding.gstAmount)}</td>
                        <td>{money(holding.purchaseAmount)}</td>
                        <td>{money(holding.invoiceTotal)}</td>
                        <td>{ratesAvailable && holding.currentGoldRate != null ? `${money(holding.currentGoldRate)}/g` : '—'}</td>
                        <td><strong>{holding.transactionType === 'SELL' ? `SOLD · ${money(holding.purchaseAmount)}` : ratesAvailable ? money(holding.currentValue) : '—'}</strong></td>
                        <td className={ratesAvailable && pnl >= 0 ? 'gold-positive' : 'gold-negative'} style={{ fontWeight: 700 }}>
                          {ratesAvailable ? money(holding.profitLoss) : '—'}
                        </td>
                        <td className={ratesAvailable && Number(holding.profitLossPercentage) >= 0 ? 'gold-positive' : 'gold-negative'} style={{ fontWeight: 700 }}>
                          {ratesAvailable && holding.profitLossPercentage != null ? number(holding.profitLossPercentage, 2) + '%' : '—'}
                        </td>
                        <td>
                          <button
                            className="gold-detail-toggle"
                            type="button"
                            aria-expanded={Boolean(expandedReceipts[holding.id])}
                            onClick={() => setExpandedReceipts((current) => ({ ...current, [holding.id]: !current[holding.id] }))}
                          >
                            {expandedReceipts[holding.id] ? 'Hide details' : 'View receipt'}
                          </button>
                        </td>
                      </tr>
                      {expandedReceipts[holding.id] && (
                        <tr className="gold-receipt-expanded-row" key={`${holding.id}-receipt`}>
                          <td colSpan="17">
                            <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: '0.75rem', marginBottom: '0.75rem' }}>
                              <h4 style={{ margin: 0 }}>
                                {holding.receiptNumber ? `Receipt ${holding.receiptNumber}` : 'Receipt details'}
                                {holding.itemDescription ? ` · ${holding.itemDescription}` : ''}
                              </h4>
                              <div style={{ display: 'flex', alignItems: 'center', gap: '0.5rem' }}>
                                {confirmDeleteId === holding.id ? (
                                  <>
                                    <span style={{ fontSize: '0.8rem', color: 'var(--gold-negative)' }}>Delete this entry?</span>
                                    <button
                                      type="button"
                                      disabled={deletingId === holding.id}
                                      onClick={() => handleDeleteHolding(holding)}
                                      style={{
                                        background: 'var(--gold-negative)',
                                        color: '#fff',
                                        border: 'none',
                                        borderRadius: '0.5rem',
                                        padding: '0.35rem 0.75rem',
                                        fontSize: '0.78rem',
                                        fontWeight: 600,
                                        cursor: 'pointer',
                                      }}
                                    >
                                      {deletingId === holding.id ? 'Deleting…' : 'Confirm delete'}
                                    </button>
                                    <button
                                      type="button"
                                      disabled={deletingId === holding.id}
                                      onClick={() => setConfirmDeleteId(null)}
                                      className="gold-detail-toggle"
                                    >
                                      Cancel
                                    </button>
                                  </>
                                ) : (
                                  <button
                                    type="button"
                                    onClick={() => setConfirmDeleteId(holding.id)}
                                    style={{
                                      background: 'var(--gold-negative-bg)',
                                      color: 'var(--gold-negative)',
                                      border: '1px solid var(--gold-negative)',
                                      borderRadius: '0.5rem',
                                      padding: '0.35rem 0.75rem',
                                      fontSize: '0.78rem',
                                      fontWeight: 600,
                                      cursor: 'pointer',
                                    }}
                                  >
                                    Delete entry
                                  </button>
                                )}
                              </div>
                            </div>
                            {groups.length ? (
                              <div className="gold-receipt-groups">
                                {groups.map((group) => (
                                  <div className="gold-receipt-group-card" key={group.title}>
                                    <h5>{group.title}</h5>
                                    {group.items.map(([key, value]) => (
                                      <div className="gold-receipt-kv" key={key}>
                                        <span>{RECEIPT_LABELS[key] || key.split('.').pop().replace(/([A-Z])/g, ' $1').replace(/^./, (l) => l.toUpperCase())}</span>
                                        <strong>{displayReceiptValue(key, value)}</strong>
                                      </div>
                                    ))}
                                  </div>
                                ))}
                              </div>
                            ) : (
                              <p>No extra receipt fields were saved for this holding.</p>
                            )}
                          </td>
                        </tr>
                      )}
                    </React.Fragment>
                  );
                })}
              </tbody>
              <tfoot>
                <tr>
                  <th colSpan="4">Portfolio totals · invoice totals remain per-receipt</th>
                  <th>{number(totals.grossWeight)} g</th>
                  <th>{number(totals.netWeight)} g</th>
                  <th colSpan="2"></th>
                  <th>{money(totals.making)}</th>
                  <th>{money(totals.gst)}</th>
                  <th>{money(totals.purchase)}</th>
                  <th>—</th>
                  <th></th>
                  <th>{totals.completeValuation ? money(totals.current) : '—'}</th>
                  <th className={totals.profitLoss >= 0 ? 'gold-positive' : 'gold-negative'}>
                    {totals.completeFinancialSummary ? money(totals.profitLoss) : '—'}
                  </th>
                  <th>{totals.profitLossPercentage === null ? '—' : number(totals.profitLossPercentage, 2) + '%'}</th>
                  <th></th>
                </tr>
              </tfoot>
            </table>
          </div>

          <div className="gold-holding-cards" aria-label="Gold holdings">
            {filteredHoldings.map((holding) => {
              const pnl = Number(holding.profitLoss);
              const detailPairs = receiptDetailsFor(holding);
              return (
                <article className="gold-holding-card" key={holding.id}>
                  <header className="gold-holding-card-heading">
                    <div>
                      <strong>
                        <span className={`gold-txn-badge ${(holding.transactionType || 'BUY').toLowerCase()}`} style={{ marginRight: '0.4rem' }}>
                          {holding.transactionType || 'BUY'}
                        </span>
                        {holding.itemDescription || holding.goldType || 'Gold holding'}
                      </strong>
                      <span>{holding.personName || 'Owner not set'} · {holding.purchaseDate || 'Date not set'}</span>
                    </div>
                    <span className="gold-holding-purity">{displayPurity(holding.purity)}</span>
                  </header>
                  <div className="gold-holding-card-primary">
                    <div>
                      <span>Current value</span>
                      <strong>{ratesAvailable && holding.currentValue != null ? money(holding.currentValue) : '—'}</strong>
                    </div>
                    <div className={ratesAvailable && holding.profitLoss != null ? (pnl >= 0 ? 'gold-positive' : 'gold-negative') : ''}>
                      <span>Profit / loss</span>
                      <strong>
                        {ratesAvailable && holding.profitLoss != null ? money(holding.profitLoss) : '—'}
                        {ratesAvailable && holding.profitLossPercentage != null ? ` (${number(holding.profitLossPercentage, 1)}%)` : ''}
                      </strong>
                    </div>
                  </div>
                  <dl className="gold-holding-card-details">
                    <div><dt>Net weight</dt><dd>{number(holding.purchaseWeightGrams)} g</dd></div>
                    <div><dt>Gold-only basis</dt><dd>{money(holding.purchaseAmount)}</dd></div>
                    <div><dt>Making + GST</dt><dd>{money((Number(holding.makingCharges) || 0) + (Number(holding.gstAmount) || 0))}</dd></div>
                    <div><dt>Invoice total</dt><dd>{money(holding.invoiceTotal)}</dd></div>
                  </dl>
                  <button
                    className="gold-detail-toggle w-full"
                    type="button"
                    aria-expanded={Boolean(expandedReceipts[holding.id])}
                    onClick={() => setExpandedReceipts((current) => ({ ...current, [holding.id]: !current[holding.id] }))}
                  >
                    {expandedReceipts[holding.id] ? 'Hide receipt details' : 'View receipt details'}
                  </button>
                  {expandedReceipts[holding.id] && (
                    <section className="mt-3 pt-3" style={{ borderTop: '1px solid var(--gold-border)' }}>
                      <div style={{ display: 'flex', flexWrap: 'wrap', alignItems: 'center', justifyContent: 'space-between', gap: '0.5rem', marginBottom: '0.5rem' }}>
                        <h4 className="text-sm font-bold" style={{ margin: 0 }}>{holding.receiptNumber ? `Receipt ${holding.receiptNumber}` : 'Receipt details'}</h4>
                        {confirmDeleteId === holding.id ? (
                          <div style={{ display: 'flex', alignItems: 'center', gap: '0.4rem' }}>
                            <button
                              type="button"
                              disabled={deletingId === holding.id}
                              onClick={() => handleDeleteHolding(holding)}
                              style={{ background: 'var(--gold-negative)', color: '#fff', border: 'none', borderRadius: '0.45rem', padding: '0.28rem 0.65rem', fontSize: '0.75rem', fontWeight: 600 }}
                            >
                              {deletingId === holding.id ? 'Deleting…' : 'Confirm'}
                            </button>
                            <button type="button" onClick={() => setConfirmDeleteId(null)} className="gold-detail-toggle">Cancel</button>
                          </div>
                        ) : (
                          <button
                            type="button"
                            onClick={() => setConfirmDeleteId(holding.id)}
                            style={{ background: 'var(--gold-negative-bg)', color: 'var(--gold-negative)', border: '1px solid var(--gold-negative)', borderRadius: '0.45rem', padding: '0.28rem 0.65rem', fontSize: '0.75rem', fontWeight: 600 }}
                          >
                            Delete
                          </button>
                        )}
                      </div>
                      {detailPairs.length ? (
                        detailPairs.map(([key, value]) => (
                          <div className="gold-receipt-kv" key={key}>
                            <span>{RECEIPT_LABELS[key] || key.split('.').pop().replace(/([A-Z])/g, ' $1').replace(/^./, (l) => l.toUpperCase())}</span>
                            <strong>{displayReceiptValue(key, value)}</strong>
                          </div>
                        ))
                      ) : (
                        <p className="text-xs" style={{ color: 'var(--gold-muted)' }}>No extra receipt fields were saved.</p>
                      )}
                    </section>
                  )}
                </article>
              );
            })}
          </div>
        </>
      )}

      {/* AI PDF Analyser & Gemini/ChatGPT Skills */}
      <GoldAiStudio
        defaultOwnerName={user?.name || user?.fullName || user?.username || ''}
        userId={userId}
        onImportWorkbookFile={importWorkbookFile}
      />

      {/* Workbook Import */}
      <form
        className="gold-inventory-upload"
        onSubmit={handleImport}
        onDragOver={handleDropZoneDragOver}
        onDragEnter={handleDropZoneDragOver}
        onDragLeave={handleDropZoneDragLeave}
        onDrop={handleDropZoneDrop}
        style={dragActive ? { borderColor: 'var(--gold-accent)', background: 'var(--gold-accent-soft)' } : undefined}
      >
        <div className="gold-inventory-upload-copy">
          <span className="gold-section-kicker">ADD FROM A RECEIPT</span>
          <strong>Import your gold workbook</strong>
          <span>One reviewed row per gold item. Drop an .xlsx/.xls here or choose a file.</span>
        </div>
        {typeof window !== 'undefined' && typeof window.finvaultDesktop?.pickGoldExcel === 'function' ? (
          <button
            className="gold-file-select"
            type="button"
            onClick={handleDesktopPickExcel}
            disabled={!userId || status.state === 'loading'}
          >
            {file ? 'Choose another file' : 'Choose Excel file'}
          </button>
        ) : (
          <input
            id="gold-inventory-file"
            className="gold-native-file-picker"
            type="file"
            accept=".xlsx,.xls"
            aria-label="Choose Excel file"
            onChange={handleFileChange}
            disabled={!userId || status.state === 'loading'}
          />
        )}
        <span className={`gold-inventory-file-name ${file ? 'selected' : ''}`}>{file ? `${file.name} · ${(file.size / 1024).toFixed(1)} KB` : 'XLSX or XLS · up to 10 MB'}</span>
        <button className="gold-btn gold-btn-gold" type="submit" disabled={!userId || !file || status.state === 'loading'}>
          {status.state === 'loading' ? 'Validating…' : 'Validate & import'}
        </button>
      </form>

      {status.state !== 'idle' && (
        <div className={`gold-inventory-status ${status.state}`} role={status.state === 'error' ? 'alert' : 'status'}>
          {status.message}
        </div>
      )}

      {importResult?.rows?.length > 0 && (
        <div className="gold-import-results">
          <h3 className="mb-2 text-base font-bold">Import details</h3>
          <div className="gold-table-wrap">
            <table className="gold-table gold-import-table">
              <thead><tr><th>Excel row</th><th>Result</th><th>Details</th></tr></thead>
              <tbody>
                {importResult.rows.map((row) => (
                  <tr key={`${row.rowNumber}-${row.goldId ?? row.status}`}>
                    <td>{row.rowNumber}</td>
                    <td><span className={`gold-row-badge ${row.status}`}>{row.status}</span></td>
                    <td>{row.message || (row.goldId != null ? `${row.status === 'updated' ? 'Updated' : 'Saved'} holding #${row.goldId}` : row.status)}{row.details ? ` · ${row.details}` : ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      )}

      {/* Direct Entry & Gold Calculator */}
      <section className="gold-manual-entry gold-manual-entry-bottom" aria-label="Gold calculator and direct entry">
        <button
          className="gold-btn gold-manual-toggle"
          type="button"
          aria-expanded={manualEntryOpen}
          aria-controls="gold-manual-entry-content"
          onClick={() => setManualEntryOpen((open) => !open)}
        >
          {manualEntryOpen ? 'Close calculator and entry form' : 'Open gold calculator / add holding'}
        </button>
        <div id="gold-manual-entry-content" className="gold-manual-entry-content">
          {manualEntryOpen && (
            <>
              <div className="gold-manual-entry-heading">
                <span className="gold-section-kicker">DIRECT ENTRY</span>
                <h3 id="gold-manual-entry-title">Add gold without Excel</h3>
                <p>Enter net gold weight and either the historical gold rate or the gold-only amount. GST, making charges, stones, and invoice total stay separate.</p>
              </div>
              <form onSubmit={handleManualSave}>
                <div className="gold-manual-form-grid">
                  <label>Transaction type
                    <select value={manualForm.transactionType} onChange={(e) => updateManualField('transactionType', e.target.value)}>
                      <option value="BUY">BUY (Purchase)</option>
                      <option value="SELL">SELL (Redemption / Sale)</option>
                    </select>
                  </label>
                  <label>Holder name<input value={manualForm.personName} onChange={(e) => updateManualField('personName', e.target.value)} required maxLength="120" /></label>
                  <label>Purchase date<input type="date" value={manualForm.purchaseDate} max={indiaToday()} onChange={(e) => updateManualField('purchaseDate', e.target.value)} required /></label>
                  <label>Net gold weight (g)<input type="number" min="0.0001" step="0.0001" value={manualForm.netWeight} onChange={(e) => updateManualField('netWeight', e.target.value)} required /></label>
                  <label>Gross weight (g)<input type="number" min="0.0001" step="0.0001" value={manualForm.grossWeight} onChange={(e) => updateManualField('grossWeight', e.target.value)} placeholder="Optional" /></label>
                  <label>Purity
                    <select value={manualForm.purity} onChange={(e) => updateManualField('purity', e.target.value)} required>
                      <option value="">Select purity</option>
                      {priceCards.map(([key, label]) => <option key={key} value={key}>{label}</option>)}
                    </select>
                  </label>
                  <label>Gold type
                    <select value={manualForm.goldType} onChange={(e) => updateManualField('goldType', e.target.value)} required>
                      <option value="">Select gold type</option>
                      {['Vedhani', 'Jewellery', 'Coin', 'Bar', 'Other'].map((type) => <option key={type}>{type}</option>)}
                    </select>
                  </label>
                  <label>Item description<input value={manualForm.itemDescription} onChange={(e) => updateManualField('itemDescription', e.target.value)} maxLength="240" placeholder="Optional" /></label>
                  <label>Receipt / invoice number<input value={manualForm.receiptNumber} onChange={(e) => updateManualField('receiptNumber', e.target.value)} maxLength="100" placeholder="Optional, used for duplicate checks" /></label>
                  <label>Seller GSTIN<input value={manualForm.sellerGstin} onChange={(e) => updateManualField('sellerGstin', e.target.value)} maxLength="20" placeholder="Optional" /></label>
                  <label>HSN / SAC<input value={manualForm.hsnCode} onChange={(e) => updateManualField('hsnCode', e.target.value)} maxLength="30" placeholder="Optional" /></label>
                  <label>Tag / barcode<input value={manualForm.tagNumber} onChange={(e) => updateManualField('tagNumber', e.target.value)} maxLength="80" placeholder="Optional" /></label>
                  <label>Quantity / pieces<input type="number" min="1" step="1" value={manualForm.quantity} onChange={(e) => updateManualField('quantity', e.target.value)} placeholder="Optional" /></label>
                  <label>Payment method<input value={manualForm.paymentMethod} onChange={(e) => updateManualField('paymentMethod', e.target.value)} maxLength="120" placeholder="Optional" /></label>
                  <label>Historical basis input
                    <select value={manualForm.purchaseMode} onChange={(e) => updateManualField('purchaseMode', e.target.value)}>
                      <option value="rate">Historical gold rate per gram</option>
                      <option value="amount">Gold-only purchase amount</option>
                    </select>
                  </label>
                  {manualForm.purchaseMode === 'rate' ? (
                    <label>Historical gold rate (₹/g)<input type="number" min="0.01" step="0.01" value={manualForm.purchaseRate} onChange={(e) => updateManualField('purchaseRate', e.target.value)} required /></label>
                  ) : (
                    <label>Gold-only purchase amount (₹)<input type="number" min="0.01" step="0.01" value={manualForm.purchaseAmount} onChange={(e) => updateManualField('purchaseAmount', e.target.value)} required /></label>
                  )}
                  <label>Seller / location<input value={manualForm.purchaseLocation} onChange={(e) => updateManualField('purchaseLocation', e.target.value)} maxLength="240" placeholder="Optional" /></label>
                  <label>Making charges (₹)<input type="number" min="0" step="0.01" value={manualForm.makingCharges} onChange={(e) => updateManualField('makingCharges', e.target.value)} placeholder="Optional" /></label>
                  <label>Discount amount (₹)<input type="number" min="0" step="0.01" value={manualForm.discountAmount} onChange={(e) => updateManualField('discountAmount', e.target.value)} placeholder="Optional" /></label>
                  <label>Diamond / stone value (₹)<input type="number" min="0" step="0.01" value={manualForm.stoneValue} onChange={(e) => updateManualField('stoneValue', e.target.value)} placeholder="Optional; excluded from gold value" /></label>
                  <label>Other receipt charges (₹)<input type="number" min="0" step="0.01" value={manualForm.otherCharges} onChange={(e) => updateManualField('otherCharges', e.target.value)} placeholder="Optional" /></label>
                  <label>Taxable amount (₹)<input type="number" min="0" step="0.01" value={manualForm.taxableAmount} onChange={(e) => updateManualField('taxableAmount', e.target.value)} placeholder="Optional" /></label>
                  <label>CGST (₹)<input type="number" min="0" step="0.01" value={manualForm.cgstAmount} onChange={(e) => updateManualField('cgstAmount', e.target.value)} placeholder="Optional" /></label>
                  <label>SGST (₹)<input type="number" min="0" step="0.01" value={manualForm.sgstAmount} onChange={(e) => updateManualField('sgstAmount', e.target.value)} placeholder="Optional" /></label>
                  <label>IGST (₹)<input type="number" min="0" step="0.01" value={manualForm.igstAmount} onChange={(e) => updateManualField('igstAmount', e.target.value)} placeholder="Optional" /></label>
                  <label>
                    GST amount (₹)
                    <input type="number" min="0" step="0.01" value={manualForm.gstAmount} onChange={(e) => updateManualField('gstAmount', e.target.value)} placeholder="Blank calculates standard 3%" />
                    <small>When blank and no GST split is entered, calculates 3%. {manualGstPreview === null ? '' : 'To save: ' + money(manualGstPreview) + '.'}</small>
                  </label>
                  <label>Final invoice total (₹)<input type="number" min="0.01" step="0.01" value={manualForm.invoiceTotal} onChange={(e) => updateManualField('invoiceTotal', e.target.value)} placeholder="Optional" /></label>
                  <label>Advance paid (₹)<input type="number" min="0" step="0.01" value={manualForm.advancePaid} onChange={(e) => updateManualField('advancePaid', e.target.value)} placeholder="Optional" /></label>
                  <label>Old gold / exchange credit (₹)<input type="number" min="0" step="0.01" value={manualForm.exchangeCredit} onChange={(e) => updateManualField('exchangeCredit', e.target.value)} placeholder="Optional" /></label>
                  <label>Amount paid (₹)<input type="number" min="0" step="0.01" value={manualForm.amountPaid} onChange={(e) => updateManualField('amountPaid', e.target.value)} placeholder="Optional" /></label>
                  <label className="gold-manual-notes">Notes<textarea rows="2" value={manualForm.notes} onChange={(e) => updateManualField('notes', e.target.value)} maxLength="1000" placeholder="Optional bill notes or details to review" /></label>
                </div>
                <div className="gold-calculator-preview" aria-live="polite">
                  <div><span>Gold-only purchase basis</span><strong>{manualNumbers.basis === null ? 'Enter weight and basis' : money(manualNumbers.basis)}</strong></div>
                  <div><span>Exact {manualForm.purity || 'selected'} spot rate</span><strong>{manualNumbers.currentRate === null ? (loadingRates ? 'Loading…' : 'Unavailable') : money(manualNumbers.currentRate) + '/g'}</strong></div>
                  <div><span>Current gold value</span><strong>{manualNumbers.currentValue === null ? '—' : money(manualNumbers.currentValue)}</strong></div>
                  <div className={manualNumbers.profitLoss !== null && manualNumbers.profitLoss >= 0 ? 'positive' : 'negative'}><span>Profit / loss</span><strong>{manualNumbers.profitLoss === null ? '—' : money(manualNumbers.profitLoss)}</strong></div>
                  <div className={manualNumbers.profitLossPercentage !== null && manualNumbers.profitLossPercentage >= 0 ? 'positive' : 'negative'}><span>Profit / loss %</span><strong>{manualNumbers.profitLossPercentage === null ? '—' : number(manualNumbers.profitLossPercentage, 2) + '%'}</strong></div>
                </div>
                <p className="gold-manual-calculator-note">Valuation uses net gold weight × exact source rate for the selected purity, excluding jewellery type, stones, GST, and making charges.</p>
                <div className="gold-manual-submit-row">
                  <button className="gold-btn gold-btn-gold" type="submit" disabled={!userId || manualSaving}>{manualSaving ? 'Saving…' : 'Add gold holding'}</button>
                  {manualStatus.state !== 'idle' && <div className={`gold-inventory-status ${manualStatus.state}`} role={manualStatus.state === 'error' ? 'alert' : 'status'}>{manualStatus.message}</div>}
                </div>
              </form>
            </>
          )}
        </div>
      </section>
    </div>
  );
}

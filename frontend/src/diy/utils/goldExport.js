import * as XLSX from 'xlsx';

// Client-side Excel exporter producing round-trip import-compatible columns
// (matching GoldExcelService / goldImport.js) plus live valuation and a Summary
// sheet. Safe for E2E encrypted vaults because plaintext never leaves the browser.

const HEADERS = [
  'Person Name',
  'Purchase Date (YYYY-MM-DD)',
  'Weight (g)',
  'Price per gram (INR)',
  'Purchase Amount (INR)',
  'Purchase Location',
  'Purity',
  'Notes',
  'Gold Type',
  'Item Description',
  'Receipt Number',
  'Seller GSTIN',
  'Gross Weight (g)',
  'Making Charges (INR)',
  'GST Amount (INR)',
  'Invoice Total (INR)',
  'Source Page',
  'Source Line',
  'Discount Amount (INR)',
  'Taxable Amount (INR)',
  'CGST Amount (INR)',
  'SGST Amount (INR)',
  'IGST Amount (INR)',
  'Other Charges (INR)',
  'Amount Paid (INR)',
  'Exchange Credit (INR)',
  'HSN/SAC',
  'Quantity',
  'Purity as Printed',
  'Payment Method',
  'Seller Address',
  'Customer Details',
  'Receipt Details JSON',
  'Transaction Type',
  'Current Gold Rate (INR/g)',
  'Current Melt Value (INR)',
  'Gold-Only P&L (INR)',
  'Gold-Only P&L (%)',
  'Valuation Status',
];

function parseDetails(holding) {
  if (!holding?.receiptDetailsJson) return {};
  try {
    const parsed = JSON.parse(holding.receiptDetailsJson);
    return parsed && typeof parsed === 'object' ? parsed : {};
  } catch {
    return {};
  }
}

function numOrBlank(value) {
  if (value === null || value === undefined || value === '') return '';
  const n = Number(value);
  return Number.isFinite(n) ? n : '';
}

function intOrBlank(value) {
  if (value === null || value === undefined || value === '') return '';
  const n = Number(value);
  return Number.isInteger(n) ? n : '';
}

function safeText(value, allowRawJson = false) {
  if (value === null || value === undefined) return '';
  const text = String(value);
  if (allowRawJson || !text) return text;
  return /^[=+\-@\t\r]/.test(text) ? `'${text}` : text;
}

function pickDetail(details, keys) {
  for (const key of keys) {
    if (details[key] !== undefined && details[key] !== null && details[key] !== '') {
      return details[key];
    }
  }
  return '';
}

function holdingToRow(holding) {
  const d = parseDetails(holding);
  const txnType = String(holding?.transactionType || 'BUY').toUpperCase() === 'SELL' ? 'SELL' : 'BUY';
  const status = holding?.valuationError
    ? holding.valuationError
    : txnType === 'SELL'
      ? 'Realized SELL'
      : holding?.currentValue != null
        ? 'Valued (Live)'
        : 'Unpriced';

  return [
    safeText(holding?.personName),
    safeText(holding?.purchaseDate ? String(holding.purchaseDate).slice(0, 10) : ''),
    numOrBlank(holding?.purchaseWeightGrams),
    numOrBlank(holding?.purchasePricePerGram),
    numOrBlank(holding?.purchaseAmount),
    safeText(holding?.purchaseLocation || pickDetail(d, ['sellerName'])),
    safeText(holding?.purity),
    safeText(holding?.notes || pickDetail(d, ['notes'])),
    safeText(holding?.goldType || pickDetail(d, ['goldType'])),
    safeText(holding?.itemDescription || pickDetail(d, ['itemDescription'])),
    safeText(holding?.receiptNumber || pickDetail(d, ['receiptNumber'])),
    safeText(holding?.sellerGstin || pickDetail(d, ['sellerGstin'])),
    numOrBlank(holding?.grossWeightGrams ?? pickDetail(d, ['grossWeightGrams'])),
    numOrBlank(holding?.makingCharges ?? pickDetail(d, ['makingChargesInr'])),
    numOrBlank(holding?.gstAmount ?? pickDetail(d, ['gstAmountInr'])),
    numOrBlank(holding?.invoiceTotal ?? pickDetail(d, ['invoiceTotalInr'])),
    intOrBlank(holding?.sourcePageNumber ?? pickDetail(d, ['sourcePageNumber'])),
    intOrBlank(holding?.sourceLineNumber ?? pickDetail(d, ['sourceLineNumber'])),
    numOrBlank(pickDetail(d, ['discountAmountInr'])),
    numOrBlank(pickDetail(d, ['taxableAmountInr'])),
    numOrBlank(pickDetail(d, ['cgstAmountInr'])),
    numOrBlank(pickDetail(d, ['sgstAmountInr'])),
    numOrBlank(pickDetail(d, ['igstAmountInr'])),
    numOrBlank(pickDetail(d, ['otherChargesInr'])),
    numOrBlank(pickDetail(d, ['amountPaidInr'])),
    numOrBlank(pickDetail(d, ['exchangeCreditInr'])),
    safeText(pickDetail(d, ['hsnCode', 'hsn'])),
    intOrBlank(pickDetail(d, ['quantity'])),
    safeText(pickDetail(d, ['purityAsPrinted'])),
    safeText(pickDetail(d, ['paymentMethod'])),
    safeText(pickDetail(d, ['sellerAddress'])),
    safeText(pickDetail(d, ['customerDetails', 'buyerName'])),
    safeText(holding?.receiptDetailsJson || '', true),
    txnType,
    numOrBlank(holding?.currentGoldRate),
    numOrBlank(holding?.currentValue),
    numOrBlank(holding?.profitLoss),
    numOrBlank(holding?.profitLossPercentage),
    safeText(status),
  ];
}

function fitWidths(rows, min = 12, max = 42) {
  const colCount = rows.reduce((m, r) => Math.max(m, r.length), 0);
  const cols = [];
  for (let c = 0; c < colCount; c += 1) {
    let best = min;
    for (let r = 0; r < rows.length; r += 1) {
      const val = rows[r]?.[c];
      if (val === null || val === undefined || val === '') continue;
      best = Math.max(best, Math.min(max, String(val).length + 3));
    }
    cols.push({ wch: best });
  }
  return cols;
}

export function exportGoldInventoryExcel({
  holdings = [],
  totals = {},
  rates = null,
  filenamePrefix = 'gold_inventory',
}) {
  const wb = XLSX.utils.book_new();
  const dataRows = holdings.map(holdingToRow);
  const sheetRows = [HEADERS, ...dataRows];
  const holdingsSheet = XLSX.utils.aoa_to_sheet(sheetRows);
  holdingsSheet['!cols'] = fitWidths(sheetRows);
  if (sheetRows.length > 0) {
    holdingsSheet['!autofilter'] = {
      ref: XLSX.utils.encode_range({ s: { r: 0, c: 0 }, e: { r: sheetRows.length - 1, c: HEADERS.length - 1 } }),
    };
  }
  XLSX.utils.book_append_sheet(wb, holdingsSheet, 'Gold Holdings');

  const today = new Date().toISOString().slice(0, 10);
  const buyCount = holdings.filter((h) => String(h?.transactionType || 'BUY').toUpperCase() !== 'SELL').length;
  const sellCount = holdings.length - buyCount;

  const summaryRows = [
    ['Metric', 'Value', 'Notes'],
    ['Export Date', today, 'Generated locally from Gold Inventory'],
    ['Rate Source Updated At', safeText(rates?.sourceUpdatedAt || rates?.fetchedAt || ''), safeText(rates?.source || '')],
    ['Total Entries', holdings.length, `${buyCount} BUY · ${sellCount} SELL`],
    ['Net Gold Weight (g)', numOrBlank(totals?.netWeight), 'Bought weight minus sold weight'],
    ['Bought Weight (g)', numOrBlank(totals?.boughtWeight), 'Sum of BUY net weights'],
    ['Sold Weight (g)', numOrBlank(totals?.soldWeight), 'Sum of SELL net weights'],
    ['Pure 24K Equivalent (g)', numOrBlank(totals?.pure24kEquivalent), 'Purity-adjusted net grams'],
    ['Gold-Only Buy Basis (INR)', totals?.purchaseBasisComplete ? numOrBlank(totals?.purchase) : '', 'Excludes making & GST'],
    ['Realized Sell Proceeds (INR)', numOrBlank(totals?.sellProceeds), 'Total across all SELL rows'],
    ['Matched Sell Proceeds (INR)', numOrBlank(totals?.matchedSellProceeds), 'Only purities with BUY history'],
    ['Current Melt Value (INR)', totals?.completeValuation ? numOrBlank(totals?.current) : '', 'Live melt value of held gold'],
    ['Gold-Only P&L (INR)', totals?.completeFinancialSummary ? numOrBlank(totals?.profitLoss) : '', 'Current + matched sells - buy basis'],
    ['Gold-Only P&L (%)', totals?.profitLossPercentage != null ? numOrBlank(totals?.profitLossPercentage) : '', 'Percentage on gold-only buy basis'],
    ['Making Charges (INR)', numOrBlank(totals?.making), 'Sum of BUY making charges'],
    ['GST (INR)', totals?.gst != null ? numOrBlank(totals?.gst) : '', 'BUY receipts GST (all-SELL skipped)'],
    ['All-In Outlay (INR)', totals?.allInOutlay != null ? numOrBlank(totals?.allInOutlay) : '', 'Buy basis + making + GST'],
    ['All-In P&L (INR)', totals?.allInPnl != null ? numOrBlank(totals?.allInPnl) : '', 'Current + matched sells - all-in outlay'],
    ['', '', ''],
    ['Purity', 'Live Spot Rate (INR/g)', 'Source'],
  ];

  const rateMap = rates?.rates && typeof rates.rates === 'object' ? rates.rates : {};
  ['24K', '24K995', '22K', '18K', '14K', '10K', '9K'].forEach((purity) => {
    const r = Number(rateMap[purity]);
    if (Number.isFinite(r) && r > 0) {
      summaryRows.push([purity, r, safeText(rates?.source || 'Verified snapshot')]);
    }
  });

  const summarySheet = XLSX.utils.aoa_to_sheet(summaryRows);
  summarySheet['!cols'] = fitWidths(summaryRows, 16, 48);
  XLSX.utils.book_append_sheet(wb, summarySheet, 'Summary');

  const filename = `${filenamePrefix}_${today}.xlsx`;
  XLSX.writeFile(wb, filename);
  return filename;
}

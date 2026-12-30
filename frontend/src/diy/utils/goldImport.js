import * as XLSX from 'xlsx';

// Client-side port of the server gold workbook parser (GoldExcelService /
// GoldService.importExcel) so receipt workbooks never leave the device
// unencrypted. Produces the same holding shape the tracker stores.

export const MAX_IMPORT_ROWS = 5000;

const VALID_PURITIES = new Set(['24K', '24K995', '22K', '21K', '20K', '18K', '16K', '14K', '10K', '9K']);
const KARAT_PATTERN = /(?<!\d)(24|22|21|20|18|16|14|10|9)(?:K)?(?!\d)/;
const SUPPORTED_BASIS_SOURCES = new Set(['printedGoldValueInr', 'printedGoldPriceInr', 'printedSaleValueInr', 'printedAmountB', 'verifiedRateTimesNetWeight']);
const PLACEHOLDERS = new Set(['-', 'n/a', 'na', 'unknown', 'not provided', 'not available']);

const HEADER_MAP = {
  personname: 'personName', name: 'personName', owner: 'personName',
  transactiontype: 'transactionType', txntype: 'transactionType', txtype: 'transactionType', side: 'transactionType', buysell: 'transactionType',
  purchasedate: 'purchaseDate', date: 'purchaseDate', purchasedateyyyymmdd: 'purchaseDate', transactiondate: 'purchaseDate', txndate: 'purchaseDate', saledate: 'purchaseDate', selldate: 'purchaseDate',
  weight: 'weight', weightg: 'weight', weightgrams: 'weight', purchaseweightgrams: 'weight', netweight: 'weight', netweightg: 'weight', netweightgrams: 'weight', netgoldweight: 'weight', netgoldweightg: 'weight', netgoldweightgrams: 'weight',
  pricepergram: 'pricePerGram', pricepergraminr: 'pricePerGram', ratepergram: 'pricePerGram', purchasepricepergram: 'pricePerGram', salepricepergram: 'pricePerGram', sellratepergram: 'pricePerGram',
  purchaseamount: 'purchaseAmount', purchaseamountinr: 'purchaseAmount', totalpurchaseamount: 'purchaseAmount', saleamount: 'purchaseAmount', saleamountinr: 'purchaseAmount', sellamount: 'purchaseAmount', saleproceeds: 'purchaseAmount', salevalue: 'purchaseAmount', salevalueinr: 'purchaseAmount',
  purchaselocation: 'purchaseLocation', location: 'purchaseLocation', jeweller: 'purchaseLocation', jeweler: 'purchaseLocation', vendor: 'purchaseLocation',
  purity: 'purity', goldpurity: 'purity',
  notes: 'notes', note: 'notes', comments: 'notes',
  goldtype: 'goldType', type: 'goldType',
  itemdescription: 'itemDescription', particulars: 'itemDescription', item: 'itemDescription',
  receiptnumber: 'receiptNumber', invoicenumber: 'receiptNumber', invoiceno: 'receiptNumber', docno: 'receiptNumber', billno: 'receiptNumber',
  sellergstin: 'sellerGstin', supplergstin: 'sellerGstin', gstin: 'sellerGstin',
  grossweight: 'grossWeight', grossweightg: 'grossWeight', grossweightgrams: 'grossWeight',
  makingcharges: 'makingCharges', makingchargesinr: 'makingCharges', makingcharge: 'makingCharges',
  gstamount: 'gstAmount', gstamountinr: 'gstAmount', totalgst: 'gstAmount',
  invoicetotal: 'invoiceTotal', invoicetotalinr: 'invoiceTotal', billtotal: 'invoiceTotal', finalamount: 'invoiceTotal', billamount: 'invoiceTotal',
  sourcepage: 'sourcePage', sourcepagenumber: 'sourcePage', pdfpage: 'sourcePage', page: 'sourcePage',
  sourceline: 'sourceLine', sourcelinenumber: 'sourceLine', itemlinenumber: 'sourceLine', lineno: 'sourceLine',
  discountamount: 'discountAmount', discountamountinr: 'discountAmount', discount: 'discountAmount',
  taxableamount: 'taxableAmount', taxableamountinr: 'taxableAmount', taxablevalue: 'taxableAmount',
  cgstamount: 'cgstAmount', cgstamountinr: 'cgstAmount', cgst: 'cgstAmount',
  sgstamount: 'sgstAmount', sgstamountinr: 'sgstAmount', sgst: 'sgstAmount',
  igstamount: 'igstAmount', igstamountinr: 'igstAmount', igst: 'igstAmount',
  othercharges: 'otherCharges', otherchargesinr: 'otherCharges', othercharge: 'otherCharges',
  amountpaid: 'amountPaid', amountpaidinr: 'amountPaid', paidamount: 'amountPaid', netpayable: 'amountPaid',
  exchangecredit: 'exchangeCredit', exchangecreditinr: 'exchangeCredit', oldgoldcredit: 'exchangeCredit', oldexamount: 'exchangeCredit',
  hsn: 'hsn', hsncode: 'hsn', hsnsac: 'hsn', sac: 'hsn',
  quantity: 'quantity', qty: 'quantity', pcs: 'quantity', pieces: 'quantity',
  purityasprinted: 'purityAsPrinted', originalpurity: 'purityAsPrinted', puritymark: 'purityAsPrinted', fineness: 'purityAsPrinted',
  paymentmethod: 'paymentMethod', paymentmode: 'paymentMethod',
  selleraddress: 'sellerAddress', supplieraddress: 'sellerAddress', vendoraddress: 'sellerAddress',
  customerdetails: 'customerDetails', buyer: 'customerDetails', buyername: 'customerDetails', customername: 'customerDetails', buyeraddress: 'customerDetails',
  receiptdetailsjson: 'receiptDetailsJson', detailsjson: 'receiptDetailsJson', receiptjson: 'receiptDetailsJson'
};

const rowError = (rowNumber, message) => new Error(`Row ${rowNumber}: ${message}`);

const normalizeHeader = (header) => (header == null ? '' : String(header).toLowerCase().replace(/[^a-z0-9]/g, ''));

function parseDecimal(raw, rowNumber, label) {
  const value = optionalDecimal(raw, rowNumber, label);
  if (value === null) throw rowError(rowNumber, `${label} is required.`);
  return value;
}

function optionalDecimal(raw, rowNumber, label) {
  if (raw === null || raw === undefined || String(raw).trim() === '') return null;
  const cleaned = String(raw).trim().replace(/INR/ig, '').replace(/₹/g, '').replace(/,/g, '').replace(/\s+/g, '');
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(cleaned)) throw rowError(rowNumber, `${label} is not a valid number.`);
  const value = Number(cleaned);
  if (!Number.isFinite(value)) throw rowError(rowNumber, `${label} is not a valid number.`);
  return value;
}

function optionalInteger(raw, rowNumber, label) {
  if (raw === null || raw === undefined || String(raw).trim() === '') return null;
  const value = Number(String(raw).trim());
  if (!Number.isInteger(value)) throw rowError(rowNumber, `${label} must be a whole number.`);
  return value;
}

function validateScale(value, maxScale, rowNumber, label) {
  if (value === null || value === undefined) return;
  const factor = 10 ** maxScale;
  if (Math.abs(value * factor - Math.round(value * factor)) < 1e-6) return;
  const decimals = (String(value).split('.')[1] || '').replace(/0+$/, '').length;
  if (decimals > maxScale) throw rowError(rowNumber, `${label} supports at most ${maxScale} decimal places.`);
}

function normalizePurity(raw) {
  let normalized = raw == null ? '' : String(raw).toUpperCase().replace(/KARATS/g, 'K').replace(/KARAT/g, 'K').replace(/KT/g, 'K');
  normalized = normalized.replace(/\s+/g, '');
  if (normalized.includes('995')) return '24K995';
  const karat = KARAT_PATTERN.exec(normalized);
  if (karat) return `${karat[1]}K`;
  const fineness = normalized.replace(/[^0-9]/g, '');
  return {
    '999': '24K', '9999': '24K', '9950': '24K995', '916': '22K', '917': '22K',
    '875': '21K', '833': '20K', '750': '18K', '667': '16K', '585': '14K', '583': '14K', '417': '10K'
  }[fineness] || '';
}

const EXCEL_EPOCH_MS = Date.UTC(1899, 11, 30);
const DAY_MS = 86400000;

function excelSerialToDate(serial) {
  const ms = EXCEL_EPOCH_MS + Math.round(serial * DAY_MS);
  return new Date(ms).toISOString().slice(0, 10);
}

const DATE_TEXT_FORMATS = [
  /^(\d{4})-(\d{2})-(\d{2})$/,
  /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/,
  /^(\d{1,2})-(\d{1,2})-(\d{4})$/,
  /^(\d{1,2})-([A-Za-z]{3})-(\d{4})$/,
  /^(\d{1,2}) ([A-Za-z]{3}) (\d{4})$/,
  /^([A-Za-z]{3}) (\d{1,2}), (\d{4})$/
];
const MONTHS = { jan: 1, feb: 2, mar: 3, apr: 4, may: 5, jun: 6, jul: 7, aug: 8, sep: 9, oct: 10, nov: 11, dec: 12 };

function localTodayIso() {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Kolkata',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date());
  const part = (type) => parts.find((item) => item.type === type)?.value;
  return `${part('year')}-${part('month')}-${part('day')}`;
}

function normalizeTwoDigitYear(yy) {
  const n = Number(yy);
  return String(n >= 70 ? 1900 + n : 2000 + n);
}

function parseDateValue(raw) {
  if (raw === null || raw === undefined || raw === '') throw rowError(0, 'Purchase Date is required.');
  if (typeof raw === 'number' && Number.isFinite(raw) && raw >= 1) {
    return excelSerialToDate(raw);
  }
  const text = String(raw).trim().replace(/^'/, '').trim();
  const iso = /^(\d{4})[-\/](\d{1,2})[-\/](\d{1,2})(?:[T\s].*)?$/.exec(text);
  if (iso) return `${iso[1]}-${iso[2].padStart(2, '0')}-${iso[3].padStart(2, '0')}`;
  const dmy = /^(\d{1,2})[\/\-.](\d{1,2})[\/\-.](\d{4})$/.exec(text);
  if (dmy) return `${dmy[3]}-${dmy[2].padStart(2, '0')}-${dmy[1].padStart(2, '0')}`;
  const dmy2 = /^(\d{1,2})[\/\-.](\d{1,2})[\/\-.](\d{2})$/.exec(text);
  if (dmy2) return `${normalizeTwoDigitYear(dmy2[3])}-${dmy2[2].padStart(2, '0')}-${dmy2[1].padStart(2, '0')}`;
  const dMon = /^(\d{1,2})[-\s]([A-Za-z]{3})[-\s](\d{4})$/.exec(text);
  if (dMon && MONTHS[dMon[2].toLowerCase()]) return `${dMon[3]}-${String(MONTHS[dMon[2].toLowerCase()]).padStart(2, '0')}-${dMon[1].padStart(2, '0')}`;
  const dMon2 = /^(\d{1,2})[-\s]([A-Za-z]{3})[-\s](\d{2})$/.exec(text);
  if (dMon2 && MONTHS[dMon2[2].toLowerCase()]) return `${normalizeTwoDigitYear(dMon2[3])}-${String(MONTHS[dMon2[2].toLowerCase()]).padStart(2, '0')}-${dMon2[1].padStart(2, '0')}`;
  const monD = /^([A-Za-z]{3}) (\d{1,2}), (\d{4})$/.exec(text);
  if (monD && MONTHS[monD[1].toLowerCase()]) return `${monD[3]}-${String(MONTHS[monD[1].toLowerCase()]).padStart(2, '0')}-${monD[2].padStart(2, '0')}`;
  throw new Error('bad-date');
}

function isPlaceholder(value) {
  return PLACEHOLDERS.has(String(value).trim().toLowerCase());
}

function optionalText(raw, rowNumber, label, maxLength) {
  const value = raw === null || raw === undefined ? '' : String(raw).trim();
  if (value.length > maxLength) throw rowError(rowNumber, `${label} must be ${maxLength} characters or fewer.`);
  return value === '' ? null : value;
}

function addTextDetail(details, name, value) {
  if (value !== null && value !== undefined && String(value).trim() !== '') details[name] = value;
}

function addNumberDetail(details, name, value) {
  if (value !== null && value !== undefined) details[name] = value;
}

function collapseEquivalentJsonField(details, duplicateKey, preferredKey) {
  if (!(duplicateKey in details)) return;
  if (!(preferredKey in details)) {
    details[preferredKey] = details[duplicateKey];
    delete details[duplicateKey];
    return;
  }
  if (JSON.stringify(details[duplicateKey]) === JSON.stringify(details[preferredKey])) delete details[duplicateKey];
}

function jsonString(details, key) {
  const value = details[key];
  return typeof value === 'string' ? value.trim() : '';
}

function isJsonTrue(details, key) {
  return details[key] === true;
}

function validateReceiptArithmeticAudit(details, rowNumber) {
  if (!isJsonTrue(details, 'sourceVisualReviewed')) {
    throw rowError(rowNumber, 'Visually review the source receipt and set sourceVisualReviewed=true before importing a gold-only purchase basis.');
  }
  if (!isJsonTrue(details, 'receiptArithmeticReviewed')) {
    throw rowError(rowNumber, 'Review the receipt arithmetic and set receiptArithmeticReviewed=true before importing a gold-only purchase basis.');
  }
  const status = jsonString(details, 'receiptArithmeticStatus');
  if (!['reconciled', 'variance-recorded'].includes(status)) {
    throw rowError(rowNumber, 'receiptArithmeticStatus must be reconciled or variance-recorded.');
  }
  if (status === 'variance-recorded' && jsonString(details, 'receiptArithmeticNote') === '') {
    throw rowError(rowNumber, 'A receiptArithmeticNote is required when receiptArithmeticStatus is variance-recorded.');
  }
  const hasComponents = 'listedProductComponentsTotalInr' in details;
  const hasTaxable = 'printedTaxableAmountInr' in details;
  const hasDifference = 'componentReconciliationDifferenceInr' in details;
  if (hasComponents || hasTaxable || hasDifference) {
    if (!(hasComponents && hasTaxable && hasDifference)) {
      throw rowError(rowNumber, 'Receipt component reconciliation fields must include components total, taxable amount, and difference together.');
    }
    if (Math.abs(details.listedProductComponentsTotalInr - details.printedTaxableAmountInr - details.componentReconciliationDifferenceInr) > 0.01) {
      throw rowError(rowNumber, 'componentReconciliationDifferenceInr does not match the printed component and taxable totals.');
    }
  }
}

function validateGoldOnlyPurchaseBasis(details, amount, sheetRate, netWeight, rowNumber) {
  if (amount === null || amount === undefined) return;
  if (!('goldOnlyPurchaseBasisInr' in details) || !('purchaseAmountSource' in details) || !('purchaseAmountCalculated' in details)) {
    throw rowError(rowNumber, 'Purchase Amount must be a verified gold-only basis. Add goldOnlyPurchaseBasisInr, purchaseAmountSource, and purchaseAmountCalculated to Receipt Details JSON; do not use the invoice total.');
  }
  validateReceiptArithmeticAudit(details, rowNumber);
  try {
    const basis = Number(details.goldOnlyPurchaseBasisInr);
    if (!Number.isFinite(basis) || Math.abs(amount - basis) > 0.01) {
      throw rowError(rowNumber, 'Purchase Amount does not match goldOnlyPurchaseBasisInr in Receipt Details JSON.');
    }
    const source = String(details.purchaseAmountSource);
    if (!SUPPORTED_BASIS_SOURCES.has(source)) {
      throw rowError(rowNumber, 'purchaseAmountSource must identify a printed gold value/price/sale value/Amount (B), or a verified rate multiplied by net gold weight.');
    }
    if (typeof details.purchaseAmountCalculated !== 'boolean') {
      throw rowError(rowNumber, 'purchaseAmountCalculated must be true or false in Receipt Details JSON.');
    }
    if ('purchaseAmountInr' in details && details.purchaseAmountInr !== null
        && Math.abs(amount - Number(details.purchaseAmountInr)) > 0.01) {
      throw rowError(rowNumber, 'purchaseAmountInr in Receipt Details JSON does not match the Purchase Amount column.');
    }
    if ('goldValueInr' in details && details.goldValueInr !== null
        && Math.abs(basis - Number(details.goldValueInr)) > 0.01) {
      throw rowError(rowNumber, 'goldValueInr does not match the verified gold-only purchase basis.');
    }
    let historicalRate = sheetRate;
    if (historicalRate === null || historicalRate === undefined) historicalRate = details.purchaseRatePerGramInr ?? details.goldRatePerGramInr;
    historicalRate = historicalRate === undefined ? null : Number(historicalRate);
    if (historicalRate !== null && Number.isFinite(historicalRate)) {
      const rateTimesWeight = Math.round(historicalRate * netWeight * 100) / 100;
      const documentedRounding = details.receiptArithmeticStatus === 'variance-recorded'
        && typeof details.receiptArithmeticNote === 'string'
        && details.receiptArithmeticNote.trim().length > 0;
      const tolerance = documentedRounding ? 1.0 : 0.01;
      if (Math.abs(rateTimesWeight - basis) > tolerance) {
        throw rowError(rowNumber, 'Purchase Amount does not reconcile to net gold weight multiplied by the printed historical gold rate.');
      }
    } else if (source === 'verifiedRateTimesNetWeight') {
      throw rowError(rowNumber, 'A rate is required when purchaseAmountSource is verifiedRateTimesNetWeight.');
    }
  } catch (error) {
    if (error.message && error.message.startsWith(`Row ${rowNumber}:`)) throw error;
    throw rowError(rowNumber, 'Gold-only purchase basis fields in Receipt Details JSON must be valid numbers and text.');
  }
}

function normalizeTransactionType(raw, rowNumber) {
  if (raw === null || raw === undefined || String(raw).trim() === '') return 'BUY';
  const upper = String(raw).trim().toUpperCase();
  if (['BUY', 'PURCHASE', 'ACQUIRE'].includes(upper)) return 'BUY';
  if (['SELL', 'SALE', 'REDEEM', 'REDEMPTION', 'BUYBACK'].includes(upper)) return 'SELL';
  throw rowError(rowNumber, 'Transaction Type must be BUY or SELL.');
}

function parseRow(row, rowNumber, columns, cellValue) {
  const value = (field) => {
    const column = columns.get(field);
    if (column === undefined || column === null || !row || row[column] === undefined) return '';
    const raw = cellValue(row, column);
    return raw === null || raw === undefined ? '' : String(raw).trim();
  };
  const rawValue = (field) => {
    const column = columns.get(field);
    if (column === undefined || column === null || !row || row[column] === undefined) return '';
    const raw = row[column];
    return raw === null || raw === undefined ? '' : raw;
  };

  const personName = value('personName');
  if (personName === '') throw rowError(rowNumber, 'Person Name is required.');
  if (personName.length > 255) throw rowError(rowNumber, 'Person Name must be 255 characters or fewer.');

  let purchaseDate;
  try {
    purchaseDate = parseDateValue(rawValue('purchaseDate'));
  } catch {
    throw rowError(rowNumber, 'Purchase Date must be a real Excel date or use YYYY-MM-DD / DD-MM-YYYY.');
  }
  if (purchaseDate > localTodayIso()) {
    throw rowError(rowNumber, 'Purchase Date cannot be in the future.');
  }

  const weight = parseDecimal(value('weight'), rowNumber, 'Weight (g)');
  if (weight < 0.0001) throw rowError(rowNumber, 'Weight (g) must be at least 0.0001.');
  if (weight > 9999999.9999) throw rowError(rowNumber, 'Weight (g) is too large for the tracker.');
  validateScale(weight, 4, rowNumber, 'Weight (g)');

  const amount = optionalDecimal(value('purchaseAmount'), rowNumber, 'Purchase Amount (INR)');
  const invoiceTotal = optionalDecimal(value('invoiceTotal'), rowNumber, 'Invoice Total (INR)');
  const pricePerGram = optionalDecimal(value('pricePerGram'), rowNumber, 'Price per gram (INR)');
  if (amount === null && invoiceTotal === null) {
    throw rowError(rowNumber, 'Enter a verified gold-only Purchase Amount or the exact receipt Invoice Total. Invoice Total alone will not be used as the gold purchase basis.');
  }
  if (pricePerGram !== null && pricePerGram <= 0) throw rowError(rowNumber, 'Price per gram (INR) must be positive when supplied.');
  if (pricePerGram !== null && pricePerGram > 99999999.99) throw rowError(rowNumber, 'Price per gram (INR) is too large for the tracker.');
  if (amount !== null && amount <= 0) throw rowError(rowNumber, 'Purchase Amount (INR) must be positive when supplied.');
  if (amount !== null && amount > 999999999999.99) throw rowError(rowNumber, 'Purchase Amount (INR) is too large for the tracker.');
  validateScale(amount, 2, rowNumber, 'Purchase Amount (INR)');
  validateScale(pricePerGram, 2, rowNumber, 'Price per gram (INR)');

  const purity = normalizePurity(value('purity'));
  if (!VALID_PURITIES.has(purity)) {
    throw rowError(rowNumber, 'Purity must be an explicitly stated source value supported by the tracker: 24K, 24K995, 22K, 21K, 20K, 18K, 16K, 14K, 10K, or 9K.');
  }

  const transactionType = normalizeTransactionType(value('transactionType'), rowNumber);

  const holding = {
    transactionType,
    personName,
    purchaseDate,
    purchaseWeightGrams: weight,
    purchasePricePerGram: pricePerGram,
    purchaseAmount: amount,
    purchaseLocation: value('purchaseLocation').slice(0, 255),
    purity,
    notes: value('notes'),
    goldType: optionalText(value('goldType'), rowNumber, 'Gold Type', 120),
    itemDescription: optionalText(value('itemDescription'), rowNumber, 'Item Description', 2000),
    receiptNumber: optionalText(value('receiptNumber'), rowNumber, 'Receipt Number', 120),
    sellerGstin: optionalText(value('sellerGstin'), rowNumber, 'Seller GSTIN', 30),
    grossWeightGrams: optionalDecimal(value('grossWeight'), rowNumber, 'Gross Weight (g)'),
    makingCharges: optionalDecimal(value('makingCharges'), rowNumber, 'Making Charges (INR)'),
    gstAmount: optionalDecimal(value('gstAmount'), rowNumber, 'GST Amount (INR)'),
    invoiceTotal,
    sourcePageNumber: optionalInteger(rawValue('sourcePage'), rowNumber, 'Source Page'),
    sourceLineNumber: optionalInteger(rawValue('sourceLine'), rowNumber, 'Source Line')
  };

  if (holding.goldType === null) throw rowError(rowNumber, 'Gold Type is required; use the printed type or a clear type such as Jewellery, Coin, Bar, or Vedhani.');
  if (holding.itemDescription === null) throw rowError(rowNumber, 'Item Description is required; enter the wording printed on the receipt.');
  if (holding.receiptNumber === null || isPlaceholder(holding.receiptNumber)) throw rowError(rowNumber, 'A real Receipt Number is required to prevent duplicate imports.');
  if (holding.sourcePageNumber === null || holding.sourcePageNumber < 1) throw rowError(rowNumber, 'Source Page must be a positive whole number.');
  if (holding.sourceLineNumber === null || holding.sourceLineNumber < 1) throw rowError(rowNumber, 'Source Line must be a positive whole number.');
  if (holding.grossWeightGrams !== null) {
    if (holding.grossWeightGrams <= 0) throw rowError(rowNumber, 'Gross Weight (g) must be positive when supplied.');
    if (holding.grossWeightGrams > 9999999.9999) throw rowError(rowNumber, 'Gross Weight (g) is too large for the tracker.');
    if (holding.grossWeightGrams < weight) throw rowError(rowNumber, 'Gross Weight (g) cannot be less than net Weight (g).');
    validateScale(holding.grossWeightGrams, 4, rowNumber, 'Gross Weight (g)');
  }
  for (const [field, label] of [['makingCharges', 'Making Charges (INR)'], ['gstAmount', 'GST Amount (INR)'], ['invoiceTotal', 'Invoice Total (INR)']]) {
    const fieldValue = holding[field];
    if (fieldValue !== null && fieldValue < 0) throw rowError(rowNumber, `${label} cannot be negative.`);
    if (fieldValue !== null && fieldValue === 0 && field !== 'invoiceTotal') {
      // Explicit zeros are preserved.
    }
    validateScale(fieldValue, 2, rowNumber, label);
  }
  if (holding.invoiceTotal !== null && holding.invoiceTotal <= 0) throw rowError(rowNumber, 'Invoice Total (INR) must be positive when supplied.');

  const cgst = optionalDecimal(value('cgstAmount'), rowNumber, 'CGST Amount (INR)');
  const sgst = optionalDecimal(value('sgstAmount'), rowNumber, 'SGST Amount (INR)');
  const igst = optionalDecimal(value('igstAmount'), rowNumber, 'IGST Amount (INR)');
  if (holding.gstAmount !== null && (cgst !== null || sgst !== null || igst !== null)) {
    const splitSum = (cgst ?? 0) + (sgst ?? 0) + (igst ?? 0);
    if (Math.abs(holding.gstAmount - splitSum) > 0.01) {
      throw rowError(rowNumber, 'GST Amount (INR) does not match CGST + SGST + IGST.');
    }
  }

  let details;
  const rawJson = value('receiptDetailsJson');
  try {
    details = rawJson === '' ? {} : JSON.parse(rawJson);
    if (details === null || typeof details !== 'object' || Array.isArray(details)) throw new Error('not-object');
  } catch {
    throw rowError(rowNumber, 'Receipt Details JSON must contain a valid JSON object.');
  }
  const jsonTxnType = jsonString(details, 'transactionType');
  if (jsonTxnType !== '' && normalizeTransactionType(jsonTxnType, rowNumber) !== transactionType) {
    throw rowError(rowNumber, 'transactionType in Receipt Details JSON does not match the Transaction Type column.');
  }
  if ('netWeightGrams' in details && details.netWeightGrams !== null) {
    const jsonWeight = Number(details.netWeightGrams);
    if (!Number.isFinite(jsonWeight) || Math.abs(jsonWeight - weight) > 0.0001) {
      throw rowError(rowNumber, 'netWeightGrams in Receipt Details JSON does not match Weight (g).');
    }
  }
  const jsonPurity = jsonString(details, 'purity');
  if (jsonPurity !== '' && normalizePurity(jsonPurity) !== purity) {
    throw rowError(rowNumber, 'purity in Receipt Details JSON does not match the Purity column.');
  }
  validateGoldOnlyPurchaseBasis(details, amount, pricePerGram, weight, rowNumber);

  collapseEquivalentJsonField(details, 'goldRatePerGramInr', 'purchaseRatePerGramInr');
  collapseEquivalentJsonField(details, 'netGoldWeightGrams', 'netWeightGrams');
  collapseEquivalentJsonField(details, 'purchaseLocation', 'sellerName');
  collapseEquivalentJsonField(details, 'sellerAddress', 'sellerName');
  collapseEquivalentJsonField(details, 'customerDetails', 'customerName');
  addTextDetail(details, 'transactionType', transactionType);
  addTextDetail(details, 'sellerName', holding.purchaseLocation);
  addTextDetail(details, 'customerName', personName);
  addTextDetail(details, 'purchaseDate', purchaseDate);
  addTextDetail(details, 'purity', purity);
  addNumberDetail(details, 'netWeightGrams', weight);
  addNumberDetail(details, 'purchaseRatePerGramInr', pricePerGram);
  addNumberDetail(details, 'purchaseAmountInr', amount);
  addTextDetail(details, 'goldType', holding.goldType);
  addTextDetail(details, 'itemDescription', holding.itemDescription);
  addTextDetail(details, 'receiptNumber', holding.receiptNumber);
  addTextDetail(details, 'sellerGstin', holding.sellerGstin);
  addNumberDetail(details, 'grossWeightGrams', holding.grossWeightGrams);
  addNumberDetail(details, 'makingChargesInr', holding.makingCharges);
  addNumberDetail(details, 'gstAmountInr', holding.gstAmount);
  addNumberDetail(details, 'invoiceTotalInr', invoiceTotal);
  details.sourcePageNumber = holding.sourcePageNumber;
  details.sourceLineNumber = holding.sourceLineNumber;
  for (const [field, key] of [['discountAmount', 'discountAmountInr'], ['taxableAmount', 'taxableAmountInr'], ['cgstAmount', 'cgstAmountInr'], ['sgstAmount', 'sgstAmountInr'], ['igstAmount', 'igstAmountInr'], ['otherCharges', 'otherChargesInr'], ['amountPaid', 'amountPaidInr'], ['exchangeCredit', 'exchangeCreditInr']]) {
    const parsed = optionalDecimal(value(field), rowNumber, field);
    if (parsed !== null && !(key in details)) details[key] = parsed;
  }
  for (const [field, key] of [['hsn', 'hsnCode'], ['quantity', 'quantity'], ['purityAsPrinted', 'purityAsPrinted'], ['paymentMethod', 'paymentMethod']]) {
    const raw = value(field);
    if (raw !== '') {
      if (!(key in details)) details[key] = field === 'quantity' ? optionalInteger(raw, rowNumber, 'Quantity') : raw;
    }
  }
  const sellerAddress = value('sellerAddress');
  const sellerName = details.sellerName || '';
  if (sellerAddress !== '' && sellerAddress !== sellerName) {
    if (!('sellerAddress' in details)) details.sellerAddress = sellerAddress;
  }
  const customerDetails = value('customerDetails');
  if (customerDetails !== '' && customerDetails.toLowerCase() !== personName.toLowerCase()) {
    if (!('customerDetails' in details)) details.customerDetails = customerDetails;
  }
  holding.receiptDetailsJson = Object.keys(details).length ? JSON.stringify(details) : null;
  return holding;
}

/**
 * Parses an .xlsx/.xls workbook entirely in the browser.
 * Returns { rows: [{ rowNumber, holding } | { rowNumber, error }] }.
 */
function mapHeaderRow(headerRow) {
  const columns = new Map();
  (headerRow || []).forEach((cell, index) => {
    const field = HEADER_MAP[normalizeHeader(cell)];
    if (!field || columns.has(field)) return;
    columns.set(field, index);
  });
  return columns;
}

function findHeaderRowIndex(matrix) {
  const limit = Math.min(matrix.length, 5);
  for (let i = 0; i < limit; i += 1) {
    const row = matrix[i];
    if (Array.isArray(row) && row.some((cell) => cell !== null && cell !== undefined && String(cell).trim() !== '')) {
      return i;
    }
  }
  return -1;
}

function missingRequiredColumns(columns) {
  const missing = [];
  if (!columns.has('personName')) missing.push('Person Name');
  if (!columns.has('purchaseDate')) missing.push('Purchase Date');
  if (!columns.has('weight')) missing.push('Weight (g)');
  if (!columns.has('purity')) missing.push('Purity');
  if (!columns.has('goldType')) missing.push('Gold Type');
  if (!columns.has('itemDescription')) missing.push('Item Description');
  if (!columns.has('receiptNumber')) missing.push('Receipt Number');
  if (!columns.has('sourcePage')) missing.push('Source Page');
  if (!columns.has('sourceLine')) missing.push('Source Line');
  if (!columns.has('purchaseAmount') && !columns.has('invoiceTotal')) missing.push('Purchase Amount (INR) or Invoice Total (INR)');
  return missing;
}

export async function parseGoldWorkbook(file) {
  const buffer = await file.arrayBuffer();
  const workbook = XLSX.read(buffer, { type: 'array', cellDates: false });
  if (!workbook.SheetNames.length) throw new Error('The workbook has no sheets.');

  let sheetName = workbook.SheetNames[0];
  let sheet = workbook.Sheets[sheetName];
  let sheetRange = XLSX.utils.decode_range(sheet['!ref'] || 'A1');
  let matrix = XLSX.utils.sheet_to_json(sheet, { header: 1, defval: null, raw: true, blankrows: true, range: { s: { r: 0, c: sheetRange.s.c }, e: sheetRange.e } });
  let headerIdx = findHeaderRowIndex(matrix);
  let columns = headerIdx >= 0 ? mapHeaderRow(matrix[headerIdx]) : new Map();

  if (missingRequiredColumns(columns).length && workbook.SheetNames.length > 1) {
    const named = workbook.SheetNames.find((n) => n.trim().toLowerCase() === 'gold holdings');
    if (named && named !== sheetName) {
      const candidateSheet = workbook.Sheets[named];
      const candidateRange = XLSX.utils.decode_range(candidateSheet['!ref'] || 'A1');
      const candidateMatrix = XLSX.utils.sheet_to_json(candidateSheet, { header: 1, defval: null, raw: true, blankrows: true, range: { s: { r: 0, c: candidateRange.s.c }, e: candidateRange.e } });
      const candidateIdx = findHeaderRowIndex(candidateMatrix);
      const candidateCols = candidateIdx >= 0 ? mapHeaderRow(candidateMatrix[candidateIdx]) : new Map();
      if (!missingRequiredColumns(candidateCols).length) {
        sheetName = named;
        sheet = candidateSheet;
        sheetRange = candidateRange;
        matrix = candidateMatrix;
        headerIdx = candidateIdx;
        columns = candidateCols;
      }
    }
  }
  if (headerIdx < 0) throw new Error('The first sheet is empty.');

  const missing = missingRequiredColumns(columns);
  if (missing.length) throw new Error(`Missing required Excel columns: ${missing.join(', ')}.`);

  const cellValue = (row, column) => {
    const cell = row[column];
    if (cell === null || cell === undefined) return '';
    if (cell instanceof Date) return cell.toISOString().slice(0, 10);
    if (typeof cell === 'number' && Number.isFinite(cell)) {
      return cell;
    }
    return String(cell).trim();
  };

  const rows = [];
  for (let index = headerIdx + 1; index < matrix.length; index += 1) {
    const row = matrix[index];
    if (!row || row.every((cell) => cell === null || cell === undefined || String(cell).trim() === '')) continue;
    const rowNumber = index + 1;
    try {
      rows.push({ rowNumber, holding: parseRow(row, rowNumber, columns, cellValue) });
    } catch (error) {
      rows.push({ rowNumber, error: error.message || 'Row could not be parsed.' });
    }
    if (rows.length > MAX_IMPORT_ROWS) {
      throw new Error(`A workbook can contain at most ${MAX_IMPORT_ROWS} data rows.`);
    }
  }
  if (!rows.length) throw new Error('No data rows were found below the header.');
  return { rows };
}

const receiptIdentity = (holding) =>
  `${String(holding.receiptNumber).trim().toUpperCase()}|${holding.sourcePageNumber}|${holding.sourceLineNumber}`;

const invoiceGroupKey = (holding) =>
  `${holding.purchaseDate}|${holding.sellerGstin || ''}|${String(holding.receiptNumber).trim().toUpperCase()}`;

/**
 * Mirrors GoldService.importExcel: rejects duplicate receipt identities and
 * inconsistent invoice totals, then matches rows to existing vault records.
 * existingRecords: [{ recordUid, data }] where data is a stored holding.
 * Returns { results, saves } — saves: [{ recordUid, holding, updated }].
 */
export function planGoldImport(parsedRows, existingRecords) {
  const validRows = parsedRows.filter((row) => row.holding);
  const validationErrors = parsedRows.filter((row) => !row.holding).map((row) => row.error);

  const identitiesInWorkbook = new Map();
  for (const row of validRows) {
    const identity = receiptIdentity(row.holding);
    const previous = identitiesInWorkbook.get(identity);
    if (previous !== undefined) {
      validationErrors.push(`Rows ${previous} and ${row.rowNumber} contain the same receipt, source page, and source line. Remove the duplicate line.`);
    } else {
      identitiesInWorkbook.set(identity, row.rowNumber);
    }
  }

  const groups = new Map();
  for (const row of validRows) {
    const key = invoiceGroupKey(row.holding);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(row);
  }
  for (const group of groups.values()) {
    let invoiceTotal = null;
    for (const row of group) {
      const total = row.holding.invoiceTotal;
      if (total === null || total === undefined) continue;
      if (invoiceTotal !== null && Math.abs(invoiceTotal - total) > 0.000001) {
        validationErrors.push(`Rows for receipt ${row.holding.receiptNumber} contain different Invoice Total values. Use the exact same receipt total on each receipt line.`);
      } else {
        invoiceTotal = total;
      }
    }
  }
  if (validationErrors.length) {
    throw new Error(`Workbook validation failed. No holdings were changed. ${validationErrors.join(' ')}`);
  }

  const claimed = new Set();
  const saves = [];
  const results = [];
  let importedCount = 0;
  let updatedCount = 0;

  for (const row of validRows) {
    const holding = row.holding;
    const matches = (existingRecords || []).filter((record) => {
      if (claimed.has(record.recordUid)) return false;
      const data = record.data || {};
      return String(data.receiptNumber || '').toLowerCase() === String(holding.receiptNumber).toLowerCase()
        && Number(data.sourcePageNumber) === Number(holding.sourcePageNumber)
        && Number(data.sourceLineNumber) === Number(holding.sourceLineNumber);
    });
    if (matches.length > 1) {
      throw new Error(`More than one saved holding has receipt identity ${receiptIdentity(holding)}. Resolve the existing duplicate before importing this workbook.`);
    }
    const existing = matches[0] || null;
    if (existing) claimed.add(existing.recordUid);
    const recordUid = existing ? existing.recordUid : crypto.randomUUID();
    saves.push({ recordUid, holding, updated: Boolean(existing) });
    if (existing) updatedCount += 1; else importedCount += 1;
    results.push({
      rowNumber: row.rowNumber,
      status: existing ? 'updated' : 'imported',
      recordUid
    });
  }

  return {
    results,
    saves,
    importedCount,
    updatedCount,
    skippedCount: parsedRows.length - validRows.length,
    totalRows: parsedRows.length
  };
}

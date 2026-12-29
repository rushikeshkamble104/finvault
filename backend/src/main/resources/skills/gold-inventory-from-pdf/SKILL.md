---
name: gold-inventory-from-pdf
description: Extract complete BUY and SELL gold receipt, bullion, digital gold, and tax invoice details from PDFs or receipt images (JPG, PNG, WEBP, HEIC) into a zero-tolerance, reconciled import workbook for FinVault and RK DIY Tools Gold Inventory.
---

# Gold Inventory from PDF & Images (BUY + SELL Zero-Tolerance Extraction)

Use this skill when the user provides gold purchase receipts, tax invoices, digital gold statements (CRED, SafeGold, MMTC-PAMP, Augmont, Paytm), or sell/redemption/buyback statements in **PDF or image format (JPG, PNG, WEBP, HEIC)** and wants a tightly coupled, error-free `.xlsx` workbook (or verified JSON payload) for **FinVault** or **RK DIY Tools** Gold Inventory.

## Core Zero-Tolerance Rules

### 1. Evidence-First Reading (Scanned + Digital Pages)
- Inspect **every PDF page** visually and via text extraction. If text extraction disagrees with what is printed on the rendered page, or any digit/decimal/unit is obscured, **do not guess**. Leave the uncertain import-driving field blank, prefix `Notes` with `REVIEW:`, and document the page and field on a `Review` sheet.
- Never fill missing owner, date, weight, purity, rate, receipt number, GST, or money fields from another invoice or general knowledge.
- Preserve provider weights up to **4 decimal places** (`0.0001 g`). Never round a 4-decimal digital gold weight to 3 decimals.

### 2. Support Both `BUY` and `SELL` Transactions Accurately
- Classify every gold line item strictly in column 34 `Transaction Type`:
  - **`BUY`** (default): Completed physical gold purchase (jewellery, coin, bar, vedhani) or completed digital gold buy.
  - **`SELL`**: Completed sale, redemption, buyback, or liquidated old-gold sale receipt with an explicit sold net weight and realized sale gold value/rate.
- Match `Transaction Type` inside `Receipt Details JSON` (`"transactionType": "BUY"` or `"SELL"`). Never negate weights or amounts—record positive sold net weight and positive gold-only sale proceeds in `Purchase Amount (INR)` (or verified sale rate in `Price per gram (INR)`) while setting `Transaction Type` to `SELL`.
- Exclude proforma estimates, quotes, cancelled/failed orders, duplicate scans, and non-gold items (silver/platinum/diamonds alone) from `Gold Holdings`, listing them on a `Review` sheet instead. Do **not** drop a valid gold purchase just because an old-gold exchange credit also appears on the invoice.

### 3. Strict Financial Separation & Arithmetic Reconciliation (`±₹0.01`)
- Keep **net gold weight** separate from **gross item weight** and stone/diamond weight.
- Keep **gold-only basis (`Purchase Amount (INR)`)** strictly separate from making charges, value addition, hallmarking, stones, discounts, GST (`CGST`/`SGST`/`IGST`), exchange credits, advances, and `Invoice Total (INR)`:
  - For **BUY**: `Purchase Amount (INR)` must be the gold-only cost before GST/making/value-add/discounts. Put value addition in `Other Charges (INR)` + JSON `valueAdditionInr`, not `Making Charges`.
  - For **SELL**: `Purchase Amount (INR)` must be the verified gold-only sale value (`printedSaleValueInr` or `verifiedRateTimesNetWeight`) before payout charges/taxes unless printed explicitly as pure gold rate × weight.
  - Whenever `Price per gram (INR)` is printed, verify:
    `| round(Weight * PricePerGram, 2) - PurchaseAmount | <= ₹0.01`
  - Whenever `GST Amount` and `CGST`/`SGST`/`IGST` are both present, verify:
    `| GSTAmount - (CGST + SGST + IGST) | <= ₹0.01`
  - If an invoice total/taxable amount cannot be proven line-by-line, leave `Purchase Amount (INR)` blank and add `REVIEW:` in `Notes`—never substitute `Invoice Total` as the gold basis.

### 4. Required Audit Keys in `Receipt Details JSON`
Every row with a populated `Purchase Amount (INR)` **must** include a valid JSON object containing:
- `"transactionType"`: `"BUY"` or `"SELL"`
- `"goldOnlyPurchaseBasisInr"`: number matching `Purchase Amount (INR)` within `₹0.01`
- `"purchaseAmountInr"`: same number as above
- `"purchaseAmountSource"`: one of `"printedGoldValueInr"`, `"printedGoldPriceInr"`, `"printedSaleValueInr"`, `"printedAmountB"`, `"verifiedRateTimesNetWeight"`
- `"purchaseAmountCalculated"`: boolean (`false` if printed directly, `true` if derived from `rate × weight`)
- `"sourceVisualReviewed"`: `true` (only after visually checking the PDF page)
- `"receiptArithmeticReviewed"`: `true`
- `"receiptArithmeticStatus"`: `"reconciled"` or `"variance-recorded"`
- `"receiptArithmeticNote"`: required non-empty explanation whenever status is `"variance-recorded"`

If recording component reconciliation totals (`listedProductComponentsTotalInr`, `printedTaxableAmountInr`, `componentReconciliationDifferenceInr`), include all three together such that `components - taxable - difference` is within `₹0.01`.

### 5. Purity Fineness Mapping
Normalize tracker `Purity` strictly to one of:
- `24K` (999 / 999.9 / 24K)
- `24K995` (995 / 99.50% bullion)
- `22K` (916 / 917 / 22K)
- `21K` (875), `20K` (833), `18K` (750), `16K` (667), `14K` (585/583), `10K` (417), `9K` (375)
Preserve exact receipt wording in `Purity as Printed`.

## Exact Import Workbook Contract (`.xlsx`)
First worksheet **must** be named `Gold Holdings`. Exact columns (34):
1. `Person Name` (required)
2. `Purchase Date (YYYY-MM-DD)` (required; Excel numeric date serial formatted `yyyy-mm-dd` or ISO text `YYYY-MM-DD` — **never** OOXML cell type `t="d"`)
3. `Weight (g)` (required; net gold weight, max 4 decimals)
4. `Price per gram (INR)`
5. `Purchase Amount (INR)` (verified gold-only basis / sale value)
6. `Purchase Location`
7. `Purity` (required)
8. `Notes`
9. `Gold Type` (required; e.g., `Jewellery`, `Coin`, `Bar`, `Vedhani`, `Digital Gold`)
10. `Item Description` (required)
11. `Receipt Number` (required; no placeholders)
12. `Seller GSTIN`
13. `Gross Weight (g)`
14. `Making Charges (INR)`
15. `GST Amount (INR)`
16. `Invoice Total (INR)` (required if `Purchase Amount` is blank)
17. `Source Page` (required integer >= 1)
18. `Source Line` (required integer >= 1)
19. `Discount Amount (INR)`
20. `Taxable Amount (INR)`
21. `CGST Amount (INR)`
22. `SGST Amount (INR)`
23. `IGST Amount (INR)`
24. `Other Charges (INR)`
25. `Amount Paid (INR)`
26. `Exchange Credit (INR)`
27. `HSN/SAC`
28. `Quantity`
29. `Purity as Printed`
30. `Payment Method`
31. `Seller Address`
32. `Customer Details`
33. `Receipt Details JSON` (valid JSON object matching columns)
34. `Transaction Type` (`BUY` or `SELL`)

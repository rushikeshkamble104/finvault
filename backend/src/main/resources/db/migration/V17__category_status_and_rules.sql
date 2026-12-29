-- V17: Track transaction categorization review status so generic/opaque alerts
-- are resolved once (Other Expense / Other Income) instead of being re-reviewed
-- on every AI run, and fix bank charge / rescued merchant rules.

ALTER TABLE transactions
    ADD COLUMN IF NOT EXISTS category_status VARCHAR(24) NOT NULL DEFAULT 'PENDING';

UPDATE transactions
SET category_status = 'RULE'
WHERE category_status = 'PENDING'
  AND category IS NOT NULL
  AND category <> ''
  AND category <> 'Uncategorized';

CREATE INDEX IF NOT EXISTS idx_transactions_cat_status
    ON transactions (user_id, category, category_status);

-- High-priority deterministic rules for charges & merchants previously misclassified or rescued from emails
INSERT INTO category_rules (keyword, category, txn_type, priority)
SELECT v.keyword, v.category, v.txn_type, v.priority
FROM (VALUES
    ('QTR SMS CHG',             'Fees & Charges',      'DEBIT',  5),
    ('SMS CHG',                 'Fees & Charges',      'DEBIT',  5),
    ('SMS CHARGE',              'Fees & Charges',      'DEBIT',  5),
    ('ATM CASH WITHDRAWAL',     'Fees & Charges',      'DEBIT',  5),
    ('CGST-CI',                 'Fees & Charges',      'DEBIT',  5),
    ('SGST-CI',                 'Fees & Charges',      'DEBIT',  5),
    ('IGST-',                   'Fees & Charges',      'DEBIT',  5),
    ('CRED GOLD',               'Gold & Metals',       'DEBIT',  6),
    ('RUSHIKESH',               'Self Transfer',       'DEBIT',  6),
    ('RUSHIK1634',              'Self Transfer',       'DEBIT',  6),
    ('AMAZON PAY IN UTILITY',   'Utilities & Telecom', 'DEBIT',  7),
    ('AMAZON PAY IN GROCERY',   'Groceries',           'DEBIT',  7),
    ('SWIGGY_INSTAMART',        'Groceries',           'DEBIT',  7),
    ('DUNZO',                   'Groceries',           'DEBIT',  7),
    ('ZEPTO',                   'Groceries',           'DEBIT',  7),
    ('BLINKIT',                 'Groceries',           'DEBIT',  7),
    ('SWIGGY_FOOD',             'Food & Dining',       'DEBIT',  7),
    ('PYU*SWIGGY',              'Food & Dining',       'DEBIT',  7),
    ('PAYU*SWIGGY',             'Food & Dining',       'DEBIT',  7),
    ('BUNDL TECHNOLOGIES',      'Food & Dining',       'DEBIT',  7),
    ('HUNGERBOX',               'Food & Dining',       'DEBIT',  7),
    ('ALANKAR JUICE',           'Food & Dining',       'DEBIT',  7),
    ('BANSODE MESS',            'Food & Dining',       'DEBIT',  7),
    ('DOMESTICLOUNGE',          'Travel',              'DEBIT',  8),
    ('AIRPORTDOME',             'Travel',              'DEBIT',  8),
    ('HP PAY',                  'Fuel',                'DEBIT',  8),
    ('INDIAN OIL',              'Fuel',                'DEBIT',  8),
    ('PETROLEUM',               'Fuel',                'DEBIT',  8),
    ('LIFE INSURANCE',          'Insurance',           'DEBIT',  8),
    ('INLAKS',                  'Healthcare',          'DEBIT',  9),
    ('HOSPITAL',                'Healthcare',          'DEBIT',  9),
    ('WESTSIDE',                'Shopping',            'DEBIT',  9),
    ('IND*AMAZON',              'Shopping',            'DEBIT',  9),
    ('AMAZON PAY',              'Shopping',            'DEBIT',  9),
    ('DREAMPLUG',               'Credit Card Payment', 'DEBIT',  9)
) AS v(keyword, category, txn_type, priority)
WHERE NOT EXISTS (
    SELECT 1 FROM category_rules r
    WHERE UPPER(r.keyword) = UPPER(v.keyword)
      AND COALESCE(r.txn_type, '') = COALESCE(v.txn_type, '')
);

-- Repair known misclassifications immediately
UPDATE transactions
SET category = 'Fees & Charges', category_status = 'RULE'
WHERE txn_type = 'DEBIT'
  AND (merchant ILIKE '%SMS CHG%' OR merchant ILIKE '%SMS CHARGE%' OR merchant ILIKE '%CGST-CI%' OR merchant ILIKE '%SGST-CI%' OR merchant ILIKE '%ATM Cash Withdrawal Charge%' OR merchant = 'GST');

UPDATE transactions
SET category = 'Travel', category_status = 'RULE'
WHERE txn_type = 'DEBIT'
  AND (merchant ILIKE '%DOMESTICLOUNGE%' OR merchant ILIKE '%AIRPORTDOME%');

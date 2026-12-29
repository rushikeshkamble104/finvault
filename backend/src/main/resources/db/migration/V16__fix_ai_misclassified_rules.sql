-- V16: Remove noisy/wrong auto-saved AI rules and add accurate deterministic Indian merchant rules.

DELETE FROM category_rules
WHERE priority = 50
  AND (
    keyword IN (
      'BLINKCOMMERCEPVTLTD356',
      'ONE PUNE NCMC CARD TVM',
      '21:57:30 CROMA BANGALORE 7',
      '22:09:40 CROMA BANGALORE 7',
      'TEKAWADE SERVICE STATIO',
      'GROSS PURCHASE (NAV DATE : 17/03/2023)',
      'C/ICICI'
    )
    OR keyword LIKE '%DP CHARGES%'
  );

INSERT INTO category_rules (keyword, category, txn_type, priority) VALUES
('BLINKCOMMERCE', 'Groceries', 'DEBIT', 14),
('CROMA', 'Shopping', 'DEBIT', 16),
('DP CHARGES', 'Fees & Charges', 'DEBIT', 14),
('NCMC', 'Transport', 'DEBIT', 16),
('SERVICE STATIO', 'Fuel', 'DEBIT', 20)
ON CONFLICT (keyword) DO UPDATE SET
    category = EXCLUDED.category,
    priority = LEAST(category_rules.priority, EXCLUDED.priority);

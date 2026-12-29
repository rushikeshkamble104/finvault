-- V14: Additional high-confidence Indian merchant & bank fee rules (avoids substring false positives)

INSERT INTO category_rules (keyword, category, txn_type, priority) VALUES
('ATHER ENERGY', 'Transport', 'DEBIT', 16),
('HUNGERBOX', 'Food & Dining', 'DEBIT', 18),
('FOOD PRODUCTS', 'Groceries', 'DEBIT', 20),
('DEPT STORES', 'Groceries', 'DEBIT', 20),
('SUPERMARKET', 'Groceries', 'DEBIT', 20),
('KIRANA', 'Groceries', 'DEBIT', 22),
('STAMP DUTY', 'Fees & Charges', 'DEBIT', 15),
('MIN BAL CHGS', 'Fees & Charges', 'DEBIT', 15),
('CHARGES GST', 'Fees & Charges', 'DEBIT', 15)
ON CONFLICT (keyword) DO NOTHING;

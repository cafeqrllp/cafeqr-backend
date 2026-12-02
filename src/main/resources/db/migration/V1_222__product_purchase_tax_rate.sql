-- Purchase tax is now independent of sales tax (products.tax_rate stays the sales rate).
ALTER TABLE products ADD COLUMN IF NOT EXISTS purchase_tax_rate NUMERIC(19,4);

-- Existing products were purchased using the shared rate; keep that behaviour for them once.
-- New and edited products manage the two rates separately.
UPDATE products SET purchase_tax_rate = tax_rate WHERE purchase_tax_rate IS NULL AND tax_rate IS NOT NULL;

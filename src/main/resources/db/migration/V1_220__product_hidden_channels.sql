ALTER TABLE products ADD COLUMN IF NOT EXISTS hidden_channels TEXT;
UPDATE products SET hidden_channels = 'DELIVERY' WHERE is_delivery_visible = false;

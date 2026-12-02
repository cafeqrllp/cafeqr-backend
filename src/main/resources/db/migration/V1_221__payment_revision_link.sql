-- Links a replacement payment to the payment it replaced (credit settlement edits void + recreate).
ALTER TABLE payments ADD COLUMN IF NOT EXISTS revised_from_payment_id UUID;
CREATE INDEX IF NOT EXISTS idx_payments_revised_from ON payments (revised_from_payment_id);

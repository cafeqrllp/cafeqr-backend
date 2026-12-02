-- Role permission: may settle payment on kitchen/table orders from the POS order type panel.
-- On by default so existing roles keep working.
ALTER TABLE roles ADD COLUMN IF NOT EXISTS can_settle_payment BOOLEAN DEFAULT TRUE;
UPDATE roles SET can_settle_payment = TRUE WHERE can_settle_payment IS NULL;

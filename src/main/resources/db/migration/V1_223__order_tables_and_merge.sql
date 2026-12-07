-- V1_223: order_tables (an order may occupy several tables) + merge support on orders
CREATE TABLE IF NOT EXISTS order_tables (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    client_id UUID,
    org_id UUID,
    order_id UUID NOT NULL REFERENCES orders(id),
    table_id UUID NOT NULL REFERENCES restaurant_tables(id),
    is_primary BOOLEAN NOT NULL DEFAULT FALSE,
    released_at TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    created_by VARCHAR(255),
    updated_by VARCHAR(255)
);

-- One open order per table (race-safe): only unreleased rows are unique per table
CREATE UNIQUE INDEX IF NOT EXISTS uq_order_tables_open_table
    ON order_tables(table_id) WHERE released_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_order_tables_order ON order_tables(order_id);

ALTER TABLE orders ADD COLUMN IF NOT EXISTS merged_into_order_id UUID;

-- Backfill: one primary row per table for currently open orders (newest order wins on bad legacy data)
INSERT INTO order_tables (client_id, org_id, order_id, table_id, is_primary, created_by, updated_by)
SELECT DISTINCT ON (o.table_id) o.client_id, o.org_id, o.id, o.table_id, TRUE, 'SYSTEM', 'SYSTEM'
FROM orders o
WHERE o.table_id IS NOT NULL
  AND COALESCE(o.order_status, '') NOT IN ('COMPLETED', 'CANCELLED', 'VOID')
  AND COALESCE(o.payment_status, '') <> 'PAID'
  AND EXISTS (SELECT 1 FROM restaurant_tables t WHERE t.id = o.table_id)
ORDER BY o.table_id, o.created_at DESC, o.id DESC;

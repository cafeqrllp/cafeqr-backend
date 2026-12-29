-- V1_226: International hardware order metadata, tenant provisioning idempotency & country defaults
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS business_name VARCHAR(150);
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS pos_type VARCHAR(50) DEFAULT 'RESTAURANT';
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS country VARCHAR(10) DEFAULT 'IN';
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS dial_code VARCHAR(10);
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS timezone VARCHAR(100) DEFAULT 'Asia/Kolkata';
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS local_currency_code VARCHAR(10) DEFAULT 'INR';
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS provisioned_client_id UUID;
ALTER TABLE hardware_orders ADD COLUMN IF NOT EXISTS provisioned_at TIMESTAMP WITHOUT TIME ZONE;

CREATE UNIQUE INDEX IF NOT EXISTS uq_hardware_orders_razorpay_payment_id
    ON hardware_orders(razorpay_payment_id)
    WHERE razorpay_payment_id IS NOT NULL;

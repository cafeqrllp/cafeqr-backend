ALTER TABLE hardware_orders
    ADD COLUMN IF NOT EXISTS selected_modules VARCHAR(500);

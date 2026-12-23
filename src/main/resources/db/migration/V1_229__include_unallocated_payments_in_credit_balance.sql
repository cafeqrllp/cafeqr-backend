-- V1_229: Include unallocated inbound payment allocations (invoice_id IS NULL) in
-- credit_customers.current_balance so payments against opening balances and
-- order-revision overpayments are reflected in POS V2 quick-search.
--
-- Formula:
--   current_balance = opening_balance
--                   + SUM(active non-void CUSTOMER_INVOICE amount_due)
--                   - SUM(active non-void unallocated INBOUND payment_allocations)

CREATE OR REPLACE FUNCTION fn_recalc_credit_customer_balance(p_client_id UUID, p_customer_id UUID)
RETURNS VOID AS $$
BEGIN
    IF p_client_id IS NULL OR p_customer_id IS NULL THEN
        RETURN;
    END IF;

    UPDATE credit_customers cc
    SET current_balance = COALESCE(cc.opening_balance, 0)
        + COALESCE((
            SELECT SUM(i.amount_due)
            FROM invoices i
            WHERE i.client_id = cc.client_id
              AND i.credit_customer_id = cc.id
              AND i.invoice_type = 'CUSTOMER_INVOICE'
              AND (i.isactive IS NULL OR UPPER(i.isactive) <> 'N')
              AND (i.status IS NULL OR UPPER(i.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
        ), 0)
        - COALESCE((
            SELECT SUM(pa.allocated_amount)
            FROM payment_allocations pa
            JOIN payments p ON p.id = pa.payment_id
            WHERE pa.client_id = cc.client_id
              AND pa.credit_customer_id = cc.id
              AND pa.invoice_id IS NULL
              AND (pa.isactive IS NULL OR UPPER(pa.isactive) <> 'N')
              AND (pa.status IS NULL OR UPPER(pa.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND (p.isactive IS NULL OR UPPER(p.isactive) <> 'N')
              AND (p.doc_status IS NULL OR UPPER(p.doc_status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND p.payment_type = 'INBOUND'
        ), 0)
    WHERE cc.id = p_customer_id
      AND cc.client_id = p_client_id;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_invoices_credit_balance()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
        RETURN OLD;
    END IF;

    PERFORM fn_recalc_credit_customer_balance(NEW.client_id, NEW.credit_customer_id);

    IF TG_OP = 'UPDATE' AND OLD.credit_customer_id IS DISTINCT FROM NEW.credit_customer_id THEN
        PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_payment_allocations_credit_balance()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.invoice_id IS NULL THEN
            PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
        END IF;
        RETURN OLD;
    END IF;

    IF TG_OP = 'INSERT' THEN
        IF NEW.invoice_id IS NULL THEN
            PERFORM fn_recalc_credit_customer_balance(NEW.client_id, NEW.credit_customer_id);
        END IF;
        RETURN NEW;
    END IF;

    -- UPDATE: only recalc when an unallocated row is involved
    IF OLD.invoice_id IS NULL OR NEW.invoice_id IS NULL THEN
        PERFORM fn_recalc_credit_customer_balance(NEW.client_id, NEW.credit_customer_id);
        IF OLD.credit_customer_id IS DISTINCT FROM NEW.credit_customer_id THEN
            PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
        END IF;
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_payment_allocations_credit_balance ON payment_allocations;
CREATE TRIGGER trg_payment_allocations_credit_balance
    AFTER INSERT OR UPDATE OR DELETE ON payment_allocations
    FOR EACH ROW EXECUTE FUNCTION fn_payment_allocations_credit_balance();

CREATE OR REPLACE FUNCTION fn_payments_credit_balance()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
        RETURN OLD;
    END IF;

    PERFORM fn_recalc_credit_customer_balance(NEW.client_id, NEW.credit_customer_id);

    IF TG_OP = 'UPDATE' AND OLD.credit_customer_id IS DISTINCT FROM NEW.credit_customer_id THEN
        PERFORM fn_recalc_credit_customer_balance(OLD.client_id, OLD.credit_customer_id);
    END IF;

    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_payments_credit_balance ON payments;
CREATE TRIGGER trg_payments_credit_balance
    AFTER UPDATE OF doc_status, isactive, amount_paid, payment_type, credit_customer_id OR DELETE ON payments
    FOR EACH ROW EXECUTE FUNCTION fn_payments_credit_balance();

CREATE OR REPLACE FUNCTION fn_credit_customers_opening_balance()
RETURNS TRIGGER AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.current_balance := COALESCE(NEW.opening_balance, 0);
        RETURN NEW;
    END IF;

    NEW.current_balance := COALESCE(NEW.opening_balance, 0)
        + COALESCE((
            SELECT SUM(i.amount_due)
            FROM invoices i
            WHERE i.client_id = NEW.client_id
              AND i.credit_customer_id = NEW.id
              AND i.invoice_type = 'CUSTOMER_INVOICE'
              AND (i.isactive IS NULL OR UPPER(i.isactive) <> 'N')
              AND (i.status IS NULL OR UPPER(i.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
        ), 0)
        - COALESCE((
            SELECT SUM(pa.allocated_amount)
            FROM payment_allocations pa
            JOIN payments p ON p.id = pa.payment_id
            WHERE pa.client_id = NEW.client_id
              AND pa.credit_customer_id = NEW.id
              AND pa.invoice_id IS NULL
              AND (pa.isactive IS NULL OR UPPER(pa.isactive) <> 'N')
              AND (pa.status IS NULL OR UPPER(pa.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND (p.isactive IS NULL OR UPPER(p.isactive) <> 'N')
              AND (p.doc_status IS NULL OR UPPER(p.doc_status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
              AND p.payment_type = 'INBOUND'
        ), 0);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_credit_customers_opening_balance ON credit_customers;
CREATE TRIGGER trg_credit_customers_opening_balance
    BEFORE INSERT OR UPDATE OF opening_balance ON credit_customers
    FOR EACH ROW EXECUTE FUNCTION fn_credit_customers_opening_balance();

-- Backfill existing credit customers with the corrected balance formula
UPDATE credit_customers cc
SET current_balance = COALESCE(cc.opening_balance, 0)
    + COALESCE((
        SELECT SUM(i.amount_due)
        FROM invoices i
        WHERE i.client_id = cc.client_id
          AND i.credit_customer_id = cc.id
          AND i.invoice_type = 'CUSTOMER_INVOICE'
          AND (i.isactive IS NULL OR UPPER(i.isactive) <> 'N')
          AND (i.status IS NULL OR UPPER(i.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
    ), 0)
    - COALESCE((
        SELECT SUM(pa.allocated_amount)
        FROM payment_allocations pa
        JOIN payments p ON p.id = pa.payment_id
        WHERE pa.client_id = cc.client_id
          AND pa.credit_customer_id = cc.id
          AND pa.invoice_id IS NULL
          AND (pa.isactive IS NULL OR UPPER(pa.isactive) <> 'N')
          AND (pa.status IS NULL OR UPPER(pa.status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
          AND (p.isactive IS NULL OR UPPER(p.isactive) <> 'N')
          AND (p.doc_status IS NULL OR UPPER(p.doc_status) NOT IN ('VOID', 'VOIDED', 'CANCELLED', 'INACTIVE'))
          AND p.payment_type = 'INBOUND'
    ), 0);

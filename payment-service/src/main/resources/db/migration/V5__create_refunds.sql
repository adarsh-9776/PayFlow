CREATE TABLE refunds (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments(id) REFERENCES wallet_transactions(payment_id),
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'),
    currency VARCHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    reason VARCHAR(255),
    idempotency_key VARCHAR(255) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    created_at TIMESTAMPTZ NOT NULL,
    UNIQUE (payment_id, idempotency_key)
);

CREATE INDEX refund_history ON refunds (payment_id, created_at DESC, id DESC);

ALTER TABLE wallet_transactions
    ADD COLUMN refund_id UUID UNIQUE REFERENCES refunds(id),
    DROP CONSTRAINT wallet_transactions_source,
    ADD CONSTRAINT wallet_transactions_source CHECK (
        num_nonnulls(idempotency_key, payment_id, refund_id) = 1
        AND (payment_id IS NULL OR transaction_type = 'DEBIT')
        AND (refund_id IS NULL OR transaction_type = 'CREDIT')
    );

-- Serialize inserts on the same payment before reading the committed total.
CREATE FUNCTION validate_refund() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
DECLARE
    paid NUMERIC;
    refunded NUMERIC;
BEGIN
    -- A transaction-wide snapshot can hide a refund committed while waiting for the lock.
    IF current_setting('transaction_isolation') <> 'read committed' THEN
        RAISE EXCEPTION 'Refund inserts require READ COMMITTED isolation.' USING ERRCODE = '23514';
    END IF;

    SELECT amount INTO paid FROM payments
    WHERE id = NEW.payment_id AND status = 'SUCCESS' AND currency = NEW.currency
    FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Refund requires a successful payment in the same currency.' USING ERRCODE = '23514';
    END IF;

    SELECT COALESCE(sum(amount), 0) INTO refunded FROM refunds WHERE payment_id = NEW.payment_id;
    IF refunded + NEW.amount > paid THEN
        RAISE EXCEPTION 'Refund total exceeds payment amount.' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER check_refund BEFORE INSERT ON refunds
    FOR EACH ROW EXECUTE FUNCTION validate_refund();

CREATE FUNCTION validate_refund_credit() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM refunds r
        JOIN payments p ON p.id = r.payment_id
        JOIN wallet_transactions debit ON debit.payment_id = p.id
        JOIN wallets w ON w.id = debit.wallet_id
        WHERE r.id = NEW.refund_id AND w.id = NEW.wallet_id AND r.amount = NEW.amount
          AND p.status = 'SUCCESS' AND p.merchant_id = w.merchant_id
          AND p.currency = w.currency AND r.currency = w.currency
    ) THEN
        RAISE EXCEPTION 'Refund credit must match the refund and original wallet.' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER check_refund_credit AFTER INSERT OR UPDATE ON wallet_transactions
    FOR EACH ROW WHEN (NEW.refund_id IS NOT NULL)
    EXECUTE FUNCTION validate_refund_credit();

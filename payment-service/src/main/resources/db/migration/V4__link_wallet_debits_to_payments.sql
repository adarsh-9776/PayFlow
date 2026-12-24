-- Existing manual entries keep their keys. Historical payments are not charged.
ALTER TABLE wallet_transactions
    ALTER COLUMN idempotency_key DROP NOT NULL,
    ADD COLUMN payment_id UUID REFERENCES payments(id),
    ADD CONSTRAINT wallet_transactions_payment_unique UNIQUE (payment_id),
    ADD CONSTRAINT wallet_transactions_source CHECK (
        (payment_id IS NULL AND idempotency_key IS NOT NULL)
        OR (payment_id IS NOT NULL AND idempotency_key IS NULL AND transaction_type = 'DEBIT')
    );

-- Foreign keys check existence. This check compares values across the two parent rows.
CREATE FUNCTION validate_payment_debit() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM payments p JOIN wallets w ON w.id = NEW.wallet_id
        WHERE p.id = NEW.payment_id
          AND (p.merchant_id <> w.merchant_id OR p.currency <> w.currency
               OR p.amount <> NEW.amount OR p.status <> 'SUCCESS')
    ) THEN
        RAISE EXCEPTION 'Payment debit must match the successful payment and wallet.'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER check_payment_debit
    AFTER INSERT OR UPDATE ON wallet_transactions
    FOR EACH ROW WHEN (NEW.payment_id IS NOT NULL)
    EXECUTE FUNCTION validate_payment_debit();

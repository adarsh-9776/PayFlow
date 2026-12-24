CREATE TABLE wallet_transfers (
    id UUID PRIMARY KEY,
    sender_wallet_id UUID NOT NULL REFERENCES wallets(id),
    receiver_wallet_id UUID NOT NULL REFERENCES wallets(id),
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'),
    currency VARCHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    idempotency_key VARCHAR(255) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    created_at TIMESTAMPTZ NOT NULL,
    CHECK (sender_wallet_id <> receiver_wallet_id),
    UNIQUE (sender_wallet_id, idempotency_key)
);

CREATE INDEX transfer_sender_history ON wallet_transfers (sender_wallet_id, created_at DESC, id DESC);
CREATE INDEX transfer_receiver_history ON wallet_transfers (receiver_wallet_id, created_at DESC, id DESC);

ALTER TABLE wallet_transactions
    ADD COLUMN transfer_id UUID REFERENCES wallet_transfers(id),
    ADD CONSTRAINT transfer_direction_unique UNIQUE (transfer_id, transaction_type),
    DROP CONSTRAINT wallet_transactions_source,
    ADD CONSTRAINT wallet_transactions_source CHECK (
        num_nonnulls(idempotency_key, payment_id, refund_id, transfer_id) = 1
        AND (payment_id IS NULL OR transaction_type = 'DEBIT')
        AND (refund_id IS NULL OR transaction_type = 'CREDIT')
    );

-- The service already holds both wallet locks. These checks only read transfer and wallet data.
CREATE FUNCTION validate_transfer_wallets() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM wallets s JOIN wallets r ON r.id = NEW.receiver_wallet_id
        WHERE s.id = NEW.sender_wallet_id AND s.merchant_id <> r.merchant_id
          AND s.currency = NEW.currency AND r.currency = NEW.currency
    ) THEN
        RAISE EXCEPTION 'Transfer wallets must have different owners and match the transfer currency.'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER check_transfer_wallets BEFORE INSERT OR UPDATE ON wallet_transfers
    FOR EACH ROW EXECUTE FUNCTION validate_transfer_wallets();

CREATE FUNCTION validate_transfer_entry() RETURNS trigger
LANGUAGE plpgsql SET search_path FROM CURRENT AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM wallet_transfers t JOIN wallets w ON w.id = NEW.wallet_id
        WHERE t.id = NEW.transfer_id AND t.amount = NEW.amount AND t.currency = w.currency
          AND ((NEW.transaction_type = 'DEBIT' AND w.id = t.sender_wallet_id)
            OR (NEW.transaction_type = 'CREDIT' AND w.id = t.receiver_wallet_id))
    ) THEN
        RAISE EXCEPTION 'Transfer entry does not match the wallet, direction, currency or amount.'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER check_transfer_entry AFTER INSERT OR UPDATE ON wallet_transactions
    FOR EACH ROW WHEN (NEW.transfer_id IS NOT NULL)
    EXECUTE FUNCTION validate_transfer_entry();

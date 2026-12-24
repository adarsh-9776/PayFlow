CREATE TABLE wallets (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    merchant_id UUID NOT NULL,
    currency VARCHAR(3) NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    balance NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (balance >= 0 AND balance <> 'NaN'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (merchant_id, currency)
);

CREATE TABLE wallet_transactions (
    id UUID PRIMARY KEY,
    wallet_id UUID NOT NULL REFERENCES wallets(id),
    transaction_type VARCHAR(6) NOT NULL CHECK (transaction_type IN ('CREDIT', 'DEBIT')),
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0 AND amount <> 'NaN'),
    resulting_balance NUMERIC(19,4) NOT NULL CHECK (resulting_balance >= 0 AND resulting_balance <> 'NaN'),
    idempotency_key VARCHAR(255) NOT NULL CHECK (btrim(idempotency_key) <> ''),
    created_at TIMESTAMPTZ NOT NULL,
    sequence_number BIGINT GENERATED ALWAYS AS IDENTITY,
    UNIQUE (wallet_id, idempotency_key)
);

CREATE UNIQUE INDEX wallet_history_order ON wallet_transactions (wallet_id, sequence_number DESC);

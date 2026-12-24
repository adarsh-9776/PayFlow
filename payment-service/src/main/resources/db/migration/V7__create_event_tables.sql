CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(20) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    payload TEXT NOT NULL CHECK (jsonb_typeof(payload::jsonb) = 'object'),
    status VARCHAR(12) NOT NULL CHECK (status IN ('PENDING', 'PUBLISHED')),
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_retry_at TIMESTAMPTZ,
    last_error VARCHAR(80),
    -- Each aggregate in version 1 has exactly one possible terminal outcome.
    UNIQUE (aggregate_type, aggregate_id),
    CHECK ((aggregate_type = 'PAYMENT' AND event_type IN ('PAYMENT_SUCCEEDED', 'PAYMENT_FAILED'))
        OR (aggregate_type = 'REFUND' AND event_type = 'REFUND_COMPLETED')
        OR (aggregate_type = 'WALLET_TRANSFER' AND event_type = 'WALLET_TRANSFER_COMPLETED')),
    CHECK ((status = 'PENDING' AND published_at IS NULL AND next_retry_at IS NOT NULL
            AND next_retry_at >= created_at
            AND ((attempts = 0 AND last_error IS NULL)
                OR (attempts > 0 AND last_error IS NOT NULL AND btrim(last_error) <> '')))
        OR (status = 'PUBLISHED' AND published_at IS NOT NULL AND published_at >= created_at
            AND next_retry_at IS NULL AND last_error IS NULL AND attempts > 0))
);

CREATE INDEX outbox_ready ON outbox_events (next_retry_at, id) WHERE status = 'PENDING';

CREATE TABLE processed_events (
    consumer_group VARCHAR(255) NOT NULL CHECK (btrim(consumer_group) <> ''),
    event_id UUID NOT NULL,
    event_type VARCHAR(40) NOT NULL CHECK (event_type IN
        ('PAYMENT_SUCCEEDED', 'PAYMENT_FAILED', 'REFUND_COMPLETED', 'WALLET_TRANSFER_COMPLETED')),
    schema_version INTEGER NOT NULL CHECK (schema_version = 1),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (consumer_group, event_id)
);

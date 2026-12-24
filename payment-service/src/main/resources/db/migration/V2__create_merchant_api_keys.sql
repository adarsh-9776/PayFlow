CREATE TABLE merchant_api_keys (
    merchant_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    key_hash VARCHAR(64) NOT NULL UNIQUE,
    CONSTRAINT valid_key_hash CHECK (key_hash ~ '^[0-9a-f]{64}$')
);

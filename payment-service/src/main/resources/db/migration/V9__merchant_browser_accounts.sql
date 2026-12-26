CREATE TABLE merchant_accounts (
    merchant_id UUID PRIMARY KEY,
    username VARCHAR(64) NOT NULL UNIQUE CHECK (username ~ '^[a-z0-9][a-z0-9._-]{2,63}$'),
    password_hash VARCHAR(96) NOT NULL CHECK (password_hash ~ '^[0-9a-f]{96}$'),
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    session_version UUID NOT NULL DEFAULT gen_random_uuid()
);

-- Revoke all sessions on a password reset, identity change or account suspension.
CREATE FUNCTION revoke_merchant_sessions() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.merchant_id IS DISTINCT FROM OLD.merchant_id THEN
        RAISE EXCEPTION 'Merchant ownership cannot be reassigned.' USING ERRCODE = '23514';
    END IF;
    NEW.session_version := gen_random_uuid();
    RETURN NEW;
END;
$$;

CREATE TRIGGER merchant_account_changed BEFORE UPDATE ON merchant_accounts
FOR EACH ROW EXECUTE FUNCTION revoke_merchant_sessions();

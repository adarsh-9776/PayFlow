CREATE INDEX payments_merchant_history ON payments (merchant_id, created_at DESC, id DESC);

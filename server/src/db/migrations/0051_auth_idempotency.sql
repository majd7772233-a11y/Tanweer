-- 0051_auth_idempotency.sql
-- Idempotency records for safe client retries on account registration
CREATE TABLE IF NOT EXISTS auth_idempotency_keys (
    route TEXT NOT NULL,
    idempotency_key TEXT NOT NULL,
    request_hash TEXT NOT NULL,
    status TEXT NOT NULL CHECK(status IN ('PROCESSING', 'COMPLETED')),
    response_status INTEGER,
    encrypted_response_payload TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    PRIMARY KEY (route, idempotency_key)
);

CREATE INDEX IF NOT EXISTS idx_auth_idempotency_expires ON auth_idempotency_keys(expires_at);

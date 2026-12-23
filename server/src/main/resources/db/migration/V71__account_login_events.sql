-- Successful session issuance only. No provider identifiers, tokens or raw request headers.
CREATE TABLE account_login_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    method TEXT NOT NULL CHECK (method IN ('PHONE', 'EMAIL', 'GOOGLE')),
    registration BOOLEAN NOT NULL,
    ip INET
);

CREATE INDEX login_events_user_time ON account_login_events (user_id, occurred_at DESC, id DESC);
CREATE INDEX login_events_ip_time ON account_login_events (ip, occurred_at DESC, user_id) WHERE ip IS NOT NULL;
CREATE INDEX login_events_expiry ON account_login_events (occurred_at);

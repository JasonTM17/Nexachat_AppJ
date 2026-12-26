-- V108: Browser Web Push (RFC 8291 aes128gcm + RFC 8292 VAPID) subscriptions.
-- Additive only: zero changes to existing tables.

CREATE TABLE IF NOT EXISTS web_push_subscriptions (
    id UUID PRIMARY KEY,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    endpoint TEXT NOT NULL,
    p256dh VARCHAR(255) NOT NULL,
    auth_secret VARCHAR(255) NOT NULL,
    user_agent VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_used_at TIMESTAMPTZ,
    CONSTRAINT uq_web_push_user_endpoint UNIQUE (user_id, endpoint)
);

CREATE INDEX IF NOT EXISTS idx_web_push_subscriptions_user_id
    ON web_push_subscriptions (user_id, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_web_push_subscriptions_endpoint
    ON web_push_subscriptions (endpoint);

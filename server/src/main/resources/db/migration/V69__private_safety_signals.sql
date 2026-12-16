-- Only an opaque reference and a closed category cross the staff API.
CREATE TABLE safety_signals (
    message_id UUID PRIMARY KEY REFERENCES messages(id) ON DELETE CASCADE,
    reference UUID NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    category VARCHAR(32) NOT NULL CHECK (category IN (
        'SELF_HARM', 'THREAT_VIOLENCE', 'SCAM_PHISHING', 'CREDENTIAL_SHARING',
        'ID_NUMBER', 'MINOR_SOLICITATION', 'DOXXING', 'CUSTOM')),
    edited_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_safety_signals_recent ON safety_signals (created_at DESC, reference);

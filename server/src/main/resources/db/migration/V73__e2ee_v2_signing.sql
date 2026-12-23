-- E2EE v2 (sender-authenticated text): each device may publish an Ed25519
-- signing key next to its X25519 encryption key. Conversations record which
-- protocol version new sends must use (1 = existing E2EE_V1, 2 = signed V2).
ALTER TABLE e2ee_devices
    ADD COLUMN signing_public_key BYTEA NULL
    CONSTRAINT chk_e2ee_devices_signing_key
        CHECK (signing_public_key IS NULL OR octet_length(signing_public_key) = 32);

ALTER TABLE conversations
    ADD COLUMN e2ee_version SMALLINT NOT NULL DEFAULT 1
    CONSTRAINT chk_conversations_e2ee_version CHECK (e2ee_version IN (1, 2));

ALTER TABLE messages DROP CONSTRAINT chk_messages_encryption;
ALTER TABLE messages
    ADD CONSTRAINT chk_messages_encryption
        CHECK (encryption IS NULL OR encryption IN ('E2EE_V1', 'E2EE_V2'));

-- V2 envelopes carry a sender-authenticated ciphertext prefix, and a V2 row
-- can never exist without envelopes (the existing pair check already says
-- encryption/envelopes are both NULL or both non-NULL).
-- Recall and expiry erase the body while retaining the encryption marker.
ALTER TABLE messages
    ADD CONSTRAINT chk_messages_e2ee_v2_prefix
        CHECK (encryption IS DISTINCT FROM 'E2EE_V2'
               OR (deleted_at IS NOT NULL AND content IS NULL)
               OR (content IS NOT NULL AND content LIKE 'e2ee2:%'));

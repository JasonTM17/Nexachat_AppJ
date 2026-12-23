-- V96: structured moderation notices (category, optional custom user-facing text).
--
-- Existing rows keep their stored body verbatim (category LEGACY). New rows
-- record the warning context (ACCOUNT or MESSAGE) and an optional operator
-- authored user-facing message, so standard notices can be rendered in the
-- recipient's language without storing or leaking the internal audit reason.

ALTER TABLE user_notices
    ADD COLUMN category VARCHAR(16) NOT NULL DEFAULT 'LEGACY',
    ADD COLUMN user_message VARCHAR(500),
    ADD CONSTRAINT chk_user_notices_category
        CHECK (category IN ('LEGACY', 'ACCOUNT', 'MESSAGE')),
    ADD CONSTRAINT chk_user_notices_legacy_message
        CHECK (category <> 'LEGACY' OR user_message IS NULL),
    ADD CONSTRAINT chk_user_notices_user_message_nonblank
        CHECK (user_message IS NULL OR btrim(user_message) <> '');

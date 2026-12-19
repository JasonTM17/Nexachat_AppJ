-- V81: reference-only content safety signals for public feed posts and comments,
-- and allow any normalized emoji reaction on comments (matching post reactions).
CREATE TABLE content_safety_signals (
    reference   UUID         PRIMARY KEY,
    source_type VARCHAR(16)  NOT NULL CHECK (source_type IN ('POST', 'COMMENT')),
    source_id   UUID         NOT NULL,
    user_id     UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    category    VARCHAR(40)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_content_safety_signals_source UNIQUE (source_type, source_id)
);

CREATE INDEX idx_content_safety_signals_recent
    ON content_safety_signals (created_at DESC);
CREATE INDEX idx_content_safety_signals_user
    ON content_safety_signals (user_id, created_at DESC);

ALTER TABLE public_comment_reactions DROP CONSTRAINT IF EXISTS public_comment_reactions_emoji_check;
ALTER TABLE public_comment_reactions ADD CONSTRAINT public_comment_reactions_emoji_length
    CHECK (char_length(emoji) BETWEEN 1 AND 16);

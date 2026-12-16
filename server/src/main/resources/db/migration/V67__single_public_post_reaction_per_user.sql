-- V67: at most one reaction per user per public feed post.
--
-- V43 allowed a user to hold up to eight distinct emoji reactions on one post
-- (the API capped the ninth). Product now requires radio-style selection:
-- choosing another emoji replaces the existing one. Before enforcing the rule
-- in the schema, collapse legacy multi-reaction rows to the newest reaction
-- for each (post_id, user_id), using the emoji as a deterministic tie-breaker
-- when timestamps are equal.
DELETE FROM public_post_reactions older
USING public_post_reactions newer
WHERE older.post_id = newer.post_id
  AND older.user_id = newer.user_id
  AND (older.created_at, older.emoji) < (newer.created_at, newer.emoji);

ALTER TABLE public_post_reactions
    ADD CONSTRAINT uq_public_post_reactions_post_user UNIQUE (post_id, user_id);

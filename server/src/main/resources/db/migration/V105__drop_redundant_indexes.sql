-- V105: drop nine redundant btree indexes that duplicate a wider, unique or
-- constraint-backed index with the same leading columns. Regular DROP INDEX
-- matches V82/V85/V103/V104 (CONCURRENTLY is not permitted inside Flyway's
-- transactional migrations). Every drop is idempotent.
--
-- 1. message_attachments(message_id) is a prefix of idx_att_msg_id
--    (message_id, id) from V103.
DROP INDEX IF EXISTS idx_att_msg;
-- 2. conversation_members(user_id) is a prefix of idx_conversation_members_inbox
--    (user_id, archived, pinned DESC) from V85.
DROP INDEX IF EXISTS idx_members_user;
-- 3. message_alerts(created_at DESC) is a prefix of idx_message_alerts_created_id
--    (created_at DESC, id DESC) from V89.
DROP INDEX IF EXISTS message_alerts_created_idx;
-- 4. group_invite_links(token_hash) duplicates the UNIQUE constraint on
--    token_hash from V20.
DROP INDEX IF EXISTS idx_group_invite_links_token_hash;
-- 5. public_post_images(image_id) duplicates the UNIQUE constraint on image_id
--    from V62.
DROP INDEX IF EXISTS idx_public_post_images_image;
-- 6. public_comments(author_id) is a prefix of uq_public_comments_client
--    (author_id, client_comment_id) from V43.
DROP INDEX IF EXISTS idx_public_comments_author;
-- 7. rag_ask_cache(conversation_id, model) is a prefix of
--    uq_rag_ask_cache_question (conversation_id, model, question_hash) from V9.
DROP INDEX IF EXISTS idx_rag_ask_cache_conversation;
-- 8. user_identities(user_id) is a prefix of uq_user_identities_user_provider
--    (user_id, provider) from V28/V45.
DROP INDEX IF EXISTS idx_user_identities_user;
-- 9. bots(username, id) is covered by bots_username_key UNIQUE (username) and
--    the partial idx_bots_active_username_id (username, id) from V100 used by
--    the available-bot discovery/catalog queries.
DROP INDEX IF EXISTS idx_bots_username_id;

-- V103: indexes aligned with ArchiveRepository media, file and link queries.
-- Additive-only. Regular CREATE INDEX matches V82/V85 (CONCURRENTLY is not
-- permitted inside Flyway's transactional migrations).

-- Media and file archive scans: live, plaintext, non-AUDIO messages ordered by
-- (conversation_id, seq DESC).
CREATE INDEX IF NOT EXISTS idx_msg_conv_archive_seq
    ON messages (conversation_id, seq DESC)
    WHERE deleted_at IS NULL
      AND encryption IS NULL
      AND type <> 'AUDIO';

-- Supports the (message_id, id) attachment join and tie-breaker ordering.
CREATE INDEX IF NOT EXISTS idx_att_msg_id
    ON message_attachments (message_id, id);

-- Link archive scan: partial index aligned with ArchiveRepository.findLinkMessagePage.
-- Matches the exact immutable ~* regex predicate ('https{0,1}://') on TEXT rows.
CREATE INDEX IF NOT EXISTS idx_msg_conv_archive_links_seq
    ON messages (conversation_id, seq DESC)
    WHERE deleted_at IS NULL
      AND encryption IS NULL
      AND type = 'TEXT'
      AND content IS NOT NULL
      AND content ~* 'https{0,1}://';

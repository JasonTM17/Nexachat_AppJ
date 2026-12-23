ALTER TABLE account_notes DROP CONSTRAINT account_notes_audience_check;

ALTER TABLE account_notes ADD CONSTRAINT account_notes_audience_check
    CHECK (audience IN ('EVERYONE', 'FRIENDS', 'CLOSE_FRIENDS'));

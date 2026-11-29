CREATE TABLE account_notes (
    author_id UUID PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    id UUID NOT NULL UNIQUE,
    body VARCHAR(1024) NOT NULL,
    audience VARCHAR(20) NOT NULL CHECK (audience IN ('FRIENDS', 'CLOSE_FRIENDS')),
    revision INTEGER NOT NULL DEFAULT 1 CHECK (revision > 0),
    created_at TIMESTAMPTZ NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL CHECK (expires_at > created_at)
);

CREATE INDEX account_notes_expiry_idx ON account_notes (expires_at, author_id);

-- One ordered row represents both independent selections. Either contact
-- removal revokes both flags, including after the users add each other again.
CREATE TABLE notes_close_friends (
    first_id UUID NOT NULL,
    second_id UUID NOT NULL,
    first_selected BOOLEAN NOT NULL,
    second_selected BOOLEAN NOT NULL,
    PRIMARY KEY (first_id, second_id),
    CHECK (first_id < second_id),
    FOREIGN KEY (first_id, second_id) REFERENCES contacts (owner_id, contact_user_id) ON DELETE CASCADE,
    FOREIGN KEY (second_id, first_id) REFERENCES contacts (owner_id, contact_user_id) ON DELETE CASCADE
);

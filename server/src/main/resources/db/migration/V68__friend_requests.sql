-- The contacts table remains the source of truth for mutual friendships.
-- A closed row records only the cooldown, never the reason for closing.
CREATE TABLE friend_requests (
    sender_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    recipient_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at TIMESTAMPTZ,
    PRIMARY KEY (sender_id, recipient_id),
    CHECK (sender_id <> recipient_id)
);
CREATE UNIQUE INDEX friend_requests_pair
    ON friend_requests ((least(sender_id, recipient_id)), (greatest(sender_id, recipient_id)));
CREATE INDEX friend_requests_recipient ON friend_requests (recipient_id, sender_id);

CREATE TABLE hidden_friend_suggestions (
    viewer_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    peer_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    PRIMARY KEY (viewer_id, peer_id),
    CHECK (viewer_id <> peer_id)
);
CREATE INDEX hidden_friend_suggestions_peer ON hidden_friend_suggestions (peer_id);

ALTER TABLE activity_notifications DROP CONSTRAINT activity_notifications_kind_check;
ALTER TABLE activity_notifications ADD CONSTRAINT activity_notifications_kind_check
    CHECK (kind IN ('POST_REACTION', 'POST_COMMENT', 'NOTE_REPLY', 'CONTACT_ADDED',
                    'FRIEND_REQUEST', 'FRIEND_ACCEPTED'));

-- Existing posts have always been visible to all eligible signed-in users.
ALTER TABLE public_posts ADD COLUMN audience varchar(16) NOT NULL DEFAULT 'EVERYONE'
    CONSTRAINT public_posts_audience_check CHECK (audience IN ('EVERYONE', 'FRIENDS', 'ONLY_ME'));

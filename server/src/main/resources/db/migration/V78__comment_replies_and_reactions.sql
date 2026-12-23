-- New replies always target an existing comment. Purging a parent preserves the reply.
ALTER TABLE public_comments ADD COLUMN parent_comment_id UUID;
ALTER TABLE public_comments ADD CONSTRAINT fk_comment_parent
    FOREIGN KEY (parent_comment_id) REFERENCES public_comments(id) ON DELETE SET NULL;
CREATE INDEX idx_comment_parent ON public_comments(parent_comment_id) WHERE parent_comment_id IS NOT NULL;

CREATE TABLE public_comment_reactions (
    comment_id UUID NOT NULL REFERENCES public_comments(id) ON DELETE CASCADE,
    user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    emoji TEXT NOT NULL CHECK (emoji IN ('👍','❤️','😂','😮','😢','🙏')),
    PRIMARY KEY (comment_id, user_id)
);
CREATE INDEX idx_comment_reactions_user ON public_comment_reactions(user_id);

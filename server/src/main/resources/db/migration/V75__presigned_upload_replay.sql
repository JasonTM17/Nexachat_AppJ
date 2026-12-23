-- Physical storage keys are unique per attempt. Only successful transactions
-- bind the signed upload ID. Existing and ordinary uploads remain untouched.
ALTER TABLE message_attachments ADD COLUMN presign_upload_id UUID;
ALTER TABLE public_images ADD COLUMN presign_upload_id UUID;

CREATE UNIQUE INDEX uq_attachment_presign_upload ON message_attachments (presign_upload_id)
    WHERE presign_upload_id IS NOT NULL;
CREATE UNIQUE INDEX uq_feed_presign_upload ON public_images (presign_upload_id)
    WHERE presign_upload_id IS NOT NULL;

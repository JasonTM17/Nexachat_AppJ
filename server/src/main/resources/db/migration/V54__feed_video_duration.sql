-- Existing uploads retain their normal feed playback without guessing a duration.
ALTER TABLE public_images ADD COLUMN video_duration_ms INTEGER;

ALTER TABLE public_images ADD CONSTRAINT public_images_video_duration_valid
    CHECK (video_duration_ms IS NULL OR (mime_type = 'video/mp4' AND video_duration_ms > 0));

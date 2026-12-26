-- Opt-in switch for non-essential email notifications (app release updates,
-- admin announcements, and welcome emails). OFF by default for all existing
-- and new accounts; user-initiated security/OTP emails always send.
ALTER TABLE users
    ADD COLUMN IF NOT EXISTS email_notifications_enabled BOOLEAN NOT NULL DEFAULT FALSE;

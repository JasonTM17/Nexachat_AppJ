-- V83: track the last Android app update version announced via FCM topic.
--
-- A single row makes release-announcement pushes idempotent across server
-- restarts and failover replicas: only a strictly higher version code is
-- announced, and the marker advances only after FCM confirms the send.

CREATE TABLE app_update_announcements (
    id                      SMALLINT    PRIMARY KEY DEFAULT 1 CHECK (id = 1),
    announced_version_code  INTEGER     NOT NULL DEFAULT 0 CHECK (announced_version_code >= 0),
    announced_at            TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO app_update_announcements (id, announced_version_code) VALUES (1, 0);

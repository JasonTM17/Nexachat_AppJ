-- V91: admin audit governance and data-subject / operations tooling.
--
--  1. Tamper-evident hash chain on the append-only admin_audit_log
--     (prev_hash / row_hash, backfilled deterministically in id order).
--     Existing UPDATE/DELETE triggers stay intact; inserts serialize on a
--     transaction-scoped advisory lock so the chain is contiguous in id order.
--  2. Asynchronous audit export jobs (admin_audit_exports).
--  3. Per-user saved audit filters (admin_audit_saved_views).
--  4. Retention/archive governance policy (admin_audit_governance, single row)
--     and immutable archive snapshot batches (admin_audit_archive_batches).
--     The source audit log stays append-only; purging expired source rows is
--     an owner/DBA action outside the application.
--  5. Admin notification test-push / broadcast history
--     (admin_broadcast_history).

-- ------------------------------------------------- 1. audit hash chain ----
CREATE OR REPLACE FUNCTION admin_audit_hash(
    p_prev        text,
    p_id          bigint,
    p_actor_id    uuid,
    p_actor_role  text,
    p_action      text,
    p_target_type text,
    p_target_id   text,
    p_reason      text,
    p_detail      jsonb,
    p_ip          text,
    p_created_at  timestamptz
) RETURNS text AS $$
    SELECT encode(digest(
        p_prev
        || '|' || p_id::text
        || '|' || p_actor_id::text
        || '|' || p_actor_role
        || '|' || p_action
        || '|' || p_target_type
        || '|' || COALESCE(p_target_id, '')
        || '|' || COALESCE(p_reason, '')
        || '|' || COALESCE(p_detail::text, '')
        || '|' || COALESCE(p_ip, '')
        || '|' || to_char(p_created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"'),
        'sha256'), 'hex');
$$ LANGUAGE sql;

ALTER TABLE admin_audit_log ADD COLUMN prev_hash CHAR(64);
ALTER TABLE admin_audit_log ADD COLUMN row_hash CHAR(64);

-- Deterministic backfill in id order. The append-only UPDATE trigger is
-- suspended only for this migration and re-enabled before the transaction ends.
ALTER TABLE admin_audit_log DISABLE TRIGGER admin_audit_log_no_update;
DO $$
DECLARE
    r record;
    v_prev text := repeat('0', 64);
    v_hash text;
BEGIN
    FOR r IN SELECT * FROM admin_audit_log ORDER BY id LOOP
        v_hash := admin_audit_hash(v_prev, r.id, r.actor_id, r.actor_role, r.action,
            r.target_type, r.target_id, r.reason, r.detail, r.ip, r.created_at);
        UPDATE admin_audit_log SET prev_hash = v_prev, row_hash = v_hash WHERE id = r.id;
        v_prev := v_hash;
    END LOOP;
END $$;
ALTER TABLE admin_audit_log ENABLE TRIGGER admin_audit_log_no_update;

ALTER TABLE admin_audit_log ALTER COLUMN prev_hash SET NOT NULL;
ALTER TABLE admin_audit_log ALTER COLUMN row_hash SET NOT NULL;

CREATE OR REPLACE FUNCTION admin_audit_log_chain_insert() RETURNS trigger AS $$
DECLARE
    v_prev text;
BEGIN
    -- Held until the inserting transaction commits or rolls back, so the next
    -- writer observes this row as the committed chain tip.
    PERFORM pg_advisory_xact_lock(2530091);
    SELECT row_hash INTO v_prev FROM admin_audit_log ORDER BY id DESC LIMIT 1;
    IF v_prev IS NULL THEN
        v_prev := repeat('0', 64);
    END IF;
    NEW.prev_hash := v_prev;
    NEW.row_hash := admin_audit_hash(v_prev, NEW.id, NEW.actor_id, NEW.actor_role, NEW.action,
        NEW.target_type, NEW.target_id, NEW.reason, NEW.detail, NEW.ip, NEW.created_at);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER admin_audit_log_chain_insert
    BEFORE INSERT ON admin_audit_log
    FOR EACH ROW EXECUTE FUNCTION admin_audit_log_chain_insert();

-- ------------------------------------------------ 2. async exports --------
CREATE TABLE admin_audit_exports (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    requested_by   UUID        NOT NULL,
    filters        JSONB       NOT NULL DEFAULT '{}'::jsonb,
    purpose        TEXT        NOT NULL,
    status         VARCHAR(16) NOT NULL DEFAULT 'QUEUED' CHECK (status IN
        ('QUEUED', 'RUNNING', 'READY', 'FAILED', 'EXPIRED')),
    max_rows       INTEGER     NOT NULL DEFAULT 100000 CHECK (max_rows BETWEEN 1 AND 100000),
    row_count      INTEGER     NOT NULL DEFAULT 0,
    total_rows     INTEGER     NOT NULL DEFAULT 0,
    processed_rows INTEGER     NOT NULL DEFAULT 0,
    content        TEXT,
    byte_size      BIGINT,
    error          TEXT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    started_at     TIMESTAMPTZ,
    finished_at    TIMESTAMPTZ,
    expires_at     TIMESTAMPTZ
);
CREATE INDEX admin_audit_exports_requester_idx
    ON admin_audit_exports (requested_by, created_at DESC);
CREATE INDEX admin_audit_exports_queue_idx
    ON admin_audit_exports (status, created_at)
    WHERE status IN ('QUEUED', 'RUNNING');
CREATE INDEX admin_audit_exports_expiry_idx
    ON admin_audit_exports (expires_at)
    WHERE status = 'READY';

-- ------------------------------------------------ 3. saved views ----------
CREATE TABLE admin_audit_saved_views (
    id         UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id    UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name       VARCHAR(100) NOT NULL,
    filters    JSONB        NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT admin_audit_saved_views_user_name_key UNIQUE (user_id, name)
);
CREATE INDEX admin_audit_saved_views_user_idx
    ON admin_audit_saved_views (user_id, updated_at DESC);

-- ------------------------------------------------ 4. governance -----------
CREATE TABLE admin_audit_governance (
    id                 SMALLINT PRIMARY KEY CHECK (id = 1),
    retention_days     INTEGER     NOT NULL CHECK (retention_days BETWEEN 1 AND 3650),
    archive_enabled    BOOLEAN     NOT NULL DEFAULT FALSE,
    archive_after_days INTEGER     NOT NULL CHECK (archive_after_days BETWEEN 1 AND 3650),
    revision           BIGINT      NOT NULL DEFAULT 1,
    updated_by         UUID,
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT admin_audit_governance_archive_before_retention
        CHECK (archive_after_days <= retention_days)
);
INSERT INTO admin_audit_governance
    (id, retention_days, archive_enabled, archive_after_days, revision)
VALUES (1, 365, FALSE, 90, 1)
ON CONFLICT (id) DO NOTHING;

-- Archive batches are append-only snapshots (JSONL content + manifest hash).
-- Source admin_audit_log rows are never deleted here because V36 forbids DELETE;
-- an operator/DBA may purge source rows only after applying an external
-- retention policy against these attested snapshots.
CREATE TABLE admin_audit_archive_batches (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    requested_by  UUID        NOT NULL,
    from_id       BIGINT      NOT NULL,
    to_id         BIGINT      NOT NULL,
    row_count     INTEGER     NOT NULL,
    manifest_hash CHAR(64)    NOT NULL,
    content       TEXT        NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ
);
CREATE INDEX admin_audit_archive_batches_created_idx
    ON admin_audit_archive_batches (created_at DESC);

CREATE OR REPLACE FUNCTION admin_audit_archive_batches_immutable() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'admin_audit_archive_batches is append-only';
END;
$$ LANGUAGE plpgsql;
CREATE TRIGGER admin_audit_archive_batches_no_update
    BEFORE UPDATE ON admin_audit_archive_batches
    FOR EACH ROW EXECUTE FUNCTION admin_audit_archive_batches_immutable();
CREATE TRIGGER admin_audit_archive_batches_no_delete
    BEFORE DELETE ON admin_audit_archive_batches
    FOR EACH ROW EXECUTE FUNCTION admin_audit_archive_batches_immutable();

-- ------------------------------------------------ 5. broadcast history ----
CREATE TABLE admin_broadcast_history (
    id             UUID PRIMARY KEY,
    kind           VARCHAR(32)  NOT NULL,
    requested_by   UUID         NOT NULL,
    target_user_id UUID,
    title          VARCHAR(120) NOT NULL,
    body           VARCHAR(500) NOT NULL,
    reason         TEXT         NOT NULL,
    status         VARCHAR(16)  NOT NULL CHECK (status IN
        ('SENT', 'PARTIAL', 'NO_DEVICES', 'FAILED')),
    device_count   INTEGER      NOT NULL DEFAULT 0,
    accepted_count INTEGER      NOT NULL DEFAULT 0,
    detail         JSONB,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX admin_broadcast_history_created_idx
    ON admin_broadcast_history (created_at DESC);
CREATE INDEX admin_broadcast_history_target_idx
    ON admin_broadcast_history (target_user_id, created_at DESC);
CREATE INDEX admin_broadcast_history_requester_idx
    ON admin_broadcast_history (requested_by, created_at DESC);

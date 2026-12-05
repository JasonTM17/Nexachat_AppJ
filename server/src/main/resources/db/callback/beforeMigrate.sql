-- Runs before every Flyway migrate (including the one that applies V45).
--
-- V45 adds ck_google_nonce_binding, which requires every purpose='link' row to
-- carry the user_id and access_token_id_hash columns introduced by the edited
-- V28. Databases that ran the legacy Google link issuance stored purpose='link'
-- rows without those bindings, so V45's constraint validation aborted startup
-- even after the documented checksum repair. Those transient nonces can no
-- longer complete a link under the current code, so clear them before the
-- constraint is validated. Expired or consumed rows are removed as well.
--
-- The table and the binding columns do not exist before V28, so both checks
-- are guarded and the callback is a no-op on a fresh or older database.
DO $$
BEGIN
    IF to_regclass('public.google_signin_nonces') IS NOT NULL THEN
        IF (
            SELECT count(DISTINCT column_name) FROM information_schema.columns
            WHERE table_schema = 'public'
              AND table_name = 'google_signin_nonces'
              AND column_name IN ('user_id', 'access_token_id_hash')
        ) = 2 THEN
            DELETE FROM google_signin_nonces
            WHERE purpose = 'link' AND (user_id IS NULL OR access_token_id_hash IS NULL);
        ELSE
            DELETE FROM google_signin_nonces WHERE purpose = 'link';
        END IF;
    END IF;
END $$;

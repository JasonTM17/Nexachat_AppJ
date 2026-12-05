"""Guard the beforeMigrate repair that lets V45 validate the nonce constraint."""

from __future__ import annotations

import unittest
from pathlib import Path

CALLBACK = (
    Path(__file__).resolve().parents[2]
    / "server/src/main/resources/db/callback/beforeMigrate.sql"
)


class BeforeMigrateCallbackTest(unittest.TestCase):
    def setUp(self) -> None:
        self.sql = CALLBACK.read_text(encoding="utf-8")

    def test_stays_guarded_for_databases_without_the_table(self) -> None:
        self.assertIn("to_regclass('public.google_signin_nonces')", self.sql)
        self.assertIn("information_schema.columns", self.sql)
        self.assertIn("('user_id', 'access_token_id_hash')", self.sql)

    def test_only_unusable_link_nonces_are_deleted(self) -> None:
        self.assertIn("purpose = 'link'", self.sql)
        self.assertIn("user_id IS NULL OR access_token_id_hash IS NULL", self.sql)
        self.assertNotIn("purpose = 'signin' AND", self.sql)

    def test_migration_files_are_not_touched(self) -> None:
        migration = (
            Path(__file__).resolve().parents[2]
            / "server/src/main/resources/db/migration/V45__repair_applied_migration_drift.sql"
        )
        self.assertNotIn("DELETE FROM google_signin_nonces", migration.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

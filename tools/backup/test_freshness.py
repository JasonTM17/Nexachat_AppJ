"""Unit tests for tools/backup/verify_freshness.py."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from datetime import datetime, timezone
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import verify_freshness  # noqa: E402

NOW = datetime(2026, 12, 23, 12, 0, 0, tzinfo=timezone.utc)


def _write_bundle(directory: Path, created_at: str, *, complete: bool = True) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    (directory / "manifest.json").write_text(
        json.dumps({"format_version": 1, "created_at": created_at}), encoding="utf-8"
    )
    if complete:
        (directory / "complete.marker").write_text(created_at + "\n", encoding="utf-8")


class FreshnessVerificationTests(unittest.TestCase):
    def test_picks_latest_completed_bundle_and_reports_fresh(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_bundle(root / "older", "2026-12-20T00:00:00Z")
            _write_bundle(root / "newest", "2026-12-23T06:00:00Z")
            _write_bundle(root / "incomplete", "2026-12-23T11:00:00Z", complete=False)
            (root / "restore-drill.json").write_text(
                json.dumps({"drilledAt": "2026-12-10T09:00:00Z"}), encoding="utf-8"
            )

            summary, code = verify_freshness.inspect(root, now=NOW)

            self.assertEqual(code, 0)
            self.assertEqual(summary["status"], "OK")
            self.assertEqual(summary["latestBundle"], "newest")
            self.assertEqual(summary["ageHours"], 6.0)
            self.assertFalse(summary["stale"])
            self.assertEqual(summary["restoreDrill"]["status"], "OK")
            self.assertNotIn(str(root), json.dumps(summary))

    def test_stale_manifest_and_missing_drill_fail_with_code_2(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_bundle(root / "prod-old", "2026-12-22T10:00:00Z")

            summary, code = verify_freshness.inspect(root, now=NOW)

            self.assertEqual(code, 2)
            self.assertEqual(summary["status"], "STALE")
            self.assertEqual(summary["ageHours"], 26.0)
            self.assertTrue(summary["stale"])
            self.assertEqual(summary["restoreDrill"]["status"], "ABSENT")

    def test_missing_manifest_and_unreadable_directory(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            summary, code = verify_freshness.inspect(root, now=NOW)
            self.assertEqual(code, 2)
            self.assertEqual(summary["status"], "MISSING")
            self.assertTrue(summary["stale"])

            missing, missing_code = verify_freshness.inspect(root / "nope", now=NOW)
            self.assertEqual(missing_code, 1)
            self.assertFalse(missing["configured"])
            self.assertEqual(missing["status"], "UNKNOWN")

    def test_restore_drill_stale_invalid_and_allow_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            _write_bundle(root / "prod", "2026-12-23T06:00:00Z")
            drill = root / "drill.json"
            drill.write_text(json.dumps({"drilledAt": "2026-08-01T00:00:00Z"}), encoding="utf-8")

            stale, code = verify_freshness.inspect(
                root, restore_drill_file=str(drill), now=NOW
            )
            self.assertEqual(code, 0)
            self.assertEqual(stale["restoreDrill"]["status"], "STALE")
            self.assertTrue(stale["restoreDrill"]["stale"])

            # CLI fails on stale/missing drill unless explicitly allowed.
            self.assertEqual(
                verify_freshness.main(
                    [
                        "--backup-dir",
                        str(root),
                        "--restore-drill-file",
                        str(drill),
                        "--now",
                        "2026-12-23T12:00:00Z",
                    ]
                ),
                2,
            )
            self.assertEqual(
                verify_freshness.main(
                    [
                        "--backup-dir",
                        str(root),
                        "--allow-missing-restore-drill",
                        "--now",
                        "2026-12-23T12:00:00Z",
                    ]
                ),
                0,
            )

            drill.write_text(json.dumps({"drilledAt": "not-a-date"}), encoding="utf-8")
            invalid, _ = verify_freshness.inspect(
                root, restore_drill_file=str(drill), now=NOW
            )
            self.assertEqual(invalid["restoreDrill"]["status"], "INVALID")


if __name__ == "__main__":
    unittest.main()

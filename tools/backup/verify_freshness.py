#!/usr/bin/env python3
"""Verify backup manifest freshness and restore-drill evidence (read-only).

The Admin Ops/Release status endpoint reads the same directory/evidence
conventions. This helper is intended for an external scheduler or operator host
so a missed backup or stale restore drill can fail a job without exposing
secret values or absolute host paths.

Exit codes:
  0  latest completed bundle is fresh, and restore-drill evidence is OK
     (or missing/stale when --allow-missing-restore-drill is passed)
  1  configuration/usage error (unset or unreadable backup directory)
  2  backup missing/stale or restore-drill evidence absent/stale/invalid
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

MANIFEST_NAME = "manifest.json"
COMPLETE_MARKER = "complete.marker"
DRILL_NAME = "restore-drill.json"
DRILL_TIME_FIELDS = ("drilledAt", "drilled_at", "restoredAt", "restored_at")


def _parse_instant(value: Any) -> datetime | None:
    if not isinstance(value, str) or not value.strip():
        return None
    text = value.strip()
    if text.endswith("Z"):
        text = text[:-1] + "+00:00"
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed.astimezone(timezone.utc)


def _bundle_candidate(bundle_dir: Path, bundle_name: str) -> tuple[str, datetime] | None:
    manifest_path = bundle_dir / MANIFEST_NAME
    marker_path = bundle_dir / COMPLETE_MARKER
    if not (manifest_path.is_file() and marker_path.is_file()):
        return None
    try:
        payload = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return None
    created_at = _parse_instant(payload.get("created_at") if isinstance(payload, dict) else None)
    if created_at is None:
        return None
    return bundle_name, created_at


def _completed_bundles(backup_dir: Path) -> list[tuple[str, datetime]]:
    bundles: list[tuple[str, datetime]] = []
    direct = _bundle_candidate(backup_dir, backup_dir.name or "bundle")
    if direct is not None:
        bundles.append(direct)
    try:
        children = sorted(backup_dir.iterdir(), key=lambda path: path.name)
    except OSError:
        return bundles
    for child in children:
        if not child.is_dir() or child.name.startswith("."):
            continue
        candidate = _bundle_candidate(child, child.name)
        if candidate is not None:
            bundles.append(candidate)
    return bundles


def _inspect_restore_drill(
    backup_dir: Path,
    explicit_drill_file: str | None,
    now: datetime,
    max_age_days: float,
) -> dict[str, Any]:
    if explicit_drill_file and explicit_drill_file.strip():
        drill_path = Path(explicit_drill_file.strip())
    else:
        drill_path = backup_dir / DRILL_NAME
    base = {
        "configured": True,
        "status": "ABSENT",
        "drilledAt": None,
        "ageDays": None,
        "stale": False,
    }
    if not drill_path.exists():
        return base
    if not drill_path.is_file():
        base["status"] = "UNREADABLE"
        return base
    try:
        payload = json.loads(drill_path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        base["status"] = "UNREADABLE"
        return base
    drilled_at = None
    if isinstance(payload, dict):
        for field in DRILL_TIME_FIELDS:
            drilled_at = _parse_instant(payload.get(field))
            if drilled_at is not None:
                break
    if drilled_at is None:
        base["status"] = "INVALID"
        return base
    age_days = max(0.0, (now - drilled_at).total_seconds() / 86400.0)
    stale = age_days > max_age_days
    return {
        "configured": True,
        "status": "STALE" if stale else "OK",
        "drilledAt": drilled_at.isoformat().replace("+00:00", "Z"),
        "ageDays": round(age_days, 2),
        "stale": stale,
    }


def inspect(
    backup_dir: Path,
    *,
    max_age_hours: float = 24.0,
    restore_drill_file: str | None = None,
    restore_drill_max_age_days: float = 90.0,
    now: datetime | None = None,
) -> tuple[dict[str, Any], int]:
    """Return (summary, exit_code) without printing or exposing absolute paths."""
    current = now or datetime.now(timezone.utc)
    if current.tzinfo is None:
        current = current.replace(tzinfo=timezone.utc)
    current = current.astimezone(timezone.utc)
    if not backup_dir.is_dir():
        return (
            {
                "configured": False,
                "status": "UNKNOWN",
                "detail": "unreadable_directory",
                "latestBundle": None,
                "latestManifestAt": None,
                "ageHours": None,
                "stale": False,
                "staleAfterHours": max_age_hours,
                "restoreDrill": {
                    "configured": False,
                    "status": "UNKNOWN",
                    "drilledAt": None,
                    "ageDays": None,
                    "stale": False,
                },
            },
            1,
        )
    drill = _inspect_restore_drill(backup_dir, restore_drill_file, current, restore_drill_max_age_days)
    bundles = _completed_bundles(backup_dir)
    if not bundles:
        return (
            {
                "configured": True,
                "status": "MISSING",
                "detail": "no_complete_manifest",
                "latestBundle": None,
                "latestManifestAt": None,
                "ageHours": None,
                "stale": True,
                "staleAfterHours": max_age_hours,
                "restoreDrill": drill,
            },
            2,
        )
    bundle_name, created_at = max(bundles, key=lambda item: (item[1], item[0]))
    age_hours = max(0.0, (current - created_at).total_seconds() / 3600.0)
    stale = age_hours > max_age_hours
    summary = {
        "configured": True,
        "status": "STALE" if stale else "OK",
        "detail": "manifest_older_than_threshold" if stale else "fresh",
        "latestBundle": bundle_name,
        "latestManifestAt": created_at.isoformat().replace("+00:00", "Z"),
        "ageHours": round(age_hours, 2),
        "stale": stale,
        "staleAfterHours": max_age_hours,
        "restoreDrill": drill,
    }
    return summary, (2 if stale else 0)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument(
        "--backup-dir",
        default=os.environ.get("NEXACHAT_OPS_BACKUP_DIR", ""),
        help="Directory containing completed bundle(s) (default: NEXACHAT_OPS_BACKUP_DIR).",
    )
    parser.add_argument("--max-age-hours", type=float, default=24.0)
    parser.add_argument(
        "--restore-drill-file",
        default=os.environ.get("NEXACHAT_OPS_RESTORE_DRILL_FILE"),
        help="Restore-drill evidence JSON (default: NEXACHAT_OPS_RESTORE_DRILL_FILE or <backup-dir>/restore-drill.json).",
    )
    parser.add_argument("--restore-drill-max-age-days", type=float, default=90.0)
    parser.add_argument("--now", help="Override current time (ISO-8601, for tests/replays).")
    parser.add_argument(
        "--allow-missing-restore-drill",
        action="store_true",
        help="Only fail on backup freshness; ignore restore-drill evidence status.",
    )
    args = parser.parse_args(argv)
    if not args.backup_dir or not args.backup_dir.strip():
        print(
            json.dumps(
                {"configured": False, "status": "UNKNOWN", "detail": "not_configured"},
                indent=2,
                sort_keys=True,
            )
        )
        return 1
    now = None
    if args.now:
        now = _parse_instant(args.now)
        if now is None:
            print(json.dumps({"error": "invalid --now value"}, sort_keys=True))
            return 1
    summary, code = inspect(
        Path(args.backup_dir.strip()).expanduser(),
        max_age_hours=args.max_age_hours,
        restore_drill_file=args.restore_drill_file,
        restore_drill_max_age_days=args.restore_drill_max_age_days,
        now=now,
    )
    drill = summary.get("restoreDrill") or {}
    drill_ok = drill.get("status") == "OK"
    if code == 0 and not drill_ok and not args.allow_missing_restore_drill:
        code = 2
    print(json.dumps(summary, indent=2, sort_keys=True))
    return code


if __name__ == "__main__":
    sys.exit(main())

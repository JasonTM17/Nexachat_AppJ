#!/usr/bin/env python3
"""Keep the documented Flyway migration history aligned with migration files.

Usage (repo root):
    python tools/checks/check-migration-history.py
    python tools/checks/check-migration-history.py --self-test

Checks:
  * every `server/src/main/resources/db/migration/V*__*.sql` has a matching
    row in `docs/architecture/api-contract.md` (`## Migration history`);
  * every non-reserved table row names an existing migration file with the
    same version number; reserved placeholder rows (`—`) are only valid for
    version numbers that have no migration file;
  * every version from 1 through the newest migration is either a migration
    file row or a reserved placeholder row;
  * current ranges (`V1–Vn`) in README.md, README.vi.md,
    docs/architecture/architecture.md, docs/operations/production-runbook.md
    and CONTRIBUTING.md end at the newest migration version.

Standard library only. Exits 0 on success, 1 when drift is found, 2 on usage
or parse errors.
"""
from __future__ import annotations

import argparse
import re
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MIGRATION_DIR = "server/src/main/resources/db/migration"
CONTRACT = "docs/architecture/api-contract.md"
RANGE_FILES = (
    "README.md",
    "README.vi.md",
    "docs/architecture/architecture.md",
    "docs/operations/production-runbook.md",
    "CONTRIBUTING.md",
)
MIGRATION_FILE_RE = re.compile(r"^V(\d+)__.+\.sql$")
ROW_VERSION_RE = re.compile(r"^V(\d+)$")
RANGE_RE = re.compile(r"`?V1`?\s*[-\u2013]\s*`?V(\d+)`?")
RESERVED_MARKERS = {"", "\u2014", "\u2013", "-", "n/a"}


def migration_files(root: Path) -> dict[int, str]:
    directory = root / MIGRATION_DIR
    if not directory.is_dir():
        return {}
    found: dict[int, str] = {}
    for path in sorted(directory.iterdir()):
        if not path.is_file():
            continue
        match = MIGRATION_FILE_RE.match(path.name)
        if match:
            found[int(match.group(1))] = path.name
    return found


def parse_history(contract: Path) -> list[tuple[int, str]]:
    text = contract.read_text(encoding="utf-8")
    lines = text.splitlines()
    try:
        start = next(i for i, line in enumerate(lines) if line.strip() == "## Migration history")
    except StopIteration as exc:
        raise ValueError(f"{contract}: missing '## Migration history' section") from exc
    rows: list[tuple[int, str]] = []
    for line in lines[start + 1:]:
        if line.startswith("## "):
            break
        stripped = line.strip()
        if not stripped.startswith("|"):
            continue
        cells = [cell.strip() for cell in stripped.strip("|").split("|")]
        if len(cells) < 2:
            continue
        match = ROW_VERSION_RE.fullmatch(cells[0])
        if not match:
            continue
        file_cell = cells[1].strip("`").strip()
        rows.append((int(match.group(1)), file_cell))
    return rows


def is_reserved(cell: str) -> bool:
    return cell.strip().lower() in RESERVED_MARKERS or cell.startswith("\u2014")


def check(root: Path) -> list[str]:
    violations: list[str] = []
    files = migration_files(root)
    if not files:
        return [f"no migration files found under {MIGRATION_DIR}"]
    try:
        rows = parse_history(root / CONTRACT)
    except (OSError, ValueError) as exc:
        return [str(exc)]

    row_versions: dict[int, str] = {}
    for version, file_cell in rows:
        if version in row_versions:
            violations.append(f"duplicate migration history row for V{version}")
            continue
        row_versions[version] = file_cell

    max_version = max(files)
    for version, name in sorted(files.items()):
        documented = row_versions.get(version)
        if documented is None:
            violations.append(f"{name} is applied but missing from {CONTRACT} migration history")
        elif is_reserved(documented):
            violations.append(f"V{version} row is marked reserved but {name} exists")
        elif documented != name:
            violations.append(f"V{version} row names {documented!r}, expected {name!r}")

    for version, file_cell in sorted(row_versions.items()):
        if is_reserved(file_cell):
            if version in files:
                continue  # already reported in the file loop
            if version > max_version:
                violations.append(f"reserved row V{version} is beyond the newest migration V{max_version}")
            continue
        if version not in files:
            violations.append(
                f"migration history row V{version} names {file_cell!r} but no matching migration file exists"
            )

    for version in range(1, max_version + 1):
        if version not in row_versions:
            violations.append(
                f"V{version} is neither a migration file nor a reserved placeholder row in {CONTRACT}"
            )

    for rel in RANGE_FILES:
        path = root / rel
        if not path.is_file():
            continue
        for line_no, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), 1):
            for match in RANGE_RE.finditer(line):
                documented_max = int(match.group(1))
                if documented_max != max_version:
                    violations.append(
                        f"{rel}:{line_no} documents V1-V{documented_max}, newest migration is V{max_version}"
                    )
    return violations


def run_self_test() -> int:
    failures = 0

    def expect(name: str, violations: list[str], should_pass: bool, contains: str = "") -> None:
        nonlocal failures
        passed = not violations if should_pass else bool(violations)
        if passed and contains:
            passed = any(contains in item for item in violations)
        if not passed:
            failures += 1
            print(f"SELF-TEST FAIL {name}: {violations!r}")

    def fixture(root: Path, rows: list[str], readme_range: str = "V1-V4") -> None:
        mig = root / MIGRATION_DIR
        mig.mkdir(parents=True, exist_ok=True)
        (mig / "V1__init.sql").write_text("select 1;\n", encoding="utf-8")
        (mig / "V2__add.sql").write_text("select 2;\n", encoding="utf-8")
        (mig / "V4__final.sql").write_text("select 4;\n", encoding="utf-8")
        contract = root / CONTRACT
        contract.parent.mkdir(parents=True, exist_ok=True)
        table = "\n".join(rows)
        contract.write_text(
            f"# Contract\n\n## Migration history\n\n| Version | File | Intent |\n|---|---|---|\n{table}\n\n## Next\n",
            encoding="utf-8",
        )
        (root / "README.md").write_text(f"Flyway `{readme_range}`\n", encoding="utf-8")

    good_rows = [
        "| V1 | `V1__init.sql` | init |",
        "| V2 | `V2__add.sql` | add |",
        "| V3 | — | reserved |",
        "| V4 | `V4__final.sql` | final |",
    ]

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, good_rows)
        expect("valid table", check(root), True)

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, good_rows[:-1])
        expect("missing file row", check(root), False, "V4__final.sql is applied but missing")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, good_rows + ["| V5 | `V5__ghost.sql` | ghost |"])
        expect("row without file", check(root), False, "no matching migration file exists")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        bad_rows = [row if not row.startswith("| V3 ") else "| V3 | `V3__fake.sql` | fake |" for row in good_rows]
        fixture(root, bad_rows)
        expect("reserved gap replaced by phantom file", check(root), False, "no matching migration file exists")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, [row for row in good_rows if not row.startswith("| V3 ")])
        expect("missing gap row", check(root), False, "V3 is neither a migration file nor a reserved")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, good_rows, readme_range="V1-V3")
        expect("stale range", check(root), False, "README.md:1 documents V1-V3")

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        fixture(root, good_rows + ["| V4 | `V4__wrong.sql` | dup |"])
        expect("duplicate row", check(root), False, "duplicate migration history row for V4")

    print("SELF-TEST PASS" if failures == 0 else f"SELF-TEST FAILURES={failures}")
    return 0 if failures == 0 else 1


def main(argv: list[str] | None = None) -> int:
    args = list(sys.argv if argv is None else argv)
    parser = argparse.ArgumentParser(description="Check Flyway migration history documentation.")
    parser.add_argument("--self-test", action="store_true", help="Run embedded fixture tests and exit.")
    parser.add_argument("--root", type=Path, default=ROOT, help="Repository root (default: this checkout).")
    parsed = parser.parse_args(args[1:])
    if parsed.self_test:
        return run_self_test()
    violations = check(parsed.root.resolve())
    if violations:
        for violation in violations:
            print(f"FAIL: {violation}")
        print(f"FAIL: {len(violations)} migration history violation(s)")
        return 1
    files = migration_files(parsed.root.resolve())
    print(
        f"PASS: {len(files)} migration files documented in {CONTRACT} "
        f"(newest V{max(files)})"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

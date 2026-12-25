#!/usr/bin/env python3
"""Reject dead repository-relative Java source paths in Markdown docs.

Usage (repo root):
    python tools/checks/check-doc-source-paths.py
    python tools/checks/check-doc-source-paths.py --self-test

Scans Markdown files (excluding node_modules, .git, .tmp, target, build,
.claude, .pytest_cache and the generated site/admin bundle) for inline
`server/.../*.java` and `android/.../*.java` repository paths and fails when
the referenced file does not exist. Standard library only.
"""
from __future__ import annotations

import argparse
import re
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE_PATH_RE = re.compile(r"(?<![A-Za-z0-9_./-])((?:server|android)/[A-Za-z0-9_./-]+\.java)")
SKIP_DIRS = frozenset({"node_modules", ".git", ".tmp", "target", "build", ".claude", ".pytest_cache"})


def iter_markdown_files(root: Path) -> list[Path]:
    files: list[Path] = []
    for path in sorted(root.rglob("*.md")):
        if not path.is_file():
            continue
        if SKIP_DIRS.intersection(path.parts):
            continue
        if "site" in path.parts and "admin" in path.parts:
            continue
        files.append(path)
    return files


def find_missing(root: Path) -> tuple[int, int, list[str]]:
    checked = 0
    files = iter_markdown_files(root)
    missing: list[str] = []
    for md in files:
        text = md.read_text(encoding="utf-8", errors="replace")
        for line_no, line in enumerate(text.splitlines(), 1):
            for match in SOURCE_PATH_RE.finditer(line):
                candidate = match.group(1)
                checked += 1
                if not (root / candidate).is_file():
                    missing.append(f"{md.relative_to(root).as_posix()}:{line_no}: {candidate}")
    return checked, len(files), missing


def run_self_test() -> int:
    failures = 0

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        src = root / "server/src/main/java/com/example"
        src.mkdir(parents=True)
        (src / "Real.java").write_text("class Real {}\n", encoding="utf-8")
        docs = root / "docs"
        docs.mkdir()
        good = docs / "good.md"
        good.write_text("See `server/src/main/java/com/example/Real.java:12`.\n", encoding="utf-8")
        checked, files, missing = find_missing(root)
        if checked != 1 or files != 1 or missing:
            failures += 1
            print(f"SELF-TEST FAIL good doc: checked={checked} files={files} missing={missing}")
        good.write_text(
            "See `server/src/main/java/com/example/Real.java:12` and "
            "`android/app/src/main/java/com/example/Ghost.java`.\n",
            encoding="utf-8",
        )
        checked, files, missing = find_missing(root)
        if checked != 2 or len(missing) != 1 or "Ghost.java" not in missing[0]:
            failures += 1
            print(f"SELF-TEST FAIL stale path: checked={checked} missing={missing}")
        # Skip generated admin bundle files.
        admin = root / "site/admin"
        admin.mkdir(parents=True)
        (admin / "README.md").write_text("`android/app/src/main/java/Ghost.java`\n", encoding="utf-8")
        _, _, missing = find_missing(root)
        if len(missing) != 1:
            failures += 1
            print(f"SELF-TEST FAIL skip admin: missing={missing}")
    print("SELF-TEST PASS" if failures == 0 else f"SELF-TEST FAILURES={failures}")
    return 0 if failures == 0 else 1


def main(argv: list[str] | None = None) -> int:
    args = list(sys.argv if argv is None else argv)
    parser = argparse.ArgumentParser(description="Check Java source paths cited in Markdown docs.")
    parser.add_argument("--self-test", action="store_true", help="Run embedded fixture tests and exit.")
    parser.add_argument("--root", type=Path, default=ROOT, help="Repository root (default: this checkout).")
    parsed = parser.parse_args(args[1:])
    if parsed.self_test:
        return run_self_test()
    root = parsed.root.resolve()
    checked, files, missing = find_missing(root)
    for item in missing:
        print(f"BROKEN PATH {item}")
    print(f"checked {checked} Java source paths in {files} markdown files")
    if missing:
        print(f"FAIL: {len(missing)} dead Java source path(s)")
        return 1
    print("PASS: no dead Java source paths")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

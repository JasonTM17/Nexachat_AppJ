"""Verify the provenance and version of desktop installers before publication."""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path

INSTALLER_PLATFORMS = {".dmg": "mac", ".zip": "mac", ".exe": "win", ".AppImage": "linux"}
# Exactly what desktop/package.json builds: both Mac architectures as dmg and
# zip, one Windows exe and one Linux AppImage. Electron-builder's AppImage target
# expands ${arch} to x86_64 (not x64), as observed in the Linux build log.
REQUIRED_INSTALLER_NAMES = (
    "NexaChat-{version}-mac-arm64.dmg",
    "NexaChat-{version}-mac-x64.dmg",
    "NexaChat-{version}-mac-arm64.zip",
    "NexaChat-{version}-mac-x64.zip",
    "NexaChat-{version}-win-x64.exe",
    "NexaChat-{version}-linux-x86_64.AppImage",
)


def verify_desktop_run(run: object, expected_workflow_id: int, tag_commit: str) -> None:
    """Require successful completion of the desktop build at the tag commit."""
    if not isinstance(run, dict):
        raise ValueError("Expected a GitHub Actions workflow run object.")
    workflow_id = run.get("workflow_id")
    if type(workflow_id) is not int or workflow_id <= 0 or workflow_id != expected_workflow_id:
        raise ValueError("Expected a run of desktop-release.yml.")
    if run.get("status") != "completed" or run.get("conclusion") != "success":
        raise ValueError("Desktop workflow run must have completed successfully.")
    if not tag_commit or run.get("head_sha") != tag_commit:
        raise ValueError("Desktop workflow run commit does not match the release tag commit.")


def verify_desktop_installers(directory: Path, tag: str,
                              expected_platform: str | None = None) -> list[Path]:
    """Return all installers once each matches the release version and platform."""
    if not re.fullmatch(r"v(0|[1-9][0-9]*)(\.(0|[1-9][0-9]*)){2}", tag):
        raise ValueError("Expected a release tag in vMAJOR.MINOR.PATCH format.")
    if expected_platform is not None and expected_platform not in INSTALLER_PLATFORMS.values():
        raise ValueError("Unknown desktop platform.")
    version = tag[1:]
    installers: dict[str, Path] = {}
    for path in sorted(directory.rglob("*")):
        platform = INSTALLER_PLATFORMS.get(path.suffix)
        if platform is None or not path.is_file():
            continue
        if expected_platform is not None and platform != expected_platform:
            raise ValueError(f"Unexpected installer {path.name!r} for platform {expected_platform}.")
        # Match the electron-builder artifactName templates in desktop/package.json.
        if not re.fullmatch(rf"NexaChat-{re.escape(version)}-{platform}-[a-z0-9_]+", path.stem):
            raise ValueError(f"Desktop installer {path.name!r} does not match release tag {tag}.")
        if path.is_symlink() or path.stat().st_size == 0:
            raise ValueError(f"Desktop installer {path.name!r} must be a nonempty regular file.")
        if path.name in installers:
            raise ValueError(f"Duplicate desktop installer {path.name!r}.")
        installers[path.name] = path

    required = [name.format(version=version) for name in REQUIRED_INSTALLER_NAMES
                if expected_platform is None
                or INSTALLER_PLATFORMS[Path(name).suffix] == expected_platform]
    missing = [name for name in required if name not in installers]
    if missing:
        raise ValueError(f"Missing desktop installers: {', '.join(missing)}.")
    return list(installers.values())


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    run = commands.add_parser("desktop-run", help="Read workflow run JSON from stdin.")
    run.add_argument("workflow_id", type=int)
    run.add_argument("tag_commit")
    assets = commands.add_parser("desktop-installers", help="Verify and stage desktop installers.")
    assets.add_argument("tag")
    assets.add_argument("directory", type=Path)
    assets.add_argument("output", type=Path)
    platform = commands.add_parser("desktop-platform", help="Verify one producer platform before upload.")
    platform.add_argument("tag")
    platform.add_argument("directory", type=Path)
    platform.add_argument("platform", choices=sorted(set(INSTALLER_PLATFORMS.values())))
    args = parser.parse_args(argv)

    try:
        if args.command == "desktop-run":
            verify_desktop_run(json.load(sys.stdin), args.workflow_id, args.tag_commit)
        elif args.command == "desktop-platform":
            verify_desktop_installers(args.directory, args.tag, args.platform)
        else:
            for path in verify_desktop_installers(args.directory, args.tag):
                shutil.copy(path, args.output / path.name)
    except (OSError, ValueError) as error:
        parser.exit(1, f"Release verification failed: {error}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

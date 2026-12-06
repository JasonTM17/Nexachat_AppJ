"""Offline regression tests for unified release asset verification."""

from __future__ import annotations

import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from tools.release import verify_release_assets as verifier

TAG = "v1.2.49"
TAG_COMMIT = "a" * 40
WORKFLOW_ID = 123456


class DesktopRunTest(unittest.TestCase):
    def setUp(self) -> None:
        self.metadata = {
            "name": "Desktop Release",
            "workflow_id": WORKFLOW_ID,
            "status": "completed",
            "conclusion": "success",
            "head_sha": TAG_COMMIT,
        }

    def test_valid_run(self) -> None:
        with mock.patch("sys.stdin", io.StringIO(json.dumps(self.metadata))):
            self.assertEqual(verifier.main(["desktop-run", str(WORKFLOW_ID), TAG_COMMIT]), 0)

    def test_wrong_workflow_even_if_display_name_matches(self) -> None:
        self.metadata["workflow_id"] = WORKFLOW_ID + 1
        with self.assertRaisesRegex(ValueError, "Expected a run of"):
            verifier.verify_desktop_run(self.metadata, WORKFLOW_ID, TAG_COMMIT)

    def test_failed_conclusion(self) -> None:
        self.metadata["conclusion"] = "failure"
        with self.assertRaisesRegex(ValueError, "completed successfully"):
            verifier.verify_desktop_run(self.metadata, WORKFLOW_ID, TAG_COMMIT)

    def test_incomplete_run(self) -> None:
        self.metadata["status"] = "in_progress"
        with self.assertRaisesRegex(ValueError, "completed successfully"):
            verifier.verify_desktop_run(self.metadata, WORKFLOW_ID, TAG_COMMIT)

    def test_wrong_commit(self) -> None:
        self.metadata["head_sha"] = "b" * 40
        with self.assertRaisesRegex(ValueError, "commit does not match"):
            verifier.verify_desktop_run(self.metadata, WORKFLOW_ID, TAG_COMMIT)

    def test_missing_metadata_is_rejected(self) -> None:
        for field in ("workflow_id", "status", "conclusion", "head_sha"):
            with self.subTest(field=field):
                run = self.metadata.copy()
                del run[field]
                with self.assertRaises(ValueError):
                    verifier.verify_desktop_run(run, WORKFLOW_ID, TAG_COMMIT)


class DesktopInstallerTest(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.downloads = self.root / "downloads"
        self.installers = []
        for platform, filename in (
            ("macos", "NexaChat-1.2.49-mac-arm64.dmg"),
            ("macos", "NexaChat-1.2.49-mac-x64.dmg"),
            ("macos", "NexaChat-1.2.49-mac-arm64.zip"),
            ("macos", "NexaChat-1.2.49-mac-x64.zip"),
            ("windows", "NexaChat-1.2.49-win-x64.exe"),
            ("linux", "NexaChat-1.2.49-linux-x86_64.AppImage"),
        ):
            path = self.downloads / f"nexachat-desktop-{platform}" / filename
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(filename.encode())
            self.installers.append(path)

    def test_valid_installers_are_staged(self) -> None:
        output = self.root / "all"
        output.mkdir()
        args = ["desktop-installers", TAG, str(self.downloads), str(output)]
        self.assertEqual(verifier.main(args), 0)
        self.assertEqual(
            {path.name: path.read_bytes() for path in output.iterdir()},
            {path.name: path.read_bytes() for path in self.installers},
        )

    def test_appimage_uses_actual_builder_arch_name(self) -> None:
        self.installers[-1].rename(self.installers[-1].with_name("NexaChat-1.2.49-linux-x64.AppImage"))
        with self.assertRaisesRegex(ValueError, r"Missing desktop installers.*linux-x86_64\.AppImage"):
            verifier.verify_desktop_installers(self.downloads, TAG)

    def test_platform_gate_accepts_actual_linux_artifact(self) -> None:
        directory = self.installers[-1].parent
        self.assertEqual(verifier.main(["desktop-platform", TAG, str(directory), "linux"]), 0)
        self.assertEqual(verifier.verify_desktop_installers(directory, TAG, "linux"), [self.installers[-1]])

    def test_platform_gate_requires_all_mac_variants(self) -> None:
        self.installers[3].unlink()
        with self.assertRaisesRegex(ValueError, r"Missing desktop installers.*mac-x64\.zip"):
            verifier.verify_desktop_installers(self.installers[0].parent, TAG, "mac")

    def test_platform_gate_rejects_foreign_installer(self) -> None:
        with self.assertRaisesRegex(ValueError, "Unexpected installer"):
            verifier.verify_desktop_installers(self.downloads, TAG, "linux")

    def test_mismatched_version_is_rejected_even_with_current_installers(self) -> None:
        stale = self.installers[4].with_name("NexaChat-1.2.4-win-x64.exe")
        stale.write_bytes(b"older installer")
        with self.assertRaisesRegex(ValueError, "does not match release tag"):
            verifier.verify_desktop_installers(self.downloads, TAG)

    def test_missing_platform_is_rejected(self) -> None:
        self.installers[-1].unlink()
        with self.assertRaisesRegex(ValueError, r"Missing desktop installers.*\.AppImage"):
            verifier.verify_desktop_installers(self.downloads, TAG)

    def test_missing_mac_arch_variant_is_rejected(self) -> None:
        self.installers[3].unlink()
        with self.assertRaisesRegex(ValueError, r"Missing desktop installers.*mac-x64\.zip"):
            verifier.verify_desktop_installers(self.downloads, TAG)

    def test_empty_installer_is_rejected(self) -> None:
        self.installers[0].write_bytes(b"")
        with self.assertRaisesRegex(ValueError, "nonempty regular file"):
            verifier.verify_desktop_installers(self.downloads, TAG)

    def test_duplicate_installer_name_is_rejected(self) -> None:
        duplicate = self.downloads / self.installers[0].name
        duplicate.write_bytes(b"duplicate installer")
        with self.assertRaisesRegex(ValueError, "Duplicate desktop installer"):
            verifier.verify_desktop_installers(self.downloads, TAG)


if __name__ == "__main__":
    unittest.main()

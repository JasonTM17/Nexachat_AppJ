#!/usr/bin/env python3
"""Hermetic audit guard tests; do not touch the device, DB, or network."""
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock
from pathlib import Path
import stable_journeys as sj
from gap_audit_runner import LANES, BASE, row_result, capture_video
from gap_audit_report import consolidate


class AuditGuards(unittest.TestCase):
    def test_optional_video_tools_probe(self):
        bash = shutil.which("bash")
        self.assertIsNotNone(bash)
        fixture = Path(__file__).with_name("gap_audit_fixture.sh")
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            env = {**os.environ, "PATH": tmp}
            def probe():
                result = subprocess.run([bash, str(fixture), "probe-video"],
                                        env=env, text=True, capture_output=True, check=True)
                return result.stdout.strip()
            for tool in ("Xvfb", "ffmpeg", "xwininfo"):
                executable = path / tool
                executable.write_text("#!/bin/sh\nexit 0\n")
                executable.chmod(0o755)
            self.assertEqual(probe(), "VIDEO_TOOLS_UNAVAILABLE")
            executable = path / "ffprobe"
            executable.write_text("#!/bin/sh\nexit 0\n")
            executable.chmod(0o755)
            self.assertEqual(probe(), "VIDEO_TOOLS_AVAILABLE")

    def test_functional_row_runs_without_display_and_is_not_visually_accepted(self):
        with tempfile.TemporaryDirectory() as tmp, \
             mock.patch.dict(os.environ, {"DISPLAY": ""}), \
             mock.patch.object(sj, "run_registered_row", return_value={"status": "PASS"}) as run:
            row = object()
            context = {"row_dir": tmp}
            self.assertEqual(capture_video(row, context), {"status": "PASS"})
            run.assert_called_once_with(row, context)
            status = json.loads((Path(tmp) / "video-status.json").read_text())
            self.assertEqual(status["status"], "VIDEO_NOT_AVAILABLE")
            self.assertEqual(status["visual_acceptance"], "NOT_REVIEWED")

    def test_registry_complete_and_disjoint(self):
        cases = [case for group in LANES.values() for case in group]
        self.assertEqual(len(LANES), 5)
        self.assertTrue(all(len(group) <= 5 for group in LANES.values()))
        self.assertEqual(len(cases), len(set(cases)))
        self.assertEqual(set(cases) - {"android-instrumentation", "recall-window", "group-minimum"},
                         set(sj.ROW_BY_ID))

    def test_missing_wrong_duplicate_blocked_or_invalid_cannot_pass(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            head = "a" * 40
            jobs = {name: "success" for name in ("BUILD", "DEVICE", "BACKEND")}
            self.assertEqual(consolidate(p, head, jobs)["status"], "INCOMPLETE_OR_FAILED")
            for lane, cases in LANES.items():
                d = p / ("gap-lane-" + lane)
                d.mkdir()
                report = {"baseline": BASE, "head": head, "lane": lane,
                          "results": [row_result(case, "PASS") for case in cases]}
                (d / "lane-findings.json").write_text(json.dumps(report))
            self.assertEqual(consolidate(p, head, jobs)["status"], "PASS_SCOPED")
            self.assertEqual(consolidate(p, head, {**jobs, "DEVICE": "failure"})["status"],
                             "INCOMPLETE_OR_FAILED")
            target = p / "gap-lane-backend" / "lane-findings.json"
            orig = json.loads(target.read_text())
            for variant in ("wrong_sha", "duplicate", "blocked", "invalid"):
                with self.subTest(variant=variant):
                    data = json.loads(json.dumps(orig))
                    if variant == "wrong_sha":
                        data["head"] = "b" * 40
                    elif variant == "duplicate":
                        data["results"].append(data["results"][0])
                    elif variant == "blocked":
                        data["results"][0]["status"] = "BLOCKED_CAPABILITY"
                    elif variant == "invalid":
                        data["results"] = None
                    target.write_text(json.dumps(data))
                    self.assertEqual(consolidate(p, head, jobs)["status"], "INCOMPLETE_OR_FAILED")


if __name__ == "__main__":
    unittest.main()

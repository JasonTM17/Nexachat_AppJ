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
from gap_audit_runner import LANES, BASE, row_result, capture_video, migration_evidence, release_gap
from gap_audit_report import consolidate
import gap_audit_device as device
import gap_audit_mail as mail
import gap_audit_media as media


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
            row = sj.ROW_BY_ID["auth-login"]
            context = {"row_dir": tmp}
            self.assertEqual(capture_video(row, context), {"status": "PASS"})
            run.assert_called_once_with(row, context)
            status = json.loads((Path(tmp) / "video-status.json").read_text())
            self.assertEqual(status["status"], "VIDEO_NOT_AVAILABLE")
            self.assertEqual(status["visual_acceptance"], "NOT_REVIEWED")

    def test_registry_complete_and_disjoint(self):
        cases = [case for group in LANES.values() for case in group]
        self.assertEqual(len(LANES), 6)
        self.assertTrue(all(len(group) <= 5 for group in LANES.values()))
        self.assertEqual(len(cases), len(set(cases)))
        self.assertEqual(set(cases) - {"android-instrumentation", "recall-window", "group-minimum"},
                         set(sj.ROW_BY_ID))

    def test_app_locale_readback_and_reset(self):
        adb = mock.Mock()
        adb.command.side_effect = ["", "Locales for com.nexachat.debug for user 0 are [vi-VN]",
                                   "", "Locales for com.nexachat.debug for user 0 are []"]
        device.set_app_locales(adb, "vi-VN")
        device.set_app_locales(adb, "")
        self.assertEqual(adb.command.call_args_list[0].args[-2:], ("--locales", "vi-VN"))
        self.assertEqual(adb.command.call_args_list[2].args[-2:], ("--user", "0"))
        adb.command.side_effect = ["", "Locales for com.nexachat.debug for user 0 are [en-US]"]
        with self.assertRaises(sj.EnvironmentFailure):
            device.set_app_locales(adb, "vi-VN")

    def test_restore_custom_bedtime_and_null_setting_exactly(self):
        before = {"night_mode": "Night mode: custom_bedtime", "system_locales": "null",
                  "device_locale": "", "app_locales": ""}
        helper = mock.Mock()
        adb = mock.Mock()
        adb.command.side_effect = ["en-US", "", "Night mode: custom_bedtime",
                                   "Locales for com.nexachat.debug for user 0 are []"]
        with mock.patch.object(device, "snapshot", return_value=before):
            self.assertEqual(device.restore(adb, helper, before), before)
        self.assertIn(mock.call("shell", "settings", "delete", "system", "system_locales"), adb.command.call_args_list)
        self.assertNotIn(mock.call("shell", "cmd", "uimode", "night", "custom_bedtime"), adb.command.call_args_list)
        self.assertEqual(device.night_value(before["night_mode"]), "custom_bedtime")
        with self.assertRaises(sj.HarnessError):
            sj._night_mode_value(before["night_mode"])

    def test_restore_readback_mismatch_fails(self):
        before = {"night_mode": "Night mode: no", "system_locales": "null", "device_locale": ""}
        adb = mock.Mock()
        adb.command.side_effect = ["null", "Night mode: no"]
        with mock.patch.object(device, "snapshot", return_value={**before, "device_locale": "vi-VN"}):
            with self.assertRaises(sj.HarnessError):
                device.restore(adb, mock.Mock(), before)

    def test_mail_refuses_unattested_sink_and_arbitrary_sql(self):
        with mock.patch.object(sj, "_import_mail_sink", return_value=mock.Mock()), \
             mock.patch.dict(os.environ, {"GAP_MAIL_READY": "0"}):
            with self.assertRaises(sj.CapabilityBlocked):
                mail.FixtureMail().start()
        with self.assertRaises(sj.HarnessError):
            mail.fixture_sql("DELETE FROM users")
        with self.assertRaises(sj.HarnessError):
            mail.fixture_sql("UPDATE users SET password_hash = NULL WHERE phone = '+84900000001'")

    def test_picker_node_must_match_visible_package(self):
        wrong = mock.Mock(attrs={"package": "com.nexachat.debug"}, box=(1, 2, 3, 4))
        right = mock.Mock(attrs={"package": "com.google.android.documentsui"}, box=(1, 2, 3, 4))
        with mock.patch.object(sj, "_ui_nodes", return_value=[wrong, right]):
            self.assertIs(media.picker_nodes({}, "com.google.android.documentsui/Picker", lambda n: True), right)

    def test_night_init_recognizes_actual_bedtime_without_guessing(self):
        fixture = Path(__file__).with_name("gap_audit_fixture.sh")
        for mode in ("no", "yes", "auto", "custom_bedtime", "custom_schedule"):
            proc = subprocess.run(["bash", str(fixture), "probe-night-mode", "Night mode: " + mode])
            self.assertEqual(proc.returncode, 0, mode)
        for invalid in ("Night mode: unknown", "", "Night mode: no\nNoise"):
            proc = subprocess.run(["bash", str(fixture), "probe-night-mode", invalid])
            self.assertNotEqual(proc.returncode, 0, invalid)

    def test_mail_crash_attribution_never_exports_raw_messages(self):
        fake = [
            "E/AndroidRuntime( 42): FATAL EXCEPTION: credential-string",
            "E/AndroidRuntime( 42): Process: com.nexachat.debug, PID: 42",
            "E/AndroidRuntime( 42): java.lang.IllegalStateException: secret123456",
            "E/AndroidRuntime( 42): at com.nexachat.MainActivity.onCreate(MainActivity.java:10)",
            "E/ActivityManager( 20): ANR in com.android.systemui (some private reason)",
        ]
        events = mail.crash_attribution(fake)
        self.assertEqual(events, [
            {"kind": "FATAL_EXCEPTION", "process": "com.nexachat.debug",
             "exception_class": "java.lang.IllegalStateException",
             "frames": ["com.nexachat.MainActivity.onCreate"]},
            {"kind": "ANR", "process": "com.android.systemui", "frames": []},
        ])
        self.assertNotIn("secret", json.dumps(events))
        self.assertNotIn("credential", json.dumps(events))

    def test_release_gap_does_not_confuse_schema_with_signed_apk_upgrade(self):
        raw = ("INSTRUMENTATION_STATUS: class=com.nexachat.core.database.RoomV14MigrationInstrumentedTest\n"
               "INSTRUMENTATION_STATUS: test=upgradePreservesHistoryAndBothOutboxesAndResetsLostCache")
        checks = migration_evidence(raw)
        self.assertTrue(checks["room_13_14"])
        self.assertFalse(checks["full_schema_chain"])
        reason = release_gap("room-13-14-upgrade", 23, checks)
        self.assertIn("Room 23", reason)
        self.assertIn("instrumentation passed", reason)
        self.assertIn("remains unverified", reason)
        self.assertNotIn("passed", release_gap("room-13-14-upgrade", 23, {}))
        self.assertIn("same-signer", release_gap("v111-rc-upgrade", 23, checks))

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


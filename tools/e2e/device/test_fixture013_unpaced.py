"""Host tests of explicit diagnostic separation; no real ADB/REST traffic."""
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fixture013_record as rec


def meta():
    return {"streams": [{"codec_type": "video", "width": 1080, "height": 1920,
                         "duration": "12", "nb_read_frames": "32"}]}


class TimingDiagnosticTest(unittest.TestCase):
    def test_raw_only_not_paced(self):
        self.assertEqual(rec.validate_raw_video_metadata(meta()), 12)
        with self.assertRaises(rec.EvidenceError):
            rec.validate_video_metadata(meta(), [])
        with self.assertRaises(rec.EvidenceError):
            rec.validate_video_metadata(meta(), [{"foreground_package": rec.PACKAGE,
                "command_success": True, "held_s": 0, "checkpoint_s": 2}])

    def test_paced_gate_still_accepts_complete_holds(self):
        events = [{"foreground_package": rec.PACKAGE, "command_success": True,
                   "held_s": 3.5, "checkpoint_s": 8.0}]
        self.assertEqual(rec.validate_video_metadata(meta(), events), 12)

    def test_raw_requires_real_decoded_frames_and_duration(self):
        for k, v in [("duration", "0"), ("duration", "NaN"), ("nb_read_frames", "0"),
                     ("nb_read_frames", "N/A")]:
            m = meta(); m["streams"][0][k] = v
            with self.subTest(k=k, v=v), self.assertRaises(rec.EvidenceError):
                rec.validate_raw_video_metadata(m)

    def test_diagnostic_finish_cannot_call_visual_gate(self):
        d = rec.ScreenRecording(Path("never-written.mp4"))
        with patch.object(d, "_finish") as f:
            d.finish_diagnostic()
            f.assert_called_once_with([], diagnostic=True)
        with patch.object(d, "_finish") as f:
            d.finish([{"example": 1}])
            f.assert_called_once_with([{"example": 1}], diagnostic=False)

    def test_exact_canonical_row_once_no_pacer_and_distinct_evidence(self):
        sj = SimpleNamespace(run_registered_row=Mock(return_value={"status": "PASS"}))
        r = SimpleNamespace(finish_diagnostic=Mock(return_value={"status": "DIAGNOSTIC_ONLY"}))
        with tempfile.TemporaryDirectory() as directory:
            with patch.object(rec, "Pacer", side_effect=AssertionError("must not pace")):
                got = rec.capture_unpaced(sj, "row", {"native": True}, r, {}, Path(directory))
            self.assertEqual(got, {"status": "PASS"})
            sj.run_registered_row.assert_called_once_with("row", {"native": True})
            r.finish_diagnostic.assert_called_once_with()
            evidence = json.loads((Path(directory) / "action-evidence.json").read_text())
            self.assertEqual(evidence["events"], [])
            self.assertIsNone(evidence["hold_seconds"])
            self.assertEqual(evidence["capture"]["status"], "DIAGNOSTIC_ONLY")

    def test_original_failure_preserved_when_capture_also_fails(self):
        class OriginalError(RuntimeError): pass
        sj = SimpleNamespace(run_registered_row=Mock(side_effect=OriginalError("canonical")))
        r = SimpleNamespace(finish_diagnostic=Mock(side_effect=rec.EvidenceTimeout("recorder")))
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(OriginalError):
                rec.capture_unpaced(sj, "row", {}, r, {}, Path(directory))
            evidence = json.loads((Path(directory) / "action-evidence.json").read_text())
            self.assertEqual(evidence["capture"]["runner_error_type"], "OriginalError")
            self.assertEqual(evidence["capture"]["capture_error_type"], "EvidenceTimeout")
            self.assertEqual(evidence["capture"]["status"], "FAIL")

    def test_diagnostic_requires_hosted_fixture(self):
        args = SimpleNamespace(case_id="013", row="auth-login", stage="baseline",
             category="Frontend", class_name="Auth", object_name="Login",
             function_name="fillLoginField", reset_app_data=True,
             base_url="http://127.0.0.1:8080", unpaced_timing_diagnostic=True)
        with patch.dict(rec.os.environ, {"NEXACHAT_UI_ONE_ATTEMPT": "1", "GITHUB_ACTIONS": "false",
                                         "RUNNER_ENVIRONMENT": "self-hosted"}, clear=True):
            with self.assertRaisesRegex(rec.EvidenceError, "restricted to the disposable hosted fixture"):
                rec.execute(args)

if __name__ == "__main__":
    unittest.main()

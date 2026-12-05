"""Host regression for missing emulated Download directory (run 47502283905)."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parent))
import fixture013_record as rec


class RecorderStorageTest(unittest.TestCase):
    def test_capture_uses_shell_owned_unique_path_without_download(self):
        a = rec.ScreenRecording(Path("a.mp4"))
        b = rec.ScreenRecording(Path("b.mp4"))
        for recording in (a, b):
            self.assertRegex(recording.remote, r"^/data/local/tmp/nexa-audit-[0-9a-f]{32}\.mp4$")
            self.assertEqual(recording.remote_pidfile, recording.remote[:-4] + ".pid")
        self.assertNotEqual(a.remote, b.remote)

    def test_storage_failure_stops_before_recording_process(self):
        with tempfile.TemporaryDirectory() as directory:
            d = rec.ScreenRecording(Path(directory) / "a.mp4")
            with patch.object(rec, "adb_run", side_effect=rec.EvidenceError("not writable")) as adb, \
                    patch.object(rec.subprocess, "Popen") as popen:
                with self.assertRaises(rec.EvidenceError):
                    d.start()
                adb.assert_called_once_with("shell", "test", "-w", "/data/local/tmp", timeout=5)
                popen.assert_not_called()
                self.assertIsNone(d.process)

    def test_spawn_targets_exact_owned_shell_file(self):
        with tempfile.TemporaryDirectory() as directory:
            d = rec.ScreenRecording(Path(directory) / "a.mp4")
            process = Mock()
            process.poll.return_value = None
            with patch.object(rec, "adb_run") as adb, \
                    patch.object(rec.subprocess, "Popen", return_value=process) as popen, \
                    patch.object(rec, "text_out", return_value="123"), \
                    patch.object(d, "_owned", return_value=True), \
                    patch.object(rec.time, "sleep"):
                d.start()
                adb.assert_called_once_with("shell", "test", "-w", "/data/local/tmp", timeout=5)
                command = popen.call_args.args[0]
                self.assertEqual(command[:4], ["adb", "-s", rec.SERIAL, "shell"])
                self.assertIn(d.remote, command[4])
                self.assertIn(d.remote_pidfile, command[4])
                self.assertNotIn("/sdcard", command[4])
                self.assertEqual(d.pid, "123")
            d.error_stream.close()


if __name__ == "__main__":
    unittest.main()

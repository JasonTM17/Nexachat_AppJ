"""Host regression of the exact bounded setup block; no real device touched."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

STACK = Path(__file__).with_name("fixture013_stack.sh").read_text()
INIT = STACK.split("# BEGIN FIXTURE013 NIGHT MODE INITIALIZATION\n")[1].split(
    "# END FIXTURE013 NIGHT MODE INITIALIZATION")[0]


class FixtureNightModeInitTest(unittest.TestCase):
    def run_init(self, before, after, failure=False):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)
            adb = path / "adb"
            adb.write_text("""#!/usr/bin/env bash
set -eu
[[ "$1 $2 $3 $4 $5" == "-s emulator-5554 shell cmd uimode" && "$6" == night ]]
case "$#" in
  6) if [[ -f "$MOCK_STATE" ]]; then printf '%s\\r\\n' "$MOCK_AFTER"; else printf '%s\\r\\n' "$MOCK_BEFORE"; fi ;;
  7) [[ "$7" == no ]]; [[ "$MOCK_FAIL" != 1 ]]; touch "$MOCK_STATE" ;;
  *) exit 40 ;;
esac
""")
            adb.chmod(0o700)
            env = dict(os.environ, PATH=f"{tmp}:{os.environ['PATH']}",
                       MOCK_BEFORE=before, MOCK_AFTER=after,
                       MOCK_STATE=str(path / "write"), MOCK_FAIL=str(int(failure)))
            p = subprocess.run(["bash", "-Eeuo", "pipefail", "-c", INIT],
                               env=env, text=True, capture_output=True, timeout=10)
            return p, (path / "write").exists()

    def test_normalizes_disposable_custom_bedtime_to_standard_no(self):
        p, write = self.run_init("Night mode: custom_bedtime", "Night mode: no")
        self.assertEqual(p.returncode, 0, p.stderr)
        self.assertTrue(write)
        self.assertIn("NIGHT_MODE_BEFORE_FIXTURE_INIT=Night mode: custom_bedtime", p.stdout)
        self.assertIn("NIGHT_MODE_FIXTURE_BASELINE=Night mode: no", p.stdout)

    def test_changed_readback_is_blocked(self):
        p, write = self.run_init("Night mode: custom_bedtime", "Night mode: yes")
        self.assertTrue(write)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("BLOCKED_NIGHT_MODE_INIT", p.stdout)

    def test_unreadable_mode_does_not_write(self):
        p, write = self.run_init("Error", "Night mode: no")
        self.assertFalse(write)
        self.assertNotEqual(p.returncode, 0)
        self.assertIn("BLOCKED_NIGHT_MODE_READ", p.stdout)

    def test_write_failure_is_not_ready(self):
        p, write = self.run_init("Night mode: auto", "Night mode: no", True)
        self.assertFalse(write)
        self.assertNotEqual(p.returncode, 0)

    def test_initialization_precedes_ready_after_owned_avd_and_sdk_checks(self):
        init_index = STACK.index("# BEGIN FIXTURE013 NIGHT MODE INITIALIZATION")
        self.assertLess(STACK.rindex("getprop ro.build.version.sdk"), init_index)
        self.assertLess(STACK.rindex("emu avd name"), init_index)
        self.assertLess(init_index, STACK.rindex("TERMINATION_TAG=FIXTURE_AND_EMULATOR_READY"))
        self.assertIn('"${RUNNER_ENVIRONMENT:-}" == github-hosted', STACK)


if __name__ == "__main__":
    unittest.main()

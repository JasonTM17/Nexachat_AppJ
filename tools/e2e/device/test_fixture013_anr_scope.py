"""Host regression for actual Run 18 Google Play Services ANR.
Extract the exact existing patch_window logcat functions, since full
patch_window imports device-only dependencies before hosted APK setup.
The actual stable_journeys row classifier is imported normally.
"""
import ast
import json
from pathlib import Path
import re
import tempfile
from types import SimpleNamespace
import unittest
from tools.e2e.device import stable_journeys as sj

GOOGLE = "E/ActivityManager(  651): ANR in com.google.android.gms.persistent"
APP = "E/ActivityManager(  651): ANR in com.nexachat.debug"
SUB = APP + ":work"
FOREIGN_PREFIX = APP + "ger"
UNKNOWN = "E/ActivityManager(  651): ANR in"
APP_FATAL = ["E/AndroidRuntime( 5123): FATAL EXCEPTION: main",
             "E/AndroidRuntime( 5123): Process: com.nexachat.debug, PID: 5123"]
SHELL_FATAL = ["E/AndroidRuntime( 8871): FATAL EXCEPTION: main",
               "E/AndroidRuntime( 8871): PID: 8871"]
SRC = Path(__file__).with_name("patch_window.py")


def filtered(lines):
    # Exact functions and constants, not a reimplementation of the oracle.
    tree = ast.parse(SRC.read_text())
    names = {"PACKAGE", "SERIAL", "PROCESS_LINE_RE", "PID_ONLY_RE",
             "APP_STACK_FRAME_RE", "FATAL_TRACE_LINES", "TOKEN_RE",
             "JWT_RE", "JSON_TOKEN_RE"}
    selected = []
    for node in tree.body:
        if isinstance(node, ast.Assign) and any(
                isinstance(t, ast.Name) and t.id in names for t in node.targets):
            selected.append(node)
        if isinstance(node, ast.FunctionDef) and node.name in {
                "fatal_exception_in_app", "anr_in_app", "filtered_logcat"}:
            selected.append(node)
    ns = {"re": re, "run": lambda *a, **k: SimpleNamespace(stdout="\n".join(lines), returncode=0)}
    exec(compile(ast.Module(body=selected,type_ignores=[]), str(SRC), "exec"), ns)
    return ns["filtered_logcat"](set())


class FakeAdb:
    def command(self, *args, **kwargs): return ""


class FakeDevice:
    def screenshot(self, path): Path(path).write_bytes(b"host-mock-evidence")


class RowVerdictTest(unittest.TestCase):
    def check_row(self, lines, runner=lambda r,c: {"device_account":"An","rest_identity":"An"}):
        with tempfile.TemporaryDirectory() as tmp:
            class Patch:
                @staticmethod
                def ui_nodes(*args, **kwargs): return []
                @staticmethod
                def filtered_logcat(baseline): return filtered(lines)
            context = {"evidence_root":Path(tmp),"adb":FakeAdb(),"device":FakeDevice(),
                       "helpers":(None,None,Patch()),"client":SimpleNamespace(records=[]),
                       "stomp_events":[],"frame_reader":None}
            row=sj.execute_rows([sj.ROW_BY_ID["auth-login"]],context,runner,max_attempts=1)[0]
            summary=json.loads((Path(tmp)/"auth-login/attempt-1/summary.json").read_text())
            return row,summary

    def test_run18_external_anr_retained_not_product(self):
        lines, defect=filtered([GOOGLE])
        self.assertIn(GOOGLE,lines)
        self.assertFalse(defect)
        row,summary=self.check_row([GOOGLE])
        self.assertEqual(row["status"],"FAIL_HARNESS_OR_ENVIRONMENT")
        self.assertTrue(summary["captures"]["environment_anr"])
        self.assertEqual(row["assertions"]["rest_identity"],"An")

    def test_app_and_subprocess_anr_remain_product_failures(self):
        for line in (APP,SUB):
            with self.subTest(line=line):
                self.assertTrue(filtered([line])[1])
                self.assertEqual(self.check_row([line])[0]["status"],"FAIL_PRODUCT")

    def test_lookalike_process_not_app(self):
        self.assertFalse(filtered([FOREIGN_PREFIX])[1])
        self.assertEqual(self.check_row([FOREIGN_PREFIX])[0]["status"],"FAIL_HARNESS_OR_ENVIRONMENT")

    def test_unknown_anr_fails_closed_without_blame(self):
        self.assertFalse(filtered([UNKNOWN])[1])
        self.assertEqual(self.check_row([UNKNOWN])[0]["status"],"FAIL_HARNESS_OR_ENVIRONMENT")

    def test_mixed_anr_keeps_product_defect(self):
        self.assertEqual(self.check_row([GOOGLE,APP])[0]["status"],"FAIL_PRODUCT")

    def test_preserve_fatal_scoping(self):
        self.assertTrue(filtered(APP_FATAL)[1])
        self.assertFalse(filtered(SHELL_FATAL)[1])
        self.assertEqual(self.check_row(APP_FATAL)[0]["status"],"FAIL_PRODUCT")

    def test_explicit_product_assertion_not_overridden_by_external_anr(self):
        def runner(row, context): raise sj.ProductFailure("verified product assertion")
        self.assertEqual(self.check_row([GOOGLE],runner)[0]["status"],"FAIL_PRODUCT")

    def test_clean_row_still_passes(self):
        self.assertEqual(self.check_row([])[0]["status"],"PASS")


if __name__ == "__main__": unittest.main()

"""Restrict ID014 to one diagnostic baseline, not a retry/fallback acceptance."""
from pathlib import Path
from types import SimpleNamespace
import sys
import unittest
from unittest.mock import patch
sys.path.insert(0,str(Path(__file__).resolve().parent))
import fixture013_record as rec


class FunctionalScopeTest(unittest.TestCase):
    def args(self,**changes):
        d=dict(case_id="014",row="chat-send-receive",category="Frontend",
               class_name="Chat",object_name="MessageRepository",function_name="retry",
               stage="baseline",reset_app_data=True,base_url="http://127.0.0.1:8080",
               unpaced_timing_diagnostic=True)
        d.update(changes)
        return SimpleNamespace(**d)

    def test_exact_chat_scope_and_label(self):
        with patch.dict(rec.os.environ,{"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
                                        "NEXACHAT_UI_ONE_ATTEMPT":"1"},clear=True):
            self.assertEqual(rec.validate_fixture_scope(self.args()),"UNPACED_FUNCTIONAL_DIAGNOSTIC_ONLY")

    def test_reject_wrong_scenario_or_scope(self):
        with patch.dict(rec.os.environ,{"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
                                        "NEXACHAT_UI_ONE_ATTEMPT":"1"},clear=True):
            for changes in ({"row":"account-deletion"},{"case_id":"013"},{"stage":"after"},
                            {"base_url":"https://api.nexachat.io.vn"},{"reset_app_data":False},
                            {"unpaced_timing_diagnostic":False}):
                with self.subTest(changes=changes),self.assertRaises(rec.EvidenceError):
                    rec.validate_fixture_scope(self.args(**changes))

    def test_login_scope_unchanged(self):
        with patch.dict(rec.os.environ,{"GITHUB_ACTIONS":"true","RUNNER_ENVIRONMENT":"github-hosted",
                                        "NEXACHAT_UI_ONE_ATTEMPT":"1"},clear=True):
            a=self.args(case_id="013",row="auth-login",class_name="Auth",object_name="Login",
                        function_name="fillLoginField",unpaced_timing_diagnostic=False)
            self.assertEqual(rec.validate_fixture_scope(a),"PACED_SEMANTIC_BASELINE")
            a.unpaced_timing_diagnostic=True
            self.assertEqual(rec.validate_fixture_scope(a),"UNPACED_TIMING_DIAGNOSTIC_ONLY")


if __name__ == "__main__": unittest.main()

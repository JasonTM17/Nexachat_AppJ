"""Offline tests for the fail-closed contract verdict parser."""
import unittest

from tools.e2e.device.live_contracts_430 import classify


class ContractVerdictTest(unittest.TestCase):
    def test_exact_names_pass(self):
        self.assertEqual(classify("PASS logout-all\nPASS logout\n", 0, ("logout", "logout-all"))["verdict"],
                         "SCOPED_CONTRACT_PASS")

    def test_prefix_is_not_pass(self):
        self.assertEqual(classify("PASS logout-all\n", 0, ("logout",))["missing_required"], ["logout"])

    def test_skip_and_fail_remain_unaccepted(self):
        for raw in ("PASS logout\nNOT_RUN another\n", "PASS logout\nFAIL another\n", "PASS logout\nSKIP another\n"):
            with self.subTest(raw=raw):
                self.assertEqual(classify(raw, 0, ("logout",))["verdict"], "INCOMPLETE_OR_FAILED")

    def test_nonzero_exit_is_not_pass(self):
        self.assertEqual(classify("PASS logout\n", 124, ("logout",))["verdict"], "INCOMPLETE_OR_FAILED")

    def test_missing_output_is_not_pass(self):
        self.assertEqual(classify("", 0, ("logout",))["verdict"], "INCOMPLETE_OR_FAILED")

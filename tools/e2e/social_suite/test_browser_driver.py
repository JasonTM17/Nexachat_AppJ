"""Offline checks for the page audit recorder's external-URL allow rules."""

import unittest

from tools.e2e.social_suite.browser_driver import PageAuditRecorder

GITHUB_API = "https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest"


class ExternalUrlAllowTest(unittest.TestCase):
    def setUp(self) -> None:
        self.recorder = PageAuditRecorder(None, "https://nexachat.io.vn")

    def test_scoped_rule_allows_matching_origin(self) -> None:
        with self.recorder.allow(url_substrings=(GITHUB_API,)):
            self.assertTrue(self.recorder._is_external_allowed(GITHUB_API))
            self.assertFalse(self.recorder._is_external_allowed("https://tracker.example/pixel"))

    def test_blanket_failure_rule_does_not_allow_externals(self) -> None:
        with self.recorder.allow(statuses=(401,)):
            self.assertFalse(self.recorder._is_external_allowed(GITHUB_API))

    def test_rule_expires_with_context(self) -> None:
        with self.recorder.allow(url_substrings=(GITHUB_API,)):
            pass
        self.assertFalse(self.recorder._is_external_allowed(GITHUB_API))


if __name__ == "__main__":
    unittest.main()

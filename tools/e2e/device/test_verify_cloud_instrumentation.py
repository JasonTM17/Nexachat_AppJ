import tempfile
import unittest
from pathlib import Path
from tools.e2e.device.verify_cloud_instrumentation import verify

class InstrumentationProofTests(unittest.TestCase):
    def check(self, xml):
        with tempfile.TemporaryDirectory() as tmp:
            p=Path(tmp)/"TEST-device.xml"
            p.write_text(xml,encoding="utf-8")
            return verify({"sample.A":["one","two"]},[p])
    def test_pass(self):
        r=self.check('<testsuite><testcase classname="sample.A" name="one"/><testcase classname="sample.A" name="two"/></testsuite>')
        self.assertEqual(r["status"],"PASS")
    def test_missing(self):
        r=self.check('<testsuite><testcase classname="sample.A" name="one"/></testsuite>')
        self.assertEqual(r["status"],"NOT_PROVEN")
        self.assertEqual(r["missing"],["sample.A#two"])
    def test_skipped_or_failed(self):
        for tag in ("skipped","failure","error"):
            with self.subTest(tag=tag):
                r=self.check(f'<testsuite><testcase classname="sample.A" name="one"><{tag}/></testcase><testcase classname="sample.A" name="two"/></testsuite>')
                self.assertEqual(r["status"],"NOT_PROVEN")
    def test_duplicate(self):
        r=self.check('<testsuite><testcase classname="sample.A" name="one"/><testcase classname="sample.A" name="one"/><testcase classname="sample.A" name="two"/></testsuite>')
        self.assertEqual(r["duplicates"],["sample.A#one"])
    def test_unexpected(self):
        r=self.check('<testsuite><testcase classname="sample.A" name="one"/><testcase classname="sample.A" name="two"/><testcase classname="sample.A" name="other"/></testsuite>')
        self.assertEqual(r["status"],"NOT_PROVEN")
    def test_empty(self):
        r=verify({"sample.A":["one"]},[])
        self.assertEqual(r["status"],"NOT_PROVEN")
    def test_malformed_xml(self):
        self.assertEqual(self.check("<testsuite")["status"],"NOT_PROVEN")

if __name__ == "__main__":
    unittest.main()

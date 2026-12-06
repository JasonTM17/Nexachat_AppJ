#!/usr/bin/env python3
"""Hermetic audit guard tests; do not touch the device, DB, or network."""
import json
import tempfile
import unittest
from pathlib import Path
import stable_journeys as sj
from gap_audit_runner import LANES, BASE, row_result
from gap_audit_report import consolidate


class AuditGuards(unittest.TestCase):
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

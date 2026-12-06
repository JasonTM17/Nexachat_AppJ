#!/usr/bin/env python3
"""Consolidate exact-SHA results without converting missing evidence into PASS."""
import json
import os
import sys
from pathlib import Path
from gap_audit_runner import BASE, LANES, row_result, write_json


def consolidate(lanes_dir, head, job_results):
    output = []
    for lane, cases in LANES.items():
        paths = list((lanes_dir / ("gap-lane-" + lane)).rglob("lane-findings.json"))
        report = None
        if len(paths) == 1:
            try:
                candidate = json.loads(paths[0].read_text(encoding="utf-8"))
                if (isinstance(candidate, dict) and isinstance(candidate.get("results"), list)
                        and all(isinstance(r, dict) and isinstance(r.get("id"), str)
                                and isinstance(r.get("status"), str) for r in candidate["results"])
                        and candidate.get("baseline") == BASE and candidate.get("head") == head
                        and candidate.get("lane") == lane):
                    report = candidate
            except (OSError, ValueError, TypeError):
                pass
        if report is None:
            rows = [row_result(case, "NOT_RUN", "Missing or incorrect-SHA lane report; inspect job steps.")
                    for case in cases]
        else:
            rows = report["results"]
            ids = [r["id"] for r in rows]
            if any(ids.count(case) != 1 for case in cases) or len(ids) != len(set(ids)):
                rows = [row_result(case, "NOT_RUN", "Incomplete or duplicated lane evidence.")
                        for case in cases]
        for row in rows:
            status = row["status"]
            output.append({**row, "lane": lane,
                           "root_cause": "NOT_APPLICABLE" if status == "PASS" else "NOT_ESTABLISHED",
                           "classification": ("SUPPORTED_SCOPED_ASSERTION" if status == "PASS" else
                                              "INCONCLUSIVE_NEEDS_EVIDENCE_REVIEW"),
                           "evidence_artifact": "gap-lane-" + lane})
    all_pass = (all(r["status"] == "PASS" for r in output)
                and all(v == "success" for v in job_results.values()))
    return {"baseline": BASE, "head": head,
            "status": "PASS_SCOPED" if all_pass else "INCOMPLETE_OR_FAILED",
            "job_results": job_results, "findings": output,
            "unverified_physical_or_external": [
                "actual two-device audio/video/WebRTC transport and background FCM delivery",
                "device-wide language change (accessibility sweep uses Android per-app locale)",
                "continuous recording of OTP/deletion is omitted to protect credential-entry evidence",
                "release-signed APK upgrade from historical official artifacts",
                "actual image/document system picker selection, upload, download and playback beyond the existing media slice",
                "continuous visual review with >=3 seconds for each visible action; recorded clips are not visual acceptance",
                "real Google sign-in/email delivery/cloud AI or FTL; not authorized for this campaign",
            ]}


def main():
    lanes_dir, out = map(Path, sys.argv[1:3])
    out.mkdir(parents=True, exist_ok=True)
    result = consolidate(lanes_dir, os.environ["GITHUB_SHA"],
                         {name: os.environ[name + "_RESULT"]
                          for name in ("BUILD", "DEVICE", "BACKEND")})
    write_json(out / "audit-findings.json", result)
    lines = ["# Comprehensive gap audit", "", "Baseline: " + result["baseline"],
             "Exact audit HEAD: " + result["head"], "Status: " + result["status"], "",
             "| Lane | Case | Result | Reason |", "|---|---|---|---|"]
    for r in result["findings"]:
        reason = str(r.get("reason", "")).replace("|", "/").replace("\n", " ")[:300]
        lines.append(f"| {r['lane']} | {r['id']} | {r['status']} | {reason} |")
    lines += ["", "No root cause is asserted solely by the harness status.",
              "Inspect actual row logs, REST/STOMP and pre-cleanup evidence before any fix.",
              "", "## Not accepted by this campaign"]
    lines += ["- " + gap for gap in result["unverified_physical_or_external"]]
    content = "\n".join(lines) + "\n"
    (out / "audit-summary.md").write_text(content, encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
        f.write(content)
    return 0 if result["status"] == "PASS_SCOPED" else 1


if __name__ == "__main__":
    raise SystemExit(main())


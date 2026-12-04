"""Provider-independent lane planning, exact XML proof, and aggregation."""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import uuid
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
MANIFEST = HERE / "cloud_expected_tests.json"
TIMINGS = HERE / "cloud_test_timings.json"
LANES = 3
API = "36"
EXPECTED_COUNT = 30


def read(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def write(path, obj):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(obj, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def digest(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def tests(manifest):
    keys = [f"{cls}#{method}" for cls, methods in manifest.items() for method in methods]
    if (not keys or len(set(keys)) != len(keys)
            or any(not re.fullmatch(r"[\w.]+#\w+", key) for key in keys)):
        raise ValueError("Invalid test manifest")
    return sorted(keys)


def plan_lanes(manifest, timings=None, count=LANES):
    keys = tests(manifest)
    if not 1 <= count <= len(keys):
        raise ValueError("Invalid number of lanes")
    weights = {}
    if not isinstance(timings, dict):
        timings = {}
    for key in keys:
        value = (timings or {}).get(key)
        if isinstance(value, (float, int)) and not isinstance(value, bool) and math.isfinite(value) and value >= 0:
            weights[key] = max(0.001, value)
    # Do not mix partially measured durations with arbitrary 1-second estimates.
    measured = len(weights) == len(keys)
    if not measured:
        weights = dict.fromkeys(keys, 1.0)
    lanes = [{"id": f"lane-{i+1}", "targets": [], "weight": 0.0} for i in range(count)]
    for key in sorted(keys, key=lambda k: (-weights[k], k)):
        lane = min(lanes, key=lambda l: (l["weight"], len(l["targets"]), l["id"]))
        lane["targets"].append(key)
        lane["weight"] += weights[key]
    return {"weight_unit": "seconds" if measured else "test_count",
            "lanes": lanes, "expected": len(keys)}


def validate_plan(plan, manifest, sha):
    targets = [key for lane in plan["lanes"] for key in lane["targets"]]
    if (plan["commit"] != sha or len(targets) != EXPECTED_COUNT
            or sorted(targets) != tests(manifest)
            or [lane["id"] for lane in plan["lanes"]] != [f"lane-{i+1}" for i in range(LANES)]
            or any(not lane["targets"] for lane in plan["lanes"])):
        raise ValueError("Plan does not cover the pinned 30 tests exactly once")


def xml_proof(expected, raw):
    seen = Counter()
    bad, problems = set(), []
    durations = {}
    files = []
    for path in sorted(Path(raw).rglob("*.xml")):
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError) as exc:
            if path.name.lower().startswith(("test_result", "test-")):
                problems.append(f"Malformed result XML: {path.name}: {exc}")
            continue
        if root.tag not in ("testsuite", "testsuites"):
            continue
        files.append(str(path.relative_to(raw)))
        for case in root.iter("testcase"):
            key = f"{case.get('classname', '')}#{case.get('name', '')}"
            seen[key] += 1
            if any(case.find(tag) is not None for tag in ("failure", "error", "skipped")):
                bad.add(key)
            try:
                seconds = float(case.get("time", "nan"))
                if math.isfinite(seconds) and seconds >= 0:
                    durations[key] = seconds
            except ValueError:
                pass
        for suite in root.iter():
            if suite.tag not in ("testsuite", "testsuites"):
                continue
            for attr in ("failures", "errors", "skipped", "disabled"):
                try:
                    if int(suite.get(attr, "0")) != 0:
                        problems.append(f"{path.name}: {attr}={suite.get(attr)}")
                except ValueError:
                    problems.append(f"{path.name}: invalid {attr}")
    expected = set(expected)
    missing = sorted(expected - set(seen))
    duplicates = sorted(k for k, count in seen.items() if count != 1)
    unexpected = sorted(set(seen) - expected)
    passed = sorted(k for k in expected if seen[k] == 1 and k not in bad)
    return {"complete_pass": not (missing or duplicates or unexpected or bad or problems) and bool(files),
            "passed": passed, "nonpass": sorted(bad), "missing": missing,
            "duplicates": duplicates, "unexpected": unexpected, "problems": problems,
            "duration_seconds": {k: durations[k] for k in passed if k in durations}, "xml_files": files}


def video_proof(raw):
    """Verify actual recorded file/stream and decode one frame (not a full decode)."""
    good, bad = [], []
    for path in sorted(Path(raw).rglob("*")):
        if not path.is_file() or path.suffix.lower() not in (".mp4", ".webm"):
            continue
        try:
            report = json.loads(subprocess.check_output(
                ["ffprobe", "-v", "error", "-select_streams", "v:0",
                 "-show_entries", "stream=codec_type,width,height:format=duration",
                 "-of", "json", str(path)], stderr=subprocess.DEVNULL, timeout=30))
            streams = report.get("streams", [])
            duration = float(report.get("format", {}).get("duration", "nan"))
            if not streams or not math.isfinite(duration) or duration <= 0:
                raise ValueError("No positive duration video stream")
            frame = subprocess.run(["ffmpeg", "-v", "error", "-xerror", "-i", str(path),
                                    "-map", "0:v:0", "-frames:v", "1", "-f", "rawvideo",
                                    "-pix_fmt", "gray", "pipe:1"],
                                   capture_output=True, timeout=30)
            if frame.returncode or not frame.stdout:
                raise ValueError("First frame could not be decoded")
            good.append({"file": str(path.relative_to(raw)), "bytes": path.stat().st_size,
                         "duration_seconds": duration, "sha256": digest(path)})
        except (OSError, ValueError, subprocess.SubprocessError) as exc:
            bad.append({"file": str(path.relative_to(raw)), "reason": str(exc)})
    return {"video_ok": bool(good) and not bad, "videos": good, "invalid_videos": bad}


def status_for(exit_code, copied, proof):
    if exit_code == 0 and copied and proof["complete_pass"]:
        return "PASS" if proof.get("video_ok") is True else "VIDEO_NOT_PROVEN"
    if exit_code == 10 and any(proof["nonpass"]):
        return "FAIL_REVIEW"  # Actual non-PASS JUnit; root cause still needs review.
    return "NOT_PROVEN"


def choose_model(catalog, requested=""):
    candidates = []
    for m in catalog.get("androidDeviceCatalog", {}).get("models", []):
        tags = " ".join(m.get("tags", [])).lower().replace("_", " ")
        if (m.get("form") != "PHYSICAL" or m.get("formFactor") != "PHONE"
                or API not in m.get("supportedVersionIds", [])
                or not set(m.get("supportedAbis", [])) & {"arm64-v8a", API + ":arm64-v8a"}
                or m.get("lowFpsVideoRecording") is True
                or "reduced stability" in tags or "deprecated" in tags or "preview" in tags
                or any(v.get("versionId") == API and v.get("deviceCapacity") == "DEVICE_CAPACITY_NONE"
                       for v in m.get("perVersionInfo", []))):
            continue
        if not re.fullmatch("[A-Za-z0-9_.-]+", m["id"]):
            continue
        if requested and requested != m["id"]:
            continue
        candidates.append(m)
    if not candidates:
        raise ValueError("No suitable stable physical arm64 API 36 model. No tests submitted.")
    rank = {"DEVICE_CAPACITY_HIGH": 0, "DEVICE_CAPACITY_MEDIUM": 1, "DEVICE_CAPACITY_LOW": 2}
    def score(m):
        capacity = next((v.get("deviceCapacity") for v in m.get("perVersionInfo", [])
                         if v.get("versionId") == API), "")
        return (rank.get(capacity, 3), m["id"])
    return min(candidates, key=score)


def api_call(url, post=False):
    token = subprocess.check_output(["gcloud", "auth", "print-access-token", "--quiet"], text=True).strip()
    request = urllib.request.Request(url, data=b"{}" if post else None,
                                     headers={"Authorization": f"Bearer {token}", "Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def project():
    p = os.environ.get("FTL_PROJECT", "")
    if not re.fullmatch(r"[a-z][a-z0-9-]{4,28}[a-z0-9]", p):
        raise ValueError("Set FTL_PROJECT to the dedicated Google Cloud test project ID")
    return p


def output(key, value):
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as f:
        f.write(f"{key}={value}\n")


def preflight():
    p = project()
    catalog = api_call("https://testing.googleapis.com/v1/testEnvironmentCatalog/ANDROID?" +
                       urllib.parse.urlencode({"projectId": p}))
    model = choose_model(catalog, os.environ.get("FTL_MODEL", ""))
    settings = api_call(f"https://toolresults.googleapis.com/toolresults/v1beta3/projects/{p}:initializeSettings", post=True)
    bucket = settings.get("defaultBucket", "").removeprefix("gs://")
    if not re.fullmatch(r"[a-z0-9][a-z0-9._-]+", bucket):
        raise ValueError("No valid default Test Lab result bucket")
    print(f"Selected physical device {model['id']} / API {API}; default bucket {bucket}")
    output("model", model["id"])
    output("bucket", bucket)


def apk_identity(apks, sha):
    apks = Path(apks)
    if (apks / "commit.txt").read_text().strip() != sha:
        raise ValueError("APK source commit mismatch")
    identity = {name: digest(apks / name) for name in ("app.apk", "test.apk")}
    expected = read(apks / "identity.json")
    if expected != {"commit": sha, "apk_sha256": identity}:
        raise ValueError("APK digest mismatch")
    return identity


def run_lane(args):
    plan = read(args.plan)
    sha = os.environ["GITHUB_SHA"]
    validate_plan(plan, read(MANIFEST), sha)
    lane = next(l for l in plan["lanes"] if l["id"] == args.lane)
    apks = Path(args.apks)
    identity = apk_identity(apks, sha)
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    model, bucket = os.environ["FTL_MODEL"], os.environ["FTL_BUCKET"]
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", model) or not re.fullmatch(r"[a-z0-9][a-z0-9._-]+", bucket):
        raise ValueError("Invalid model/bucket from preflight")
    p = project()
    run_id = os.environ["GITHUB_RUN_ID"]
    prefix = f"nexa/{run_id}/{os.environ['GITHUB_RUN_ATTEMPT']}/{args.lane}/{uuid.uuid4().hex}"
    uri = f"gs://{bucket}/{prefix}"
    command = ["gcloud", "firebase", "test", "android", "run", f"--project={p}", "--quiet",
               "--type=instrumentation", f"--app={apks/'app.apk'}", f"--test={apks/'test.apk'}",
               f"--device=model={model},version={API},locale=en,orientation=portrait",
               "--test-targets=" + ",".join("class " + k for k in lane["targets"]),
               "--timeout=10m", "--num-flaky-test-attempts=0", "--no-auto-google-login",
               "--no-use-orchestrator", "--record-video", "--performance-metrics",
               f"--results-dir={prefix}",
               "--results-history-name=NexaChat scoped offline device audit",
               f"--client-details=matrixLabel=nexa-{run_id}-{args.lane}"]
    provenance = {"commit": sha, "run_id": run_id, "lane": args.lane, "model": model,
                  "api": API, "apk_sha256": identity, "plan_sha256": digest(args.plan),
                  "targets": lane["targets"], "results_uri": uri,
                  "results_url": f"https://console.cloud.google.com/storage/browser/{bucket}/{prefix}"}
    write(out / "submission.json", provenance)
    started = time.time()
    # A timeout or process failure is NOT a test assertion failure. Never auto-retry.
    try:
        with (out / "gcloud.log").open("w", encoding="utf-8") as log:
            proc = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                    text=True, errors="replace")
            for line in proc.stdout:
                print(line, end="", flush=True)
                log.write(line)
                log.flush()
            rc = proc.wait()
    except OSError as exc:
        print(f"Could not run Test Lab: {exc}", file=sys.stderr)
        rc = 1
    elapsed = round(time.time() - started, 3)
    raw = out / "raw"
    raw.mkdir(exist_ok=True)
    try:
        copied = subprocess.run(["gcloud", "storage", "cp", "--recursive", uri, str(raw),
                                 f"--project={p}", "--quiet"], timeout=300).returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        copied = False
    proof = dict(xml_proof(lane["targets"], raw), **video_proof(raw))
    result = dict(provenance, status=status_for(rc, copied, proof), gcloud_exit=rc,
                  evidence_copied=copied, cli_wall_seconds=elapsed,
                  started_epoch=started, ended_epoch=started+elapsed, **proof)
    write(out / "proof.json", result)
    print(json.dumps({k: result[k] for k in ("lane", "status", "gcloud_exit", "cli_wall_seconds", "missing", "nonpass")}, indent=2))
    return 0 if result["status"] == "PASS" else 1


def aggregate(plan, identity, proofs, model, run_id, plan_sha):
    results, durations, starts, ends = [], {}, [], []
    for lane in plan["lanes"]:
        candidates = [p for p in proofs if p.get("lane") == lane["id"]]
        result = {"lane": lane["id"], "expected": len(lane["targets"]), "status": "NOT_PROVEN", "passed": 0}
        if len(candidates) == 1:
            p = candidates[0]
            valid = (p.get("commit") == plan["commit"] and p.get("apk_sha256") == identity
                     and p.get("run_id") == run_id and p.get("plan_sha256") == plan_sha
                     and p.get("model") == model and p.get("api") == API
                     and p.get("targets") == lane["targets"])
            if valid:
                result.update(status=p.get("status", "NOT_PROVEN"), results_url=p.get("results_url"),
                              cli_wall_seconds=p.get("cli_wall_seconds"), videos=len(p.get("videos", [])),
                              passed=len(set(p.get("passed", [])) & set(lane["targets"])))
                if not (result["status"] == "PASS" and result["passed"] == result["expected"]
                        and p.get("complete_pass") is True and p.get("gcloud_exit") == 0
                        and p.get("evidence_copied") is True and p.get("video_ok") is True
                        and bool(p.get("videos"))):
                    result["status"] = result["status"] if result["status"] in ("FAIL_REVIEW", "VIDEO_NOT_PROVEN") else "NOT_PROVEN"
                    result["passed"] = 0
                else:
                    lane_times = {k: v for k, v in p.get("duration_seconds", {}).items()
                                  if k in lane["targets"] and isinstance(v, (float, int))
                                  and math.isfinite(v) and v >= 0}
                    durations.update(lane_times)
                    if len(lane_times) == len(lane["targets"]):
                        result["junit_seconds"] = round(sum(lane_times.values()), 3)
                    start, end = p.get("started_epoch"), p.get("ended_epoch")
                    if isinstance(start, (float, int)) and isinstance(end, (float, int)) and end >= start:
                        starts.append(start)
                        ends.append(end)
            else:
                result["reason"] = "Provenance mismatch"
        else:
            result["reason"] = "Missing or duplicate lane proof"
        results.append(result)
    passed = sum(r["passed"] for r in results)
    return {"status": "SCOPED_DEVICE_PASS" if passed == EXPECTED_COUNT else "NOT_PROVEN",
            "expected": EXPECTED_COUNT, "passed": passed, "lanes": results, "model": model, "api": API,
            "duration_seconds": durations, "commit": plan["commit"],
            "observed_cli_span_seconds": round(max(ends)-min(starts), 3) if len(starts) == LANES else None,
            "junit_sum_seconds": round(sum(durations.values()), 3) if len(durations) == EXPECTED_COUNT else None,
            "longest_junit_lane_seconds": max(r["junit_seconds"] for r in results) if all("junit_seconds" in r for r in results) else None,
            "scope": "29 database/outbox/migrations + 1 call header UI. No live chat/call or UX benchmark."}


def summarize(args):
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    if not args.requested:
        ready = os.environ.get("PREREQUISITES_OK") == "true"
        result = {"status": "BUILD_ONLY" if ready else "BUILD_NOT_PROVEN", "expected": EXPECTED_COUNT, "passed": 0, "lanes": [],
                  "scope": "No physical runs requested; no device PASS."}
        rc = 0 if ready else 1
    else:
        try:
            if os.environ.get("PREREQUISITES_OK") != "true":
                raise ValueError("Build, plan or cloud preflight failed")
            plan = read(args.plan)
            sha = os.environ["GITHUB_SHA"]
            validate_plan(plan, read(MANIFEST), sha)
            identity = apk_identity(args.apks, sha)
            proofs = [read(p) for p in Path(args.evidence).rglob("proof.json")]
            result = aggregate(plan, identity, proofs, os.environ.get("FTL_MODEL", ""),
                               os.environ["GITHUB_RUN_ID"], digest(args.plan))
        except (OSError, ValueError, KeyError) as exc:
            result = {"status": "NOT_PROVEN", "expected": EXPECTED_COUNT, "passed": 0, "lanes": [],
                      "scope": f"Missing/invalid build, plan, cloud preflight or evidence: {exc}"}
        rc = 0 if result["status"] == "SCOPED_DEVICE_PASS" else 1
        if rc == 0 and len(result["duration_seconds"]) == EXPECTED_COUNT:
            write(out / "timings-next.json", {"model": result["model"], "api": API,
                  "source_commit": result["commit"], "duration_seconds": result["duration_seconds"]})
    write(out / "summary.json", result)
    lines = [f"## {result['status']}: {result['passed']}/{EXPECTED_COUNT} physical instrumentation PASS",
             "", result["scope"], "", "| Lane | Result | Proven PASS | Playable videos | CLI wall (s) |",
             "| --- | --- | ---: | ---: | ---: |"]
    for lane in result["lanes"]:
        name = lane["lane"]
        if lane.get("results_url"):
            name = f"[{name}]({lane['results_url']})"
        lines.append(f"| {name} | {lane['status']} | {lane['passed']}/{lane['expected']} | {lane.get('videos', 0)} | {lane.get('cli_wall_seconds', '-')} |")
    if result.get("junit_sum_seconds") is not None:
        lines += ["", f"Sum of 30 JUnit case durations: {result['junit_sum_seconds']} s.",
                  f"Longest lane JUnit sum: {result['longest_junit_lane_seconds']} s.",
                  f"Observed cloud CLI submission span (includes queues): {result['observed_cli_span_seconds']} s."]
    lines += ["", "CLI wall time includes scheduling/polling, not user-perceived latency.",
              "Device CPU/RAM/network evidence is in lane artifacts when available. At least one playable screen recording is required per PASS lane.",
              "Media peer-render, two-actor live calls, startup/jank, message delivery and reconnect measurements remain NOT_PROVEN."]
    report = "\n".join(lines) + "\n"
    (out / "SUMMARY.md").write_text(report, encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as f:
        f.write(report)
    return rc


def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)
    a = sub.add_parser("plan")
    a.add_argument("--out", required=True)
    a = sub.add_parser("seal")
    a.add_argument("--apks", required=True)
    sub.add_parser("preflight")
    a = sub.add_parser("run")
    for field in ("plan", "apks", "lane", "out"):
        a.add_argument("--" + field, required=True)
    a = sub.add_parser("summary")
    for field in ("plan", "apks", "evidence", "out"):
        a.add_argument("--" + field, required=True)
    a.add_argument("--requested", action="store_true")
    args = p.parse_args()
    if args.cmd == "plan":
        manifest = read(MANIFEST)
        prior = read(TIMINGS) if TIMINGS.exists() else {}
        # Only use timings when a specific matching model was pinned.
        durations = prior.get("duration_seconds") if prior.get("api") == API and prior.get("model") == os.environ.get("FTL_MODEL") else None
        plan = dict(plan_lanes(manifest, durations), commit=os.environ["GITHUB_SHA"])
        validate_plan(plan, manifest, os.environ["GITHUB_SHA"])
        write(args.out, plan)
        print(json.dumps(plan, indent=2))
    elif args.cmd == "seal":
        apks = Path(args.apks)
        sha = os.environ["GITHUB_SHA"]
        (apks / "commit.txt").write_text(sha+"\n", encoding="utf-8")
        write(apks / "identity.json", {"commit": sha, "apk_sha256": {n: digest(apks / n) for n in ("app.apk", "test.apk")}})
    elif args.cmd == "preflight":
        preflight()
    elif args.cmd == "run":
        return run_lane(args)
    else:
        return summarize(args)
    return 0


if __name__ == "__main__":
    sys.exit(main())

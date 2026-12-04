"""Fail closed unless every expected instrumentation method passed on this device."""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def verify(manifest: dict[str, list[str]], paths: list[Path]) -> dict:
    expected = {(cls, name) for cls, names in manifest.items() for name in names}
    if not expected or any(not names for names in manifest.values()) or sum(map(len, manifest.values())) != len(expected):
        raise ValueError("invalid or empty expected test manifest")
    seen = Counter()
    problems = []
    for path in sorted(paths):
        try:
            root = ET.parse(path).getroot()
        except (OSError, ET.ParseError) as exc:
            problems.append(f"{path.name}: invalid XML: {exc}")
            continue
        for case in root.iter("testcase"):
            key = (case.get("classname", ""), case.get("name", ""))
            seen[key] += 1
            if case.find("failure") is not None or case.find("error") is not None or case.find("skipped") is not None:
                problems.append(f"Non-PASS: {key[0]}#{key[1]}")
        for suite in root.iter("testsuite"):
            for attr in ("failures", "errors", "skipped"):
                if int(suite.get(attr, "0")):
                    problems.append(f"{path.name}: {attr}={suite.get(attr)}")
    missing = sorted(expected - set(seen))
    duplicates = sorted(k for k, count in seen.items() if count != 1)
    unexpected = sorted(k for k in seen if k not in expected)
    return {
        "status": "PASS" if not (missing or duplicates or unexpected or problems) else "NOT_PROVEN",
        "expected": len(expected),
        "reported": len(seen),
        "missing": ["#".join(k) for k in missing],
        "duplicates": ["#".join(k) for k in duplicates],
        "unexpected": ["#".join(k) for k in unexpected],
        "problems": problems,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--xml-dir", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    result = verify(manifest, list(args.xml_dir.rglob("TEST-*.xml")))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))
    return 0 if result["status"] == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())

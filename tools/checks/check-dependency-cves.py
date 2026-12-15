#!/usr/bin/env python3
"""Fail the build when a Maven runtime or Android catalog dependency has an un-reviewed OSV advisory.

The allow-list records advisories that were reviewed and found unreachable in
this application (for example HTML-view/SSE APIs that a JSON-only REST service
does not use). Every entry includes the exact package/version it was reviewed
against; a new advisory or a dependency bump fails the gate until re-reviewed.

Android catalog entries without a literal version are resolved from the BOM POM
declared in the catalog; the gate fails closed when such an entry cannot be
resolved. Gradle transitive dependencies are outside this catalog-level scan.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import tomllib
import urllib.error
import urllib.request
import xml.etree.ElementTree as ElementTree
from pathlib import Path

OSV_BATCH_URL = "https://api.osv.dev/v1/querybatch"
GOOGLE_MAVEN_BASE = "https://dl.google.com/dl/android/maven2"
MAVEN_CENTRAL_BASE = "https://repo1.maven.org/maven2"
# group:artifact:type[:classifier]:version:scope — the classifier is optional.
DEPENDENCY_PATTERN = re.compile(
    r"^\s+([^:\s]+):([^:\s]+):[^:\s]+(?::[^:\s]+)?:([^:\s]+):[^:\s]+"
)
ALLOWLIST_NAME = "dependency-cve-allowlist.json"


def repo_root() -> Path:
    return Path(__file__).resolve().parents[2]


def maven_dependencies(root: Path, dependency_file: Path | None) -> list[tuple[str, str, str]]:
    if dependency_file is not None:
        text = dependency_file.read_text(encoding="utf-8")
    else:
        server = root / "server"
        with tempfile.NamedTemporaryFile(suffix=".txt", delete=False) as handle:
            output = Path(handle.name)
        try:
            command = [
                shutil.which("mvn") or ("mvn.cmd" if os.name == "nt" else "mvn"),
                "-B", "-q", "dependency:list",
                "-DincludeScope=runtime",
                f"-DoutputFile={output}",
                "-DappendOutput=false",
            ]
            completed = subprocess.run(
                command, cwd=server, text=True, capture_output=True, check=False
            )
            if completed.returncode != 0:
                sys.stderr.write("Maven dependency resolution failed:\n")
                sys.stderr.write(completed.stderr[-4000:] + "\n")
                raise SystemExit(2)
            text = output.read_text(encoding="utf-8")
        finally:
            output.unlink(missing_ok=True)

    dependencies: list[tuple[str, str, str]] = []
    seen: set[tuple[str, str, str]] = set()
    for line in text.splitlines():
        match = DEPENDENCY_PATTERN.match(line)
        if not match:
            continue
        group, artifact, version = match.groups()
        key = (group, artifact, version)
        if key not in seen:
            seen.add(key)
            dependencies.append(key)
    return dependencies


def _catalog_data(catalog_file: Path) -> dict:
    data = tomllib.loads(catalog_file.read_text(encoding="utf-8"))
    versions = data.get("versions", {})
    libraries = data.get("libraries", {})
    if not isinstance(versions, dict) or not isinstance(libraries, dict):
        raise ValueError("Gradle version catalog is missing [versions] or [libraries]")
    return {"versions": versions, "libraries": libraries}


def _catalog_entry(entry: object, versions: dict) -> tuple[str | None, str | None, str | None]:
    group = artifact = version = None
    if isinstance(entry, str):
        parts = entry.split(":")
        if len(parts) >= 3:
            group, artifact, version = parts[0], parts[1], parts[2]
    elif isinstance(entry, dict):
        group = entry.get("group")
        artifact = entry.get("name")
        raw_version = entry.get("version")
        if isinstance(raw_version, dict):
            ref = raw_version.get("ref")
            version = versions.get(ref) if isinstance(ref, str) else None
        elif isinstance(raw_version, str):
            version = raw_version
    return tuple(
        value.strip() if isinstance(value, str) and value.strip() else None
        for value in (group, artifact, version)
    )


def gradle_dependencies(root: Path,
                        catalog_file: Path | None = None,
                        bom_versions: dict[tuple[str, str], str] | None = None,
                        strict: bool = False) -> list[tuple[str, str, str]]:
    """Read Maven coordinates from the Android Gradle version catalog.

    Versionless entries are resolved through the declared BOM POM when
    ``bom_versions`` is supplied. Without it (for offline unit tests) they are
    skipped. ``strict`` fails closed when a versionless entry remains
    unresolved, so the security gate cannot silently omit such a dependency.
    """
    path = catalog_file if catalog_file is not None else root / "android" / "gradle" / "libs.versions.toml"
    if not path.is_file():
        return []
    data = _catalog_data(path)
    versions = data["versions"]
    libraries = data["libraries"]
    dependencies: list[tuple[str, str, str]] = []
    seen: set[tuple[str, str, str]] = set()
    unresolved: list[str] = []
    for alias, entry in libraries.items():
        group, artifact, version = _catalog_entry(entry, versions)
        if group and artifact and version is None and bom_versions is not None:
            version = bom_versions.get((group, artifact))
        if not (group and artifact and version):
            if bom_versions is not None and group and artifact:
                unresolved.append(f"{alias} ({group}:{artifact})")
            continue
        key = (group, artifact, version)
        if key not in seen:
            seen.add(key)
            dependencies.append(key)
    if strict and unresolved:
        raise ValueError("unresolved BOM-managed Gradle entries: " + ", ".join(unresolved))
    return dependencies


def parse_bom_pom(pom_bytes: bytes) -> dict[tuple[str, str], str]:
    """Extracts dependencyManagement versions from a Maven BOM POM."""
    try:
        root = ElementTree.fromstring(pom_bytes)
    except ElementTree.ParseError as error:
        raise ValueError(f"BOM POM is not valid XML: {error}") from error
    managed: dict[tuple[str, str], str] = {}
    for dependency in root.findall(".//{*}dependencyManagement/{*}dependencies/{*}dependency"):
        group = dependency.findtext("{*}groupId")
        artifact = dependency.findtext("{*}artifactId")
        version = dependency.findtext("{*}version")
        if group and artifact and version:
            managed[(group.strip(), artifact.strip())] = version.strip()
    if not managed:
        raise ValueError("BOM POM has no dependencyManagement entries")
    return managed


def _fetch_bytes(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "nexachat-cve-gate"})
    with urllib.request.urlopen(request, timeout=60) as response:
        return response.read()


def fetch_bom_versions(root: Path,
                       catalog_file: Path | None = None,
                       fetch: object = None) -> dict[tuple[str, str], str]:
    """Resolves versionless catalog entries from each declared BOM POM."""
    path = catalog_file if catalog_file is not None else root / "android" / "gradle" / "libs.versions.toml"
    if not path.is_file():
        return {}
    data = _catalog_data(path)
    versions = data["versions"]
    libraries = data["libraries"]
    has_versionless = any(
        _catalog_entry(entry, versions)[0] is not None and _catalog_entry(entry, versions)[2] is None
        for entry in libraries.values()
    )
    if not has_versionless:
        return {}
    fetcher = fetch if fetch is not None else _fetch_bytes
    managed: dict[tuple[str, str], str] = {}
    for entry in libraries.values():
        group, artifact, version = _catalog_entry(entry, versions)
        if not (group and artifact and version and artifact.endswith("-bom")):
            continue
        relative = f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}.pom"
        last_error: Exception | None = None
        found = None
        for base in (GOOGLE_MAVEN_BASE, MAVEN_CENTRAL_BASE):
            try:
                found = parse_bom_pom(fetcher(f"{base}/{relative}"))
                break
            except (OSError, urllib.error.URLError, ValueError) as error:
                last_error = error
        if found is None:
            raise ValueError(f"Could not resolve BOM {group}:{artifact}:{version}: {last_error}")
        managed.update(found)
    return managed


def parse_osv_response(payload: object, expected: int) -> list[dict]:
    if not isinstance(payload, dict):
        raise ValueError("OSV response was not a JSON object")
    batch_results = payload.get("results")
    if not isinstance(batch_results, list):
        raise ValueError(f"OSV response is missing results for {expected} queries")
    if len(batch_results) != expected:
        raise ValueError(
            f"OSV response returned {len(batch_results)} results for {expected} queries"
        )
    if not all(isinstance(item, dict) for item in batch_results):
        raise ValueError("OSV response contained a non-object result entry")
    return batch_results


def query_osv(dependencies: list[tuple[str, str, str]]) -> list[dict]:
    queries = [
        {"package": {"ecosystem": "Maven", "name": f"{group}:{artifact}"}, "version": version}
        for group, artifact, version in dependencies
    ]
    results: list[dict] = []
    for start in range(0, len(queries), 200):
        batch = queries[start:start + 200]
        payload = json.dumps({"queries": batch}).encode("utf-8")
        last_error: Exception | None = None
        for attempt in range(3):
            try:
                request = urllib.request.Request(
                    OSV_BATCH_URL,
                    data=payload,
                    headers={"Content-Type": "application/json", "User-Agent": "nexachat-cve-gate"},
                    method="POST",
                )
                with urllib.request.urlopen(request, timeout=60) as response:
                    batch_results = parse_osv_response(json.load(response), len(batch))
                results.extend(batch_results)
                last_error = None
                break
            except (OSError, urllib.error.URLError, ValueError) as error:
                last_error = error
                if attempt < 2:
                    time.sleep(2 * (attempt + 1))
        if last_error is not None:
            sys.stderr.write(f"OSV query failed: {last_error}\n")
            raise SystemExit(2)
    return results


def load_allowlist(root: Path, explicit: Path | None) -> list[dict]:
    path = explicit if explicit is not None else root / "tools" / "checks" / ALLOWLIST_NAME
    if not path.is_file():
        return []
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, dict):
        raise ValueError("Dependency CVE allow-list must be a JSON object")
    entries = data.get("entries", [])
    if not isinstance(entries, list):
        raise ValueError("Dependency CVE allow-list entries must be a list")
    for index, entry in enumerate(entries):
        if not isinstance(entry, dict):
            raise ValueError(f"Dependency CVE allow-list entry {index} must be an object")
        for field in ("package", "version"):
            value = entry.get(field)
            if not isinstance(value, str) or not value.strip():
                raise ValueError(
                    f"Dependency CVE allow-list entry {index} must include a non-empty {field}"
                )
    return entries


def is_allowed(finding: dict, package: str, version: str, entries: list[dict]) -> bool:
    ids = {finding.get("id", "")}
    ids.update(finding.get("aliases", []))
    for entry in entries:
        if entry.get("package") != package or entry.get("version") != version:
            continue
        allowed_ids = {entry.get("id", "")}
        allowed_ids.update(entry.get("aliases", []))
        if ids & allowed_ids:
            return True
    return False


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--repo-root", type=Path, default=None)
    parser.add_argument("--deps-file", type=Path, default=None)
    parser.add_argument("--gradle-catalog", type=Path, default=None)
    parser.add_argument("--allowlist", type=Path, default=None)
    args = parser.parse_args()
    root = args.repo_root.resolve() if args.repo_root else repo_root()

    maven = maven_dependencies(root, args.deps_file)
    if not maven:
        print("No Maven runtime dependencies found; refusing to report a clean scan.",
              file=sys.stderr)
        return 2
    maven_results = query_osv(maven)
    if len(maven_results) != len(maven):
        print(f"OSV response returned {len(maven_results)} results for {len(maven)} dependencies",
              file=sys.stderr)
        return 2
    try:
        bom_versions = fetch_bom_versions(root, args.gradle_catalog)
        gradle = gradle_dependencies(root, args.gradle_catalog, bom_versions, strict=True)
    except (OSError, ValueError) as error:
        print(f"Could not read the Android Gradle catalog: {error}", file=sys.stderr)
        return 2
    if not gradle:
        print("No Android Gradle dependencies found; refusing to report a clean scan.",
              file=sys.stderr)
        return 2
    gradle_results = query_osv(gradle)
    if len(gradle_results) != len(gradle):
        print(f"OSV response returned {len(gradle_results)} results for {len(gradle)} dependencies",
              file=sys.stderr)
        return 2
    try:
        allowlist = load_allowlist(root, args.allowlist)
    except (OSError, ValueError) as error:
        print(f"Could not read dependency CVE allow-list: {error}", file=sys.stderr)
        return 2

    failures: list[str] = []
    allowed_count = 0
    for dependencies, results in ((maven, maven_results), (gradle, gradle_results)):
        for (group, artifact, version), result in zip(dependencies, results):
            package = f"{group}:{artifact}"
            for finding in result.get("vulns", []):
                if is_allowed(finding, package, version, allowlist):
                    allowed_count += 1
                    continue
                aliases = ",".join(finding.get("aliases", [])[:3])
                failures.append(
                    f"{package} {version}: {finding.get('id')} {aliases} "
                    f"{finding.get('summary', '')[:120]}"
                )

    print(f"Scanned {len(maven)} Maven runtime and {len(gradle)} Android Gradle dependencies; "
          f"{allowed_count} allow-listed advisory match(es).")
    if failures:
        print("Un-reviewed dependency advisories:", file=sys.stderr)
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1
    print("No un-reviewed dependency advisories found.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

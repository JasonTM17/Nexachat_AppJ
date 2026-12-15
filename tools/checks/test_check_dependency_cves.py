#!/usr/bin/env python3
"""Unit tests for the Maven OSV dependency CVE gate."""
from __future__ import annotations

import importlib.util
import json
import sys
import tempfile
import unittest
from contextlib import redirect_stderr
from io import StringIO
from pathlib import Path
from unittest import mock

MODULE_PATH = Path(__file__).resolve().parent / "check-dependency-cves.py"
spec = importlib.util.spec_from_file_location("check_dependency_cves", MODULE_PATH)
if spec is None or spec.loader is None:
    raise ImportError(f"Cannot load module from {MODULE_PATH}")
cve_gate = importlib.util.module_from_spec(spec)
spec.loader.exec_module(cve_gate)


class _FakeResponse:
    def __init__(self, payload):
        self._payload = json.dumps(payload).encode("utf-8")

    def read(self) -> bytes:
        return self._payload

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class MavenDependencyParsingTest(unittest.TestCase):
    def test_parses_plain_and_classified_dependencies_without_using_classifier_as_version(self) -> None:
        listing = "\n".join([
            "The following files have been resolved:",
            "   org.springframework:spring-core:jar:6.2.19:compile -- module spring.core",
            "   io.netty:netty-transport-native-epoll:jar:linux-x86_64:4.1.100.Final:runtime",
            "   org.springframework:spring-core:jar:6.2.19:compile -- module spring.core",
            "   io.netty:netty-transport-native-epoll:jar:linux-aarch_64:4.1.100.Final:runtime",
        ])
        with tempfile.TemporaryDirectory() as tmp:
            deps_file = Path(tmp) / "deps.txt"
            deps_file.write_text(listing, encoding="utf-8")

            dependencies = cve_gate.maven_dependencies(Path(tmp), deps_file)

        self.assertEqual(
            [
                ("org.springframework", "spring-core", "6.2.19"),
                ("io.netty", "netty-transport-native-epoll", "4.1.100.Final"),
            ],
            dependencies,
        )

    def test_empty_listing_is_not_a_clean_scan(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            deps_file = Path(tmp) / "deps.txt"
            deps_file.write_text("The following files have been resolved:\n", encoding="utf-8")
            with mock.patch.object(
                sys, "argv", ["check-dependency-cves.py", "--repo-root", tmp, "--deps-file", str(deps_file)]
            ), redirect_stderr(StringIO()):
                self.assertEqual(2, cve_gate.main())


class OsvResponseValidationTest(unittest.TestCase):
    def test_accepts_complete_batch(self) -> None:
        payload = {"results": [{}, {"vulns": [{"id": "GHSA-test"}]}]}
        self.assertEqual(payload["results"], cve_gate.parse_osv_response(payload, 2))

    def test_rejects_missing_or_truncated_results(self) -> None:
        for payload in ({}, {"results": None}, {"results": []}, {"results": [{}]}, {"results": [None, {}]}):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                cve_gate.parse_osv_response(payload, 2)

    def test_query_fails_closed_when_osv_returns_no_results(self) -> None:
        dependencies = [("org.example", "demo", "1.0.0")]
        with mock.patch.object(
            cve_gate.urllib.request, "urlopen", return_value=_FakeResponse({})
        ), mock.patch.object(cve_gate.time, "sleep", return_value=None), redirect_stderr(StringIO()):
            with self.assertRaises(SystemExit) as raised:
                cve_gate.query_osv(dependencies)
        self.assertEqual(2, raised.exception.code)

    def test_main_fails_closed_when_result_count_does_not_match(self) -> None:
        dependencies = [("org.example", "demo", "1.0.0"), ("org.example", "other", "2.0.0")]
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(
            cve_gate, "maven_dependencies", return_value=dependencies
        ), mock.patch.object(
            cve_gate, "query_osv", return_value=[{}]
        ), mock.patch.object(
            sys, "argv", ["check-dependency-cves.py", "--repo-root", tmp]
        ), redirect_stderr(StringIO()) as stderr:
            self.assertEqual(2, cve_gate.main())
        self.assertIn("1 results for 2 dependencies", stderr.getvalue())


class GradleCatalogParsingTest(unittest.TestCase):
    def test_parses_referenced_and_literal_versions_and_skips_bom_managed_entries(self) -> None:
        catalog_text = """
[versions]
appcompat = "1.7.0"

[libraries]
androidx-appcompat = { group = "androidx.appcompat", name = "appcompat", version.ref = "appcompat" }
tink-android = { group = "com.google.crypto.tink", name = "tink-android", version = "1.24.0" }
firebase-auth = { group = "com.google.firebase", name = "firebase-auth" }
"""
        with tempfile.TemporaryDirectory() as tmp:
            catalog = Path(tmp) / "libs.versions.toml"
            catalog.write_text(catalog_text, encoding="utf-8")
            dependencies = cve_gate.gradle_dependencies(Path(tmp), catalog)
        self.assertEqual(
            [
                ("androidx.appcompat", "appcompat", "1.7.0"),
                ("com.google.crypto.tink", "tink-android", "1.24.0"),
            ],
            dependencies,
        )

    def test_missing_gradle_catalog_is_not_a_clean_scan(self) -> None:
        dependencies = [("org.example", "demo", "1.0.0")]
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(
            cve_gate, "maven_dependencies", return_value=dependencies
        ), mock.patch.object(
            cve_gate, "query_osv", return_value=[{}]
        ), mock.patch.object(
            sys, "argv", ["check-dependency-cves.py", "--repo-root", tmp]
        ), redirect_stderr(StringIO()) as stderr:
            self.assertEqual(2, cve_gate.main())
        self.assertIn("Android Gradle dependencies", stderr.getvalue())


class AllowlistValidationTest(unittest.TestCase):
    def test_allowlist_entry_requires_non_empty_package_and_version(self) -> None:
        invalid_entries = [
            {"id": "GHSA-test"},
            {"id": "GHSA-test", "package": "org.example:demo"},
            {"id": "GHSA-test", "package": "org.example:demo", "version": ""},
            {"id": "GHSA-test", "package": " ", "version": "1.0.0"},
        ]
        for entry in invalid_entries:
            with self.subTest(entry=entry), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / "allowlist.json"
                path.write_text(json.dumps({"entries": [entry]}), encoding="utf-8")
                with self.assertRaises(ValueError):
                    cve_gate.load_allowlist(Path(tmp), path)

    def test_allowlisted_advisory_matches_only_exact_package_and_version(self) -> None:
        finding = {"id": "GHSA-test", "aliases": ["CVE-2026-0001"]}
        entries = [{
            "id": "GHSA-test",
            "aliases": ["CVE-2026-0001"],
            "package": "org.example:demo",
            "version": "1.0.0",
        }]
        self.assertTrue(cve_gate.is_allowed(finding, "org.example:demo", "1.0.0", entries))
        self.assertFalse(cve_gate.is_allowed(finding, "org.example:other", "1.0.0", entries))
        self.assertFalse(cve_gate.is_allowed(finding, "org.example:demo", "2.0.0", entries))

    def test_invalid_allowlist_fails_gate_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "allowlist.json"
            path.write_text(json.dumps({"entries": [{"id": "GHSA-test"}]}), encoding="utf-8")
            with mock.patch.object(cve_gate, "maven_dependencies", return_value=[("org.example", "demo", "1.0.0")]),                     mock.patch.object(cve_gate, "query_osv", return_value=[{}]),                     mock.patch.object(sys, "argv", [
                        "check-dependency-cves.py", "--repo-root", tmp, "--allowlist", str(path)
                    ]), redirect_stderr(StringIO()):
                self.assertEqual(2, cve_gate.main())


class GradleBomResolutionTest(unittest.TestCase):
    CATALOG = """
[versions]
firebase-bom = "33.1.2"

[libraries]
firebase-bom = { group = "com.google.firebase", name = "firebase-bom", version.ref = "firebase-bom" }
firebase-auth = { group = "com.google.firebase", name = "firebase-auth" }
"""

    POM = b"""<project xmlns="http://maven.apache.org/POM/4.0.0">
<dependencyManagement><dependencies>
<dependency><groupId>com.google.firebase</groupId><artifactId>firebase-auth</artifactId><version>23.0.0</version></dependency>
<dependency><groupId>com.google.firebase</groupId><artifactId>firebase-messaging</artifactId><version>24.0.0</version></dependency>
</dependencies></dependencyManagement></project>"""

    def test_resolves_bom_managed_entries_and_fails_closed_when_unresolved(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            catalog = Path(tmp) / "libs.versions.toml"
            catalog.write_text(self.CATALOG, encoding="utf-8")
            dependencies = cve_gate.gradle_dependencies(
                Path(tmp), catalog, {("com.google.firebase", "firebase-auth"): "23.0.0"}
            )
            self.assertEqual(
                [
                    ("com.google.firebase", "firebase-bom", "33.1.2"),
                    ("com.google.firebase", "firebase-auth", "23.0.0"),
                ],
                dependencies,
            )
            with self.assertRaises(ValueError):
                cve_gate.gradle_dependencies(Path(tmp), catalog, {}, strict=True)

    def test_parses_bom_pom_and_fetches_declared_bom(self) -> None:
        self.assertEqual(
            {
                ("com.google.firebase", "firebase-auth"): "23.0.0",
                ("com.google.firebase", "firebase-messaging"): "24.0.0",
            },
            cve_gate.parse_bom_pom(self.POM),
        )
        calls = []

        def fake_fetch(url):
            calls.append(url)
            return self.POM

        with tempfile.TemporaryDirectory() as tmp:
            catalog = Path(tmp) / "libs.versions.toml"
            catalog.write_text(self.CATALOG, encoding="utf-8")
            versions = cve_gate.fetch_bom_versions(Path(tmp), catalog, fetch=fake_fetch)
        self.assertEqual(
            {
                ("com.google.firebase", "firebase-auth"): "23.0.0",
                ("com.google.firebase", "firebase-messaging"): "24.0.0",
            },
            versions,
        )
        self.assertEqual(1, len(calls))
        self.assertIn("firebase-bom/33.1.2/firebase-bom-33.1.2.pom", calls[0])



if __name__ == "__main__":
    unittest.main()

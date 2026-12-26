#!/usr/bin/env python3
"""
Test and validation script for NexaChat static site and Digital Asset Links.
Runs on standard Python 3; when Node is available it also runs
`node tools/release/version-site-assets.mjs --check` for the generated
/social/v/<hash>/ asset tree (the manifest, tree and shell are still verified
structurally in Python when Node is absent).
Validates:
1. JSON files parse correctly.
2. Digital Asset Links (.well-known/assetlinks.json) structure, package name matching
   android/app/build.gradle, and 32 colon-separated uppercase hex byte fingerprints.
3. Assetlinks serving criteria: Content-Type: application/json, no redirect, no Set-Cookie, status 200.
4. Required security headers and rewrites exist in vercel.json.
5. No third-party resources in HTML/CSS/JS beyond approved GitHub release and support URLs.
6. No inline scripts, styles, or event handlers in HTML.
7. Token validator matches Android InviteLinkParser rules on valid/invalid test vectors.
8. Content-hashed /social/v/<hash>/ Social asset tree, manifest and rewritten shell are fresh.
9. Optional live HTTP check against --url <base-url>.
"""

import argparse
import hashlib
import html.parser
import http.server
import json
import os
import re
import shutil
import socketserver
import subprocess
import sys
import threading
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone
from urllib.parse import urlsplit

SITE_DIR = os.path.dirname(os.path.abspath(__file__))
REPO_DIR = os.path.dirname(SITE_DIR)

FINGERPRINT_PATTERN = re.compile(r"^[0-9A-F]{2}(:[0-9A-F]{2}){31}$")
# Certificate that signs every published release APK (CI secret and the local release
# keystore). The release workflow requires it to be the FIRST fingerprint.
EXPECTED_RELEASE_SIGNING_FINGERPRINT = (
    "E7:41:9A:48:A4:9D:20:4E:55:70:60:6E:B8:33:96:8D:CD:A7:28:E2:AC:99:D7:24:3B:2C:FE:8C:15:8A:39:DF"
)
EXPECTED_UPLOAD_FINGERPRINT = (
    "AA:A9:6B:96:7C:ED:C6:78:DE:9C:77:35:78:5C:87:8C:B2:5D:AA:43:52:9B:E0:DF:EF:0B:73:93:4D:BE:01:7A"
)
EXPECTED_PACKAGE_NAME = "com.nexachat"
OFFICIAL_RELEASE_PAGE_URL = "https://github.com/JasonTM17/Nexachat_AppJ/releases/latest"
OFFICIAL_RELEASES_URL = "https://github.com/JasonTM17/Nexachat_AppJ/releases"
OFFICIAL_LATEST_RELEASE_API_URL = "https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest"
SUPPORT_ISSUES_URL = "https://github.com/JasonTM17/Nexachat_AppJ/issues"
DOWNLOAD_PAGE = "download.html"
DOWNLOAD_SCRIPT = "download.js"
DOWNLOAD_ALLOWED_EXTERNAL_URLS = frozenset({
    OFFICIAL_RELEASE_PAGE_URL,
    OFFICIAL_RELEASES_URL,
})
ANDROID_API_TO_VERSION = {
    21: "5.0",
    23: "6.0",
    24: "7.0",
    26: "8.0",
    28: "9",
    29: "10",
    30: "11",
    31: "12",
    33: "13",
    34: "14",
    35: "15",
    36: "16",
}


def log_pass(msg):
    print(f"[PASS] {msg}")


def log_fail(msg):
    print(f"[FAIL] {msg}")


def log_info(msg):
    print(f"[INFO] {msg}")


def test_json_files():
    failures = []
    # 1. vercel.json
    vercel_path = os.path.join(SITE_DIR, "vercel.json")
    if not os.path.isfile(vercel_path):
        failures.append(f"Missing {vercel_path}")
        vercel_data = None
    else:
        try:
            with open(vercel_path, "r", encoding="utf-8") as f:
                vercel_data = json.load(f)
            log_pass("vercel.json parses successfully")
        except Exception as e:
            failures.append(f"Failed to parse vercel.json: {e}")
            vercel_data = None

    # 2. assetlinks.json
    assetlinks_path = os.path.join(SITE_DIR, ".well-known", "assetlinks.json")
    if not os.path.isfile(assetlinks_path):
        failures.append(f"Missing {assetlinks_path}")
        asset_data = None
    else:
        try:
            with open(assetlinks_path, "r", encoding="utf-8") as f:
                asset_data = json.load(f)
            if not isinstance(asset_data, list):
                failures.append("assetlinks.json must be a JSON array")
            else:
                log_pass("assetlinks.json parses successfully (valid JSON array)")
        except Exception as e:
            failures.append(f"Failed to parse assetlinks.json: {e}")
            asset_data = None

    return vercel_data, asset_data, failures


def verify_android_package_name():
    """Verify package_name against applicationId in android/app/build.gradle."""
    gradle_path = os.path.join(REPO_DIR, "android", "app", "build.gradle")
    if not os.path.isfile(gradle_path):
        return None, f"android/app/build.gradle not found at {gradle_path}"

    try:
        with open(gradle_path, "r", encoding="utf-8") as f:
            gradle_content = f.read()

        match = re.search(r"applicationId\s+['\"]([^'\"]+)['\"]", gradle_content)
        if not match:
            return None, "Could not find applicationId in android/app/build.gradle"
        return match.group(1), None
    except Exception as e:
        return None, f"Failed to read android/app/build.gradle: {e}"


def read_android_min_sdk():
    """Read minSdk integer from android/app/build.gradle."""
    gradle_path = os.path.join(REPO_DIR, "android", "app", "build.gradle")
    if not os.path.isfile(gradle_path):
        return None, f"android/app/build.gradle not found at {gradle_path}"

    try:
        with open(gradle_path, "r", encoding="utf-8") as f:
            gradle_content = f.read()

        match = re.search(r"(?m)^\s*minSdk\s*=\s*(\d+)\s*$", gradle_content)
        if not match:
            return None, "Could not find minSdk in android/app/build.gradle"
        return int(match.group(1)), None
    except Exception as e:
        return None, f"Failed to read android/app/build.gradle: {e}"


def test_assetlinks_structure(asset_data):
    failures = []
    if not asset_data:
        return ["Cannot validate assetlinks structure: assetlinks.json not loaded"]

    # 1. Statements count
    if len(asset_data) != 1:
        failures.append(f"Expected exactly 1 statement in assetlinks.json, found {len(asset_data)}")
    else:
        log_pass("assetlinks.json contains exactly one statement")

    # 2. Check Android gradle applicationId
    app_id, err = verify_android_package_name()
    if err:
        failures.append(f"Gradle check error: {err}")
    elif app_id != EXPECTED_PACKAGE_NAME:
        failures.append(
            f"Package name mismatch: android/app/build.gradle applicationId '{app_id}' != '{EXPECTED_PACKAGE_NAME}'"
        )
    else:
        log_pass(f"Verified package_name matches android/app/build.gradle applicationId: {app_id}")

    # 3. Unit tests of FINGERPRINT_PATTERN
    fp_test_cases = [
        (EXPECTED_RELEASE_SIGNING_FINGERPRINT, True, "release signing key fingerprint"),
        (EXPECTED_UPLOAD_FINGERPRINT, True, "expected upload key fingerprint"),
        ("00:" * 31 + "00", True, "all 00 hex bytes"),
        ("FF:" * 31 + "FF", True, "all FF hex bytes"),
        (EXPECTED_UPLOAD_FINGERPRINT.lower(), False, "lowercase hex bytes"),
        ("AA:" * 30 + "AA", False, "31 bytes (too short)"),
        ("AA:" * 32 + "AA", False, "33 bytes (too long)"),
        ("AA" * 32, False, "missing colons"),
        (":" + ("AA:" * 31 + "AA"), False, "leading colon"),
        (("AA:" * 31 + "AA") + ":", False, "trailing colon"),
        ("AA:" * 31 + "ZZ", False, "invalid hex character ZZ"),
        ("", False, "empty string"),
    ]
    for fp, expected, desc in fp_test_cases:
        actual = bool(FINGERPRINT_PATTERN.match(fp))
        if actual != expected:
            failures.append(f"Fingerprint regex test failed for '{desc}': expected {expected}, got {actual}")
    if not any("Fingerprint regex" in f for f in failures):
        log_pass("Fingerprint regex validator passes all unit test vectors (32 uppercase hex bytes)")

    # 4. Validate statement contents
    for idx, stmt in enumerate(asset_data):
        relation = stmt.get("relation")
        if not isinstance(relation, list) or "delegate_permission/common.handle_all_urls" not in relation:
            failures.append(
                f"Statement {idx} missing 'delegate_permission/common.handle_all_urls' in relation: {relation}"
            )
        else:
            log_pass(f"Statement {idx} relation contains delegate_permission/common.handle_all_urls")

        target = stmt.get("target")
        if not isinstance(target, dict):
            failures.append(f"Statement {idx} target is not an object")
            continue

        if target.get("namespace") != "android_app":
            failures.append(f"Statement {idx} target namespace is not 'android_app': {target.get('namespace')}")
        else:
            log_pass(f"Statement {idx} target namespace is android_app")

        pkg = target.get("package_name")
        if pkg != EXPECTED_PACKAGE_NAME:
            failures.append(f"Statement {idx} target package_name '{pkg}' != '{EXPECTED_PACKAGE_NAME}'")
        elif app_id and pkg != app_id:
            failures.append(f"Statement {idx} target package_name '{pkg}' != gradle applicationId '{app_id}'")
        else:
            log_pass(f"Statement {idx} target package_name is {pkg}")

        fps = target.get("sha256_cert_fingerprints")
        if not isinstance(fps, list) or len(fps) == 0:
            failures.append(f"Statement {idx} target sha256_cert_fingerprints must be a non-empty list")
        else:
            for fp_idx, fp in enumerate(fps):
                if not isinstance(fp, str) or not FINGERPRINT_PATTERN.match(fp):
                    failures.append(
                        f"Statement {idx} fingerprint {fp_idx} '{fp}' does not match 32 colon-separated uppercase hex bytes"
                    )
                else:
                    log_pass(f"Statement {idx} fingerprint {fp_idx} valid 32-byte uppercase hex: {fp}")

            if fps[0] != EXPECTED_RELEASE_SIGNING_FINGERPRINT:
                failures.append(
                    f"Statement {idx} fingerprint 0 must be the release signing key {EXPECTED_RELEASE_SIGNING_FINGERPRINT}"
                )
            else:
                log_pass("Statement lists the release signing key first")

            if EXPECTED_UPLOAD_FINGERPRINT not in fps:
                failures.append(f"Statement {idx} does not contain expected upload fingerprint {EXPECTED_UPLOAD_FINGERPRINT}")
            else:
                log_pass("Statement contains expected upload key fingerprint")

    return failures


class NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        # Do not follow redirects: return None causes urllib to return or raise HTTPError
        return None


def test_assetlinks_serving_static_and_local(vercel_data):
    """
    Validates serving criteria:
    - Content-Type: application/json
    - No redirect
    - No Set-Cookie
    - Status 200
    Via static vercel.json configuration and an ephemeral local HTTP server simulation.
    """
    failures = []
    if not vercel_data:
        return ["Cannot test serving: vercel.json not loaded"]

    # 1. vercel.json configuration checks
    headers_list = vercel_data.get("headers", [])
    asset_header = None
    all_headers = []
    for entry in headers_list:
        all_headers.extend(entry.get("headers", []))
        if entry.get("source") == "/.well-known/assetlinks.json":
            asset_header = entry

    if not asset_header:
        failures.append("vercel.json missing explicit headers entry for /.well-known/assetlinks.json")
    else:
        hdrs = {h.get("key", "").lower(): h.get("value", "") for h in asset_header.get("headers", [])}
        ct = hdrs.get("content-type", "")
        if "application/json" not in ct:
            failures.append(f"vercel.json /.well-known/assetlinks.json Content-Type is '{ct}', expected 'application/json'")
        else:
            log_pass("vercel.json configures Content-Type: application/json for /.well-known/assetlinks.json")

    # Check that Set-Cookie is never configured
    for h in all_headers:
        if h.get("key", "").lower() == "set-cookie":
            failures.append("vercel.json must not set any Set-Cookie headers")

    # Check that apex assetlinks is not redirected
    redirects = vercel_data.get("redirects", [])
    for r in redirects:
        src = r.get("source", "")
        # If redirect has no host condition, or applies unconditionally to assetlinks
        has_conditions = r.get("has", [])
        if not has_conditions and (src == "/:path*" or "assetlinks" in src):
            failures.append(f"Unconditional redirect '{src}' would redirect apex assetlinks.json")

    log_pass("vercel.json static serving rules verified: Content-Type: application/json, no apex redirect, no Set-Cookie")

    # 2. Ephemeral local HTTP server simulation
    assetlinks_file = os.path.join(SITE_DIR, ".well-known", "assetlinks.json")
    if not os.path.isfile(assetlinks_file):
        failures.append("assetlinks.json not found for local serving test")
        return failures

    with open(assetlinks_file, "rb") as f:
        expected_bytes = f.read()

    class AssetlinksSimHandler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            if self.path == "/.well-known/assetlinks.json":
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(expected_bytes)))
                self.send_header("X-Content-Type-Options", "nosniff")
                self.end_headers()
                self.wfile.write(expected_bytes)
            else:
                self.send_response(404)
                self.end_headers()

        def log_message(self, format, *args):
            pass  # Suppress server logging during check

    try:
        with socketserver.TCPServer(("127.0.0.1", 0), AssetlinksSimHandler) as httpd:
            port = httpd.server_address[1]
            server_thread = threading.Thread(target=httpd.serve_forever)
            server_thread.daemon = True
            server_thread.start()

            opener = urllib.request.build_opener(NoRedirectHandler)
            url = f"http://127.0.0.1:{port}/.well-known/assetlinks.json"
            req = urllib.request.Request(url)

            try:
                with opener.open(req, timeout=5) as resp:
                    status = resp.status
                    ct = resp.headers.get("Content-Type", "")
                    cookie = resp.headers.get("Set-Cookie")
                    body = resp.read()

                    if status != 200:
                        failures.append(f"Local serving test returned HTTP status {status}, expected 200")
                    else:
                        log_pass("Local serving test: status 200 OK")

                    if "application/json" not in ct:
                        failures.append(f"Local serving test returned Content-Type '{ct}', expected 'application/json'")
                    else:
                        log_pass("Local serving test: Content-Type is application/json")

                    if cookie:
                        failures.append(f"Local serving test returned Set-Cookie header: {cookie}")
                    else:
                        log_pass("Local serving test: no Set-Cookie header present")

                    if body != expected_bytes:
                        failures.append("Local serving test body does not match assetlinks.json file on disk")
                    else:
                        log_pass("Local serving test: response body matches assetlinks.json exactly")
            except Exception as e:
                failures.append(f"Local serving test request failed: {e}")
            finally:
                httpd.shutdown()
                server_thread.join(timeout=2)
    except Exception as e:
        failures.append(f"Failed to start local test HTTP server: {e}")

    return failures


def test_assetlinks_live_url(base_url):
    """
    Validates serving criteria against a live base URL:
    - Content-Type: application/json
    - No redirect (status 200 direct)
    - No Set-Cookie
    - Status 200
    - Body parses and matches expected statements
    """
    failures = []
    normalized_base = base_url.rstrip("/")
    target_url = f"{normalized_base}/.well-known/assetlinks.json"
    log_info(f"Checking live assetlinks serving at: {target_url}")

    opener = urllib.request.build_opener(NoRedirectHandler)
    req = urllib.request.Request(
        target_url,
        headers={"User-Agent": "NexaChat-DomainCheck/1.0"},
    )

    try:
        with opener.open(req, timeout=10) as resp:
            status = resp.status
            ct = resp.headers.get("Content-Type", "")
            cookie = resp.headers.get("Set-Cookie")
            body_text = resp.read().decode("utf-8")

            if status != 200:
                failures.append(f"Live URL check returned status {status}, expected 200")
            else:
                log_pass(f"Live URL check: status {status} 200 OK")

            if "application/json" not in ct:
                failures.append(f"Live URL check returned Content-Type '{ct}', expected application/json")
            else:
                log_pass(f"Live URL check: Content-Type is '{ct}' (application/json)")

            if cookie:
                failures.append(f"Live URL check returned unexpected Set-Cookie header: {cookie}")
            else:
                log_pass("Live URL check: no Set-Cookie header returned")

            try:
                live_json = json.loads(body_text)
                struct_errs = test_assetlinks_structure(live_json)
                if struct_errs:
                    failures.extend([f"Live JSON error: {e}" for e in struct_errs])
                else:
                    log_pass("Live assetlinks JSON matches all structural and fingerprint invariants")
            except Exception as e:
                failures.append(f"Live assetlinks failed to parse as JSON: {e}")

    except urllib.error.HTTPError as e:
        if e.code in (301, 302, 307, 308):
            loc = e.headers.get("Location", "")
            failures.append(f"Live assetlinks was redirected with HTTP {e.code} to '{loc}' (redirects are disallowed)")
        else:
            failures.append(f"Live URL request failed with HTTP error {e.code}: {e.reason}")
    except urllib.error.URLError as e:
        failures.append(f"Live URL connection error for {target_url}: {e.reason}")
    except Exception as e:
        failures.append(f"Live URL check encountered unexpected error: {e}")

    return failures


def validate_social_and_files_proxy(headers_by_source, rewrites):
    passes = []
    failures = []

    for route_prefix, label in (
        ("/api/social/v1/(.*)", "Social API proxy"),
        ("/api/v1/files/(.*)", "Files API proxy"),
    ):
        api_hdrs = headers_by_source.get(route_prefix, {})
        # The origin sets no-store on JSON and private/immutable on media; the
        # proxy must not overwrite browser Cache-Control, while edge caches
        # stay disabled below.
        if "cache-control" not in api_hdrs:
            passes.append(f"{label} preserves origin Cache-Control")
        else:
            failures.append(f"Unexpected Cache-Control override for {route_prefix}")
        for cache_key in ("cdn-cache-control", "vercel-cdn-cache-control"):
            if api_hdrs.get(cache_key) == "no-store":
                passes.append(f"{label} sets {cache_key}: no-store")
            else:
                failures.append(f"Missing {cache_key}: no-store for {route_prefix}")

    rewrite_pairs = {(r.get("source"), r.get("destination")) for r in rewrites}
    expected_social_rewrites = {
        ("/api/social/v1/session/login", "https://api.nexachat.io.vn/api/social/v1/session/login"),
        ("/api/social/v1/session/refresh", "https://api.nexachat.io.vn/api/social/v1/session/refresh"),
        ("/api/social/v1/session/restore", "https://api.nexachat.io.vn/api/social/v1/session/restore"),
        ("/api/social/v1/session/logout", "https://api.nexachat.io.vn/api/social/v1/session/logout"),
        ("/api/social/v1/session/register/email-code", "https://api.nexachat.io.vn/api/v1/auth/register/email-code"),
        ("/api/social/v1/session/register/email", "https://api.nexachat.io.vn/api/social/v1/session/register/email"),
        ("/api/social/v1/session/register", "https://api.nexachat.io.vn/api/social/v1/session/register"),
        ("/api/social/v1/session/password-reset/request", "https://api.nexachat.io.vn/api/v1/auth/password-reset/request"),
        ("/api/social/v1/session/password-reset/confirm", "https://api.nexachat.io.vn/api/v1/auth/password-reset/confirm"),
        ("/api/social/v1/session/google/nonce", "https://api.nexachat.io.vn/api/v1/auth/google/nonce"),
        ("/api/social/v1/session/google", "https://api.nexachat.io.vn/api/social/v1/session/google"),
        ("/api/social/v1/account/settings", "https://api.nexachat.io.vn/api/v1/users/me/settings"),
        ("/api/social/v1/account/web-push", "https://api.nexachat.io.vn/api/v1/web-push/subscriptions"),
        ("/api/social/v1/account/notices", "https://api.nexachat.io.vn/api/v1/users/me/notices"),
        ("/api/social/v1/account/notices/:noticeId/read", "https://api.nexachat.io.vn/api/v1/users/me/notices/:noticeId/read"),
        ("/api/social/v1/account/me", "https://api.nexachat.io.vn/api/v1/users/me"),
        ("/api/social/v1/account/avatar", "https://api.nexachat.io.vn/api/v1/users/me/avatar"),
        ("/api/social/v1/account/cover", "https://api.nexachat.io.vn/api/v1/users/me/cover"),
        ("/api/social/v1/account/wallpaper", "https://api.nexachat.io.vn/api/v1/users/me/wallpaper"),
        ("/api/social/v1/account/phone", "https://api.nexachat.io.vn/api/v1/users/me/phone"),
        ("/api/social/v1/account/email", "https://api.nexachat.io.vn/api/v1/users/me/email"),
        ("/api/social/v1/account/email/verify", "https://api.nexachat.io.vn/api/v1/users/me/email/verify"),
        ("/api/social/v1/account/identities", "https://api.nexachat.io.vn/api/v1/auth/identities"),
        ("/api/social/v1/account/identities/google/nonce", "https://api.nexachat.io.vn/api/v1/auth/identities/google/nonce"),
        ("/api/social/v1/account/identities/google", "https://api.nexachat.io.vn/api/v1/auth/identities/google"),
        ("/api/social/v1/reports", "https://api.nexachat.io.vn/api/v1/reports"),
        ("/api/social/v1/posts", "https://api.nexachat.io.vn/api/social/v1/posts"),
        ("/api/social/v1/posts/:path*", "https://api.nexachat.io.vn/api/social/v1/posts/:path*"),
        ("/api/social/v1/comments/:path*", "https://api.nexachat.io.vn/api/social/v1/comments/:path*"),
        ("/api/social/v1/images", "https://api.nexachat.io.vn/api/social/v1/images"),
        ("/api/social/v1/images/:path*", "https://api.nexachat.io.vn/api/social/v1/images/:path*"),
        ("/api/social/v1/videos", "https://api.nexachat.io.vn/api/social/v1/videos"),
        ("/api/social/v1/videos/:path*", "https://api.nexachat.io.vn/api/social/v1/videos/:path*"),
        ("/api/social/v1/config", "https://api.nexachat.io.vn/api/social/v1/config"),
        ("/api/social/v1/authors/:path*", "https://api.nexachat.io.vn/api/social/v1/authors/:path*"),
        ("/api/social/v1/notes", "https://api.nexachat.io.vn/api/social/v1/notes"),
        ("/api/social/v1/notes/:path*", "https://api.nexachat.io.vn/api/social/v1/notes/:path*"),
        ("/api/social/v1/chat/conversations", "https://api.nexachat.io.vn/api/v1/conversations"),
        ("/api/social/v1/chat/conversations/:path*", "https://api.nexachat.io.vn/api/v1/conversations/:path*"),
        ("/api/social/v1/chat/messages/:path*", "https://api.nexachat.io.vn/api/v1/messages/:path*"),
        ("/api/social/v1/chat/sync", "https://api.nexachat.io.vn/api/v1/sync"),
        ("/api/social/v1/chat/attachments", "https://api.nexachat.io.vn/api/v1/attachments"),
        ("/api/social/v1/chat/attachments/:path*", "https://api.nexachat.io.vn/api/v1/attachments/:path*"),
        ("/api/social/v1/chat/users/:id/block", "https://api.nexachat.io.vn/api/v1/users/:id/block"),
        ("/api/social/v1/chat/users/search", "https://api.nexachat.io.vn/api/v1/users/search"),
        ("/api/social/v1/chat/contacts", "https://api.nexachat.io.vn/api/v1/contacts"),
        ("/api/social/v1/chat/contacts/:path*", "https://api.nexachat.io.vn/api/v1/contacts/:path*"),
        ("/api/social/v1/chat/friends/:path*", "https://api.nexachat.io.vn/api/v1/friends/:path*"),
        ("/api/social/v1/chat/maps/:path*", "https://api.nexachat.io.vn/api/v1/maps/:path*"),
        ("/api/social/v1/chat/calls/:path*", "https://api.nexachat.io.vn/api/v1/calls/:path*"),
        ("/api/social/v1/bots/me", "https://api.nexachat.io.vn/api/v1/bots/me"),
        ("/api/social/v1/bots/me/:path*", "https://api.nexachat.io.vn/api/v1/bots/me/:path*"),
        ("/api/social/v1/bots", "https://api.nexachat.io.vn/api/v1/bots"),
        ("/api/social/v1/bots/discover", "https://api.nexachat.io.vn/api/v1/bots/discover"),
        ("/api/social/v1/presence/active-conversation", "https://api.nexachat.io.vn/api/v1/presence/active-conversation"),
        ("/api/social/v1/activity", "https://api.nexachat.io.vn/api/social/v1/activity"),
        ("/api/social/v1/activity/:path*", "https://api.nexachat.io.vn/api/social/v1/activity/:path*"),
    }
    expected_files_rewrite = (
        "/api/v1/files/:path*",
        "https://api.nexachat.io.vn/api/v1/files/:path*",
    )
    missing_rewrites = sorted(expected_social_rewrites - rewrite_pairs)
    if missing_rewrites:
        failures.append(f"Missing social API rewrite(s): {missing_rewrites}")
    if expected_files_rewrite not in rewrite_pairs:
        failures.append(f"Missing files API rewrite: {expected_files_rewrite}")
    for source, destination in rewrite_pairs:
        if (source or "").startswith("/api/social/v1/chat/users/") and (source, destination) not in expected_social_rewrites:
            failures.append("Social chat user proxy must only expose search and the per-user block route")
    if any(r.get("source") == "/api/social/v1/:path*" for r in rewrites):
        failures.append("Social proxy must not expose arbitrary /api/social/v1/:path* backend paths")
    if any(r.get("source") == "/api/v1/:path*" for r in rewrites):
        failures.append("API proxy must not expose arbitrary /api/v1/:path* backend paths")
    if not failures:
        passes.append(
            "Social API proxy is restricted to auth, reports, posts, comments, authors, images, videos, notes, chat, bots, maps, activity, presence and /api/v1/files"
        )
    return passes, failures


# Unversioned static assets keep max-age=0 with mandatory revalidation: a
# stale-while-revalidate window can pair freshly deployed HTML with old JS/CSS
# (or repeat a cached 404), and Vercel static header rules cannot be scoped to
# successful responses only. HTML, documents, manifests and API routes must stay
# on the platform default or origin-managed Cache-Control.
STATIC_ASSET_REVALIDATE_CACHE_CONTROL = "public, max-age=0, must-revalidate"
# /admin/assets/* filenames are content-hashed by the Vite build and
# /social/v/<hash>/* files are content-hashed by
# tools/release/version-site-assets.mjs, so immutable is safe for real files;
# Vercel applies path header rules to 404s too, which is a platform limitation
# (a missing hashed asset name is never reused by a later build).
ADMIN_ASSET_IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable"
VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable"
ADMIN_ASSET_IMMUTABLE_SOURCE = r"/admin/assets/(.*)"
VERSIONED_SOCIAL_IMMUTABLE_SOURCE = r"/social/v/([0-9a-f]+)/(.*)\.(js|css|woff2|webp|png|svg)"
ROOT_STATIC_REVALIDATE_SOURCE = r"/(lang\.js|download\.js|delete-account\.js|style\.css|favicon\.svg|favicon-32x32\.png|apple-touch-icon\.png|icon-192\.png|icon-512\.png|og-image\.png|og-image\.svg)"
ASSETS_REVALIDATE_SOURCE = r"/assets/(.*)\.(js|css|woff2|woff|ttf|webp|png|svg|jpg|jpeg)"
UNVERSIONED_SOCIAL_REVALIDATE_SOURCE = r"/social/((?!v/).*)\.(js|css|woff2|woff|ttf|webp|png|svg|jpg|jpeg)"
VERSIONED_SOCIAL_DIR = "social/v"
VERSIONED_SOCIAL_MANIFEST = "social/v/manifest.json"
VERSIONED_SOCIAL_HASH_RULE = "nexa-social-assets-v1"
VERSIONED_SOCIAL_VERSION_PATTERN = re.compile(r"^[0-9a-f]{12}$")
VERSIONED_SOCIAL_PREFIX_PATTERN = re.compile(r"^/social/v/[0-9a-f]{12}/")
STATIC_ASSET_SAMPLE_PATHS = (
    "/style.css",
    "/lang.js",
    "/download.js",
    "/delete-account.js",
    "/favicon.svg",
    "/favicon-32x32.png",
    "/apple-touch-icon.png",
    "/icon-192.png",
    "/icon-512.png",
    "/og-image.png",
    "/og-image.svg",
    "/assets/app-color.js",
    "/assets/app-color.css",
    "/assets/fonts/nexa-fonts.css",
    "/assets/fonts/manrope-latin.woff2",
    "/assets/social-preview-vi-light.webp",
    "/assets/social-preview-vi-light-640.webp",
    "/assets/social-preview-vi-light-960.webp",
    "/social/social-app.js",
    "/social/social.css",
    "/social/home.css",
    "/social/styles/feed.css",
    "/social/assets/chat-empty-icon.svg",
    "/social/chat/stickers/gc-capybara/hi.webp",
    "/social/sw.js",
)
VERSIONED_SOCIAL_SAMPLE_PATHS = (
    "/social/v/0123456789ab/social/social-app.js",
    "/social/v/0123456789ab/social/social.css",
    "/social/v/0123456789ab/social/styles/feed.css",
    "/social/v/0123456789ab/social/chat/domain/emojis.js",
    "/social/v/0123456789ab/social/assets/chat-empty-icon.svg",
    "/social/v/0123456789ab/assets/app-color.js",
    "/social/v/0123456789ab/assets/app-color.css",
    "/social/v/0123456789ab/assets/fonts/nexa-fonts.css",
    "/social/v/0123456789ab/assets/fonts/manrope-latin.woff2",
    "/social/v/0123456789ab/assets/social-preview-vi-light.webp",
    "/social/v/0123456789ab/favicon.svg",
    "/social/v/0123456789ab/apple-touch-icon.png",
)
STATIC_ASSET_NON_TARGET_PATHS = (
    "/",
    "/index.html",
    "/404.html",
    "/privacy.html",
    "/terms.html",
    "/download.html",
    "/delete-account.html",
    "/social/",
    "/social/index.html",
    "/social/clip/11111111-1111-4111-8111-111111111111",
    "/manifest.webmanifest",
    "/sitemap.xml",
    "/structured-data.json",
    "/admin/index.html",
    "/api/social/v1/posts",
    "/api/social/v1/images/11111111-1111-4111-8111-111111111111",
    "/api/v1/files/avatars/11111111-1111-4111-8111-111111111111.jpg",
    "/social/v/manifest.json",
    "/social/v/0123456789ab/",
    "/social/v/0123456789ab/index.html",
    "/social/v/not-a-version/social/social-app.js",
)
STATIC_ASSET_EXPLICIT_CACHE_PATHS = (
    ("/join/1111111111111111111111111111111111111111111", "no-store"),
    ("/join/index.html", "no-store"),
    ("/robots.txt", "public, max-age=3600"),
)


def validate_static_asset_cache_headers(headers_by_source):
    passes = []
    failures = []
    compiled = []
    for source, hdrs in headers_by_source.items():
        if re.search(r"(?<!\()\(\?!", source):
            failures.append(
                f"Header source {source!r} contains bare '(?!' lookahead rejected by Vercel path-to-regexp; wrap as '((?!...)...)'"
            )
            continue
        try:
            compiled.append((source, re.compile(f"^{source}$"), hdrs))
        except re.error as exc:
            failures.append(f"Invalid header source regex {source}: {exc}")
            continue

    def cache_for(path):
        value = None
        for _source, pattern, hdrs in compiled:
            if pattern.match(path):
                cc = hdrs.get("cache-control")
                if cc is not None:
                    value = cc
        return value

    asset_failures = []
    for path in STATIC_ASSET_SAMPLE_PATHS:
        value = cache_for(path)
        if value != STATIC_ASSET_REVALIDATE_CACHE_CONTROL:
            asset_failures.append(
                f"{path} must use Cache-Control '{STATIC_ASSET_REVALIDATE_CACHE_CONTROL}' (got {value!r})"
            )
    if asset_failures:
        failures.extend(asset_failures)
    else:
        passes.append(f"Static JS/CSS/font/image assets use Cache-Control: {STATIC_ASSET_REVALIDATE_CACHE_CONTROL}")

    versioned_asset_failures = []
    for path in VERSIONED_SOCIAL_SAMPLE_PATHS:
        value = cache_for(path)
        if value != VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL:
            versioned_asset_failures.append(
                f"{path} must use Cache-Control '{VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL}' (got {value!r})"
            )
    if versioned_asset_failures:
        failures.extend(versioned_asset_failures)
    else:
        passes.append(
            f"Versioned /social/v/<hash>/ assets use Cache-Control: {VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL}"
        )

    immutable_sources = sorted(
        source for source, hdrs in headers_by_source.items()
        if hdrs.get("cache-control") == VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL
    )
    expected_immutable_sources = sorted([ADMIN_ASSET_IMMUTABLE_SOURCE, VERSIONED_SOCIAL_IMMUTABLE_SOURCE])
    if immutable_sources != expected_immutable_sources:
        failures.append(
            f"Only {expected_immutable_sources} may send immutable Cache-Control (got {immutable_sources})"
        )
    else:
        passes.append("/admin/assets and the versioned /social/v/<hash>/ tree are the only immutable cache rules")

    revalidate_sources = sorted(
        source for source, hdrs in headers_by_source.items()
        if hdrs.get("cache-control") == STATIC_ASSET_REVALIDATE_CACHE_CONTROL
    )
    expected_revalidate_sources = sorted(
        [ROOT_STATIC_REVALIDATE_SOURCE, ASSETS_REVALIDATE_SOURCE, UNVERSIONED_SOCIAL_REVALIDATE_SOURCE]
    )
    if revalidate_sources != expected_revalidate_sources:
        failures.append(
            "Unversioned static assets must use exactly "
            f"{expected_revalidate_sources} for revalidation (got {revalidate_sources})"
        )
    else:
        passes.append("/social revalidation excludes the versioned /social/v/ tree")

    non_target_failures = []
    for path in STATIC_ASSET_NON_TARGET_PATHS:
        value = cache_for(path)
        if value is not None:
            non_target_failures.append(
                f"{path} must stay on the platform default or origin-managed Cache-Control (got {value!r})"
            )
    for path, expected in STATIC_ASSET_EXPLICIT_CACHE_PATHS:
        value = cache_for(path)
        if value != expected:
            non_target_failures.append(
                f"{path} must keep its explicit Cache-Control '{expected}' (got {value!r})"
            )
    if non_target_failures:
        failures.extend(non_target_failures)
    else:
        passes.append("HTML, documents, manifest, /join, /admin index and API routes stay on default/explicit/origin Cache-Control")

    admin_asset = "/admin/assets/index-Bwnh6PxJ.js"
    if cache_for(admin_asset) == ADMIN_ASSET_IMMUTABLE_CACHE_CONTROL:
        passes.append(f"/admin/assets/(.*) keeps Cache-Control: {ADMIN_ASSET_IMMUTABLE_CACHE_CONTROL}")
    else:
        failures.append(
            f"{admin_asset} must keep Cache-Control '{ADMIN_ASSET_IMMUTABLE_CACHE_CONTROL}' "
            f"(got {cache_for(admin_asset)!r})"
        )
    return passes, failures


def current_versioned_social_version():
    """Return the committed Social asset version hash, or None when unavailable."""
    manifest_path = os.path.join(SITE_DIR, VERSIONED_SOCIAL_MANIFEST.replace("/", os.sep))
    if not os.path.isfile(manifest_path):
        return None
    try:
        with open(manifest_path, "r", encoding="utf-8") as handle:
            version = json.load(handle).get("version")
    except (OSError, json.JSONDecodeError):
        return None
    if isinstance(version, str) and VERSIONED_SOCIAL_VERSION_PATTERN.fullmatch(version):
        return version
    return None


def versioned_social_shell_failures(html, manifest, file_exists):
    """Validate that /social/index.html loads its assets only from the current versioned tree."""
    failures = []
    version = manifest.get("version", "")
    prefix = f"/social/v/{version}/"
    paths = {entry.get("path") for entry in manifest.get("files", []) if isinstance(entry.get("path"), str)}

    def check_url(url):
        if url.startswith("/social/v/"):
            if not url.startswith(prefix):
                failures.append(f"social/index.html references stale versioned URL {url} (current {prefix})")
                return
            site_path = url[len(prefix):]
            if site_path not in paths:
                failures.append(f"social/index.html references {url}, which is not in social/v/manifest.json")
            elif not file_exists(f"{VERSIONED_SOCIAL_DIR}/{version}/{site_path}"):
                failures.append(f"social/index.html references missing file {url}")
            return
        logical = url.split("#", 1)[0]
        site_path = logical.lstrip("/")
        if site_path in paths:
            failures.append(f"social/index.html must reference {url} through the versioned {prefix} prefix")
        elif re.match(r"^/social/(?!v/).*\.(?:js|css|svg)$", logical):
            failures.append(f"social/index.html references unversioned Social asset {url}")

    urls = []
    for attr in ("href", "src"):
        for match in re.finditer(rf'\s{attr}="([^"]*)"', html):
            if match.group(1).startswith("/"):
                urls.append(match.group(1))
    for match in re.finditer(r'\ssrcset="([^"]*)"', html):
        for part in match.group(1).split(","):
            tokens = part.strip().split()
            if tokens and tokens[0].startswith("/"):
                urls.append(tokens[0])
    for url in urls:
        check_url(url)

    entry = f'<script type="module" src="{prefix}social/social-app.js"></script>'
    if entry not in html:
        failures.append(f"social/index.html must load the module entry as {entry}")
    if '<link rel="manifest" href="/manifest.webmanifest">' not in html:
        failures.append("social/index.html must keep the PWA manifest unversioned at /manifest.webmanifest")
    preloads = re.findall(r'<link\b[^>]*\brel="modulepreload"[^>]*>', html)
    if not preloads:
        failures.append("social/index.html must preload the eager Social module closure")
    for tag in preloads:
        href = re.search(r'\bhref="([^"]+)"', tag)
        if not href or not href.group(1).startswith(prefix + "social/"):
            failures.append(f"modulepreload must use the current versioned prefix: {tag[:80]}")
    styles = re.findall(r'<link\b[^>]*\brel="stylesheet"[^>]*>', html)
    if not styles:
        failures.append("social/index.html must link the core Social stylesheets")
    for tag in styles:
        href = re.search(r'\bhref="([^"]+)"', tag)
        if not href or not href.group(1).startswith(prefix):
            failures.append(f"stylesheet must use the current versioned prefix: {tag[:80]}")
    return failures


def test_versioned_social_assets():
    """Committed /social/v/<hash>/ tree, manifest and rewritten shell must be fresh and self-consistent."""
    failures = []
    manifest_path = os.path.join(SITE_DIR, VERSIONED_SOCIAL_MANIFEST.replace("/", os.sep))
    version_root = os.path.join(SITE_DIR, VERSIONED_SOCIAL_DIR.replace("/", os.sep))
    html_path = os.path.join(SITE_DIR, "social", "index.html")
    if not os.path.isfile(manifest_path):
        log_fail("Missing social/v/manifest.json")
        return ["Missing social/v/manifest.json; run `node tools/release/version-site-assets.mjs`"]
    try:
        with open(manifest_path, "r", encoding="utf-8") as handle:
            manifest = json.load(handle)
    except (OSError, json.JSONDecodeError) as exc:
        return [f"Invalid social/v/manifest.json: {exc}"]

    version = manifest.get("version")
    if not isinstance(version, str) or not VERSIONED_SOCIAL_VERSION_PATTERN.fullmatch(version):
        return [f"social/v/manifest.json version must be 12 lowercase hex characters (got {version!r})"]
    prefix = f"/social/v/{version}/"
    if manifest.get("schema") != 1:
        failures.append(f"social/v/manifest.json schema must be 1 (got {manifest.get('schema')!r})")
    if manifest.get("hashRule") != VERSIONED_SOCIAL_HASH_RULE:
        failures.append(f"social/v/manifest.json hashRule must be {VERSIONED_SOCIAL_HASH_RULE!r}")
    if manifest.get("prefix") != prefix:
        failures.append(f"social/v/manifest.json prefix must be {prefix!r}")
    if manifest.get("versionDir") != f"{VERSIONED_SOCIAL_DIR}/{version}":
        failures.append(f"social/v/manifest.json versionDir must be {VERSIONED_SOCIAL_DIR}/{version}")
    files = manifest.get("files")
    if not isinstance(files, list) or not files:
        return failures + ["social/v/manifest.json has no files"]

    entries_by_path = {}
    for entry in files:
        rel = entry.get("path") if isinstance(entry, dict) else None
        if not isinstance(rel, str) or rel.startswith("/") or ".." in rel.split("/") or "\\" in rel:
            failures.append(f"social/v/manifest.json has unsafe file path {rel!r}")
            continue
        if rel in entries_by_path:
            failures.append(f"social/v/manifest.json lists {rel} more than once")
        entries_by_path[rel] = entry
    paths = set(entries_by_path)
    for required in (
        "social/social-app.js", "social/social-boot.js", "social/social.css", "social/styles/feed.css",
        "social/styles/navigation.css", "assets/app-color.js", "assets/app-color.css",
        "assets/fonts/nexa-fonts.css", "assets/fonts/manrope-latin.woff2",
        "assets/social-preview-vi-light.webp", "favicon.svg", "favicon-32x32.png", "apple-touch-icon.png",
    ):
        if required not in paths:
            failures.append(f"social/v/manifest.json is missing required asset {required}")
    for forbidden in ("social/index.html", "social/sw.js"):
        if forbidden in paths:
            failures.append(f"social/v/manifest.json must not version {forbidden}")
    if any("/stickers/" in path or path.endswith((".txt", ".html")) for path in paths):
        failures.append("social/v/manifest.json must not include stickers, license texts or HTML pages")

    source_digest_lines = []
    generated_dir = os.path.join(version_root, version)
    for rel in sorted(entries_by_path):
        entry = entries_by_path[rel]
        source_file = os.path.join(SITE_DIR, rel.replace("/", os.sep))
        generated_file = os.path.join(generated_dir, rel.replace("/", os.sep))
        if not os.path.isfile(source_file):
            failures.append(f"Versioned source {rel} is missing from site/")
            continue
        with open(source_file, "rb") as handle:
            source_bytes = handle.read()
        source_sha = hashlib.sha256(source_bytes).hexdigest()
        if entry.get("sourceSha256") != source_sha:
            failures.append(
                f"{rel}: source hash drifted from social/v/manifest.json; run `node tools/release/version-site-assets.mjs`"
            )
        source_digest_lines.append(f"{rel}\0{source_sha}\n")
        if entry.get("url") != prefix + rel:
            failures.append(f"{rel}: manifest url must be {prefix + rel}")
        if not os.path.isfile(generated_file):
            failures.append(f"Missing generated asset social/v/{version}/{rel}")
            continue
        with open(generated_file, "rb") as handle:
            generated_bytes = handle.read()
        if entry.get("sha256") != hashlib.sha256(generated_bytes).hexdigest():
            failures.append(f"social/v/{version}/{rel} does not match its manifest sha256")
        if entry.get("bytes") != len(generated_bytes):
            failures.append(f"social/v/{version}/{rel} does not match its manifest byte size")
        actually_rewritten = generated_bytes != source_bytes
        if bool(entry.get("rewritten")) != actually_rewritten:
            failures.append(f"{rel}: rewritten flag does not match the generated bytes")
        if not entry.get("rewritten") and generated_bytes != source_bytes:
            failures.append(f"social/v/{version}/{rel} is not a byte-identical copy of {rel}")

    expected_version = hashlib.sha256(
        (VERSIONED_SOCIAL_HASH_RULE + "\n" + "".join(source_digest_lines)).encode("utf-8")
    ).hexdigest()[:12]
    if entries_by_path and expected_version != version:
        failures.append(
            f"social/v/{version} is not the content hash of its sources (expected {expected_version}); "
            "run `node tools/release/version-site-assets.mjs`"
        )

    # Versioned JS/CSS must not keep unversioned literals for versioned assets
    # or embed an older version prefix.
    stale_literals = []
    for rel in sorted(paths):
        if not rel.endswith((".js", ".css")):
            continue
        generated_file = os.path.join(generated_dir, rel.replace("/", os.sep))
        if not os.path.isfile(generated_file):
            continue
        with open(generated_file, "r", encoding="utf-8") as handle:
            text = handle.read()
        for other in sorted(paths):
            unversioned = "/" + other
            if f"'{unversioned}'" in text or f'"{unversioned}"' in text:
                stale_literals.append(f"social/v/{version}/{rel} keeps unversioned literal {unversioned}")
        for match in re.finditer(r"/social/v/([0-9a-f]+)/", text):
            if match.group(1) != version:
                stale_literals.append(f"social/v/{version}/{rel} embeds stale version {match.group(1)}")
                break
    failures.extend(stale_literals[:10])

    if os.path.isdir(version_root):
        for name in sorted(os.listdir(version_root)):
            if name not in ("manifest.json", version):
                failures.append(
                    f"Stale entry social/v/{name} (current version {version}); run `node tools/release/version-site-assets.mjs`"
                )
    if os.path.isdir(generated_dir):
        actual = []
        for root, _dirs, names in os.walk(generated_dir):
            for name in names:
                actual.append(os.path.relpath(os.path.join(root, name), generated_dir).replace(os.sep, "/"))
        for extra in sorted(set(actual) - paths):
            failures.append(
                f"Unexpected file social/v/{version}/{extra}; run `node tools/release/version-site-assets.mjs`"
            )

    if os.path.isfile(html_path):
        with open(html_path, "r", encoding="utf-8") as handle:
            html = handle.read()

        def file_exists(rel_to_site):
            return os.path.isfile(os.path.join(SITE_DIR, rel_to_site.replace("/", os.sep)))

        failures.extend(versioned_social_shell_failures(html, manifest, file_exists))
    else:
        failures.append("Missing social/index.html")

    manifest_sha = manifest.get("html", {}).get("sha256") if isinstance(manifest.get("html"), dict) else None
    if os.path.isfile(html_path):
        with open(html_path, "rb") as handle:
            html_sha = hashlib.sha256(handle.read()).hexdigest()
        if manifest_sha != html_sha:
            failures.append(
                "social/index.html does not match social/v/manifest.json html sha256; "
                "run `node tools/release/version-site-assets.mjs` and commit the result"
            )

    # Full generator check (exact rewrite rules, byte-for-byte tree, HTML) when
    # Node is available; the structural checks above already ran without it.
    generator = os.path.join(REPO_DIR, "tools", "release", "version-site-assets.mjs")
    if not os.path.isfile(generator):
        failures.append("Missing tools/release/version-site-assets.mjs")
    else:
        node = shutil.which("node")
        if node:
            proc = subprocess.run(
                [node, generator, "--check", "--quiet"],
                cwd=REPO_DIR,
                capture_output=True,
                text=True,
                timeout=120,
            )
            if proc.returncode != 0:
                detail = (proc.stderr or proc.stdout).strip().splitlines()
                failures.append(
                    "version-site-assets.mjs --check failed: "
                    + ("; ".join(detail[:4]) if detail else f"exit {proc.returncode}")
                )
        else:
            log_info("node not found; skipped version-site-assets.mjs --check (Python structural checks still ran)")

    if not failures:
        log_pass(
            f"Versioned Social assets /social/v/{version}/ ({len(entries_by_path)} files) match their sources "
            "and the shell references only the current version"
        )
    return failures


def test_vercel_headers(vercel_data):
    failures = []
    if not vercel_data:
        return ["Cannot test headers: vercel.json not loaded"]

    headers_list = vercel_data.get("headers", [])
    headers_by_source = {}
    for entry in headers_list:
        src = entry.get("source", "")
        hdrs = {h.get("key", "").lower(): h.get("value", "") for h in entry.get("headers", [])}
        headers_by_source[src] = hdrs

    # Check global headers on /(.*)
    global_hdrs = headers_by_source.get("/(.*)", {})

    # X-Content-Type-Options: nosniff
    if global_hdrs.get("x-content-type-options") == "nosniff":
        log_pass("Header X-Content-Type-Options: nosniff present")
    else:
        failures.append("Missing or invalid X-Content-Type-Options: nosniff")

    # Referrer-Policy: no-referrer
    if global_hdrs.get("referrer-policy") == "no-referrer":
        log_pass("Header Referrer-Policy: no-referrer present")
    else:
        failures.append("Missing or invalid Referrer-Policy: no-referrer")

    # X-Frame-Options: DENY
    if global_hdrs.get("x-frame-options") == "DENY":
        log_pass("Header X-Frame-Options: DENY present")
    else:
        failures.append("Missing or invalid X-Frame-Options: DENY")

    # Strict-Transport-Security
    hsts = global_hdrs.get("strict-transport-security", "")
    if "max-age=" in hsts:
        log_pass(f"Header Strict-Transport-Security present ({hsts})")
    else:
        failures.append("Missing Strict-Transport-Security header")

    # AI crawler policy advertised in headers too (edge enforcement is Vercel AI Bots).
    x_robots = global_hdrs.get("x-robots-tag", "").lower()
    if "noai" in x_robots and "noimageai" in x_robots:
        log_pass("Header X-Robots-Tag blocks AI training and inference crawlers")
    else:
        failures.append("Missing X-Robots-Tag noai/noimageai header")
    content_signal = global_hdrs.get("content-signal", "").lower()
    if "ai-train=no" in content_signal and "ai-input=no" in content_signal:
        log_pass("Header Content-Signal opts out of AI training and AI input")
    else:
        failures.append("Missing Content-Signal AI opt-out header")

    # Content-Security-Policy
    csp = global_hdrs.get("content-security-policy", "")
    required_csp_directives = [
        "default-src 'none'",
        "style-src 'self'",
        "script-src 'self'",
        "img-src 'self'",
        "manifest-src 'self'",
        "base-uri 'none'",
        "form-action 'none'",
        "frame-ancestors 'none'",
    ]
    csp_missing = [d for d in required_csp_directives if d not in csp]
    if not csp_missing:
        log_pass("Strict Content-Security-Policy with all required directives present")
    else:
        failures.append(f"CSP missing directives: {csp_missing} (actual: {csp})")
    csp_pair_failures = validate_deletion_csp_pair(read_deletion_api_base(), csp)
    if not csp_pair_failures:
        log_pass("CSP connect-src matches the delete-account API meta state")
    else:
        failures.extend(csp_pair_failures)

    # Cache-Control: no-store for /join/*
    join_hdrs = headers_by_source.get("/join/(.*)", {})
    if "no-store" in join_hdrs.get("cache-control", ""):
        log_pass("Header Cache-Control: no-store present for /join/(.*)")
    else:
        failures.append("Missing Cache-Control: no-store for /join/(.*)")

    # Content-Type: application/json for assetlinks.json
    asset_hdrs = headers_by_source.get("/.well-known/assetlinks.json", {})
    if asset_hdrs.get("content-type") == "application/json":
        log_pass("Header Content-Type: application/json present for assetlinks.json")
    else:
        failures.append("Missing Content-Type: application/json for assetlinks.json")

    # Rewrites check
    rewrites = vercel_data.get("rewrites", [])
    has_join_rewrite = any(
        r.get("source") in ("/join/:token", "/join/:path*") and r.get("destination") == "/join/index.html"
        for r in rewrites
    )
    if has_join_rewrite:
        log_pass("Rewrite for /join/:token to /join/index.html present")
    else:
        failures.append("Missing rewrite for /join/:token to /join/index.html")

    # An /admin proxy rewrite may target a local path or the public production
    # alias of the dedicated admin Vercel project. Team-scoped *-projects
    # deployment domains are typically behind Vercel deployment protection,
    # which would serve an SSO login page to end users instead of the console.
    admin_dest = next(
        (r.get("destination", "") for r in rewrites
         if r.get("source") in ("/admin/:path*", "/admin/(.*)")),
        None,
    )
    if admin_dest is not None:
        host = (urlsplit(admin_dest).hostname or "").lower()
        if host.endswith("-projects.vercel.app"):
            failures.append(
                f"/admin rewrite targets SSO-gated team-scoped domain {host}; use the project's public alias"
            )
        else:
            log_pass("/admin rewrite target is not a team-scoped (SSO-protected) Vercel domain")

    proxy_passes, proxy_failures = validate_social_and_files_proxy(headers_by_source, rewrites)
    for msg in proxy_passes:
        log_pass(msg)
    failures.extend(proxy_failures)

    static_passes, static_failures = validate_static_asset_cache_headers(headers_by_source)
    for msg in static_passes:
        log_pass(msg)
    failures.extend(static_failures)

    social_hdrs = headers_by_source.get("/social(.*)", {})
    social_csp = social_hdrs.get("content-security-policy", "")
    required_social_csp = [
        "default-src 'none'",
        "style-src 'self'",
        "script-src 'self'",
        "connect-src 'self' wss://api.nexachat.io.vn",
        "img-src 'self' blob:",
        "media-src blob:",
        "manifest-src 'self'",
        "base-uri 'none'",
        "form-action 'none'",
        "frame-ancestors 'none'",
    ]
    missing_social_csp = [d for d in required_social_csp if d not in social_csp]
    if missing_social_csp:
        failures.append(f"/social(.*) CSP missing directives: {missing_social_csp}")
    else:
        log_pass("/social(.*) has a static same-origin CSP with blob image support")

    admin_csp = headers_by_source.get("/admin(.*)", {}).get("content-security-policy", "")
    if "media-src blob:" in admin_csp:
        log_pass("/admin(.*) CSP allows blob: media for the audited staff video preview")
    else:
        failures.append("/admin(.*) CSP missing exact directive 'media-src blob:' for the staff video preview")
    if "media-src blob: 'self'" in admin_csp or "media-src 'self'" in admin_csp:
        failures.append("/admin(.*) CSP media-src must stay limited to blob: only")
    social_media = social_csp
    if "media-src blob:" not in social_media:
        failures.append("/social(.*) CSP regressed: media-src blob: missing")

    rewrite_pairs = {(r.get("source"), r.get("destination")) for r in rewrites}
    if ("/social", "/social/index.html") in rewrite_pairs and ("/social/", "/social/index.html") in rewrite_pairs:
        log_pass("/social and /social/ are backed by social/index.html")
    else:
        failures.append("Missing /social rewrite backed by social/index.html")

    return failures


AI_POLICY_TEXT_PATHS = (
    "/robots.txt",
    "/ai.txt",
    "/llms.txt",
    "/security.txt",
    "/.well-known/security.txt",
)
REQUIRED_AI_ROBOTS_AGENTS = (
    "GPTBot",
    "ClaudeBot",
    "Claude-Code",
    "ChatGPT Agent",
    "Cursor",
    "Codex",
    "Devin",
    "Manus-User",
    "Crawl4AI",
    "GeminiCLI",
    "PerplexityBot",
    "FirecrawlAgent",
)
AI_POLICY_MARKDOWN_PATHS = (
    "/ai-policy.md",
    "/security.md",
)
AI_AGENT_TRAP_PATHS = (
    "/agent-trap/",
    "/bot-trap/",
    "/crawler-check",
)
AI_NOINDEX_HEADER_SOURCES = (
    "/admin(.*)",
    "/join/(.*)",
    "/join",
    "/api/social/v1/(.*)",
    "/api/v1/files/(.*)",
)
REQUIRED_VERCELIGNORE_ENTRIES = (
    "check.py",
    "*.py",
    "README.md",
    ".vercelignore",
    ".gitignore",
    "__pycache__/",
    "*.pyc",
)


def parse_robots_groups(body):
    """Return [(agents, rules)] for robots.txt groups separated by blank lines."""
    groups = []
    agents = []
    rules = []
    for raw in body.splitlines():
        if not raw.strip():
            if agents or rules:
                groups.append((agents, rules))
                agents, rules = [], []
            continue
        line = raw.split("#", 1)[0].strip()
        if not line:
            continue
        if ":" not in line:
            continue
        key, value = line.split(":", 1)
        key = key.strip().lower()
        value = value.strip()
        if key == "user-agent":
            if rules:
                groups.append((agents, rules))
                agents, rules = [], []
            agents.append(value)
        elif key in ("allow", "disallow"):
            rules.append((key, value))
    if agents or rules:
        groups.append((agents, rules))
    return groups


def test_ai_agent_policy_files(vercel_data):
    """AI-agent opt-out text/Markdown files, RFC 9116 security.txt, traps, noindex and deploy exclusions."""
    failures = []
    paths = {
        "robots": os.path.join(SITE_DIR, "robots.txt"),
        "ai": os.path.join(SITE_DIR, "ai.txt"),
        "llms": os.path.join(SITE_DIR, "llms.txt"),
        "security": os.path.join(SITE_DIR, ".well-known", "security.txt"),
        "security-root": os.path.join(SITE_DIR, "security.txt"),
        "ai-policy": os.path.join(SITE_DIR, "ai-policy.md"),
        "security-md": os.path.join(SITE_DIR, "security.md"),
    }
    bodies = {}
    for key, path in paths.items():
        if not os.path.isfile(path):
            failures.append(f"Missing AI policy text file: {os.path.relpath(path, REPO_DIR)}")
            continue
        with open(path, "r", encoding="utf-8") as handle:
            bodies[key] = handle.read().strip()
        if not bodies[key]:
            failures.append(f"Empty AI policy text file: {os.path.relpath(path, REPO_DIR)}")

    robots = bodies.get("robots", "")
    robots_groups = parse_robots_groups(robots)
    missing_agents = [
        agent for agent in REQUIRED_AI_ROBOTS_AGENTS
        if not any(agent in agents and ("disallow", "/") in rules for agents, rules in robots_groups)
    ]
    if missing_agents:
        failures.append(f"robots.txt AI group is missing agents or a Disallow: / in their group: {missing_agents}")
    else:
        log_pass("robots.txt names AI agents/coding assistants with Disallow: / in their groups")

    training_group_ok = any(
        "__usage_ai-training" in agents and "*" not in agents and ("disallow", "/") in rules
        for agents, rules in robots_groups
    )
    if not training_group_ok:
        failures.append("robots.txt must give __usage_ai-training its own Disallow: / group")
    else:
        log_pass("robots.txt carries the shared __usage_ai-training preference token")

    wildcard_rules = [rule for agents, rules in robots_groups if "*" in agents for rule in rules]
    missing_traps = [path for path in AI_AGENT_TRAP_PATHS if ("disallow", path) not in wildcard_rules]
    if missing_traps:
        failures.append(f"robots.txt wildcard group must disallow deflection traps: {missing_traps}")
    else:
        log_pass("robots.txt lists the deflection traps as disallowed for regular crawlers")

    ai = bodies.get("ai", "")
    if "User-agent: *" not in ai or "Disallow: /" not in ai:
        failures.append("ai.txt must contain the wildcard User-agent group with Disallow: /")
    elif not all(token in ai.lower() for token in ("not authorized", "robots.txt", "llms.txt", "ai-policy.md", "security.md", "security.txt")):
        failures.append("ai.txt must state the AI opt-out and link the text and Markdown policy files")
    else:
        log_pass("ai.txt opts out all agents and links robots.txt, llms.txt and the Markdown policies")

    llms = bodies.get("llms", "")
    llms_lower = llms.lower()
    if not all(token in llms_lower for token in (
        "not authorized", "not a content index", "disallow: /", "robots.txt", "ai.txt", "security.txt",
        "ai-policy.md", "security.md", "agent-trap", "__usage_ai-training",
    )):
        failures.append("llms.txt must state the AI opt-out and reference robots.txt, ai.txt, the Markdown policies, traps and shared training token")
    else:
        log_pass("llms.txt states the AI-agent opt-out and references the text/Markdown policy files and traps")

    security = bodies.get("security", "")
    if security != bodies.get("security-root", ""):
        failures.append("security.txt and .well-known/security.txt must be identical")

    def security_field(name):
        match = re.search(rf"(?im)^{re.escape(name)}:\s*(.+?)\s*$", security)
        return match.group(1).strip() if match else ""

    contact = security_field("Contact")
    canonical = security_field("Canonical")
    policy = security_field("Policy")
    languages = security_field("Preferred-Languages")
    expires_raw = security_field("Expires")
    if "security/advisories/new" not in contact:
        failures.append("security.txt Contact must point to private GitHub advisories")
    if canonical != "https://nexachat.io.vn/.well-known/security.txt":
        failures.append("security.txt Canonical must be the .well-known URL")
    if "SECURITY.md" not in policy:
        failures.append("security.txt Policy must reference SECURITY.md")
    if "vi" not in languages or "en" not in languages:
        failures.append("security.txt Preferred-Languages must include vi and en")
    if "security.md" not in security or "ai-policy.md" not in security:
        failures.append("security.txt comments must point to the public security.md and ai-policy.md documents")
    try:
        expires = datetime.strptime(expires_raw, "%Y-%m-%dT%H:%M:%SZ").replace(tzinfo=timezone.utc)
        now = datetime.now(timezone.utc)
        if expires <= now:
            failures.append(f"security.txt Expires is in the past: {expires_raw}")
        elif expires > now + timedelta(days=366):
            failures.append(f"security.txt Expires should be less than one year ahead: {expires_raw}")
        else:
            log_pass(f"security.txt has RFC 9116 fields and a valid future Expires ({expires_raw})")
    except ValueError:
        failures.append(f"security.txt Expires must be ISO 8601 UTC: {expires_raw!r}")

    ai_policy_md = bodies.get("ai-policy", "")
    ai_policy_markers = (
        "## tiếng việt", "## english", "last updated", "not authorized", "không được",
        "robots.txt", "ai.txt", "llms.txt", "security.md", "security.txt", "noai",
        "content-signal", "403", "https://nexachat.io.vn/ai-policy.md",
    )
    missing_ai_markers = [marker for marker in ai_policy_markers if marker not in ai_policy_md.lower()]
    if not ai_policy_md.startswith("# "):
        failures.append("ai-policy.md must start with a Markdown H1 heading")
    if missing_ai_markers:
        failures.append(f"ai-policy.md is missing required bilingual policy content: {missing_ai_markers}")
    if ai_policy_md.startswith("# ") and not missing_ai_markers:
        log_pass("ai-policy.md is a bilingual policy covering scope, files, enforcement, limits and contact")

    security_md = bodies.get("security-md", "")
    security_markers = (
        "## tiếng việt", "## english", "last updated", "security advisories", "advisories/new",
        "security.txt", "no sla", "không có sla", "privacy.html", "ai-policy.md",
        "https://nexachat.io.vn/security.md",
    )
    missing_security_markers = [marker for marker in security_markers if marker not in security_md.lower()]
    if not security_md.startswith("# "):
        failures.append("security.md must start with a Markdown H1 heading")
    if missing_security_markers:
        failures.append(f"security.md is missing required disclosure content: {missing_security_markers}")
    if security_md.startswith("# ") and not missing_security_markers:
        log_pass("security.md is a bilingual security overview with private disclosure scope and expectations")

    for label in ("ai-policy", "security-md"):
        markdown = bodies.get(label, "")
        if re.search(r"(?m)(?:^|[^A-Za-z])[A-Za-z]:\\", markdown) or "/Users/" in markdown or "file://" in markdown:
            failures.append(f"{label} Markdown must not contain local absolute paths")

    if vercel_data:
        headers_by_source = {
            entry.get("source"): {
                header.get("key", "").lower(): header.get("value", "")
                for header in entry.get("headers", [])
            }
            for entry in vercel_data.get("headers", [])
        }
        for path in AI_POLICY_TEXT_PATHS + AI_POLICY_MARKDOWN_PATHS:
            headers = headers_by_source.get(path, {})
            expected_type = "text/markdown" if path in AI_POLICY_MARKDOWN_PATHS else "text/plain"
            if expected_type not in headers.get("content-type", "").lower():
                failures.append(f"vercel.json missing {expected_type} Content-Type for {path}")
            if "max-age=3600" not in headers.get("cache-control", "").lower():
                failures.append(f"vercel.json missing Cache-Control for {path}")
        missing_noindex = [
            source for source in AI_NOINDEX_HEADER_SOURCES
            if "noindex" not in headers_by_source.get(source, {}).get("x-robots-tag", "").lower()
            or "nofollow" not in headers_by_source.get(source, {}).get("x-robots-tag", "").lower()
        ]
        if missing_noindex:
            failures.append(f"vercel.json missing X-Robots-Tag noindex/nofollow for: {missing_noindex}")
        else:
            log_pass("vercel.json adds noindex/nofollow to admin, invite and API routes")
        if not failures:
            log_pass("vercel.json serves all AI policy text/Markdown files with correct Content-Type and Cache-Control")

    ignore_path = os.path.join(SITE_DIR, ".vercelignore")
    if not os.path.isfile(ignore_path):
        failures.append("Missing site/.vercelignore; internal check.py/README.md could be deployed publicly")
    else:
        with open(ignore_path, "r", encoding="utf-8") as handle:
            ignore_patterns = {
                line.strip() for line in handle if line.strip() and not line.lstrip().startswith("#")
            }
        missing_ignores = [entry for entry in REQUIRED_VERCELIGNORE_ENTRIES if entry not in ignore_patterns]
        if missing_ignores:
            failures.append(f"site/.vercelignore is missing internal deploy exclusions: {missing_ignores}")
        else:
            log_pass("site/.vercelignore excludes check.py, README.md and caches from the public deployment")

    if not failures:
        log_pass("AI agent policy txt/Markdown files, security.txt, traps, noindex and deploy exclusions are consistent")
    return failures


SITE_HOST = "nexachat.io.vn"
SITE_ABSOLUTE_PREFIX = f"https://{SITE_HOST}"
LD_JSON_ALLOWED_HOSTS = frozenset({"schema.org", "www.w3.org"})

LD_JSON_SCRIPT_RE = re.compile(
    r'<script\s+[^>]*type\s*=\s*["\']application/ld\+json["\'][^>]*>(.*?)</script>',
    re.IGNORECASE | re.DOTALL,
)

MIN_CONTRAST_RATIO = 4.5
MIN_NON_TEXT_CONTRAST_RATIO = 3.0


def is_nexachat_site_url(url: str) -> bool:
    """True only when the URL host is exactly nexachat.io.vn (not a lookalike prefix)."""
    try:
        parts = urlsplit(url.strip().rstrip(".,;)]}"))
    except ValueError:
        return False
    if parts.scheme not in ("http", "https"):
        return False
    hostname = (parts.hostname or "").lower()
    return hostname == SITE_HOST


def is_allowed_ldjson_url(url: str) -> bool:
    try:
        hostname = (urlsplit(url.strip().rstrip(".,;)]}")).hostname or "").lower()
    except ValueError:
        return False
    return hostname in LD_JSON_ALLOWED_HOSTS


def strip_ld_json_blocks(html: str) -> str:
    return LD_JSON_SCRIPT_RE.sub("", html)


def hex_to_rgb(hex_color: str):
    h = hex_color.lstrip("#")
    if len(h) != 6:
        raise ValueError(f"expected #RRGGBB, got {hex_color}")
    return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16)


def relative_luminance(hex_color: str) -> float:
    def channel(c):
        c = c / 255.0
        if c <= 0.03928:
            return c / 12.92
        return ((c + 0.055) / 1.055) ** 2.4

    r, g, b = hex_to_rgb(hex_color)
    return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)


def contrast_ratio(fg_hex: str, bg_hex: str) -> float:
    l1 = relative_luminance(fg_hex)
    l2 = relative_luminance(bg_hex)
    lighter = max(l1, l2)
    darker = min(l1, l2)
    return (lighter + 0.05) / (darker + 0.05)


def collect_urls_for_external_scan(content: str, ext: str):
    """Extract http(s) URLs from markup; allow schema.org only inside JSON-LD blocks."""
    url_pattern = re.compile(r"https?://[^\s\"'<>]+")
    if ext == ".html":
        ld_blocks = LD_JSON_SCRIPT_RE.findall(content)
        scan_body = strip_ld_json_blocks(content)
        scan_body = DELETION_META_RE.sub("", scan_body)
        urls = url_pattern.findall(scan_body)
        for block in ld_blocks:
            for match in url_pattern.findall(block):
                if not is_allowed_ldjson_url(match) and not is_nexachat_site_url(match):
                    urls.append(match)
        return urls
    return url_pattern.findall(content)


def test_no_external_urls():
    failures = []
    scanned = 0

    for root, _, files in os.walk(SITE_DIR):
        for f in files:
            ext = os.path.splitext(f)[1].lower()
            if ext in (".html", ".css", ".js"):
                # site/admin/ is the committed Vite SPA bundle — machine-generated
                # strings (React docs links, SVG namespaces, the API base URL)
                # are governed by the dedicated /admin(*) CSP, not this rule.
                if os.path.relpath(os.path.join(root, f), SITE_DIR).split(os.sep)[0] == "admin":
                    continue
                scanned += 1
                path = os.path.join(root, f)
                rel_path = os.path.relpath(path, SITE_DIR)
                # Generated /social/v/<hash>/ copies are checked against their
                # unversioned sources by test_versioned_social_assets(); scan
                # them under the source path so the same allowance list applies.
                versioned_match = re.match(r"^social[\\/]v[\\/][0-9a-f]+[\\/](.+)$", rel_path)
                logical_rel = (
                    versioned_match.group(1).replace(os.sep, "/")
                    if versioned_match else rel_path.replace(os.sep, "/")
                )
                with open(path, "r", encoding="utf-8") as file_handle:
                    content = file_handle.read()
                # These exact literals are a DOM namespace and an APK-only origin
                # comparison, never network destinations. Keep scanning fetches.
                if logical_rel == "social/group-call.js":
                    content = content.replace("doc.createElementNS('http://www.w3.org/2000/svg', 'svg')", "")
                    content = content.replace(
                        "globalThis.location?.href === 'https://appassets.androidplatform.net/group-call/index.html'", "")
                if logical_rel == "social/chat/people/group-info-copy.js":
                    content = content.replace("const ns = 'http://www.w3.org/2000/svg';", "")
                matches = collect_urls_for_external_scan(content, ext)
                disallowed = []
                for m in matches:
                    if is_nexachat_site_url(m):
                        continue
                    if logical_rel == DOWNLOAD_PAGE and m in DOWNLOAD_ALLOWED_EXTERNAL_URLS:
                        continue
                    if logical_rel == DOWNLOAD_SCRIPT and m in (OFFICIAL_RELEASES_URL, OFFICIAL_LATEST_RELEASE_API_URL):
                        continue
                    if logical_rel == "social/social-auth.js" and (
                        m == "https://accounts.google.com/o/oauth2/v2/auth"
                        or (m.startswith("http://127.0.0.1:") and "/oauth/callback" in m)
                    ):
                        continue
                    if logical_rel == "social/social-stomp.js" and m == "wss://api.nexachat.io.vn/ws":
                        continue
                    if logical_rel == "social/chat/ui/media.js" and m.startswith("https://www.openstreetmap.org/"):
                        continue
                    if m == SUPPORT_ISSUES_URL:
                        continue
                    disallowed.append(m)
                if disallowed:
                    failures.append(f"External URL(s) found in {rel_path}: {disallowed}")

    if not failures:
        log_pass(f"No unapproved external URLs across {scanned} HTML/CSS/JS file(s)")
    return failures


class InlineChecker(html.parser.HTMLParser):
    def __init__(self, filename):
        super().__init__()
        self.filename = filename
        self.failures = []
        self.current_tag = None
        self.script_src = None
        self.script_type = None
        self.in_script = False
        self.in_style = False

    def handle_starttag(self, tag, attrs):
        attr_dict = {k.lower(): v for k, v in attrs}
        if tag == "script":
            self.in_script = True
            self.script_src = attr_dict.get("src")
            self.script_type = (attr_dict.get("type") or "").lower()
            if self.script_type == "application/ld+json" and self.script_src:
                self.failures.append(
                    f"JSON-LD must be inline in {self.filename}; external src on application/ld+json is not consumed"
                )
        elif tag == "style":
            self.in_style = True
            self.failures.append(f"Inline <style> tag found in {self.filename}")

        if "style" in attr_dict:
            self.failures.append(f"Inline style attribute found in <{tag}> in {self.filename}")

        for attr in attr_dict:
            if attr.startswith("on"):
                self.failures.append(f"Inline event handler '{attr}' found in <{tag}> in {self.filename}")

    def handle_endtag(self, tag):
        if tag == "script":
            self.in_script = False
            self.script_src = None
            self.script_type = None
        elif tag == "style":
            self.in_style = False

    def handle_data(self, data):
        if self.in_script and data.strip():
            if self.script_type == "application/ld+json":
                return
            self.failures.append(f"Inline script content found in {self.filename}: {data.strip()[:40]}...")
        if self.in_style and data.strip():
            self.failures.append(f"Inline style content found in {self.filename}")


def test_no_inline_scripts_and_styles():
    failures = []
    scanned = 0
    for root, _, files in os.walk(SITE_DIR):
        for f in files:
            if f.endswith(".html"):
                rel_check = os.path.relpath(os.path.join(root, f), SITE_DIR)
                # site/admin/ is the committed Vite SPA bundle — its dedicated
                # /admin(*) CSP allows style-src 'unsafe-inline' (React inline
                # style props + the pre-paint <style> in index.html), so the
                # marketing site's no-inline rule does not apply there.
                if rel_check.split(os.sep)[0] == "admin":
                    continue
                scanned += 1
                path = os.path.join(root, f)
                rel_path = os.path.relpath(path, SITE_DIR)
                with open(path, "r", encoding="utf-8") as file_handle:
                    parser = InlineChecker(rel_path)
                    parser.feed(file_handle.read())
                    failures.extend(parser.failures)

    if not failures:
        log_pass(f"No inline script/style/handlers found in {scanned} HTML file(s)")
    return failures


PWA_CAPABILITY_META_PATTERN = re.compile(
    r"<meta\b[^>]*\bname=[\"'](apple-mobile-web-app-capable|mobile-web-app-capable)[\"'][^>]*>",
    re.IGNORECASE,
)
PWA_CAPABILITY_CONTENT_PATTERN = re.compile(r"\bcontent=[\"']([^\"']*)[\"']", re.IGNORECASE)


def pwa_capability_meta_failures(rel_path, body):
    """Pure per-page check so the gate self-tests can pin the old markup."""
    found = {}
    for match in PWA_CAPABILITY_META_PATTERN.finditer(body):
        content = PWA_CAPABILITY_CONTENT_PATTERN.search(match.group(0))
        found[match.group(1).lower()] = content.group(1).strip().lower() if content else ""
    if not found:
        return []
    return [
        f"{rel_path} must declare <meta name=\"{name}\" content=\"yes\"> "
        "alongside the other web-app-capable form"
        for name in ("mobile-web-app-capable", "apple-mobile-web-app-capable")
        if found.get(name) != "yes"
    ]


def test_pwa_capability_meta_pair():
    """Chrome reads mobile-web-app-capable; iOS Safari only the apple- form.

    Declaring just one silently drops standalone mode on the other platform,
    so the pair is enforced on every page that declares either.
    """
    failures = []
    scanned = 0
    for root, _, files in os.walk(SITE_DIR):
        for f in files:
            if not f.endswith(".html"):
                continue
            path = os.path.join(root, f)
            rel_path = os.path.relpath(path, SITE_DIR)
            if rel_path.split(os.sep)[0] == "admin":
                continue
            with open(path, "r", encoding="utf-8") as handle:
                body = handle.read()
            page_failures = pwa_capability_meta_failures(rel_path, body)
            if page_failures:
                failures.extend(page_failures)
            elif PWA_CAPABILITY_META_PATTERN.search(body):
                scanned += 1
    if not failures:
        log_pass(f"PWA capability meta pair present on {scanned} installable page(s)")
    return failures


REQUIRED_HTML_PAGES = (
    "index.html",
    DOWNLOAD_PAGE,
    "404.html",
    "privacy.html",
    "terms.html",
    "delete-account.html",
    os.path.join("join", "index.html"),
)

PUBLIC_SITEMAP_URLS = (
    "https://nexachat.io.vn/",
    "https://nexachat.io.vn/download.html",
    "https://nexachat.io.vn/privacy.html",
    "https://nexachat.io.vn/terms.html",
    "https://nexachat.io.vn/delete-account.html",
)

DELETION_PAGE = "delete-account.html"
DELETION_PAGE_VI_PHRASES = (
    "Cài đặt",
    "Xóa tài khoản",
    "mật khẩu hiện tại",
    "email đã xác minh",
    "Dữ liệu bị xóa",
    "Dữ liệu còn lại và thời gian lưu",
    "quản trị viên duy nhất",
    "Xóa trên web chưa khả dụng",
)
DELETION_PAGE_EN_PHRASES = (
    "Settings",
    "Delete account",
    "current password",
    "verified email",
    "Data that is deleted",
    "Data that remains and how long it is kept",
    "only admin",
    "Web deletion is not available yet",
)
DELETION_NEUTRAL_REQUEST_VI = "Nếu số này có email khôi phục đã xác minh, chúng tôi đã gửi mã."
DELETION_NEUTRAL_REQUEST_EN = "If this number has a verified recovery email, we sent a code."
DELETION_META_RE = re.compile(
    r'<meta\s+name="nexachat-api-base"\s+content="([^"]*)"', re.IGNORECASE
)
CONNECT_SRC_RE = re.compile(r"(?:^|;)\s*connect-src\s+([^;]+)", re.IGNORECASE)


def read_deletion_api_base() -> str:
    """Return the configured API base from the deletion page, or '' when the form is off."""
    path = os.path.join(SITE_DIR, DELETION_PAGE)
    if not os.path.isfile(path):
        return ""
    with open(path, "r", encoding="utf-8") as f:
        html = f.read()
    match = DELETION_META_RE.search(html)
    return match.group(1).strip() if match else ""


def validate_deletion_csp_pair(meta_content: str, csp: str) -> list[str]:
    """Empty meta requires connect-src 'none'; an https origin meta requires that origin."""
    match = CONNECT_SRC_RE.search(csp)
    if not match:
        return ["Content-Security-Policy must define connect-src"]
    sources = match.group(1).split()
    meta = meta_content.strip()
    if not meta:
        if sources != ["'none'"]:
            return [
                "Default deployment (empty nexachat-api-base) must keep connect-src exactly 'none'"
            ]
        return []
    try:
        parsed = urlsplit(meta)
    except ValueError:
        parsed = None
    if (
        parsed is None
        or parsed.scheme != "https"
        or not parsed.netloc
        or parsed.path not in ("", "/")
        or parsed.query
        or parsed.fragment
        or parsed.username
        or parsed.password
    ):
        return ["nexachat-api-base must be an https origin with no path, query, or fragment"]
    origin = f"https://{parsed.netloc}"
    if "'none'" in sources or origin not in sources:
        return [f"Configured nexachat-api-base {origin} must appear in connect-src without 'none'"]
    return []


def read_png_dimensions(path: str):
    """Return (width, height) for a PNG without requiring Pillow, or None when invalid."""
    try:
        with open(path, "rb") as f:
            header = f.read(24)
    except OSError:
        return None
    if len(header) < 24 or header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR":
        return None
    return int.from_bytes(header[16:20], "big"), int.from_bytes(header[20:24], "big")


def test_site_pages_and_assets():
    """HTML structure, viewport, favicon link, sitemap, robots."""
    failures = []

    favicon_path = os.path.join(SITE_DIR, "favicon.svg")
    if not os.path.isfile(favicon_path):
        failures.append("Missing site/favicon.svg")
    else:
        with open(favicon_path, "r", encoding="utf-8") as f:
            favicon_body = f.read()
        if "<svg" not in favicon_body:
            failures.append("favicon.svg does not look like SVG")
        else:
            log_pass("favicon.svg present")

    favicon_png_path = os.path.join(SITE_DIR, "favicon-32x32.png")
    if read_png_dimensions(favicon_png_path) != (32, 32):
        failures.append("site/favicon-32x32.png must be a valid 32x32 PNG")
    else:
        log_pass("favicon-32x32.png is a valid 32x32 PNG")

    for icon_name, dims in (
        ("apple-touch-icon.png", (180, 180)),
        ("icon-192.png", (192, 192)),
        ("icon-512.png", (512, 512)),
    ):
        icon_path = os.path.join(SITE_DIR, icon_name)
        if read_png_dimensions(icon_path) != dims:
            failures.append(f"site/{icon_name} must be a valid {dims[0]}x{dims[1]} PNG")
        else:
            log_pass(f"{icon_name} is a valid {dims[0]}x{dims[1]} PNG")

    manifest_path = os.path.join(SITE_DIR, "manifest.webmanifest")
    if not os.path.isfile(manifest_path):
        failures.append("Missing site/manifest.webmanifest")
    else:
        try:
            with open(manifest_path, "r", encoding="utf-8") as f:
                manifest_data = json.load(f)
            if manifest_data.get("display") != "standalone" or manifest_data.get("start_url") != "/social/":
                failures.append("manifest.webmanifest must configure standalone display and /social/ start_url")
            else:
                log_pass("manifest.webmanifest is valid standalone PWA config")
        except (OSError, json.JSONDecodeError) as exc:
            failures.append(f"Invalid manifest.webmanifest: {exc}")

    sitemap_path = os.path.join(SITE_DIR, "sitemap.xml")
    if not os.path.isfile(sitemap_path):
        failures.append("Missing site/sitemap.xml")
    else:
        with open(sitemap_path, "r", encoding="utf-8") as f:
            sitemap_body = f.read()
        missing_urls = [u for u in PUBLIC_SITEMAP_URLS if u not in sitemap_body]
        if missing_urls:
            failures.append(f"sitemap.xml missing URL(s): {missing_urls}")
        else:
            log_pass("sitemap.xml lists all public URLs (home, privacy, terms, deletion)")

    robots_path = os.path.join(SITE_DIR, "robots.txt")
    if not os.path.isfile(robots_path):
        failures.append("Missing site/robots.txt")
    else:
        with open(robots_path, "r", encoding="utf-8") as f:
            robots_body = f.read()
        if "Sitemap:" not in robots_body or "sitemap.xml" not in robots_body:
            failures.append("robots.txt must reference sitemap.xml")
        if "Disallow: /join/" not in robots_body:
            failures.append("robots.txt must disallow /join/")
        else:
            log_pass("robots.txt references sitemap and disallows /join/")
        if "User-agent: GPTBot" not in robots_body or "User-agent: ClaudeBot" not in robots_body:
            failures.append("robots.txt must explicitly disallow AI crawlers")
        else:
            log_pass("robots.txt disallows explicit AI crawler user agents")

    for rel_page in REQUIRED_HTML_PAGES:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            failures.append(f"Missing HTML page {rel_page}")
            continue
        with open(path, "r", encoding="utf-8") as f:
            html = f.read()
        if not html.lstrip().startswith("<!DOCTYPE html>"):
            failures.append(f"{rel_page} must start with <!DOCTYPE html>")
        if "<html" not in html or "<head>" not in html or "<body" not in html:
            failures.append(f"{rel_page} missing basic html/head/body structure")
        if 'name="viewport"' not in html and "name='viewport'" not in html:
            failures.append(f"{rel_page} missing mobile viewport meta tag")
        # The Social shell serves its icons from the content-hashed tree; other
        # pages keep the unversioned root icons.
        social_icon_prefix = None
        if rel_page == "social/index.html":
            social_version = current_versioned_social_version()
            if social_version:
                social_icon_prefix = f"/social/v/{social_version}/"
        favicon_svg_ok = 'href="/favicon.svg"' in html or (
            social_icon_prefix and f'href="{social_icon_prefix}favicon.svg"' in html
        )
        favicon_png_ok = 'href="/favicon-32x32.png"' in html or (
            social_icon_prefix and f'href="{social_icon_prefix}favicon-32x32.png"' in html
        )
        if not favicon_svg_ok:
            failures.append(f"{rel_page} missing favicon link to /favicon.svg")
        if not favicon_png_ok:
            failures.append(f"{rel_page} missing PNG favicon fallback link")
        if '<meta name="theme-color" content="#733f68">' not in html:
            failures.append(f"{rel_page} missing brand theme-color meta")
        if html.count('content="https://nexachat.io.vn/og-image.png"') < 2:
            failures.append(f"{rel_page} must use the PNG og:image and twitter:image URL")
        if '<meta name="twitter:card" content="summary_large_image">' not in html:
            failures.append(f"{rel_page} must use twitter:card summary_large_image")
        if 'content="https://nexachat.io.vn/og-image.svg"' in html:
            failures.append(f"{rel_page} must not use the SVG social image in og/twitter meta")
        if 'charset="utf-8"' not in html.lower():
            failures.append(f"{rel_page} missing utf-8 charset meta")
        skip_links = re.findall(r'<a\b[^>]*\bclass="[^"]*\bskip-link\b[^"]*"[^>]*>', html)
        if 'id="main"' not in html or not skip_links:
            failures.append(f"{rel_page} missing a skip link and main landmark")
        for skip in skip_links:
            destination = re.search(r'\bhref="#([\w-]+)"', skip)
            anchor_id = destination.group(1) if destination else ""
            target = re.search(
                rf'<(?:main|div|section)\b[^>]*\bid="{re.escape(anchor_id)}"[^>]*>', html
            )
            if not target or 'tabindex="-1"' not in target.group(0):
                failures.append(f"{rel_page} skip link does not point to focusable content")
        if rel_page in (DOWNLOAD_PAGE, "privacy.html", "terms.html", "delete-account.html"):
            for language in ("vi", "en"):
                if not any(f'href="#lang-{language}"' in link for link in skip_links):
                    failures.append(f"{rel_page} missing {language} skip link to its content")
        if 'name="description"' not in html:
            failures.append(f"{rel_page} missing meta description")
        if rel_page in ("index.html", "privacy.html", "terms.html", "delete-account.html", DOWNLOAD_PAGE):
            if 'rel="canonical"' not in html:
                failures.append(f"{rel_page} missing canonical link")

    og_image_path = os.path.join(SITE_DIR, "og-image.svg")
    if not os.path.isfile(og_image_path):
        failures.append("Missing site/og-image.svg")
    else:
        try:
            with open(og_image_path, "r", encoding="utf-8") as og_file:
                og_body = og_file.read()
            ET.fromstring(og_body)
            log_pass("og-image.svg is well-formed UTF-8 XML")
        except Exception as e:
            failures.append(f"og-image.svg must be valid UTF-8 XML: {e}")

    og_png_path = os.path.join(SITE_DIR, "og-image.png")
    if read_png_dimensions(og_png_path) != (1200, 630):
        failures.append("site/og-image.png must be a valid 1200x630 PNG")
    else:
        log_pass("og-image.png is a valid 1200x630 PNG")

    structured_path = os.path.join(SITE_DIR, "structured-data.json")
    if not os.path.isfile(structured_path):
        failures.append("Missing site/structured-data.json")
    else:
        try:
            with open(structured_path, "r", encoding="utf-8") as f:
                sd = json.load(f)
            if not isinstance(sd, list) or not sd:
                failures.append("structured-data.json must be a non-empty JSON array")
            else:
                log_pass("structured-data.json parses as JSON array")
        except Exception as e:
            failures.append(f"Failed to parse structured-data.json: {e}")

    if not failures:
        log_pass(f"All {len(REQUIRED_HTML_PAGES)} HTML pages have DOCTYPE, viewport, favicon, charset, skip link, description")
    return failures


def test_index_inline_json_ld():
    """index.html must ship JSON-LD inline (not via script src)."""
    failures = []
    index_path = os.path.join(SITE_DIR, "index.html")
    if not os.path.isfile(index_path):
        return ["Missing site/index.html"]
    with open(index_path, "r", encoding="utf-8") as f:
        html = f.read()
    if 'type="application/ld+json" src=' in html or "type='application/ld+json' src=" in html:
        failures.append("index.html must not load JSON-LD via script src")
    blocks = LD_JSON_SCRIPT_RE.findall(html)
    if not blocks:
        failures.append("index.html missing inline application/ld+json block")
    else:
        try:
            data = json.loads(blocks[0].strip())
        except json.JSONDecodeError as e:
            failures.append(f"index.html JSON-LD must parse as JSON: {e}")
        else:
            if not isinstance(data, list) or not data:
                failures.append("index.html JSON-LD must be a non-empty array")
            else:
                types = {item.get("@type") for item in data if isinstance(item, dict)}
                if "Organization" not in types or "SoftwareApplication" not in types:
                    failures.append("index.html JSON-LD must include Organization and SoftwareApplication")
                else:
                    log_pass("index.html has inline JSON-LD (Organization + SoftwareApplication)")
    return failures


def css_theme_block(css: str, pattern: str) -> str:
    match = re.search(pattern, css, re.DOTALL)
    return match.group(1) if match else ""


def css_theme_token(block: str, name: str) -> str | None:
    match = re.search(rf"--{re.escape(name)}:\s*(#[0-9a-fA-F]{{6}})\b", block)
    return match.group(1) if match else None


def test_dark_theme_contrast_tokens():
    """Light and dark text/link/error/input-border tokens must meet WCAG AA on their surfaces."""
    failures = []
    css_path = os.path.join(SITE_DIR, "style.css")
    if not os.path.isfile(css_path):
        return ["Missing site/style.css"]
    with open(css_path, "r", encoding="utf-8") as f:
        css = f.read()

    light_block = css_theme_block(css, r":root\s*\{(.*?)\}")
    dark_block = css_theme_block(css, r':root\[data-theme="dark"\]\s*\{(.*?)\}')
    if not dark_block or not light_block:
        return ["style.css must define default light and explicit dark :root tokens"]

    for theme, block in (("dark", dark_block), ("light", light_block)):
        theme_failures = []
        card_bg = css_theme_token(block, "card-bg")
        body_bg = css_theme_token(block, "bg-color")
        btn_bg = css_theme_token(block, "btn-bg")
        primary = css_theme_token(block, "primary")
        input_border = css_theme_token(block, "input-border")
        error = css_theme_token(block, "error")
        missing = [
            name for name, value in (
                ("card-bg", card_bg),
                ("bg-color", body_bg),
                ("btn-bg", btn_bg),
                ("primary", primary),
                ("input-border", input_border),
                ("error", error),
            ) if not value
        ]
        if missing:
            failures.append(f"{theme} theme missing contrast tokens: {missing}")
            continue

        btn_ratio = contrast_ratio("#ffffff", btn_bg)
        link_ratio = contrast_ratio(primary, card_bg)
        error_card_ratio = contrast_ratio(error, card_bg)
        error_body_ratio = contrast_ratio(error, body_bg)
        border_ratio = contrast_ratio(input_border, body_bg)
        if btn_ratio < MIN_CONTRAST_RATIO:
            theme_failures.append(
                f"{theme} .btn contrast {btn_ratio:.2f}:1 (#ffffff on {btn_bg}) below {MIN_CONTRAST_RATIO}:1"
            )
        if link_ratio < MIN_CONTRAST_RATIO:
            theme_failures.append(
                f"{theme} .prose a contrast {link_ratio:.2f}:1 ({primary} on {card_bg}) below {MIN_CONTRAST_RATIO}:1"
            )
        if error_card_ratio < MIN_CONTRAST_RATIO or error_body_ratio < MIN_CONTRAST_RATIO:
            theme_failures.append(
                f"{theme} .form-error contrast {error_card_ratio:.2f}:1 on card and "
                f"{error_body_ratio:.2f}:1 on body ({error}) below {MIN_CONTRAST_RATIO}:1"
            )
        if border_ratio < MIN_NON_TEXT_CONTRAST_RATIO:
            theme_failures.append(
                f"{theme} .form-input border contrast {border_ratio:.2f}:1 ({input_border} on {body_bg}) "
                f"below {MIN_NON_TEXT_CONTRAST_RATIO}:1"
            )
        if theme_failures:
            failures.extend(theme_failures)
        else:
            log_pass(
                f"{theme}-theme contrast OK: btn {btn_ratio:.2f}:1, prose links {link_ratio:.2f}:1, "
                f"error {error_card_ratio:.2f}:1, input border {border_ratio:.2f}:1"
            )
    return failures


def test_no_contradictory_hreflang():
    """Bilingual single-URL pages must not declare hreflang vi/en pointing at the same href."""
    failures = []
    pages = ("index.html", "privacy.html", "terms.html", "delete-account.html", DOWNLOAD_PAGE)
    hreflang_re = re.compile(
        r'<link[^>]+rel=["\']alternate["\'][^>]+hreflang=["\']([^"\']+)["\'][^>]+href=["\']([^"\']+)["\']',
        re.IGNORECASE,
    )
    for rel_page in pages:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as f:
            html = f.read()
        by_href: dict[str, set[str]] = {}
        for lang, href in hreflang_re.findall(html):
            by_href.setdefault(href, set()).add(lang.lower())
        for href, langs in by_href.items():
            if langs >= {"vi", "en"}:
                failures.append(f"{rel_page}: hreflang vi and en both point to {href}")
    if not failures:
        log_pass("No contradictory hreflang on bilingual single-URL pages")
    return failures


def test_terms_sign_out_copy():
    failures = []
    terms_path = os.path.join(SITE_DIR, "terms.html")
    if not os.path.isfile(terms_path):
        return ["Missing site/terms.html"]
    with open(terms_path, "r", encoding="utf-8") as f:
        html = f.read().lower()
    if "sign-out or password change revokes other sessions" in html:
        failures.append("terms.html must distinguish single-device sign-out from password change / sign-out-all")
    if "đăng xuất hoặc đổi mật khẩu thu hồi phiên khác" in html:
        failures.append("terms.html (vi) must distinguish single-device sign-out from password change / sign-out-all")
    if not failures:
        log_pass("terms.html account session copy matches AuthService behaviour")
    return failures


def run_gate_self_tests():
    """Regression tests for gate helpers (deterministic, no network)."""
    failures = []

    if is_nexachat_site_url("https://nexachat.io.vn.evil.example/x"):
        failures.append("is_nexachat_site_url must reject lookalike host by prefix")
    if is_nexachat_site_url("https://nexachat.io.vn@evil.example/x"):
        failures.append("is_nexachat_site_url must reject userinfo lookalike host")
    if not is_nexachat_site_url("https://nexachat.io.vn/privacy.html"):
        failures.append("is_nexachat_site_url must allow real site URLs")

    if contrast_ratio("#ffffff", "#3b82f6") >= MIN_CONTRAST_RATIO:
        failures.append("self-test: old dark btn colour should fail the 4.5:1 bar (regression sentinel)")
    if contrast_ratio("#ffffff", "#1d4ed8") < MIN_CONTRAST_RATIO:
        failures.append("self-test: expected white on #1d4ed8 to meet 4.5:1")
    if contrast_ratio("#f87171", "#ffffff") >= MIN_CONTRAST_RATIO:
        failures.append("self-test: old light .form-error colour should fail the 4.5:1 bar")
    if contrast_ratio("#b91c1c", "#ffffff") < MIN_CONTRAST_RATIO:
        failures.append("self-test: new light .form-error colour should meet 4.5:1")
    if contrast_ratio("#e2e8f0", "#ffffff") >= MIN_NON_TEXT_CONTRAST_RATIO:
        failures.append("self-test: old light input border should fail the 3:1 bar")
    if contrast_ratio("#64748b", "#ffffff") < MIN_NON_TEXT_CONTRAST_RATIO:
        failures.append("self-test: new light input border should meet 3:1")

    pwa_head = '<!DOCTYPE html><html lang="vi"><head><meta charset="utf-8">'
    pwa_cases = (
        (pwa_head + '<meta name="apple-mobile-web-app-capable" content="yes"></head>', True),
        (pwa_head + '<meta name="mobile-web-app-capable" content="yes"></head>', True),
        (pwa_head + '<meta name="mobile-web-app-capable" content="yes">'
         '<meta name="apple-mobile-web-app-capable" content="yes"></head>', False),
        (pwa_head + "</head>", False),
    )
    for markup, should_fail in pwa_cases:
        got = bool(pwa_capability_meta_failures("self-test.html", markup))
        if got != should_fail:
            failures.append(
                f"self-test: PWA capability pair expected_fail={should_fail} got_fail={got}"
            )

    csp_cases = (
        ("", "default-src 'none'; connect-src 'none'", True),
        ("", "default-src 'none'; connect-src https://api.example.com", False),
        ("https://api.example.com", "default-src 'none'; connect-src https://api.example.com", True),
        ("https://api.example.com", "default-src 'none'; connect-src 'none'", False),
        ("http://api.example.com", "default-src 'none'; connect-src http://api.example.com", False),
        ("https://api.example.com/path", "default-src 'none'; connect-src https://api.example.com", False),
        ("https://api.example.com", "default-src 'none'; connect-src 'none' https://api.example.com", False),
        ("https://api.example.com", "default-src 'none'", False),
    )
    for meta, csp, should_pass in csp_cases:
        result = validate_deletion_csp_pair(meta, csp)
        if (not result) != should_pass:
            failures.append(
                f"self-test: CSP pair meta={meta!r} csp={csp!r} expected "
                f"{'pass' if should_pass else 'fail'}, got {result}"
            )

    sample_html = (
        '<script type="application/ld+json">{"@context":"https://schema.org"}</script>'
        '<a href="https://evil.example/x">x</a>'
    )
    urls = collect_urls_for_external_scan(sample_html, ".html")
    if "https://evil.example/x" not in urls:
        failures.append("collect_urls_for_external_scan must still flag non-ld+json URLs")

    meta_html = (
        '<meta name="nexachat-api-base" content="https://api.nexachat.io.vn">'
        '<a href="https://evil.example/x">x</a>'
    )
    meta_urls = collect_urls_for_external_scan(meta_html, ".html")
    if "https://api.nexachat.io.vn" in meta_urls:
        failures.append("collect_urls_for_external_scan must allow the configured API base meta")
    if "https://evil.example/x" not in meta_urls:
        failures.append("collect_urls_for_external_scan must still scan the rest of the page")

    valid_proxy_headers = {
        "cdn-cache-control": "no-store",
        "vercel-cdn-cache-control": "no-store",
    }
    valid_headers_by_source = {
        "/api/social/v1/(.*)": valid_proxy_headers,
        "/api/v1/files/(.*)": valid_proxy_headers,
    }
    valid_rewrites = [
        {"source": "/api/social/v1/session/login", "destination": "https://api.nexachat.io.vn/api/social/v1/session/login"},
        {"source": "/api/social/v1/session/refresh", "destination": "https://api.nexachat.io.vn/api/social/v1/session/refresh"},
        {"source": "/api/social/v1/session/restore", "destination": "https://api.nexachat.io.vn/api/social/v1/session/restore"},
        {"source": "/api/social/v1/session/logout", "destination": "https://api.nexachat.io.vn/api/social/v1/session/logout"},
        {"source": "/api/social/v1/session/register/email-code", "destination": "https://api.nexachat.io.vn/api/v1/auth/register/email-code"},
        {"source": "/api/social/v1/session/register/email", "destination": "https://api.nexachat.io.vn/api/social/v1/session/register/email"},
        {"source": "/api/social/v1/session/register", "destination": "https://api.nexachat.io.vn/api/social/v1/session/register"},
        {"source": "/api/social/v1/session/password-reset/request", "destination": "https://api.nexachat.io.vn/api/v1/auth/password-reset/request"},
        {"source": "/api/social/v1/session/password-reset/confirm", "destination": "https://api.nexachat.io.vn/api/v1/auth/password-reset/confirm"},
        {"source": "/api/social/v1/session/google/nonce", "destination": "https://api.nexachat.io.vn/api/v1/auth/google/nonce"},
        {"source": "/api/social/v1/session/google", "destination": "https://api.nexachat.io.vn/api/social/v1/session/google"},
        {"source": "/api/social/v1/account/settings", "destination": "https://api.nexachat.io.vn/api/v1/users/me/settings"},
        {"source": "/api/social/v1/account/web-push", "destination": "https://api.nexachat.io.vn/api/v1/web-push/subscriptions"},
        {"source": "/api/social/v1/account/notices", "destination": "https://api.nexachat.io.vn/api/v1/users/me/notices"},
        {"source": "/api/social/v1/account/notices/:noticeId/read", "destination": "https://api.nexachat.io.vn/api/v1/users/me/notices/:noticeId/read"},
        {"source": "/api/social/v1/account/me", "destination": "https://api.nexachat.io.vn/api/v1/users/me"},
        {"source": "/api/social/v1/account/avatar", "destination": "https://api.nexachat.io.vn/api/v1/users/me/avatar"},
        {"source": "/api/social/v1/account/cover", "destination": "https://api.nexachat.io.vn/api/v1/users/me/cover"},
        {"source": "/api/social/v1/account/wallpaper", "destination": "https://api.nexachat.io.vn/api/v1/users/me/wallpaper"},
        {"source": "/api/social/v1/account/phone", "destination": "https://api.nexachat.io.vn/api/v1/users/me/phone"},
        {"source": "/api/social/v1/account/email", "destination": "https://api.nexachat.io.vn/api/v1/users/me/email"},
        {"source": "/api/social/v1/account/email/verify", "destination": "https://api.nexachat.io.vn/api/v1/users/me/email/verify"},
        {"source": "/api/social/v1/account/identities", "destination": "https://api.nexachat.io.vn/api/v1/auth/identities"},
        {"source": "/api/social/v1/account/identities/google/nonce", "destination": "https://api.nexachat.io.vn/api/v1/auth/identities/google/nonce"},
        {"source": "/api/social/v1/account/identities/google", "destination": "https://api.nexachat.io.vn/api/v1/auth/identities/google"},
        {"source": "/api/social/v1/reports", "destination": "https://api.nexachat.io.vn/api/v1/reports"},
        {"source": "/api/social/v1/posts", "destination": "https://api.nexachat.io.vn/api/social/v1/posts"},
        {"source": "/api/social/v1/posts/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/posts/:path*"},
        {"source": "/api/social/v1/comments/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/comments/:path*"},
        {"source": "/api/social/v1/images", "destination": "https://api.nexachat.io.vn/api/social/v1/images"},
        {"source": "/api/social/v1/images/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/images/:path*"},
        {"source": "/api/social/v1/videos", "destination": "https://api.nexachat.io.vn/api/social/v1/videos"},
        {"source": "/api/social/v1/videos/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/videos/:path*"},
        {"source": "/api/social/v1/config", "destination": "https://api.nexachat.io.vn/api/social/v1/config"},
        {"source": "/api/social/v1/authors/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/authors/:path*"},
        {"source": "/api/social/v1/notes", "destination": "https://api.nexachat.io.vn/api/social/v1/notes"},
        {"source": "/api/social/v1/notes/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/notes/:path*"},
        {"source": "/api/social/v1/chat/conversations", "destination": "https://api.nexachat.io.vn/api/v1/conversations"},
        {"source": "/api/social/v1/chat/conversations/:path*", "destination": "https://api.nexachat.io.vn/api/v1/conversations/:path*"},
        {"source": "/api/social/v1/chat/messages/:path*", "destination": "https://api.nexachat.io.vn/api/v1/messages/:path*"},
        {"source": "/api/social/v1/chat/sync", "destination": "https://api.nexachat.io.vn/api/v1/sync"},
        {"source": "/api/social/v1/chat/attachments", "destination": "https://api.nexachat.io.vn/api/v1/attachments"},
        {"source": "/api/social/v1/chat/attachments/:path*", "destination": "https://api.nexachat.io.vn/api/v1/attachments/:path*"},
        {"source": "/api/social/v1/chat/users/:id/block", "destination": "https://api.nexachat.io.vn/api/v1/users/:id/block"},
        {"source": "/api/social/v1/chat/users/search", "destination": "https://api.nexachat.io.vn/api/v1/users/search"},
        {"source": "/api/social/v1/chat/contacts", "destination": "https://api.nexachat.io.vn/api/v1/contacts"},
        {"source": "/api/social/v1/chat/contacts/:path*", "destination": "https://api.nexachat.io.vn/api/v1/contacts/:path*"},
        {"source": "/api/social/v1/chat/friends/:path*", "destination": "https://api.nexachat.io.vn/api/v1/friends/:path*"},
        {"source": "/api/social/v1/chat/maps/:path*", "destination": "https://api.nexachat.io.vn/api/v1/maps/:path*"},
        {"source": "/api/social/v1/chat/calls/:path*", "destination": "https://api.nexachat.io.vn/api/v1/calls/:path*"},
        {"source": "/api/social/v1/bots/me", "destination": "https://api.nexachat.io.vn/api/v1/bots/me"},
        {"source": "/api/social/v1/bots/me/:path*", "destination": "https://api.nexachat.io.vn/api/v1/bots/me/:path*"},
        {"source": "/api/social/v1/bots", "destination": "https://api.nexachat.io.vn/api/v1/bots"},
        {"source": "/api/social/v1/bots/discover", "destination": "https://api.nexachat.io.vn/api/v1/bots/discover"},
        {"source": "/api/social/v1/presence/active-conversation", "destination": "https://api.nexachat.io.vn/api/v1/presence/active-conversation"},
        {"source": "/api/social/v1/activity", "destination": "https://api.nexachat.io.vn/api/social/v1/activity"},
        {"source": "/api/social/v1/activity/:path*", "destination": "https://api.nexachat.io.vn/api/social/v1/activity/:path*"},
        {"source": "/api/v1/files/:path*", "destination": "https://api.nexachat.io.vn/api/v1/files/:path*"},
    ]
    _, ok_proxy_failures = validate_social_and_files_proxy(valid_headers_by_source, valid_rewrites)
    if ok_proxy_failures:
        failures.append(f"self-test: valid social+files proxy failed: {ok_proxy_failures}")
    _, users_wildcard = validate_social_and_files_proxy(
        valid_headers_by_source,
        valid_rewrites + [{"source": "/api/social/v1/chat/users/:path*",
                           "destination": "https://api.nexachat.io.vn/api/v1/users/:path*"}],
    )
    if not users_wildcard:
        failures.append("self-test: broad chat user proxy must fail")
    _, missing_files_hdr_failures = validate_social_and_files_proxy(
        {"/api/social/v1/(.*)": valid_proxy_headers}, valid_rewrites
    )
    if not missing_files_hdr_failures:
        failures.append("self-test: missing /api/v1/files/(.*) no-store headers must fail")
    _, overridden_proxy_failures = validate_social_and_files_proxy(
        {
            "/api/social/v1/(.*)": {**valid_proxy_headers, "cache-control": "private, no-store"},
            "/api/v1/files/(.*)": valid_proxy_headers,
        },
        valid_rewrites,
    )
    if not overridden_proxy_failures:
        failures.append("self-test: browser Cache-Control override on API proxy must fail")
    _, catchall_v1_failures = validate_social_and_files_proxy(
        valid_headers_by_source,
        valid_rewrites + [{"source": "/api/v1/:path*", "destination": "https://api.nexachat.io.vn/api/v1/:path*"}],
    )
    if not any("/api/v1/:path*" in err for err in catchall_v1_failures):
        failures.append("self-test: catch-all /api/v1/:path* rewrite must fail")

    revalidate_headers = {"cache-control": STATIC_ASSET_REVALIDATE_CACHE_CONTROL}
    immutable_headers = {"cache-control": VERSIONED_SOCIAL_IMMUTABLE_CACHE_CONTROL}
    valid_static_headers = {
        ROOT_STATIC_REVALIDATE_SOURCE: revalidate_headers,
        ASSETS_REVALIDATE_SOURCE: revalidate_headers,
        UNVERSIONED_SOCIAL_REVALIDATE_SOURCE: revalidate_headers,
        VERSIONED_SOCIAL_IMMUTABLE_SOURCE: immutable_headers,
        ADMIN_ASSET_IMMUTABLE_SOURCE: {"cache-control": ADMIN_ASSET_IMMUTABLE_CACHE_CONTROL},
        "/join/(.*)": {"cache-control": "no-store"},
        "/join": {"cache-control": "no-store"},
        "/robots.txt": {"cache-control": "public, max-age=3600"},
    }
    _, valid_static_failures = validate_static_asset_cache_headers(valid_static_headers)
    if valid_static_failures:
        failures.append(f"self-test: valid static asset cache headers failed: {valid_static_failures}")
    swr_headers = {"cache-control": "public, max-age=0, stale-while-revalidate=604800"}
    swr_static_headers = dict(valid_static_headers)
    swr_static_headers[UNVERSIONED_SOCIAL_REVALIDATE_SOURCE] = swr_headers
    _, swr_static_failures = validate_static_asset_cache_headers(swr_static_headers)
    if not swr_static_failures:
        failures.append("self-test: unversioned static assets with stale-while-revalidate must fail")
    long_lived_headers = dict(valid_static_headers)
    long_lived_headers[ASSETS_REVALIDATE_SOURCE] = immutable_headers
    _, long_lived_failures = validate_static_asset_cache_headers(long_lived_headers)
    if not long_lived_failures:
        failures.append("self-test: unversioned static assets with long immutable max-age must fail")
    html_leak_headers = dict(valid_static_headers)
    html_leak_headers["/(.*)"] = revalidate_headers
    _, html_leak_failures = validate_static_asset_cache_headers(html_leak_headers)
    if not any("/social/" in err or "/index.html" in err for err in html_leak_failures):
        failures.append("self-test: catch-all static Cache-Control leaking to HTML must fail")
    admin_override_headers = dict(valid_static_headers)
    admin_override_headers[ADMIN_ASSET_IMMUTABLE_SOURCE] = revalidate_headers
    _, admin_override_failures = validate_static_asset_cache_headers(admin_override_headers)
    if not admin_override_failures:
        failures.append("self-test: /admin/assets immutable override must fail when replaced by must-revalidate")
    unexcluded_social_headers = dict(valid_static_headers)
    del unexcluded_social_headers[UNVERSIONED_SOCIAL_REVALIDATE_SOURCE]
    unexcluded_social_headers[r"/social/(.*)\.(js|css|woff2|woff|ttf|webp|png|svg|jpg|jpeg)"] = revalidate_headers
    _, unexcluded_social_failures = validate_static_asset_cache_headers(unexcluded_social_headers)
    if not unexcluded_social_failures:
        failures.append("self-test: /social revalidate rule covering the versioned tree must fail")
    missing_versioned_headers = dict(valid_static_headers)
    del missing_versioned_headers[VERSIONED_SOCIAL_IMMUTABLE_SOURCE]
    _, missing_versioned_failures = validate_static_asset_cache_headers(missing_versioned_headers)
    if not missing_versioned_failures:
        failures.append("self-test: missing versioned /social/v immutability rule must fail")
    broad_versioned_headers = dict(valid_static_headers)
    del broad_versioned_headers[VERSIONED_SOCIAL_IMMUTABLE_SOURCE]
    broad_versioned_headers[r"/social/v/(.*)"] = immutable_headers
    _, broad_versioned_failures = validate_static_asset_cache_headers(broad_versioned_headers)
    if not broad_versioned_failures:
        failures.append("self-test: catch-all /social/v/(.*) immutable rule must fail")
    swr_versioned_headers = dict(valid_static_headers)
    swr_versioned_headers[VERSIONED_SOCIAL_IMMUTABLE_SOURCE] = swr_headers
    _, swr_versioned_failures = validate_static_asset_cache_headers(swr_versioned_headers)
    if not swr_versioned_failures:
        failures.append("self-test: stale-while-revalidate on the versioned tree must fail")

    # Versioned-shell validator regressions (HTML -> manifest references).
    fake_shell_manifest = {
        "version": "0123456789ab",
        "prefix": "/social/v/0123456789ab/",
        "files": [
            {"path": "social/social-app.js"},
            {"path": "social/social.css"},
            {"path": "assets/fonts/nexa-fonts.css"},
            {"path": "favicon.svg"},
        ],
    }
    vp = "/social/v/0123456789ab/"
    good_shell = (
        '<link rel="manifest" href="/manifest.webmanifest">'
        f'<link rel="icon" href="{vp}favicon.svg">'
        f'<link rel="stylesheet" href="{vp}assets/fonts/nexa-fonts.css">'
        f'<link rel="stylesheet" href="{vp}social/social.css">'
        f'<link rel="modulepreload" href="{vp}social/social-app.js">'
        f'<script type="module" src="{vp}social/social-app.js"></script>'
    )
    if versioned_social_shell_failures(good_shell, fake_shell_manifest, lambda _rel: True):
        failures.append("self-test: valid versioned shell references must pass")
    stale_shell = good_shell.replace("0123456789ab/social/social.css", "ffffffffffff/social/social.css")
    if not versioned_social_shell_failures(stale_shell, fake_shell_manifest, lambda _rel: True):
        failures.append("self-test: stale versioned shell URL must fail")
    unversioned_shell = good_shell.replace(f'href="{vp}social/social.css"', 'href="/social/social.css"')
    if not versioned_social_shell_failures(unversioned_shell, fake_shell_manifest, lambda _rel: True):
        failures.append("self-test: unversioned stylesheet in versioned shell must fail")
    if not versioned_social_shell_failures(
        good_shell,
        fake_shell_manifest,
        lambda rel: rel != "social/v/0123456789ab/social/social-app.js",
    ):
        failures.append("self-test: shell reference to a missing versioned file must fail")
    unversioned_entry = good_shell.replace(
        f'type="module" src="{vp}social/social-app.js"', 'type="module" src="/social/social-app.js"'
    )
    if not versioned_social_shell_failures(unversioned_entry, fake_shell_manifest, lambda _rel: True):
        failures.append("self-test: unversioned module entry must fail")
    manifest_version_shell = good_shell.replace(
        'href="/manifest.webmanifest"', f'href="{vp}manifest.webmanifest"'
    )
    if not versioned_social_shell_failures(manifest_version_shell, fake_shell_manifest, lambda _rel: True):
        failures.append("self-test: versioned manifest link must fail")

    fixed_invite_join = (
        '<a class="skip-link" id="join-skip" href="#main"><span lang="vi">Bỏ qua</span>'
        '<span class="skip-link-sep" aria-hidden="true"> · </span><span lang="en">Skip</span></a>'
        '<a id="btn-open-app" class="btn" href="#">'
        '<span lang="vi">Mở ứng dụng</span><span lang="en">Open app</span></a>'
    )
    if invite_lang_gating_failures(fixed_invite_join, "\n".join(INVITE_LOCALE_GATING_CSS)):
        failures.append("self-test: locale-gated invite copy must pass")
    broken_invite_join = (
        '<a class="skip-link" id="join-skip" href="#main"><span lang="vi">Bỏ qua</span>'
        ' · <span lang="en">Skip</span></a>'
        '<a id="btn-open-app" class="btn" href="#">Mở ứng dụng · Open app</a>'
    )
    if not invite_lang_gating_failures(broken_invite_join, ""):
        failures.append("self-test: combined-locale invite copy without gating must fail")
    _, missing_authors_failures = validate_social_and_files_proxy(
        valid_headers_by_source,
        [r for r in valid_rewrites if r["source"] != "/api/social/v1/authors/:path*"],
    )
    if not missing_authors_failures:
        failures.append("self-test: missing /api/social/v1/authors/:path* rewrite must fail")

    if not failures:
        log_pass("Gate helper regression self-tests passed")
    return failures


INVITE_LOCALE_GATING_CSS = (
    "html:not([data-lang]) .state-container [lang='en']",
    "html:not([data-lang]) noscript [lang='en']",
    "html[data-lang='vi'] .state-container [lang='en']",
    "html[data-lang='vi'] noscript [lang='en']",
    "html[data-lang='en'] .state-container [lang='vi']",
    "html[data-lang='en'] noscript [lang='vi']",
)


def invite_lang_gating_failures(join_html: str, css: str) -> list:
    """Invite states rendered both locales at once; they must follow data-lang."""
    failures = []
    cta = re.search(r'<a\b(?=[^>]*\bid="btn-open-app")[^>]*>(.*?)</a>', join_html, re.S)
    cta_html = cta.group(1) if cta else ""
    if 'lang="vi"' not in cta_html or 'lang="en"' not in cta_html:
        failures.append("join/index.html btn-open-app needs locale-gated vi/en label spans")
    skip = re.search(r'<a\b(?=[^>]*\bclass="skip-link")[^>]*>(.*?)</a>', join_html, re.S)
    skip_html = skip.group(1) if skip else ""
    if (
        'class="skip-link-sep"' not in skip_html
        or 'lang="vi"' not in skip_html
        or 'lang="en"' not in skip_html
    ):
        failures.append("join/index.html skip link needs locale-gated labels and a hidden separator")
    for needle in INVITE_LOCALE_GATING_CSS:
        if needle not in css:
            failures.append(f"style.css missing invite locale visibility rule: {needle}")
    return failures


def test_bilingual_user_visible_text():
    """Each public HTML page includes both lang=\"vi\" and lang=\"en\" user-visible copy."""
    failures = []
    for rel_page in REQUIRED_HTML_PAGES:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as f:
            html = f.read()
        if 'lang="vi"' not in html:
            failures.append(f"{rel_page} missing Vietnamese copy (lang=\"vi\")")
        if 'lang="en"' not in html:
            failures.append(f"{rel_page} missing English copy (lang=\"en\")")

    join_path = os.path.join(SITE_DIR, "join", "index.html")
    if os.path.isfile(join_path):
        with open(join_path, "r", encoding="utf-8") as f:
            join_html = f.read()
        for language, reopen in (("vi", "mở lại lời mời"), ("en", "reopen this invite")):
            hint = re.search(rf'<p class="install-hint" lang="{language}">(.*?)</p>', join_html, re.S)
            hint_html = hint.group(1) if hint else ""
            hint_text = re.sub(r"<[^>]*>", " ", hint_html).casefold()
            if f'href="/download.html#lang-{language}"' not in hint_html or reopen not in hint_text:
                failures.append(f"join/index.html needs a {language} download link and instructions to reopen the invite")
        if "com.nexachat" in join_html or "Google Play" in join_html:
            failures.append("join/index.html must not direct invitees to an unverified Play listing or package-id search")
        if "App Store" in join_html:
            failures.append("join/index.html must not claim an iOS App Store listing (Android-only client)")
        css_path = os.path.join(SITE_DIR, "style.css")
        css_text = ""
        if os.path.isfile(css_path):
            with open(css_path, "r", encoding="utf-8") as f:
                css_text = f.read()
        failures.extend(invite_lang_gating_failures(join_html, css_text))

    if not failures:
        log_pass("Public HTML pages include vi/en text and a release-based invite install path")
    return failures


def test_bilingual_language_navigation():
    """Long bilingual pages expose named language sections and matching footer links."""
    failures = []
    long_pages = {
        "privacy.html": ("privacy-title-vi", "privacy-title-en"),
        "terms.html": ("terms-title-vi", "terms-title-en"),
        "download.html": ("download-title-vi", "download-title-en"),
        "delete-account.html": ("delete-title-vi", "delete-title-en"),
    }
    footer_pages = REQUIRED_HTML_PAGES
    footer_targets = (
        "/download.html",
        "/privacy.html",
        "/terms.html",
        "/delete-account.html",
    )

    for rel_page, title_ids in long_pages.items():
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            failures.append(f"Missing bilingual page {rel_page}")
            continue
        with open(path, "r", encoding="utf-8") as f:
            page_html = f.read()
        switch_start = page_html.find('<nav class="language-switch"')
        first_section = page_html.find('<section id="lang-vi"')
        if switch_start == -1 or first_section == -1 or switch_start > first_section:
            failures.append(f"{rel_page} must show language links before its language sections")
        for fragment, label, lang in (("lang-vi", "Tiếng Việt", "vi"), ("lang-en", "English", "en")):
            if f'href="#{fragment}" lang="{lang}">{label}</a>' not in page_html:
                failures.append(f"{rel_page} missing the visible {label} language jump link")
            section = re.search(
                rf'<section\b(?=[^>]*\bid="{fragment}")([^>]*)>(.*?)</section>',
                page_html,
                re.IGNORECASE | re.DOTALL,
            )
            if section is None:
                failures.append(f"{rel_page} missing the #{fragment} language section")
                continue
            attrs, body = section.groups()
            if re.search(rf'\blang="{lang}"', attrs, re.IGNORECASE) is None:
                failures.append(f"{rel_page} #{fragment} section must declare lang=\"{lang}\"")
            labelled_by = re.search(r'\baria-labelledby="([^"]+)"', attrs, re.IGNORECASE)
            title_id = title_ids[0 if lang == "vi" else 1]
            title = re.search(rf'<h1\b(?=[^>]*\bid="{re.escape(title_id)}")[^>]*>(.*?)</h1>', body, re.IGNORECASE | re.DOTALL)
            if labelled_by is None or title_id not in labelled_by.group(1).split() or title is None:
                failures.append(f"{rel_page} #{fragment} needs a section landmark named by its translated title")
            elif not re.sub(r"<[^>]*>", "", title.group(1)).strip():
                failures.append(f"{rel_page} #{fragment} title must have visible text")

    for rel_page in footer_pages:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as f:
            page_html = f.read()
        footer_start = page_html.find("<footer")
        footer_html = page_html[footer_start:] if footer_start >= 0 else ""
        if 'aria-label="Điều hướng pháp lý / Legal navigation"' not in footer_html:
            failures.append(f"{rel_page} footer navigation needs Vietnamese and English landmark text")
        for target in footer_targets:
            for fragment, lang in (("lang-vi", "vi"), ("lang-en", "en")):
                anchor = re.compile(
                    rf'<a\b(?=[^>]*\bhref="{re.escape(target)}#{fragment}")(?=[^>]*\blang="{lang}")[^>]*>',
                    re.IGNORECASE,
                )
                if anchor.search(footer_html) is None:
                    failures.append(f"{rel_page} footer must link {target}#{fragment} with lang=\"{lang}\"")
        if f'href="{SUPPORT_ISSUES_URL}"' not in footer_html:
            failures.append(f"{rel_page} footer must link the GitHub issues support channel")

    css_path = os.path.join(SITE_DIR, "style.css")
    if os.path.isfile(css_path):
        with open(css_path, "r", encoding="utf-8") as f:
            css = f.read()
        required_css = {
            "English sections hidden by default": "#lang-en {\n  display: none;",
            "Vietnamese sections hidden when English is targeted": "body:has(#lang-en:target) #lang-vi",
            "English footer links hidden by default": "body:has(#lang-en) .site-footer a[lang='en']",
            "Vietnamese footer links hidden when English is targeted": "body:has(#lang-en:target) .site-footer a[lang='vi']",
            "Nested English targets hide Vietnamese footer links": "body:has(#lang-en :target) .site-footer a[lang='vi']",
            "English page-action links hidden by default": "body:has(#lang-en) .page-actions a[lang='en']",
        }
        for label, needle in required_css.items():
            if needle not in css:
                failures.append(f"style.css missing language visibility rule: {label}")
    else:
        failures.append("Missing site/style.css for language visibility checks")

    if not failures:
        log_pass("Long bilingual pages have translated section landmarks, jump links, matching footer targets, and active-language visibility rules")
    return failures


PRIVACY_BRIDGE_VI_PHRASES = (
    "Firebase Authentication",
    "mã cuộc gọi",
    "mã người gọi và người nhận",
    "RINGING/ACTIVE/ENDED",
    "lastSeen",
    "5 giây",
    "120 giây",
    "mặc định tắt ở cả máy chủ và ứng dụng",
    "SDP/ICE",
    "token đăng nhập NexaChat",
)
PRIVACY_BRIDGE_EN_PHRASES = (
    "Firebase Authentication",
    "call id",
    "caller and callee ids",
    "RINGING/ACTIVE/ENDED",
    "lastSeen",
    "5 seconds",
    "120 seconds",
    "disabled by default on both the server and the app",
    "SDP/ICE",
    "NexaChat login tokens",
)


def test_privacy_policy_disclosures():
    """The privacy page must disclose the optional Firebase bridge and passive call status."""
    path = os.path.join(SITE_DIR, "privacy.html")
    if not os.path.isfile(path):
        return ["Missing site/privacy.html"]

    with open(path, "r", encoding="utf-8") as f:
        html = f.read()

    failures = []
    for phrase in PRIVACY_BRIDGE_VI_PHRASES:
        if phrase not in html:
            failures.append(f"privacy.html missing Vietnamese Firebase disclosure: {ascii(phrase)}")
    for phrase in PRIVACY_BRIDGE_EN_PHRASES:
        if phrase not in html:
            failures.append(f"privacy.html missing English Firebase disclosure: {ascii(phrase)}")
    failures.extend(account_guidance_failures(html, "privacy.html"))
    if "Operator and contact" not in html or "Nhà vận hành và liên hệ" not in html:
        failures.append("privacy.html missing bilingual operator/contact sections")
    if html.count(f'href="{SUPPORT_ISSUES_URL}"') < 2:
        failures.append("privacy.html operator/contact sections must link the GitHub issues channel in both languages")
    if not failures:
        log_pass(
            "Privacy page discloses Firebase behavior and conditional account guidance in vi/en"
        )
    return failures


def account_guidance_failures(markup: str, rel_page: str, include_google_creation: bool = True) -> list[str]:
    """Check the conditions and available account paths without freezing sentence wording."""
    visible_text = re.sub(r"<[^>]*>", " ", markup)
    visible_text = re.sub(r"\s+", " ", visible_text).casefold()
    meanings = {
        "vi": (
            (
                "Google account creation must be conditional on the operator enabling it",
                r"khi nhà vận hành bật.{0,100}google.{0,80}(?:có thể|được phép) tạo tài khoản",
            ),
            (
                "password deletion must fall back to a verified-email code for passwordless accounts",
                r"mật khẩu hiện tại nếu tài khoản có mật khẩu.{0,120}nếu tài khoản không có mật khẩu.{0,100}mã.{0,80}email đã xác minh",
            ),
            (
                "web deletion must be limited to phone accounts and phone-less Google accounts directed to the app",
                r"biểu mẫu xóa trên web.{0,100}chỉ dành cho tài khoản có số điện thoại.{0,120}google.{0,60}không có số điện thoại.{0,100}xóa trong ứng dụng",
            ),
        ),
        "en": (
            (
                "Google account creation must be conditional on the operator enabling it",
                r"when the operator enables both google sign-in and account creation.{0,100}google can create.{0,60}account",
            ),
            (
                "password deletion must fall back to a verified-email code for passwordless accounts",
                r"current password if the account has (?:one|a password).{0,120}if the account has no password.{0,100}code.{0,80}verified email",
            ),
            (
                "web deletion must be limited to phone accounts and phone-less Google accounts directed to the app",
                r"web deletion form.{0,100}(?:only for|only applies to) accounts with a phone number.{0,120}google.{0,60}without a phone.{0,100}delete.{0,50}in the app",
            ),
        ),
    }
    failures = []
    for lang, checks in meanings.items():
        if not include_google_creation:
            checks = checks[1:]
        for description, pattern in checks:
            if re.search(pattern, visible_text, re.IGNORECASE) is None:
                failures.append(f"{rel_page} ({lang}) must state that {description}")
    return failures


def test_account_deletion_page():
    """The public account-deletion page and its privacy/footer links must exist."""
    failures = []
    page_path = os.path.join(SITE_DIR, DELETION_PAGE)
    if not os.path.isfile(page_path):
        return [f"Missing HTML page {DELETION_PAGE}"]

    with open(page_path, "r", encoding="utf-8") as f:
        html = f.read()

    if 'rel="canonical" href="https://nexachat.io.vn/delete-account.html"' not in html:
        failures.append(f"{DELETION_PAGE} canonical must be https://nexachat.io.vn/delete-account.html")
    if "noindex" in html.lower():
        failures.append(f"{DELETION_PAGE} must be indexable (no noindex robots meta)")

    for phrase in DELETION_PAGE_VI_PHRASES:
        if phrase not in html:
            failures.append(f"{DELETION_PAGE} missing Vietnamese deletion copy: {phrase}")
    for phrase in DELETION_PAGE_EN_PHRASES:
        if phrase not in html:
            failures.append(f"{DELETION_PAGE} missing English deletion copy: {phrase}")
    failures.extend(account_guidance_failures(html, DELETION_PAGE, include_google_creation=False))

    privacy_path = os.path.join(SITE_DIR, "privacy.html")
    if os.path.isfile(privacy_path):
        with open(privacy_path, "r", encoding="utf-8") as f:
            privacy_html = f.read()
        if 'href="/delete-account.html#lang-vi"' not in privacy_html or 'href="/delete-account.html#lang-en"' not in privacy_html:
            failures.append("privacy.html must link the deletion page from its body and its footer")
    else:
        failures.append("Missing site/privacy.html")

    for rel_page in REQUIRED_HTML_PAGES:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as f:
            page_html = f.read()
        for fragment, lang in (("lang-vi", "vi"), ("lang-en", "en")):
            anchor = re.compile(
                rf'<a\b(?=[^>]*\bhref="/delete-account.html#{fragment}")(?=[^>]*\blang="{lang}")[^>]*>',
                re.IGNORECASE,
            )
            if anchor.search(page_html) is None:
                failures.append(f"{rel_page} footer must link /delete-account.html#{fragment} with lang=\"{lang}\"")

    if DELETION_NEUTRAL_REQUEST_VI not in html:
        failures.append(f"{DELETION_PAGE} missing neutral post-request copy (vi)")
    if DELETION_NEUTRAL_REQUEST_EN not in html:
        failures.append(f"{DELETION_PAGE} missing neutral post-request copy (en)")

    if 'name="nexachat-api-base"' not in html:
        failures.append(f"{DELETION_PAGE} must declare meta name=\"nexachat-api-base\"")
    if 'src="/delete-account.js"' not in html or "defer" not in html:
        failures.append(f"{DELETION_PAGE} must load /delete-account.js with defer")

    js_path = os.path.join(SITE_DIR, "delete-account.js")
    if not os.path.isfile(js_path):
        failures.append("Missing site/delete-account.js")
    else:
        with open(js_path, "r", encoding="utf-8") as js_file:
            js_body = js_file.read()
        for needle in (
            "/api/v1/account-deletion/request",
            "/api/v1/account-deletion/confirm",
            'meta[name="nexachat-api-base"]',
            "phoneInput.addEventListener('input'",
            "ev.key !== 'Enter'",
            "res.status === 429",
            "web-deletion-send-error",
            "web-deletion-rate-error",
        ):
            if needle not in js_body:
                failures.append(f"delete-account.js missing required fragment: {needle}")

    if html.count('role="alert"') < 10:
        failures.append(f"{DELETION_PAGE} must expose per-language form errors and rate-limit feedback with role=\"alert\"")

    vi_section_start = html.find('<section id="lang-vi"')
    en_section_start = html.find('<section id="lang-en"')
    vi_web_start = html.find('id="web-deletion-section-vi"')
    en_web_start = html.find('id="web-deletion-section"')
    if not (vi_section_start != -1 and vi_web_start != -1 and en_section_start != -1 and vi_section_start < vi_web_start < en_section_start):
        failures.append(f"{DELETION_PAGE} Vietnamese web-deletion form must live inside #lang-vi")
    if not (en_section_start != -1 and en_web_start != -1 and en_section_start < en_web_start):
        failures.append(f"{DELETION_PAGE} English web-deletion form must live inside #lang-en")
    if 'id="web-deletion-form-vi"' not in html or 'id="web-deletion-form"' not in html:
        failures.append(f"{DELETION_PAGE} must carry one uniquely-identified web deletion form per language")
    if 'aria-labelledby="web-deletion-heading-vi"' not in html or 'aria-labelledby="web-deletion-heading-en"' not in html:
        failures.append(f"{DELETION_PAGE} web-deletion sections must be labelled by their own language heading")
    if "Gửi mã" not in html or "Send code" not in html or "Xóa tài khoản" not in html or "Delete account" not in html:
        failures.append(f"{DELETION_PAGE} form buttons must show localized visible labels")
    if "Gửi mã · Send code" in html or "Xóa tài khoản · Delete account" in html:
        failures.append(f"{DELETION_PAGE} must not render doubled bilingual button labels")

    if not failures:
        log_pass("Account-deletion page is present, bilingual, linked from privacy and every footer")
    return failures


def test_download_page():
    """Verify site/download.html structure, primary button, install guide, SHA-256 instructions, minSdk, and links."""
    failures = []
    page_path = os.path.join(SITE_DIR, DOWNLOAD_PAGE)
    if not os.path.isfile(page_path):
        return [f"Missing HTML page {DOWNLOAD_PAGE}"]

    with open(page_path, "r", encoding="utf-8") as f:
        html = f.read()

    # Canonical and indexing
    if 'rel="canonical" href="https://nexachat.io.vn/download.html"' not in html:
        failures.append(f"{DOWNLOAD_PAGE} canonical must be https://nexachat.io.vn/download.html")
    if "noindex" in html.lower():
        failures.append(f"{DOWNLOAD_PAGE} must be indexable (no noindex robots meta)")

    # The static page links to the release so it also works without metadata.
    for lang, apk_label, checksum_label in (
        ("vi", "Tải APK NexaChat", "Tải tệp SHA-256"),
        ("en", "Download NexaChat APK", "Download SHA-256"),
    ):
        section = re.search(rf'<section[^>]+id="lang-{lang}"[^>]*>(.*?)</section>', html, re.DOTALL)
        anchors = re.findall(r"<a\b[^>]*>", section.group(1)) if section else []
        for role, ready_label in (("apk", apk_label), ("checksum", checksum_label), ("notes", None)):
            links = [anchor for anchor in anchors if f'data-release-link="{role}"' in anchor]
            if len(links) != 1 or f'href="{OFFICIAL_RELEASE_PAGE_URL}"' not in links[0]:
                failures.append(f"{DOWNLOAD_PAGE} ({lang}) must have one {role} link to {OFFICIAL_RELEASE_PAGE_URL}")
                continue
            if ready_label and f'data-release-ready-label="{ready_label}"' not in links[0]:
                failures.append(f"{DOWNLOAD_PAGE} ({lang}) missing direct-download label for {role}")
            if role == "apk" and not re.search(r'class="[^"]*\bbtn\b[^"]*"', links[0]):
                failures.append(f"{DOWNLOAD_PAGE} ({lang}) primary APK link must use .btn")
    if f'href="{OFFICIAL_RELEASES_URL}"' not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing changelog link to {OFFICIAL_RELEASES_URL}")

    release_workflow_path = os.path.join(REPO_DIR, ".github", "workflows", "android-release.yml")
    if not os.path.isfile(release_workflow_path):
        failures.append("Missing .github/workflows/android-release.yml for stable APK asset validation")
    else:
        with open(release_workflow_path, "r", encoding="utf-8") as f:
            release_workflow = f.read()
        for needle, description in (
            ("stable_asset_name='nexachat-latest.apk'", "stable APK asset name"),
            ('cp "$apk" "$asset_dir/$stable_asset_name"', "stable APK asset copy"),
            ('sha256sum "$stable_asset_name" > "$stable_asset_name.sha256"', "stable checksum generation"),
            ('asset_dir="$RUNNER_TEMP/nexachat-release-assets"', "stable artifact staging path"),
            ("uses: actions/upload-artifact@", "signed artifact upload"),
            ("path: ${{ runner.temp }}/nexachat-release-assets/", "signed artifact upload path"),
            ("if-no-files-found: error", "signed artifact missing-file guard"),
        ):
            if needle not in release_workflow:
                failures.append(f"android-release.yml missing {description}")

    download_text = re.sub(r"<[^>]*>", " ", html)
    download_text = re.sub(r"\s+", " ", download_text).casefold()
    for needle, description in (
        ("phiên bản ổn định", "Vietnamese stable release label"),
        ("stable version", "English stable release label"),
        ("không được phân phối qua google play", "Vietnamese no-Google-Play statement"),
        ("not distributed through google play", "English no-Google-Play statement"),
        ("play protect", "Play Protect sideloading guidance"),
        ("trên chính điện thoại", "Vietnamese on-device checksum path"),
        ("on the phone itself", "English on-device checksum path"),
    ):
        if needle not in download_text:
            failures.append(f"{DOWNLOAD_PAGE} missing {description}")

    # Dynamic minSdk check against android/app/build.gradle
    min_sdk, err = read_android_min_sdk()
    if err:
        failures.append(f"Could not verify minSdk for {DOWNLOAD_PAGE}: {err}")
    else:
        sdk_str = f"API {min_sdk}"
        if sdk_str not in html:
            failures.append(f"{DOWNLOAD_PAGE} must mention minSdk API level ({sdk_str}) from build.gradle")
        ver_str = ANDROID_API_TO_VERSION.get(min_sdk)
        if ver_str and f"Android {ver_str}" not in html:
            failures.append(f"{DOWNLOAD_PAGE} must mention Android version (Android {ver_str})")

    # Install guide copy (vi and en)
    if "cho phép cài đặt từ nguồn này" not in html:
        failures.append(f"{DOWNLOAD_PAGE} (vi) missing install guide instruction 'cho phép cài đặt từ nguồn này'")
    if "allow installing from this source" not in html.lower():
        failures.append(f"{DOWNLOAD_PAGE} (en) missing install guide instruction 'allow installing from this source'")
    if "tệp apk" not in html.lower() or "apk file" not in html.lower():
        failures.append(f"{DOWNLOAD_PAGE} missing APK file mention in install guide")

    # SHA-256 verification instructions
    if ".sha256" not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing .sha256 checksum file reference")
    if "sha256sum" not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing sha256sum verification command")
    if "Get-FileHash" not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing Get-FileHash verification command")

    # Links to privacy and terms
    if 'href="/privacy.html#lang-vi"' not in html or 'href="/privacy.html#lang-en"' not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing link to /privacy.html")
    if 'href="/terms.html#lang-vi"' not in html or 'href="/terms.html#lang-en"' not in html:
        failures.append(f"{DOWNLOAD_PAGE} missing link to /terms.html")

    # Navigation and footer links in index.html
    index_path = os.path.join(SITE_DIR, "index.html")
    if os.path.isfile(index_path):
        with open(index_path, "r", encoding="utf-8") as f:
            index_html = f.read()
        if 'href="/download.html' not in index_html:
            failures.append("index.html must link to /download.html")
        if '<nav' not in index_html or 'href="/download.html' not in index_html:
            failures.append("index.html navigation must link to /download.html")
        # Check footer in index.html
        footer_idx = index_html.find("<footer")
        if footer_idx == -1 or 'href="/download.html#lang-vi"' not in index_html[footer_idx:] or 'href="/download.html#lang-en"' not in index_html[footer_idx:]:
            failures.append("index.html footer must link to /download.html")
    else:
        failures.append("Missing site/index.html")

    # Sitemap check
    sitemap_path = os.path.join(SITE_DIR, "sitemap.xml")
    if os.path.isfile(sitemap_path):
        with open(sitemap_path, "r", encoding="utf-8") as f:
            sitemap_html = f.read()
        if "https://nexachat.io.vn/download.html" not in sitemap_html:
            failures.append("sitemap.xml must list https://nexachat.io.vn/download.html")
    else:
        failures.append("Missing site/sitemap.xml")

    if not failures:
        log_pass("Download page is present, bilingual, with primary button, install guide, SHA-256 steps, and minSdk verified")
    return failures


def test_delete_account_web_deployment_contract():
    """Repo gate: OTP web flow assets, strict default CSP, and operator deploy notes."""
    failures = []

    vercel_path = os.path.join(SITE_DIR, "vercel.json")
    if os.path.isfile(vercel_path):
        with open(vercel_path, "r", encoding="utf-8") as f:
            vercel_data = json.load(f)
        headers_list = vercel_data.get("headers", [])
        global_csp = ""
        for entry in headers_list:
            if entry.get("source") == "/(.*)":
                for hdr in entry.get("headers", []):
                    if hdr.get("key", "").lower() == "content-security-policy":
                        global_csp = hdr.get("value", "")
        if "script-src 'self'" not in global_csp:
            failures.append("vercel.json CSP must allow script-src 'self' for delete-account.js")
        csp_pair_failures = validate_deletion_csp_pair(read_deletion_api_base(), global_csp)
        if csp_pair_failures:
            failures.extend(csp_pair_failures)
        else:
            log_pass("delete-account API meta and CSP connect-src form a consistent pair")

    ops_path = os.path.join(REPO_DIR, "docs", "operations", "operations.md")
    if not os.path.isfile(ops_path):
        failures.append("Missing docs/operations/operations.md for web-deletion deploy notes")
    else:
        with open(ops_path, "r", encoding="utf-8") as f:
            ops_body = f.read()
        for needle in (
            "nexachat-api-base",
            "connect-src",
            "NEXACHAT_CORS_ALLOWED_ORIGINS",
            "delete-account.html",
        ):
            if needle not in ops_body:
                failures.append(f"docs/operations/operations.md must document web deletion deploy item: {needle}")

    if not failures:
        log_pass("Web account-deletion flow: meta/script gate, default CSP, operations deploy notes")
    return failures


def test_internal_static_links():
    """Root-absolute href/src in HTML point to files under site/ or known Vercel routes."""
    failures = []
    known_routes = {
        "/",
        "/join/index.html",
        "/style.css",
        "/favicon.svg",
        "/join/join.js",
        "/delete-account.js",
        "/social/",
        "/social/index.html",
        "/social/social.css",
        "/social/social-app.js",
        "/social/social-auth.js",
        "/social/social-account.js",
        "/social/social-qr.js",
        "/social/social-client.js",
        "/sitemap.xml",
        "/robots.txt",
        "/privacy.html",
        "/terms.html",
        "/delete-account.html",
        "/download.html",
        "/og-image.svg",
        "/og-image.png",
        "/favicon-32x32.png",
        "/structured-data.json",
    }

    for rel_page in REQUIRED_HTML_PAGES:
        path = os.path.join(SITE_DIR, rel_page)
        if not os.path.isfile(path):
            continue
        with open(path, "r", encoding="utf-8") as f:
            html = f.read()
        for attr, pattern in (("href", r'href="(/[^"#?]*)"'), ("src", r'src="(/[^"#?]*)"')):
            for match in re.finditer(pattern, html):
                target = match.group(1)
                if target in known_routes or target.startswith("/join/"):
                    continue
                disk = os.path.join(SITE_DIR, target.lstrip("/").replace("/", os.sep))
                if not os.path.isfile(disk):
                    failures.append(f"{rel_page}: {attr} {target} does not resolve to a file under site/")

    if not failures:
        log_pass("Internal href/src links resolve to site files or known routes")
    return failures


def test_vercel_ignore_command(vercel_data):
    failures = []
    if not vercel_data:
        return failures
    cmd = vercel_data.get("ignoreCommand", "")
    if not cmd:
        failures.append("vercel.json missing ignoreCommand (Vercel dashboard ignore must be cleared)")
    elif len(cmd) > 256:
        # Vercel rejects the whole deployment when ignoreCommand exceeds its schema limit.
        failures.append(f"ignoreCommand is {len(cmd)} characters; Vercel allows at most 256")
    elif "VERCEL_GIT_PREVIOUS_SHA" not in cmd:
        failures.append("ignoreCommand must reference VERCEL_GIT_PREVIOUS_SHA")
    elif "VERCEL_GIT_COMMIT_SHA" not in cmd:
        failures.append("ignoreCommand must compare against VERCEL_GIT_COMMIT_SHA")
    elif "cat-file" not in cmd:
        failures.append("ignoreCommand must verify commit object existence with git cat-file")
    elif "rev-parse" in cmd:
        failures.append(
            "ignoreCommand must not rely on git rev-parse (shallow clones lack objects that rev-parse still accepts)"
        )
    elif "exit 0" not in cmd or "exit 1" not in cmd:
        failures.append("ignoreCommand must explicitly return exit 0 (skip) or exit 1 (build)")
    else:
        log_pass("vercel.json defines repo-owned ignoreCommand using VERCEL_GIT_PREVIOUS_SHA and cat-file")

    sh_script = os.path.join(REPO_DIR, "tools", "release", "test-vercel-ignore-command.sh")
    if os.path.isfile(sh_script):
        bash_path = shutil.which("bash")
        if bash_path:
            proc = subprocess.run(
                [bash_path, os.path.relpath(sh_script, REPO_DIR).replace(os.sep, "/")],
                cwd=REPO_DIR,
                capture_output=True,
                text=True,
            )
            if proc.returncode != 0:
                failures.append(
                    f"tools/release/test-vercel-ignore-command.sh failed (exit {proc.returncode}):\n{proc.stdout}\n{proc.stderr}"
                )
            else:
                log_pass("tools/release/test-vercel-ignore-command.sh passed (shallow clone and diff scenarios)")
        else:
            log_info("bash not found; skipped dynamic test-vercel-ignore-command.sh execution")
    return failures


def test_token_validator():
    failures = []
    join_js_path = os.path.join(SITE_DIR, "join", "join.js")
    if not os.path.isfile(join_js_path):
        return [f"Missing {join_js_path}"]

    with open(join_js_path, "r", encoding="utf-8") as f:
        js_content = f.read()

    pattern_match = re.search(r"var TOKEN_PATTERN = /(\^[^\/]+\$/);", js_content)
    if not pattern_match:
        return ["Could not find TOKEN_PATTERN regex in join/join.js"]

    js_pattern_str = pattern_match.group(1).strip("^$/")
    expected_pattern_str = "[A-Za-z0-9_-]{43}"
    if js_pattern_str != expected_pattern_str:
        failures.append(f"Pattern mismatch: expected {expected_pattern_str}, got {js_pattern_str}")
    else:
        log_pass(f"TOKEN_PATTERN matches Android rule: {js_pattern_str}")

    compiled_re = re.compile(f"^{expected_pattern_str}$")

    token_valid = "A" * 43
    test_cases = [
        (token_valid, True, "43 A's"),
        ("a" * 43, True, "43 lowercase a's"),
        ("0" * 43, True, "43 zeros"),
        ("-_" * 21 + "A", True, "43 url-safe chars with - and _"),
        ("0123456789abcdefghijklmnopqrstuvwxyzABC-_xy", True, "43 mixed chars"),
        (None, False, "null"),
        ("", False, "empty string"),
        ("short-token", False, "short-token"),
        ("A" * 42, False, "42 chars (too short)"),
        ("A" * 44, False, "44 chars (too long)"),
        ("A" * 4096, False, "4096 chars (huge)"),
        ("é" + ("A" * 42), False, "unicode prefix"),
        ("%41" + ("A" * 42), False, "percent-encoded prefix"),
        (("A" * 42) + "é", False, "unicode suffix"),
        ("A" * 42 + "+", False, "+ character (standard base64 not base64url)"),
        ("A" * 42 + "/", False, "/ character (standard base64 not base64url)"),
        ("A" * 42 + "=", False, "= padding character"),
        ("A" * 42 + "$", False, "$ invalid character"),
        ("not a URL", False, "not a URL"),
        ("A" * 42 + " ", False, "space character"),
        ("A" * 42 + "\n", False, "newline character"),
    ]

    for val, expected, label in test_cases:
        if val is None or not isinstance(val, str):
            actual = False
        else:
            actual = bool(compiled_re.match(val))
        if actual != expected:
            failures.append(f"Token validation failed for '{label}': expected {expected}, got {actual}")

    def simulate_extract(pathname, search, hash_val):
        if search or hash_val:
            return None
        if not pathname or not pathname.startswith("/join/"):
            return None
        token = pathname[len("/join/") :]
        if not compiled_re.match(token):
            return None
        return token

    path_cases = [
        (f"/join/{token_valid}", "", "", token_valid, "Valid /join/<token> path"),
        (f"/join/{token_valid}", "?next=https://evil.example", "", None, "Rejects query string"),
        (f"/join/{token_valid}", "", "#fragment", None, "Rejects hash fragment"),
        (f"/join/{token_valid}/extra", "", "", None, "Rejects extra path segments"),
        (f"/other/{token_valid}", "", "", None, "Rejects wrong path prefix"),
        ("/join/", "", "", None, "Rejects bare /join/"),
    ]

    for pathname, search, hash_val, expected, label in path_cases:
        actual = simulate_extract(pathname, search, hash_val)
        if actual != expected:
            failures.append(f"Path extractor failed for '{label}': expected {expected}, got {actual}")

    if not failures:
        log_pass(
            f"All {len(test_cases) + len(path_cases)} token validator test vectors passed (matching Android InviteLinkParserTest)"
        )
    return failures


def main():
    parser = argparse.ArgumentParser(description="Test and validation script for NexaChat static site")
    parser.add_argument(
        "--url",
        help="Base URL to verify live HTTP serving of assetlinks (e.g., https://nexachat-site.vercel.app)",
    )
    parser.add_argument(
        "--self-test",
        action="store_true",
        help="Run deterministic regression tests for site gate helpers only",
    )
    args = parser.parse_args()

    if args.self_test:
        print("=== Site check gate self-tests ===")
        failures = run_gate_self_tests()
        if failures:
            for fail in failures:
                log_fail(fail)
            sys.exit(1)
        print("ALL SELF-TESTS PASSED!")
        sys.exit(0)

    print("=== Running NexaChat Site & Digital Asset Links Checks ===")
    all_failures = []

    # 1. JSON parse
    vercel_data, asset_data, f1 = test_json_files()
    all_failures.extend(f1)

    # 2. Assetlinks structure & fingerprint format
    f2 = test_assetlinks_structure(asset_data)
    all_failures.extend(f2)

    # 3. Static & local serving criteria (status 200, Content-Type: application/json, no redirect, no Set-Cookie)
    f3 = test_assetlinks_serving_static_and_local(vercel_data)
    all_failures.extend(f3)

    # 4. Live URL check if requested
    if args.url:
        f4 = test_assetlinks_live_url(args.url)
        all_failures.extend(f4)

    # 5. Security headers and rewrites in vercel.json
    f5 = test_vercel_headers(vercel_data)
    all_failures.extend(f5)

    # 5a. Content-hashed Social asset tree, manifest and rewritten shell
    f_versioned = test_versioned_social_assets()
    all_failures.extend(f_versioned)

    f5b = test_vercel_ignore_command(vercel_data)
    all_failures.extend(f5b)

    f5c = test_ai_agent_policy_files(vercel_data)
    all_failures.extend(f5c)

    f_pages = test_site_pages_and_assets()
    all_failures.extend(f_pages)

    f_i18n = test_bilingual_user_visible_text()
    all_failures.extend(f_i18n)

    f_language_navigation = test_bilingual_language_navigation()
    all_failures.extend(f_language_navigation)

    f_privacy = test_privacy_policy_disclosures()
    all_failures.extend(f_privacy)

    f_deletion = test_account_deletion_page()
    all_failures.extend(f_deletion)

    f_deletion_web = test_delete_account_web_deployment_contract()
    all_failures.extend(f_deletion_web)

    f_download = test_download_page()
    all_failures.extend(f_download)

    f_ld = test_index_inline_json_ld()
    all_failures.extend(f_ld)

    f_contrast = test_dark_theme_contrast_tokens()
    all_failures.extend(f_contrast)

    f_hreflang = test_no_contradictory_hreflang()
    all_failures.extend(f_hreflang)

    f_terms = test_terms_sign_out_copy()
    all_failures.extend(f_terms)

    f_links = test_internal_static_links()
    all_failures.extend(f_links)

    # 6. External URLs
    f6 = test_no_external_urls()
    all_failures.extend(f6)

    # 7. Inline scripts/styles
    f7 = test_no_inline_scripts_and_styles()
    all_failures.extend(f7)

    f7b = test_pwa_capability_meta_pair()
    all_failures.extend(f7b)

    # 8. Token validator
    f8 = test_token_validator()
    all_failures.extend(f8)

    print("\n=== Summary ===")
    if all_failures:
        print(f"FAILED with {len(all_failures)} failure(s):")
        for fail in all_failures:
            log_fail(fail)
        sys.exit(1)
    else:
        print("ALL CHECKS PASSED!")
        sys.exit(0)


if __name__ == "__main__":
    main()

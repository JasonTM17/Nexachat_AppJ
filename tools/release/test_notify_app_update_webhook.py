#!/usr/bin/env python3
"""Unit tests for notify_app_update_webhook.py."""

import hashlib
import hmac
import io
import json
import sys
import tempfile
import unittest
import urllib.error
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import notify_app_update_webhook as webhook


class _FakeResponse:
    def __init__(self, status: int, body: str):
        self.status = status
        self._body = body.encode("utf-8")

    def read(self) -> bytes:
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc, tb):
        return False


class NotifyAppUpdateWebhookTest(unittest.TestCase):
    def test_parse_version_valid_and_invalid(self):
        self.assertEqual((1_002_107, "1.2.107"), webhook.parse_version("v1.2.107"))
        self.assertEqual((2_000_003, "2.0.3"), webhook.parse_version("2.0.3"))
        for bad in ("", "v1.2", "1.1000.0", "0.0.0", "v1.2.3-beta"):
            with self.assertRaises(ValueError):
                webhook.parse_version(bad)

    def test_read_sha256_extracts_lowercase_digest(self):
        digest = "A" * 64
        with tempfile.TemporaryDirectory() as tmp:
            sha_path = Path(tmp) / "app.apk.sha256"
            sha_path.write_text(f"{digest}  nexachat-v1.2.107.apk\n", encoding="utf-8")
            self.assertEqual("a" * 64, webhook.read_sha256(sha_path))

    def test_extract_release_summary_prefers_vietnamese_section(self):
        notes = """# NexaChat v1.2.107

## Tiếng Việt

- **Thanh công cụ**: luôn hiện nút `video`.
- Tự động phát video khi mở bài viết.

## English

- **Toolbar**: always show video button.
"""
        with tempfile.TemporaryDirectory() as tmp:
            notes_path = Path(tmp) / "v1.2.107.md"
            notes_path.write_text(notes, encoding="utf-8")
            summary = webhook.extract_release_summary(notes_path)
            self.assertIn("Thanh công cụ: luôn hiện nút video.", summary)
            self.assertIn("Tự động phát video khi mở bài viết.", summary)
            self.assertNotIn("Toolbar", summary)

    def test_sign_payload_matches_hmac_sha256(self):
        body = b'{"latestVersionCode":1002107}'
        expected = "sha256=" + hmac.new(
            b"super-secret", b"1700000000." + body, hashlib.sha256
        ).hexdigest()
        self.assertEqual(expected, webhook.sign_payload("super-secret", "1700000000", body))

    def test_send_webhook_retries_on_503_then_succeeds(self):
        calls = []

        def fake_opener(req, timeout=20):
            calls.append((req.full_url, req.get_header("X-nexachat-timestamp"), req.get_header("X-nexachat-signature"), json.loads(req.data.decode("utf-8"))))
            if len(calls) == 1:
                raise urllib.error.HTTPError(req.full_url, 503, "Service Unavailable", {}, io.BytesIO(b"busy"))
            return _FakeResponse(200, '{"accepted":true}')

        sleeps = []
        status, body = webhook.send_webhook(
            url="https://api.nexachat.io.vn/api/v1/internal/app-update/publish",
            secret="top-secret",
            payload={"latestVersionCode": 1002107},
            retries=3,
            opener=fake_opener,
            sleep_fn=sleeps.append,
            clock_fn=lambda: 1700000000,
        )
        self.assertEqual(200, status)
        self.assertIn("accepted", body)
        self.assertEqual(2, len(calls))
        self.assertEqual([1.0], sleeps)

    def test_send_webhook_returns_409_without_retrying(self):
        calls = 0

        def fake_opener(req, timeout=20):
            nonlocal calls
            calls += 1
            raise urllib.error.HTTPError(req.full_url, 409, "Conflict", {}, io.BytesIO(b'{"reason":"OLDER_VERSION"}'))

        status, body = webhook.send_webhook(
            url="https://api.nexachat.io.vn/api/v1/internal/app-update/publish",
            secret="top-secret",
            payload={"latestVersionCode": 1002107},
            opener=fake_opener,
        )
        self.assertEqual(409, status)
        self.assertEqual(1, calls)
        self.assertIn("OLDER_VERSION", body)

    def test_send_webhook_fails_immediately_on_401(self):
        calls = 0

        def fake_opener(req, timeout=20):
            nonlocal calls
            calls += 1
            raise urllib.error.HTTPError(req.full_url, 401, "Unauthorized", {}, io.BytesIO(b'{"error":"INVALID_SIGNATURE"}'))

        with self.assertRaises(RuntimeError):
            webhook.send_webhook(
                url="https://api.nexachat.io.vn/api/v1/internal/app-update/publish",
                secret="wrong-secret",
                payload={"latestVersionCode": 1002107},
                opener=fake_opener,
            )
        self.assertEqual(1, calls)


if __name__ == "__main__":
    unittest.main()

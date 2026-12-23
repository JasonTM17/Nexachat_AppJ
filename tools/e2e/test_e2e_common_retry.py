"""Offline checks for the shared client's transport retry policy."""

import http.client
import io
import ssl
import unittest
import urllib.error
import urllib.request
from unittest import mock

from tools.e2e import e2e_common
from tools.e2e.e2e_common import Client, E2EFailure, is_transport_error

BASE = "https://api.example.test"


class _FakeResponse:
    status = 200
    headers = {"Content-Type": "application/json"}

    def __init__(self, body: bytes = b'{"ok":true}'):
        self._body = body

    def read(self) -> bytes:
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


def _http_error(code: int = 404) -> urllib.error.HTTPError:
    return urllib.error.HTTPError(
        BASE + "/x", code, "not found", {"Content-Type": "application/json"}, io.BytesIO(b"{}")
    )


class TransportClassificationTest(unittest.TestCase):
    def test_connection_reset_wrapped_in_urlerror_is_transport(self) -> None:
        err = urllib.error.URLError(ConnectionResetError(10054, "forcibly closed"))
        self.assertTrue(is_transport_error(err))

    def test_tls_eof_is_transport(self) -> None:
        self.assertTrue(is_transport_error(ssl.SSLEOFError("TLS/SSL EOF")))

    def test_remote_disconnect_is_transport(self) -> None:
        self.assertTrue(is_transport_error(http.client.RemoteDisconnected()))

    def test_http_status_is_not_transport(self) -> None:
        self.assertFalse(is_transport_error(_http_error(503)))

    def test_non_transport_urlerror_is_not_retried(self) -> None:
        self.assertFalse(is_transport_error(urllib.error.URLError("unknown url type")))


class RetryPolicyTest(unittest.TestCase):
    def test_get_retries_a_transport_fault_then_succeeds(self) -> None:
        calls = {"n": 0}

        def fake_urlopen(request, timeout=None):
            calls["n"] += 1
            if calls["n"] < 3:
                raise urllib.error.URLError(ConnectionResetError(10054, "forcibly closed"))
            return _FakeResponse()

        with mock.patch.object(urllib.request, "urlopen", fake_urlopen), mock.patch("time.sleep"):
            response = Client(BASE).get("/feed/posts")
        self.assertEqual(200, response.status)
        self.assertEqual(3, calls["n"])

    def test_post_is_never_retried(self) -> None:
        calls = {"n": 0}

        def fake_urlopen(request, timeout=None):
            calls["n"] += 1
            raise urllib.error.URLError(ConnectionResetError(10054, "forcibly closed"))

        with mock.patch.object(urllib.request, "urlopen", fake_urlopen), mock.patch("time.sleep"):
            with self.assertRaises(E2EFailure):
                Client(BASE).post("/auth/register", body={"phone": "+84900000001"})
        self.assertEqual(1, calls["n"], "a dropped POST must not be replayed")

    def test_exhausted_retries_report_the_attempt_count(self) -> None:
        def fake_urlopen(request, timeout=None):
            raise urllib.error.URLError(ssl.SSLEOFError("TLS/SSL EOF"))

        with mock.patch.object(urllib.request, "urlopen", fake_urlopen), mock.patch("time.sleep"):
            with self.assertRaises(E2EFailure) as caught:
                Client(BASE).delete("/feed/posts/1")
        self.assertIn("after 3 attempts", str(caught.exception))

    def test_http_status_is_returned_not_retried(self) -> None:
        calls = {"n": 0}

        def fake_urlopen(request, timeout=None):
            calls["n"] += 1
            raise _http_error(401)

        with mock.patch.object(urllib.request, "urlopen", fake_urlopen), mock.patch("time.sleep"):
            response = Client(BASE).get("/users/me")
        self.assertEqual(401, response.status)
        self.assertEqual(1, calls["n"])

    def test_non_transport_urlerror_fails_immediately(self) -> None:
        calls = {"n": 0}

        def fake_urlopen(request, timeout=None):
            calls["n"] += 1
            raise urllib.error.URLError("unknown url type")

        with mock.patch.object(urllib.request, "urlopen", fake_urlopen), mock.patch("time.sleep"):
            with self.assertRaises(E2EFailure):
                Client(BASE).get("/x")
        self.assertEqual(1, calls["n"])
        self.assertTrue(e2e_common.TRANSPORT_RETRY_METHODS >= {"GET", "DELETE"})


if __name__ == "__main__":
    unittest.main()

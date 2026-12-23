"""Regression tests for final_live evidence gates."""

import contextlib
import io
import unittest

from tools.e2e.final import final_live


class _Response:
    def __init__(self, status, payload=None):
        self.status = status
        self._payload = payload or {}

    def json(self):
        return self._payload


class _Client:
    def __init__(self, status, payload=None):
        self._status = status
        self._payload = payload

    def get(self, *args, **kwargs):
        return _Response(self._status, self._payload)


class MetricValueTest(unittest.TestCase):
    def test_missing_metric_is_unknown_not_zero(self):
        value = final_live.metric_value(_Client(404), "token", "nexachat.retention.rows.deleted", "invites")
        self.assertIsNone(value)

    def test_count_measurement_is_read(self):
        payload = {"measurements": [{"statistic": "COUNT", "value": 3.0}]}
        value = final_live.metric_value(_Client(200, payload), "token", "m", "invites")
        self.assertEqual(value, 3)


class ResultsExitTest(unittest.TestCase):
    def _finish(self, results):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            return results.finish()

    def test_all_pass_exits_zero(self):
        results = final_live.Results()
        with contextlib.redirect_stdout(io.StringIO()):
            results.add("a", "PASS", "ok")
        self.assertEqual(self._finish(results), 0)

    def test_failure_exits_one(self):
        results = final_live.Results()
        with contextlib.redirect_stdout(io.StringIO()):
            results.add("a", "PASS", "ok")
            results.add("b", "FAIL", "bad")
        self.assertEqual(self._finish(results), 1)

    def test_only_not_run_exits_one(self):
        results = final_live.Results()
        with contextlib.redirect_stdout(io.StringIO()):
            results.add("a", "NOT_RUN", "skipped")
        self.assertEqual(self._finish(results), 1)

    def test_empty_run_exits_one(self):
        self.assertEqual(self._finish(final_live.Results()), 1)


if __name__ == "__main__":
    unittest.main()

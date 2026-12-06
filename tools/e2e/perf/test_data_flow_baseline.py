import unittest
from types import SimpleNamespace

from data_flow_baseline import drain, summary, validate_scope


class ScopeTest(unittest.TestCase):
    def test_requires_exact_unique_scope(self):
        validate_scope([{"conversationId": "a"}, {"conversationId": "b"}], {"a", "b"})
        for rows in ([], [{"conversationId": "a"}]*2,
                     [{"conversationId": "a"}, {"conversationId": "other"}]):
            with self.subTest(rows=rows), self.assertRaises(AssertionError):
                validate_scope(rows, {"a", "b"})

    def test_rejects_missing_fixture_message_even_when_http_success(self):
        delta = dict(conversationId="a", editedMessages=[], deletedMessageIds=[],
                     reactionUpdates=[], reactionsFullRefresh=False, newMessages=[],
                     maxSeq=1, hasMore=False)
        client = SimpleNamespace(post=lambda *args, **kwargs: SimpleNamespace(
            status=200, body=b"{}", json=lambda: {"serverTime": "now", "deltas": [delta]}))
        with self.assertRaisesRegex(AssertionError, "fixture message"):
            drain(client, "synthetic", {"a": {"cid": ("id", 1)}}, 1)

    def test_v2_rejects_silent_legacy_fallback(self):
        client = SimpleNamespace(post=lambda *args, **kwargs: SimpleNamespace(
            status=200, body=b"{}", json=lambda: {"serverTime": "now", "deltas": []}))
        with self.assertRaisesRegex(AssertionError, "negotiation"):
            drain(client, "synthetic", {"a": {}}, 2)

    def test_v2_pagination_and_warm_empty(self):
        def response(*args, **kwargs):
            wm = kwargs["body"]["watermarks"][0]
            c = wm["changeCursor"]
            rows = [{"id": f"id{c+1}", "clientMessageId": f"cid{c+1}", "conversationId": "a",
                     "seq": c+1, "changeVersion": c+1, "generation": 1}] if c < 2 else []
            next_cursor = min(c+1, 2)
            d = dict(conversationId="a", editedMessages=[], deletedMessageIds=[],
                     reactionUpdates=[], reactionsFullRefresh=False, newMessages=[],
                     changes=rows, changeCursor=next_cursor, changeUpperBound=2,
                     generation=1, reset=False, hasMore=next_cursor < 2,
                     changeHasMore=next_cursor < 2, maxSeq=2)
            return SimpleNamespace(status=200, body=b"{}", json=lambda: {
                "serverTime": "now", "syncVersion": 2, "deltas": [d]})
        client = SimpleNamespace(post=response)
        checkpoint, since, sample = drain(client, "synthetic", {
            "a": {"cid1": ("id1", 1), "cid2": ("id2", 2)}}, 2)
        self.assertEqual(sample["requests"], 2)
        self.assertEqual(checkpoint["a"]["changeCursor"], 2)
        _, _, sample = drain(client, "synthetic", {"a": {}}, 2, checkpoint, since)
        self.assertEqual(sample["requests"], 1)

    def test_too_few_samples_are_not_baseline(self):
        with self.assertRaises(AssertionError):
            summary([{"ms": 10, "bytes": 2, "requests": 1}])
        self.assertEqual(summary([{"ms": i, "bytes": 2, "requests": 1}
                                  for i in range(1, 31)])["p95_ms"], 29)


if __name__ == "__main__":
    unittest.main()

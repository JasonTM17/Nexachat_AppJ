import copy
import unittest
from types import SimpleNamespace

from tools.e2e.perf.data_flow_baseline import (
    drain, summary, validate_fixture_network, validate_scope,
)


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


class FixtureNetworkTest(unittest.TestCase):
    def setUp(self):
        self.app = {"Id": "app-id", "Name": "/owned-app", "State": {"Running": True},
                    "NetworkSettings": {"Ports": {"8080/tcp": None}, "Networks": {
                        "owned": {"IPAddress": "172.19.0.3", "NetworkID": "network-id"}}}}
        self.net = {"Id": "network-id", "Name": "owned", "Internal": True, "Driver": "bridge",
                    "Containers": {"app-id": {"Name": "owned-app", "IPv4Address": "172.19.0.3/16"},
                                   "db-id": {"Name": "owned-db", "IPv4Address": "172.19.0.2/16"}}}

    def resolve(self, app=None, net=None):
        return validate_fixture_network("owned", "owned-app", "owned-db",
                                        self.app if app is None else app,
                                        self.net if net is None else net)

    def test_resolves_owned_internal_bridge_without_publishing(self):
        self.assertEqual(self.resolve(), "http://172.19.0.3:8080")

    def test_rejects_external_or_extra_network_members(self):
        for changes in ({"Internal": False}, {"Driver": "host"}, {"Name": "foreign"},
                        {"Containers": {**self.net["Containers"], "extra": {"Name": "foreign"}}}):
            with self.subTest(changes=changes), self.assertRaises(AssertionError):
                self.resolve(net={**self.net, **changes})

    def test_rejects_published_port_and_second_network(self):
        app = copy.deepcopy(self.app)
        app["NetworkSettings"]["Ports"]["8080/tcp"] = [{"HostIp": "127.0.0.1", "HostPort": "18093"}]
        with self.assertRaisesRegex(AssertionError, "NETWORK_OR_PUBLISH"):
            self.resolve(app=app)
        app = copy.deepcopy(self.app)
        app["NetworkSettings"]["Networks"]["external"] = {"IPAddress": "10.1.0.4"}
        with self.assertRaisesRegex(AssertionError, "NETWORK_OR_PUBLISH"):
            self.resolve(app=app)

    def test_rejects_unowned_or_public_endpoint(self):
        for ip in ("172.19.0.4", "8.8.8.8", "127.0.0.1"):
            app = copy.deepcopy(self.app)
            app["NetworkSettings"]["Networks"]["owned"]["IPAddress"] = ip
            with self.subTest(ip=ip), self.assertRaises(AssertionError):
                self.resolve(app=app)


if __name__ == "__main__":
    unittest.main()

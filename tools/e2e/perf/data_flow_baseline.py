#!/usr/bin/env python3
"""Measure a frozen fixture's legacy and v2 sync, plus concurrent inbox reads.

Only run on the owned isolated GitHub-hosted runner. No production targets,
no user data, no AI/FTL calls. A successful run is a baseline, not a speedup.
"""
import concurrent.futures
import ipaddress
import json
import os
from pathlib import Path
import statistics
import subprocess
import sys
import time
import uuid


def require(ok, message):
    if not ok:
        raise AssertionError(message)


def validate_fixture_network(net, app, db, app_info, network_info):
    """Resolve only the owned internal bridge's API endpoint; no arbitrary URL."""
    require(network_info["Name"] == net and network_info["Internal"] is True
            and network_info["Driver"] == "bridge", "BLOCKED_NOT_INTERNAL_BRIDGE")
    require(app_info["Name"] == "/" + app and app_info["State"]["Running"] is True,
            "BLOCKED_NOT_RUNNING_FIXTURE")
    members = network_info["Containers"]
    require(len(members) == 2 and {m["Name"] for m in members.values()} == {app, db},
            "BLOCKED_UNEXPECTED_NETWORK_MEMBERS")
    settings = app_info["NetworkSettings"]
    require(set(settings["Networks"]) == {net}
            and settings["Networks"][net]["NetworkID"] == network_info["Id"]
            and not any((settings.get("Ports") or {}).values()),
            "BLOCKED_UNEXPECTED_APP_NETWORK_OR_PUBLISH")
    endpoint = settings["Networks"][net]["IPAddress"]
    ip = ipaddress.IPv4Address(endpoint)
    require(any(ip in ipaddress.IPv4Network(block) for block in
                ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")),
            "BLOCKED_NOT_PRIVATE_FIXTURE_IP")
    require(app_info["Id"] in members and members[app_info["Id"]]["Name"] == app
            and ipaddress.IPv4Interface(members[app_info["Id"]]["IPv4Address"]).ip == ip,
            "BLOCKED_ENDPOINT_MISMATCH")
    return f"http://{ip}:8080"


def owned_fixture_url():
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted",
            "BLOCKED_NOT_OWNED_RUNNER")
    run_id = os.environ["GITHUB_RUN_ID"]
    require(run_id.isascii() and run_id.isdigit(), "BLOCKED_INVALID_RUN_ID")
    net = f"nexa-data-{run_id}"
    app, db = os.environ["AUDIT_APP"], os.environ["AUDIT_DB"]
    require(app == f"{net}-app" and db == f"{net}-db", "BLOCKED_WRONG_CONTAINER")

    def inspect(*argv):
        # Never echo the full Docker inspect payload (contains fixture secrets).
        raw = subprocess.check_output(["docker", *argv], text=True, timeout=15)
        return json.loads(raw)[0]

    return validate_fixture_network(net, app, db, inspect("inspect", app),
                                    inspect("network", "inspect", net))


def validate_scope(deltas, requested):
    ids = [d["conversationId"] for d in deltas]
    require(len(ids) == len(set(ids)), "duplicate conversation delta")
    require(set(ids) == set(requested), "missing or unexpected conversation delta")


def drain(client, token, expected, version, initial=None, since=None):
    """Return durable checkpoints and total request latency for a static fixture."""
    pending = {key: {"conversationId": key, "lastSeq": 0,
                     **({"changeCursor": 0} if version == 2 else {})}
               for key in expected} if initial is None else {
                   key: dict(initial[key]) for key in expected}
    checkpoint = {}
    seen = {key: {} for key in expected}
    start = time.monotonic()
    latencies, sizes = [], []
    server_time = None
    while pending:
        require(len(latencies) < 20, "sync page bound exceeded")
        request = {"watermarks": list(pending.values()), "limitPerConv": 50,
                   "syncVersion": version}
        if since is not None:
            request["since"] = since
        t = time.monotonic()
        response = client.post("/api/v1/sync", token=token, body=request)
        latencies.append((time.monotonic() - t) * 1000)
        sizes.append(len(response.body))
        require(response.status == 200, f"sync HTTP {response.status}")
        body = response.json()
        require(body.get("syncVersion", 1) == version, "unexpected sync negotiation")
        server_time = body["serverTime"]
        require(bool(server_time), "missing serverTime")
        deltas = body["deltas"]
        validate_scope(deltas, pending)
        following = {}
        for d in deltas:
            key = d["conversationId"]
            prior = pending[key]
            wm = dict(prior)
            require(not d["editedMessages"] and not d["deletedMessageIds"]
                    and not d["reactionUpdates"] and not d["reactionsFullRefresh"]
                    and d.get("reactionCursor") is None,
                    "unexpected mutation/reaction in immutable fixture")
            rows = d["changes"] if version == 2 else d["newMessages"]
            require(len(rows) <= 50, "page exceeds requested limit")
            order = [m["changeVersion" if version == 2 else "seq"] for m in rows]
            require(order == sorted(set(order)), "unordered or duplicate row positions")
            if version == 2:
                require(d["reset"] is False and d["generation"] >= 1,
                        "unexpected reset or invalid generation")
                require(prior.get("generation", d["generation"]) == d["generation"],
                        "generation changed during static fixture")
                require(prior["changeCursor"] <= d["changeCursor"] <= d["changeUpperBound"],
                        "invalid change cursor")
                require(d["hasMore"] == d["changeHasMore"], "inconsistent continuation")
                require(all(prior["changeCursor"] < n <= d["changeCursor"] for n in order),
                        "row outside change cursor interval")
                require(all(m.get("generation") == d["generation"] for m in rows),
                        "row generation differs from fence")
                wm.update(changeCursor=d["changeCursor"], generation=d["generation"])
                require(not d["newMessages"], "legacy rows in v2 response")
                if not d["hasMore"]:
                    require(wm["changeCursor"] == d["changeUpperBound"], "undrained fence")
            else:
                require(all(prior["lastSeq"] < n for n in order), "row behind sequence")
            for m in rows:
                cid = m["clientMessageId"]
                require(m["conversationId"] == key and cid not in seen[key],
                        "duplicate or cross-conversation message")
                require(m["id"] and m["seq"] > 0, "invalid message identity")
                seen[key][cid] = (m["id"], m["seq"])
                wm["lastSeq"] = max(wm["lastSeq"], m["seq"])
            require(d["maxSeq"] >= wm["lastSeq"], "maxSeq behind message")
            if d["hasMore"]:
                require(wm != prior, "continuation without cursor progress")
                following[key] = wm
            checkpoint[key] = wm
        pending = following
    require(seen == expected, "fixture message missing, duplicated or changed")
    return checkpoint, server_time, {
        "ms": round(sum(latencies), 3), "wall_ms": round((time.monotonic()-start)*1000, 3),
        "requests": len(latencies), "bytes": sum(sizes)}


def summary(samples):
    from math import ceil
    values = sorted(s["ms"] for s in samples)
    require(len(values) >= 30, "not enough measured samples")
    return {"n": len(values), "p50_ms": round(statistics.median(values), 2),
            "p95_ms": round(values[ceil(.95*len(values))-1], 2),
            "mean_bytes": round(statistics.mean(s["bytes"] for s in samples), 2),
            "mean_requests": round(statistics.mean(s["requests"] for s in samples), 2)}


def main():
    require(os.environ.get("GITHUB_ACTIONS") == "true"
            and os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted",
            "BLOCKED_NOT_OWNED_RUNNER")
    import reconnect_workload as rw
    out = Path(os.environ["RUNNER_TEMP"]) / "nexa-data-flow"
    require((out / "identity.txt").is_file(), "BLOCKED_NO_SOURCE_IDENTITY")
    base = owned_fixture_url()
    app, db = os.environ["AUDIT_APP"], os.environ["AUDIT_DB"]
    # Host-to-owned-internal-bridge requests must never use an HTTP proxy.
    ip = base.removeprefix("http://").removesuffix(":8080")
    os.environ["NO_PROXY"] = os.environ["no_proxy"] = ip
    c = rw.Client(base, timeout=30)
    users = [rw.login_local(c, f"+8490000000{i}") for i in (1, 2, 3, 4)]
    tokens = [u["accessToken"] for u in users]
    fixture = {}
    pace = rw.WritePacer()
    for i in range(31):
        response = c.post("/api/v1/conversations/group", token=tokens[0],
                          body={"title": f"flow-{uuid.uuid4().hex[:12]}",
                                "memberIds": [u["user"]["id"] for u in users[1:3]]})
        require(response.status == 201, f"group fixture HTTP {response.status}")
        key = response.json()["id"]
        # Group creation writes one server-generated SYSTEM row. Read its
        # identity from history before any text sends; do not ignore extras.
        history = c.get(f"/api/v1/conversations/{key}/messages", token=tokens[0],
                        params={"limit": 50})
        require(history.status == 200, f"group history HTTP {history.status}")
        system = history.json()["items"]
        require(len(system) == 1 and system[0]["type"] == "SYSTEM"
                and system[0]["conversationId"] == key, "group creation system row missing")
        fixture[key] = {system[0]["clientMessageId"]: (system[0]["id"], system[0]["seq"])}
        for j in range(75 if i == 30 else 1):
            actor = 1 + ((i+j) % 2)
            cid, row = rw.send_text(c, tokens[actor], key, "synthetic flow fixture",
                                    pace, str(actor))
            fixture[key][cid] = (row["id"], row["seq"])
    require(len(fixture) == 31 and sum(map(len, fixture.values())) == 136,
            "fixture size mismatch")

    def sql(query):
        return subprocess.run(["docker", "exec", db, "psql", "-U", "nexachat",
                               "-d", "nexachat_l1", "-At", "-v", "ON_ERROR_STOP=1",
                               "-c", query], check=True, capture_output=True,
                              text=True, timeout=20).stdout.strip()

    def persist(rows):
        (out / "measurements.json").write_text(json.dumps(rows, indent=2)+"\n")

    # A fourth seeded user has no membership in any new group.
    for version in (1, 2):
        wm = [{"conversationId": key, "lastSeq": 0,
               **({"changeCursor": 0} if version == 2 else {})} for key in fixture]
        r = c.post("/api/v1/sync", token=tokens[3],
                   body={"watermarks": wm, "syncVersion": version})
        require(r.status == 200 and r.json()["deltas"] == [],
                "non-member returned data or wrong HTTP status")
    baselines = {}
    for version in (1, 2):
        checkpoints, since, _ = drain(c, tokens[0], fixture, version)
        baselines[version] = (checkpoints, since)
    baseline_inboxes = []
    for token in tokens[:3]:
        r = c.get("/api/v1/conversations", token=token, params={"limit": 50})
        require(r.status == 200, f"inbox baseline HTTP {r.status}")
        ids = [item["id"] for item in r.json()]
        require(len(ids) == len(set(ids)) and set(fixture).issubset(ids), "inbox fixture mismatch")
        baseline_inboxes.append(ids)

    def inbox(workers):
        def fetch(j):
            actor = j % 3
            start = time.monotonic()
            r = c.get("/api/v1/conversations", token=tokens[actor], params={"limit": 50})
            ms = (time.monotonic()-start)*1000
            require(r.status == 200, f"inbox HTTP {r.status}")
            require([x["id"] for x in r.json()] == baseline_inboxes[actor],
                    "inbox changed or missing/duplicate rows")
            return {"ms": ms, "bytes": len(r.body), "requests": 1}
        with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
            return list(pool.map(fetch, range(24)))

    rows = []
    for kind, version in (("cold", 1), ("cold", 2), ("warm", 1), ("warm", 2), ("inbox", None)):
        row = {"case": f"{kind}-v{version}" if version else kind, "status": "RUNNING",
               "variants": {}}
        rows.append(row)
        persist(rows)
        variants = (1, 8, 30, 31) if kind == "cold" else (31,) if kind == "warm" else (1, 8, 24)
        for n in variants:
            def measure():
                if kind == "inbox":
                    return inbox(n)
                scope = dict(list(fixture.items())[:n])
                initial, since = baselines[version] if kind == "warm" else (None, None)
                if kind == "warm":
                    scope = {key: {} for key in scope}
                _, _, sample = drain(c, tokens[0], scope, version, initial, since)
                return [sample]
            for _ in range(3):
                measure()
            sql("SELECT pg_stat_statements_reset()")
            samples = []
            for _ in range(30 if kind != "inbox" else 5):
                samples.extend(measure())
                time.sleep(.2 if kind != "inbox" else 1)
            measurements = summary(samples)
            measurements["sql"] = json.loads(sql(
                "SELECT COALESCE(json_agg(s),'[]') FROM (SELECT query,calls,"
                "round(total_exec_time::numeric,2) AS total_exec_ms,rows "
                "FROM pg_stat_statements WHERE query NOT LIKE '%pg_stat_statements%' "
                "ORDER BY total_exec_time DESC LIMIT 15) s"))
            row["variants"][str(n)] = measurements
            print(f"{row['case']} size={n} n={measurements['n']} "
                  f"p95_ms={measurements['p95_ms']} bytes={measurements['mean_bytes']}", flush=True)
            persist(rows)
        runtime = rw.inspect_runtime(app, rw.render_java_opts(rw.ROOT/"render.yaml"))
        require(runtime["running"] and not runtime["oom_killed"]
                and runtime["restart_count"] == 0 and runtime["java_opts_match_render_yaml"],
                "runtime changed, restarted or OOM")
        row["status"] = "SCOPED_BASELINE_COMPLETE"
        persist(rows)
    print("DATA_FLOW_BASELINE_COMPLETE: five scoped rows; no UI acceptance or speedup claimed")


if __name__ == "__main__":
    if sys.argv[1:] == ["--fixture-url"]:
        print(owned_fixture_url())
    else:
        require(not sys.argv[1:], "unexpected arguments")
        main()

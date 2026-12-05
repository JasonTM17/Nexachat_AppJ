#!/usr/bin/env python3
"""Isolated E20 repeated workload; records measurements, not production claims."""
import argparse
import concurrent.futures as cf
import json
import math
import os
import pathlib
import subprocess
import threading
import time
import uuid
import xml.etree.ElementTree as ET

NAMES = [
    "Cold sync: conversation fanout", "Warm sync: empty delta",
    "Offline gap: page size", "Inbox: page size and payload",
    "Inbox: cursor traversal", "History: page size",
    "Search: rare versus common matches", "Inbox: concurrency saturation",
    "Send: sequential retry dedup", "Send: simultaneous retry dedup",
    "STOMP: connect and acknowledged send", "Upload: impact on message send",
    "Legacy cursor compatibility", "Membership cursor isolation",
    "Concurrent sync lock order", "Mutation paging without lost changes",
    "Reaction delta idempotency", "STOMP revocation races",
    "Message rate-limit enforcement", "Inbox admission scope",
]
GUARDS = ["SyncCursorCompatibilityIT", "SyncMembershipCursorIT", "SyncLockOrderIT",
          "SyncMutationPagingIT", "ReactionDeltaIdempotencyIT", "StompRevocationRaceTest",
          "MessageRateLimitFlowIT", "InboxAdmissionScopeIT"]

def name(i): return NAMES[i-1]

def save(path, data):
    path = pathlib.Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(data, indent=2) + "\n")
    temp.replace(path)

def check(ok, msg):
    if not ok: raise AssertionError(msg)

def quantile(xs, p):
    return round(sorted(xs)[max(0, math.ceil(len(xs)*p)-1)], 2) if xs else None

def summarize(samples):
    result = {}
    for variant in sorted({s["variant"] for s in samples}):
        subset = [s for s in samples if s["variant"] == variant]
        vals = [s["ms"] for s in subset]
        result[variant] = {"n": len(vals), "p50_ms": quantile(vals,.5), "p95_ms": quantile(vals,.95),
                           "mean_bytes": round(sum(s["bytes"] for s in subset if "bytes" in s) /
                             max(1,sum("bytes" in s for s in subset)), 2) if any("bytes" in s for s in subset) else None}
    return result

def outcomes(row):
    row["metrics"] = summarize(row["samples"])
    return row

def runtime(args):
    import reconnect_workload as rw
    from e2e_common import direct_conversation
    out = pathlib.Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    c = rw.Client("http://127.0.0.1:18093", timeout=30)
    tokens = []
    login_at = 0
    pace = rw.WritePacer()
    db, app = args.db, args.app
    source = os.environ.get("GITHUB_SHA", "local")
    def logins():
        nonlocal login_at, tokens
        if not tokens or time.monotonic()-login_at > 240:
            users = [rw.login_local(c, f"+8490000000{i}") for i in (1,2,3)]
            tokens[:] = [u["accessToken"] for u in users]
            login_at = time.monotonic()
            return users
        return None
    def sql(q):
        return subprocess.run(["docker","exec",db,"psql","-U","nexachat","-d","nexachat_l1",
                               "-At","-v","ON_ERROR_STOP=1","-c",q],
                              capture_output=True,text=True,check=True,timeout=15).stdout.strip()
    def mem():
        return int(subprocess.check_output(["docker","exec",app,"cat","/sys/fs/cgroup/memory.current"], timeout=10))/1048576
    def state():
        return rw.inspect_runtime(app,rw.render_java_opts(rw.ROOT/"render.yaml"))
    def ident(row):
        return str(row["id"])
    def wm(ids):
        return {x: {"conversationId":x,"lastSeq":0} for x in ids}
    def add(row, variant, ms, **extra):
        row["samples"].append({"variant":str(variant),"ms":round(ms,2),**extra})
    def get(row, variant, path, params=None, token=None):
        t=time.perf_counter()
        r=c.get(path,token=token or tokens[0],params=params)
        add(row,variant,(time.perf_counter()-t)*1000,bytes=len(r.body),http=r.status)
        check(r.status==200,f"GET {path} HTTP {r.status}")
        return r
    def sync(row, variant, cursors, since, limit=50):
        times=[]
        old=rw.SYNC_LIMIT
        rw.SYNC_LIMIT=limit
        try:
            latest, ts, messages, pages=rw.call_sync(c,tokens[0],cursors,since,times)
        finally:
            rw.SYNC_LIMIT=old
        add(row,variant,sum(times),pages=pages,http_requests=len(times))
        check(len({ident(m) for m in messages})==len(messages),"duplicate sync rows")
        return latest,ts,messages,pages
    check(state()["java_opts_match_render_yaml"],"JAVA_OPTS mismatch")
    users=logins()
    groups=[]
    expected={}
    prefix="e20-"+uuid.uuid4().hex[:8]
    for i in range(31):
        r=c.post("/api/v1/conversations/group",token=tokens[0],
                 body={"title":f"{prefix}-{i:02}","memberIds":[u["user"]["id"] for u in users[1:]]})
        check(r.status==201,f"group fixture HTTP {r.status}")
        gid=ident(r.json())
        groups.append(gid)
        expected[gid]=set()
        for j in range(75 if i==30 else 1):
            actor=1+(j+i)%2
            content=f"e20fixture common {prefix} {j}" + (" kestrel" if j%10==0 else "")
            cid,_=rw.send_text(c,tokens[actor],gid,content,pace,str(actor))
            expected[gid].add(cid)
    scratch=ident(direct_conversation(c,tokens[0],"+84900000002")[1])
    big=groups[-1]
    path=f"/api/v1/conversations/{big}/messages"
    known={cid for ids in expected.values() for cid in ids}
    def fixture_ids(messages):
        return {m.get("clientMessageId") for m in messages} & known
    warm, since, msgs, _=rw.call_sync(c,tokens[0],wm(groups),None,[])
    check(fixture_ids(msgs)==known,"initial fixture sync lost messages")
    baseline=c.get("/api/v1/conversations",token=tokens[0])
    check(baseline.status==200,"baseline inbox HTTP failure")
    inbox_ids=[ident(x) for x in baseline.json()]
    check(set(groups).issubset(inbox_ids),"fixture inbox membership missing")
    history=c.get(path,token=tokens[0],params={"limit":100})
    check(history.status==200,"baseline history HTTP failure")
    history_ids=[ident(x) for x in history.json()["items"]]
    check(expected[big].issubset(fixture_ids(history.json()["items"])),"fixture history incomplete")
    save(out/"fixture.json",{"groups":len(groups),"text_messages":len(known),"inbox_count":len(inbox_ids),
                             "history_count":len(history_ids),"source_sha":source})
    def e01(i,row):
        n=(1,8,30)[i%3]; ids=groups[:n]
        _,_,m,_=sync(row,f"groups-{n}",wm(ids),None)
        check(fixture_ids(m)==set.union(*(expected[x] for x in ids)),"fanout lost fixture messages")
    def e02(i,row):
        _,_,m,_=sync(row,"warm-31",warm,since)
        check(not m,"unchanged fixture produced new messages")
    def e03(i,row):
        limit=(10,25,50)[i%3]
        _,_,m,pages=sync(row,f"limit-{limit}",wm([big]),None,limit)
        check(fixture_ids(m)==expected[big] and pages>=2,"gap paging incomplete")
    def e04(i,row):
        limit=(10,25,50)[i%3]
        r=get(row,f"limit-{limit}","/api/v1/conversations",{"limit":limit})
        check([ident(x) for x in r.json()]==inbox_ids[:limit],"inbox prefix mismatch")
    def e05(i,row):
        cursor=None; seen=[]; cursors=set(); start=time.perf_counter(); total=0
        for _ in range(20):
            p={"limit":10}
            if cursor: p["cursor"]=cursor
            r=get(row,"page-10","/api/v1/conversations",p)
            seen.extend(ident(x) for x in r.json()); total+=len(r.body)
            cursor=next((v for k,v in r.headers.items() if k.lower()=="x-next-cursor"),None)
            if not cursor: break
            check(cursor not in cursors,"repeated inbox cursor")
            cursors.add(cursor)
        check(not cursor and seen==inbox_ids,"inbox traversal missing, duplicate or unordered rows")
        add(row,"full-traversal",(time.perf_counter()-start)*1000,bytes=total)
    def e06(i,row):
        limit=(10,25,50)[i%3]
        r=get(row,f"limit-{limit}",path,{"limit":limit})
        check([ident(x) for x in r.json()["items"]]==history_ids[:limit],"history prefix mismatch")
    def e07(i,row):
        q=("kestrel","e20fixture")[i%2]
        r=get(row,q,path+"/search",{"q":q,"limit":50})
        hits=r.json()["items"]
        expected_n=8 if q=="kestrel" else 50
        check(len(hits)==expected_n and all(q in (x.get("content") or "").lower() for x in hits),
              "search result count or predicate mismatch")
    def e08(i,row):
        n=(1,8,24)[i%3]
        def request(j):
            start=time.perf_counter()
            r=c.get("/api/v1/conversations",token=tokens[j%3],params={"limit":50})
            return {"ms":(time.perf_counter()-start)*1000,"http":r.status,"bytes":len(r.body),
                    "valid":r.status==200 and isinstance(r.json(),list) and set(groups).issubset(
                        {ident(x) for x in r.json()})}
        with cf.ThreadPoolExecutor(max_workers=n) as pool: results=list(pool.map(request,range(24)))
        for x in results: add(row,f"workers-{n}",**x)
        check(all(x["valid"] for x in results),"inbox burst failure")
    def send(cid, actor=1):
        t=time.perf_counter()
        r=c.post(f"/api/v1/conversations/{scratch}/messages",token=tokens[actor],
                 body={"clientMessageId":cid,"type":"TEXT","content":f"{prefix} retry {cid}","attachmentIds":[]})
        check(r.status in (200,201),f"send HTTP {r.status}")
        j=r.json()
        check(j.get("clientMessageId")==cid,"send key changed")
        return (r.status,ident(j),j["seq"],(time.perf_counter()-t)*1000)
    def exactly(cid):
        check(rw.db_counts(db,"nexachat_l1",{cid})=={cid:1},"DB exactly-once violated")
    def e09(i,row):
        cid=str(uuid.uuid4())
        a,b=send(cid),send(cid)
        add(row,"create",a[3],http=a[0]); add(row,"retry",b[3],http=b[0])
        check(a[0]==201 and b[0]==200 and a[1:3]==b[1:3],"sequential retry contract")
        exactly(cid)
    def e10(i,row):
        cid=str(uuid.uuid4()); barrier=threading.Barrier(4)
        def task(_): barrier.wait(timeout=10); return send(cid)
        with cf.ThreadPoolExecutor(max_workers=4) as pool: a=list(pool.map(task,range(4)))
        for x in a: add(row,"simultaneous-4",x[3],http=x[0])
        check(sorted(x[0] for x in a)==[200,200,200,201] and len({x[1:3] for x in a})==1,
              "concurrent retry contract")
        exactly(cid)
    def e11(i,row):
        t=time.perf_counter(); reader=rw.FrameReader("ws://127.0.0.1:18093/ws",tokens[0])
        try:
            add(row,"connect",(time.perf_counter()-t)*1000)
            reader.subscribe(f"/topic/conversations.{scratch}")
            cid=str(uuid.uuid4()); t=time.perf_counter()
            rw.stomp_send(reader,scratch,cid,f"{prefix} WS {cid}",timeout=15)
            add(row,"send-to-ack",(time.perf_counter()-t)*1000)
            exactly(cid)
        finally: reader.close()
    def e12(i,row):
        cid=str(uuid.uuid4())
        if i%2==0:
            a=send(cid); add(row,"send-alone",a[3],http=a[0])
        else:
            barrier=threading.Barrier(2)
            def s(): barrier.wait(timeout=10); return send(cid)
            def u(): barrier.wait(timeout=10); return rw.upload_png(c,tokens[2])
            with cf.ThreadPoolExecutor(max_workers=2) as pool:
                sf,uf=pool.submit(s),pool.submit(u); a,b=sf.result(),uf.result()
            add(row,"send-with-upload",a[3],http=a[0]); add(row,"local-upload",b[1],http=b[0])
            check(b[0] in (200,201),f"upload HTTP {b[0]}")
        exactly(cid)
    cases=[e01,e02,e03,e04,e05,e06,e07,e08,e09,e10,e11,e12]
    pacing=[.5,.5,.5,.5,.5,.5,1.3,1,3,4,5,4]
    for i,fn in enumerate(cases,1):
        row={"id":f"E{i:02}","name":name(i),"source_sha":source,"status":"RUNNING",
             "samples":[],"memory_mib":[],"errors":[],"rounds":0,"requested_seconds":args.seconds}
        dest=out/f"experiment-E{i:02}.json"
        started=time.monotonic()
        try:
            logins()
            started=time.monotonic()
            try: sql("SELECT pg_stat_statements_reset()"); row["sql_monitor"]="AVAILABLE"
            except Exception: row["sql_monitor"]="NOT_AVAILABLE"
            while time.monotonic()-started < args.seconds:
                try: fn(row["rounds"],row)
                except (Exception,SystemExit) as exc:
                    row["errors"].append(f"{type(exc).__name__}: {str(exc)[:250]}")
                    if len(row["errors"])>=3: break
                row["rounds"]+=1
                if not row["memory_mib"] or time.monotonic()-last_sample>=15:
                    row["memory_mib"].append(round(mem(),2)); last_sample=time.monotonic()
                    save(dest,outcomes(row))
                time.sleep(min(pacing[i-1],max(0,args.seconds-(time.monotonic()-started))))
            elapsed=time.monotonic()-started
            row["elapsed_seconds"]=round(elapsed,2)
            row["runtime_after"]=state()
            row["peak_sampled_mib"]=max(row["memory_mib"],default=None)
            if row["sql_monitor"]=="AVAILABLE":
                try:
                    row["top_sql"]=json.loads(sql("SELECT COALESCE(json_agg(s),'[]') FROM (SELECT query,calls,round(total_exec_time::numeric,2) AS total_exec_ms,rows,shared_blks_read FROM pg_stat_statements WHERE query NOT LIKE '%pg_stat_statements%' ORDER BY total_exec_time DESC LIMIT 20) s"))
                except Exception: row["sql_monitor"]="NOT_AVAILABLE"
            stable=row["runtime_after"]["running"] and not row["runtime_after"]["oom_killed"] and row["runtime_after"]["restart_count"]==0
            enough=elapsed>=args.seconds and row["rounds"]>=3 and bool(row["samples"])
            row["status"]="PASS" if not row["errors"] and stable and enough and row["peak_sampled_mib"] is not None and row["peak_sampled_mib"]<460 else "REVIEW_REQUIRED"
        except (Exception,SystemExit) as exc:
            row["status"]="NOT_PROVEN"; row["errors"].append(f"{type(exc).__name__}: {str(exc)[:250]}")
        finally:
            if "elapsed_seconds" not in row: row["elapsed_seconds"]=round(time.monotonic()-started,2)
            save(dest,outcomes(row))
            print(f"{row['id']} {row['status']} rounds={row['rounds']} duration={row['elapsed_seconds']} metrics={row['metrics']}",flush=True)
    excerpt=rw.filtered_log_excerpt(app,out/"guardrail-log.txt")
    hiccups=[x for x in excerpt if "HikariPool" in x or "Connection is not available" in x or "OutOfMemory" in x or "OOMKilled" in x]
    save(out/"run-guardrail.json",{"status":"PASS" if not hiccups else "REVIEW_REQUIRED","matches":len(hiccups)})
    return 0 if not hiccups and all(json.loads((out/f"experiment-E{i:02}.json").read_text())["status"]=="PASS" for i in range(1,13)) else 1

def guard(args):
    i=args.index; cls=GUARDS[i-13]
    paths=list(pathlib.Path("server/target").glob(f"*/TEST-*{cls}.xml"))
    results=[]
    for p in paths:
        suite=ET.parse(p).getroot()
        if suite.tag!="testsuite": continue
        for tc in suite.findall("testcase"):
            results.append({"name":tc.get("name"),"class":tc.get("classname"),
                            "status":"FAIL" if tc.find("failure") is not None or tc.find("error") is not None else
                            "SKIP" if tc.find("skipped") is not None else "PASS"})
    good=args.exit==0 and results and all(t["status"]=="PASS" for t in results)
    row={"id":f"E{i:02}","name":name(i),"class":cls,"source_sha":os.environ.get("GITHUB_SHA"),
         "status":"PASS" if good else "REVIEW_REQUIRED" if results else "NOT_PROVEN","maven_exit":args.exit,"tests":results}
    save(pathlib.Path(args.out)/f"experiment-E{i:02}.json",row)
    return 0 if good else 1

def aggregate(args):
    root=pathlib.Path(args.out)
    rows=[]
    for i in range(1,21):
        paths=list(root.rglob(f"experiment-E{i:02}.json"))
        row={"id":f"E{i:02}","name":name(i),"status":"NOT_RUN"}
        if len(paths)==1:
            row=json.loads(paths[0].read_text())
            if row["status"]=="RUNNING": row["status"]="NOT_PROVEN"
            if row.get("source_sha")!=os.environ.get("GITHUB_SHA"): row["status"]="NOT_PROVEN"
        elif len(paths)>1: row["status"]="NOT_PROVEN"
        rows.append({k:v for k,v in row.items() if k not in ("samples","memory_mib","top_sql","tests")})
    g=list(root.rglob("run-guardrail.json"))
    runtime_ok=len(g)==1 and json.loads(g[0].read_text())["status"]=="PASS"
    result={"status":"PASS" if runtime_ok and all(x["status"]=="PASS" for x in rows) else "REVIEW_REQUIRED",
            "runtime_guardrail_proven":runtime_ok,"experiments":rows}
    dest=root/"summary.json"
    save(dest,result)
    lines=["# E20 "+result["status"],"| Experiment | Focus | Result | Rounds |","|---|---|---|---:|"]
    for r in rows: lines.append(f"| {r['id']} | {r['name']} | {r['status']} | {r.get('rounds','—')} |")
    lines+=["","PASS is a scoped oracle, not proof of optimality. No production or physical device execution."]
    (root/"summary.md").write_text("\n".join(lines)+"\n")
    if os.getenv("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"],"a") as f: f.write("\n".join(lines)+"\n")
    return 0 if result["status"]=="PASS" else 1

if __name__=="__main__":
    p=argparse.ArgumentParser(); p.add_argument("mode",choices=["runtime","guard","aggregate"])
    p.add_argument("--out",required=True); p.add_argument("--app"); p.add_argument("--db")
    p.add_argument("--seconds",type=int,default=630); p.add_argument("--index",type=int); p.add_argument("--exit",type=int)
    a=p.parse_args()
    raise SystemExit({"runtime":runtime,"guard":guard,"aggregate":aggregate}[a.mode](a))

"""One isolated emulator, exact sealed artifact, two raw recordings."""
import hashlib, json, os, pathlib, re, subprocess, sys, time
ROOT=pathlib.Path(os.environ.get("RUNNER_TEMP","/tmp"))
OUT=ROOT/"nexa-emulator003"
APKS=ROOT/"nexa-apks"
ORIGIN="7f3f2d6ca34e8c95f54084c7fe6d16a007a91a1a"
RUN="47372340410"
HASHES={"app.apk":"cd9aaeaad9c3bb64049c2d4b706d4f65e5b4259e6b3df6bef9a33b6b2c53b997","test.apk":"37c744913d590d6bc6e548890e32fb14dfa06715ee13a91923cd5885bbaee9a7"}
CLASS="com.nexachat.feature.profile.ProfilePrivacySwitchRestoreInstrumentedTest"
CASES=[("003_Issue_Frontend_ProfilePrivacy_ConsentRepository_readLongField_BEFORE_EMULATOR_DIAGNOSTIC","visualEvidence003BeforeLegacyReflection",2,7.0),("003_Solution_Frontend_ProfilePrivacy_ConsentRepository_readLongField_AFTER_EMULATOR_DIAGNOSTIC","visualEvidence003AfterAtomicLongReadAndToggle",3,11.0)]
def run(args, timeout=30, check=True):
    p=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=timeout)
    if check and p.returncode: raise RuntimeError(f"{args[0]} exited {p.returncode}: {p.stdout[-3000:]}")
    return p
def adb(*args,timeout=30,check=True):
    return run(["adb","-s","emulator-5554",*args],timeout=timeout,check=check)
def digest(p):
    with p.open("rb") as f: return hashlib.file_digest(f,"sha256").hexdigest()
def verify_apks():
    artifact=json.loads((APKS/"identity.json").read_text())
    assert (APKS/"commit.txt").read_text().strip()==ORIGIN
    assert artifact=={"commit":ORIGIN,"apk_sha256":HASHES}
    assert {n:digest(APKS/n) for n in HASHES}==HASHES
    old=run(["git","rev-parse",ORIGIN+":android"]).stdout.strip()
    new=run(["git","rev-parse","HEAD:android"]).stdout.strip()
    assert old==new
    return {"artifact_run":RUN,"artifact_id":15859639878,"apk_origin_commit":ORIGIN,"apk_sha256":HASHES,"android_tree":old,"execution_commit":os.environ["GITHUB_SHA"],"environment":"GitHub-hosted API 36 Android emulator (NOT physical)"}
def hold_intervals(log):
    active=None; records=[]
    for line in log.splitlines():
        x=re.search(r"^\s*(\d+\.\d+)\s+.*?NexaVisual003\s*:\s*HOLD_(START|END) (.*)$",line)
        if not x: continue
        ts,kind,label=float(x[1]),x[2],x[3].strip()
        if kind=="START":
            if active is not None: raise ValueError("overlapping hold")
            active=(ts,label)
        else:
            if active is None or active[1]!=label: raise ValueError("unmatched hold")
            records.append({"checkpoint":label,"seconds":round(ts-active[0],3),"start_epoch":active[0],"end_epoch":ts})
            active=None
    if active is not None: raise ValueError("unterminated hold")
    return records
def instrument_ok(p,method):
    log=p.stdout
    return p.returncode==0 and re.search(r"(?m)^INSTRUMENTATION_STATUS: class="+re.escape(CLASS)+r"\s*$",log) is not None and re.search(r"(?m)^INSTRUMENTATION_STATUS: test="+re.escape(method)+r"\s*$",log) is not None and len(re.findall(r"(?m)^INSTRUMENTATION_STATUS_CODE: 0\s*$",log))==1 and re.search(r"(?m)^OK \(1 test\)\s*$",log) is not None and re.search(r"(?m)^INSTRUMENTATION_CODE: -1\s*$",log) is not None and not re.search(r"(?m)^INSTRUMENTATION_STATUS_CODE: -[1234]\s*$|FAILURES!!!|INSTRUMENTATION_FAILED",log)
def record(name,method,count,minimum,component):
    remote="/sdcard/nexa-audit.mp4"
    video=OUT/(name+".mp4")
    # Clear only disposable emulator app data; reinstall remains unnecessary.
    adb("shell","am","force-stop","com.nexachat.debug")
    assert "Success" in adb("shell","pm","clear","com.nexachat.debug").stdout
    adb("logcat","-c")
    adb("shell","rm","-f",remote)
    with (OUT/(name+".recorder.log")).open("w") as fp:
        rec=subprocess.Popen(["adb","-s","emulator-5554","shell","screenrecord","--time-limit","150","--bit-rate","4000000",remote],stdout=fp,stderr=subprocess.STDOUT,text=True)
        p=None
        try:
            time.sleep(2)
            if rec.poll() is not None: raise RuntimeError("screenrecord stopped before action")
            p=adb("shell","am","instrument","-w","-r","-e","class",CLASS+"#"+method,component,timeout=100,check=False)
            (OUT/(name+".instrument.log")).write_text(p.stdout)
            time.sleep(2)
        finally:
            # Exactly one disposable emulator, one screenrecord process.
            try: adb("shell","pkill","-INT","-x","screenrecord",timeout=10,check=False)
            finally:
                try: rec.wait(timeout=12)
                except subprocess.TimeoutExpired:
                    rec.kill(); rec.wait(timeout=5)
            adb("pull",remote,str(video),timeout=45,check=False)
            adb("shell","rm","-f",remote,check=False)
            log=adb("logcat","-d","-v","epoch","-s","NexaVisual003:I","*:S",timeout=20,check=False).stdout
            (OUT/(name+".logcat")).write_text(log)
    holds=hold_intervals(log)
    raw_duration=run(["ffprobe","-v","error","-select_streams","v:0","-show_entries","stream=duration","-of","default=nw=1:nk=1",str(video)],timeout=20).stdout.strip()
    seconds=float(raw_duration)
    decode=run(["ffmpeg","-v","error","-xerror","-i",str(video),"-map","0:v:0","-f","null","-"],timeout=90,check=False)
    (OUT/(name+".decode.log")).write_text(decode.stdout)
    result={"case":name,"target":CLASS+"#"+method,"instrumentation_pass":p is not None and instrument_ok(p,method),"holds":holds,"expected_holds":count,"video_seconds":seconds,"minimum_video_seconds":minimum,"video_sha256":digest(video),"decode_pass":decode.returncode==0,"manual_review":"REQUIRED"}
    result["technical_pass"]=bool(result["instrumentation_pass"] and len(holds)==count and all(h["seconds"]>=3.5 for h in holds) and seconds>=max(minimum,sum(h["seconds"] for h in holds)) and result["decode_pass"])
    return result
def main():
    OUT.mkdir(parents=True,exist_ok=True)
    provenance=verify_apks()
    result={"provenance":provenance,"cases":[]}
    try:
        assert adb("shell","getprop","ro.build.version.sdk").stdout.strip()=="36"
        for prop in ("ro.product.model","ro.build.fingerprint","ro.kernel.qemu"):
            result[prop]=adb("shell","getprop",prop).stdout.strip()
        assert result["ro.kernel.qemu"]=="1" or adb("shell","getprop","ro.boot.qemu").stdout.strip()=="1"
        for n in HASHES:
            assert "Success" in adb("install","-r","-t",str(APKS/n),timeout=80).stdout
        components=re.findall(r"(?m)^instrumentation:([^\s]+/androidx\.test\.runner\.AndroidJUnitRunner) \(target=com\.nexachat\.debug\)\s*$",adb("shell","pm","list","instrumentation").stdout)
        assert len(components)==1,components
        for case in CASES:
            try: result["cases"].append(record(*case,components[0]))
            except Exception as e: result["cases"].append({"case":case[0],"technical_pass":False,"error":str(e),"manual_review":"REQUIRED"})
    finally:
        (OUT/"proof.json").write_text(json.dumps(result,indent=2)+"\n")
    return 0 if len(result["cases"])==2 and all(c["technical_pass"] for c in result["cases"]) else 1
if __name__=="__main__": sys.exit(main())

#!/usr/bin/env python3
"""One uncut real Android recording per stage; isolated seeded fixture only."""
import hashlib, json, os, pathlib, subprocess, sys, time, traceback, urllib.request, urllib.error
from adb_ui import Device
from fixture013_record import ScreenRecording, Pacer
from fixture013_semantics import password_input_entered
import patch_window as patch

SERIAL='emulator-5554'
PKG='com.nexachat.debug'
STAGE=sys.argv[1]
assert STAGE in ('before','after')
OUT=pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture013'/'group-minimum'
APK=pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture-apk'/'app.apk'
OUT.mkdir(parents=True,exist_ok=False)
IDENTITY=json.loads((APK.parent/'identity.json').read_text())
AN='11111111-1111-4111-8111-111111111111'
BINH='22222222-2222-4222-8222-222222222222'
CHI='33333333-3333-4333-8333-333333333333'
TITLE='AuditGroupMin'
def adb(*args,timeout=30):
    return subprocess.check_output(['adb','-s',SERIAL,*args],timeout=timeout,text=True).strip()
assert adb('emu','avd','name').splitlines()[0]=='nexachat-audit'
assert adb('shell','getprop','ro.build.version.sdk')=='36'
assert 'Success' in adb('install','-r','-g',str(APK),timeout=180)
assert adb('shell','pm','clear',PKG)=='Success'
adb('shell','pm','grant',PKG,'android.permission.POST_NOTIFICATIONS')
ui=Device(SERIAL)
last_nodes=[]
rec=ScreenRecording(OUT/(STAGE+'.mp4'))
manifest=dict(stage=STAGE,run_id=os.environ['GITHUB_RUN_ID'],workflow_commit=os.environ['GITHUB_SHA'],source_identity=IDENTITY,environment='isolated fixture API36 emulator',status='HOLD',checkpoints=[],segments=[],api_checks=[])
def save():
    (OUT/'manifest.json').write_text(json.dumps(manifest,indent=2))
def nodes(): return patch.ui_nodes(ui,timeout=8)
def byid(ns,key): return patch.node_by_id(ns,key)
def named(ns,*names):
    return next((n for n in ns if n.text.strip() in names or n.attrs.get('content-desc','').strip() in names),None)
def enabled(ns):
    n=byid(ns,'createButton')
    return n is not None and n.attrs.get('enabled')=='true'
def checked(ns,name):
    return any(n.attrs.get('checked')=='true' and (name in n.text or name in n.attrs.get('content-desc','')) for n in ns)
def form(ns): return byid(ns,'groupNameInput') is not None and byid(ns,'createButton') is not None
def input_is(ns,value):
    n=byid(ns,'groupNameInput');return n is not None and n.text==value
def keyboard_hidden(): return 'mInputShown=true' not in adb('shell','dumpsys','input_method',timeout=10)
def roster(title):
    assert title.isalnum()
    root=pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture013-private'
    project='nexa_fixture_'+os.environ['GITHUB_RUN_ID']+'_'+os.environ['GITHUB_RUN_ATTEMPT']
    query="SELECT coalesce(string_agg(m.user_id::text, ',' ORDER BY m.user_id),'') FROM conversations c JOIN conversation_members m ON m.conversation_id=c.id WHERE c.title='"+title+"' AND c.created_by='"+AN+"'"
    val=subprocess.check_output(['docker','compose','--project-name',project,'--project-directory',os.environ['GITHUB_WORKSPACE'],'--env-file',str(root/'fixture.env'),'-f',str(root/'compose.yml'),'exec','-T','db','psql','-At','-U','nexachat','-d','nexachat','-c',query],timeout=15,text=True).strip()
    return val.split(',') if val else []
def checkpoint(name,predicate,timeout=18):
    # Exactly one hierarchy sample to detect visible state; hold starts ONLY after
    # detection. The original recorded frames AND screenshot at end of hold are
    # independently checked; no added frames/slowed playback. Avoid duplicate dumps
    # so the ENTIRE journey fits Android's raw 180-second recording limit.
    global last_nodes
    started=time.monotonic()
    deadline=started+timeout
    while True:
        rec.ensure_live()
        last_nodes=nodes()
        if predicate(last_nodes):break
        if time.monotonic()>=deadline:raise RuntimeError('not observed: '+name)
        time.sleep(.25)
    observed=time.monotonic()
    time.sleep(3.5)
    held=time.monotonic()-observed
    rec.ensure_live()
    fg=rec.foreground()
    assert fg==PKG,fg
    ui.screenshot(str(OUT/(name+'.png')))
    e=dict(kind='semantic:'+name,command_success=True,start_s=round(started-pacer.start,3),completion_s=round(observed-pacer.start,3),held_s=round(held,3),checkpoint_s=round(time.monotonic()-pacer.start,3),foreground_package=fg)
    pacer.events.append(e);manifest['checkpoints']=pacer.events;save()
    print('OBSERVED',name, 'held',round(held,3),flush=True)
def tap_id(key):
    n=byid(last_nodes,key)
    assert n is not None,key
    ui.tap_node(n)
def login_entry(key,value,label):
    tap_id(key)
    checkpoint(label+'-focus',lambda ns:(n:=byid(ns,key)) is not None and n.attrs.get('focused')=='true')
    n=byid(last_nodes,key)
    if n.text and n.text not in ('Phone number','Số điện thoại','Password','Mật khẩu'):
        ui.move_end();ui.delete_chars(len(n.text))
    ui.type_text(value)
    checkpoint(label+'-entered',lambda ns:(n:=byid(ns,key)) is not None and (n.text==value if key=='phoneInput' else password_input_entered(n,value)))
    ui.key('KEYCODE_BACK')
    checkpoint(label+'-keyboard-dismissed',lambda ns:byid(ns,key) is not None and keyboard_hidden())
def rest(path,payload,token=None):
    h={'Content-Type':'application/json','Accept':'application/json'}
    if token:h['Authorization']='Bearer '+token
    req=urllib.request.Request('http://127.0.0.1:8080/api/v1'+path,data=json.dumps(payload).encode(),headers=h,method='POST')
    try:
        with urllib.request.urlopen(req,timeout=20) as resp:
            return resp.status,json.loads(resp.read())
    except urllib.error.HTTPError as e:
        try:return e.code,json.loads(e.read())
        except ValueError:return e.code,{}
def api_verify():
    status,data=rest('/auth/login',{'phone':'+84900000001','password':'password123'})
    assert status==200 and data['user']['id']==AN
    token=data['accessToken']
    for label,ids,expected in [
      ('One', [BINH], 'created' if STAGE=='before' else 'rejected'),
      ('Duplicate',[BINH,BINH],'created' if STAGE=='before' else 'rejected'),
      ('Creator',[AN,BINH],'created' if STAGE=='before' else 'rejected'),
      ('None', [], 'rejected'),
      ('Valid',[BINH,CHI],'created')]:
        title='AuditApi'+label
        assert roster(title)==[]
        code,body=rest('/conversations/group',{'title':title,'memberIds':ids},token)
        actual=roster(title)
        manifest['api_checks'].append(dict(label=label,http_status=code,expected=expected,roster=actual,typed_error=body.get('code') or (body.get('error') or {}).get('code') if isinstance(body.get('error'),dict) else body.get('code')))
        save()
        if expected=='created':
            assert 200<=code<300 and actual==([AN,BINH,CHI] if label=='Valid' else [AN,BINH]),(label,code,actual)
        else: assert code==400 and not actual,(label,code,actual)
    manifest['rest_identity']=AN
try:
    assert roster(TITLE)==[]
    rec.start()
    pacer=Pacer(rec.ensure_live,rec.foreground)
    adb('shell','am','start','-n',PKG+'/com.nexachat.MainActivity')
    checkpoint('01-login-form',patch.login_form_visible,30)
    login_entry('phoneInput','+84900000001','02-phone')
    login_entry('passwordInput','password123','03-password')
    tap_id('primaryAction')
    def inbox(ns):
        done=byid(ns,'streakMilestoneDone')
        if done is not None:
            time.sleep(3.5);ui.tap_node(done);return False
        return patch.inbox_visible(ns) and byid(ns,'moreButton') is not None
    checkpoint('04-authenticated-inbox',inbox,55)
    tap_id('moreButton')
    checkpoint('05-inbox-menu',lambda ns:named(ns,'New group','Nhóm mới') is not None)
    ui.tap_node(named(last_nodes,'New group','Nhóm mới'))
    checkpoint('06-create-group-form',lambda ns:form(ns) and named(ns,'Binh') is not None,25)
    tap_id('groupNameInput')
    checkpoint('07-name-focus',lambda ns:(n:=byid(ns,'groupNameInput')) is not None and n.attrs.get('focused')=='true')
    ui.type_text(TITLE)
    checkpoint('08-name-entered',lambda ns:input_is(ns,TITLE))
    ui.key('KEYCODE_BACK')
    checkpoint('09-title-ready-zero-members',lambda ns:form(ns) and input_is(ns,TITLE) and keyboard_hidden() and not enabled(ns))
    ui.tap_node(named(last_nodes,'Binh'))
    checkpoint('10-one-other-member',lambda ns:form(ns) and input_is(ns,TITLE) and checked(ns,'Binh') and enabled(ns)==(STAGE=='before'))
    manifest['one_other_button_enabled']=enabled(last_nodes); save()
    tap_id('createButton')
    def final(ns,n):
        return not form(ns) and any(TITLE in x.text or TITLE in x.attrs.get('content-desc','') for x in ns) and any(str(n)+' members' in x.text or str(n)+' members' in x.attrs.get('content-desc','') for x in ns)
    if STAGE=='before':
        checkpoint('11-created-two-member-group',lambda ns:final(ns,2),35)
    else:
        checkpoint('11-attempt-blocked',lambda ns:form(ns) and input_is(ns,TITLE) and checked(ns,'Binh') and not enabled(ns))
        # No group exists after blocked attempt; no DB calls disrupt recorded time.
        ui.tap_node(named(last_nodes,'Chi'))
        checkpoint('12-two-other-members',lambda ns:form(ns) and checked(ns,'Binh') and checked(ns,'Chi') and enabled(ns))
        tap_id('createButton')
        checkpoint('13-created-three-member-group',lambda ns:final(ns,3),35)
    # The final in-app state has already been held 3.5s. Exit to the launcher
    # as a real end-of-session action, so the encoder emits a later frame instead
    # of dropping the terminal static hold. Do not change playback timestamps.
    manifest['natural_exit_started_s']=round(time.monotonic()-pacer.start,3)
    adb('shell','input','keyevent','KEYCODE_HOME')
    time.sleep(1.2)
    assert rec.foreground()!=PKG
    rec.ensure_live()
    manifest['natural_exit_completed_s']=round(time.monotonic()-pacer.start,3)
    manifest['segments'].append({'name':'uncut','video':rec.finish(pacer.events),'checkpoints':list(pacer.events)})
    manifest['ui_roster']=roster(TITLE)
    assert manifest['ui_roster']==([AN,BINH] if STAGE=='before' else [AN,BINH,CHI])
    save()
    api_verify()
    manifest['status']='REPRODUCED_PENDING_VISUAL_REVIEW' if STAGE=='before' else 'FIX_RETEST_PENDING_VISUAL_REVIEW'
except BaseException as e:
    manifest['error']=str(e);traceback.print_exc()
    try:ui.screenshot(str(OUT/'failure-final.png'))
    except Exception:pass
    try:
        if rec.process is not None and rec.process.poll() is None:
            manifest['diagnostic_video']=rec.finish_diagnostic()
    except Exception as capture:manifest['capture_error']=str(capture)
    raise
finally:
    if rec.process is not None:
        rec.close_process();rec.cleanup_remote()
    save()

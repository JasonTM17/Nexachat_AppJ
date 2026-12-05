#!/usr/bin/env python3
"""Real group-name-limit journey, disposable API36 only. Never edit raw MP4."""
import hashlib, json, os, pathlib, subprocess, sys, time, traceback
from adb_ui import Device
from fixture013_record import ScreenRecording, Pacer, validate_raw_video_metadata
from fixture013_semantics import observe, password_input_entered
import patch_window as patch

SERIAL = 'emulator-5554'
PKG = 'com.nexachat.debug'
OUT = pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture013'/'group-validation'
APK = pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture-apk'/'app.apk'
STAGE = sys.argv[1]
assert STAGE in ('before','after')
OUT.mkdir(parents=True, exist_ok=False)
BASE = 'auditgroup' + '0123456789'*7
INVALID = BASE + 'z'
assert len(BASE)==80 and len(INVALID)==81
def adb(*args, timeout=30):
    return subprocess.check_output(['adb','-s',SERIAL,*args], timeout=timeout,text=True).strip()
assert adb('emu','avd','name').splitlines()[0]=='nexachat-audit'
assert adb('shell','getprop','ro.build.version.sdk')=='36'
assert 'Success' in adb('install','-r','-g',str(APK),timeout=180)
assert adb('shell','pm','clear',PKG)=='Success'
# Permission state identical for both; no system dialog replaces actual UI.
adb('shell','pm','grant',PKG,'android.permission.POST_NOTIFICATIONS')
ui=Device(SERIAL)
last_nodes=[]
def nodes(): return patch.ui_nodes(ui,timeout=8)
def byid(ns, key): return patch.node_by_id(ns,key)
def field(key): return byid(last_nodes,key) or byid(nodes(),key)
def named(ns,*names): return next((n for n in ns if n.text.strip() in names or n.attrs.get('content-desc','').strip() in names),None)
def btn_enabled(ns): 
    n=byid(ns,'createButton')
    return n is not None and n.attrs.get('enabled')=='true'
def selected(ns):
    return any(n.attrs.get('checked')=='true' and ('Binh' in n.text or 'Binh' in n.attrs.get('content-desc','')) for n in ns)
def group_form(ns): return byid(ns,'groupNameInput') is not None and byid(ns,'createButton') is not None
def input_is(ns, value):
    n=byid(ns,'groupNameInput')
    return n is not None and n.text==value
def inline_error(ns):
    return any('80' in (n.text+' '+n.attrs.get('content-desc','')) and ('character' in (n.text+' '+n.attrs.get('content-desc','')).lower() or 'ký tự' in (n.text+' '+n.attrs.get('content-desc',''))) for n in ns)
def keyboard_hidden():
    return 'mInputShown=true' not in adb('shell','dumpsys','input_method',timeout=10)
rec=ScreenRecording(OUT/(STAGE+'.mp4'))
manifest={'stage':STAGE,'run_id':os.environ['GITHUB_RUN_ID'],'commit':os.environ['GITHUB_SHA'],'apk_sha256':hashlib.sha256(APK.read_bytes()).hexdigest(),'environment':'isolated fixture API36 emulator','status':'HOLD','checkpoints':[],'segments':[]}
def save(): (OUT/'manifest.json').write_text(json.dumps(manifest,indent=2))
def db_count(title):
    # All input constants are alphanumeric; use the isolated project's private env, never echo it.
    assert title.isalnum()
    root=pathlib.Path(os.environ['RUNNER_TEMP'])/'nexa-fixture013-private'
    project='nexa_fixture_'+os.environ['GITHUB_RUN_ID']+'_'+os.environ['GITHUB_RUN_ATTEMPT']
    return int(subprocess.check_output(['docker','compose','--project-name',project,'--project-directory',os.environ['GITHUB_WORKSPACE'],'--env-file',str(root/'fixture.env'),'-f',str(root/'compose.yml'),'exec','-T','db','psql','-At','-U','nexachat','-d','nexachat','-c',"SELECT count(*) FROM conversations WHERE title='"+title+"' AND created_by='11111111-1111-4111-8111-111111111111'"],timeout=20,text=True).strip())
def checkpoint(name, predicate, timeout=15):
    def checked():
        global last_nodes
        last_nodes=nodes()
        return predicate(last_nodes)
    observe(pacer,name,checked,timeout=timeout)
    manifest['checkpoints']=sum([seg['checkpoints'] for seg in manifest['segments']],[])+pacer.events
    save()
    ui.screenshot(str(OUT/(name+'.png')))
    print('OBSERVED',name,flush=True)
def tap_id(key):
    n=field(key)
    assert n is not None,key
    ui.tap_node(n)
def enter_login(key,value,label):
    tap_id(key)
    checkpoint(label+'-focus',lambda ns:(n:=byid(ns,key)) is not None and n.attrs.get('focused')=='true')
    n=field(key)
    if n.text and n.text not in ('Phone number','Số điện thoại','Password','Mật khẩu'):
        ui.move_end();ui.delete_chars(len(n.text))
    ui.type_text(value)
    checkpoint(label+'-entered',lambda ns:(n:=byid(ns,key)) is not None and (n.text==value if key=='phoneInput' else password_input_entered(n,value)))
    ui.key('KEYCODE_BACK')
    checkpoint(label+'-keyboard-dismissed',lambda ns:byid(ns,key) is not None and keyboard_hidden())
try:
    assert db_count(INVALID)==0 and db_count(BASE)==0
    rec.start()
    pacer=Pacer(rec.ensure_live,rec.foreground)
    adb('shell','am','start','-n',PKG+'/com.nexachat.MainActivity')
    checkpoint('01-login-form',patch.login_form_visible,30)
    enter_login('phoneInput','+84900000001','02-phone')
    enter_login('passwordInput','password123','03-password')
    tap_id('primaryAction')
    def inbox(ns):
        done=byid(ns,'streakMilestoneDone')
        if done is not None:
            # A legitimate modal; do not skip the visible state.
            time.sleep(3.5);ui.tap_node(done);return False
        return patch.inbox_visible(ns) and byid(ns,'moreButton') is not None
    checkpoint('04-authenticated-inbox',inbox,55)
    manifest['segments'].append({'name':'login','video':rec.finish(pacer.events),'checkpoints':list(pacer.events)})
    save()
    rec=ScreenRecording(OUT/(STAGE+'-target.mp4'))
    rec.start()
    pacer=Pacer(rec.ensure_live,rec.foreground)
    checkpoint('04b-inbox-continuity',lambda ns:patch.inbox_visible(ns) and byid(ns,'moreButton') is not None)
    tap_id('moreButton')
    checkpoint('05-inbox-menu',lambda ns:named(ns,'New group','Nhóm mới') is not None)
    ui.tap_node(named(last_nodes,'New group','Nhóm mới'))
    checkpoint('06-create-group-form',lambda ns:group_form(ns) and named(ns,'Binh') is not None,30)
    ui.tap_node(named(last_nodes,'Binh'))
    checkpoint('07-Binh-selected',selected)
    tap_id('groupNameInput')
    checkpoint('08-name-input-focused',lambda ns:(n:=byid(ns,'groupNameInput')) is not None and n.attrs.get('focused')=='true')
    # One typing operation, smaller input batches to prevent dropped hardware key
    # events seen in Run 21; no product state writes or replay.
    for offset in range(0,len(INVALID),8):
        ui.type_text(INVALID[offset:offset+8])
        time.sleep(0.25)
    def invalid_observed(ns):
        n=byid(ns,'groupNameInput')
        if n is not None:
            manifest['observed_title_length']=len(n.text)
            manifest['observed_fixture_title']=n.text
            save()
        return input_is(ns,INVALID)
    checkpoint('09-81-char-input',invalid_observed,25)
    ui.key('KEYCODE_BACK')
    checkpoint('10-invalid-final',lambda ns:group_form(ns) and input_is(ns,INVALID) and selected(ns) and keyboard_hidden() and (btn_enabled(ns) and not inline_error(ns) if STAGE=='before' else not btn_enabled(ns) and inline_error(ns)))
    manifest['invalid_title_length']=len(INVALID)
    manifest['invalid_button_enabled']=btn_enabled(last_nodes)
    manifest['invalid_inline_error']=inline_error(last_nodes)
    assert db_count(INVALID)==0
    # Same attempt in both versions, observe button state and form AFTER action.
    tap_id('createButton')
    checkpoint('11-invalid-attempt-final',lambda ns:group_form(ns) and input_is(ns,INVALID) and selected(ns) and (btn_enabled(ns) if STAGE=='before' else not btn_enabled(ns) and inline_error(ns)),25)
    manifest['invalid_persisted_count']=db_count(INVALID)
    assert manifest['invalid_persisted_count']==0
    # Correction is a real user interaction (not bypassing the form), select existing title.
    tap_id('groupNameInput')
    checkpoint('12-correction-focus',lambda ns:(n:=byid(ns,'groupNameInput')) is not None and n.attrs.get('focused')=='true')
    ui.move_end();ui.delete_chars(1)
    checkpoint('13-valid-80-char-input',lambda ns:input_is(ns,BASE))
    ui.key('KEYCODE_BACK')
    checkpoint('14-valid-ready',lambda ns:group_form(ns) and input_is(ns,BASE) and btn_enabled(ns) and selected(ns) and not inline_error(ns) and keyboard_hidden())
    tap_id('createButton')
    checkpoint('15-created-group-final',lambda ns:not group_form(ns) and any(BASE[:16] in n.text or BASE[:16] in n.attrs.get('content-desc','') for n in ns),35)
    manifest['valid_persisted_count']=db_count(BASE)
    assert manifest['valid_persisted_count']==1
    manifest['segments'].append({'name':'group-target','video':rec.finish(pacer.events),'checkpoints':list(pacer.events)})
    manifest['status']='REPRODUCED_PENDING_VISUAL_REVIEW' if STAGE=='before' else 'FIX_RETEST_PENDING_VISUAL_REVIEW'
except BaseException as e:
    manifest['error']=str(e)
    traceback.print_exc()
    try:
        ui.screenshot(str(OUT/'failure-final.png'))
        n=byid(nodes(),'groupNameInput')
        if n is not None:
            manifest['failure_group_title_length']=len(n.text)
            manifest['failure_group_title']=n.text
    except Exception:
        pass
    try:
        if rec.process is not None and rec.process.poll() is None:
            manifest['diagnostic_video']=rec.finish_diagnostic()
    except Exception as capture:
        manifest['capture_error']=str(capture)
    raise
finally:
    if rec.process is not None:
        rec.close_process()
        rec.cleanup_remote()
    save()

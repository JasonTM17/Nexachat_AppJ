#!/usr/bin/env python3
"""Lane C isolated API36 checks; raw independent screen recordings, no live FCM/FTL."""
import contextlib, hashlib, json, os, pathlib, re, subprocess, sys, time, traceback, urllib.request, urllib.error, uuid
from adb_ui import Device
from fixture013_record import ScreenRecording, Pacer
from fixture013_semantics import password_input_entered
import patch_window as patch
import stable_journeys as sj
import media_driver
import inject_push
import a11y_oracle

SERIAL = 'emulator-5554'
PKG = 'com.nexachat.debug'
MAIN = PKG+'/com.nexachat.MainActivity'
MODE = sys.argv[1]
assert MODE in ('003','017','019-doc','019-photo','020','018-0','018-1','018-2','018-3')
assert os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
ROOT = pathlib.Path(os.environ['RUNNER_TEMP'])
OUT = ROOT/'nexa-fixture013'/('lane-c-'+MODE)
OUT.mkdir(parents=True, exist_ok=False)
APK = ROOT/'nexa-fixture-apk'/'app.apk'
IDENTITY = json.loads((APK.parent/'identity.json').read_text())
LATEST = '54455e3894273dfe80b6d1bd9775ea80412d4d05'
AN='11111111-1111-4111-8111-111111111111'
CONV='aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
FIXTURE = os.environ['NEXACHAT_E2E_FIXTURE_ID']
assert re.fullmatch(r'[0-9a-f-]{36}',FIXTURE)
CID = os.environ['NEXACHAT_E2E_DB_CONTAINER']
assert re.fullmatch(r'[0-9a-f]{64}',CID)
identity=subprocess.check_output(['docker','inspect','--type','container','--format','{{.Id}}|{{.State.Running}}|{{index .Config.Labels "io.nexachat.e2e.fixture"}}|{{index .Config.Labels "io.nexachat.e2e.db"}}',CID],text=True,timeout=20).strip()
assert identity==f'{CID}|true|{FIXTURE}|nexachat'
manifest = dict(mode=MODE, workflow_commit=os.environ['GITHUB_SHA'], run_id=os.environ['GITHUB_RUN_ID'],
                source_identity=IDENTITY, audited_main=LATEST, fixture=FIXTURE, status='HOLD', segments=[],
                assertions={}, cleanup=[], cells=[])
rec=pacer=part=None
last=[]
ui=Device(SERIAL)

def save():
    (OUT/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
def adb(*args,timeout=30):
    return subprocess.check_output(['adb','-s',SERIAL,*args],text=True,timeout=timeout).strip()
def nodes():
    return patch.ui_nodes(ui,timeout=8)
def byid(ns,key):
    return patch.node_by_id(ns,key)
def named(ns,name):
    return patch.named_conversation_row(ns,name)
def any_text(ns,labels):
    return next((n for n in ns if n.text.strip() in labels or n.desc.strip() in labels),None)
def rid(ns,*keys):
    return next((n for n in ns if any(n.attrs.get('resource-id','').endswith('/'+k) for k in keys)),None)
def save_tree(ns,path):
    out=[]
    for n in ns:
        p=dict(n.attrs)
        if p.get('password')=='true' or p.get('resource-id','').endswith('/passwordInput'):
            p['text']='[REDACTED]';p['content-desc']='[REDACTED]'
        out.append(p)
    path.write_text(json.dumps(out,ensure_ascii=False,indent=2))
def checkpoint(name,predicate=lambda ns:bool(ns),timeout=18,allowed=None):
    global last
    start=time.monotonic()
    while True:
        rec.ensure_live()
        last=nodes()
        fg=rec.foreground()
        if predicate(last) and (allowed is None or fg in allowed):break
        if time.monotonic()-start>=timeout:
            save_tree(last,part/(name+'-timeout-tree.json'))
            ui.screenshot(str(part/(name+'-timeout.png')))
            raise RuntimeError(f'not observed: {name}; foreground={fg}')
        time.sleep(.3)
    observed=time.monotonic();time.sleep(3.5)
    rec.ensure_live()
    # Re-observe the semantic state after the hold to reject transient snapshots.
    last=nodes()
    assert predicate(last), f'state not retained after hold: {name}'
    fg=rec.foreground()
    assert allowed is None or fg in allowed, (name,fg)
    ui.screenshot(str(part/(name+'.png')))
    save_tree(last,part/(name+'-tree.json'))
    e=dict(kind='semantic:'+name,command_success=True,start_s=round(start-pacer.start,3),
           completion_s=round(observed-pacer.start,3),held_s=round(time.monotonic()-observed,3),
           checkpoint_s=round(time.monotonic()-pacer.start,3),foreground_package=fg)
    pacer.events.append(e)
    manifest['segments'][-1]['checkpoints']=pacer.events
    save();print('OBSERVED',MODE,name,flush=True)
    return last

def start_segment(name):
    global rec,pacer,part
    part=OUT/name;part.mkdir()
    rec=ScreenRecording(part/'after.mp4')
    manifest['segments'].append({'name':name,'status':'RECORDING','checkpoints':[]});save()
    rec.start();pacer=Pacer(rec.ensure_live,rec.foreground)
def end_segment(home=True):
    if home:
        adb('shell','input','keyevent','KEYCODE_HOME');time.sleep(4)
    else:time.sleep(4)
    rec.ensure_live()
    manifest['segments'][-1]['video']=rec.finish(pacer.events)
    manifest['segments'][-1]['status']='READY_FOR_VISUAL_REVIEW';save()

def tap(n):
    assert n is not None,'UI target missing';ui.tap_node(n)
def tapid(key):
    tap(byid(last,key))
def keyback():
    ui.key('KEYCODE_BACK')
def inbox(ns):
    return patch.inbox_visible(ns) and named(ns,'Binh') is not None
def chat(ns,title='Binh'):
    return byid(ns,'messageInput') is not None and byid(ns,'chatToolbar') is not None and named(ns,title) is not None
def wait_inbox(name='inbox',timeout=55):
    deadline=time.monotonic()+timeout
    while True:
        ns=nodes()
        if inbox(ns):break
        modal=byid(ns,'streakMilestoneDone')
        if modal is not None:
            checkpoint(name+'-streak-modal',lambda z:byid(z,'streakMilestoneDone') is not None,allowed={PKG})
            tap(byid(last,'streakMilestoneDone'))
        assert time.monotonic()<deadline,'inbox not reached'
        time.sleep(.3)
    checkpoint(name,inbox,allowed={PKG})
def open_app(name='inbox'):
    adb('shell','am','start','-n',MAIN)
    time.sleep(1)
    for i in range(4):
        ns=nodes()
        if inbox(ns) or byid(ns,'streakMilestoneDone') is not None:break
        if byid(ns,'messageInput') is None and byid(ns,'profileName') is None:break
        checkpoint(f'{name}-existing-screen-{i}',lambda z:bool(z),allowed={PKG})
        keyback()
    wait_inbox(name)
def open_chat(name='direct-chat'):
    tap(named(last,'Binh'));checkpoint(name,chat,allowed={PKG})
def login_entry(key,value,label):
    tapid(key)
    checkpoint(label+'-focus',lambda ns:(n:=byid(ns,key)) is not None and n.attrs.get('focused')=='true',allowed={PKG})
    n=byid(last,key)
    if n.text and n.text not in ('Phone number','Số điện thoại','Password','Mật khẩu'):
        ui.move_end();ui.delete_chars(len(n.text))
    ui.type_text(value)
    checkpoint(label+'-entered',lambda ns:(n:=byid(ns,key)) is not None and (n.text==value if key=='phoneInput' else password_input_entered(n,value)),allowed={PKG})
    keyback()
    checkpoint(label+'-keyboard-dismissed',lambda ns:byid(ns,key) is not None and 'mInputShown=true' not in adb('shell','dumpsys','input_method',timeout=10),allowed={PKG})

def api(method,path,token=None,body=None,expected=(200,)):
    assert path.startswith('/api/v1/')
    h={'Accept':'application/json'}
    if token:h['Authorization']='Bearer '+token
    if body is not None:h['Content-Type']='application/json'
    r=urllib.request.Request('http://127.0.0.1:8080'+path,data=(json.dumps(body).encode() if body is not None else None),headers=h,method=method)
    try:
        with urllib.request.urlopen(r,timeout=20) as resp:
            status=resp.status;data=resp.read()
    except urllib.error.HTTPError as err:
        status=err.code;data=err.read()
    manifest.setdefault('http',[]).append({'method':method,'path':path.split('?')[0],'status':status});save()
    assert status in expected,(method,path,status)
    return json.loads(data) if data else {}
def actor(phone):
    d=api('POST','/api/v1/auth/login',body={'phone':phone,'password':'password123'})
    return d['accessToken'],d['user']['id']
def history(token):
    data=api('GET',f'/api/v1/conversations/{CONV}/messages?limit=100',token)
    return data if isinstance(data,list) else data.get('items',[])
def hids(token):return {str(m['id']) for m in history(token) if not m.get('deletedAt')}
def wait_for(fn,what,timeout=20):
    deadline=time.monotonic()+timeout
    while True:
        value=fn()
        if value:return value
        if time.monotonic()>=deadline:raise AssertionError(what)
        time.sleep(.5)

def settings(token):
    data=api('GET','/api/v1/users/me/settings',token)
    return {k:data[k] for k in ('showPresence','showSeen')}
def show_switch_scroll(name):
    for i in range(6):
        ns=nodes()
        if byid(ns,'showPresence') is not None and byid(ns,'showSeen') is not None:
            checkpoint(name,lambda z:byid(z,'showPresence') is not None and byid(z,'showSeen') is not None,allowed={PKG});return
        ui.swipe(520,1460,520,590,500)
        checkpoint(f'{name}-scroll-{i}',lambda z:bool(z),allowed={PKG})
    raise AssertionError('privacy switches not visible')
def check_switch(ns,key,expected):
    n=byid(ns,key);return n is not None and n.attrs.get('checked')==str(expected).lower()
def run003(an):
    old=settings(an);manifest['assertions']['privacy_before']=old;save()
    try:
        start_segment('privacy-toggle')
        open_app();tapid('inboxUserAvatar')
        checkpoint('profile',lambda ns:byid(ns,'profileName') is not None,allowed={PKG})
        show_switch_scroll('privacy-two-switches')
        assert all(check_switch(last,k,old[k]) for k in old),'initial UI differs from REST'
        for k,value in old.items():
            tapid(k)
            checkpoint(k+'-changed',lambda ns:check_switch(ns,k,not value),allowed={PKG})
            wait_for(lambda:settings(an)[k]==(not value),'REST privacy not persisted')
        after=settings(an);assert after=={k:not v for k,v in old.items()}
        manifest['assertions']['privacy_changed']=after
        keyback();wait_inbox('inbox-after-privacy')
        end_segment()
        start_segment('privacy-reopen-restore');open_app();tapid('inboxUserAvatar');checkpoint('profile-reopen',lambda ns:byid(ns,'profileName') is not None,allowed={PKG})
        show_switch_scroll('privacy-reopened')
        assert all(check_switch(last,k,after[k]) for k in old),'switch state reset on navigation'
        for k,value in old.items():
            tapid(k);checkpoint(k+'-restored',lambda ns:check_switch(ns,k,value),allowed={PKG})
            wait_for(lambda:settings(an)[k]==value,'REST privacy restore not persisted')
        assert settings(an)==old
        manifest['assertions']['privacy_restore']=True
        end_segment()
    finally:
        if settings(an)!=old:
            api('PATCH','/api/v1/users/me/settings',an,old)
        manifest['cleanup'].append({'privacy_restored':settings(an)==old});save()
        assert settings(an)==old

def run017(an,b):
    # One owned app notification through the debug-only injection receiver, never FCM.
    start_segment('injected-notification-tap')
    open_app();adb('shell','input','keyevent','KEYCODE_HOME');time.sleep(3.5)
    checkpoint('home-before-injection',lambda ns:bool(ns),allowed=None)
    marker='LaneC017-'+uuid.uuid4().hex[:10]
    msg=api('POST',f'/api/v1/conversations/{CONV}/messages',b,{'clientMessageId':str(uuid.uuid4()),'type':'TEXT','content':marker,'attachmentIds':[]},(200,201))
    mid=str(msg['id'])
    try:
        payload=inject_push.build_message(AN,CONV,mid,str(msg['seq']))
        argv=inject_push.adb_argv(payload,SERIAL)
        result=subprocess.run(argv,text=True,capture_output=True,timeout=30)
        assert result.returncode==0,'debug injection transport failed'
        text=wait_for(lambda:(s if any(m in s for m in sj.MESSAGE_SHADE) else None) if (s:=adb('shell','dumpsys','notification','--noredact',timeout=25)) else None,'injected notification not posted')
        assert marker not in text,'payload exposed in notification'
        adb('shell','cmd','statusbar','expand-notifications')
        checkpoint('generic-message-shade',lambda ns:any_text(ns,sj.MESSAGE_SHADE) is not None,timeout=25)
        assert not any(marker in n.text or marker in n.desc for n in last),'body visible in shade'
        tap(any_text(last,sj.MESSAGE_SHADE))
        checkpoint('correct-thread-after-notification-tap',lambda ns:chat(ns) and any(marker in n.text for n in ns),timeout=45,allowed={PKG})
        assert mid in hids(an)
        manifest['assertions']['notification']={'label':'INJECTED_ONLY','correct_conversation':CONV,'server_generated_message_id':mid,'body_hidden_in_shade':True,'live_fcm':False}
        end_segment()
    finally:
        adb('shell','am','broadcast','-n',PKG+'/com.nexachat.debug.DebugPushInjectionReceiver','-a',PKG+'.CLEAR_NOTIFICATIONS')
        api('DELETE',f'/api/v1/conversations/{CONV}/messages/{mid}',b,expected=(200,204))
        assert mid not in hids(an),'injected fixture message still active after cleanup'
        manifest['cleanup'].append({'owned_message_deleted':True});save()

def picker():
    return media_driver.is_system_picker_component(media_driver.resumed_activity_component(adb('shell','dumpsys','activity','activities',timeout=20)))
def attach(which,tag):
    tapid('attachButton');checkpoint(tag+'-sheet',lambda ns:byid(ns,which) is not None,allowed={PKG})
    tapid(which);checkpoint(tag+'-system-picker',lambda ns:picker(),timeout=25)
def select_fixture(filename,tag):
    def file_node(ns):return next((n for n in ns if filename in n.text or filename in n.desc),None)
    # DocumentsUI may open Recent; navigate to Downloads if needed.
    if not file_node(last):
        drawer=next((n for n in last if ('Show roots' in n.desc or 'Open navigation drawer' in n.desc or 'Show navigation drawer' in n.desc)),None)
        if drawer:
            tap(drawer);checkpoint(tag+'-roots',lambda ns:any_text(ns,('Downloads','Download','Tải xuống')) is not None)
            tap(any_text(last,('Downloads','Download','Tải xuống')))
            checkpoint(tag+'-downloads',lambda ns:file_node(ns) is not None,timeout=20)
    assert file_node(last) is not None,'deterministic fixture not visible in real picker'
    tap(file_node(last))
    # Multi-select document/visual picker can require explicit Open/Add.
    ns=nodes()
    if picker():
        checkpoint(tag+'-file-selected',lambda z:any_text(z,('Open','Add','Done','Mở','Thêm','Hoàn tất')) is not None or any('Add (' in n.text or 'Add'==n.text for n in z))
        n=next((n for n in last if n.text.strip() in ('Open','Add','Done','Mở','Thêm','Hoàn tất') or n.text.startswith('Add (')),None)
        tap(n)
def run019(an):
    adapter=sj.Adb(SERIAL)
    manifests=[]
    pairs=[('pickDocumentRow','pdf')] if MODE=='019-doc' else [('pickVisualRow','png')]
    for which,kind in pairs:
        tag=kind
        fixture=media_driver.build_fixture(kind)
        pushed=media_driver.push_fixture(adapter,fixture,host_dir=OUT)
        if kind=='png':
            adb('shell','am','broadcast','-a','android.intent.action.MEDIA_SCANNER_SCAN_FILE','-d','file://'+pushed['remote_path'])
            time.sleep(3)
        baseline=hids(an);sent=[]
        try:
            start_segment(kind+'-picker-cancel-select')
            open_app();open_chat()
            attach(which,tag+'-cancel')
            keyback();checkpoint(tag+'-cancel-return',chat,timeout=25,allowed={PKG})
            assert hids(an)==baseline,'cancel changed server history'
            attach(which,tag+'-select')
            select_fixture(fixture.filename,tag)
            checkpoint(tag+'-selection-return',chat,timeout=30,allowed={PKG})
            def new_attachment():
                data=[m for m in history(an) if str(m['id']) not in baseline and str(m.get('senderId'))==AN and m.get('attachments') and not m.get('deletedAt')]
                return data if data else None
            sent=wait_for(new_attachment,'actual UI pick did not create server attachment',35)
            assert len(sent)==1,'picker created more than one attachment message'
            assert len(sent[0]['attachments'])==1
            item=sent[0]['attachments'][0]
            manifests.append({'kind':kind,'real_picker_selected':True,'cancel_no_new_message':True,'message_id':sent[0]['id'],'attachment_count':1,'attachment':{k:item.get(k) for k in ('id','mimeType','sizeBytes','filename','originalFileName')},'device_fixture_sha256':pushed['sha256']})
            manifest['assertions']['picker']=manifests;save()
            end_segment()
        finally:
            for m in history(an):
                if str(m['id']) not in baseline and str(m.get('senderId'))==AN and not m.get('deletedAt'):
                    api('DELETE',f'/api/v1/conversations/{CONV}/messages/{m["id"]}',an,expected=(200,204))
            media_driver.remove_device_file(adapter,pushed['remote_path'])
            manifest['cleanup'].append({'kind':kind,'fixture_removed':True,'owned_messages_removed':hids(an)==baseline});save()
            assert hids(an)==baseline,'picker fixture messages still active after cleanup'
def perm_granted(name):
    s=adb('shell','dumpsys','package',PKG,timeout=25)
    m=re.search(r'android.permission.'+name+r': granted=(true|false)',s)
    return bool(m and m.group(1)=='true')
def dialog_permission(ns):
    return rid(ns,'permission_deny_button') is not None
def deny():
    tap(rid(last,'permission_deny_button'))
def allow():
    tap(rid(last,'permission_allow_foreground_only_button','permission_allow_button'))
def confirm_continue(ns):return any_text(ns,('Continue','Tiếp tục')) is not None
def cancel_dialog(ns):return any_text(ns,('Cancel','Hủy','Huỷ')) is not None
def call_surface(ns):
    return rid(ns,'call_peer_name','call_video_peer_name') is not None and rid(ns,'call_hang_up','call_status') is not None
def call_history(an):
    d=api('GET',f'/api/v1/conversations/{CONV}/calls?limit=30',an)
    return d if isinstance(d,list) else d.get('items',[])
def hangup_then_chat(tag):
    ns=nodes();end=rid(ns,'call_hang_up')
    if end is not None:
        tap(end)
        checkpoint(tag+'-ended',lambda z:call_surface(z) or chat(z),timeout=20,allowed={PKG})
    if not chat(nodes()):
        keyback()
        checkpoint(tag+'-chat-restored',chat,timeout=25,allowed={PKG})
    else:checkpoint(tag+'-chat-restored',chat,allowed={PKG})
def run020(an):
    assert not perm_granted('RECORD_AUDIO') and not perm_granted('CAMERA'),'permission pregrant invalidates test'
    baseline=call_history(an);manifest['assertions']['call_history_before']=len(baseline)
    start_segment('microphone-deny-and-grant')
    open_app();open_chat();tapid('callButton')
    checkpoint('microphone-system-prompt',dialog_permission,timeout=25)
    deny();checkpoint('mic-denied-fallback',cancel_dialog,timeout=20,allowed={PKG})
    assert not perm_granted('RECORD_AUDIO')
    tap(any_text(last,('Cancel','Hủy','Huỷ')))
    checkpoint('mic-denied-chat',chat,timeout=25,allowed={PKG})
    assert call_history(an)==baseline,'mic-denial caused actual call history'
    tapid('callButton')
    checkpoint('mic-rationale',confirm_continue,timeout=20,allowed={PKG})
    tap(any_text(last,('Continue','Tiếp tục')))
    checkpoint('mic-system-prompt-retry',dialog_permission,timeout=25)
    allow();checkpoint('mic-granted-call-ui',call_surface,timeout=30,allowed={PKG})
    assert perm_granted('RECORD_AUDIO')
    hangup_then_chat('voice')
    manifest['assertions']['microphone']={'deny_observed':True,'grant_observed':True,'call_ui':True}
    end_segment()
    # The workflow uses software-emulated camera inputs for this job only.
    # A real camera/microphone/media path is never claimed.
    start_segment('camera-deny-and-grant')
    open_app();open_chat();tapid('videoCallButton')
    checkpoint('camera-system-prompt',dialog_permission,timeout=25);deny()
    checkpoint('camera-denied-fallback',cancel_dialog,timeout=22,allowed={PKG})
    assert not perm_granted('CAMERA')
    tap(any_text(last,('Cancel','Hủy','Huỷ')))
    checkpoint('camera-denied-chat',chat,timeout=25,allowed={PKG})
    tapid('videoCallButton')
    checkpoint('camera-rationale',confirm_continue,timeout=25,allowed={PKG})
    tap(any_text(last,('Continue','Tiếp tục')))
    checkpoint('camera-system-retry',dialog_permission,timeout=25)
    allow();checkpoint('camera-granted-call-ui',call_surface,timeout=30,allowed={PKG})
    assert perm_granted('CAMERA')
    hangup_then_chat('video')
    manifest['assertions']['camera']={'deny_observed':True,'grant_observed':True,'call_ui':True,'sensor_frames_not_proven':True}
    end_segment()
    manifest['assertions']['call_history_after']=len(call_history(an))

class PacedUI:
    """For shared a11y navigator, preserve a raw hold after every user input."""
    counter=0
    def __getattr__(self,k):return getattr(ui,k)
    def _act(self,k,*args,**kwargs):
        getattr(ui,k)(*args,**kwargs);self.counter+=1
        checkpoint(f'action-{self.counter:02d}-{k}',lambda ns:bool(ns),timeout=15,allowed={PKG})
    def tap_node(self,*a,**kw):self._act('tap_node',*a,**kw)
    def tap(self,*a,**kw):self._act('tap',*a,**kw)
    def long_press(self,*a,**kw):self._act('long_press',*a,**kw)
    def swipe(self,*a,**kw):self._act('swipe',*a,**kw)
    def key(self,*a,**kw):self._act('key',*a,**kw)
def run018(an):
    adbwrap=sj.Adb(SERIAL)
    old=sj.snapshot_settings(adbwrap,patch)
    before_motion=sj._a11y_reduced_motion_snapshot(adbwrap);before_talk=sj._a11y_talkback_snapshot(adbwrap)
    manifest['assertions']['settings_before']={k:old[k] for k in ('font_scale','night_mode','device_locale')}
    variants=sj.ACCESSIBILITY_VARIANTS[int(MODE[-1])*2:int(MODE[-1])*2+2]
    try:
        for variant in variants:
            # Actual setting application with readback; each 3-4-screen journey is its own raw take.
            sj.set_accessibility_variant(adbwrap,variant)
            applied=sj.snapshot_settings(adbwrap,patch)
            assert abs(float(applied['font_scale'])-float(variant['font_scale']))<0.01
            assert sj._night_mode_value(applied['night_mode'])==variant['night']
            assert applied['device_locale'].replace('_','-').startswith(variant['locale'])
            for group in (sj.CRITICAL_SCREENS[:3],sj.CRITICAL_SCREENS[3:5],sj.CRITICAL_SCREENS[5:]):
                tag=variant['locale']+'-'+variant['night']+'-'+variant['font_scale']+'-'+group[0]['screen']
                start_segment(tag);adb('shell','am','start','-n',MAIN);wait_inbox(tag+'-inbox')
                paced=PacedUI();ctx={'device':paced,'adb':adbwrap,'helpers':(None,None,patch),'row_dir':part,'ui_timeout':18}
                for screen in group:
                    name=screen['screen'];sj._a11y_open_screen(ctx,name,'NexaChat Team')
                    marker=screen['marker_rid']
                    pred=(lambda ns: any(n.text.strip() in tuple(marker[5:].split('|')) for n in ns)) if marker.startswith('text:') else (lambda ns:byid(ns,marker) is not None)
                    checkpoint('cell-'+name,pred,timeout=20,allowed={PKG})
                    if name=='direct-chat':assert chat(last)
                    if name=='group-chat':assert chat(last,'NexaChat Team')
                    report=a11y_oracle.summarize_findings(last,density=420,screen='auto',layout_dir=pathlib.Path(os.environ['GITHUB_WORKSPACE'])/'android/app/src/main/res/layout')
                    cell={'variant':variant,'screen':name,'readback':{k:applied[k] for k in ('font_scale','night_mode','device_locale')},'report':report,'status':'PASS_HEURISTIC' if report['ok'] else 'FINDINGS'}
                    manifest['cells'].append(cell);save()
                    if name=='labels':sj._tap_dialog_button(ctx,sj._LBL_DONE)
                    sj._a11y_back_to_inbox(ctx)
                end_segment()
    finally:
        after=sj.restore_settings(adbwrap,patch,old)
        sj._a11y_talkback_restore(adbwrap,before_talk)
        sj._a11y_reduced_motion_restore(adbwrap,before_motion)
        checks={k:after[k]==old[k] for k in ('font_scale','night_mode','device_locale')}
        manifest['cleanup'].append({'settings_restored':checks,'talkback_restored':sj._a11y_talkback_snapshot(adbwrap)==before_talk,'motion_restored':sj._a11y_reduced_motion_snapshot(adbwrap)==before_motion});save()
        assert all(checks.values())

try:
    assert adb('emu','avd','name').splitlines()[0]=='nexachat-audit' and adb('shell','getprop','ro.build.version.sdk')=='36'
    assert 'Success' in adb('install','-r',str(APK),timeout=180)
    assert adb('shell','pm','clear',PKG)=='Success'
    adb('shell','pm','grant',PKG,'android.permission.POST_NOTIFICATIONS')
    start_segment('login')
    adb('shell','am','start','-n',MAIN)
    checkpoint('login-form',patch.login_form_visible,timeout=35,allowed={PKG})
    login_entry('phoneInput','+84900000001','phone')
    login_entry('passwordInput','password123','password')
    tapid('primaryAction');wait_inbox('authenticated-inbox')
    end_segment()
    an,aid=actor('+84900000001');assert aid==AN
    if MODE=='003':run003(an)
    elif MODE=='017':
        b,bid=actor('+84900000002');assert bid!=AN;run017(an,b)
    elif MODE.startswith('019'):run019(an)
    elif MODE=='020':run020(an)
    else:run018(an)
    manifest['status']='SCOPED_ASSERTIONS_PASS_PENDING_VISUAL_REVIEW'
    if MODE.startswith('018') and any(c['status']=='FINDINGS' for c in manifest['cells']):
        manifest['status']='ORACLE_FINDINGS_PENDING_REVIEW'
    save()
except BaseException as e:
    manifest['error']=str(e);traceback.print_exc()
    try:
        if part is not None:
            ui.screenshot(str(part/'failure-final.png'))
            save_tree(nodes(),part/'failure-final-tree.json')
        if rec is not None and rec.process is not None and rec.process.poll() is None:manifest['segments'][-1]['diagnostic_video']=rec.finish_diagnostic()
    except BaseException as capture:
        manifest['capture_error']=str(capture)
    save();raise
finally:
    if rec is not None and rec.process is not None and rec.process.poll() is None:rec.close_process()
    save()

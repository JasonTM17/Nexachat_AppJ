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
assert MODE == '029'
assert os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
ROOT = pathlib.Path(os.environ['RUNNER_TEMP'])
OUT = ROOT/'nexa-fixture013'/('lane-c-'+MODE)
OUT.mkdir(parents=True, exist_ok=False)
APK = ROOT/'nexa-fixture-apk'/'app.apk'
IDENTITY = json.loads((APK.parent/'identity.json').read_text())
LATEST = '3055ca801333cf5a47c3271cb3dcfcca603f2602'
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
def picker():
    return media_driver.is_system_picker_component(media_driver.resumed_activity_component(adb('shell','dumpsys','activity','activities',timeout=20)))
def attach(which,tag):
    tapid('attachButton');checkpoint(tag+'-sheet',lambda ns:byid(ns,which) is not None,allowed={PKG})
    tapid(which);checkpoint(tag+'-system-picker',lambda ns:picker(),timeout=25)
def select_fixture(filename,tag):
    def file_node(ns):
        # Preview icons expose the filename in their content description, but
        # tapping them opens a viewer instead of selecting the returned URI.
        titles=[n for n in ns if n.text.strip()==filename]
        if len(titles)==1:return titles[0]
        if tag=='png':
            # Actual API36 Photo Picker exposes dated photo tiles, not names.
            # Require precisely one tile and one MediaStore image whose exact
            # display name matches the fixture pushed with verified device hash.
            photos=[n for n in ns if n.desc.startswith('Photo taken on ')]
            store=adb('shell','content','query','--uri','content://media/external/images/media','--projection','_id:_display_name')
            rows=[r for r in store.splitlines() if r.startswith('Row:')]
            if len(photos)==1 and len(rows)==1 and ('_display_name='+filename) in rows[0]:
                manifest['assertions']['photo_picker_media_store']={'rows':rows,'tile_count':1,'tile_descriptor':photos[0].desc}
                save()
                return photos[0]
        return None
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
def perm_granted(name):
    s=adb('shell','dumpsys','package',PKG,timeout=25)
    m=re.search(r'android.permission.'+name+r': granted=(true|false)',s)
    return bool(m and m.group(1)=='true')
def dialog_permission(ns):
    msg=rid(ns,'permission_message')
    return msg is not None and 'record audio' in msg.text.lower() and rid(ns,'permission_deny_button','permission_deny_and_dont_ask_again_button') is not None and rid(ns,'permission_allow_foreground_only_button') is not None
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

class PacedSequence:
    """Own sequential uncut takes, each original <=180 s; not concatenated."""
    def __init__(self,prefix):
        self.prefix=prefix;self.count=0;self.sequence=0;self.active=False
    def __getattr__(self,key):return getattr(ui,key)
    def ensure(self):
        if self.active and time.monotonic()-pacer.start<115:return
        if self.active:end_segment(home=False)
        self.sequence+=1;start_segment(f'{self.prefix}-{self.sequence:02d}')
        self.active=True
        checkpoint('segment-start',lambda z:bool(z))
    def _act(self,key,*args):
        self.ensure()
        getattr(ui,key)(*args)
        self.count+=1
        checkpoint(f'action-{self.count:03d}-{key}',lambda z:bool(z))
    def tap_node(self,n):self._act('tap_node',n)
    def tap(self,x,y):self._act('tap',x,y)
    def long_press(self,n,duration_ms=800):self._act('long_press',n,duration_ms)
    def swipe(self,*args):self._act('swipe',*args)
    def key(self,c):self._act('key',c)
    def type_text(self,v):self._act('type_text',v)
    def move_end(self):ui.move_end() # part of the subsequent edit input
    def delete_chars(self,n):ui.delete_chars(n) # part of the subsequent edit input
    def tap_text(self,t):
        n=ui.find(text=t)
        assert n is not None;self._act('tap_node',n);return n
    def tap_desc(self,t):
        n=ui.find(desc=t)
        assert n is not None;self._act('tap_node',n);return n
    def screenshot(self,path):
        self.ensure();self.count+=1
        checkpoint(f'assert-{self.count:03d}-{pathlib.Path(path).stem}',lambda z:bool(z))
        ui.screenshot(path)
    def finish(self):
        if self.active:end_segment();self.active=False

def sj_context(prefix):
    helpers=sj._load_helpers()
    client=sj.RecordingClient(helpers[0].Client('http://127.0.0.1:8080',timeout=30))
    row_dir=OUT/prefix;row_dir.mkdir()
    paced=PacedSequence(prefix)
    return dict(helpers=helpers,device=paced,adb=sj.Adb(SERIAL),client=client,row_dir=row_dir,
                serial=SERIAL,base_url='http://127.0.0.1:8080',ui_timeout=30,
                reset_app_data=False,evidence_root=OUT,frame_reader=None,stomp_events=[])
def save_sj(ctx):
    (ctx['row_dir']/'rest-transcript.json').write_text(json.dumps(sj.redact(ctx['client'].records),ensure_ascii=False,indent=2))
    (ctx['row_dir']/'stomp-transcript.json').write_text(json.dumps(sj.redact(ctx['stomp_events']),ensure_ascii=False,indent=2))
    manifest['cleanup']+=sj.redact(ctx.get('cleanup_errors',[]))
    if ctx.get('frame_reader') is not None:ctx['frame_reader'].close()
    save()
def run024(an):
    ctx=sj_context('archive-preferences' if MODE.endswith('archive') else 'polls-reminders')
    row=sj.select_rows('archive-preferences' if MODE.endswith('archive') else 'polls-reminders')[0]
    ctx['row']=row
    seq=ctx['device']
    try:
        seq.ensure()
        result=sj.run_registered_row(row,ctx)
        manifest['assertions']['row_result']=sj.redact(result)
        assert not ctx.get('cleanup_errors'), 'existing journey cleanup failed'
        seq.finish();save()
    finally:save_sj(ctx)

def download_media(token,attachment_id):
    path=f'/api/v1/attachments/{attachment_id}/content'
    req=urllib.request.Request('http://127.0.0.1:8080'+path,headers={'Authorization':'Bearer '+token})
    with urllib.request.urlopen(req,timeout=20) as response:
        assert response.status==200
        return response.read(32*1024*1024)
def image_match(source,actual):
    def pixels(data):
        return subprocess.check_output(['ffmpeg','-v','error','-i','pipe:0','-frames:v','1','-vf','scale=16:12:flags=area','-f','rawvideo','-pix_fmt','rgb24','pipe:1'],input=data,timeout=20)
    a,b=pixels(source),pixels(actual);assert len(a)==len(b)==576
    error=sum(abs(x-y) for x,y in zip(a,b))/len(a)
    assert error<20, ('selected fixture image does not match',error)
    return error
def peer_inbox(z):
    return patch.inbox_visible(z) and named(z,'An') is not None
def run027(an):
    b,bid=actor('+84900000002')
    chi,cid=actor('+84900000003')
    assert len({AN,bid,cid})==3
    baseline=hids(an);adapter=sj.Adb(SERIAL);sent=[];pushed=[]
    try:
        # Real picker from Android, not REST uploads; use same tested C1
        # selectors, a distinct fixture stack and content readback.
        for which,kind in [('pickDocumentRow','pdf'),('pickVisualRow','png')]:
            f=media_driver.build_fixture(kind)
            item=media_driver.push_fixture(adapter,f,host_dir=OUT);pushed.append(item['remote_path'])
            if kind=='png':
                adb('shell','am','broadcast','-a','android.intent.action.MEDIA_SCANNER_SCAN_FILE','-d','file://'+item['remote_path']);time.sleep(3)
            ids_before=hids(an)
            start_segment('sender-real-picker-'+kind);open_app();open_chat()
            attach(which,kind+'-choose');select_fixture(f.filename,kind)
            checkpoint(kind+'-return-to-chat',chat,timeout=30,allowed={PKG})
            def uploaded():
                xs=[x for x in history(an) if str(x['id']) not in ids_before and x.get('attachments') and x.get('senderId')==AN and not x.get('deletedAt')]
                return xs if xs else None
            xs=wait_for(uploaded,'no actual UI-created media message',35);assert len(xs)==1 and len(xs[0]['attachments'])==1
            x=xs[0];att=x['attachments'][0];attid=str(att['id'])
            data=download_media(an,attid);peer_data=download_media(b,attid);assert data==peer_data and data
            mime=att.get('mimeType','')
            if kind=='pdf':assert data==f.data and mime=='application/pdf';rgb=None
            else:assert mime.startswith('image/');rgb=image_match(f.data,data)
            # The third actor is not a conversation member: verify denial on
            # the actual attachment created from the system picker.
            req=urllib.request.Request('http://127.0.0.1:8080'+f'/api/v1/attachments/{attid}/content',headers={'Authorization':'Bearer '+chi})
            try:
                with urllib.request.urlopen(req,timeout=20) as response:raise AssertionError('non-member retrieved attachment')
            except urllib.error.HTTPError as ex:assert ex.code==403,ex.code
            (part/f'served-{kind}.bin').write_bytes(data)
            sent.append({'kind':kind,'message_id':str(x['id']),'attachment_id':attid,'fixture_filename':f.filename,'source_sha256':f.sha256,
                         'served_sha256':hashlib.sha256(data).hexdigest(),'exact_source_bytes':data==f.data,'mime':mime,
                         'member_equal_bytes':True,'nonmember_403':True,'image_mean_rgb_error':rgb})
            manifest['assertions']['real_picker_media']=sent;save()
            end_segment()
        # Switch the actual Android account and inspect both newly received
        # items. No second REST send, no debug injection.
        ctx=sj_context('peer-account-switch')
        try:
            seq=ctx['device'];seq.ensure();open_app('sender-inbox')
            sj._offline_sign_out(ctx)
            checkpoint('peer-login-form',patch.login_form_visible,allowed={PKG})
            seq.finish()
        finally:save_sj(ctx)
        start_segment('peer-authentication')
        adb('shell','am','start','-n',MAIN)
        checkpoint('peer-login-form',patch.login_form_visible,timeout=25,allowed={PKG})
        login_entry('phoneInput','+84900000002','peer-phone')
        login_entry('passwordInput','password123','peer-password')
        tapid('primaryAction')
        checkpoint('peer-inbox',peer_inbox,timeout=50,allowed={PKG})
        tapid('inboxUserAvatar');checkpoint('peer-profile',lambda z:(n:=byid(z,'profileName')) is not None and n.text=='Binh',allowed={PKG})
        keyback();checkpoint('peer-inbox-confirmed',peer_inbox,allowed={PKG})
        end_segment()
        start_segment('peer-render-media')
        adb('shell','am','start','-n',MAIN)
        checkpoint('peer-inbox',peer_inbox,allowed={PKG});tap(named(last,'An'))
        checkpoint('peer-thread',lambda z:chat(z,'An'),timeout=30,allowed={PKG})
        # Stored exact newest two attachment IDs present in peer REST.
        assert {x['message_id'] for x in sent}<=hids(b)
        pdf_visible=lambda z:any('e2e-media-20240508.pdf' in n.text or 'e2e-media-20240508.pdf' in n.desc for n in z)
        for i in range(4):
            if pdf_visible(last):break
            ui.swipe(510,650,510,1450,450)
            checkpoint(f'peer-pdf-scroll-{i}',lambda z:chat(z,'An'),allowed={PKG})
        checkpoint('peer-pdf-name',pdf_visible,timeout=25,allowed={PKG})
        # The fixture is the sole image message in this local conversation.
        for i in range(4):
            visible=[n for n in last if n.attrs.get('resource-id','').endswith('/messageImage') and n.cls.endswith('ImageView')]
            if len(visible)==1:break
            ui.swipe(510,1450,510,650,450)
            checkpoint(f'peer-image-scroll-{i}',lambda z:chat(z,'An'),allowed={PKG})
        assert len(visible)==1, ('ambiguous peer image tile',len(visible))
        tap(visible[0]);checkpoint('peer-actual-image-viewer',lambda z:byid(z,'mediaImage') is not None and byid(z,'mediaErrorHost') is None and byid(z,'mediaLoadingHost') is None,timeout=25,allowed={PKG})
        manifest['assertions']['peer_render']={'peer':bid,'correct_conversation':CONV,'pdf_name_visible':True,'image_viewer_visible':True,'actual_image_pixels_need_visual_review':True};save()
        end_segment()
    finally:
        # Session sign-out revokes device tokens, but dedicated REST actor
        # remains independent. Refresh via allowed fixture login if needed.
        an2,_=actor('+84900000001')
        for m in history(an2):
            if str(m['id']) not in baseline and m.get('senderId')==AN and not m.get('deletedAt'):
                api('DELETE',f'/api/v1/conversations/{CONV}/messages/{m["id"]}',an2,expected=(200,204))
        for p in pushed:media_driver.remove_device_file(adapter,p)
        removed=all(subprocess.run(['adb','-s',SERIAL,'shell','test','!','-e',p],timeout=15).returncode==0 for p in pushed)
        manifest['cleanup'].append({'owned_messages_removed':hids(an2)==baseline,'pushed_paths_removed':removed})
        assert removed
        assert hids(an2)==baseline
        save()

def run028(an):
    # Reuse the existing real STOMP protocol client against already verified
    # isolated seed accounts. No registration, push injection, or fake frames.
    sj._load_helpers()
    from call_e2e import StompConnection, frame_json, signal
    b,bid=actor('+84900000002');assert bid!=AN
    baseline=call_history(an)
    peer=StompConnection('ws://127.0.0.1:8080/ws',b,'Binh')
    ids=[]
    try:
        start_segment('android-outgoing-peer-reject')
        open_app();open_chat();tapid('callButton')
        checkpoint('actual-android-mic-prompt',dialog_permission,timeout=25)
        assert not perm_granted('RECORD_AUDIO')
        allow();checkpoint('outgoing-ringing',call_surface,timeout=25,allowed={PKG})
        assert perm_granted('RECORD_AUDIO')
        frame=peer.wait_for(lambda f:(e:=frame_json(f)) is not None and e.get('eventType')=='CALL_INVITE' and e.get('fromUserId')==AN,15,'Android INVITE')
        inv=frame_json(frame);call_id=inv['callId'];assert inv['conversationId']==CONV
        ids.append(call_id);peer.send_call(CONV,signal('REJECT',call_id))
        e=peer.wait_event('CALL_REJECTED',call_id);assert e['payload']['reason']=='REJECTED'
        checkpoint('peer-rejected-ui',lambda z:call_surface(z) or chat(z),timeout=20,allowed={PKG})
        if not chat(last):keyback();checkpoint('outgoing-return',chat,allowed={PKG})
        end_segment()
        start_segment('android-incoming-decline')
        open_app();open_chat()
        call_id=str(uuid.uuid4());ids.append(call_id);peer.send_call(CONV,signal('INVITE',call_id))
        # Prefer real foreground incoming UI; Android may instead expose a
        # real live STOMP-driven high-priority notification. Both require the
        # decline control, followed by the matching server terminal event.
        deadline=time.monotonic()+7
        ns=nodes()
        while rid(ns,'incoming_decline') is None and time.monotonic()<deadline:ns=nodes()
        if rid(ns,'incoming_decline') is not None:
            checkpoint('actual-incoming-activity',lambda z:rid(z,'incoming_decline') is not None and rid(z,'incoming_peer_name') is not None,timeout=15,allowed={PKG})
            tap(rid(last,'incoming_decline'))
            inbound_surface='activity'
        else:
            adb('shell','cmd','statusbar','expand-notifications')
            checkpoint('actual-incoming-shade',lambda z:any_text(z,('Decline','Từ chối')) is not None,timeout=15)
            tap(any_text(last,('Decline','Từ chối')))
            inbound_surface='notification'
        manifest['assertions']['incoming_surface']=inbound_surface
        e=peer.wait_event('CALL_REJECTED',call_id,15);assert e['payload']['reason']=='REJECTED'
        if inbound_surface=='notification':adb('shell','cmd','statusbar','collapse')
        checkpoint('incoming-rejected-chat',chat,timeout=20,allowed={PKG})
        end_segment()
        start_segment('android-outgoing-peer-accept-and-end')
        open_app();open_chat();tapid('callButton')
        checkpoint('outgoing-second-ringing',call_surface,timeout=25,allowed={PKG})
        frame=peer.wait_for(lambda f:(e:=frame_json(f)) is not None and e.get('eventType')=='CALL_INVITE' and e.get('fromUserId')==AN,15,'Android INVITE')
        inv=frame_json(frame);call_id=inv['callId'];assert inv['conversationId']==CONV;ids.append(call_id)
        peer.send_call(CONV,signal('ACCEPT',call_id));peer.wait_event('CALL_ACCEPTED',call_id,15)
        checkpoint('accepted-connecting-ui',call_surface,timeout=18,allowed={PKG})
        peer.send_call(CONV,signal('END',call_id));e=peer.wait_event('CALL_ENDED',call_id,15)
        assert e['payload']['reason']=='COMPLETED'
        checkpoint('peer-ended-ui',lambda z:call_surface(z) or chat(z),timeout=20,allowed={PKG})
        if not chat(last):keyback();checkpoint('ended-return-chat',chat,allowed={PKG})
        end_segment()
        ha={c['callId']:c for c in call_history(an)};hb={c['callId']:c for c in call_history(b)}
        assert len(ids)==3 and len(set(ids))==3
        for call_id,expected in zip(ids,('REJECTED','REJECTED','COMPLETED')):
            assert ha[call_id]['endReason']==hb[call_id]['endReason']==expected and ha[call_id]['endedAt'] and hb[call_id]['endedAt']
        manifest['assertions']['ui_stomp_matched']=[{'call_id':i,'reason':ha[i]['endReason'],'both_actor_history':True} for i in ids]
        time.sleep(6)
        services=adb('shell','dumpsys','activity','services',PKG)
        (OUT/'services-after.txt').write_text(services)
        assert 'CallForegroundService' not in services,'call foreground service still active'
        audio=adb('shell','dumpsys','audio')
        (OUT/'audio-after.txt').write_text(audio)
        # Only claim absence of active recording where Android explicitly
        # reports recording client states; do not claim audio capture.
        active=[line.strip() for line in audio.splitlines() if PKG in line and re.search(r'(active.?true|active.?yes|active.?1)',line,re.I)]
        assert not active, 'active app audio recorder still present'
        manifest['assertions']['cleanup_call_service']={'service_absent':True,'active_recording_rows_found':len(active),'audio_dump_review_required':True,'real_audio_unproven':True,'peer_is_protocol_actor_not_webrtc_media_peer':True}
        manifest['cleanup'].append({'terminal_history_count':len(ids),'active_service_absent':True})
        save()
    finally:peer.close()

def run029(an):
    """Corrected experiment. Measurements and user-facing video are separate."""
    import math, statistics, csv
    from fixture013_record import foreground_package
    profile=OUT/'profile-corrected'
    profile.mkdir()
    report={'schema':2,'scope':'methodological correction on original sealed 903b760 product; not current main',
            'cold':[],'warm':[],'sensitivity':{},'errors':[]}
    manifest['assertions']['profiling']=report
    def persist():
        (profile/'observations.json').write_text(json.dumps(report,ensure_ascii=False,indent=2))
        save()
    def summary(v):
        assert v
        x=sorted(v); n=len(x)
        return {'n':n,'p50_median_ms':round(statistics.median(x),3),'p95_nearest_rank_ms':x[math.ceil(.95*n)-1],
                'p95_rank':math.ceil(.95*n),'min_ms':x[0],'max_ms':x[-1],'raw_ms':v}
    def remote_pid(name):
        q=subprocess.run(['adb','-s',SERIAL,'shell','pidof',name],capture_output=True,text=True,timeout=10)
        if q.returncode==1 and not q.stdout.strip():return None
        assert q.returncode==0,(name,q.returncode,q.stderr)
        ids=q.stdout.strip().split()
        assert len(ids)==1 and ids[0].isdigit(),(name,ids)
        return int(ids[0])
    def recording_off():
        assert remote_pid('screenrecord') is None,'recorder unexpectedly running during OFF measurements'
    def observe(pred,timeout=25):
        """Host-to-observable tree includes ADB transport, dump idle and polling latency.
        Never subtract a separately measured overhead or call this app-only latency.
        """
        deadline=time.monotonic()+timeout
        dump_ms=[]
        while True:
            t=time.monotonic();z=nodes();dump_ms.append(round((time.monotonic()-t)*1000,3))
            if pred(z):return z,dump_ms
            if time.monotonic()>=deadline:raise RuntimeError('timed UI state missing')
    def attest(tag,z,expected_pid=None,recorder='off'):
        assert inbox(z), f'{tag}: not in fixture inbox'
        p=remote_pid(PKG);assert p is not None
        if expected_pid is not None:assert p==expected_pid,(tag,p,expected_pid)
        activity=adb('shell','dumpsys','activity','activities')
        (profile/(tag+'-activity.txt')).write_text(activity)
        fg=foreground_package(activity);assert fg==PKG,(tag,fg)
        sr=remote_pid('screenrecord')
        assert (sr is None if recorder=='off' else sr is not None),(tag,sr,recorder)
        save_tree(z,profile/(tag+'-inbox-tree.json'))
        return {'pid':p,'foreground':fg,'screenrecord_pid':sr,'state':'Binh fixture inbox'}
    def action(z,tag,fn,pred):
        t=time.monotonic();fn();dispatch_done=time.monotonic()
        dest,dumps=observe(pred);observed=time.monotonic()
        return dest,{'state':tag,'input_dispatch_host_ms':round((dispatch_done-t)*1000,3),
                     'post_dispatch_observation_host_ms':round((observed-dispatch_done)*1000,3),
                     'total_host_to_observed_tree_ms':round((observed-t)*1000,3),
                     'tree_dump_ms':dumps,'dump_count':len(dumps)}
    def navigation(z,n,dwell,rows,phase):
        for i in range(n):
            assert inbox(z),f'{phase} #{i+1}: unexpected start screen'
            target=named(z,'Binh');assert target is not None
            z,a=action(z,'direct-chat',lambda:tap(target),chat)
            if dwell:time.sleep(dwell)
            z,b=action(z,'inbox',keyback,inbox)
            if dwell:time.sleep(dwell)
            rows.append({'round':i+1,'open':a,'back':b});persist()
        return z
    def nav_summary(rows):
        return {key:{metric:summary([r[key][metric] for r in rows])
                     for metric in ('input_dispatch_host_ms','post_dispatch_observation_host_ms','total_host_to_observed_tree_ms')}
                for key in ('open','back')}
    def metric_dump(tag,name,*args):
        raw=adb('shell','dumpsys',name,*args,timeout=60)
        (profile/f'{tag}-{name}.txt').write_text(raw)
        return raw
    def field(raw,pattern,cast=int):
        m=re.search(pattern,raw,re.M);assert m is not None,pattern
        return cast(m.group(1))
    def gfx_metrics(raw,p):
        assert field(raw,r'\*\* Graphics info for pid (\d+)')==p
        return {'pid':p,'stats_since_ns':field(raw,r'Stats since:\s*(\d+)ns'),
                'frames':field(raw,r'Total frames rendered:\s*(\d+)'),
                'janky_frames':field(raw,r'^Janky frames:\s*(\d+)'),
                'jank_percent':field(raw,r'^Janky frames:\s*\d+\s*\(([\d.]+)%\)',float),
                'frame_p50_ms':field(raw,r'^50th percentile:\s*(\d+)ms'),
                'frame_p95_ms':field(raw,r'^95th percentile:\s*(\d+)ms')}
    def memory(tag,p):
        raw=metric_dump(tag,'meminfo',PKG)
        assert field(raw,r'\*\* MEMINFO in pid (\d+)')==p
        return {'pid':p,'pss_kb':field(raw,r'TOTAL PSS:\s*(\d+)'),
                'rss_kb':field(raw,r'TOTAL RSS:\s*(\d+)'),
                'swap_pss_kb':field(raw,r'TOTAL SWAP PSS:\s*(\d+)')}
    def cpu_ticks(tag,p):
        # CPU time from main process /proc stat, not dumpsys cpuinfo snapshot.
        # If Android blocks this optional read, preserve explicit unavailability.
        begin=time.monotonic()
        try:
            raw=adb('shell','run-as',PKG,'cat',f'/proc/{p}/stat')
            end=time.monotonic()
            (profile/(tag+'-proc-stat.txt')).write_text(raw)
            tail=raw[raw.rindex(')')+2:].split()
            return {'pid':p,'utime_ticks':int(tail[11]),'stime_ticks':int(tail[12]),
                    'starttime_ticks':int(tail[19]),'host_midpoint_s':(begin+end)/2,
                    'read_host_ms':round((end-begin)*1000,3)}
        except (subprocess.SubprocessError,ValueError,IndexError) as e:
            return {'pid':p,'unavailable':type(e).__name__}
    def cpu_rate(before,after,hz):
        if not hz or 'unavailable' in before or 'unavailable' in after:
            return {'status':'UNAVAILABLE','reason':'kernel CLK_TCK or /proc stat unavailable'}
        assert before['pid']==after['pid'] and before['starttime_ticks']==after['starttime_ticks']
        delta=after['utime_ticks']+after['stime_ticks']-before['utime_ticks']-before['stime_ticks']
        wall=after['host_midpoint_s']-before['host_midpoint_s'];assert wall>0 and delta>=0
        return {'status':'MEASURED','ticks_delta':delta,'clk_tck':hz,'host_window_s':round(wall,3),
                'process_cpu_seconds':round(delta/hz,3),
                'mean_cpu_percent_one_core_basis':round(100*delta/hz/wall,3),
                'scope':'main process ticks; host interval includes reset/read and observation overhead, not app-only workload'}
    recording_off()
    report['environment']={'avd':adb('emu','avd','name').splitlines()[0],
        'api':adb('shell','getprop','ro.build.version.sdk'),
        'emulator_abi':adb('shell','getprop','ro.product.cpu.abi'),
        'display_size':adb('shell','wm','size'),'density':adb('shell','wm','density'),
        'animator_duration_scale':adb('shell','settings','get','global','animator_duration_scale'),
        'transition_animation_scale':adb('shell','settings','get','global','transition_animation_scale'),
        'window_animation_scale':adb('shell','settings','get','global','window_animation_scale'),
        'host_cpu_count':os.cpu_count()}
    try: hz=int(adb('shell','getconf','CLK_TCK'))
    except (subprocess.SubprocessError,ValueError):hz=None
    report['environment']['clk_tck']=hz
    # 20 process-cold launches; all have no process before am start. A
    # warm filesystem/OS cache is not a true reboot/cold-storage benchmark.
    for i in range(20):
        recording_off()
        adb('shell','am','force-stop',PKG)
        deadline=time.monotonic()+8
        while remote_pid(PKG) is not None:
            assert time.monotonic()<deadline,'force-stop did not remove process'
            time.sleep(.2)
        t=time.monotonic();raw=adb('shell','am','start','-W','-n',MAIN);done=time.monotonic()
        (profile/f'cold-{i+1:02d}-am-start.txt').write_text(raw)
        total=field(raw,r'^TotalTime:\s*(\d+)')
        wait=field(raw,r'^WaitTime:\s*(\d+)')
        launch_state=re.search(r'^LaunchState:\s*(\S+)',raw,re.M)
        if launch_state:assert launch_state.group(1)=='COLD',raw
        z,dumps=observe(inbox);obs=time.monotonic()
        identity=attest(f'cold-{i+1:02d}',z)
        report['cold'].append({'round':i+1,'process_absent_before':True,'pid_after':identity['pid'],
                               'launch_state':launch_state.group(1) if launch_state else 'not reported',
                               'am_total_ms':total,'am_wait_ms':wait,'am_command_host_ms':round((done-t)*1000,3),
                               'after_am_tree_observe_host_ms':round((obs-done)*1000,3),
                               'am_to_inbox_observed_tree_host_ms':round((obs-t)*1000,3),
                               'tree_dump_ms':dumps,'dump_count':len(dumps),'identity':identity})
        persist()
    report['cold_summary']={k:summary([r[k] for r in report['cold']]) for k in
        ('am_total_ms','am_wait_ms','am_command_host_ms','after_am_tree_observe_host_ms','am_to_inbox_observed_tree_host_ms')}
    # Last authenticated process becomes warm. No HOME/force-stop between
    # warm-up, snapshots, or any measured nav round.
    pid=remote_pid(PKG);assert pid==report['cold'][-1]['pid_after']
    z,_=observe(inbox); warmup=[]
    z=navigation(z,3,0,warmup,'warm-up')
    report['warmup']=warmup
    time.sleep(2)
    z,_=observe(inbox)
    report['warm_before']=attest('warm-before',z,pid)
    report['memory_before']=memory('warm-before',pid)
    metric_dump('warm-before-cpu-snapshot','cpuinfo')
    report['warm_cpu_before']=cpu_ticks('warm-before',pid)
    # Reset immediately before workload, without any cold launch, recorder or
    # screen state changes. Read reset's prior stats for epoch check.
    prior=metric_dump('warm-pre-reset','gfxinfo',PKG)
    prior_epoch=field(prior,r'Stats since:\s*(\d+)ns')
    metric_dump('warm-reset','gfxinfo',PKG,'reset')
    start=time.monotonic()
    z=navigation(z,30,0,report['warm'],'warm-off')
    elapsed=time.monotonic()-start
    after_gfx=metric_dump('warm-after','gfxinfo',PKG,'framestats')
    report['warm_cpu_after']=cpu_ticks('warm-after',pid)
    report['warm_gfx']=gfx_metrics(after_gfx,pid)
    assert report['warm_gfx']['stats_since_ns']>prior_epoch,'gfxinfo reset epoch did not advance'
    assert report['warm_gfx']['frames']>0
    report['warm_gfx']['prior_reset_epoch_ns']=prior_epoch
    report['warm_elapsed_host_s']=round(elapsed,3)
    time.sleep(2)
    z,_=observe(inbox)
    report['warm_after']=attest('warm-after',z,pid)
    report['memory_after']=memory('warm-after',pid)
    metric_dump('warm-after-cpu-snapshot','cpuinfo')
    report['warm_cpu']=cpu_rate(report['warm_cpu_before'],report['warm_cpu_after'],hz)
    report['warm_summary']=nav_summary(report['warm'])
    report['warm_scope']='same PID; identical foreground Binh inbox before/after; three warm-up roundtrips; no recorder or Home; 30 no-dwell roundtrips; reset epoch advanced; snapshot memory cannot prove leak'
    persist()
    # Exploratory recorder sensitivity, separate from corrected primary metrics.
    # Same PID and state, 6 paired roundtrips/arm, same 3.5s inter-action dwell,
    # reset each arm, OFF then ON (order confound; no causal effect assertion).
    for condition in ('off','on'):
        tag='sensitivity-'+condition
        z,_=observe(inbox);time.sleep(2)
        diag=None
        if condition=='on':
            diag=ScreenRecording(profile/'sensitivity-on-diagnostic.mp4')
            diag.start()
        try:
            arm={'rounds':[],'condition':condition,'dwell_after_observed_state_s':3.5}
            report['sensitivity'][condition]=arm
            arm['before']=attest(tag+'-before',z,pid,condition)
            prior=metric_dump(tag+'-pre-reset','gfxinfo',PKG)
            prior_epoch=field(prior,r'Stats since:\s*(\d+)ns')
            metric_dump(tag+'-reset','gfxinfo',PKG,'reset')
            start=time.monotonic()
            z=navigation(z,6,3.5,arm['rounds'],tag)
            arm['elapsed_host_s']=round(time.monotonic()-start,3)
            arm['gfx']=gfx_metrics(metric_dump(tag+'-after','gfxinfo',PKG,'framestats'),pid)
            assert arm['gfx']['stats_since_ns']>prior_epoch and arm['gfx']['frames']>0
            arm['gfx']['prior_reset_epoch_ns']=prior_epoch
            arm['after']=attest(tag+'-after',z,pid,condition)
            arm['summary']=nav_summary(arm['rounds'])
            if diag is not None:
                # This original is diagnostic timing only; no acceptance
                # screenshots or artificial holds in measured intervals.
                arm['diagnostic_original']=diag.finish_diagnostic()
            persist()
        finally:
            if diag is not None and diag.process is not None and diag.process.poll() is None:diag.close_process()
    recording_off()
    report['sensitivity_scope']='exploratory OFF then ON on same warm PID/fixture, identical 6 roundtrips and 3.5s dwell; reset each arm. Small n, order/thermal/cache confounding, not a causal recorder or product effect estimate. ON diagnostic clip is not acceptance evidence.'
    persist()
    # Natural continuous visual demonstration, independent of all timed
    # measurements. Cold replay + three navigation roundtrips in one raw take.
    # Each observable state held by existing strict checkpoint; no HOME between.
    adb('shell','am','force-stop',PKG)
    start_segment('natural-navigation-demo')
    adb('shell','am','start','-n',MAIN)
    wait_inbox('demo-cold-launch-inbox')
    for i in range(3):
        tap(named(last,'Binh'))
        checkpoint(f'demo-{i+1}-open-direct-chat',chat,timeout=35,allowed={PKG})
        keyback()
        checkpoint(f'demo-{i+1}-back-inbox',inbox,timeout=35,allowed={PKG})
    end_segment()
    recording_off()
    report['video_scope']='login clip and one natural cold-launch + 3 open/back roundtrip demonstration original; no Home between actions, no stitching or speed change. Separate from numeric benchmarks.'
    report['percentiles']='p50 arithmetic average of middle two if even, p95 nearest rank ceil(0.95*n); sensitivity n6 p95=max by convention'
    report['limitations']='single API36 software emulator and exact original sealed APK; host timings include input dispatch, transport, tree dump, idle and polling; Android gfxinfo app frame metrics are emulator metrics; no causal product regression, physical-device SLA, leak inference, or attribution to latest main'
    report['error_count']=0
    persist()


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
    if MODE.startswith('024'):run024(an)
    elif MODE=='027':run027(an)
    elif MODE=='028':run028(an)
    else:run029(an)
    manifest['status']='SCOPED_ASSERTIONS_PASS_PENDING_VISUAL_REVIEW'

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


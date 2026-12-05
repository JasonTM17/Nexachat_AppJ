#!/usr/bin/env python3
"""ID012: real encrypted Room / REST / STOMP / UI evidence before controlled cleanup."""
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import traceback
import uuid
import urllib.request

sys.path.insert(0, str(pathlib.Path(os.environ["GITHUB_WORKSPACE"])/"tools/e2e/device"))
sys.path.insert(0, str(pathlib.Path(os.environ["GITHUB_WORKSPACE"])/"tools/e2e"))
from adb_ui import Device
from fixture013_record import ScreenRecording, Pacer
from fixture013_semantics import password_input_entered
import patch_window as patch
import stable_journeys as journeys
from e2e_common import Client
from realtime_probe import FrameReader

SERIAL = 'emulator-5554'
PKG = 'com.nexachat.debug'
STAGE = 'after'
MODE = 'room012'
assert os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
RUNNER_TEMP = pathlib.Path(os.environ['RUNNER_TEMP'])
OUT = RUNNER_TEMP / 'nexa-fixture013' / 'room012-pre-cleanup'
APK = RUNNER_TEMP / 'nexa-fixture-apk' / 'app.apk'
OUT.mkdir(parents=True, exist_ok=False)
IDENTITY = json.loads((APK.parent / 'identity.json').read_text())
AN = '11111111-1111-4111-8111-111111111111'
MARKER = 'AuditRoom012' + uuid.uuid4().hex
ORIGINAL = MARKER
CONV = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa'
OTHER = 'NexaChat Team'
EMPTY = ('', 'Message', 'Nhắn tin', 'Encrypted message', 'Tin nhắn được mã hóa')


def adb(*args, timeout=30):
    return subprocess.check_output(['adb', '-s', SERIAL, *args], timeout=timeout, text=True).strip()


assert adb('emu', 'avd', 'name').splitlines()[0] == 'nexachat-audit'
assert adb('shell', 'getprop', 'ro.build.version.sdk') == '36'
assert 'Success' in adb('install', '-r', '-g', str(APK), timeout=180)
assert adb('shell', 'pm', 'clear', PKG) == 'Success'
adb('shell', 'pm', 'grant', PKG, 'android.permission.POST_NOTIFICATIONS')
ui = Device(SERIAL)
last_nodes = []
rec = ScreenRecording(OUT / (STAGE + '.mp4'))
manifest = dict(stage=STAGE, run_id=os.environ['GITHUB_RUN_ID'],
                workflow_commit=os.environ['GITHUB_SHA'], source_identity=IDENTITY,
                environment='isolated fixture API36 emulator', status='HOLD',
                scope='ID012 controlled harness failure; actual UI/Room/REST/STOMP pre-cleanup, independent cleanup verdict', mode=MODE,
                checkpoints=[], segments=[])


def save():
    (OUT / 'manifest.json').write_text(json.dumps(manifest, indent=2))


def nodes():
    return patch.ui_nodes(ui, timeout=8)


def byid(ns, key):
    return patch.node_by_id(ns, key)


def named(ns, name):
    return patch.named_conversation_row(ns, name)


def keyboard_hidden():
    return 'mInputShown=true' not in adb('shell', 'dumpsys', 'input_method', timeout=10)


def chat(ns, title='Binh'):
    return (byid(ns, 'messageInput') is not None
            and byid(ns, 'chatToolbar') is not None
            and named(ns, title) is not None)


def text_is(ns, expected):
    n = byid(ns, 'messageInput')
    return n is not None and n.text == expected


def inbox(ns):
    done = byid(ns, 'streakMilestoneDone')
    if done is not None:
        # Retain the original recording through the transient seeded modal.
        time.sleep(3.5)
        ui.tap_node(done)
        return False
    return patch.inbox_visible(ns) and named(ns, 'Binh') is not None


def draft_inbox(ns):
    return inbox(ns) and any(MARKER in n.text and
        ('Draft:' in n.text or 'Nháp:' in n.text) for n in ns)


def checkpoint(name, predicate, timeout=18):
    """Observe state first, then give the viewer a full 3.5 second raw hold."""
    global last_nodes
    started = time.monotonic()
    deadline = started + timeout
    while True:
        rec.ensure_live()
        last_nodes = nodes()
        if predicate(last_nodes):
            break
        if time.monotonic() >= deadline:
            # Log only names, safe expected/actual synthetic draft text from this fixture.
            if byid(last_nodes, 'chatToolbar') is not None:
                field = byid(last_nodes, 'messageInput')
                manifest['last_composer_text'] = field.text if field is not None else None
            raise RuntimeError('not observed: ' + name)
        time.sleep(.25)
    observed = time.monotonic()
    time.sleep(3.5)
    held = time.monotonic() - observed
    rec.ensure_live()
    fg = rec.foreground()
    assert fg == PKG, fg
    ui.screenshot(str(OUT / (name + '.png')))
    event = dict(kind='semantic:' + name, command_success=True,
                 start_s=round(started - pacer.start, 3),
                 completion_s=round(observed - pacer.start, 3),
                 held_s=round(held, 3),
                 checkpoint_s=round(time.monotonic() - pacer.start, 3),
                 foreground_package=fg)
    pacer.events.append(event)
    manifest['checkpoints'] = pacer.events
    save()
    print('OBSERVED', name, 'held', round(held, 3), flush=True)


def tap_id(key):
    n = byid(last_nodes, key)
    assert n is not None, key
    ui.tap_node(n)


def login_entry(key, value, label):
    tap_id(key)
    checkpoint(label + '-focus', lambda ns: (n := byid(ns, key)) is not None and
               n.attrs.get('focused') == 'true')
    n = byid(last_nodes, key)
    if n.text and n.text not in ('Phone number', 'Số điện thoại', 'Password', 'Mật khẩu'):
        ui.move_end()
        ui.delete_chars(len(n.text))
    ui.type_text(value)
    checkpoint(label + '-entered', lambda ns: (n := byid(ns, key)) is not None and
               (n.text == value if key == 'phoneInput' else password_input_entered(n, value)))
    ui.key('KEYCODE_BACK')
    checkpoint(label + '-keyboard-dismissed',
               lambda ns: byid(ns, key) is not None and keyboard_hidden())


def server_counts():
    """Read only the immutable, labeled Docker container of this disposable fixture."""
    cid = os.environ['NEXACHAT_E2E_DB_CONTAINER']
    fid = os.environ['NEXACHAT_E2E_FIXTURE_ID']
    assert re.fullmatch(r'[0-9a-f]{64}', cid)
    assert re.fullmatch(r'[0-9a-f-]{36}', fid)
    assert os.environ['NEXACHAT_E2E_DB_NAME'] == 'nexachat'
    env = {'PATH': os.environ['PATH'], 'HOME': os.environ['HOME'], 'DOCKER_HOST': 'unix:///var/run/docker.sock'}
    fmt = '{{.Id}}|{{.State.Running}}|{{index .Config.Labels "io.nexachat.e2e.fixture"}}|{{index .Config.Labels "io.nexachat.e2e.db"}}'
    identity = subprocess.check_output(['docker', 'inspect', '--type', 'container', '--format', fmt, cid], env=env, timeout=15, text=True).strip()
    assert identity == f'{cid}|true|{fid}|nexachat'
    query = ("SELECT count(*) FILTER (WHERE sender_id='" + AN +
             "'), count(*) FILTER (WHERE content LIKE '%" + MARKER +
             "%') FROM messages")
    val = subprocess.check_output(['docker','exec',cid,'psql','-At','-U','nexachat','-d','nexachat','-c',query], env=env, timeout=15, text=True).strip()
    first, second = val.split('|')
    manifest['fixture_id'] = fid
    return {'an_message_count': int(first), 'marker_message_count': int(second)}


def room_probe():
    output = adb('shell','content','call','--uri','content://com.nexachat.debug.audit.room',
                 '--method','capture','--arg',MARKER, timeout=20)
    expected = {'draftCount','outboxCount','messageCount'}
    pairs = re.findall(r'\b(draftCount|outboxCount|messageCount)=(\d+)\b', output)
    values = {k:int(v) for k,v in pairs}
    assert len(pairs) == 3 and set(values) == expected, 'Room provider unavailable or malformed'
    return values


def capture_and_cleanup():
    client = journeys.RecordingClient(Client('http://127.0.0.1:8080'))
    ctx = dict(evidence_root=OUT/'failure-evidence', client=client,
               adb=journeys.Adb(SERIAL), device=ui, helpers=(None,None,patch),
               room_probe=room_probe)
    def run(row, context):
        reader = None
        msg_id = None
        peer_token = None
        try:
            # Actual independent REST/STOMP control event on the owned seeded conversation.
            peer = client.post('/api/v1/auth/login',body={'phone':'+84900000002','password':'password123'})
            an = client.post('/api/v1/auth/login',body={'phone':'+84900000001','password':'password123'})
            assert peer.status == an.status == 200
            peer_token = peer.json()['accessToken']; an_token = an.json()['accessToken']
            assert an.json()['user']['id'] == AN
            reader = FrameReader('ws://127.0.0.1:8080/ws', an_token, native_client=True)
            reader.subscribe('/topic/conversations.'+CONV)
            time.sleep(.5)
            control = journeys._offline_send_rest(client, lambda:peer_token,CONV,'AuditRoom012Control'+uuid.uuid4().hex)
            msg_id = control['id']
            seen = False
            for envelope in reader.events(7):
                data = envelope.get('payload') or {}
                if envelope.get('eventType') == 'MESSAGE_CREATED' and data.get('id') == msg_id:
                    context['stomp_events'].append({'eventType':'MESSAGE_CREATED','messageId':msg_id,'destination':envelope.get('_destination')})
                    seen = True
                    break
            assert seen, 'real STOMP control event not observed'
            history = journeys._offline_history(client,lambda:an_token,CONV)
            assert any(x.get('id')==msg_id for x in history)
            assert not any(x.get('content')==MARKER for x in history)
            assert room_probe() == {'draftCount':1,'outboxCount':0,'messageCount':0}, 'unexpected Room fixture state'
            # This is deliberate harness failure, NOT a product failure claim.
            raise journeys.HarnessError('CONTROLLED_ID012_EVIDENCE_FAILURE')
        except Exception as error:
            journeys._capture_pre_cleanup_failure(context,error)
            raise
        finally:
            # Only this declared disposable AVD and the exact test-created message.
            errors=[]
            try:
                if msg_id is not None:
                    response=client.delete('/api/v1/conversations/'+CONV+'/messages/'+msg_id,token=peer_token)
                    if response.status!=204: errors.append('control delete HTTP '+str(response.status))
            except Exception: errors.append('control delete failed')
            try:
                assert adb('shell','pm','clear',PKG)=='Success'
                assert room_probe()=={'draftCount':0,'outboxCount':0,'messageCount':0}
            except Exception: errors.append('disposable app data cleanup not verified')
            if reader is not None:
                try: reader.close()
                except Exception: errors.append('STOMP close failed')
            context['cleanup_completed']=not errors
            context['cleanup_errors']=errors
    result=journeys.execute_rows([journeys.ROW_BY_ID['auth-login']],ctx,runner=run,max_attempts=1)[0]
    manifest['controlled_result']=result
    attempt=OUT/'failure-evidence'/'auth-login'/'attempt-1'
    pre=attempt/'pre-cleanup'
    failure=json.loads((pre/'failure.json').read_text())
    assert result['status']=='FAIL_HARNESS_OR_ENVIRONMENT' and result['reason']=='CONTROLLED_ID012_EVIDENCE_FAILURE'
    assert result['attempts'][0]['primary_status']=='FAIL_HARNESS_OR_ENVIRONMENT'
    assert result['attempts'][0]['cleanup_status']=='SUCCEEDED'
    assert failure['room_db']['status']=='CAPTURED'
    assert json.loads((pre/'room.json').read_text())=={'draftCount':1,'outboxCount':0,'messageCount':0}
    assert all((pre/f).is_file() and (pre/f).stat().st_size>0 for f in ['screen.png','ui-tree.txt','rest-transcript.json','stomp-transcript.json','room.json'])
    assert json.loads((pre/'stomp-transcript.json').read_text())[0]['eventType']=='MESSAGE_CREATED'
    pre_rest=json.loads((pre/'rest-transcript.json').read_text())
    assert not any(x['method']=='DELETE' for x in pre_rest), 'cleanup leaked into pre-capture transcript'
    manifest['room_pre_cleanup']=json.loads((pre/'room.json').read_text())
    manifest['room_after_cleanup']=room_probe()
    manifest['evidence_capture_order']='PRE_CLEANUP_CAPTURE_BEFORE_OWNED_DATA_CLEAR'
    save()

def rest_identity():
    body = json.dumps({'phone': '+84900000001', 'password': 'password123'}).encode()
    req = urllib.request.Request('http://127.0.0.1:8080/api/v1/auth/login', data=body,
                                 headers={'Content-Type': 'application/json',
                                          'Accept': 'application/json'}, method='POST')
    with urllib.request.urlopen(req, timeout=20) as resp:
        assert resp.status == 200
        data = json.loads(resp.read())
    assert data['user']['id'] == AN
    manifest['rest_identity'] = AN


try:
    manifest['server_before'] = server_counts()
    assert manifest['server_before']['marker_message_count'] == 0
    save()
    rec.start()
    pacer = Pacer(rec.ensure_live, rec.foreground)
    adb('shell', 'am', 'start', '-n', PKG + '/com.nexachat.MainActivity')
    checkpoint('01-login-form', patch.login_form_visible, 30)
    login_entry('phoneInput', '+84900000001', '02-phone')
    login_entry('passwordInput', 'password123', '03-password')
    tap_id('primaryAction')
    checkpoint('04-authenticated-inbox', inbox, 55)
    ui.tap_node(named(last_nodes, 'Binh'))
    checkpoint('05-binh-chat-empty-composer',
               lambda ns: chat(ns) and byid(ns, 'messageInput').text in
               ('', 'Message', 'Nhắn tin', 'Encrypted message', 'Tin nhắn được mã hóa'), 25)
    tap_id('messageInput')
    checkpoint('06-composer-focused',
               lambda ns: chat(ns) and byid(ns, 'messageInput').attrs.get('focused') == 'true')
    ui.type_text(ORIGINAL)
    checkpoint('07-original-unsent-draft', lambda ns: chat(ns) and text_is(ns, ORIGINAL))
    manifest['entered_text'] = byid(last_nodes, 'messageInput').text
    save()
    ui.key('KEYCODE_BACK')
    checkpoint('08-keyboard-dismissed-unsent-draft',
               lambda ns: chat(ns) and text_is(ns, ORIGINAL) and keyboard_hidden())
    ui.key('KEYCODE_BACK')
    checkpoint('09-inbox-draft-preview', draft_inbox, 25)
    # Preserve independent pre-cleanup evidence even if the video gate subsequently fails.
    # Record through the controlled cleanup and real launcher transition, with the
    # screen recorder still running; a static ending can have a short encoded PTS.
    capture_and_cleanup()
    save()
    adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
    time.sleep(4.0)
    manifest['segments'].append({'name':'uncut-through-controlled-cleanup','video':rec.finish(pacer.events),
                                 'checkpoints':list(pacer.events)})
    save()
    manifest['server_after'] = server_counts()
    assert manifest['server_after'] == manifest['server_before']
    manifest['status'] = 'CONTROLLED_FAILURE_EVIDENCE_PASS_PENDING_VISUAL_REVIEW'
except BaseException as error:
    manifest['error'] = str(error)
    traceback.print_exc()
    try:
        ui.screenshot(str(OUT / 'failure-final.png'))
    except Exception:
        pass
    try:
        if rec.process is not None and rec.process.poll() is None:
            manifest['diagnostic_video'] = rec.finish_diagnostic()
    except Exception as capture:
        manifest['capture_error'] = str(capture)
    raise
finally:
    if rec.process is not None:
        rec.close_process()
        rec.cleanup_remote()
    save()

#!/usr/bin/env python3
"""Independent uncut ID016 journeys: exact unsent draft, thread isolation, restart."""
import json
import os
import pathlib
import re
import subprocess
import sys
import time
import traceback
import urllib.request

from adb_ui import Device
from fixture013_record import ScreenRecording, Pacer
from fixture013_semantics import password_input_entered
import patch_window as patch

SERIAL = 'emulator-5554'
PKG = 'com.nexachat.debug'
STAGE = 'after'
MODE = sys.argv[1]
assert MODE in ('cross-thread', 'force-stop')
assert os.environ.get('GITHUB_ACTIONS') == 'true' and os.environ.get('RUNNER_ENVIRONMENT') == 'github-hosted'
RUNNER_TEMP = pathlib.Path(os.environ['RUNNER_TEMP'])
OUT = RUNNER_TEMP / 'nexa-fixture013' / ('draft-lifecycle-' + MODE)
APK = RUNNER_TEMP / 'nexa-fixture-apk' / 'app.apk'
OUT.mkdir(parents=True, exist_ok=False)
IDENTITY = json.loads((APK.parent / 'identity.json').read_text())
AN = '11111111-1111-4111-8111-111111111111'
MARKER = 'AuditDraftKeep' + ('Cross' if MODE == 'cross-thread' else 'Restart')
ORIGINAL = '          ' + MARKER + ' '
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
                scope='ID016 exact draft isolation and persistence; no send', mode=MODE,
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


def pid():
    result = subprocess.run(['adb','-s',SERIAL,'shell','pidof',PKG], capture_output=True, text=True, timeout=10)
    if result.returncode == 1 and not result.stdout.strip():
        return None
    assert result.returncode == 0 and result.stdout.strip().isdigit(), 'ambiguous app process identity'
    return result.stdout.strip()


def stop_checkpoint():
    """Record the real launcher gap and verify process death before restart."""
    started = time.monotonic()
    old = pid()
    assert old is not None
    adb('shell','am','force-stop',PKG)
    deadline = time.monotonic()+8
    while pid() is not None or rec.foreground() == PKG:
        rec.ensure_live()
        assert time.monotonic() < deadline, 'force-stop did not remove app process'
        time.sleep(.25)
    observed = time.monotonic()
    time.sleep(3.5)
    rec.ensure_live()
    assert pid() is None and rec.foreground() != PKG
    ui.screenshot(str(OUT/'10-force-stopped.png'))
    pacer.events.append(dict(kind='semantic:10-force-stopped',command_success=True,
          start_s=round(started-pacer.start,3),completion_s=round(observed-pacer.start,3),
          held_s=round(time.monotonic()-observed,3),checkpoint_s=round(time.monotonic()-pacer.start,3),
          foreground_package=rec.foreground()))
    manifest['old_pid']=old
    manifest['checkpoints']=pacer.events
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
    if MODE == 'cross-thread':
        target = named(last_nodes, OTHER)
        assert target is not None, 'owned second seeded conversation missing'
        ui.tap_node(target)
        checkpoint('10-other-thread-empty-no-leak', lambda ns: chat(ns, OTHER) and byid(ns,'messageInput').text in EMPTY, 20)
        manifest['other_thread_empty'] = True
        ui.key('KEYCODE_BACK')
        checkpoint('11-returned-inbox-with-draft', draft_inbox, 20)
        ui.tap_node(named(last_nodes, 'Binh'))
        checkpoint('12-original-thread-exact-draft', lambda ns: chat(ns) and text_is(ns, ORIGINAL), 20)
    else:
        stop_checkpoint()
        adb('shell','am','start','-n',PKG+'/com.nexachat.MainActivity')
        checkpoint('11-relaunched-inbox-with-draft', draft_inbox, 30)
        new = pid()
        assert new is not None and new != manifest['old_pid'], 'process was not truly restarted'
        manifest['new_pid']=new
        ui.tap_node(named(last_nodes, 'Binh'))
        checkpoint('12-restarted-thread-exact-draft', lambda ns: chat(ns) and text_is(ns, ORIGINAL), 20)
    manifest['restored_text'] = byid(last_nodes, 'messageInput').text
    assert manifest['restored_text'] == ORIGINAL
    save()
    manifest['natural_exit_started_s'] = round(time.monotonic()-pacer.start,3)
    adb('shell', 'input', 'keyevent', 'KEYCODE_HOME')
    time.sleep(3.5)
    assert rec.foreground() != PKG
    rec.ensure_live()
    manifest['natural_exit_completed_s'] = round(time.monotonic()-pacer.start,3)
    manifest['segments'].append({'name': 'uncut', 'video': rec.finish(pacer.events),
                                 'checkpoints': list(pacer.events)})
    save()
    manifest['server_after'] = server_counts()
    assert manifest['server_after'] == manifest['server_before']
    rest_identity()
    manifest['status'] = 'LIFECYCLE_RETEST_PENDING_VISUAL_REVIEW'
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

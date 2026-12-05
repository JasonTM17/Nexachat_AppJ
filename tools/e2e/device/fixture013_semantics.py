"""ID013 only: additional observed-state holds around the existing auth-login runner.

Derived from pinned stable_journeys._assert_device_account_an and
patch_window.fill_login_field. No product code; no timing-neutral race claim.
"""
from contextlib import contextmanager
import time


def observe(pacer, name, predicate, *, timeout=15):
    """Check a real UI hierarchy predicate, hold, and recheck it before advancing.

    Logs only a fixed checkpoint name, timing and foreground. No field values.
    Two sampled checks + recorded footage; human must verify continuous visibility.
    """
    started = pacer.clock()
    deadline = started + timeout
    while True:
        pacer.ensure_live()
        if predicate():
            break
        if pacer.clock() >= deadline:
            raise RuntimeError('semantic checkpoint not observed: ' + name)
        pacer.sleep(0.3)
    completed = pacer.clock()
    pacer.sleep(pacer.hold)
    held = pacer.clock() - completed
    pacer.ensure_live()
    if held < 3.0 or not predicate():
        raise RuntimeError('semantic checkpoint not stable: ' + name)
    foreground = pacer.foreground()
    if foreground != 'com.nexachat.debug':
        raise RuntimeError('semantic checkpoint not in NexaChat: ' + name)
    ended = pacer.clock()
    pacer.events.append({'kind': 'semantic:' + name, 'command_success': True,
        'start_s': round(started-pacer.start,3), 'completion_s': round(completed-pacer.start,3),
        'held_s': round(held,3), 'checkpoint_s': round(ended-pacer.start,3),
        'foreground_package': foreground})


def password_input_entered(node, expected):
    """Verify the expected fixture input without treating XML as pixel evidence.

    Android accessibility may return raw text even though the display is masked.
    Require focused password semantics plus exact fixture input or a mask with
    matching length. The video reviewer alone decides whether pixels are masked.
    """
    if (node is None or not expected or node.attrs.get('password') != 'true'
            or node.attrs.get('focused') != 'true'):
        return False
    text = node.text
    return bool(text) and (text == expected or (
        len(text) == len(expected) and all(c in '•●*' for c in text)))


@contextmanager
def observe_auth_journey(sj, context, pacer):
    """Keep run_registered_row and all its REST assertions. Wrap only auth-case helpers."""
    if context['row'].id != 'auth-login' or not context['reset_app_data']:
        raise RuntimeError('fixture013 recorder only supports fresh auth-login')
    patch = context['helpers'][2]
    old_fill = patch.fill_login_field
    old_assert = sj._assert_device_account_an
    ui = context['device']
    def nodes(): return patch.ui_nodes(ui, timeout=8)
    def field(field_id): return patch.node_by_id(nodes(), field_id)
    def hold(name, check): return observe(pacer,name,check)
    def fill_login_field(device, field_id, value):
        if device is not ui or field_id not in ('phoneInput','passwordInput'):
            raise RuntimeError('unexpected fixture login field')
        if field_id == 'phoneInput':
            hold('01-login-form', lambda: patch.login_form_visible(nodes()))
        n=field(field_id)
        patch.check(n is not None, f'login field {field_id} is not visible')
        ui.tap_node(n)
        def focused():
            n=field(field_id)
            return n is not None and n.attrs.get('focused')=='true'
        label='phone' if field_id=='phoneInput' else 'password'
        hold(('02-' if label=='phone' else '04-')+label+'-focused', focused)
        n=field(field_id)
        patch.check(n is not None and n.attrs.get('focused')=='true', f'login field {field_id} lost focus')
        if n.text:
            ui.move_end(); ui.delete_chars(len(n.text))
        ui.type_text(value)
        if label=='phone':
            hold('03-phone-entered',lambda: (n:=field(field_id)) is not None and n.text==value)
        else:
            # Secure-input semantics are not visual masking proof. Keep the stable
            # checkpoint name; the original MP4 must show the masked state >=3s.
            hold('05-password-masked', lambda: password_input_entered(field(field_id), value))
    def assert_device_account_an(device, actual_patch, evidence_dir, fresh_login):
        if device is not ui or actual_patch is not patch or not fresh_login:
            raise RuntimeError('unexpected fixture auth context')
        patch.sign_in_as_device_account(ui,evidence_dir)
        hold('06-inbox-visible',lambda: patch.inbox_visible(nodes()))
        profile=patch.node_by_id(nodes(),'inboxUserAvatar')
        if profile is None:
            raise sj.EnvironmentFailure('the inbox profile entry point was not visible')
        ui.tap_node(profile)
        hold('07-profile-An',lambda:(n:=field('profileName')) is not None and n.text.strip()=='An')
        ui.key('KEYCODE_BACK')
        hold('08-final-inbox',lambda:patch.inbox_visible(nodes()))
    patch.fill_login_field=fill_login_field
    sj._assert_device_account_an=assert_device_account_an
    try:
        yield
    finally:
        patch.fill_login_field=old_fill
        sj._assert_device_account_an=old_assert

EXPECTED = tuple('semantic:'+x for x in (
    '01-login-form','02-phone-focused','03-phone-entered','04-password-focused',
    '05-password-masked','06-inbox-visible','07-profile-An','08-final-inbox'))


def require_complete(events):
    observed=tuple(e['kind'] for e in events if e['kind'].startswith('semantic:'))
    if observed!=EXPECTED or any(e['held_s']<3.5 for e in events if e['kind'] in EXPECTED):
        raise RuntimeError('full auth journey semantic evidence incomplete')

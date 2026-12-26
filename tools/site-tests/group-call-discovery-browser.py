"""Browser check for group-call discovery: chat banner, active group info, video-aware join.

Runs the real Social modules against an in-page mock API and fake media devices.
No external network is touched.
"""
import argparse
import json
import re
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site"

# Lazy feature CSS is injected by social-app.js in production. This isolated
# fixture boots the chat module directly without the app entry, so restore the
# chat stylesheets at the same cascade anchors before serving index.html.
LAZY_CHAT_STYLES = (
    ('/social/styles/compact.css', ('/social/styles/thread.css',)),
    ('/social/styles/media.css', ('/social/styles/emoji-picker.css', '/social/styles/emoji-shortcuts.css')),
    ('/social/home.css', ('/social/styles/groups.css',)),
    ('/assets/app-color.css', ('/social/group-info.css', '/social/group-call.css')),
)


VERSION_PREFIX_RE = re.compile(r"/social/v/[0-9a-f]+/")


def with_chat_styles(html):
    prefix_match = VERSION_PREFIX_RE.search(html)
    prefix = prefix_match.group(0) if prefix_match else ""

    def asset(path):
        return prefix + path.lstrip("/") if prefix else path

    for anchor, paths in LAZY_CHAT_STYLES:
        missing = [path for path in paths if f'href="{asset(path)}"' not in html]
        marker = f'<link rel="stylesheet" href="{asset(anchor)}">'
        if missing and marker in html:
            links = ''.join(f'<link rel="stylesheet" href="{asset(path)}">\n  ' for path in missing)
            html = html.replace(marker, links + marker, 1)
    settings_href = asset('/social/chat-settings.css')
    if f'href="{settings_href}"' not in html:
        html = html.replace('</head>', f'<link rel="stylesheet" href="{settings_href}">\n</head>', 1)
    return html


def serve(route):
    url = urlsplit(route.request.url)
    path = (SITE / url.path.lstrip("/")).resolve()
    if url.hostname != "group.test" or not path.is_relative_to(SITE) or not path.is_file():
        route.abort()
    elif path.name == "index.html":
        html = path.read_text(encoding="utf-8")
        # The isolated fixture boots the chat module directly, not social-app.js.
        body = re.sub(r'<script type="module" src="[^"]*social-app\.js"></script>', '', with_chat_styles(html))
        route.fulfill(content_type="text/html; charset=utf-8", body=body)
    else:
        route.fulfill(path=path)


BOOT = """async () => {
  const { initSocialChat } = await import('/social/social-chat.js');
  const me = { userId: 'me', displayName: 'Minh Anh', role: 'ADMIN' };
  const group = { id: 'room', title: 'Nhóm cuối tuần', type: 'GROUP', members: [me,
    { userId: 'a', displayName: 'Ngọc Lan', role: 'MEMBER' },
    { userId: 'b', displayName: 'Đức Anh', role: 'MEMBER' }] };
  const msg = { conversationId: 'room', id: 'found', senderId: 'b', senderDisplayName: 'Đức Anh',
    seq: 1, type: 'TEXT', content: 'Hẹn cuối tuần', createdAt: new Date().toISOString() };
  window.requests = [];
  window.joinCalls = [];
  window.activeState = { active: true, participants: 3, video: true };
  window.info = { mediaCount: 2, starredCount: 1, scheduledCount: 0, savePhotos: 'DEFAULT', callParticipants: 3 };
  const client = {
    listConversations: async () => [group],
    listConversationPins: async () => [],
    listMessages: async () => ({ items: [msg], hasMore: false }),
    listChatContacts: async () => [],
    markConversationRead: async () => {},
    markConversationDelivered: async () => {},
    request: async (path, options = {}) => {
      const method = options.method || 'GET';
      const body = options.body === undefined ? null : JSON.parse(JSON.stringify(options.body));
      window.requests.push({ path, method, body });
      if (path.endsWith('/group-call/active')) return window.activeState;
      if (path.endsWith('/group-info')) return window.info;
      if (path.endsWith('/group-call/join')) {
        window.joinCalls.push(body);
        return { sessionId: 'my-session', peers: [], iceServers: [] };
      }
      if (path.endsWith('/group-call/poll')) return { peers: [], signals: [] };
      if (path.endsWith('/group-call/signal')) return null;
      if (path.endsWith('/group-call/leave')) return null;
      return {};
    },
  };
  const chat = window.chat = initSocialChat({
    document, window, client,
    stompFactory: (hooks) => {
      window.stompHooks = hooks;
      return {
        connect: () => true,
        disconnect: () => {},
        isConnected: () => window.stompLive === true,
        subscribeConversation: () => {},
        unsubscribeConversation: () => {},
        sendCallSignal: () => true,
        sendTyping: () => {}, sendRead: () => {}, sendDelivered: () => {},
      };
    },
    makeAvatar: ({ displayName }, cls) => {
      const el = document.createElement('span');
      el.className = 'avatar-initial avatar-tone-4 ' + cls;
      el.textContent = displayName.slice(0, 2).toUpperCase();
      return el;
    },
  });
  document.getElementById('workspace').hidden = false;
  document.getElementById('workspace').dataset.activeView = 'chat';
  for (const node of document.querySelectorAll('#main > *')) if (node.id !== 'workspace') node.hidden = true;
  for (const node of document.querySelectorAll('#workspace > *')) if (!node.classList.contains('workspace-stream')) node.hidden = true;
  for (const node of document.querySelectorAll('#workspace-stream > *')) if (node.id !== 'messenger-workspace') node.hidden = true;
  document.querySelector('.social-header')?.setAttribute('hidden', '');
  chat.setEnabled(true);
  chat.setSignedIn({ id: 'me' });
  chat.setActiveView('chat');
  await chat.refreshInbox();
  await chat.openConversation('room');
}"""

CONTRAST_JS = """(selector) => {
  const el = document.querySelector(selector);
  if (!el) return null;
  const parse = (value) => {
    const m = value.match(/rgba?\\(([^)]+)\\)/);
    if (!m) return null;
    const parts = m[1].split(/[ ,/]+/).filter(Boolean).map(Number);
    return { r: parts[0], g: parts[1], b: parts[2], a: parts.length > 3 ? parts[3] : 1 };
  };
  const luminance = ({ r, g, b }) => {
    const lin = (c) => { c /= 255; return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4; };
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
  };
  const bgOf = (node) => {
    let cur = node;
    while (cur) {
      const bg = parse(getComputedStyle(cur).backgroundColor);
      if (bg && bg.a > 0.5) return bg;
      cur = cur.parentElement;
    }
    return { r: 255, g: 255, b: 255, a: 1 };
  };
  const fg = parse(getComputedStyle(el).color);
  const bg = bgOf(el);
  const l1 = luminance(fg);
  const l2 = luminance(bg);
  const ratio = (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
  const rect = el.getBoundingClientRect();
  const style = getComputedStyle(el);
  return {
    text: el.textContent,
    color: style.color,
    background: style.backgroundColor,
    ratio: Math.round(ratio * 100) / 100,
    width: Math.round(rect.width),
    height: Math.round(rect.height),
    visible: rect.width > 0 && rect.height > 0 && style.visibility !== 'hidden' && style.display !== 'none',
  };
}"""


def check(page, output):
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("dialog", lambda dialog: dialog.accept())
    page.route("**/*", serve)
    page.set_default_timeout(9000)
    page.goto("https://group.test/social/index.html")
    page.evaluate(BOOT)
    banner = page.locator("#chat-group-call-banner")
    banner.wait_for(state="visible")
    text = page.locator("#chat-group-call-banner-text").inner_text()
    assert text == "Cuộc gọi nhóm đang diễn ra · 3 người", text
    assert page.locator("#chat-group-call-join-audio").inner_text() == "Tham gia thoại"
    assert page.locator("#chat-group-call-join-video").inner_text() == "Tham gia video"
    assert "is-primary" in page.locator("#chat-group-call-join-video").get_attribute("class")
    assert page.locator("#chat-group-call-banner-text").get_attribute("aria-live") == "polite"
    measurements = {}

    def measure_banner(label, width, theme):
        page.set_viewport_size({"width": width, "height": 900 if width > 500 else 844})
        page.evaluate("(theme) => { document.documentElement.dataset.theme = theme }", theme)
        page.wait_for_timeout(120)
        measurements[f"banner-{label}"] = {
            "banner": page.evaluate(CONTRAST_JS, "#chat-group-call-banner-text"),
            "primary": page.evaluate(CONTRAST_JS, ".chat-group-call-join.is-primary"),
            "secondary": page.evaluate(CONTRAST_JS, ".chat-group-call-join.is-secondary"),
            "overflow": page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth"),
        }
        assert measurements[f"banner-{label}"]["banner"]["visible"]
        assert measurements[f"banner-{label}"]["banner"]["ratio"] >= 4.5
        assert measurements[f"banner-{label}"]["primary"]["ratio"] >= 4.5
        assert measurements[f"banner-{label}"]["secondary"]["ratio"] >= 4.5
        assert measurements[f"banner-{label}"]["primary"]["height"] >= 44
        assert measurements[f"banner-{label}"]["secondary"]["height"] >= 44
        assert measurements[f"banner-{label}"]["overflow"] <= 1
        if output:
            output.mkdir(parents=True, exist_ok=True)
            page.screenshot(path=output / f"web-fix-banner-{label}.png")

    measure_banner("desktop-light", 1280, "light")
    measure_banner("desktop-dark", 1280, "dark")
    measure_banner("mobile-light", 390, "light")
    measure_banner("mobile-dark", 390, "dark")
    measure_banner("small-light", 320, "light")

    # Join video from the banner.
    page.set_viewport_size({"width": 1280, "height": 900})
    page.evaluate("() => { document.documentElement.dataset.theme = 'light' }")
    page.wait_for_timeout(100)
    page.locator("#chat-group-call-join-video").click()
    page.locator("dialog.gc-room").wait_for(state="visible")
    page.wait_for_function("() => window.joinCalls.length === 1")
    assert page.evaluate("() => window.joinCalls[0]") == {"video": True}
    heading = page.locator("dialog.gc-room .gc-heading").inner_text()
    assert heading == "Gọi video nhóm · Nhóm cuối tuần", heading
    assert page.evaluate("() => document.getElementById('chat-group-call-banner').hidden") is True
    if output:
        page.screenshot(path=output / "web-fix-call-room-video.png")
    # Leave; the banner must come back because others are still in the call.
    page.locator("dialog.gc-room [data-icon=leave]").click()
    page.locator("dialog.gc-room").wait_for(state="detached")
    banner.wait_for(state="visible")
    # Join voice explicitly from the banner.
    page.locator("#chat-group-call-join-audio").click()
    page.locator("dialog.gc-room").wait_for(state="visible")
    page.wait_for_function("() => window.joinCalls.length === 2")
    assert page.evaluate("() => window.joinCalls[1]") == {"video": False}
    assert page.locator("dialog.gc-room .gc-heading").inner_text() == "Gọi thoại nhóm · Nhóm cuối tuần"
    page.locator("dialog.gc-room [data-icon=leave]").click()
    page.locator("dialog.gc-room").wait_for(state="detached")
    banner.wait_for(state="visible")

    # Group info: active video call block and contrast in both themes / widths.
    def open_info():
        page.locator("#chat-thread-identity").click()
        page.locator("#chat-group-info[open] .gi-call").wait_for(state="visible")

    def measure_info(label, width, theme):
        page.set_viewport_size({"width": width, "height": 960 if width > 500 else 760})
        page.evaluate("(theme) => { document.documentElement.dataset.theme = theme }", theme)
        page.wait_for_timeout(120)
        panel = page.locator("#chat-group-info")
        measurements[f"info-{label}"] = {
            "primary": page.evaluate(CONTRAST_JS, "#chat-group-info .gi-call .gi-primary"),
            "secondary": page.evaluate(CONTRAST_JS, "#chat-group-info .gi-call .gi-secondary"),
            "meta": page.evaluate(CONTRAST_JS, "#chat-group-info .gi-call-meta"),
            "title": page.evaluate(CONTRAST_JS, "#chat-group-info .gi-call-title"),
            "panelOverflow": panel.evaluate("(el) => el.scrollWidth - el.clientWidth"),
            "callText": panel.locator(".gi-call").inner_text(),
        }
        assert measurements[f"info-{label}"]["primary"]["visible"]
        assert measurements[f"info-{label}"]["primary"]["text"] == "Tham gia video"
        assert measurements[f"info-{label}"]["primary"]["ratio"] >= 4.5, measurements[f"info-{label}"]
        assert measurements[f"info-{label}"]["secondary"]["ratio"] >= 4.5
        assert measurements[f"info-{label}"]["meta"]["ratio"] >= 4.5
        assert measurements[f"info-{label}"]["title"]["ratio"] >= 4.5
        assert measurements[f"info-{label}"]["primary"]["height"] >= 44
        assert measurements[f"info-{label}"]["panelOverflow"] <= 1
        assert "3 người đang tham gia" in measurements[f"info-{label}"]["callText"]
        assert "Có video" in measurements[f"info-{label}"]["callText"]
        if output:
            panel.screenshot(path=output / f"web-fix-group-info-{label}.png")

    open_info()
    measure_info("desktop-light", 1280, "light")
    measure_info("desktop-dark", 1280, "dark")
    page.locator("#chat-group-info .gi-head > button").click()
    page.set_viewport_size({"width": 390, "height": 844})
    open_info()
    measure_info("mobile-dark", 390, "dark")
    page.locator("#chat-group-info .gi-head > button").click()
    page.set_viewport_size({"width": 320, "height": 720})
    open_info()
    measure_info("small-light", 320, "light")
    page.locator("#chat-group-info .gi-head > button").click()

    # Explicit voice choice from group info during a video call; then primary video join.
    page.set_viewport_size({"width": 1280, "height": 900})
    page.evaluate("() => { document.documentElement.dataset.theme = 'light' }")
    open_info()
    page.locator("#chat-group-info .gi-call .gi-secondary[data-call-join=audio]").click()
    page.locator("dialog.gc-room").wait_for(state="visible")
    page.wait_for_function("() => window.joinCalls.length === 3")
    assert page.evaluate("() => window.joinCalls[2]") == {"video": False}
    page.locator("dialog.gc-room [data-icon=leave]").click()
    page.locator("dialog.gc-room").wait_for(state="detached")
    banner.wait_for(state="visible")
    open_info()
    page.locator("#chat-group-info .gi-call .gi-primary").click()
    page.locator("dialog.gc-room").wait_for(state="visible")
    page.wait_for_function("() => window.joinCalls.length === 4")
    assert page.evaluate("() => window.joinCalls[3]") == {"video": True}
    page.locator("dialog.gc-room [data-icon=leave]").click()
    page.locator("dialog.gc-room").wait_for(state="detached")

    # Audio-only active call: banner/info primary should switch to voice.
    page.evaluate("() => { window.activeState = { active: true, participants: 2, video: false } }")
    page.wait_for_function("""() => {
      const btn = document.querySelector('#chat-group-call-join-audio');
      return btn && btn.classList.contains('is-primary') &&
        document.querySelector('#chat-group-call-banner-text').textContent.includes('2 người');
    }""")
    assert page.locator("#chat-group-call-join-video").get_attribute("class").find("is-secondary") >= 0
    if output:
        page.evaluate("() => { document.documentElement.dataset.theme = 'dark' }")
        page.wait_for_timeout(120)
        page.screenshot(path=output / "web-fix-banner-audio-desktop-dark.png")
    # Call ends: banner hides.
    page.evaluate("() => { window.activeState = { active: false, participants: 0, video: false } }")
    page.wait_for_function("() => document.getElementById('chat-group-call-banner').hidden")

    # Realtime phase: with STOMP live, /active polling slows to a 30s reconcile
    # and GROUP_CALL_UPDATED updates the open group-info card immediately.
    page.evaluate("""() => {
      window.activeState = { active: true, participants: 3, video: true };
      window.stompLive = true;
      window.stompHooks.onConnected();
    }""")
    banner.wait_for(state="visible")
    open_info()
    page.wait_for_timeout(300)
    active_requests = lambda: page.evaluate(
        "() => window.requests.filter(r => r.path.endsWith('/group-call/active')).length")
    active_before = active_requests()
    page.wait_for_timeout(3500)
    assert active_requests() == active_before, "connected group info must not poll /active every 3s"
    requests_before_event = page.evaluate("() => window.requests.length")
    page.evaluate("""() => window.stompHooks.onInboxEvent({
      eventType: 'GROUP_CALL_UPDATED', conversationId: 'room',
      payload: { active: true, participants: 5, video: false, ended: false },
    })""")
    page.wait_for_function("""() => {
      const card = document.querySelector('#chat-group-info .gi-call');
      return card && card.textContent.includes('5 người đang tham gia') &&
        card.textContent.includes('Chỉ thoại') &&
        card.querySelector('.gi-primary')?.dataset.callJoin === 'audio';
    }""")
    assert page.evaluate("() => window.requests.length") == requests_before_event, \
        "GROUP_CALL_UPDATED must not trigger a server request"
    assert page.locator("#chat-group-info .gi-call .gi-primary").inner_text() == "Tham gia thoại"
    assert page.locator("#chat-group-info .gi-call .gi-secondary").inner_text() == "Tham gia video"
    # Audio-only realtime event hides the group-info call card immediately.
    page.evaluate("""() => window.stompHooks.onInboxEvent({
      eventType: 'GROUP_CALL_UPDATED', conversationId: 'room',
      payload: { active: false, participants: 0, video: false, ended: true },
    })""")
    page.wait_for_function("() => !document.querySelector('#chat-group-info .gi-call')")
    assert page.locator("#chat-group-call-banner").is_hidden()
    # Losing STOMP restores the 3s fallback poll for both banner and group info.
    page.evaluate("""() => {
      window.stompLive = false;
      window.stompHooks.onDisconnected();
      window.activeState = { active: true, participants: 2, video: false };
    }""")
    page.wait_for_function("() => document.querySelector('#chat-group-info .gi-call')?.textContent.includes('2 người đang tham gia')",
                            timeout=6000)
    page.locator("#chat-group-info .gi-head > button").click()
    page.evaluate("() => { window.activeState = { active: false, participants: 0, video: false }; window.stompLive = true; window.stompHooks.onConnected(); }")
    page.wait_for_function("() => document.getElementById('chat-group-call-banner').hidden", timeout=6000)

    if output:
        output.mkdir(parents=True, exist_ok=True)
        (output / "web-fix-measurements.json").write_text(
            json.dumps(measurements, ensure_ascii=False, indent=2), encoding="utf-8")
    assert not errors, errors
    print("PASS group-call discovery banner + active group info + video-aware join")
    for key, value in measurements.items():
        if "primary" in value:
            print(key, "primary", value["primary"]["ratio"], "secondary", value["secondary"]["ratio"])
        else:
            print(key, "banner", value["banner"]["ratio"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--executable", type=Path, default=Path(
        r"C:\Users\Admin\AppData\Local\ms-playwright\chromium_headless_shell-1259\chrome-headless-shell-win64\chrome-headless-shell.exe"))
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    with sync_playwright() as engine:
        browser = engine.chromium.launch(
            executable_path=args.executable,
            args=["--no-sandbox", "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
                  "--autoplay-policy=no-user-gesture-required"],
        )
        try:
            check(browser.new_page(), args.output)
        finally:
            browser.close()

"""Exercise real Social modules with an isolated, in-memory group and no network."""
import argparse
import re
from pathlib import Path
from urllib.parse import urlsplit

from playwright.sync_api import sync_playwright

SITE = Path(__file__).resolve().parents[2] / "site"

# Lazy feature CSS is injected by social-app.js in production. These isolated
# fixtures boot the chat module directly without the app entry, so restore the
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
        # Boot only Social chat. Account and service worker bootstrap stay disabled.
        body = re.sub(r'<script type="module" src="[^"]*social-app\.js"></script>', '', with_chat_styles(html))
        route.fulfill(content_type="text/html; charset=utf-8", body=body)
    else:
        route.fulfill(path=path)


BOOT = """async () => {
  const {initSocialChat} = await import('/social/social-chat.js');
  const me = {userId:'me',displayName:'Minh Anh',role:'ADMIN'};
  const group = {id:'room', title:'Nhóm cuối tuần', type:'GROUP', members:[me,
    {userId:'a',displayName:'Ngọc Lan',role:'MEMBER'}, {userId:'b',displayName:'Đức Anh',role:'MEMBER'}]};
  const info = {mediaCount:2,starredCount:1,scheduledCount:0,savePhotos:'DEFAULT',callParticipants:0};
  const msg = {conversationId:'room', id:'found', senderId:'b', senderDisplayName:'Đức Anh',
    seq:1, type:'TEXT', content:'Hẹn cuối tuần', createdAt:new Date().toISOString()};
  const scheduled = [];
  window.requests = [];
  window.group = group;
  window.info = info;
  const client = {
    listConversations:async()=>[group],
    listConversationPins:async()=>[{messageId:msg.id,message:msg}],
    listMessages:async()=>({items:[msg],hasMore:false}),
    listChatContacts:async()=>[{contactUserId:'new',displayName:'Vân Anh'}],
    markConversationRead:async()=>{}, markConversationDelivered:async()=>{},
    request: async (path,{method,body})=>{
      window.requests.push({path,method,body});
      if (path.endsWith('/group-info')) return Object.assign(info,body);
      if (path.endsWith('/mute')) group.muted=method==='PUT';
      if (path.endsWith('/disappearing')) group.disappearingSeconds=body.seconds;
      if (path.endsWith('/members')) group.members.push({userId:body.userIds[0],displayName:'Vân Anh',role:'MEMBER'});
      if (path.includes('/archive?')) return {items:[
        {messageId:msg.id,createdAt:msg.createdAt,link:{url:'javascript:alert(1)'}},
        {messageId:msg.id,createdAt:msg.createdAt,link:{url:'https://example.test/path'}}]};
      if (path.includes('/messages/search?')) return {items:[msg,{...msg,encryption:'E2EE',content:'hidden'}]};
      if (path.includes('/messages/starred?')) return {items:[{message:msg},
        {message:{...msg,conversationId:'elsewhere',content:'hidden'}}]};
      if (path.includes('/scheduled-messages')) {
        if (method==='POST') scheduled.push({...body,id:'pending',conversationId:'room',status:'PENDING'});
        if (method==='PATCH') Object.assign(scheduled[0],body);
        if (method==='DELETE') scheduled.splice(0);
        return scheduled;
      }
      return {};
    },
  };
  const chat=window.chat=initSocialChat({
    document,window,client,stompFactory:null,
    makeAvatar:({displayName},cls)=>{
      const el=document.createElement('span');
      el.className='avatar-initial avatar-tone-4 '+cls;
      el.textContent=displayName.slice(0,2).toUpperCase();
      return el;
    },
  });
  document.getElementById('workspace').hidden=false;
  chat.setEnabled(true);
  chat.setSignedIn({id:'me'});
  chat.setActiveView('chat');
  await chat.refreshInbox();
  await chat.openConversation('room');
  document.querySelector('#chat-thread-identity').click();
}"""


def check(page, output):
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("dialog", lambda dialog: dialog.accept())
    page.route("**/*", serve)
    page.set_default_timeout(4500)
    page.goto("https://group.test/social/index.html")
    page.evaluate(BOOT)
    panel = page.locator("#chat-group-info")
    action = lambda name: panel.locator('[data-group-action="' + name + '"]').click()
    click = lambda text: panel.get_by_text(text, exact=True).first.click()
    back = lambda: panel.locator(".gi-head > button").click()
    panel.locator(".gi-settings .gi-desc").wait_for()
    assert panel.locator(".gi-tile").count() == 4
    assert panel.locator(".gi-row").count() == 9
    action("pins")
    assert panel.locator(".gi-preview").inner_text() == "Hẹn cuối tuần"
    back()
    for width, theme in [(1280, "light"), (320, "dark")]:
        page.set_viewport_size({"width": width, "height": 960 if width > 320 else 720})
        page.evaluate("(theme)=>document.documentElement.dataset.theme=theme", theme)
        assert panel.evaluate("(el)=>el.scrollWidth <= el.clientWidth")
        if output:
            panel.screenshot(path=output / f"group-info-web-{width}.png")
    click("Thêm mô tả nhóm")
    panel.locator("textarea").fill("Hẹn vào thứ bảy")
    click("Lưu")
    panel.get_by_text("Hẹn vào thứ bảy").wait_for()
    action("add")
    click("Vân Anh")
    assert page.evaluate("group.members.at(-1).userId") == "new"
    panel.get_by_placeholder("Tìm thành viên").fill("duc")
    assert panel.locator(".gi-person:visible .gi-label").inner_text() == "Đức Anh"
    panel.get_by_placeholder("Tìm thành viên").fill("missing")
    assert panel.locator(".gi-person:visible").count() == 0
    panel.get_by_placeholder("Tìm thành viên").fill("")
    assert panel.locator(".gi-person:visible").count() == 4
    if output:
        panel.screenshot(path=output / "group-members-web-320.png")
    back()
    action("notifications")
    click("Tắt trong 1 giờ")
    assert page.evaluate("group.muted")
    action("timer")
    click("7 ngày")
    assert page.evaluate("group.disappearingSeconds") == 604800
    action("photos")
    click("Không bao giờ")
    assert page.evaluate("info.savePhotos") == "NEVER"
    action("media")
    click("Liên kết")
    assert panel.locator("a").count() == 1
    assert panel.locator("a").get_attribute("href") == "https://example.test/path"
    back()
    action("starred")
    assert panel.locator(".gi-preview").count() == 1
    click("Bỏ gắn sao")
    assert page.evaluate("requests.at(-1).method") == "DELETE"
    back()
    action("search")
    panel.locator("input").fill("cuối tuần")
    panel.locator("input").press("Enter")
    assert panel.locator(".gi-preview").count() == 1
    back()
    action("scheduled")
    panel.locator("textarea").fill("Mang bánh nhé")
    click("Hẹn giờ gửi")
    click("Sửa")
    panel.locator("textarea").fill("Mang nước nhé")
    click("Lưu")
    panel.get_by_text("Mang nước nhé", exact=True).first.wait_for()
    click("Hủy hẹn giờ")
    assert page.evaluate("requests.at(-2).method") == "DELETE"
    back()
    page.evaluate("group.members[0].role='MEMBER'; info.callParticipants=2")
    page.evaluate("chat.refreshInbox()")
    back()
    page.evaluate("document.querySelector('#chat-thread-identity').click()")
    panel.locator(".gi-settings .gi-desc").wait_for()
    assert panel.locator(".gi-end button, [data-group-action=add]").count() == 0
    assert "Tham gia" in panel.inner_text()
    panel.locator(".gi-row[data-group-action=members]").click()
    assert panel.locator(".gi-person button, .gi-primary").count() == 0
    back()
    action("timer")
    assert panel.locator(".gi-body button:enabled").count() == 0
    page.evaluate("chat.clear()")
    assert not panel.is_visible()
    assert not errors, errors
    print("PASS Group info · 320px dark / 1280px light · member/admin · search · library · scheduling · settings")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--browser", type=Path)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    with sync_playwright() as engine:
        browser = engine.chromium.launch(executable_path=args.browser)
        try:
            check(browser.new_page(), args.output)
        finally:
            browser.close()

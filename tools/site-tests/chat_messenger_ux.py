"""Exercise Messenger popup placement, timestamps, draft and photo handling in local Chrome."""
import argparse
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_continuity import DIRECT, ME, PEERS, SITE, prepare_chat


def inside_pane(locator):
    expect(locator).to_be_visible()
    assert locator.evaluate("""node => {
      const r = node.getBoundingClientRect();
      const pane = document.getElementById('chat-messages-scroll');
      const b = pane.getBoundingClientRect();
      return r.left >= b.left && r.right <= b.left + pane.clientWidth && r.top >= b.top &&
        r.bottom <= b.bottom && node.scrollWidth <= node.clientWidth && pane.scrollWidth <= pane.clientWidth;
    }"""), locator.bounding_box()


def direct_avatar(browser, width, output):
    context = browser.new_context(viewport={"width": width, "height": 740}, color_scheme="dark")
    page = context.new_page()
    avatar = "/api/v1/files/avatars/" + PEERS[0]["userId"] + ".webp"
    page.route("**/files/avatars/*", lambda route: route.fulfill(
        path=str(SITE / "social/chat/stickers/gc-meo-may/hi.webp")))
    page.route("**/chat/conversations", lambda route: route.fulfill(json=[{
        **DIRECT, "members": [dict(PEERS[0], avatarUrl=avatar)],
    }]))
    errors, _, _, _ = prepare_chat(context, page)
    image = page.locator(".is-direct-peer .chat-msg-avatar img")
    expect(image).to_have_count(1)
    page.locator("#chat-messages-scroll").evaluate("pane => pane.scrollTop = pane.scrollHeight")
    inside_pane(image)
    assert image.evaluate("""node => {
      const row = node.closest('.chat-msg-row');
      return row.dataset.messageId === '29' && node.naturalWidth > 0 &&
        node.getBoundingClientRect().right <= row.querySelector('.chat-msg-bubble').getBoundingClientRect().left;
    }""")
    if output:
        page.screenshot(path=output / f"direct-avatar-{width}.png")
    assert not errors, errors
    context.close()


def exercise(browser, width, height, output):
    context = browser.new_context(viewport={"width": width, "height": height},
                                  color_scheme="dark", timezone_id="Asia/Ho_Chi_Minh")
    page = context.new_page()
    avatar = "/api/v1/files/avatars/" + PEERS[0]["userId"] + ".webp"
    sent = []
    page.route("**/files/avatars/*", lambda route: route.fulfill(
        path=str(SITE / "social/chat/stickers/gc-meo-may/hi.webp")))
    page.route("**/chat/conversations", lambda route: route.fulfill(json=[{
        **DIRECT, "type": "GROUP", "title": "Nhóm thử nghiệm", "wallpaperKey": "ocean",
        "members": [dict(PEERS[0], avatarUrl=avatar), PEERS[1]],
        "lastMessage": {"seq": 29, "createdAt": "2026-12-16T07:00:00Z", "type": "TEXT"},
    }]))

    def messages(route):
        if route.request.method == "POST":
            sent.append(route.request.post_data_json)
            route.fulfill(json={**sent[-1], "id": str(29 + len(sent)), "seq": 29 + len(sent),
                                "conversationId": DIRECT["id"], "senderId": ME["id"],
                                "createdAt": "2026-12-16T07:14:00Z"})
        else:
            route.fulfill(json={"items": [
                {"id": str(i), "seq": i, "type": "TEXT", "content": "Tin nhắn " + str(i),
                 "createdAt": f"2026-12-16T07:{i // 2:02d}:00Z", "conversationId": DIRECT["id"],
                 "senderId": ME["id"] if i % 3 == 2 else PEERS[0]["userId"]}
                for i in range(1, 30)], "hasMore": False})

    page.route("**/chat/conversations/*/messages*", messages)
    errors, _, _, _ = prepare_chat(context, page)
    page.evaluate("document.fonts.ready")
    expect(page.locator("html")).to_have_attribute("data-theme", "light")
    expect(page.locator(".chat-msg-avatar img").first).to_be_visible()
    if width > 860:
        assert page.evaluate("""() => {
          const root = document.documentElement;
          const rect = document.getElementById('messenger-workspace').getBoundingClientRect();
          const rows = new Set([...document.querySelectorAll('.chat-filter-tab')].map(tab => tab.offsetTop));
          return rows.size === 1 && rect.width === innerWidth && rect.left === 0 &&
            rect.bottom === innerHeight && root.scrollWidth <= innerWidth && root.scrollHeight <= innerHeight;
        }"""), page.evaluate("snapshot()")
        previous = page.evaluate("snapshot()")
        page.locator("#nav-tab-feed").click()
        page.locator("#nav-tab-chat").click()
        assert page.evaluate("snapshot()") == previous
        assert page.evaluate("anchorRow === document.querySelector('.chat-inbox-row')")
    for i in (1, 14, 29):
        row = page.locator(f'[data-message-id="{i}"]')
        bubble = row.locator(".chat-msg-bubble")
        bubble.hover()
        trigger = row.locator(".chat-msg-more")
        trigger.click()
        actions = row.locator(".chat-msg-actions")
        inside_pane(actions)
        expect(actions.locator("time")).to_contain_text(f"14:{i // 2:02d}")
        if output and i == 29:
            page.screenshot(path=output / f"menu-{width}.png")
        expect(actions.locator("[data-react-trigger-for]")).to_have_count(0)
        trigger.press("Escape")
        expect(actions).to_be_hidden()
        bubble.press("ArrowDown")
        inside_pane(row.locator(".reaction-picker-tray"))
        page.keyboard.press("Escape")
        expect(row.locator(".reaction-picker-tray")).to_have_count(0)
        expect(bubble).to_be_focused()
    page.locator("#chat-stickers-btn").click()
    expect(page.locator(".chat-sticker-pack")).to_have_count(6)
    page.locator(".chat-sticker-pack").last.click()
    if output:
        page.screenshot(path=output / f"stickers-{width}.png")
    page.locator(".chat-sticker-choice").nth(1).click()
    draft = page.locator("#chat-message-input")
    expect(draft).to_have_value("Bản nháp")
    expect(draft).to_be_focused()
    expect(page.locator(".chat-msg-sticker")).to_have_count(1)
    expect(page.locator("#chat-send-btn")).to_be_enabled()
    assert sent[0]["content"] == "nexachat:sticker:v1 gc-capybara/love"
    page.locator("#chat-send-btn").click()
    expect(draft).to_be_focused()
    expect(draft).to_have_value("")
    expect(page.locator("#chat-send-btn")).to_be_enabled()
    draft.fill("Xin chào")
    draft.press("Enter")
    expect(page.locator("#chat-send-btn")).to_be_enabled()
    expect(draft).to_be_focused()
    assert [msg["content"] for msg in sent[1:]] == ["Bản nháp", "Xin chào"]
    if width == 1440:
        sizes = page.evaluate("""async () => {
          const {prepareChatImage} = await import('/social/chat/compose/images.js');
          const canvas = document.createElement('canvas');
          canvas.width = 3600; canvas.height = 2400;
          const ctx = canvas.getContext('2d');
          for (let i = 0; i < canvas.width; i += 6) {
            ctx.fillStyle = i % 12 ? 'red' : 'blue';
            ctx.fillRect(i, 0, 6, canvas.height);
          }
          const blob = await new Promise(resolve => canvas.toBlob(resolve, 'image/jpeg', 1));
          const file = new File([blob], 'test.jpg', {type: blob.type});
          const transfer = new DataTransfer();
          transfer.items.add(file);
          const input = document.querySelector('#chat-file-input');
          input.files = transfer.files;
          input.dispatchEvent(new Event('change'));
          const {file: result} = await prepareChatImage(file);
          const bitmap = await createImageBitmap(result);
          const info = [file.size, result.size, bitmap.width, bitmap.height];
          bitmap.close();
          return info;
        }""")
        assert sizes[0] > sizes[1] and sizes[2:] == [1920, 1280], sizes
        uploads = []

        def upload(route):
            uploads.append(len(route.request.post_data_buffer))
            route.fulfill(json={"id": "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "mimeType": "image/jpeg"})

        page.route("**/chat/attachments", upload)
        page.locator("#chat-send-btn").click()
        expect(page.locator("#chat-send-btn")).to_be_enabled()
        assert len(uploads) == 1 and sizes[1] < uploads[0] < sizes[1] + 1024, uploads
        assert sent[-1]["type"] == "IMAGE"
        print("JPEG bytes before/after, output dimensions", sizes, "multipart bytes", uploads[0])
    assert not errors, errors
    context.close()
    print(f"PASS {width}x{height}, group avatar, local time, menus, reactions, stickers, focus")


def check_large_type(browser, output, *, fallback=False):
    context = browser.new_context(viewport={"width": 390, "height": 700})
    if fallback:
        context.add_init_script("""const supports = CSS.supports.bind(CSS);
          CSS.supports = (...args) => args[0] === 'field-sizing' ? false : supports(...args);""")
    page = context.new_page()
    errors, _, _, _ = prepare_chat(context, page)
    if fallback:
        page.add_style_tag(content="#chat-message-input { field-sizing: fixed; }")
    draft = page.locator("#chat-message-input")
    draft.fill("Bản nháp")
    page.evaluate("document.fonts.ready")
    for width in (320, 390):
        page.set_viewport_size({"width": width, "height": 700})
        page.evaluate("document.documentElement.style.fontSize = '200%'")
        page.evaluate("new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)))")
        if output:
            page.screenshot(path=output / f"draft-{width}-200.png")
        expect(draft).to_have_value("Bản nháp")
        expect(draft).to_be_focused()
        assert draft.evaluate("e => e.scrollHeight <= e.clientHeight + 1"), "short draft clipped"
        avatar = page.locator("#chat-thread-avatar .avatar-sm")
        assert avatar.evaluate("""e => e.clientWidth === e.clientHeight
            && e.scrollWidth <= e.clientWidth && e.scrollHeight <= e.clientHeight"""), "avatar distorted"
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    draft.fill("Dòng dài " * 80)
    assert draft.evaluate("e => e.scrollHeight > e.clientHeight && e.offsetHeight <= 120")
    draft.fill("")
    assert draft.evaluate("e => e.clientHeight >= parseFloat(getComputedStyle(e).lineHeight) + 20")
    assert not errors, errors
    context.close()
    print("PASS 320/390px 200% type, scaled and reflowed draft, avatar and focus", "fallback" if fallback else "native")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        for viewport in ((1440, 810), (1024, 600), (320, 610), (390, 810)):
            direct_avatar(chrome, viewport[0], args.output)
            exercise(chrome, *viewport, args.output)
        check_large_type(chrome, args.output)
        check_large_type(chrome, None, fallback=True)
        chrome.close()

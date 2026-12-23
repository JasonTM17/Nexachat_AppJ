"""Exercise the real conversation options dialog with local chat data only."""
import argparse
from pathlib import Path

from playwright.sync_api import expect, sync_playwright

from chat_continuity import DIRECT, GROUP, ME, prepare_chat


def exercise(browser, width, output):
    context = browser.new_context(viewport={"width": width, "height": 810})
    page = context.new_page()
    errors, _, _, _ = prepare_chat(context, page)
    page.evaluate("document.fonts.ready")
    trigger = page.locator("#chat-settings-open")
    dialog = page.locator("#chat-settings")
    # Keep the send pending until the dialog is already open.
    pending = []
    page.route("**/chat/conversations/*/messages", lambda route: pending.append(route)
               if route.request.method == "POST" else route.fallback())
    page.locator("#chat-send-btn").click()
    expect(page.locator("#chat-send-btn")).to_be_disabled()
    trigger.click()
    expect(dialog).to_be_visible()
    expect(page.locator("#chat-remove")).to_be_disabled()
    assert len(pending) == 1
    pending[0].fulfill(status=503)
    expect(page.locator("#chat-send-btn")).to_be_enabled()
    expect(page.locator("#chat-remove")).to_be_enabled()
    expect(page.locator("#chat-message-input")).to_have_value("Bản nháp")
    expect(page.locator("#chat-avatar-change")).to_be_hidden()
    page.locator('#chat-colors [data-swatch="teal"]').click()
    expect(page.locator("#chat-thread-active")).to_have_attribute("data-swatch", "teal")
    assert dialog.evaluate("n => n.scrollWidth <= n.clientWidth && n.getBoundingClientRect().x >= 0")
    if output:
        page.screenshot(path=output / f"settings-{width}.png")
    page.keyboard.press("Escape")
    expect(trigger).to_be_focused()
    trigger.click()
    expect(page.locator("#chat-wallpaper-btn .wallpaper-icon")).to_be_visible()
    page.locator("#chat-wallpaper-btn").click()
    expect(dialog).to_be_hidden()
    expect(page.locator("#chat-wallpaper-dialog")).to_be_visible()
    expect(page.locator("#chat-wallpaper-dialog .wallpaper-icon")).to_be_visible()
    expect(page.locator("#chat-wallpaper-preview span")).to_have_count(2)
    assert page.locator("#chat-wallpaper-dialog").evaluate("el => el.scrollWidth <= el.clientWidth + 1")
    assert page.locator("#chat-wallpaper-swatches").evaluate("""el => {
        const rows = Array.from(el.children, button => button.offsetTop);
        return rows.length === 9 && new Set(rows).size === 3 &&
            rows.every(y => rows.filter(top => top === y).length === 3);
    }""")
    if output:
        page.locator("#chat-wallpaper-dialog").screenshot(path=output / f"wallpaper-{width}.png")
    page.locator('#chat-wallpaper-swatches [data-preset="ocean"]').click()
    expect(page.locator("#chat-wallpaper-preview")).to_have_attribute("data-preset", "ocean")
    expect(page.locator("#chat-wallpaper-apply")).to_be_enabled()
    expect(page.locator("#chat-wallpaper-layer")).not_to_have_attribute("data-preset", "ocean")
    page.locator("#chat-wallpaper-close").click()
    expect(page.locator("#chat-wallpaper-layer")).not_to_have_attribute("data-preset", "ocean")
    trigger.click()
    page.locator("#chat-remove").click()
    expect(page.locator("#chat-remove-cancel")).to_be_focused()
    page.locator("#chat-remove-cancel").click()
    expect(page.locator("#chat-remove")).to_be_focused()
    page.locator("#chat-remove").click()
    page.locator("#chat-remove-accept").click()
    expect(dialog).to_be_hidden()
    expect(page.locator(".chat-inbox-row")).to_have_count(0)
    expect(page.locator("#chat-search-input")).to_be_focused()
    page.reload()
    expect(page.locator("#chat-inbox-status")).to_be_visible()
    expect(page.locator(".chat-inbox-row")).to_have_count(0)
    page.locator("#chat-search-input").fill("Linh")
    page.locator(".chat-inbox-row").click()
    expect(page.locator("#chat-thread-active")).to_have_attribute("data-swatch", "teal")
    trigger.click()
    page.locator("#chat-color-reset").click()
    assert page.locator("#chat-thread-active").get_attribute("data-swatch") is None
    page.keyboard.press("Escape")

    group = dict(GROUP, title="Nhóm học tập", members=[*GROUP["members"], {"userId": ME["id"], "role": "ADMIN"}])
    page.route("**/chat/conversations", lambda route: route.fulfill(json=[DIRECT, group]))
    uploads = []

    def avatar(route):
        uploads.append(route.request)
        route.fulfill(json={"avatarUrl": "/api/v1/files/avatars/new.png"})

    page.route("**/chat/conversations/*/avatar", avatar)
    page.goto(page.url.split("#")[0] + "#chat")
    page.reload()
    page.locator(".chat-inbox-row").filter(has_text=group["title"]).click()
    trigger.click()
    with page.expect_file_chooser() as chooser:
        page.locator("#chat-avatar-change").click()
    # Synthetic EXIF marker on a small JPEG that normal chat compression skips.
    jpeg = page.evaluate("""() => {
      const c = document.createElement('canvas');
      c.width = c.height = 32;
      return Array.from(atob(c.toDataURL('image/jpeg').split(',')[1]), x => x.charCodeAt(0));
    }""")
    exif = b"Exif\x00\x00GPSLatitude-test-only"
    source = bytes(jpeg[:2]) + b"\xff\xe1" + (len(exif) + 2).to_bytes(2, "big") + exif + bytes(jpeg[2:])
    photo = {"name": "private-name.jpg", "mimeType": "image/jpeg", "buffer": source}
    chooser.value.set_files(photo)
    expect(page.locator("#chat-settings-status")).to_have_text("Đã cập nhật ảnh nhóm.")
    assert len(uploads) == 1 and uploads[0].method == "POST" and GROUP["id"] in uploads[0].url
    assert b'name="file"' in uploads[0].post_data_buffer
    assert exif not in uploads[0].post_data_buffer and b'private-name' not in uploads[0].post_data_buffer
    # The group header has a separate Edit screen that must sanitize photos too.
    page.route("**/chat/conversations/*/group-info", lambda route: route.fulfill(json={}))
    page.keyboard.press("Escape")
    page.locator("#chat-thread-identity").click()
    panel = page.locator("#chat-group-info")
    edit_photo = panel.locator(".gi-end button")
    edit_photo.click()
    image = panel.locator('input[type="file"]')
    with page.expect_response(lambda response: response.url.endswith("/avatar")):
        image.set_input_files(photo)
    assert len(uploads) == 2
    assert b'group-avatar.jpg' in uploads[1].post_data_buffer
    assert exif not in uploads[1].post_data_buffer and b'private-name' not in uploads[1].post_data_buffer
    edit_photo.click()
    page.evaluate("() => { HTMLCanvasElement.prototype.toBlob = callback => callback(null); }")
    image.set_input_files(photo)
    expect(panel.locator(".gi-status")).to_have_text("Không thể hoàn tất. Vui lòng thử lại.")
    assert len(uploads) == 2, "Edit must reject encoder failures"
    page.keyboard.press("Escape")
    trigger.click()
    with page.expect_file_chooser() as rejected:
        page.locator("#chat-avatar-change").click()
    rejected.value.set_files(photo)
    expect(page.locator("#chat-settings-status")).to_have_text("Không thể đổi ảnh nhóm. Hãy thử lại.")
    assert len(uploads) == 2, "encoder failure must not send the original"
    assert not errors, errors
    print(f"PASS {width}px, settings, wallpaper, removal, search, persistence and group photo")
    context.close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", default="chrome")
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel=args.channel)
        for viewport in (320, 390, 1440):
            exercise(chrome, viewport, args.output)
        chrome.close()

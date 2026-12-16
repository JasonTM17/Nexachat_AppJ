"""Check draft warnings across real Chrome tab changes using only local fixtures."""
import argparse
import os
import shutil
from pathlib import Path
from urllib.parse import unquote_plus

from playwright.sync_api import expect, sync_playwright

from chat_continuity import prepare_chat
from chat_native_tabs import expect_hidden, installed_chrome


def exercise(context, width, output):
    page = context.pages[0]
    page.set_viewport_size({"width": width, "height": 810})
    page.emulate_media(color_scheme="light" if width == 390 else "dark")
    errors, _, _, _ = prepare_chat(context, page)
    draft = page.locator("#chat-message-input")
    hint = page.locator("#chat-safety-hint")
    expect(hint).to_be_hidden()
    # A unique synthetic marker survives form, URL and JSON encoding.
    marker = "904872"
    text = "Gửi mã OTP " + marker
    requests = []
    context.on("request", lambda request: requests.append(request))
    draft.fill(text)
    expect(hint).to_be_visible()
    advice = hint.inner_text()
    assert marker not in advice and ("OTP" in advice or "passwords" in advice)
    page.evaluate("document.fonts.ready")
    assert page.locator(".chat-thread-header").evaluate("""header => {
      const title = header.querySelector('.chat-thread-title');
      const action = header.querySelector('#chat-ask-open');
      return title.clientWidth >= 80 && action.getBoundingClientRect().right <= header.getBoundingClientRect().right
        && header.scrollWidth <= header.clientWidth;
    }"""), "Title or Ask action clipped"
    before = page.evaluate("snapshot()")
    other = context.new_page()
    other.bring_to_front()
    expect_hidden(page)
    with page.expect_response(lambda response: response.url.endswith("/chat/sync")) as sync:
        page.bring_to_front()
    assert sync.value.ok
    page.wait_for_function("!document.hidden")
    expect(draft).to_have_value(text)
    expect(hint).to_have_text(advice)
    expect(hint).to_be_visible()
    assert page.evaluate("snapshot()") == before, "Chat moved after tab resume"
    assert hint.evaluate("""node => {
      const rect = node.getBoundingClientRect();
      return rect.left >= 0 && rect.right <= innerWidth && rect.top >= 0 &&
        rect.bottom <= innerHeight && node.scrollWidth <= node.clientWidth &&
        node.scrollHeight <= node.clientHeight &&
        document.documentElement.scrollWidth <= innerWidth;
    }"""), "Draft warning clipped or overflowing"
    if output:
        page.screenshot(path=output / f"safety-{width}.png")
    draft.fill("")
    expect(hint).to_be_hidden()
    expect(hint).to_have_text("")
    other.close()
    assert any(request.url.endswith("/chat/sync") for request in requests)
    for request in requests:
        payload = request.post_data_buffer or b""
        assert marker not in unquote_plus(request.url)
        assert marker not in unquote_plus(payload.decode("utf8", errors="replace"))
        assert marker not in str(request.headers)
    assert not errors, errors
    print(f"PASS {width}px, draft preserved, no clipping or draft marker in {len(requests)} HTTP requests")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--chrome", default=shutil.which("google-chrome") or shutil.which("chrome")
                        or str(Path(os.environ.get("ProgramFiles", "")) / "Google/Chrome/Application/chrome.exe"))
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        for viewport in (320, 390, 1440):
            with installed_chrome(pw, args.chrome, headed=False) as instance:
                exercise(instance, viewport, args.output)

"""Run local browser tests on restored, user-selected and cross-tab color preferences."""
import argparse
from pathlib import Path
from playwright.sync_api import expect, sync_playwright
from chat_continuity import prepare_chat, ORIGIN


def run(browser, width, output):
    context = browser.new_context(viewport={"width": width, "height": 840}, color_scheme="dark")
    page = context.new_page()
    errors, _, _, _ = prepare_chat(context, page)
    if width <= 860:
        page.locator("#chat-back-btn").click()
    page.locator("#settings-trigger").click()
    root = page.locator("html")
    colors = page.locator("#app-colors input")
    expect(colors).to_have_count(8)
    modes = set()
    for mode in ("light", "dark"):
        expect(root).to_have_attribute("data-theme", mode)
        # Begin with a changed value so the native change event fires.
        for radio in reversed(colors.all()):
            radio.check()
            value = radio.input_value()
            assert (root.get_attribute("data-app-color") or "plum") == value
            assert page.evaluate("localStorage.getItem('nexa.appColor')") == value
            assert page.locator("#settings-panel").evaluate("n => n.scrollWidth <= n.clientWidth")
            modes.add(root.evaluate("n => getComputedStyle(n).getPropertyValue('--primary').trim()"))
        page.locator('[data-swatch="blue"] input').check()
        assert page.locator(".app-color input").first.evaluate("n => n.offsetHeight === n.offsetWidth")
        if output:
            page.screenshot(path=output / f"palette-{mode}-{width}.png", animations="disabled")
        page.locator("#theme-toggle").click()
    assert len(modes) == 16, modes
    page.reload()
    expect(root).to_have_attribute("data-app-color", "blue")
    home = context.new_page()
    home.goto(ORIGIN + "/")
    expect(home.locator("html")).to_have_attribute("data-app-color", "blue")
    expect(home.locator("html")).to_have_css("color-scheme", "light")
    home.evaluate("localStorage.setItem('social.theme','dark')")
    expect(root).to_have_attribute("data-theme", "dark")
    home.reload()
    expect(home.locator("html")).to_have_css("color-scheme", "dark")
    home.evaluate("localStorage.setItem('nexa.appColor','teal')")
    expect(root).to_have_attribute("data-app-color", "teal")
    home.evaluate("localStorage.setItem('nexa.appColor','invalid')")
    expect(page.locator('[data-swatch="plum"] input')).to_be_checked()
    assert not errors, errors
    context.close()
    print(f"PASS {width}px, 8 colors x 2 modes, persistence, cross-tab and fallback")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.output:
        args.output.mkdir(parents=True, exist_ok=True)
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        for viewport in (320, 390, 1440):
            run(chrome, viewport, args.output)
        chrome.close()

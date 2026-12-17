"""Run local browser tests on restored, user-selected and cross-tab color preferences."""
import argparse
from pathlib import Path
from playwright.sync_api import expect, sync_playwright
from chat_continuity import prepare_chat, ORIGIN


def check_default_pages(context):
    page = context.new_page()
    for mode in ("light", "dark"):
        if mode == "dark":
            page.evaluate("localStorage.setItem('social.theme', 'dark')")
        for path in ("/", "/social/", "/404.html", "/download.html", "/join/",
                     "/privacy.html", "/terms.html", "/delete-account.html"):
            page.goto(ORIGIN + path)
            root = page.locator("html")
            assert root.get_attribute("data-app-color") is None
            expect(root).to_have_attribute("data-theme", mode)
            expect(page.locator('meta[name="theme-color"]')).to_have_attribute("content", "#733f68")
            actual = root.evaluate("n => getComputedStyle(n).getPropertyValue('--primary').trim()")
            primary = "#f4b2e2" if mode == "dark" else ("#75436d" if path == "/social/" else "#733f68")
            assert actual == primary, (path, mode, actual)
    page.evaluate("localStorage.removeItem('social.theme')")
    page.close()
    print("PASS default pink plum on eight pages, light and dark")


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
    assert root.get_attribute("data-app-color") is None
    expect(page.locator('[data-swatch="plum"] input')).to_be_checked()
    assert page.evaluate("localStorage.getItem('nexa.appColor')") is None
    expect(page.locator('meta[name="theme-color"]')).to_have_attribute("content", "#733f68")
    expect(root).to_have_css("background-color", "rgb(252, 248, 252)")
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
            plate = page.locator(".brand__plate")
            expect(plate).to_have_css("background-image", "none")
            expect(plate).to_have_css("box-shadow", "none")
            assert plate.evaluate("""el => {
                const mark = el.querySelector('svg');
                return el.offsetWidth === 32 && el.offsetHeight === 32
                    && mark.getBoundingClientRect().width === 32
                    && getComputedStyle(el).backgroundColor ===
                        getComputedStyle(document.querySelector('.app-color input:checked')).backgroundColor;
            }""")
            modes.add(root.evaluate("n => getComputedStyle(n).getPropertyValue('--primary').trim()"))
        page.locator('[data-swatch="blue"] input').check()
        assert page.locator(".app-color input").first.evaluate("n => n.offsetHeight === n.offsetWidth")
        if output:
            page.screenshot(path=output / f"palette-{mode}-{width}.png", animations="disabled")
        page.locator("#theme-toggle").click()
    assert len(modes) == 16, modes
    page.reload()
    expect(root).to_have_attribute("data-app-color", "blue")
    expect(page.locator('meta[name="theme-color"]')).to_have_attribute("content", "#1565c0")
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
    home.evaluate("localStorage.setItem('nexa.appColor','plum')")
    expect(page.locator('[data-swatch="plum"] input')).to_be_checked()
    page.reload()
    expect(page.locator('[data-swatch="plum"] input')).to_be_checked()
    expect(page.locator('meta[name="theme-color"]')).to_have_attribute("content", "#733f68")
    home.evaluate("localStorage.removeItem('nexa.appColor')")
    assert root.get_attribute("data-app-color") is None
    if width == 390:
        home.evaluate("localStorage.removeItem('social.theme')")
        check_default_pages(context)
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

"""Run local browser tests on restored, user-selected and cross-tab color preferences."""
import argparse
from pathlib import Path
from playwright.sync_api import expect, sync_playwright
from chat_continuity import prepare_chat, ORIGIN, SITE


def expect_white_background(locator, pseudo=None):
    # Relative CSS colors can serialize as color(srgb 1 1 1) instead of rgb().
    expect(locator).to_be_visible()
    color, rgba = locator.evaluate("""(element, pseudo) => {
        const style = getComputedStyle(element, pseudo);
        if (pseudo && style.content === 'none') throw Error('Missing ' + pseudo);
        const canvas = document.createElement('canvas');
        canvas.width = canvas.height = 1;
        const ctx = canvas.getContext('2d');
        ctx.fillStyle = style.backgroundColor;
        ctx.fillRect(0, 0, 1, 1);
        return [style.backgroundColor, Array.from(ctx.getImageData(0, 0, 1, 1).data)];
    }""", pseudo)
    assert rgba == [255, 255, 255, 255], (locator, pseudo, color, rgba)


def check_default_pages(context):
    page = context.new_page()
    for mode in ("light", "dark"):
        page.goto(ORIGIN + "/404.html")
        page.evaluate("""mode => {
            localStorage.setItem('social.theme.v2', mode);
            localStorage.removeItem('nexa.homeTheme');
            localStorage.removeItem('nexa.appColor');
        }""", mode)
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
    page.evaluate("localStorage.removeItem('social.theme.v2'); localStorage.removeItem('nexa.homeTheme')")
    for path in ("/", "/social/"):
        page.goto(ORIGIN + path)
        expect(page.locator("html")).to_have_attribute("data-theme", "dark")
    page.close()
    print("PASS default pink plum on eight pages, light and dark, and OS dark fallback")


def run(browser, width, output):
    context = browser.new_context(viewport={"width": width, "height": 840}, color_scheme="dark")
    page = context.new_page()
    # Seed an explicit light choice on the test origin so the palette checks
    # start in light mode even though the OS preference is dark.
    page.route("**/404.html", lambda route: route.fulfill(path=str(SITE / "404.html")))
    page.goto(ORIGIN + "/404.html")
    page.evaluate("""() => {
        localStorage.setItem('social.theme.v2', 'light');
        localStorage.removeItem('nexa.homeTheme');
        localStorage.removeItem('nexa.appColor');
    }""")
    errors, _, _, _ = prepare_chat(context, page)
    if width <= 860:
        for selector in ("body", ".chat-thread-header", "#chat-messages-stage"):
            expect_white_background(page.locator(selector))
        if output:
            page.screenshot(path=output / f"white-chat-{width}.png")
        page.locator("#chat-back-btn").click()
        expect_white_background(page.locator(".social-header"), "::before")
        if output:
            page.screenshot(path=output / f"white-inbox-{width}.png")
    page.locator("#settings-trigger").click()
    root = page.locator("html")
    colors = page.locator("#app-colors input")
    expect(colors).to_have_count(8)
    assert root.get_attribute("data-app-color") is None
    expect(page.locator('[data-swatch="plum"] input')).to_be_checked()
    assert page.evaluate("localStorage.getItem('nexa.appColor')") is None
    expect(page.locator('meta[name="theme-color"]')).to_have_attribute("content", "#733f68")
    expect(root).to_have_css("background-color", "rgb(255, 255, 255)")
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
    home.evaluate("localStorage.setItem('social.theme.v2','dark')")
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
        home.evaluate("localStorage.removeItem('social.theme.v2')")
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

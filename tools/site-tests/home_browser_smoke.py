"""Exercise the landing page with real CSS, navigation and saved Social preferences."""
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import os
from threading import Thread

from playwright.sync_api import expect, sync_playwright


class StaticHandler(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


def check(browser, url, width):
    context = browser.new_context(viewport={"width": width, "height": 900},
                                  color_scheme="dark", locale="vi-VN")
    page = context.new_page()
    errors = []
    page.on("pageerror", lambda error: errors.append(error.name))
    page.goto(url)
    page.evaluate("""() => {
        localStorage.setItem('social.theme.v2', 'dark');
        localStorage.setItem('nexachat-lang', 'en');
        history.replaceState({marker:42}, '', '?ref=web#lang-vi');
    }""")
    page.reload()
    root = page.locator("html")
    expect(root).to_have_attribute("lang", "vi")
    assert page.url == url + "?ref=web", page.url
    assert page.evaluate("history.state.marker") == 42
    expect(root).to_have_attribute("data-theme", "dark")
    assert page.evaluate("localStorage.getItem('social.theme.v2')") == "dark"
    expect(page.locator("#hero-title-vi")).to_be_visible()
    expect(page.locator("#hero-title-en")).to_be_hidden()
    # The responsive srcset serves a width-suffixed file (e.g. -960.webp) at desktop widths.
    page.wait_for_function("""() => {
      const img = document.querySelector("#lang-vi .hero__social-preview img");
      return /\\/social-preview-vi-dark(?:-\\d+)?\\.webp$/.test(img.currentSrc) && img.complete && img.naturalWidth > 0;
    }""")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    page.evaluate("document.fonts.ready")
    if folder := os.getenv("HOME_QA_DIR"):
        page.screenshot(path=Path(folder) / f"home-{width}.png")
    # The accessible name is the next action; aria-pressed carries the dark state.
    toggle = page.get_by_role("button", name="Chuyển sang giao diện sáng")
    expect(toggle).to_have_attribute("aria-pressed", "true")
    expect(page.locator("body")).to_have_css("background-color", "rgb(14, 15, 18)")
    toggle.press("Space")
    expect(root).to_have_attribute("data-theme", "light")
    # Re-query: the role name above describes the previous action.
    theme_button = page.locator("#home-theme")
    expect(theme_button).to_have_attribute("aria-pressed", "false")
    expect(theme_button).to_have_attribute("aria-label", "Chuyển sang giao diện tối")
    assert page.evaluate("localStorage.getItem('social.theme.v2')") == "light"
    expect(page.locator("body")).to_have_css("background-color", "rgb(255, 255, 255)")
    page.wait_for_function("""() => {
      const img = document.querySelector("#lang-vi .hero__social-preview img");
      return /\\/social-preview-vi-light(?:-\\d+)?\\.webp$/.test(img.currentSrc) && img.complete && img.naturalWidth > 0;
    }""")
    if folder:
        page.screenshot(path=Path(folder) / f"home-dark-{width}.png")
    count = page.evaluate("history.length")
    page.locator('.home-lang[lang="en"]').click()
    expect(root).to_have_attribute("lang", "en")
    expect(page.locator('#hero-title-en')).to_be_visible()
    expect(page.locator('.home-lang[lang="en"]')).to_have_attribute("aria-current", "true")
    assert page.url == url + "?ref=web" and page.evaluate("history.length") == count
    assert page.evaluate("localStorage.getItem('social.language')") == "en"
    page.reload()
    expect(root).to_have_attribute("lang", "en")
    assert page.url == url + "?ref=web"
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    expect(root).to_have_attribute("data-theme", "light")
    assert page.evaluate("localStorage.getItem('social.theme.v2')") == "light"
    expect(page.locator("#home-theme")).to_have_attribute("aria-label", "Switch to dark theme")
    page.get_by_role("button", name="Switch to dark theme").click()
    expect(root).to_have_attribute("data-theme", "dark")
    expect(page.locator("#home-theme")).to_have_attribute("aria-label", "Switch to light theme")
    assert page.evaluate("localStorage.getItem('social.theme.v2')") == "dark"
    page.goto(url + "#features-vi")
    expect(root).to_have_attribute("lang", "vi")
    assert page.url.endswith("#features-vi")
    page.locator('.home-lang[lang="en"]').press("Enter")
    expect(page).to_have_url(url)
    page.goto(url + "#main")
    page.locator('.home-lang[lang="vi"]').click()
    expect(page).to_have_url(url + "#main")
    page.goto(url + "#lang-en")
    expect(root).to_have_attribute("lang", "en")
    expect(page).to_have_url(url)
    page.locator('.home-lang[lang="vi"]').click()
    expect(page).to_have_url(url)
    page.goto(url + "privacy.html#lang-en")
    expect(root).to_have_attribute("lang", "en")
    expect(root).to_have_attribute("data-theme", "dark")
    assert not errors, errors
    context.close()
    print(f"PASS home {width}px")


def main():
    site = Path(__file__).resolve().parents[2] / "site"
    handler = partial(StaticHandler, directory=str(site))
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server, sync_playwright() as pw:
        Thread(target=server.serve_forever, daemon=True).start()
        url = f"http://127.0.0.1:{server.server_port}/"
        browser = pw.chromium.launch(channel="chrome")
        try:
            for width in (1360, 390, 320):
                check(browser, url, width)
            restricted = browser.new_page(color_scheme="dark")
            restricted.add_init_script("""Object.defineProperty(window, "localStorage", {
                get() { throw new DOMException("Storage restricted", "SecurityError"); }
            });""")
            restricted.goto(url + "#lang-en")
            expect(restricted).to_have_url(url)
            expect(restricted.locator("#hero-title-en")).to_be_visible()
            expect(restricted.locator("html")).to_have_attribute("data-theme", "dark")
            restricted.locator('.home-lang[lang="vi"]').click()
            expect(restricted.locator("#hero-title-vi")).to_be_visible()
            restricted.locator("#home-theme").click()
            expect(restricted.locator("html")).to_have_attribute("data-theme", "light")
            restricted.locator("#home-theme").click()
            expect(restricted.locator("html")).to_have_attribute("data-theme", "dark")
            restricted.close()
            page = browser.new_page(java_script_enabled=False)
            page.goto(url + "#lang-en")
            expect(page.locator("#home-theme")).to_be_hidden()
            expect(page.locator("#hero-title-en")).to_be_visible()
            page.locator('.home-lang[lang="vi"]').click()
            expect(page.locator("#hero-title-vi")).to_be_visible()
        finally:
            browser.close()
            server.shutdown()


if __name__ == "__main__":
    main()

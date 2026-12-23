"""Focused recovery regression for the appearance dialog.

A corrupt image (valid MIME type, size under 5 MB) and a forced crop failure
must not leave the dialog stuck in the decoding state. While the invalid-image
status stays visible, the sync checkbox, reset and choose actions are usable,
the scope text matches the cleared draft, and save stays disabled. A retry or a
new valid image must then preview and save. Fixture only: no live accounts,
network or writes outside the isolated browser context.
"""
from playwright.sync_api import expect, sync_playwright

from appearance_browser import Fixture
from social_notes_browser_smoke import ORIGIN, SITE, login

INVALID = "Invalid or oversized image. Choose another photo."
PRIVATE = "Only you can see this. Applying saves this wallpaper to your private account."
STOP_SYNC = "Apply to remove the synced wallpaper on all devices and keep this choice in this browser only."
RESET_SYNC = "Apply to remove the synced wallpaper on all devices and reset this browser’s background."


def new_page(browser, fixture):
    context = browser.new_context(viewport={"width": 1280, "height": 900}, reduced_motion="reduce")
    context.route("**/*", fixture.route)
    context.route_web_socket("**/*", lambda ws: ws.close())
    page = context.new_page()
    page.set_default_timeout(6000)
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(ORIGIN + "/social/#lang-en")
    login(page, "owner")
    return context, page, errors


def open_synced_background(page, fixture):
    loc = page.locator
    loc("#session-user-pill").click()
    expect(loc("#account-dialog-body")).to_be_visible()
    # The account fixture intentionally holds the identity links request.
    for _ in range(100):
        if fixture.links is not None:
            break
        page.wait_for_timeout(20)
    assert fixture.links is not None, "identity links request was not issued"
    fixture.fulfill(fixture.links, {"identities": []})
    fixture.links = None
    loc("#account-background").click()
    expect(loc("#look-dialog")).to_be_visible()
    expect(loc("#look-sync")).to_be_checked()
    expect(loc("#look-sync")).to_be_enabled()
    expect(loc("#look-scope")).to_have_text(PRIVATE)


def assert_saved(fixture, loc):
    expect(loc("#look-dialog")).to_be_hidden()
    expect(loc("#personal-wallpaper img")).to_be_visible()
    assert fixture.saves == 1 and fixture.wall.get("photo", "").startswith("/9j/"), fixture.wall


def check_invalid_image(browser):
    fixture = Fixture()
    fixture.wall = {"revision": "seed", "preset": "mint"}
    context, page, errors = new_page(browser, fixture)
    loc = page.locator
    open_synced_background(page, fixture)
    loc("#look-reset").click()
    expect(loc("#look-scope")).to_have_text(RESET_SYNC)

    # Valid MIME and a size under 5 MB, but the bytes cannot be decoded.
    loc("#look-file").set_input_files(
        {"name": "corrupt.png", "mimeType": "image/png", "buffer": b"not a real png"})
    expect(loc("#look-status")).to_have_text(INVALID)
    expect(loc("#look-save")).to_be_disabled()
    expect(loc("#look-sync")).to_be_enabled()
    expect(loc("#look-sync")).to_be_checked()
    expect(loc("#look-scope")).to_have_text(PRIVATE)
    expect(loc("#look-status")).to_have_text(INVALID)
    expect(loc("#look-choose")).to_be_enabled()
    expect(loc("#look-reset")).to_be_enabled()
    expect(loc("#look-close")).to_be_enabled()
    expect(loc("#look-adjust")).to_be_hidden()

    # The restored sync control still works and recovers the current wallpaper.
    loc("#look-sync").click()
    expect(loc("#look-sync")).not_to_be_checked()
    expect(loc("#look-preview")).to_have_attribute("data-preset", "mint")
    expect(loc("#look-scope")).to_have_text(STOP_SYNC)
    loc("#look-sync").click()
    expect(loc("#look-sync")).to_be_checked()
    expect(loc("#look-scope")).to_have_text(PRIVATE)

    loc("#look-file").set_input_files(SITE / "assets/inbox-dark.webp")
    expect(loc("#look-preview img")).to_be_visible()
    expect(loc("#look-adjust")).to_be_visible()
    expect(loc("#look-status")).to_be_empty()
    expect(loc("#look-save")).to_be_enabled()
    expect(loc("#look-sync")).to_be_enabled()
    loc("#look-save").click()
    assert_saved(fixture, loc)
    assert not errors, errors
    context.unroute_all(behavior="wait")
    context.close()
    print("PASS invalid image recovery", flush=True)


def check_crop_failure(browser):
    fixture = Fixture()
    fixture.wall = {"revision": "seed", "preset": "mint"}
    context, page, errors = new_page(browser, fixture)
    loc = page.locator
    open_synced_background(page, fixture)
    loc("#look-reset").click()
    expect(loc("#look-scope")).to_have_text(RESET_SYNC)

    # Fail the first canvas export so decoding succeeds but the crop does not.
    page.evaluate("""() => {
        const real = HTMLCanvasElement.prototype.toBlob;
        HTMLCanvasElement.prototype.toBlob = function (callback) {
            HTMLCanvasElement.prototype.toBlob = real;
            setTimeout(() => callback(null), 0);
        };
    }""")
    loc("#look-file").set_input_files(SITE / "assets/inbox-dark.webp")
    expect(loc("#look-status")).to_have_text(INVALID)
    expect(loc("#look-save")).to_be_disabled()
    expect(loc("#look-sync")).to_be_enabled()
    expect(loc("#look-sync")).to_be_checked()
    expect(loc("#look-scope")).to_have_text(PRIVATE)
    expect(loc("#look-status")).to_have_text(INVALID)
    expect(loc("#look-adjust")).to_be_visible()
    expect(loc("#look-choose")).to_be_enabled()
    expect(loc("#look-reset")).to_be_enabled()
    expect(loc("#look-close")).to_be_enabled()

    # Retrying the crop from the position slider succeeds and clears the error.
    loc("#look-position").press("ArrowRight")
    expect(loc("#look-preview img")).to_be_visible()
    expect(loc("#look-status")).to_be_empty()
    expect(loc("#look-save")).to_be_enabled()
    expect(loc("#look-sync")).to_be_enabled()
    loc("#look-save").click()
    assert_saved(fixture, loc)
    assert not errors, errors
    context.unroute_all(behavior="wait")
    context.close()
    print("PASS crop failure recovery", flush=True)


if __name__ == "__main__":
    with sync_playwright() as pw:
        chrome = pw.chromium.launch(channel="chrome")
        check_invalid_image(chrome)
        check_crop_failure(chrome)
        chrome.close()

"""Check when the real Social feed fetches images in Chromium with fixture data."""

import argparse
from contextlib import closing
import json
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

from playwright.sync_api import expect, sync_playwright

from social_notes_browser_smoke import API, IDENTITY, ORIGIN, SITE, NotesFixture, sign_out_via_account


def social_csp():
    config = json.loads((SITE / "vercel.json").read_text(encoding="utf-8"))
    social_headers = next(rule["headers"] for rule in config["headers"] if rule["source"] == "/social(.*)")
    return {entry["key"]: entry["value"] for entry in social_headers}


class ImageFeedFixture(NotesFixture):
    def __init__(self):
        super().__init__()
        self.notes_enabled = False
        self.requests = []
        self.hold_first = True
        self.writes = []
        self.pending = None
        self.image_ids = [str(UUID(int=100 + number)) for number in range(20)]
        self.posts = [
            {
                "id": str(UUID(int=200 + number)),
                "author": {"userId": IDENTITY["stranger"], "displayName": "Fixture"},
                "body": f"Photo post {number + 1}",
                "createdAt": "2026-11-29T00:00:00Z",
                "reactions": [],
                "commentCount": 0,
                "image": {
                    "url": "/api/v1/feed/images/" + image_id,
                    "width": 540,
                    "height": 1200,
                    "mimeType": "image/webp",
                },
            }
            for number, image_id in enumerate(self.image_ids)
        ]

    def route(self, route):
        request = route.request
        url = urlsplit(request.url)
        if url.path == API + "/posts/restricted" and request.method == "POST":
            self.writes.append(request.post_data_json)
            route.fulfill(status=404, content_type="application/json", body="{}")
            return
        if request.url.startswith("blob:" + ORIGIN + "/"):
            route.continue_()
            return
        if url.netloc == urlsplit(ORIGIN).netloc and url.path == "/social/":
            route.fulfill(path=str(SITE / "social/index.html"), content_type="text/html", headers=social_csp())
            return
        if (url.netloc == urlsplit(ORIGIN).netloc
                and request.method == "GET"
                and request.headers.get("authorization") == "Bearer owner"):
            if url.path == API + "/posts":
                self.fulfill(route, {"items": self.posts, "nextCursor": None})
                return
            image_id = url.path.removeprefix(API + "/images/")
            if image_id in self.image_ids:
                self.requests.append(image_id)
                if self.hold_first and image_id == self.image_ids[0]:
                    self.hold_first = False
                    self.pending = route
                    return
                route.fulfill(path=str(SITE / "assets/chat-dark.webp"), content_type="image/webp")
                return
        super().route(route)


def check_feed(browser, width):
    fixture = ImageFeedFixture()
    # Legacy posts may lack either dimension. Simulate the first and last cards.
    for post in (fixture.posts[0], fixture.posts[-1]):
        post["image"].update(width=None, height=None)
    with closing(browser.new_context(
        viewport={"width": width, "height": 800}, reduced_motion="reduce",
        is_mobile=width < 768, has_touch=width < 768,
    )) as context:
        context.route("**/*", fixture.route)
        page = context.new_page()
        page.goto(ORIGIN + "/social/")
        page.locator("#login-identifier").fill("owner")
        page.locator("#login-password").fill("local fixture")
        page.locator("#login-button").click()
        cards = page.locator(".post-card")
        expect(cards).to_have_count(len(fixture.posts))
        cards.first.scroll_into_view_if_needed()
        first_slot = cards.first.locator(".post-image-wrap")
        expect(first_slot).to_have_attribute("aria-busy", "true")
        page.wait_for_timeout(350)
        assert fixture.pending is not None
        pending_first = first_slot.bounding_box()["height"]
        assert pending_first >= 140
        assert "Đang tải" not in first_slot.inner_text()
        # Broken encoded data must not leave an empty slot or poison the retry cache.
        fixture.pending.fulfill(body=b"broken", content_type="image/webp")
        first_slot.locator(".image-retry-button").click()
        expect(cards.first.locator("img.post-image")).to_be_visible()
        assert abs(first_slot.bounding_box()["height"] - pending_first) < 1
        assert fixture.requests.count(fixture.image_ids[0]) == 2
        page.wait_for_load_state("networkidle")
        before_scroll = list(fixture.requests)
        last_is_offscreen = cards.last.evaluate(
            "element => element.getBoundingClientRect().top > innerHeight * 2"
        )

        removed_id = fixture.image_ids[-2]
        fixture.posts.pop(-2)
        page.locator("#refresh-button").click()
        expect(cards).to_have_count(len(fixture.posts))
        expect(cards.first.locator("img.post-image")).to_be_visible()
        assert fixture.requests.count(fixture.image_ids[0]) == 2

        last_image_area = cards.last.locator(".post-image-wrap")
        pending_height = last_image_area.evaluate("area => area.getBoundingClientRect().height")
        cards.last.scroll_into_view_if_needed()
        last_image = cards.last.locator("img.post-image")
        expect(last_image).to_be_visible()
        assert last_image.evaluate("image => image.decode().then(() => image.naturalWidth > 0)")
        loaded_height = last_image_area.evaluate("area => area.getBoundingClientRect().height")
        final_requests = list(fixture.requests)
        page.locator("#composer-details > summary").click()
        audience = page.locator("#post-audience")
        expect(audience).to_be_visible()
        expect(audience).to_have_value("EVERYONE")
        audience.select_option("ONLY_ME")
        page.locator("#post-body").fill("Private fixture")
        page.locator("#post-submit").click()
        expect(audience).to_be_enabled()
        expect(audience).to_have_value("ONLY_ME")
        assert len(fixture.writes) == 1 and fixture.writes[0]["audience"] == "ONLY_ME"
        sign_out_via_account(page)
        expect(cards).to_have_count(0)
        expect(page.locator("#login-form")).to_be_visible()

    last_id = fixture.image_ids[-1]
    return {
        "width": width,
        "images_in_fixture": len(fixture.image_ids),
        "requests_before_scrolling_deeper": len(before_scroll),
        "last_post_was_offscreen": last_is_offscreen,
        "last_image_requested_before_scroll": last_id in before_scroll,
        "last_image_requests_after_scroll": final_requests.count(last_id),
        "removed_offscreen_image_requests": final_requests.count(removed_id),
        "last_image_pending_height": pending_height,
        "last_image_loaded_height": loaded_height,
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--chrome", type=Path)
    parser.add_argument("--engine", choices=("chromium", "webkit"), default="chromium")
    parser.add_argument("--report", type=Path, required=True)
    args = parser.parse_args()
    if args.chrome and args.engine != "chromium":
        parser.error("--chrome is only supported with Chromium")
    with sync_playwright() as pw:
        launch_options = {"executable_path": str(args.chrome)} if args.chrome else {}
        browser_type = pw.webkit if args.engine == "webkit" else pw.chromium
        with closing(browser_type.launch(**launch_options)) as browser:
            report = {
                "browser": f"{args.engine} {browser.version}",
                "cases": [check_feed(browser, width) for width in (320, 390, 768, 1366)],
            }
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for case in report["cases"]:
        assert case["last_post_was_offscreen"]
        assert 0 < case["requests_before_scrolling_deeper"] < case["images_in_fixture"]
        assert not case["last_image_requested_before_scroll"]
        assert case["last_image_requests_after_scroll"] == 1
        assert case["removed_offscreen_image_requests"] == 0
        assert case["last_image_pending_height"] >= 140
        assert abs(case["last_image_pending_height"] - case["last_image_loaded_height"]) < 1


if __name__ == "__main__":
    main()

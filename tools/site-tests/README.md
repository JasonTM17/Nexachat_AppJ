# Site script tests

Behaviour tests for the JavaScript served from `site/`. They use Node's built-in
test runner and a small in-repo DOM shim, so they need no packages, network,
browser, emulator or server.

```sh
cd tools/site-tests
npm test
```

Current coverage: `site/delete-account.js` (validation, OTP step flow, error and
rate-limit messages, focus/busy handling, phone-change reset, and the rule that
the phone number and one-time code never appear in a request URL). The tests
also check that every element id used by the script exists in
`site/delete-account.html`, so fixture drift fails red.

`social-client.test.mjs` covers the Social v1 auth/session transport with a
stubbed `fetch`: same-origin relative URLs, no bearer on login, no durable token
storage, one shared refresh for simultaneous and delayed 401 responses, exactly
one replay per request, stable JSON idempotency keys across an auth replay,
logout during a deferred refresh preventing resurrection, fail-closed ambiguous
refresh transport failure, response bodies rejected after logout, no-JS login
form credential serialization prevention, hidden-state CSS precedence, and
rejection of foreign or malformed image/request paths. These are transport and
static-contract tests only; they make no production availability claim.

CI runs the same command in the `site-js-test` job. No secrets are involved.

## Chat continuity and friend invitations

Run `python tools/site-tests/chat_continuity.py --channel chrome` from the
repository root with Python Playwright and Chrome installed. Omit the channel
for Playwright Chromium. Use `--output <directory>` to capture group and
invitation dialogs. The fixture intercepts HTTP and WebSockets and simulates
visibility changes. It checks DOM identity, geometry, reading position, drafts,
group creation, request acceptance and paired button alignment at 1536, 390 and
320 CSS pixels. Use the server's `FriendFlowIT` for real PostgreSQL behavior.

## Appearance and friends

The site CI job runs Python Playwright 1.60.0 with installed Chrome.
Run `python -B tools/site-tests/appearance_browser.py` for both locales,
account isolation, cover removal, comment submission and 200% text.
`appearance_recovery_browser.py` is the focused fixture for the wallpaper
dialog after corrupt image bytes or a crop failure: the error stays visible,
controls and scope are restored, and a retry or new image previews and saves.
Run `python -B tools/site-tests/tab_resume_browser.py` to measure scroll
drift and keyboard focus across native tab changes with configuration and
presence responses held back. The first-frame time is diagnostic.

## Native Chrome tab regression

From the repo root, run `python -B tools/site-tests/chat_native_tabs.py` with
installed Chrome and Python Playwright supporting `connect_over_cdp(no_defaults=True)`.
Use `--chrome <executable>` to override the browser location, `--headed` to
show the isolated window, or `--widths 1536 390 320` for the full layout check.
The script uses a temporary profile, the browser's existing default context and
two tabs. HTTP and WebSocket requests are intercepted. It requires actual
hidden/visible events, checks individual animation frames, preserves a mid-thread
anchor and draft, replays duplicated messages, appends peer messages, verifies
bottom following, and checks that private notes disappear while the feed stays
in place. The phone widths test responsive web layouts.

See [web chat architecture](../../docs/architecture/web-chat.md) for module
ownership. Run `node --test tools/site-tests/social-chat*.test.mjs` for the
controller and module tests.

## Responsive UX and keyboard checks

Run `python -B tools/site-tests/social_ux_browser.py --channel chrome` with
Python Playwright and installed Chrome. Add `--output <directory>` for local
screenshots. The seven cases cover 320–1366 CSS pixels, Vietnamese and English,
light and dark themes and root font sizes of 100–200%. The settings flow
changes the theme mid-test. The checks use fixture accounts and intercepted
HTTP and WebSocket traffic. They exercise auth navigation, password visibility,
feed filtering and search, keyboard focus restoration, long account names,
email form layout, color names at large font sizes, profile editing and logout.
They do not send email.

Run `python -B tools/site-tests/chat_messenger_ux.py` to check group avatars,
menus, local timestamps, sticker delivery and draft focus. Its large-text case
resizes an active conversation between 320 and 390 px at 200% type and checks
that initials remain inside the circle and short drafts stay readable.

Use `python -B tools/site-tests/social_image_browser_smoke.py --chrome <executable> --report <path.json>`
to check image loading and reserved space at four widths.
`chat_header_layout.py` is an optional Playwright check for the Web chat thread
header at 320–1024 px. It serves `site/social/index.html` and the Social stylesheets
statically (JavaScript blocked), forces the normal direct-chat thread state
(back button, 40 px avatar, call/video, archive, wallpaper and Ask controls),
and asserts that the header never overflows, the conversation identity stays
readable (`>= 80 px`, and no narrower than `--baseline-rev`), the presence status
is not truncated, and Ask is a 44 px icon button. It uses an installed Chrome
when found, or Playwright's Chromium:

```sh
python tools/site-tests/chat_header_layout.py --baseline-rev origin/main --assert --report header-layout.json
```

The same header rules and the 44 px group-chip remove target are also pinned by
the Node test `thread header and group-chip CSS keep identity readable with the
archive control and a 44px remove target` in `social-chat.test.mjs`.

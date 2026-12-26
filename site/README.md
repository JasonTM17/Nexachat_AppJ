# NexaChat Static Site & App Links Configuration

This directory contains the static site for `nexachat.io.vn`, deployed on Vercel: a bilingual landing page (`index.html`, `style.css`, screenshots in `assets/`), the download, privacy, terms and account-deletion pages, the invite-link page under `join/`, and the committed admin-console bundle under `admin/` (rebuilt with `admin-web/scripts/build-site-bundle.sh`; CI fails when the committed copy drifts). The marketing pages have no build step and no third-party requests; the strict CSP in `vercel.json` allows only same-origin styles, scripts and images.

The landing page follows the operating system's colour scheme until the visitor chooses a theme. Its header toggle stores the choice in `social.theme.v2`, shared with Social, and still migrates a legacy `nexa.homeTheme` value on read; with storage blocked, the toggle works for the current page. Vietnamese is the default. The language selector remembers the visitor’s choice at `/` in `nexachat-lang` and `social.language` (both shared with Social and the other public pages), and `lang.js` applies that stored choice on every public page. Old `/#lang-vi` and `/#lang-en` links select a language and normalize to the same path without reloading. Query parameters and direct section links still work. With JavaScript disabled, CSS uses the language fragment. Keep both panes in sync when editing copy.

The landing page gives the Android APK and NexaChat Social separate entry points in both languages. The Android link uses the existing stable download page and the Social link opens the matching language. The feed preview uses a Social screenshot with synthetic content. The phone illustrates a sample conversation.

The public pages, Social and Web Admin share the locally hosted [Manrope](https://fonts.google.com/specimen/Manrope) heading face and [Source Sans 3](https://fonts.google.com/specimen/Source+Sans+3) body face. The Latin, Latin Extended and Vietnamese WOFF2 files and their SIL Open Font License notices live under `assets/fonts/`. The Admin build consumes the same stylesheet from source.

`/social/` is the dependency-free NexaChat Social v1 browser client. It uses the same visual language as the Android chat/call design system, same-origin `/api/social/v1` proxying, memory-only session tokens, and no third-party runtime requests. Its API/compatibility contract is documented in [docs/architecture/social-api.md](../docs/architecture/social-api.md). Web Social (and the Electron desktop wrapper that loads it) reads the anonymous `appUpdate` release metadata and shows a localized update notice with a fixed link to the official download page when the running release is older; a dismissed notice snoozes that release for 24 hours. The Web release marker lives in `site/social/social-update.js` and must match the newest `CHANGELOG.md` release heading.

On Social, the friends sidebar can reuse the last server response for up to 30 seconds when you return to the feed. The page keeps it in memory for the current account only, refreshes in the background and discards the copy on logout, account or friendship changes, or a failed request. Only the server decides who appears offline.

## Digital Asset Links (`.well-known/assetlinks.json`)

Android uses Digital Asset Links to verify App Links ownership for opening HTTPS invite links (`https://nexachat.io.vn/join/<token>`) directly in the NexaChat Android app.

Currently, `site/.well-known/assetlinks.json` contains the production declaration for package `com.nexachat` with these certificate fingerprints, in this order:
- Release signing key, which signs every APK published on GitHub Releases. It must stay first: the release workflow and `site/check.py` compare entry 0 with the APK signer.
  SHA-256: `E7:41:9A:48:A4:9D:20:4E:55:70:60:6E:B8:33:96:8D:CD:A7:28:E2:AC:99:D7:24:3B:2C:FE:8C:15:8A:39:DF`
- Upload key: `AA:A9:6B:96:7C:ED:C6:78:DE:9C:77:35:78:5C:87:8C:B2:5D:AA:43:52:9B:E0:DF:EF:0B:73:93:4D:BE:01:7A`

### Appending Play App Signing Key Fingerprint

When deploying the app to Google Play with Google Play App Signing enabled, Google Play signs the downloaded APKs with a separate app signing key. To ensure App Links verify on user devices installing from Google Play, append the Play App Signing key fingerprint:

1. Open the [Google Play Console](https://play.google.com/console).
2. Select your app (`com.nexachat`).
3. Navigate to **Setup** -> **App signing**.
4. Under **App signing key certificate**, locate the **SHA-256** certificate fingerprint and copy the colon-separated hex string.
5. Append this fingerprint to the `sha256_cert_fingerprints` array in `site/.well-known/assetlinks.json`:
   ```json
   [
     {
       "relation": [
         "delegate_permission/common.handle_all_urls"
       ],
       "target": {
         "namespace": "android_app",
         "package_name": "com.nexachat",
         "sha256_cert_fingerprints": [
           "E7:41:9A:48:A4:9D:20:4E:55:70:60:6E:B8:33:96:8D:CD:A7:28:E2:AC:99:D7:24:3B:2C:FE:8C:15:8A:39:DF",
           "AA:A9:6B:96:7C:ED:C6:78:DE:9C:77:35:78:5C:87:8C:B2:5D:AA:43:52:9B:E0:DF:EF:0B:73:93:4D:BE:01:7A",
           "PLAY_APP_SIGNING_SHA256_FINGERPRINT_HERE"
         ]
       }
     }
   ]
   ```
6. Redeploy the site to Vercel:
   ```bash
   vercel deploy --prod --yes

   A production deployment becoming `READY` does not guarantee the custom domain already
   serves it: alias promotion on this project has been observed to lag by more than an hour
   (2026-12-11: `f8d6b39c` was created at 13:37Z and its alias updated at 14:56Z; `4f7dd669`
   was `READY` at 17:06Z while `nexachat.io.vn` still served the previous build at 18:05Z).
   Confirm which revision is live by comparing the served `ETag` with the md5 of the committed
   file (`curl -sD - -o /dev/null https://nexachat.io.vn/social/social.css` versus
   `git show HEAD:site/social/social.css | md5sum`), and read the current target with
   `GET /v4/aliases?domain=nexachat.io.vn`. To promote immediately, call
   `POST /v13/deployments/{deploymentUid}/aliases?teamId={teamId}` with the body
   `{"alias": "nexachat.io.vn"}`: the documented plural form `{"aliases": [...]}` returns a
   misleading `invalid_alias` error mentioning `.vercel.app`, and `vercel alias set` /
   `vercel promote` fail for this token with "Deployment belongs to a different team" and
   "You don't have access to the domain". Only the apex needs promoting; `www` keeps its
   domain-level 308 redirect to the apex.
   ```

### Security Policy: Never Add Debug Key

> **CRITICAL**: The debug key (`android/debug.keystore`) must **never** be added to `assetlinks.json`.
> The debug keystore uses public, well-known credentials (`androiddebugkey` / `android`). Adding it would allow any rogue debug build installed on an Android device to claim URL handling for `nexachat.io.vn`. Only genuine release credentials (the upload key and the Google Play App Signing key) may be listed.

## Account Deletion Web Flow (`delete-account.html`)

For users who uninstalled the app or lost access to their device, `site/delete-account.html` provides a self-service web deletion path:
1. User enters their registered E.164 phone number.
2. The page calls `POST /api/v1/account-deletion/request` to issue a 6-digit OTP to the verified recovery email.
3. User enters the OTP code and confirms deletion via `POST /api/v1/account-deletion/confirm`.
4. Logic is encapsulated in `site/delete-account.js` with zero external dependencies and strict CSP (`connect-src` limited to configured API origin, default empty).

## Vercel Build Skip (`ignoreCommand`)

In `site/vercel.json`, the deployment ignore command is configured as:
```json
"ignoreCommand": "bash -c 'p=$VERCEL_GIT_PREVIOUS_SHA; [ -n \"$p\" ] && git cat-file -e \"$p^{commit}\" 2>/dev/null || exit 1; git diff --quiet \"$p\" \"${VERCEL_GIT_COMMIT_SHA:-HEAD}\" -- :/site 2>/dev/null && exit 0; exit 1'"
```
This ensures multi-commit pushes do not mistakenly skip builds when changes touch `site/`, while skipping builds safely when only non-site files change. See [docs/operations/domain-and-app-links.md](../docs/operations/domain-and-app-links.md#8-vercel-build-skip-ignorecommand) for details.

## Vercel cache headers and 404 limitation

`site/vercel.json` sets long-lived immutable caching
(`public, max-age=31536000, immutable`) only on the two content-hashed asset
trees: `/admin/assets/(.*)` (Vite build) and `/social/v/<hash>/(.*)` (Social
runtime assets generated by `tools/release/version-site-assets.mjs`).
Unversioned `/social/**` and other static assets keep
`public, max-age=0, must-revalidate` (the `/social` rule excludes `v/` with a
negative lookahead), and `/social/index.html` has no cache rule so it keeps
the platform default revalidation (`site/check.py` and
`tools/site-tests/web-shell-cls-cache.test.mjs` enforce all of this; do not
reintroduce a `stale-while-revalidate` window because freshly deployed HTML
could then pair with old JS/CSS or repeat a cached 404).

### Versioned Social assets

`site/social/index.html` is a checked-in, rewritten shell: every root-relative
`href`/`src`/`srcset` that points at a Social runtime asset loads it from
`/social/v/<hash>/...`, where `<hash>` is the 12-hex content hash of the
versioned source set (all `site/social/**/*.js|css|svg` except `index.html`
and `sw.js`, `site/assets/app-color.js|css`, `site/assets/fonts/*.css|woff2`,
`site/assets/social-preview-*.webp`, and the root favicon/touch icons). The
generated tree preserves site-relative paths, so relative ES module imports
and CSS `url()` references resolve inside the versioned tree; the generator
also rewrites the absolute lazy-stylesheet and preview-image URLs inside the
copied `social-app.js` and the chat-empty mask icon inside the copied
`navigation.css`. Unversioned source files remain in place for tests, tools
and runtime routes that must stay stable (`/social/sw.js`,
`/social/chat/stickers/**`, `/manifest.webmanifest`).

After changing any file in that versioned set, regenerate and commit the tree,
manifest and shell before committing:

```sh
node tools/release/version-site-assets.mjs          # writes site/social/v/<hash>/ + manifest.json, rewrites index.html
node tools/release/version-site-assets.mjs --check  # verifies the committed output
```

`python site/check.py` (structural checks plus `version-site-assets.mjs
--check` when Node is available) and `tools/site-tests/social-asset-versioning.test.mjs`
fail when the committed tree, `site/social/v/manifest.json` or
`site/social/index.html` drifts from the sources. When merging branches that
both touched Social assets, resolve generated files by rerunning the generator
instead of hand-merging `site/social/v/`.

Vercel `headers` rules match by request path only and cannot be conditioned on
the response status, so a **missing** file under the immutable patterns (for
example an old hashed admin chunk or an old `/social/v/<old-hash>/` module
requested by a stale cached `index.html`/open tab after a deploy) can still
receive the same `Cache-Control` on its 404 response. The immutable header on
a missing hashed asset keeps that 404 in browser/CDN caches; unversioned
`/social/*` source assets are revalidated because they carry `max-age=0`.
Static `vercel.json` configuration cannot express "only cache 200 responses"
for these patterns; `site/check.py` pins the header patterns so they must not
be loosened ad hoc. Keep the admin bundle content-hashed (the build already
emits `index-<hash>.js|css`; never rename it to an unversioned path), keep the
Social generator pruning old version directories, and clear/purge the deploy
alias or hard-refresh a client that cached an old 404. The Admin Ops/Release
dashboard and release notes surface version drift; treat this 404 caching
behavior as a platform limitation documented in
`docs/quality/known-limitations.md`.

## Site Validation & Testing

- **Static site checks:** `python site/check.py` validates HTML validity, link resolution, digital asset links JSON/fingerprints, security headers in `vercel.json`, the versioned `/social/v/<hash>/` tree and rewritten shell (`node tools/release/version-site-assets.mjs --check`), token formats, and ignore-command execution.
- **Social asset versioning:** run `node tools/release/version-site-assets.mjs` after any change to the versioned Social JS/CSS/SVG, shared `app-color`, font, preview or favicon/touch assets; see “Versioned Social assets” above.
- **JavaScript unit tests:** `cd tools/site-tests && npm test` runs headless Node tests verifying `site/delete-account.js` form validation, OTP state transitions, rate-limit handling, URL parameter safety, and Social asset versioning freshness/walking. See [tools/site-tests/README.md](../tools/site-tests/README.md).

## AI-agent and scanner policy files

The public site publishes machine-readable and human-readable opt-out files: `robots.txt` (AI/agent `Disallow: /` groups, the draft shared `__usage_ai-training` preference token, wildcard disallows for private routes, scanner targets and traps), `ai.txt`, `llms.txt` (a policy notice, not a content index), bilingual `ai-policy.md` and `security.md`, and RFC 9116 `security.txt` in both `.well-known/security.txt` and the root copy. `site/vercel.json` serves the `.md` files as `text/markdown; charset=utf-8`, the text files as `text/plain`, and adds `X-Robots-Tag: noindex, nofollow, noai, noimageai` to admin, invite and API response routes. Keep the two `security.txt` copies identical and `Expires` in the future; `site/check.py` enforces both.

`site/.vercelignore` excludes internal tooling and repository documentation (`check.py`, `README.md`, caches) from the deployed static output; do not remove it or place secrets/internal scripts in `site/`. The trap paths `/agent-trap/`, `/bot-trap/` and `/crawler-check` are never linked from a real page and are denied at the Vercel edge together with common vulnerability-scanner paths (`/.env`, `/.git`, `wp-*`, `phpmyadmin`, `actuator`, `*.sql`/`*.php` probes outside `/api/`, `/social/`, `/join/`, `/admin/`). Those edge rules and the per-IP rate limit on `POST /api/social/v1/session/*` live in the Vercel project firewall configuration, not in this repository; their state and reproduction steps are recorded in [docs/quality/security.md](../docs/quality/security.md) §10. Live verification: `python tools/site-tests/ai_agent_waf_probe.py --groups agents,browsers,policy,allowed --delay 2` from a fresh IP, then `--groups scanner`; the scanner wave reports explicit `deny` and autonomous Vercel `challenge` counts (a fresh IP typically gets explicit deny first, then the challenge takes over after about 9–10 scanner-like probes; both block with 403). `--check-rate-limit` adds the burst check.

## Social appearance

Account settings offer public cover and avatar changes with local crop previews. JPEG, PNG and WebP input up to 5 MB is converted to JPEG before upload. Only the owner can update the image. Profile previews use the existing author endpoint and visibility rules. A cover shares the avatar file visibility model and is public to signed-in users who have its URL. Never place private information in a cover.

Social wallpapers are stored in IndexedDB per account and browser. A conversation wallpaper is shared only after the explicit Apply action. Feed comments keep Enter for newlines and allow Ctrl+Enter or Cmd+Enter to submit.

Run `python -B tools/site-tests/appearance_browser.py` with Chrome and Playwright for the fixture-based appearance checks.

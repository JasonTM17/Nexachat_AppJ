# Google sign-in setup (operators)

End-to-end checklist for enabling **Sign in with Google** on NexaChat. The
Android app uses Google's Credential Manager with a **Web application** OAuth
client ID; the server verifies ID tokens with Google's public JWKS (no client
secret). For REST contract details see [docs/architecture/api-contract.md](../architecture/api-contract.md);
for security rules see [docs/quality/security.md](../quality/security.md).

## Google Cloud Console

1. Open [Google Cloud Console](https://console.cloud.google.com/) and select or
   create a project for NexaChat.
2. **APIs & Services → Library** — enable **Google Identity Services** (and
   ensure the project can use OAuth).
3. **APIs & Services → OAuth consent screen** — configure the consent screen
   (External or Internal per your audience), add the app name and support email,
   and publish or verify as required for production testers.
4. **APIs & Services → Credentials → Create credentials → OAuth client ID**:
   - **Web application** — create one client. This ID is the expected `aud` of
     the ID token and is what the Android app passes to Credential Manager as
     `serverClientId`. Copy it into server `NEXACHAT_GOOGLE_WEB_CLIENT_ID` and
     Android `GOOGLE_WEB_CLIENT_ID` (see below). Do not commit real values.
   - **Android** — create **two** clients:
     - **Debug** — package name `com.nexachat.debug`; register the SHA-1 of the **debug signing key** (see
       [Android OAuth fingerprints](#android-oauth-fingerprints)).
     - **Release** — package name `com.nexachat`; register the SHA-1 of the key that
       **actually signs the APK users install** — for GitHub-release APKs that is
       the keystore in the `ANDROID_KEYSTORE_BASE64` Actions secret, not
       necessarily a local upload keystore (see
       [Android OAuth fingerprints](#android-oauth-fingerprints)).
     Each Android OAuth client has its own client ID string. The server does not
     read those IDs from separate env vars; list both in one place (below).

## Server environment variables (authoritative names)

Spring binds `nexachat.google.signin.*` in
`server/src/main/resources/application.yml` from these names only:

| Environment variable | Role |
|---|---|
| `NEXACHAT_GOOGLE_SIGNIN_ENABLED` | Master switch (`false` = all `/api/v1/auth/google/*` return 404) |
| `NEXACHAT_GOOGLE_WEB_CLIENT_ID` | Required when enabled; expected token `aud` |
| `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS` | Required when enabled; **comma-separated** Android OAuth client IDs trusted as token `azp` |
| `NEXACHAT_GOOGLE_SIGNIN_ISSUER` | Optional; comma-separated exact token `iss` values (default: `accounts.google.com,https://accounts.google.com`); blank or empty configuration fails startup |
| `NEXACHAT_GOOGLE_JWKS_URI` | Optional; default Google's JWKS URL (override only in tests) |
| `NEXACHAT_GOOGLE_NONCE_TTL_SECONDS` | Optional; single-use nonce lifetime (default `300`) |
| `NEXACHAT_GOOGLE_SIGNUP_ENABLED` | Google **account creation** from an unknown Google `sub` (default `false`); requires sign-in enabled and a verified Google email |

`GoogleSignInProperties` and `GoogleSignInConfiguration` require a non-blank web
client ID and at least one Android client ID when sign-in is enabled; startup
fails closed otherwise. The issuer allow-list is validated at startup even while
Google sign-in is disabled. Setting it replaces the defaults; include every
exact issuer spelling the deployment trusts.

### Operator env name mismatch (debug + release IDs)

Some operator `.env` files use two separate variables such as
`NEXACHAT_GOOGLE_ANDROID_DEBUG_CLIENT_ID` and
`NEXACHAT_GOOGLE_ANDROID_RELEASE_CLIENT_ID`. **The server does not read those
names.** It reads exactly one variable,
`NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS`, as a comma-separated list.

**Smallest fix (documentation only, no server change):** set

```properties
NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS=<debug-android-client-id>,<release-android-client-id>
```

Use your real debug and release Android OAuth client ID strings (no spaces
required around commas). Order does not matter. There is no documented env
fallback for the two separate names unless a future compose helper merges them;
operators must use the comma list in `.env` and on Render.

## Android configuration

In `android/local.properties` (gitignored) or on the Gradle command line:

```properties
GOOGLE_WEB_CLIENT_ID=<your-web-client-id>.apps.googleusercontent.com
```

```bash
cd android
./gradlew assembleDebug -PgoogleWebClientId=<your-web-client-id>.apps.googleusercontent.com
```

Release builds:

```bash
./gradlew assembleRelease -PapiBaseUrl=https://api.nexachat.io.vn \
  -PgoogleWebClientId=<your-web-client-id>.apps.googleusercontent.com
```

When `GOOGLE_WEB_CLIENT_ID` is empty, `BuildConfig.GOOGLE_WEB_CLIENT_ID` is
empty and every Google entry point is hidden (`CredentialManagerGoogleSignIn`).

### Token shape (why web + Android IDs differ)

Credential Manager requests an ID token using the **Web** client ID as
`serverClientId`. Google sets token `aud` to that web client and often sets
`azp` to the **Android** OAuth client that matches the APK's signing
certificate. The server checks `aud` against `NEXACHAT_GOOGLE_WEB_CLIENT_ID` and
`azp` against the list in `NEXACHAT_GOOGLE_ANDROID_CLIENT_IDS`
(`GoogleIdTokenValidators`).

### Android OAuth fingerprints

**Debug** (local `assembleDebug` installs):

```powershell
keytool -list -v -keystore "$env:USERPROFILE\.android\debug.keystore" -alias androiddebugkey -storepass android -keypass android
```

Use the **SHA-1** line on the **debug** Android OAuth client in Google Cloud.

**Release** (signed APK / Play-style builds): Google matches the certificate of
the **installed APK**, not any keystore on disk. Print the signer's fingerprints
straight off the distributed APK instead of trusting a local keystore:

```bash
apksigner verify --print-certs nexachat-<version>.apk
```

Verified on the `v1.2.7` GitHub release APK — signer
`CN=Nguyen Tien Son, O=NexaChat, C=VN`:

| Digest | Fingerprint |
|---|---|
| SHA-1 | `94:AD:07:4D:52:AC:20:52:89:DE:00:93:68:62:12:97:68:D0:6B:D5` |
| SHA-256 | `E7:41:9A:48:A4:9D:20:4E:55:70:60:6E:B8:33:96:8D:CD:A7:28:E2:AC:99:D7:24:3B:2C:FE:8C:15:8A:39:DF` |

Register that SHA-1 on the **release** Android OAuth client. For Play
distribution, Google Play re-signs the downloaded APK with the Play App Signing
key — register **that** certificate's SHA-1 as well (Play Console → Setup → App
integrity → App signing key certificate) and keep the `ANDROID_KEYSTORE_BASE64`
key's SHA-1 for APKs installed from GitHub releases.

If Google sign-in fails only on one build type, the usual cause is a missing or
wrong SHA-1 on the matching Android OAuth client. Credential Manager surfaces it
as `NoCredentialException` (`Auth.Api.Credentials` logs `bgit: [28433]` in
logcat) — the same exception an emulator with no Google account produces, so
verify the registered fingerprint before assuming the account is the problem.

## Local testing

1. Copy `.env.example` to `.env` and set the Google variables (names only in
   the example; use your real IDs locally, never commit them).
2. Start PostgreSQL and the API with Google vars in the process environment.
   The stock `docker-compose.yml` app service does not forward every Google
   key; for a quick check, export the same variables and run the server from
   `server/` with Maven, or add the keys to your compose overlay.
3. Confirm the feature is on:
   `curl -fsS http://localhost:8080/actuator/health` (service up), then
   `curl -fsS -X POST http://localhost:8080/api/v1/auth/google/nonce` — expect
   `200` with a nonce when enabled, `404` when disabled.
4. Build and install a debug APK with `GOOGLE_WEB_CLIENT_ID` set. Sign in on an
   emulator or device whose Google account is allowed on your consent screen.
   The account must already be **linked** on NexaChat unless
   `NEXACHAT_GOOGLE_SIGNUP_ENABLED=true`, which creates a new account on first
   sign-in (`201`, `newAccount: true`).

Automated tests use a local JWKS and test client IDs (`GoogleTestKeys`); they do
not call Google.


## Browser Social sign-in owner switch

Android Google sign-in and the server-side Google endpoints are controlled by
`NEXACHAT_GOOGLE_SIGNIN_ENABLED` as before. The web Social Google button has a
separate kill switch, `NEXACHAT_GOOGLE_WEB_SIGNIN_ENABLED` (default `false`),
because Google OAuth must be configured for the browser redirect before the
button can work.

Before enabling it in production:

1. In the Google Cloud web OAuth client used by `NEXACHAT_GOOGLE_WEB_CLIENT_ID`,
   add `https://nexachat.io.vn/social/` as an **Authorized redirect URI**.
2. Add `https://nexachat.io.vn` as an **Authorized JavaScript origin**.
3. Set `NEXACHAT_GOOGLE_WEB_SIGNIN_ENABLED=true` on the Render service and
   redeploy.

Until then the server deliberately omits `googleWebClientId` from
`/api/social/v1/config`, so the web client hides the Google controls even when
Android sign-in is enabled.

## Production (Render)

Blueprint keys live in [render.yaml](../../render.yaml). Private client IDs use
`sync: false`. After the first Blueprint apply, set production values in the
Render Dashboard (**Environment**) or with the Render API (**one PUT per key**).
See [docs/operations/deploy-render.md](deploy-render.md) §5. Redeploy after changing
secrets.

Set `NEXACHAT_GOOGLE_SIGNUP_ENABLED=true` only after the server build carrying
Flyway V33 is live. While it is `false`, an unknown Google account is refused
with `GOOGLE_ACCOUNT_NOT_LINKED`.

## Related docs

- [docs/release/android-release.md](../release/android-release.md) — release keystore SHA-1 for the
  release Android OAuth client
- [docs/operations/deploy-render.md](deploy-render.md) — Render env table and secrets
- [docs/operations/operations.md](operations.md) — full environment variable matrix

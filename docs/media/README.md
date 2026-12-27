# Demo media

Still frames and walkthrough GIFs for NexaChat across Android (Tonal Plum
Material 3) and Web/Social/Admin.

## Animated Walkthroughs (`gif/`)

| File | Size | What it shows |
| --- | --- | --- |
| `gif/nexachat-web-tour.gif` | ~0.9 MB | 8-slide Dark & Light interactive tour across Landing, balanced 3-platform Download (`v1.2.127`), Social Web Messenger, and 6-language Admin Console (`VI/EN/JA/KO/ZH/ES`) |
| `gif/nexachat-android-showcase.gif` | ~1.2 MB | Smooth showcase across all 6 current Tonal Plum Android screens (`01-inbox-dark.png` .. `06-summary-dark.png`) |

Recording and palette-conversion tooling for live Android emulator walkthroughs lives in [`tools/gif/`](../../tools/gif/README.md).

## Web Desktop — Dark & Light (`screens/web-*`)

Captured at `1440x900` (English, dark & light themes) from live `https://nexachat.io.vn`:

| File | Theme | What it shows |
| --- | --- | --- |
| `screens/web-landing-dark.png` | Dark | Landing page hero with dual Social + Android previews and route cards |
| `screens/web-landing-light.png` | Light | Landing page hero in light mode with crisp light-mode Social + Android previews |
| `screens/web-download.png` | Dark | Multi-platform download page (`v1.2.127`): balanced 3-column grid for Android APK, Desktop Electron installers, and iOS Web App |
| `screens/web-download-light.png` | Light | Multi-platform download page (`v1.2.127`) in light mode |
| `screens/web-social-auth.png` | Dark | NexaChat Social & Web Messenger guest landing with browser preview, Privacy link, and Continue with Google |
| `screens/web-social-auth-light.png` | Light | NexaChat Social & Web Messenger guest landing in light mode |
| `screens/web-admin-login.png` | Dark | Staff Admin Console split login with 6-language (`VI/EN/JA/KO/ZH/ES`) selector and Dark/Light toggle |
| `screens/web-admin-login-light.png` | Light | Staff Admin Console split login in light mode |

## Mobile Web — Dark & Light (`screens/web-mobile-*`)

Captured at `390x844 @2x` (English, dark & light themes; Download captured with an Android mobile user-agent) from live `https://nexachat.io.vn`:

| Dark | Light | Page |
| --- | --- | --- |
| `screens/web-mobile-landing-dark.png` | `screens/web-mobile-landing-light.png` | Landing page mobile layout with stacked CTAs and dual preview |
| `screens/web-mobile-download-dark.png` | `screens/web-mobile-download-light.png` | Download page (`v1.2.127`) recommending Android APK |
| `screens/web-mobile-social-dark.png` | `screens/web-mobile-social-light.png` | Social & Web Messenger mobile sign-in card with Google button |
| `screens/web-mobile-admin-dark.png` | `screens/web-mobile-admin-light.png` | Staff Admin Console mobile login with 6-language switcher |

## Current Android Tonal Plum Frames (`screens/01-*` .. `screens/06-*`)

Captured on `emulator-5556` (1080×2400 portrait) running the debug build
against the local Spring Boot + PostgreSQL stack with seeded demo data; shown
in the root README gallery.

| File | What it shows |
| --- | --- |
| `screens/01-inbox-dark.png` | Inbox in dark mode: `ACTIVE NOW` strip, filter chips, compose FAB |
| `screens/02-chat-dark.png` | Direct chat in dark mode: pinned banner, merged bubbles, quote block |
| `screens/03-contacts-dark.png` | Contacts in dark mode: letter index, add-contact and new-group rows |
| `screens/04-profile-light.png` | Profile in light mode: theme chips, language row, privacy switches |
| `screens/05-call-dark.png` | Outgoing voice call screen while ringing |
| `screens/06-summary-dark.png` | Conversation summary sheet in dark mode with overview and key points |

## Core Feature Reference Frames (`screens/01-*` .. `screens/17-*`)

| File | What it shows |
| --- | --- |
| `screens/01-login-dark-en.png` | Sign-in card (`✦ NEXACHAT WORKSPACE`), dark/light Material 3 styling |
| `screens/02-register-dark-en.png` | Create-account form with `✦ NEXACHAT WORKSPACE` pill badge |
| `screens/03-inbox-dark-en.png` | Dark Mode Inbox with `ACTIVE NOW` strip, unread badges, and 4 filter chips |
| `screens/04-direct-chat-dark-en.png` | Chat with electric violet outgoing bubble and `👍 1` reaction chip |
| `screens/05-group-chat-dark-en.png` | Group chat with system creation message and composer |
| `screens/06-group-detail-dark-en.png` | Group members, admin role chip, add member and leave group actions |
| `screens/07-contacts-dark-en.png` | Contacts list with contact cards, online dots, and phone subtitles |
| `screens/07-search-phone-dark-en.png` | User search screen with rounded purple-focused search bar |
| `screens/08-profile-top-dark-en.png` | Profile settings in Dark Mode with theme chips, language, presence, and AI summary consent |
| `screens/09-outgoing-call-dark-en.png` | Outgoing 1-to-1 voice call screen, ringing |
| `screens/11-call-failure-dark-en.png` | Call failure dialog with connection status reason |
| `screens/12-summary-dark-en.png` | Conversation summary sheet with generated Overview, Key points, citations, and Action items |
| `screens/14-chat-light-vi.png` | Direct chat in Light Mode (Vietnamese) |
| `screens/16-chat-landscape-dark-en.png` | Chat screen in Dark Mode landscape orientation (2400×1080) |
| `screens/17-offline-chat-dark-en.png` | Offline/disconnected banner in chat with queued outbox message |

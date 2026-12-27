# Demo media

Still frames and walkthrough GIFs for NexaChat across Android (Tonal Plum
Material 3) and Web/Social/Admin.

## Animated Walkthroughs (`gif/`)

| File | Size | What it shows |
| --- | --- | --- |
| `gif/nexachat-web-tour.gif` | ~0.90 MB (`942 KB`) | 10-slide Dark & Light tour: Landing, Download (`v1.2.127`), logged-in Social Feed & 24h Notes, Web Messenger Chat, Privacy & Notification Settings, and 6-language Admin Console |
| `gif/nexachat-android-showcase.gif` | ~0.32 MB (`338 KB`) | 9-slide Dark & Light showcase across Tonal Plum Android screens (Inbox, Chat, Social Feed, Contacts, Profile, Outgoing Call, AI Summary) |

Recording and palette-conversion tooling for live Android emulator walkthroughs lives in [`tools/gif/`](../../tools/gif/README.md).

## System Design Diagrams (`diagrams/`)

Generated via `ak:tech-graph` as vector SVGs and 1920px Retina PNGs; embedded with commentary and Mermaid v11 flows in [`docs/architecture/system-design.md`](../architecture/system-design.md):

| Diagram | Vector (SVG) | Raster (PNG) |
| --- | --- | --- |
| End-to-End System Architecture | `diagrams/01-system-architecture.svg` | `diagrams/01-system-architecture.png` |
| Realtime Messaging & Sync Flow | `diagrams/02-realtime-messaging-flow.svg` | `diagrams/02-realtime-messaging-flow.png` |
| E2EE & Call E2EE v1 Architecture | `diagrams/03-e2ee-calls-architecture.svg` | `diagrams/03-e2ee-calls-architecture.png` |
| AI Summary, RAG & Translation Pipeline | `diagrams/04-ai-rag-pipeline.svg` | `diagrams/04-ai-rag-pipeline.png` |
| CI/CD, GHCR & Cloud Topology | `diagrams/05-cicd-cloud-topology.svg` | `diagrams/05-cicd-cloud-topology.png` |
| Core PostgreSQL ER Schema | `diagrams/06-er-core-schema.svg` | `diagrams/06-er-core-schema.png` |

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

## Web Social & Messenger (Logged-In) — Dark & Light (`screens/web-social-*`)

Captured at `1440x900` (English, dark & light themes) against the local Spring Boot + PostgreSQL stack using synthetic demo accounts (`+84900000001..003`):

| File | Theme | What it shows |
| --- | --- | --- |
| `screens/web-social-feed-dark.png` | Dark | Signed-in 3-column Feed with 24-hour notes rail, composer, friends sidebar, and `v1.2.127` post card |
| `screens/web-social-feed-light.png` | Light | Signed-in 3-column Feed in light mode |
| `screens/web-social-chat-dark.png` | Dark | `NexaChat Team` group chat with reply quote, Tonal Plum bubbles, recalled messages, and seen receipts |
| `screens/web-social-chat-light.png` | Light | `NexaChat Team` group chat in light mode |
| `screens/web-social-settings-dark.png` | Dark | Privacy & notifications modal: online status, read receipts, social activity, streak reminders, email opt-in, quiet hours, quick mute |
| `screens/web-social-settings-light.png` | Light | Privacy & notifications modal in light mode |

## Mobile Web — Dark & Light (`screens/web-mobile-*`)

Captured at `390x844 @2x` (English, dark & light themes; Download captured with an Android mobile user-agent):

| Dark | Light | Page |
| --- | --- | --- |
| `screens/web-mobile-landing-dark.png` | `screens/web-mobile-landing-light.png` | Landing page mobile layout with stacked CTAs and dual preview |
| `screens/web-mobile-download-dark.png` | `screens/web-mobile-download-light.png` | Download page (`v1.2.127`) recommending Android APK |
| `screens/web-mobile-social-dark.png` | `screens/web-mobile-social-light.png` | Social & Web Messenger mobile sign-in card with Google button |
| `screens/web-mobile-social-feed-dark.png` | `screens/web-mobile-social-feed-light.png` | Signed-in mobile Social Feed with bottom navigation pill and `v1.2.127` post card |
| `screens/web-mobile-admin-dark.png` | `screens/web-mobile-admin-light.png` | Staff Admin Console mobile login with 6-language switcher |

## Current Android Tonal Plum Frames (`screens/01-*` .. `screens/07-*`)

Captured on Android emulators (1080×2400 portrait) running the debug build against the local Spring Boot + PostgreSQL stack with seeded demo data; Light frames refreshed on `emulator-5618`.

| File | Theme | What it shows |
| --- | --- | --- |
| `screens/01-inbox-dark.png` | Dark | Inbox in dark mode: `ACTIVE NOW` strip, filter chips, compose FAB |
| `screens/01-inbox-light.png` | Light | Refreshed Inbox in light mode: 3 live 24h notes (`Your note`, `Chi`, `Binh`), filter pills, bottom nav pill |
| `screens/02-chat-dark.png` | Dark | Direct chat in dark mode: pinned banner, merged bubbles, quote block |
| `screens/02-chat-light.png` | Light | Refreshed direct chat with Chi in light mode: Tonal Plum bubbles, seen avatar badges, call action |
| `screens/03-contacts-dark.png` | Dark | Contacts in dark mode: letter index, add-contact and new-group rows |
| `screens/07-social-feed-light.png` | Light | Refreshed Android Social Feed in light mode: 3 live 24h notes + `v1.2.127` post card |
| `screens/04-profile-light.png` | Light | Refreshed Profile in light mode: 8 Material 3 App color swatches, Chat color swatches, and privacy switches |
| `screens/05-call-dark.png` | Dark | Outgoing voice call screen while ringing |
| `screens/06-summary-dark.png` | Dark | Conversation summary sheet in dark mode with overview and key points |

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

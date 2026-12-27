<p align="center">
  <img src="docs/media/logo/banner.png" alt="Biểu ngữ NexaChat" width="720" />
</p>

# NexaChat

[Tiếng Anh / English](README.md) · **Tiếng Việt**

NexaChat là nền tảng nhắn tin thời gian thực và mạng xã hội tự triển khai được:
ứng dụng Android Java 21 (XML Views, Material 3, offline-first bằng Room), Web
Messenger & Social SPA (`site/social/`), ứng dụng máy tính Electron (`desktop/`),
và bảng điều khiển quản trị React (`admin-web/`) — vận hành trên máy chủ Spring
Boot modular monolith, PostgreSQL và STOMP qua WebSocket, với tích hợp Firebase
và nhà cung cấp AI tùy chọn (mặc định đều tắt).

[![CI](https://github.com/JasonTM17/Nexachat_AppJ/actions/workflows/ci.yml/badge.svg)](https://github.com/JasonTM17/Nexachat_AppJ/actions/workflows/ci.yml)
[![Phát hành mới nhất](https://img.shields.io/github/v/release/JasonTM17/Nexachat_AppJ?label=release)](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest)
[![Giấy phép: MIT](https://img.shields.io/badge/License-MIT-733f68.svg)](LICENSE)

## Demo trực quan (GIF)

| Trải nghiệm Web, Social, Download & Admin | Giao diện ứng dụng Android (Tonal Plum) |
| :---: | :---: |
| ![GIF demo Web & Admin của NexaChat](docs/media/gif/nexachat-web-tour.gif) | ![GIF giới thiệu app Android NexaChat](docs/media/gif/nexachat-android-showcase.gif) |

## Ảnh chụp màn hình

### Web Desktop — Tối & Sáng

| Trang chủ — Tối (`nexachat.io.vn`) | Trang chủ — Sáng (`nexachat.io.vn`) |
| :---: | :---: |
| ![Trang chủ web NexaChat tối](docs/media/screens/web-landing-dark.png) | ![Trang chủ web NexaChat sáng](docs/media/screens/web-landing-light.png) |

| Trang tải đa nền tảng `v1.2.127` — Tối | Trang tải đa nền tảng `v1.2.127` — Sáng |
| :---: | :---: |
| ![Trang tải đa nền tảng NexaChat tối](docs/media/screens/web-download.png) | ![Trang tải đa nền tảng NexaChat sáng](docs/media/screens/web-download-light.png) |

| Social & Web Messenger — Tối | Social & Web Messenger — Sáng |
| :---: | :---: |
| ![Đăng nhập NexaChat Social tối](docs/media/screens/web-social-auth.png) | ![Đăng nhập NexaChat Social sáng](docs/media/screens/web-social-auth-light.png) |

| Bảng điều khiển Admin · 6 ngôn ngữ — Tối | Bảng điều khiển Admin · 6 ngôn ngữ — Sáng |
| :---: | :---: |
| ![Đăng nhập Admin Console NexaChat tối](docs/media/screens/web-admin-login.png) | ![Đăng nhập Admin Console NexaChat sáng](docs/media/screens/web-admin-login-light.png) |

### Web Social & Messenger (Đã đăng nhập) — Tối & Sáng

| Bảng tin Social & Ghi chú 24h — Tối | Bảng tin Social & Ghi chú 24h — Sáng |
| :---: | :---: |
| ![Bảng tin Social đã đăng nhập tối](docs/media/screens/web-social-feed-dark.png) | ![Bảng tin Social đã đăng nhập sáng](docs/media/screens/web-social-feed-light.png) |

| Trò chuyện nhóm Web Messenger — Tối | Trò chuyện nhóm Web Messenger — Sáng |
| :---: | :---: |
| ![Web Messenger nhóm tối](docs/media/screens/web-social-chat-dark.png) | ![Web Messenger nhóm sáng](docs/media/screens/web-social-chat-light.png) |

| Cài đặt Quyền riêng tư & Thông báo — Tối | Cài đặt Quyền riêng tư & Thông báo — Sáng |
| :---: | :---: |
| ![Cài đặt quyền riêng tư và thông báo tối](docs/media/screens/web-social-settings-dark.png) | ![Cài đặt quyền riêng tư và thông báo sáng](docs/media/screens/web-social-settings-light.png) |

### Mobile Web — Tối & Sáng

| Trang chủ (Tối) | Tải app `v1.2.127` (Tối) | Đăng nhập Social (Tối) | Bảng tin Social (Tối) | Admin (Tối) |
| :---: | :---: | :---: | :---: | :---: |
| ![Trang chủ mobile tối](docs/media/screens/web-mobile-landing-dark.png) | ![Trang tải mobile tối](docs/media/screens/web-mobile-download-dark.png) | ![Social mobile tối](docs/media/screens/web-mobile-social-dark.png) | ![Bảng tin Social mobile tối](docs/media/screens/web-mobile-social-feed-dark.png) | ![Admin mobile tối](docs/media/screens/web-mobile-admin-dark.png) |

| Trang chủ (Sáng) | Tải app `v1.2.127` (Sáng) | Đăng nhập Social (Sáng) | Bảng tin Social (Sáng) | Admin (Sáng) |
| :---: | :---: | :---: | :---: | :---: |
| ![Trang chủ mobile sáng](docs/media/screens/web-mobile-landing-light.png) | ![Trang tải mobile sáng](docs/media/screens/web-mobile-download-light.png) | ![Social mobile sáng](docs/media/screens/web-mobile-social-light.png) | ![Bảng tin Social mobile sáng](docs/media/screens/web-mobile-social-feed-light.png) | ![Admin mobile sáng](docs/media/screens/web-mobile-admin-light.png) |

### Ứng dụng Android (Material 3 · Tonal Plum) — Tối & Sáng

| Hộp thư (tối) | Hộp thư (sáng) | Trò chuyện (tối) | Trò chuyện (sáng) |
| :---: | :---: | :---: | :---: |
| ![Hộp thư ở chế độ tối](docs/media/screens/01-inbox-dark.png) | ![Hộp thư ở chế độ sáng](docs/media/screens/01-inbox-light.png) | ![Trò chuyện ở chế độ tối](docs/media/screens/02-chat-dark.png) | ![Trò chuyện ở chế độ sáng](docs/media/screens/02-chat-light.png) |

| Bảng tin Social (sáng) | Hồ sơ & Màu chủ đề (sáng) | Danh bạ (tối) | Cuộc gọi đi (tối) | Tóm tắt AI (tối) |
| :---: | :---: | :---: | :---: | :---: |
| ![Bảng tin Social ở chế độ sáng](docs/media/screens/07-social-feed-light.png) | ![Hồ sơ ở chế độ sáng](docs/media/screens/04-profile-light.png) | ![Danh bạ ở chế độ tối](docs/media/screens/03-contacts-dark.png) | ![Màn hình gọi đi](docs/media/screens/05-call-dark.png) | ![Bảng tóm tắt ở chế độ tối](docs/media/screens/06-summary-dark.png) |

## Tính năng

**Nhắn tin**

- Trò chuyện 1-1 và nhóm qua STOMP/WebSocket, gửi lạc quan và hộp thư chờ bền khi ngoại tuyến
- Sửa, xóa và thu hồi trong cửa sổ 24 giờ do máy chủ áp đặt (quản trị viên nhóm có thể thu hồi ngoài cửa sổ); trả lời/trích dẫn, chuyển tiếp, cảm xúc, ghim tin nhắn
- Báo đã nhận và đã xem cùng trạng thái trực tuyến có công tắc riêng tư hai chiều, kèm chỉ báo đang gõ
- Tìm kiếm trong phạm vi hội thoại (chỉ mục trigram của PostgreSQL) và phân trang lịch sử bằng keyset

**Danh bạ & nhóm**

- Đăng ký và tra cứu theo số điện thoại E.164; danh bạ có tên gợi nhớ
- Vai trò quản trị nhóm, đề cập có cấu trúc và `@all`, liên kết mời đã băm kèm duyệt yêu cầu tham gia
- Bình chọn nhóm, nhắc hẹn dùng chung, nhãn riêng theo người dùng và kho lưu trữ media/tệp/liên kết theo thành viên

**Bot**

- Lệnh gạch chéo của bot có sẵn `helper_bot` / `dice_bot` cùng bot bên ngoài do chủ bot quản lý với token dùng một lần, bộ lệnh, gửi tin qua polling hoặc webhook có ký và Bot API — [tài liệu](docs/architecture/botfather-external-bots.md)
- Quản trị bot chỉ dành cho ADMIN trên bảng điều khiển và `/api/v1/admin/bots`: tình trạng gửi tin thực tế, khóa bot, thu hồi khóa, xác thực lại step-up và nhật ký kiểm toán

**Media**

- Ảnh, tệp và tin nhắn thoại (giới hạn 25 MB) với ảnh giữ chỗ BlurHash
- Nén phía client và xóa siêu dữ liệu GPS; tải xuống có xác thực qua HTTP Range

**Cuộc gọi**

- Gọi thoại và gọi video 1-1 bằng WebRTC, báo hiệu qua STOMP, nhật ký cuộc gọi đã bản địa hóa, mời gọi qua FCM
- Mã hóa đầu cuối cho cuộc gọi (Call E2EE v1): khóa P-256 tạm thời theo cuộc gọi, AES-256-GCM trên từng khung media, mã xác minh SAS; Web 1-1, nhóm Web/WebView và Android 1-1 (FrameCryptor) — [tài liệu](docs/architecture/calls.md#call-e2ee-v1)

**Bảng tin Social, ghi chú 24h, video ngắn & chuỗi ngày**

- Chuỗi ngày trò chuyện cho chat 1-1 và chuỗi điểm danh hằng ngày, kèm push nhắc nhở có chọn tham gia — [tài liệu](docs/architecture/streaks.md)
- Bảng tin công khai dạng văn bản thuần với bài viết, ảnh, video ngắn, bình luận và cảm xúc — [tài liệu](docs/architecture/public-feed.md)
- Ghi chú 24 giờ cho Bạn bè hoặc Mọi người trong Hộp thư và Social, có trả lời qua chat riêng — [tài liệu](docs/architecture/notes.md)

**Web Messenger, Desktop & Admin Console**

- Web Social & Messenger (`site/social/`) đồng bộ trực tiếp với Android qua REST + STOMP 1.2 (kèm fallback polling)
- Ứng dụng máy tính Electron 45 (`desktop/`) cho macOS, Windows và Linux với preload cô lập, allowlist origin nghiêm ngặt và Google OAuth qua loopback — [tài liệu](desktop/README.md)
- Bảng điều khiển quản trị (`admin-web/`, triển khai tại `/admin/`) cho kiểm duyệt người dùng, cảnh báo, xử lý báo cáo bảng tin, quản trị bot, bộ lọc từ khóa, nhật ký audit, vận hành và cờ tính năng Social

**Bảo mật & riêng tư**

- Access token JWT + refresh token xoay vòng có phát hiện dùng lại; BCrypt (cost 10; hash cost 12 cũ tự nâng cấp khi đăng nhập thành công)
- Khôi phục bằng OTP qua email và tự xóa tài khoản, trong ứng dụng lẫn trên web
- E2EE tùy chọn theo hội thoại cho chat 1-1 (X25519 + AES-256-GCM; bản xem trước v1, có cổng rollout)
- Cuộc gọi trong hội thoại đã bật E2EE bắt buộc bắt tay Call E2EE v1 ở phía máy chủ; cuộc gọi thường tự động nâng cấp khi hai đầu hỗ trợ và hiển thị mã xác minh để đối chiếu

**AI (cần sự đồng ý)**

- Tóm tắt bắt kịp hội thoại: engine trích xuất sẵn có cùng các tầng model tương thích OpenAI hoặc model nội bộ tùy chọn — [tài liệu](docs/architecture/ai-summary.md)
- "Hỏi đoạn chat này": RAG trên hội thoại với truy xuất lai, trích dẫn được kiểm chứng và phương án từ vựng ngoại tuyến — [tài liệu](docs/architecture/rag.md)
- Dịch tin nhắn có ngữ cảnh RAG, bảng thuật ngữ, cache và kiểm tra đồng ý — [tài liệu](docs/architecture/ai-translation.md)

**Ngoại tuyến & đồng bộ**

- Room là nguồn render duy nhất; WorkManager xả hộp thư chờ; delta sync v2 đàm phán con trỏ thay đổi theo hội thoại
- STOMP là kênh realtime mặc định; cầu nối Firebase RTDB cho trạng thái tạm thời tồn tại nhưng mặc định tắt

**Nền tảng**

- Hỗ trợ **6 ngôn ngữ** (`vi`, `en`, `ja`, `ko`, `zh`, `es`) xuyên suốt Android, Web, Desktop, Admin Console, email và thông báo kiểm duyệt; giao diện Material 3 / Tonal Plum sáng & tối
- Java 21 xuyên suốt cả client Android lẫn server

## Kiến trúc

```mermaid
flowchart LR
    subgraph Clients["Ứng dụng Client"]
        AND["android/ · Java 21<br/>Room v24 · Retrofit · STOMP"]
        WEB["site/social/ · Web SPA<br/>Messenger · Feed · Notes · Shorts"]
        DSK["desktop/ · Electron 45<br/>Loopback OAuth · Preload cô lập"]
        ADM["admin-web/ · React 18 + Vite<br/>Kiểm duyệt · Cảnh báo · Audit"]
    end

    subgraph Server["server/ — Spring Boot 4 modular monolith"]
        API["REST /api/v1<br/>JWT bearer + giới hạn tần suất"]
        WSX["STOMP /ws<br/>xác thực CONNECT · phân quyền kênh"]
        SVC["Services: auth · message · conversation · e2ee<br/>call · summary · rag · feed · notes · admin · …"]
        BRK["SimpleBroker<br/>sự kiện phát AFTER_COMMIT"]
        API --> SVC
        WSX --> SVC
        SVC --> BRK
    end

    DB[("PostgreSQL 16<br/>Flyway V1-V108 (V21/V23 dự phòng)")]
    STORE["Lưu trữ tệp<br/>volume nội bộ, tương thích S3 hoặc Azure Blob"]
    FCM[["Firebase (tùy chọn)<br/>FCM push · cầu RTDB tạm thời"]]
    LLM[["Nhà cung cấp AI (tùy chọn)<br/>tương thích OpenAI hoặc model nội bộ"]]

    AND -- "HTTPS / WSS" --> API
    AND -- "WSS" --> WSX
    WEB -- "HTTPS / WSS" --> API
    WEB -- "WSS" --> WSX
    DSK -. "hiển thị" .-> WEB
    ADM -- "HTTPS" --> API
    SVC --> DB
    SVC --> STORE
    BRK -. "MESSAGE_* · RECEIPTS · TYPING · PRESENCE" .-> WSX
    SVC -.-> FCM
    SVC -.-> LLM
```

Hai kênh truyền, một điểm kiểm soát: REST `/api/v1` cho request/response và
STOMP `/ws` cho đẩy realtime đều đi qua cùng các service. Máy chủ commit trước
khi phát sóng, nên một frame nhận được luôn mô tả một bản ghi đã commit. Chi
tiết: [docs/architecture/system-design.md](docs/architecture/system-design.md)
· [architecture.md](docs/architecture/architecture.md)
· [api-contract.md](docs/architecture/api-contract.md) ·
[websocket-protocol.md](docs/architecture/websocket-protocol.md) ·
[social-api.md](docs/architecture/social-api.md).

### Sơ đồ Thiết kế Hệ thống & Kiến trúc

Bộ tài liệu trực quan đầy đủ gồm SVG vector và lưu đồ Mermaid v11 tương tác: [docs/architecture/system-design.md](docs/architecture/system-design.md).

| 1. Kiến trúc hệ thống tổng thể | 2. Luồng nhắn tin & đồng bộ Realtime |
| :---: | :---: |
| [![Kiến trúc hệ thống](docs/media/diagrams/01-system-architecture.png)](docs/architecture/system-design.md#1-end-to-end-system-architecture) | [![Luồng nhắn tin Realtime](docs/media/diagrams/02-realtime-messaging-flow.png)](docs/architecture/system-design.md#2-realtime-messaging-sync--notification-flow) |

| 3. Bảo mật E2EE & Call E2EE v1 | 4. Pipeline AI Summary, RAG & Dịch |
| :---: | :---: |
| [![Kiến trúc E2EE và Call E2EE v1](docs/media/diagrams/03-e2ee-calls-architecture.png)](docs/architecture/system-design.md#3-e2ee-messaging--call-e2ee-v1-architecture) | [![Pipeline AI RAG](docs/media/diagrams/04-ai-rag-pipeline.png)](docs/architecture/system-design.md#4-ai-summary-rag-ask-this-chat--translation-pipeline) |

| 5. CI/CD, GHCR & Hạ tầng Cloud | 6. Lược đồ CSDL PostgreSQL (ER) |
| :---: | :---: |
| [![CI/CD và Cloud Topology](docs/media/diagrams/05-cicd-cloud-topology.png)](docs/architecture/system-design.md#5-cicd-github-packages--cloud-production-topology) | [![Sơ đồ ER PostgreSQL](docs/media/diagrams/06-er-core-schema.png)](docs/architecture/system-design.md#6-core-postgresql-schema-er-diagram) |

## Công nghệ

Các phiên bản dưới đây được đối chiếu từ `server/pom.xml`,
`android/gradle/libs.versions.toml`, `android/app/build.gradle`,
`desktop/package.json` / `desktop/package-lock.json`,
`admin-web/package.json` / `admin-web/package-lock.json` và
`server/src/main/resources/db/migration/`.

| Tầng | Công nghệ |
|---|---|
| **Server (`server/`)** | Java 21, Spring Boot 4.0.11 (Spring Framework 7.0.12, Web MVC, WebSocket/STOMP, Spring Security 7.0.10, Data JPA, Actuator), PostgreSQL 16, Flyway 11.14.1 (`V1-V108`, V21/V23 dự phòng), jjwt 0.13.0, BCrypt 10, bucket4j 8.10.1, libphonenumber 9.0.45, Maven 3.9+, Testcontainers 1.21.4 |
| **Android (`android/`)** | Java 21, Material 3 1.14.0, XML Views + ViewBinding, Hilt 2.61, Room 2.8.5 (schema v24), Retrofit 3.0.0 + OkHttp 5.5.1 + Moshi 1.15.2, RxJava 3.1.12, WorkManager 2.12.0, Tink 1.24.0, stream-webrtc 1.3.10, Glide 5.0.10, Media3 1.11.1, Gradle 9.9.4 / AGP 9.5.3 |
| **Web & Social (`site/`)** | HTML/CSS/JS tĩnh không phụ thuộc bên ngoài + SPA ES module (`site/social/`) dùng STOMP 1.2 + polling fallback, triển khai trên Vercel (`nexachat.io.vn`) |
| **Desktop (`desktop/`)** | Electron 45.7.0, `electron-builder` 26.18.0, preload cô lập ngữ cảnh, allowlist origin/quyền nghiêm ngặt, Google OAuth loopback (`macOS` `.dmg`/`.zip`, `Windows` `.exe`, `Linux` `.AppImage`) |
| **Admin Console (`admin-web/`)** | React 18.3, TypeScript 5.9, Vite 7.3.8, React Router 7.18, ESLint 9, Vitest 5.1.2, Playwright 1.66 (bundle build sẵn phục vụ tại `nexachat.io.vn/admin/`) |

## Bắt đầu nhanh

### Yêu cầu

| Công cụ | Yêu cầu |
|---|---|
| JDK | 21 (`server/pom.xml`, `android/app/build.gradle`) |
| Maven | 3.9+ (`mvn` hệ thống; không có `server/mvnw`) |
| Docker | bản gần đây, cho PostgreSQL 16 và image ứng dụng |
| Android SDK | compileSdk 37, targetSdk 36, minSdk 26 |
| Node.js | ^22.22.2 / ^24.15.0 / >=26 (cho `desktop/`, `admin-web/`, `tools/site-tests`, `tools/firebase-rules`) |

### Server

```bash
cp .env.example .env          # đặt DATABASE_PASSWORD và JWT_SECRET
docker compose up -d db app   # lần đầu sẽ build image server
curl http://localhost:8080/actuator/health   # -> {"status":"UP"}
```

Compose đọc mọi cấu hình từ `.env`; các khóa bắt buộc là `DATABASE_URL`,
`DATABASE_USER`, `DATABASE_PASSWORD` và `JWT_SECRET`. Mọi biến tùy chọn (mail,
FCM, Firebase, storage, nhà cung cấp AI, retention job) được liệt kê theo tên
trong [`.env.example`](.env.example) và giải thích trong
[docs/operations/operations.md](docs/operations/operations.md).

Dữ liệu demo tùy chọn (chạy lại được; tài khoản demo dùng `password123`):

```bash
docker compose exec -T db psql -U nexachat -d nexachat < demo/seed.sql
```

Khi phát triển, chạy database trong Compose và ứng dụng trên máy host:

```bash
docker compose up -d db          # PostgreSQL trên localhost:5433
cd server && mvn spring-boot:run # Flyway migrate ở lần khởi động đầu
```

### Android, Desktop & Admin Console

1. **Android:** Tạo `android/local.properties` (đã gitignore) với đường dẫn SDK và host API (`API_BASE_URL=http://10.0.2.2:8080` cho emulator, hoặc IP LAN cho thiết bị thật), rồi build:

   ```bash
   cd android
   ./gradlew assembleDebug
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```

2. **Desktop (Electron):**

   ```bash
   cd desktop && npm ci && npm start
   ```

3. **Admin Console:**

   ```bash
   cd admin-web && npm ci && npm run dev
   ```

APK có chữ ký dựng sẵn và bộ cài Desktop: [nexachat.io.vn/download.html](https://nexachat.io.vn/download.html)
hoặc [GitHub Releases](https://github.com/JasonTM17/Nexachat_AppJ/releases).

## Kiểm thử và cổng chất lượng

```bash
cd server && mvn verify                          # unit + integration test trên PostgreSQL thật (*IT)
cd android && ./gradlew testDirectDebugUnitTest testPlayDebugUnitTest lintDirectDebug lintPlayDebug assembleDebug
python tools/checks/check-markdown-links.py      # liên kết tương đối trong tài liệu
python tools/checks/check-api-contract.py        # route controller đối chiếu api-contract.md
python tools/checks/check-android-strings.py     # tương thích tài nguyên Vi/En
python tools/checks/check-android-a11y.py        # quét trợ năng layout Android
python site/check.py                             # kiểm tra site tĩnh & CSP
cd tools/site-tests && npm test                  # unit test JS của site & Social
cd desktop && npm test                           # unit test bảo mật Electron & OAuth
cd tools/firebase-rules && npm test              # hợp đồng rules RTDB (emulator nội bộ)
cd admin-web && npm run lint && npm run typecheck && npm test && npm run build && npm run e2e
```

Integration test (`*IT`) cần PostgreSQL thật — cục bộ là database Compose trên
`localhost:5433`, hoặc qua `IT_DB_URL`/`IT_DB_USER`/`IT_DB_PASSWORD`; xem
[docs/quality/testing.md](docs/quality/testing.md). CI (`.github/workflows/ci.yml`)
chạy toàn bộ bộ test server, Android, repo-hygiene, site, Firebase rules,
admin-web, desktop và quét secret trên mọi PR và push lên `main`/`develop`;
bản `main` xanh cũng publish đầy đủ 3 container image (`nexachat-server`,
`nexachat-web`, `nexachat-admin`) lên `ghcr.io`.

### Container Images (GitHub Packages)

| Package | Image | Mục đích |
|---|---|---|
| `nexachat-server` | `ghcr.io/jasontm17/nexachat_appj/nexachat-server:latest` | Máy chủ API & STOMP Spring Boot 4 / Java 21 (`server/Dockerfile`) |
| `nexachat-web` | `ghcr.io/jasontm17/nexachat_appj/nexachat-web:latest` | Site tĩnh, Web Social/Messenger SPA và bundle `/admin/` (`deploy/docker/web.Dockerfile`) |
| `nexachat-admin` | `ghcr.io/jasontm17/nexachat_appj/nexachat-admin:latest` | Trang quản trị Staff Admin Console độc lập (`deploy/docker/admin.Dockerfile`) |

## Phát hành

Push tag `v*` trên `main` sẽ chạy `Android APK Release`
(`.github/workflows/android-release.yml`) và `Desktop Release`
(`.github/workflows/desktop-release.yml`), tạo APK/AAB có chữ ký được đối chiếu
với [`site/.well-known/assetlinks.json`](site/.well-known/assetlinks.json) cùng
bộ cài macOS, Windows, Linux và mã băm `.sha256`. Xem quy trình tại
[docs/release/release-checklist.md](docs/release/release-checklist.md).

## Cấu trúc kho mã

```text
server/    Spring Boot modular monolith (REST /api/v1 + STOMP /ws)
  src/main/java/com/nexachat/{auth,user,contact,conversation,message,attachment,
    retention,presence,call,summary,notification,rag,reminder,poll,label,invite,
    archive,observability,ops,recovery,google,mail,firebase,e2ee,ws,admin,common,config}/
  src/main/resources/db/migration/   Flyway V1-V108 (V21/V23 dự phòng)
android/   ứng dụng Java 21 (XML Views, Fragments, ViewBinding, RxJava 3)
  app/src/main/java/com/nexachat/
    core/      auth · common · crypto · database (Room) · media · network · realtime · storage · ui
    data/      repositories (ghi xuyên qua Room, outbox, resync)
    di/        các module Hilt
    call/      lõi cuộc gọi, media engine, service, UI
    summary/   repository + ViewModel tóm tắt AI
    feature/   auth · chat · contacts · group · inbox · archive · ask · invite · label · poll
               · reminder · groupboard · media · profile · splash · summary · encryption · ui
  gradle/libs.versions.toml          catalog phiên bản phụ thuộc
site/      site tĩnh & Web Social/Messenger SPA (Vercel: trang chủ, tải app, social, admin, assetlinks)
desktop/   ứng dụng Electron 45 đa nền tảng (loopback Google OAuth, preload cô lập)
admin-web/ mã nguồn Admin Console React + TypeScript (build xuất vào site/admin/)
deploy/    Dockerfile & cấu hình Nginx cho image web/admin trên GHCR (deploy/docker/)
docs/      tài liệu nhóm theo đối tượng đọc — mục lục: docs/README.md
demo/      seed.sql + script khởi động LAN
tools/     checks/ release/ ops/ backup/ e2e/ gif/ firebase-rules/ site-tests/ rag-eval/ …
.github/   workflows/ci.yml, android-release.yml, desktop-release.yml, keep-warm.yml, publish-release.yml
```

## Tài liệu

[docs/README.md](docs/README.md) tổng hợp toàn bộ tài liệu theo đối tượng đọc.
Các điểm vào chính:
[kiến trúc](docs/architecture/architecture.md) ·
[hợp đồng API](docs/architecture/api-contract.md) ·
[giao thức WebSocket](docs/architecture/websocket-protocol.md) ·
[Social API](docs/architecture/social-api.md) ·
[E2EE](docs/architecture/e2ee.md) ·
[cuộc gọi](docs/architecture/calls.md) ·
[tóm tắt AI](docs/architecture/ai-summary.md) ·
[RAG](docs/architecture/rag.md) ·
[dịch AI](docs/architecture/ai-translation.md) ·
[vận hành](docs/operations/operations.md) ·
[bảo mật](docs/quality/security.md) ·
[giới hạn đã biết](docs/quality/known-limitations.md) ·
[ghi chú thiết kế](docs/design/design-notes.md) ·
[CHANGELOG](CHANGELOG.md).

## Bảo mật & Đóng góp

- Phiên bản được hỗ trợ và kênh báo lỗi bảo mật: [SECURITY.md](SECURITY.md).
- Thiết lập, kiểm thử, quy tắc nhánh và PR: [CONTRIBUTING.md](CONTRIBUTING.md).
  Không bao giờ commit secret, keystore, `.env*` hoặc `local.properties`.

## Giấy phép

[MIT](LICENSE).

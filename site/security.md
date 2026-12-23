# Tổng quan bảo mật và báo cáo lỗ hổng / Security Overview and Vulnerability Disclosure

Cập nhật lần cuối / Last updated: 2026-12-17
URL chính tắc / Canonical URL: <https://nexachat.io.vn/security.md>

Tài liệu này tóm tắt các biện pháp bảo mật hiện được ghi nhận cho NexaChat và quy trình báo cáo lỗ hổng riêng tư. / This document summarizes the security controls recorded for NexaChat and the private vulnerability-disclosure route.

## Tiếng Việt

### 1. Phạm vi và tài liệu liên quan

- Tài liệu này cung cấp tổng quan công khai về bảo mật của ứng dụng và trang web NexaChat, cùng cách báo cáo lỗ hổng. Đây không phải là chứng nhận, báo cáo kiểm toán độc lập hay tuyên bố tuân thủ bất kỳ tiêu chuẩn nào; không có hệ thống nào an toàn tuyệt đối.
- Chính sách báo cáo lỗ hổng đầy đủ nằm trong [SECURITY.md trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md). Liên hệ dạng máy đọc được theo RFC 9116 nằm trong [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) (bản sao tại [security.txt](https://nexachat.io.vn/security.txt)).
- Chính sách truy cập AI đối với tác nhân tự động, trình thu thập và trợ lý lập trình nằm tại [ai-policy.md](https://nexachat.io.vn/ai-policy.md). Thông tin về dữ liệu và quyền riêng tư nằm trong [Chính sách quyền riêng tư](https://nexachat.io.vn/privacy.html).

### 2. Phiên bản được hỗ trợ

- Chỉ bản phát hành mới nhất nhận được bản vá bảo mật; các bản phát hành trước đó không còn được hỗ trợ.

| Phiên bản | Hỗ trợ |
|---|---|
| [Bản phát hành mới nhất](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest) | Có hỗ trợ |
| Các bản phát hành trước | Không hỗ trợ; hãy nâng cấp lên bản mới nhất |

- Xem [GitHub Releases](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest) để biết bản phát hành hiện tại. Hãy nâng cấp lên bản mới nhất trước khi báo cáo nếu sự cố có thể đã được khắc phục.

### 3. Báo cáo lỗ hổng

- Báo cáo riêng tư qua GitHub Security Advisories: [mở báo cáo riêng tư](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new). Không mở issue hoặc thảo luận công khai cho đến khi đã phối hợp công bố với người duy trì.
- Vui lòng bao gồm:
  - Bản phát hành hoặc commit bị ảnh hưởng và thành phần liên quan (ví dụ máy chủ, ứng dụng Android, web hoặc trang web).
  - Mô tả ngắn gọn tác động bảo mật và các điều kiện cần để kích hoạt.
  - Các bước tái hiện và bằng chứng khái niệm tối thiểu (PoC) nếu có.
  - Cấu hình và nhật ký đã làm sạch (sanitized logs), không chứa thông tin xác thực, token, khóa hoặc dữ liệu cá nhân.
- Không bao giờ đính kèm mật khẩu, access token, khóa ký, khóa API hoặc nội dung thật của người dùng. Chỉ dùng tài khoản thử nghiệm của riêng bạn và dữ liệu tổng hợp khi có thể.
- Nếu không chắc một tệp hoặc nhật ký có chứa dữ liệu nhạy cảm, hãy mô tả nó thay vì đính kèm; không gửi thông tin xác thực hoặc dữ liệu người dùng thật qua kênh công khai.

### 4. Kỳ vọng phản hồi

- Người duy trì dự án dự định xem xét các báo cáo riêng tư, xác nhận khi có thể, hỏi thêm thông tin nếu cần và chia sẻ thông tin cập nhật về khắc phục hoặc công bố khi phù hợp.
- Thời gian phản hồi phụ thuộc vào báo cáo và khả năng của người duy trì; không có SLA, thời hạn xác nhận, thời hạn khắc phục hay ngày công bố nào được cam kết.
- Không có chương trình bug bounty hoặc khoản thanh toán nào được cung cấp hay hứa hẹn.

### 5. Nghiên cứu thiện chí

- Khi nghiên cứu và báo cáo, vui lòng tuân thủ các quy tắc sau. Các quy tắc này mô tả hành vi mong đợi và không tạo ra quyền truy cập, sự cho phép hay miễn trừ pháp lý nào ngoài chính sách này.
- Không truy cập, sửa đổi, tiết lộ hoặc đưa ra ngoài tài khoản, dữ liệu, tin nhắn hay nội dung của người dùng khác. Chỉ kiểm tra tài khoản và dữ liệu do bạn sở hữu hoặc được phép rõ ràng.
- Không thực hiện tấn công từ chối dịch vụ (DoS), kiểm thử tải, gây quá tải, spam, lừa đảo xã hội (social engineering) hoặc thao túng người dùng.
- Không công bố công khai chi tiết lỗ hổng trước khi phối hợp với người duy trì.
- Dừng lại và báo cáo ngay nếu bạn gặp dữ liệu người dùng; không sao chép, lưu trữ, chia sẻ hoặc sử dụng dữ liệu đó, và hãy báo cáo qua kênh riêng tư.
- Không vượt qua biện pháp kiểm soát truy cập, không dùng thông tin xác thực của người khác và không tương tác với tài khoản thật khi chưa được phép. Tôn trọng giới hạn tần suất và các biện pháp bảo vệ tại edge.
- Chính sách truy cập AI tại [ai-policy.md](https://nexachat.io.vn/ai-policy.md) vẫn áp dụng; hãy liên hệ trước nếu bạn cần truy cập tự động hợp lệ.

### 6. Các biện pháp kiểm soát hiện tại

Phần này tóm tắt các biện pháp kiểm soát được ghi nhận trong tài liệu dự án. Đây không phải danh sách đầy đủ, không phải chứng nhận bảo mật và không đảm bảo rằng mọi lỗ hổng hoặc truy cập trái phép sẽ bị ngăn chặn.

#### Trang web và edge

- Trang web sử dụng HTTPS với HSTS (`Strict-Transport-Security: max-age=63072000; includeSubDomains; preload`).
- Các trang công khai gửi Content-Security-Policy (CSP) nghiêm ngặt: chính sách mặc định dùng `default-src 'none'`, các trang Social/Admin dùng chính sách riêng chặt chẽ hơn, và mọi trang đều có `frame-ancestors 'none'`; cùng với đó là `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer` và `X-Frame-Options: DENY`.
- Tầng edge dùng Vercel Firewall AI Bots managed ruleset (hành động `deny`) và quy tắc deny tùy chỉnh theo user-agent cho tác nhân, trợ lý lập trình và trình thu thập AI; xem chi tiết, danh sách và giới hạn tại [ai-policy.md](https://nexachat.io.vn/ai-policy.md).
- Tầng edge từ chối các đường dẫn quét/thăm dò lỗ hổng phổ biến và áp dụng giới hạn tần suất cho các endpoint xác thực/phiên. Các quy tắc này không đảm bảo chặn mọi công cụ quét hoặc mọi truy cập tự động.

#### Máy chủ, xác thực và phiên

- Mật khẩu được băm bằng BCrypt cost 10; hash cost 12 cũ vẫn xác thực bình thường và được tự động băm lại cost 10 sau lần đăng nhập thành công kế tiếp. Đăng nhập dùng access token ngắn hạn 15 phút và refresh token dạng opaque được luân chuyển một lần; máy chủ lưu hash SHA-256 của refresh token, phát hiện tái sử dụng và thu hồi phiên khi đăng xuất, đổi mật khẩu hoặc đăng xuất khỏi mọi thiết bị.
- Máy chủ kiểm tra quyền thành viên cuộc trò chuyện cho REST và STOMP, kiểm tra quyền sở hữu đối với tệp đính kèm và thao tác tài khoản, đồng thời giới hạn tần suất theo IP, số điện thoại và người dùng cho đăng nhập, đăng ký, làm mới token, khôi phục tài khoản và các thao tác nhạy cảm.
- Báo cáo lỗ hổng được thực hiện riêng tư qua GitHub Security Advisories thay vì issue công khai.

#### E2EE và tính năng AI

- E2EE là bản xem trước tùy chọn cho trò chuyện trực tiếp (1-1); tính năng này không được bật theo mặc định, không được đảm bảo và không bao gồm media hay bình chọn. Nội dung không được E2EE bảo vệ dựa vào TLS khi truyền và kiểm soát truy cập phía máy chủ.
- Tóm tắt hội thoại, Ask và dịch tin nhắn là các tính năng AI tùy chọn; mặc định xử lý trên máy chủ NexaChat và không gửi dữ liệu tới dịch vụ AI bên ngoài. Sự đồng ý (opt-in) được ghi nhận theo từng người dùng: ứng dụng chỉ gọi mô hình AI bên ngoài khi người yêu cầu đồng ý và nhà vận hành đã cấu hình khóa API.
- Người dùng có thể từ chối xử lý AI cho toàn bộ tài khoản hoặc đặt lựa chọn từ chối AI (opt-out) theo từng cuộc trò chuyện. Tin nhắn của người đã từ chối AI trong cuộc trò chuyện đó không được dịch, không được đưa vào ngữ cảnh tóm tắt/dịch và không được dùng cho chỉ mục nhúng nền.
- Khi gửi tới dịch vụ AI bên ngoài, ngữ cảnh xung quanh được làm sạch: tên người dùng được thay bằng định danh ẩn danh, còn số điện thoại, email, URL và mã số bị loại bỏ; tin nhắn được yêu cầu dịch được gửi nguyên văn.

### 7. Liên hệ và tài liệu liên quan

- Báo cáo bảo mật: [GitHub Security Advisories riêng tư](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new). Không dùng issue công khai cho chi tiết lỗ hổng hoặc thông tin nhạy cảm.
- Thông tin liên hệ RFC 9116: [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) (bản sao [security.txt](https://nexachat.io.vn/security.txt)); chính sách báo cáo gốc: [SECURITY.md trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md); danh sách advisory: [GitHub Security Advisories](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories).
- Tài liệu liên quan: [Chính sách truy cập AI](https://nexachat.io.vn/ai-policy.md), [Chính sách quyền riêng tư](https://nexachat.io.vn/privacy.html).

## English

### 1. Scope and related documents

- This document provides a public overview of NexaChat application and website security and explains how to report vulnerabilities. It is not a certification, independent audit report, or statement of compliance with any standard; no system is completely secure.
- The full vulnerability-disclosure policy is in [SECURITY.md on GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md). The machine-readable RFC 9116 contact is [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) (mirror: [security.txt](https://nexachat.io.vn/security.txt)).
- The AI access policy for automated agents, crawlers, and coding assistants is at [ai-policy.md](https://nexachat.io.vn/ai-policy.md). Data-handling information is in the [Privacy Policy](https://nexachat.io.vn/privacy.html).

### 2. Supported versions

- Only the latest release receives security fixes; earlier releases are unsupported.

| Version | Support |
|---|---|
| [Latest release](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest) | Supported |
| Earlier releases | Unsupported; upgrade to the latest release |

- See [GitHub Releases](https://github.com/JasonTM17/Nexachat_AppJ/releases/latest) for the current release. Upgrade to the latest release before reporting if the issue may already be fixed.

### 3. Reporting a vulnerability

- Report privately through GitHub Security Advisories: [open a private report](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new). Do not open a public issue or discussion before coordinating disclosure with the maintainers.
- Please include:
  - The affected release or commit and the component involved (for example, server, Android app, web client, or website).
  - A concise description of the security impact and the conditions needed to trigger it.
  - Reproduction steps and a minimal proof of concept (PoC), when available.
  - Relevant configuration and sanitized logs with credentials, tokens, keys, and personal data removed.
- Never attach passwords, access tokens, signing keys, API keys, or real user content. Use only your own test accounts and synthetic data where possible.
- If you are unsure whether a file or log contains sensitive data, describe it rather than attaching it; do not send credentials or real user data through a public channel.

### 4. Response expectations

- Maintainers intend to review private reports, acknowledge them when possible, ask for clarification if needed, and share remediation or disclosure updates as appropriate.
- Response time depends on the report and maintainer availability; no SLA, acknowledgement date, remediation deadline, or disclosure date is promised.
- No bug bounty or payment is offered or promised.

### 5. Good-faith research

- When researching and reporting, please follow these rules. They describe expected conduct and do not create any access right, permission, or legal exemption beyond this policy.
- Do not access, modify, disclose, or exfiltrate other users' accounts, data, messages, or content. Test only accounts and data that you own or are explicitly authorized to use.
- Do not conduct denial-of-service (DoS) attacks, load testing, stress testing, spam, social engineering, or user manipulation.
- Do not publicly disclose vulnerability details before coordinating with the maintainers.
- Stop and report immediately if you encounter user data; do not copy, store, share, or use that data, and report the exposure through the private channel.
- Do not bypass access controls, use another person's credentials, or interact with real accounts without permission. Respect rate limits and edge protections.
- The AI access policy at [ai-policy.md](https://nexachat.io.vn/ai-policy.md) still applies; contact us first if you need legitimate automated access.

### 6. Current controls

This section summarizes controls recorded in the project documentation. It is not an exhaustive list, a security certification, or a guarantee that every vulnerability or unauthorized access will be prevented.

#### Website and edge

- The website uses HTTPS with HSTS (`Strict-Transport-Security: max-age=63072000; includeSubDomains; preload`).
- Public pages send a strict Content-Security-Policy (CSP): the default policy uses `default-src 'none'` and Social/Admin pages use their own tighter policies, all with `frame-ancestors 'none'`; responses also carry `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, and `X-Frame-Options: DENY`.
- At the Vercel edge, the Vercel Firewall AI Bots managed ruleset (action `deny`) and a custom user-agent deny rule for AI agents, coding assistants, and crawlers are in use; see [ai-policy.md](https://nexachat.io.vn/ai-policy.md) for details, names, and limits.
- The edge denies common vulnerability-scanner/probe paths and rate-limits credential/session endpoints. These rules do not guarantee blocking every scanner or every automated request.

#### Server, authentication, and sessions

- Passwords are hashed with BCrypt cost 10; legacy cost-12 hashes still verify and are transparently rehashed to cost 10 on the next successful sign-in. Sign-in uses 15-minute access tokens and opaque, single-use rotating refresh tokens; the server stores SHA-256 hashes of refresh tokens, detects reuse, and revokes sessions on sign-out, password change, or sign-out from all devices.
- The server checks conversation membership for REST and STOMP actions, checks ownership of attachments and account operations, and applies rate limits keyed by IP, phone number, and user to sign-in, registration, token refresh, account recovery, and sensitive actions.
- Vulnerability reports are handled privately through GitHub Security Advisories rather than public issues.

#### E2EE and AI features

- E2EE is an optional preview for direct (1:1) chats; it is not enabled by default, is not guaranteed, and does not cover media or polls. Content not covered by E2EE relies on TLS in transit and server-side access controls.
- Conversation summaries, Ask, and message translation are optional AI features; by default they run on the NexaChat server and send no data to external AI services. Per-user opt-in consent from the requesting user is required before the app calls an external AI model; the operator must also have configured API keys.
- Users can opt out of AI processing for their entire account or set a per-conversation AI opt-out. Messages from an opted-out sender in that conversation are never translated, are not included in summary or translation context, and are not used for the background embedding index.
- When data is sent to an external AI service, surrounding context is redacted: user names are replaced with anonymous tokens, and phone numbers, email addresses, URLs, and IDs are removed; a message you ask to translate is sent verbatim.

### 7. Contact and related documents

- Security reports: [private GitHub Security Advisories](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new). Do not use public issues for vulnerability details or sensitive information.
- RFC 9116 contact: [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) (mirror: [security.txt](https://nexachat.io.vn/security.txt)); source reporting policy: [SECURITY.md on GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md); advisory list: [GitHub Security Advisories](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories).
- Related documents: [AI access policy](https://nexachat.io.vn/ai-policy.md), [Privacy Policy](https://nexachat.io.vn/privacy.html).

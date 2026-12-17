# Chính sách truy cập AI và tác nhân tự động / AI and Automated-Agent Access Policy

Cập nhật lần cuối / Last updated: 2026-12-17
URL chính tắc / Canonical URL: <https://nexachat.io.vn/ai-policy.md>

Chính sách này áp dụng cho trang web công khai tại nexachat.io.vn. / This policy applies to the public website at nexachat.io.vn.

## Tiếng Việt

### Tóm tắt nhanh

- **Được phép:** người truy cập tương tác thủ công bằng trình duyệt thông thường, và các công cụ tìm kiếm thông thường lập chỉ mục theo [robots.txt](https://nexachat.io.vn/robots.txt).
- **Không được phép:** tác nhân AI, trợ lý, trình thu thập, trợ lý lập trình, trình duyệt tự động, khung thu thập/truy xuất và mọi hành vi truy cập, huấn luyện, RAG, duyệt hoặc thao tác tự động trên trang.
- **Chính sách:** không có sự đồng ý hay giấy phép; robots.txt, ai.txt và llms.txt vẫn có hiệu lực; llms.txt chỉ là thông báo, không có kho nội dung cho AI.
- **Thực thi:** Vercel Firewall AI Bots managed ruleset (`deny`) và quy tắc deny tùy chỉnh theo user-agent tại edge; client tự khai báo đúng user-agent khớp quy tắc AI nhận HTTP 403.
- **Giới hạn:** tệp chính sách là advisory; quy tắc user-agent không nhận diện được trình duyệt headless dùng user-agent thông thường hoặc proxy dân cư; không có tuyên bố chặn 100%.

### 1. Phạm vi và sự cho phép

- Các tác nhân AI, trợ lý AI, trình thu thập dữ liệu (crawler), trợ lý lập trình, trình duyệt tự động và khung thu thập/truy xuất dữ liệu (scraping/retrieval framework) **không được cho phép theo chính sách này** để truy cập, thu thập (scrape), lập chỉ mục, huấn luyện, truy xuất (RAG), duyệt hoặc thực hiện hành động trên nexachat.io.vn hoặc đối với bất kỳ nội dung, tệp và tài nguyên nào được phục vụ tại đây.
- Các hoạt động bị từ chối bao gồm việc dùng nội dung của trang để huấn luyện hoặc tinh chỉnh mô hình, xây dựng kho tri thức, truy xuất tăng cường (RAG), tóm tắt, trả lời, duyệt web tự động, điền biểu mẫu, gọi API hoặc thực hiện hành động thay mặt người dùng.
- Không có sự đồng ý, giấy phép hay quyền truy cập nào được cấp cho các hoạt động này.
  Chính sách áp dụng cho mọi tác nhân tự động, bất kể nhà cung cấp, sản phẩm hay tên user-agent; việc một tác nhân không được nêu tên không có nghĩa là được phép.
- Chính sách này không cấp quyền truy cập tự động và không phải là lời mời cấp phép nội dung, thỏa thuận chia sẻ dữ liệu hay cơ sở để xây dựng kho nội dung cho AI.
- Chính sách không có ngoại lệ riêng cho mục đích thương mại, học thuật hay cá nhân.
  Chính sách vẫn áp dụng khi yêu cầu được gửi qua proxy, mạng trung gian hoặc bên thứ ba; việc dùng các phương tiện đó không làm cho hoạt động trở nên được phép.

### 2. Tìm kiếm thông thường và các tệp chính sách

- Việc lập chỉ mục của các công cụ tìm kiếm thông thường vẫn được cho phép theo [robots.txt](https://nexachat.io.vn/robots.txt).
  Sự cho phép này không bao gồm truy cập AI, huấn luyện AI, đầu vào AI, duyệt web bằng trợ lý hay tác nhân tự động, kể cả các tính năng AI do công cụ tìm kiếm cung cấp.
- [robots.txt](https://nexachat.io.vn/robots.txt) đặt `Disallow: /` cho nhóm user-agent dành riêng cho trình thu thập, trợ lý, tác nhân AI, trợ lý lập trình và khung tự động.
  Nhóm `User-agent: *` dành cho trình thu thập thông thường và các trình khác cho phép truy cập chung nhưng chặn `/join/`, `/admin/` và `/api/`.
- [robots.txt](https://nexachat.io.vn/robots.txt) cũng công bố mã tùy chọn dùng chung `__usage_ai-training` với `Disallow: /` (phần mở rộng dạng nháp thể hiện lựa chọn không huấn luyện AI, không phải chỉ thị thu thập đối với tìm kiếm thông thường) và liệt kê các đường dẫn quét/thăm dò phổ biến bị từ chối tại edge.
- [ai.txt](https://nexachat.io.vn/ai.txt) là lựa chọn từ chối toàn trang dạng máy đọc được cho tác nhân AI, dùng `User-agent: *` và `Disallow: /`; đây không phải lời mời hay giấy phép truy cập.
- [llms.txt](https://nexachat.io.vn/llms.txt) là một thông báo chính sách, không phải lời mời, chỉ mục nội dung hay nguồn tiếp nhận để AI huấn luyện hoặc truy xuất.
  Không có kho nội dung công khai dành cho việc tiếp nhận AI (AI-ingestion corpus) trên trang này, và không có quyền truy xuất nào được cấp.
- [security.txt](https://nexachat.io.vn/security.txt) và [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) công bố kênh liên hệ bảo mật riêng tư theo RFC 9116; chúng dành cho báo cáo bảo mật, không phải quyền truy cập AI.
  Xem [security.md](https://nexachat.io.vn/security.md) để biết tổng quan bảo mật công khai.
- robots.txt, ai.txt và llms.txt vẫn có hiệu lực cùng với chính sách này.
  Tài liệu Markdown này giải thích chính sách và không nới lỏng hay thay thế các tệp đó.

### 3. Thực thi tại edge

- Vercel Firewall AI Bots managed ruleset đang được bật với hành động `deny` (từ chối).
  Ruleset này nhắm tới nhóm AI Crawlers và AI Assistants tại edge, trước khi tệp tĩnh hoặc route `/api/*` được phục vụ.
- Một quy tắc `deny` tùy chỉnh theo user-agent bổ sung cho các tác nhân, trợ lý lập trình và khung thu thập nằm ngoài ruleset được quản lý.
  Quy tắc đang hoạt động bao gồm Claude-Code, Claude-User, ChatGPT Agent, Cursor, Codex, Devin, Manus-User, Crawl4AI, FirecrawlAgent, GeminiCLI, DeepSeekBot, QwenBot, Kimi, Grok, Perplexity và các tác nhân, trợ lý lập trình, khung thu thập liên quan khác được quy tắc bao phủ.
- Các phản hồi của trang web mang `X-Robots-Tag: noai, noimageai` và `Content-Signal: search=yes, ai-train=no, ai-input=no`.
  Các tín hiệu này thể hiện tìm kiếm được phép nhưng huấn luyện AI và đầu vào AI thì không.
- Quy tắc user-agent và đường dẫn được thực thi tại edge: client tự khai báo trung thực user-agent khớp quy tắc AI nhận HTTP 403 và không được phục vụ nội dung của trang.
- Tầng edge cũng có thể từ chối các đường dẫn quét/thăm dò lỗ hổng phổ biến (HTTP 403) và áp dụng giới hạn tần suất cho các endpoint xác thực/phiên.
  Các kiểm soát này có thể thay đổi và không tạo thành danh sách đầy đủ các đường dẫn bị chặn.
- [robots.txt](https://nexachat.io.vn/robots.txt), [ai.txt](https://nexachat.io.vn/ai.txt), [llms.txt](https://nexachat.io.vn/llms.txt) và các tệp chính sách là thông báo tư vấn (advisory), không phải biện pháp kiểm soát truy cập; chúng phụ thuộc vào sự tuân thủ tự nguyện.

### 4. Giới hạn và tính minh bạch

- Quy tắc user-agent không thể phân biệt giữa một trình duyệt headless đang dùng user-agent trình duyệt thông thường và lưu lượng đi qua proxy dân cư, và không nhận diện chắc chắn mọi client tự động.
  Chúng tôi không tuyên bố chặn 100% và không bảo đảm rằng mọi yêu cầu AI hay tự động sẽ bị từ chối.
- Các tên user-agent và nhóm đường dẫn được nêu trong tài liệu này là ví dụ, không phải danh sách đầy đủ.
  Quy tắc thực tế có thể thay đổi; việc một tác nhân hoặc đường dẫn không được nêu tên không có nghĩa là được phép.
- Không có biện pháp nào được mô tả ở đây bảo đảm phát hiện hoặc ngăn chặn mọi hoạt động tự động.
  Chính sách này không cam kết hành động thực thi đối với bất kỳ yêu cầu hoặc tác nhân cụ thể nào, và việc không hành động trong một trường hợp không có nghĩa là trường hợp đó được phép.
- Chúng tôi có thể cập nhật chính sách, quy tắc tại edge hoặc danh sách user-agent; ngày ở đầu tài liệu xác định phiên bản hiện hành.
  Bản được phục vụ tại trang này là phiên bản chính sách hiện tại.

### 5. Báo cáo bảo mật

- Báo cáo lỗ hổng hoặc sự cố bảo mật qua GitHub Security Advisories riêng tư: [mở báo cáo riêng tư](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new).
  Không đăng chi tiết lỗ hổng trong issue hoặc thảo luận công khai trước khi phối hợp với người duy trì.
- Thông tin liên hệ dạng máy đọc được theo RFC 9116 nằm trong [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) và [security.txt](https://nexachat.io.vn/security.txt).
  Quy trình báo cáo đầy đủ có trong [SECURITY.md trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md); danh sách advisory được công bố tại [GitHub Security Advisories](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories).
- Không đính kèm mật khẩu, token, khóa hoặc nội dung người dùng thật vào báo cáo.
  Không công bố công khai chi tiết lỗ hổng trước khi phối hợp với người duy trì.

### 6. Truy cập tự động hợp lệ và liên hệ

- Chính sách này không cấp quyền truy cập tự động.
  Đối với câu hỏi về truy cập tự động hợp lệ, hãy liên hệ trước qua kênh được công bố trong [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) và [liên kết báo cáo riêng tư trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new).
- Việc gửi yêu cầu hoặc liên hệ không tự động cấp quyền truy cập; mọi truy cập tự động vẫn phải tuân theo chính sách này trừ khi người duy trì dự án đã đồng ý rõ ràng theo cách khác.
- Yêu cầu truy cập tự động nên mô tả mục đích, phạm vi URL, tần suất dự kiến và user-agent dự kiến; việc gửi yêu cầu không bảo đảm được chấp thuận.
- Vui lòng không dùng issue công khai cho báo cáo bảo mật hoặc thông tin nhạy cảm.
  Xem [security.md](https://nexachat.io.vn/security.md) và [SECURITY.md trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md).

### 7. Trách nhiệm của nhà cung cấp và người vận hành

- Nhà cung cấp và người vận hành tác nhân AI, trợ lý, trình thu thập hoặc khung thu thập cần bảo đảm sản phẩm của họ không truy cập hoặc xử lý nội dung của trang khi không được phép.
- Cấu hình tác nhân để tôn trọng robots.txt, ai.txt, llms.txt và các tín hiệu `X-Robots-Tag`/`Content-Signal`; không dùng kết nối mạng, tài khoản, proxy hoặc bên thứ ba để né các quy tắc này.
- Nếu sản phẩm của bạn cần truy cập tự động hợp lệ, hãy liên hệ trước theo mục 6 và không triển khai truy cập cho đến khi có sự đồng ý rõ ràng.

### Tài liệu liên quan

- [SECURITY.md trên GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md): chính sách báo cáo lỗ hổng đầy đủ.
- [security.md](https://nexachat.io.vn/security.md): tổng quan bảo mật công khai và quy trình báo cáo.
- [Chính sách quyền riêng tư](https://nexachat.io.vn/privacy.html): thông tin về dữ liệu và quyền riêng tư.
- [robots.txt](https://nexachat.io.vn/robots.txt), [ai.txt](https://nexachat.io.vn/ai.txt) và [llms.txt](https://nexachat.io.vn/llms.txt): các tệp chính sách máy đọc được.

## English

### At a glance

- **Allowed:** people browsing interactively with an ordinary browser, and conventional search engines indexing under [robots.txt](https://nexachat.io.vn/robots.txt).
- **Not allowed:** AI agents, assistants, crawlers, coding assistants, automated browsers, scraping/retrieval frameworks, and any automated access, training, RAG, browsing, or actions on the site.
- **Policy:** no consent or license; robots.txt, ai.txt and llms.txt remain in force; llms.txt is a notice, not a corpus.
- **Enforcement:** the Vercel Firewall AI Bots managed ruleset (`deny`) and a custom user-agent deny rule at the edge; clients that honestly identify with a matched AI user agent receive HTTP 403.
- **Limits:** policy files are advisory; user-agent rules cannot identify a headless browser using an ordinary browser UA or a residential proxy; no 100% blocking claim is made.

### 1. Scope and permission

- AI agents, AI assistants, crawlers, coding assistants, automated browsers, and scraping/retrieval frameworks are **not authorized under this policy** to access, scrape, index, train on, retrieve from (RAG), browse, or take actions on nexachat.io.vn or on any content, file, or resource served there.
- Prohibited uses include using site content to train or fine-tune models, build knowledge bases, perform retrieval-augmented generation, summarize, answer questions, browse automatically, fill in forms, call APIs, or take actions on a user's behalf.
- No consent or license is granted for these activities.
  The policy applies to every automated agent regardless of vendor, product, or user-agent name; an agent that is not named here is not thereby permitted.
- This policy grants no automated access and is not a content license, data-sharing agreement, or invitation to build an AI corpus from the site.
- The policy has no separate exception for commercial, academic, or personal use.
  It applies whether a request is made directly or through a proxy, intermediary network, or third party; using such means does not make the activity permitted.

### 2. Conventional search and policy files

- Conventional search-engine indexing remains allowed under [robots.txt](https://nexachat.io.vn/robots.txt).
  That allowance does not extend to AI access, AI training, AI input, assistant browsing, or automated-agent activity, including AI features offered by search engines.
- [robots.txt](https://nexachat.io.vn/robots.txt) sets `Disallow: /` for the group of AI crawlers, assistants, agents, coding assistants, and automated frameworks.
  The `User-agent: *` group for conventional crawlers and other clients allows general access but disallows `/join/`, `/admin/`, and `/api/`.
- [robots.txt](https://nexachat.io.vn/robots.txt) also publishes the shared `__usage_ai-training` preference token with `Disallow: /` (a draft extension expressing an AI-training preference, not a crawl directive for conventional search) and lists common scanner/probe paths denied at the edge.
- [ai.txt](https://nexachat.io.vn/ai.txt) is a machine-readable site-wide AI opt-out that uses `User-agent: *` and `Disallow: /`; it is not an invitation or license to access the site.
- [llms.txt](https://nexachat.io.vn/llms.txt) is a policy notice, not an invitation, content index, or ingestion target for AI training or retrieval.
  There is no public AI-ingestion corpus on this site, and no retrieval right is granted.
- [security.txt](https://nexachat.io.vn/security.txt) and [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) publish the private RFC 9116 security contact.
  They are for security reports, not AI access permission. See [security.md](https://nexachat.io.vn/security.md) for the public security overview.
- robots.txt, ai.txt and llms.txt remain in force alongside this policy.
  This Markdown document explains the policy and does not relax or replace those files.

### 3. Edge enforcement

- The Vercel Firewall AI Bots managed ruleset is enabled with action `deny`.
  It targets the AI Crawlers and AI Assistants categories at the edge, before static files or `/api/*` rewrites are served.
- A custom user-agent deny rule covers additional agents, coding assistants, and crawling frameworks outside the managed ruleset.
  The live rule includes Claude-Code, Claude-User, ChatGPT Agent, Cursor, Codex, Devin, Manus-User, Crawl4AI, FirecrawlAgent, GeminiCLI, DeepSeekBot, QwenBot, Kimi, Grok, Perplexity, and related agents, coding assistants, and crawling frameworks covered by the rule.
- Site responses carry `X-Robots-Tag: noai, noimageai` and `Content-Signal: search=yes, ai-train=no, ai-input=no`.
  These signals indicate that search is allowed while AI training and AI input are not.
- User-agent and path rules are enforced at the edge: a client that honestly identifies with a matched AI user agent receives HTTP 403 and is not served site content.
- The edge may also deny common vulnerability-scanner/probe paths (HTTP 403) and rate-limit credential/session endpoints.
  These controls may change and are not an exhaustive list of blocked paths.
- [robots.txt](https://nexachat.io.vn/robots.txt), [ai.txt](https://nexachat.io.vn/ai.txt), [llms.txt](https://nexachat.io.vn/llms.txt), and the policy files are advisory notices, not access controls; they depend on voluntary compliance.

### 4. Limits and transparency

- User-agent rules cannot distinguish between a headless browser using an ordinary browser UA (user agent) and traffic routed through a residential proxy, and they do not reliably identify every automated client.
  We make no claim of 100% blocking and do not guarantee that every AI or automated request will be denied.
- The user-agent names and path categories in this document are examples, not an exhaustive list.
  Actual rules may change; an agent or path not named here is not thereby permitted.
- No measure described here guarantees that every automated activity is detected or blocked.
  This policy does not promise enforcement action against any particular request or agent, and taking no action in one case does not make that case permitted.
- We may update this policy, the edge rules, or the matched user-agent lists; the date at the top identifies the current version.
  The copy served on this page is the current policy.

### 5. Security reports

- Report vulnerabilities or security incidents privately through GitHub Security Advisories: [open a private report](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new).
  Do not publish vulnerability details in a public issue or discussion before coordinating with the maintainers.
- The machine-readable RFC 9116 contact is published in [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) and [security.txt](https://nexachat.io.vn/security.txt).
  The full reporting process is in [SECURITY.md on GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md); published advisories are listed at [GitHub Security Advisories](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories).
- Do not attach passwords, tokens, keys, or real user content to a report.
  Do not publicly disclose vulnerability details before coordinating with the maintainers.

### 6. Legitimate automated access and contact

- This policy grants no automated access.
  For legitimate automated-access inquiries, contact us first through the channel published in [.well-known/security.txt](https://nexachat.io.vn/.well-known/security.txt) and the [GitHub private advisory link](https://github.com/JasonTM17/Nexachat_AppJ/security/advisories/new).
- Sending an inquiry or making contact does not by itself grant access; all automated access remains subject to this policy unless the project maintainer has explicitly agreed otherwise.
- Automated-access inquiries should describe the intended purpose, URL scope, expected frequency, and user agent; sending a request does not guarantee approval.
- Do not use public issues for security reports or sensitive information.
  See [security.md](https://nexachat.io.vn/security.md) and [SECURITY.md on GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md).

### 7. Responsibilities of providers and operators

- Providers and operators of AI agents, assistants, crawlers, or scraping frameworks must ensure that their products do not access or process site content without authorization.
- Configure agents to respect robots.txt, ai.txt, llms.txt, and the `X-Robots-Tag` and `Content-Signal` headers; do not use network connections, accounts, proxies, or third parties to evade these rules.
- If your product needs legitimate automated access, contact us first under section 6 and do not deploy access until you have explicit agreement.

### Related documents

- [SECURITY.md on GitHub](https://github.com/JasonTM17/Nexachat_AppJ/blob/main/SECURITY.md): the full vulnerability-disclosure policy.
- [security.md](https://nexachat.io.vn/security.md): the public security overview and reporting route.
- [Privacy Policy](https://nexachat.io.vn/privacy.html): data-handling and privacy information.
- [robots.txt](https://nexachat.io.vn/robots.txt), [ai.txt](https://nexachat.io.vn/ai.txt), and [llms.txt](https://nexachat.io.vn/llms.txt): the machine-readable policy files.

# Báo cáo phát hành NexaChat v1.2.49

Ngày: 2026-12-05 · Commit main phát hành: `903b7600` · Tag: `v1.2.49`

## 1. Tóm tắt

- Tích hợp các nhánh contributor sau khi kiểm chứng authorship, phạm vi diff, test và CI:
  - PR #449 `audit/group-minimum-integration-20261205` — merge rebase, giữ nguyên author.
  - PR #452 — cherry-pick riêng phần sản phẩm của nhánh `audit/draft-whitespace-20261205`, giữ author.
  - PR #453 — release notes + CHANGELOG v1.2.49 (owner).
- Phát hiện và sửa một bug thật chưa có trong main: nháp chưa gửi bị cắt khoảng trắng và lệch vị trí mention.
- Phát hành v1.2.49: Android APK + Desktop build thành công, publish 18 asset.
- Deploy production: Render `nexachat-api` chạy `903b7600`, health UP. Vercel site/admin không đổi (release không chạm `site/`).

## 2. Nhánh contributor — kiểm chứng trước khi merge

### 2.1 PR #449 — `audit/group-minimum-integration-20261205`

- Đã merge bằng **Rebase and merge** (giữ author), kết quả trên main: `9977fc14`, `bbfc7537`, `24e33e16`, `a704bfc0`, `f02cd4e6`.
- Authorship: cả 5 commit author/committer `reality8080 <155755865+reality8080@users.noreply.github.com>`; GitHub API xác nhận login `reality8080` khớp; repo-hygiene allowlist collaborator pass.
- Phạm vi: luật tạo nhóm tối thiểu 3 thành viên (người tạo + 2 người khác) ở server (`GroupService`, `CreateGroupRequest`) và Android (`CreateGroupUiState`, `CreateGroupFragment`, plural `group_members_minimum` vi/en); fixture E2E chuyển sang hợp đồng 3 thành viên.
- Kiểm chứng: `GroupServiceTest` 56/56 PASS; `CreateGroupViewModelTest` gradle BUILD SUCCESSFUL; `python -m unittest tools.e2e.device.test_stable_journeys` → 127/127 OK; CI run 47507381401 toàn bộ xanh.
- Không có secret, backdoor, quảng cáo hay nội dung ngoài phạm vi.

### 2.2 PR #452 — giữ nháp chưa gửi nguyên văn

- Nguồn: nhánh `audit/draft-whitespace-20261205`, commit `2ee96b94` (author reality8080).
- Chỉ cherry-pick 2 file sản phẩm; loại bỏ thay đổi workflow audit và recorder (`android-device-audit.yml`, `draft_whitespace_record.py`).
- Commit tích hợp `b365482d` tạo qua GitHub API với author reality8080, committer owner (hợp lệ theo `tools/checks/commit_identity.py`; hook local không bị bypass). Sau rebase-merge: main `42c55834`.
- Kiểm chứng: `ComposerDraftRepositoryTest` 5/5 PASS; CI PR đầy đủ xanh (server-test 13m32s, android-test, repo-hygiene, secret-scan...).

### 2.3 PR #453 — release notes v1.2.49

- `docs/release-notes/v1.2.49.md` + mục CHANGELOG `[1.2.49]`; merge rebase → main `903b7600`; CI xanh.

### 2.4 Các nhánh audit còn lại — KHÔNG merge (có bằng chứng)

| Nhánh | Kết luận |
| --- | --- |
| `audit/003-profile-privacy-atomic-generation-261204` | `readField` đọc `AtomicLong generation` đã có trong main |
| `audit/android-recovery-20261204141853-4c79d9` | allowlist error-code (`_safe_api_error_type`) đã có trong main |
| `audit/group-title-uncut-20261205` | Giới hạn tên nhóm 80 ký tự đã có trong main; phần còn lại là recorder/CI audit |
| `audit/group-minimum-after-20261205` | Luật 3 thành viên đã merge qua #449; còn lại là recorder audit |
| `audit/group-minimum-fixture-it-20261205` | Fixture IT 3 thành viên đã có trong main; còn lại là workflow audit riêng |
| `audit/draft-whitespace-20261205` | Đã lấy đúng phần sản phẩm qua #452; phần audit không cần |
| `audit/cloud-device-20261204-151304-10d559` | Recorder/CI audit trên máy ảo, không phải code sản phẩm |
| `audit/e20-20261204` | Perf probe/CI audit, không phải sản phẩm |
| `audit/server-ops-20261204` | So sánh sizing Render/CI, không phải sản phẩm |

Giữ nguyên 9 nhánh `audit/*` và các nhánh `backup/*` làm bằng chứng audit của contributor.

## 3. Bug phát hiện: nháp chưa gửi bị biến dạng

- Vị trí: `android/app/src/main/java/com/nexachat/data/ComposerDraftRepository.java`.
- Trước sửa: `save()` gọi `draft.trimmed()` → lưu bản đã cắt khoảng trắng; khi mở lại hội thoại mất thụt đầu dòng/dấu phân cách cuối và offset mention lệch theo.
- Sau sửa: chỉ dùng `trimmed()` cho phép kiểm tra rỗng; lưu nguyên văn nội dung, danh sách mention, `mentionAllOffset/Length`. Nháp chỉ toàn khoảng trắng vẫn bị xoá; preview inbox vẫn trim.
- Regression: `saveAndRestorePreserveWhitespaceAndMentionOffsets`, `saveBlankDraftDeletesInsteadOfStoringWhitespaceOnly` và các test cũ — 5/5 PASS.

## 4. Phát hành v1.2.49

- Tag `v1.2.49` trên main `903b7600`.
- Android APK Release: run 47510900531 — success.
- Desktop Release: run 47510900522 — success.
- Publish Unified Release: run 47511769942 — success.
- GitHub Release: https://github.com/JasonTM17/Nexachat_AppJ/releases/tag/v1.2.49 — public, không draft, 18 asset.
- Nội dung: luật nhóm tối thiểu 3 thành viên; giữ nguyên nháp chưa gửi; cập nhật fixture/test.

## 5. Deploy production

- Render service `srv-dbq87hon74is73cdqhkg` (`nexachat-api`, Docker, Singapore):
  - Deploy `dep-dc9ur42vcj2c73cuf9c0` cho `903b7600539f7372ad7559c022aa95d1e805ae1d` — **live**.
  - `https://api.nexachat.io.vn/actuator/health` — **UP** (db, diskSpace, flyway, liveness, readiness).
- Vercel: release này không thay đổi `site/` hay `admin-web/`; các domain `nexachat.io.vn`, `www`, `nexachat-admin-tau.vercel.app` giữ bản đã verify trước đó.

## 6. Dọn dẹp

- Xoá worktree tạm: `nexachat-449`, `nexachat-v1248-rag`, `nexachat-v1248-uiux` (đều sạch, không mất việc).
- Xoá branch local: `feat/rag-prod-hardening` (nội dung đã trong main qua #450), `feat/android-uiux-deepfix` (không có commit mới), `audit/group-minimum-integration-20261205` (đã merge qua #449).
- Xoá 2 nhánh tích hợp remote đã merge: `fix/composer-draft-whitespace-preservation`, `docs/release-notes-v1-2-49`.

## 7. Việc còn tồn / cần user quyết

- CI của main cho `903b7600` đang ở trạng thái queued lúc kết thúc; tree tương đương đã xanh trên PR #452/#453 và chính các release workflows chạy đúng commit này.
- PR #433 và #436 (contributor): nội dung tương đương đã có trong main; đang để mở, cần user quyết đóng hay giữ.
- Nhánh `audit/*`/`backup/*` của contributor được giữ làm bằng chứng; cần user quyết nếu muốn xoá.
- Không có blocker về credential: Render và Vercel đều deploy/verify được bằng key trong `nexachat/.env` (không ghi giá trị key vào tài liệu này).

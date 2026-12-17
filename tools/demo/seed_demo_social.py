#!/usr/bin/env python3
"""Idempotently seed NexaChat users with generated avatars, Feed photos, Shorts videos, follows, friends, reactions, comments, and Notes."""

from __future__ import annotations

import argparse
import json
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from pathlib import Path
from typing import Any

DEFAULT_API_BASE = "http://localhost:8080/api/v1"
DEFAULT_SOCIAL_CONFIG_URL = "http://localhost:8080/api/social/v1/config"
DEFAULT_PASSWORD = "password123"
ASSETS_DIR = Path(__file__).resolve().parent / "assets"

CORE_CHAT_AVATARS = (
    ("+84900000001", "An", "Tối giản, thích trò chuyện nhanh gọn cùng nhóm.", "an.jpg"),
    ("+84900000002", "Binh", "Luôn sẵn sàng cho những buổi họp nhóm hiệu quả.", "binh.jpg"),
    ("+84900000003", "Chi", "Phụ trách API, hay chia sẻ ghi chú kỹ thuật ngắn.", "chi.jpg"),
    ("+84900000004", "Dung", "Chăm chút từng pixel UI/UX và luồng kiểm thử.", "dung.jpg"),
)

DEMO_CREATORS = (
    {
        "key": "lan_anh",
        "phone": "+84900000201",
        "display_name": "Lan Anh",
        "bio": "Product Designer • Cà phê sữa đá lúc 8h sáng và những góc giao diện tinh gọn.",
        "avatar": "lan_anh.jpg",
        "note": ("Sáng nay làm ly cà phê đá rồi tinh chỉnh layout mới cho NexaChat ☕", "EVERYONE", "cafe_sunlight.jpg"),
    },
    {
        "key": "minh_khoa",
        "phone": "+84900000202",
        "display_name": "Minh Khoa",
        "bio": "Backend & Distributed Systems • Chạy bộ quanh Hồ Tây mỗi sáng sớm.",
        "avatar": "minh_khoa.jpg",
        "note": ("Vừa chạy xong 7km Hồ Tây, nắng sáng hôm nay quá đẹp 🌅", "EVERYONE", "golden_lakeside.jpg"),
    },
    {
        "key": "bao_chau",
        "phone": "+84900000203",
        "display_name": "Bao Chau",
        "bio": "Food & Travel Creator • Luôn mang theo chiếc máy ảnh phim nhỏ đi khắp Việt Nam.",
        "avatar": "bao_chau.jpg",
        "note": ("Ai có gợi ý quán cà phê sân vườn yên tĩnh cuối tuần không?", "EVERYONE", None),
    },
    {
        "key": "nhip_song_cham",
        "phone": "+84900000204",
        "display_name": "Nhịp Sống Chậm",
        "bio": "Chậm lại một nhịp mỗi ngày để sống nhẹ nhàng và tỉnh thức hơn.",
        "avatar": "nhip_song_cham.jpg",
        "note": ("Hít sâu 4 nhịp, giữ 4 nhịp, thở ra 6 nhịp — giữ tâm trí thật dịu hôm nay 🍵", "EVERYONE", "morning_matcha.jpg"),
    },
    {
        "key": "hai_dang",
        "phone": "+84900000205",
        "display_name": "Hải Đăng",
        "bio": "Indie Acoustic • Gửi những giai điệu mộc mạc từ sườn đồi Đà Lạt.",
        "avatar": "hai_dang.jpg",
        "note": ("Chiều Đà Lạt sương xuống, đang thu demo acoustic mới 🎸", "EVERYONE", "dalat_sunset.jpg"),
    },
    {
        "key": "thao_vy",
        "phone": "+84900000206",
        "display_name": "Thảo Vy",
        "bio": "Gốm thủ công & Vẽ màu nước • Yêu những đường nét mộc mạc.",
        "avatar": "thao_vy.jpg",
        "note": ("Mẻ bình gốm men kem vừa ra lò sáng nay ✨", "EVERYONE", "pottery_craft.jpg"),
    },
)

DEMO_POSTS = (
    {
        "key": "nhip-song-cham-breath-short",
        "author": "nhip_song_cham",
        "kind": "video",
        "video": "breath_7s.mp4",
        "body": (
            "Một nghi thức 7 giây để thoát khỏi màn hình nhẹ nhàng hơn: "
            "Hít vào 3 nhịp. Giữ 1 nhịp. Thở ra 3 nhịp. Làm một vòng trước khi "
            "mở lại ứng dụng, hoặc trước khi trả lời một cuộc trò chuyện căng. "
            "Cơ thể bình tĩnh hơn, lời nhắn cũng thường hiền hơn."
        ),
        "legacy_bodies": (
            "Một nghi thức 14 giây để thoát khỏi màn hình nhẹ nhàng hơn: "
            "Hít vào 4 nhịp. Giữ 4 nhịp. Thở ra 6 nhịp. Làm một vòng trước khi "
            "mở lại ứng dụng, hoặc trước khi trả lời một cuộc trò chuyện căng. "
            "Cơ thể bình tĩnh hơn, lời nhắn cũng thường hiền hơn.",
        ),
        "reactions": [("lan_anh", "❤️"), ("minh_khoa", "👍"), ("bao_chau", "❤️"), ("hai_dang", "👍"), ("thao_vy", "❤️")],
        "comments": [
            ("lan_anh", "Mỗi lần mở điện thoại buổi trưa mình hay làm theo 2 vòng này, nhẹ đầu hẳn."),
            ("hai_dang", "Ánh nắng lên tách matcha nhìn bình yên thật sự luôn."),
        ],
    },
    {
        "key": "hai-dang-dalat-sunset-short",
        "author": "hai_dang",
        "kind": "video",
        "video": "dalat_sunset.mp4",
        "body": "Chiều Đà Lạt sương xuống nhẹ, ánh hoàng hôn nhuộm tím cả triền đồi thông — nghe một đoạn acoustic nhẹ nhàng cùng mình nhé.",
        "reactions": [("nhip_song_cham", "❤️"), ("lan_anh", "😮"), ("bao_chau", "❤️"), ("thao_vy", "🎉")],
        "comments": [
            ("bao_chau", "Màu hoàng hôn Đà Lạt lên clip nhìn mê quá!"),
            ("thao_vy", "Nghe êm tai cực kỳ, chờ bản thu đầy đủ nha."),
        ],
    },
    {
        "key": "lan-anh-cafe-morning-short",
        "author": "lan_anh",
        "kind": "video",
        "video": "cafe_morning.mp4",
        "body": "Ánh nắng 8 giờ sáng ở góc quán quen — lưu lại vài giây bình yên trước khi mở laptop làm việc.",
        "reactions": [("minh_khoa", "👍"), ("nhip_song_cham", "❤️"), ("bao_chau", "👍")],
        "comments": [
            ("minh_khoa", "Ánh sáng buổi sáng quán này đỉnh thật, tuần sau ghé làm việc chung nhé."),
        ],
    },
    {
        "key": "thao-vy-pottery-short",
        "author": "thao_vy",
        "kind": "video",
        "video": "pottery_craft.mp4",
        "body": "Sáng cuối tuần trong xưởng gốm nhỏ — ngắm men gốm mộc dưới ánh nắng dịu qua khung cửa.",
        "reactions": [("lan_anh", "❤️"), ("nhip_song_cham", "❤️"), ("hai_dang", "👍")],
        "comments": [
            ("lan_anh", "Chiếc bình men kem và cành lá nhìn rất dịu mắt!"),
        ],
    },
    {
        "key": "lan-anh-multi-photo",
        "author": "lan_anh",
        "kind": "images",
        "images": ["cafe_sunlight.jpg", "morning_matcha.jpg"],
        "body": "Hai món giúp buổi sáng trôi êm nhất: góc quán quen nhiều nắng và một tách matcha ấm vừa đánh xong.",
        "reactions": [("minh_khoa", "❤️"), ("bao_chau", "👍"), ("nhip_song_cham", "❤️")],
        "comments": [
            ("bao_chau", "Tấm matcha ánh nắng nhìn chất phim quá cậu ơi!"),
        ],
    },
    {
        "key": "minh-khoa-lakeside-photo",
        "author": "minh_khoa",
        "kind": "images",
        "images": ["golden_lakeside.jpg"],
        "body": "Hoàn thành 7km vòng Hồ Tây lúc mặt trời vừa lên. Nạp năng lượng gọn gàng cho ngày mới!",
        "reactions": [("lan_anh", "👍"), ("hai_dang", "🎉"), ("thao_vy", "👍")],
        "comments": [
            ("hai_dang", "Chạy sáng xong tỉnh táo làm việc cả ngày luôn."),
        ],
    },
    {
        "key": "bao-chau-dalat-photo",
        "author": "bao_chau",
        "kind": "images",
        "images": ["dalat_sunset.jpg"],
        "body": "Khoảnh khắc mặt trời chạm đỉnh đồi thông — sắc tím cam nhìn ngoài đời đẹp hơn cả ảnh chụp.",
        "reactions": [("hai_dang", "❤️"), ("nhip_song_cham", "❤️"), ("lan_anh", "😮")],
        "comments": [
            ("nhip_song_cham", "Một bức ảnh rất đúng tinh thần sống chậm."),
        ],
    },
    {
        "key": "thao-vy-pottery-photo",
        "author": "thao_vy",
        "kind": "images",
        "images": ["pottery_craft.jpg"],
        "body": "Mẻ bình gốm men kem chấm hạt vừa ra lò sáng nay, đặt cạnh cành khuynh diệp nhìn dịu mắt quá.",
        "reactions": [("lan_anh", "❤️"), ("bao_chau", "❤️"), ("minh_khoa", "👍")],
        "comments": [
            ("minh_khoa", "Bộ men tím bên cạnh hợp tông NexaChat ghê!"),
        ],
    },
    {
        "key": "nhip-song-cham-afternoon-note",
        "author": "nhip_song_cham",
        "kind": "text",
        "body": "Nhắc nhỏ buổi chiều: uống một ngụm nước ấm và thả lỏng vai.",
        "reactions": [("lan_anh", "❤️"), ("thao_vy", "❤️"), ("minh_khoa", "👍")],
        "comments": [
            ("thao_vy", "Cảm ơn lời nhắc đúng lúc ghê!"),
        ],
    },
    {
        "key": "minh-khoa-keyset-tip",
        "author": "minh_khoa",
        "kind": "text",
        "body": "Mẹo nhỏ khi làm feed vô hạn: luôn kẹp cursor (created_at, id) để không bị lệch trang khi có bài đăng mới.",
        "reactions": [("lan_anh", "👍"), ("bao_chau", "👍")],
        "comments": [],
    },
)

FOLLOW_EDGES = [
    ("lan_anh", "nhip_song_cham"),
    ("lan_anh", "minh_khoa"),
    ("lan_anh", "bao_chau"),
    ("lan_anh", "hai_dang"),
    ("lan_anh", "thao_vy"),
    ("minh_khoa", "nhip_song_cham"),
    ("minh_khoa", "lan_anh"),
    ("minh_khoa", "hai_dang"),
    ("bao_chau", "nhip_song_cham"),
    ("bao_chau", "lan_anh"),
    ("bao_chau", "thao_vy"),
    ("nhip_song_cham", "lan_anh"),
    ("nhip_song_cham", "hai_dang"),
    ("nhip_song_cham", "thao_vy"),
    ("hai_dang", "nhip_song_cham"),
    ("hai_dang", "thao_vy"),
    ("hai_dang", "bao_chau"),
    ("thao_vy", "nhip_song_cham"),
    ("thao_vy", "lan_anh"),
    ("thao_vy", "hai_dang"),
]

FRIEND_REQUESTS = [
    ("lan_anh", "minh_khoa", True),
    ("lan_anh", "bao_chau", True),
    ("hai_dang", "thao_vy", True),
    ("nhip_song_cham", "lan_anh", False),  # Lan Anh sees incoming friend request -> Chấp nhận / Từ chối
    ("thao_vy", "nhip_song_cham", False),
]


def _wait_for_retry(err: urllib.error.HTTPError) -> float:
    retry_hdr = err.headers.get("Retry-After") if err.headers else None
    if retry_hdr:
        try:
            return max(1.0, float(retry_hdr) + 0.5)
        except ValueError:
            pass
    try:
        payload = json.loads(err.read().decode("utf-8"))
        return float(payload.get("details", {}).get("retryAfterSeconds", 5)) + 1.0
    except Exception:
        return 6.0


class _RejectRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise ValueError("Demo requests cannot follow redirects")


_LOCAL_HTTP = urllib.request.build_opener(urllib.request.ProxyHandler({}), _RejectRedirects())


def local_target(url: str) -> urllib.parse.SplitResult:
    target = urllib.parse.urlsplit(url)
    if (target.scheme not in {"http", "https"} or target.hostname not in {"localhost", "127.0.0.1", "::1"}
            or target.username is not None or target.fragment or target.port == 0):
        raise ValueError("Use a loopback URL for a disposable local demo server")
    return target


def request_json(
    url: str,
    method: str = "GET",
    data: Any = None,
    token: str | None = None,
    timeout: float = 30.0,
) -> Any:
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    body = json.dumps(data).encode("utf-8") if data is not None else None

    for attempt in range(7):
        req = urllib.request.Request(url, data=body, headers=headers, method=method)
        try:
            local_target(url)
            with _LOCAL_HTTP.open(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as exc:
            if exc.code == 429 and attempt < 6:
                wait_sec = _wait_for_retry(exc)
                print(f"Rate limited on {url}, waiting {wait_sec:.0f}s...", flush=True)
                time.sleep(wait_sec)
                continue
            raise


def encode_multipart_file(field_name: str, filename: str, content_type: str, payload: bytes) -> tuple[bytes, str]:
    boundary = f"----nexachatDemo{uuid.uuid4().hex}"
    head = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="{field_name}"; filename="{filename}"\r\n'
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode("utf-8")
    tail = f"\r\n--{boundary}--\r\n".encode("utf-8")
    return head + payload + tail, f"multipart/form-data; boundary={boundary}"


def request_multipart(
    url: str,
    file_path: Path,
    content_type: str,
    token: str,
    field_name: str = "file",
    timeout: float = 60.0,
) -> Any:
    data = file_path.read_bytes()
    body, header_type = encode_multipart_file(field_name, file_path.name, content_type, data)
    headers = {
        "Content-Type": header_type,
        "Authorization": f"Bearer {token}",
    }
    for attempt in range(5):
        req = urllib.request.Request(url, data=body, headers=headers, method="POST")
        try:
            local_target(url)
            with _LOCAL_HTTP.open(req, timeout=timeout) as resp:
                raw = resp.read().decode("utf-8")
                return json.loads(raw) if raw else {}
        except urllib.error.HTTPError as exc:
            if exc.code == 429 and attempt < 4:
                wait_sec = _wait_for_retry(exc)
                print(f"Rate limited on {url}, waiting {wait_sec:.0f}s...", flush=True)
                time.sleep(wait_sec)
                continue
            raise


def stable_uuid(namespace_key: str) -> str:
    return str(uuid.uuid5(uuid.NAMESPACE_URL, f"nexachat-social-demo:{namespace_key}"))


def auth_user(base_url: str, phone: str, password: str, display_name: str) -> tuple[str, dict[str, Any]]:
    try:
        res = request_json(
            f"{base_url}/auth/login",
            method="POST",
            data={"phone": phone, "password": password},
        )
        me = request_json(f"{base_url}/users/me", method="GET", token=res["accessToken"])
        return res["accessToken"], me
    except urllib.error.HTTPError as exc:
        if exc.code not in (401, 404):
            raise
    res = request_json(
        f"{base_url}/auth/register",
        method="POST",
        data={"phone": phone, "password": password, "displayName": display_name},
    )
    time.sleep(0.5)
    return res["accessToken"], res["user"]


def ensure_social_features_enabled(docker_db: str | None, config_url: str) -> None:
    try:
        cfg = request_json(config_url, method="GET")
        if cfg.get("webEnabled") and cfg.get("videoUploadsEnabled") and cfg.get("shortVideosVisible", True):
            return
    except Exception:
        cfg = {}
    if not docker_db:
        print(
            "WARN: social_settings may have webEnabled/videoUploadsEnabled disabled. "
            "Pass --docker-db nexachat-db-1 (or enable via Admin UI) so video posts succeed."
        )
        return
    sql = (
        "UPDATE social_settings SET web_enabled = TRUE, "
        "video_uploads_enabled = TRUE, short_videos_visible = TRUE WHERE id = 1;"
    )
    db_user = os.environ.get("POSTGRES_USER", "nexachat")
    db_name = os.environ.get("POSTGRES_DB", "nexachat")
    subprocess.run(
        ["docker", "exec", docker_db, "psql", "-U", db_user, "-d", db_name, "-c", sql],
        check=True,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
    )
    print(f"Enabled web_enabled, video_uploads_enabled, short_videos_visible on {docker_db}.", flush=True)


def update_profile_and_avatar(
    base_url: str,
    token: str,
    user: dict[str, Any],
    display_name: str,
    bio: str,
    avatar_path: Path,
    refresh_avatars: bool = False,
) -> dict[str, Any]:
    updated = request_json(
        f"{base_url}/users/me",
        method="PATCH",
        data={"displayName": display_name, "bio": bio},
        token=token,
    )
    if avatar_path.exists() and (refresh_avatars or not user.get("avatarUrl")):
        av = request_multipart(f"{base_url}/users/me/avatar", avatar_path, "image/jpeg", token)
        if av.get("avatarUrl"):
            updated["avatarUrl"] = av["avatarUrl"]
    return updated


def find_existing_post(
    base_url: str,
    token: str,
    author_id: str,
    body_text: str,
    legacy_bodies: tuple[str, ...] | list[str] = (),
) -> dict[str, Any] | None:
    targets = {body_text.strip(), *(b.strip() for b in legacy_bodies)}
    page = request_json(
        f"{base_url}/feed/posts?authorId={urllib.parse.quote(author_id)}&limit=50",
        method="GET",
        token=token,
    )
    for item in page.get("items", []):
        if (item.get("body") or "").strip() in targets:
            return item
    return None


def seed_post(
    base_url: str,
    token: str,
    author_id: str,
    spec: dict[str, Any],
    assets_dir: Path,
    replace_videos: bool = False,
) -> dict[str, Any]:
    existing = find_existing_post(
        base_url,
        token,
        author_id,
        spec["body"],
        spec.get("legacy_bodies", ()),
    )
    if existing is not None and not (replace_videos and spec["kind"] == "video"):
        return existing

    client_post_id = str(uuid.uuid4()) if existing else stable_uuid(f"post:{spec['key']}")
    payload: dict[str, Any] = {
        "body": spec["body"],
        "clientPostId": client_post_id,
    }
    if spec["kind"] == "video":
        video_path = assets_dir / "videos" / spec["video"]
        uploaded = request_multipart(f"{base_url}/feed/videos", video_path, "video/mp4", token)
        payload["videoId"] = uploaded["videoId"]
    elif spec["kind"] == "images":
        image_ids = []
        for img_name in spec["images"]:
            img_path = assets_dir / "photos" / img_name
            uploaded = request_multipart(f"{base_url}/feed/images", img_path, "image/jpeg", token)
            image_ids.append(uploaded["imageId"])
        if len(image_ids) == 1:
            payload["imageId"] = image_ids[0]
        else:
            payload["imageIds"] = image_ids

    created = request_json(f"{base_url}/feed/posts", method="POST", data=payload, token=token)
    if existing is not None:
        # A failed replacement may leave two posts, but never remove the only working one.
        if not created.get("id") or created["id"] == existing["id"]:
            raise ValueError("No distinct replacement post was confirmed")
        try:
            request_json(f"{base_url}/feed/posts/{existing['id']}", method="DELETE", token=token)
        except urllib.error.HTTPError as exc:
            if exc.code != 404:
                raise
    return created


def ensure_note(
    base_url: str,
    token: str,
    text: str,
    audience: str,
    note_photo_path: Path | None = None,
    refresh_media: bool = False,
) -> dict[str, Any]:
    feed = request_json(f"{base_url}/notes", method="GET", token=token)
    own = feed.get("own")
    if own is None:
        note = request_json(
            f"{base_url}/notes/me",
            method="PUT",
            data={"text": text, "audience": audience},
            token=token,
        )
    elif (own.get("text") or "").strip() != text.strip() or own.get("audience") != audience:
        note = request_json(
            f"{base_url}/notes/me",
            method="PUT",
            data={
                "noteId": own["id"],
                "expectedRevision": own["revision"],
                "text": text,
                "audience": audience,
            },
            token=token,
        )
    else:
        note = own
    if note_photo_path and (refresh_media or not note.get("imageUrl")):
        request_multipart(f"{base_url}/notes/me/image", note_photo_path, "image/jpeg", token)
    return note


def ensure_friendship(base_url: str, sender_token: str, sender_id: str, recipient_token: str, recipient_id: str, accept: bool) -> None:
    profile = request_json(
        f"{base_url}/feed/authors/{urllib.parse.quote(recipient_id)}",
        method="GET",
        token=sender_token,
    )
    status = profile.get("friendshipStatus", "NONE")
    if status == "FRIENDS":
        return
    if status == "NONE":
        try:
            request_json(f"{base_url}/friends/{recipient_id}/request", method="POST", token=sender_token)
        except urllib.error.HTTPError as exc:
            if exc.code not in (400, 409):
                raise
    if accept:
        try:
            request_json(f"{base_url}/friends/{sender_id}/accept", method="POST", token=recipient_token)
        except urllib.error.HTTPError as exc:
            if exc.code not in (400, 404, 409):
                raise


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description="Idempotently seed NexaChat social avatars, Shorts videos, feed posts, follows, and friends.")
    parser.add_argument("--base-url", default=DEFAULT_API_BASE, help="API base URL ending with /api/v1")
    parser.add_argument("--password", default=DEFAULT_PASSWORD, help="Demo account password")
    parser.add_argument("--assets-dir", type=Path, default=ASSETS_DIR, help="Directory holding avatars/, photos/, videos/")
    parser.add_argument("--docker-db", default="", help="Optional Docker Postgres container to enable social_settings flags if needed")
    parser.add_argument("--refresh-avatars", action="store_true", help="Re-upload avatars even when avatarUrl is already set")
    parser.add_argument("--replace-videos", action="store_true", help="Delete existing demo video posts and re-upload fresh Shorts MP4s")
    args = parser.parse_args(argv)

    base_url = args.base_url.rstrip("/")
    parsed = local_target(base_url)
    if parsed.path != "/api/v1" or parsed.query:
        raise ValueError("Expected a local API URL ending with /api/v1")
    config_url = f"{parsed.scheme}://{parsed.netloc}/api/social/v1/config"
    ensure_social_features_enabled(args.docker_db or None, config_url)

    print("Seeding creator avatars & bios...")
    accounts: dict[str, tuple[str, dict[str, Any]]] = {}
    for creator in DEMO_CREATORS:
        token, user = auth_user(base_url, creator["phone"], args.password, creator["display_name"])
        user = update_profile_and_avatar(
            base_url,
            token,
            user,
            creator["display_name"],
            creator["bio"],
            args.assets_dir / "avatars" / creator["avatar"],
            refresh_avatars=args.refresh_avatars,
        )
        accounts[creator["key"]] = (token, user)

    for phone, name, bio, av_file in CORE_CHAT_AVATARS:
        try:
            tok, usr = auth_user(base_url, phone, args.password, name)
            update_profile_and_avatar(
                base_url,
                tok,
                usr,
                name,
                bio,
                args.assets_dir / "avatars" / av_file,
                refresh_avatars=args.refresh_avatars,
            )
        except Exception as exc:
            print(f"Skipping core chat avatar {phone}: {exc}")

    print("Seeding follows & friend graph...")
    for src_key, dst_key in FOLLOW_EDGES:
        src_tok, _ = accounts[src_key]
        _, dst_usr = accounts[dst_key]
        request_json(f"{base_url}/feed/authors/{dst_usr['id']}/follow", method="PUT", token=src_tok)

    for s_key, r_key, accept in FRIEND_REQUESTS:
        s_tok, s_usr = accounts[s_key]
        r_tok, r_usr = accounts[r_key]
        ensure_friendship(base_url, s_tok, s_usr["id"], r_tok, r_usr["id"], accept)

    print("Seeding Notes with photos...")
    for creator in DEMO_CREATORS:
        tok, _ = accounts[creator["key"]]
        text, audience, note_photo = creator["note"]
        ensure_note(
            base_url,
            tok,
            text,
            audience,
            note_photo_path=(args.assets_dir / "photos" / note_photo) if note_photo else None,
            refresh_media=args.refresh_avatars,
        )

    print("Seeding Feed posts, photo albums, vertical Shorts MP4s, reactions, and comments...")
    for spec in DEMO_POSTS:
        author_tok, author_usr = accounts[spec["author"]]
        post = seed_post(
            base_url,
            author_tok,
            author_usr["id"],
            spec,
            args.assets_dir,
            replace_videos=args.replace_videos,
        )
        post_id = post["id"]
        for actor_key, emoji in spec["reactions"]:
            actor_tok, _ = accounts[actor_key]
            encoded = urllib.parse.quote(emoji, safe="")
            request_json(f"{base_url}/feed/posts/{post_id}/reactions/{encoded}", method="PUT", token=actor_tok)
        existing_comments_page = request_json(
            f"{base_url}/feed/posts/{post_id}/comments?limit=50",
            method="GET",
            token=author_tok,
        )
        existing_comment_keys = {
            ((item.get("author") or {}).get("id"), (item.get("body") or "").strip())
            for item in existing_comments_page.get("items", [])
        }
        for idx, (commenter_key, comment_body) in enumerate(spec["comments"]):
            c_tok, c_usr = accounts[commenter_key]
            if (c_usr.get("id"), comment_body.strip()) in existing_comment_keys:
                continue
            request_json(
                f"{base_url}/feed/posts/{post_id}/comments",
                method="POST",
                data={
                    "body": comment_body,
                    "clientCommentId": stable_uuid(f"comment:{post_id}:{idx}:{commenter_key}"),
                },
                token=c_tok,
            )

    print("Local social demo data seeded successfully.")


if __name__ == "__main__":
    main()

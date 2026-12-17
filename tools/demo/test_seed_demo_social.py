#!/usr/bin/env python3
"""Offline unit tests for repeat-safe social/media demo seeder helpers."""

from __future__ import annotations

import tempfile
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

import seed_demo_social


class SeedDemoSocialTest(unittest.TestCase):
    def test_encode_multipart_file_wraps_boundary_and_mime(self) -> None:
        body, content_type = seed_demo_social.encode_multipart_file(
            "file", "avatar.jpg", "image/jpeg", b"\xff\xd8\xff\xe0"
        )
        self.assertTrue(content_type.startswith("multipart/form-data; boundary=----nexachatDemo"))
        self.assertIn(b'name="file"; filename="avatar.jpg"', body)
        self.assertIn(b"Content-Type: image/jpeg", body)
        self.assertIn(b"\xff\xd8\xff\xe0", body)

    def test_seed_post_reuses_existing_post_without_uploading_duplicate_media(self) -> None:
        existing_post = {"id": "post-existing", "body": "Same body"}
        with tempfile.TemporaryDirectory() as tmp:
            assets = Path(tmp)
            spec = {
                "key": "sample-video",
                "author": "nhip_song_cham",
                "kind": "video",
                "video": "breath_7s.mp4",
                "body": "Same body",
                "reactions": [],
                "comments": [],
            }
            with (
                patch.object(seed_demo_social, "find_existing_post", return_value=existing_post),
                patch.object(seed_demo_social, "request_multipart") as mock_upload,
                patch.object(seed_demo_social, "request_json") as mock_json,
            ):
                result = seed_demo_social.seed_post(
                    "http://localhost:8080/api/v1", "tok", "author-1", spec, assets
                )
        self.assertEqual(result, existing_post)
        mock_upload.assert_not_called()
        mock_json.assert_not_called()

    def test_seed_post_uploads_video_with_stable_idempotency_key_when_missing(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            assets = Path(tmp)
            (assets / "videos").mkdir(parents=True)
            clip_path = assets / "videos" / "breath_7s.mp4"
            clip_path.write_bytes(b"mp4bytes")
            spec = {
                "key": "sample-video",
                "author": "nhip_song_cham",
                "kind": "video",
                "video": "breath_7s.mp4",
                "body": "New clip",
                "reactions": [],
                "comments": [],
            }
            with (
                patch.object(seed_demo_social, "find_existing_post", return_value=None),
                patch.object(
                    seed_demo_social,
                    "request_multipart",
                    return_value={"videoId": "vid-123"},
                ) as mock_upload,
                patch.object(
                    seed_demo_social,
                    "request_json",
                    return_value={"id": "post-created"},
                ) as mock_json,
            ):
                res = seed_demo_social.seed_post(
                    "http://localhost:8080/api/v1", "tok", "author-1", spec, assets
                )
        self.assertEqual(res["id"], "post-created")
        mock_upload.assert_called_once()
        self.assertEqual(
            mock_json.call_args.kwargs["data"]["clientPostId"],
            seed_demo_social.stable_uuid("post:sample-video"),
        )
        self.assertEqual(mock_json.call_args.kwargs["data"]["videoId"], "vid-123")

    def test_seed_post_replaces_existing_video_when_replace_videos_enabled(self) -> None:
        existing_post = {"id": "post-old-14s", "body": "Old 14s body"}
        with tempfile.TemporaryDirectory() as tmp:
            assets = Path(tmp)
            (assets / "videos").mkdir(parents=True)
            (assets / "videos" / "breath_7s.mp4").write_bytes(b"7s-mp4")
            spec = {
                "key": "sample-video",
                "author": "nhip_song_cham",
                "kind": "video",
                "video": "breath_7s.mp4",
                "body": "New 7s body",
                "legacy_bodies": ("Old 14s body",),
                "reactions": [],
                "comments": [],
            }
            with (
                patch.object(seed_demo_social, "find_existing_post", return_value=existing_post) as mock_find,
                patch.object(seed_demo_social, "request_multipart", return_value={"videoId": "vid-7s"}) as mock_upload,
                patch.object(seed_demo_social, "request_json", side_effect=[{"id": "post-new-7s"}, {}]) as mock_json,
            ):
                res = seed_demo_social.seed_post(
                    "http://localhost:8080/api/v1",
                    "tok",
                    "author-1",
                    spec,
                    assets,
                    replace_videos=True,
                )
        self.assertEqual(res["id"], "post-new-7s")
        mock_find.assert_called_once()
        mock_upload.assert_called_once()
        self.assertEqual(mock_json.call_args_list[1].kwargs["method"], "DELETE")
        self.assertIn("/feed/posts/post-old-14s", mock_json.call_args_list[1].args[0])
        self.assertEqual(mock_json.call_args_list[0].kwargs["data"]["videoId"], "vid-7s")
        self.assertNotEqual(
            mock_json.call_args_list[0].kwargs["data"]["clientPostId"],
            seed_demo_social.stable_uuid("post:sample-video"),
        )

    def test_remote_and_ambiguous_targets_rejected_before_any_operation(self) -> None:
        with patch.object(seed_demo_social, "ensure_social_features_enabled", side_effect=AssertionError):
            for url in ("https://example.org/api/v1", "http://localhost.example.org/api/v1",
                        "http://localhost@example.org/api/v1", "http://127.0.0.1/api/v1?next=remote"):
                with self.subTest(url=url), self.assertRaises(ValueError):
                    seed_demo_social.main(["--base-url", url, "--replace-videos"])

    def test_original_survives_failed_video_replacement(self) -> None:
        spec = {"kind": "video", "key": "clip", "video": "clip.mp4", "body": "Sample"}
        for failure in ("upload", "post", "invalid", "same"):
            with (
                self.subTest(failure=failure),
                patch.object(seed_demo_social, "find_existing_post", return_value={"id": "old"}),
                patch.object(seed_demo_social, "request_multipart", return_value={"videoId": "file"}) as upload,
                patch.object(seed_demo_social, "request_json", return_value={} if failure == "invalid"
                             else {"id": "old"}) as request,
            ):
                if failure == "upload":
                    upload.side_effect = OSError
                if failure == "post":
                    request.side_effect = OSError
                with self.assertRaises((OSError, ValueError)):
                    seed_demo_social.seed_post(seed_demo_social.DEFAULT_API_BASE, "tok", "author", spec,
                                               Path("."), replace_videos=True)
                self.assertFalse(any(c.kwargs["method"] == "DELETE" for c in request.call_args_list))

    def test_ensure_note_updates_with_expected_revision_or_skips_unchanged(self) -> None:
        own = {
            "id": "note-1",
            "revision": 3,
            "text": "Unchanged note",
            "audience": "EVERYONE",
            "imageUrl": "/api/v1/notes/note-1/image",
        }
        with (
            patch.object(seed_demo_social, "request_json", return_value={"own": own}) as mock_json,
            patch.object(seed_demo_social, "request_multipart") as mock_upload,
        ):
            res = seed_demo_social.ensure_note(
                "http://localhost:8080/api/v1", "tok", "Unchanged note", "EVERYONE", None, False
            )
        self.assertEqual(res, own)
        mock_json.assert_called_once()
        mock_upload.assert_not_called()

        with (
            patch.object(
                seed_demo_social,
                "request_json",
                side_effect=[{"own": own}, {"id": "note-1", "revision": 4, "imageUrl": None}],
            ) as mock_json,
            patch.object(seed_demo_social, "request_multipart") as mock_upload,
        ):
            seed_demo_social.ensure_note(
                "http://localhost:8080/api/v1", "tok", "Edited note", "FRIENDS", Path("photo.jpg"), False
            )
        put_call = mock_json.call_args_list[1]
        self.assertEqual(put_call.kwargs["method"], "PUT")
        self.assertEqual(put_call.kwargs["data"]["noteId"], "note-1")
        self.assertEqual(put_call.kwargs["data"]["expectedRevision"], 3)
        mock_upload.assert_called_once()


if __name__ == "__main__":
    unittest.main()

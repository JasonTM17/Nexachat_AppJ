"""Unit tests for paired backup capture."""

from __future__ import annotations

import base64
import hashlib
import hmac
import http.client
import http.server
import io
import json
import logging
import os
import sqlite3
import stat
import subprocess
import sys
import tempfile
import threading
import types
import unittest
import urllib.error
from pathlib import Path
from unittest import mock
from urllib.parse import urlparse

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import backup  # noqa: E402
import manifest  # noqa: E402
import restore  # noqa: E402


class ManifestHelpersTest(unittest.TestCase):
    def test_storage_key_from_avatar_url(self) -> None:
        url = "/api/v1/files/avatars/550e8400-e29b-41d4-a716-446655440000.png"
        self.assertEqual(
            manifest.storage_key_from_avatar_url(url),
            "avatars/550e8400-e29b-41d4-a716-446655440000.png",
        )

    def test_avatar_url_strips_query_and_decodes_path(self) -> None:
        avatar_id = "550e8400-e29b-41d4-a716-446655440000"
        key = f"avatars/{avatar_id}.png"
        self.assertEqual(manifest.storage_key_from_avatar_url(f"/api/v1/files/{key}?v=2"), key)
        self.assertEqual(
            manifest.storage_key_from_avatar_url(f"/api/v1/files/avatars/{avatar_id}%2Epng"),
            key,
        )
        self.assertEqual(
            manifest.storage_key_from_avatar_url(f"https://cdn.example/api/v1/files/{key}?v=2#rev"),
            key,
        )

    def test_rejects_traversal_keys(self) -> None:
        self.assertFalse(manifest.is_canonical_storage_key("../etc/passwd"))
        self.assertFalse(manifest.is_canonical_storage_key("attachments/../secret.txt"))

    def test_mismatched_manifest_version(self) -> None:
        with self.assertRaises(ValueError):
            manifest.assert_manifest_version({"format_version": 99})


class BackupNegativeTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.output = Path(self._tmp.name)

    def test_requires_quiesced_flag(self) -> None:
        with self.assertRaises(SystemExit):
            backup.run_backup("fixture", self.output, quiesced=False)

    def test_detects_interrupted_capture(self) -> None:
        manifest.write_manifest(manifest.manifest_path(self.output), {"format_version": 1})
        with self.assertRaises(SystemExit):
            backup.run_backup("fixture", self.output, quiesced=True)

    def test_refuses_concurrent_lock(self) -> None:
        manifest.lock_path(self.output).parent.mkdir(parents=True, exist_ok=True)
        manifest.lock_path(self.output).write_text("other\n", encoding="utf-8")
        with self.assertRaises(SystemExit):
            backup.run_backup("fixture", self.output, quiesced=True)

    def test_traversal_key_blocked_on_copy(self) -> None:
        root = Path(self._tmp.name) / "storage"
        root.mkdir()
        dest = Path(self._tmp.name) / "out"
        with self.assertRaises(ValueError):
            backup.copy_local_object(root, "../escape", dest)

    def test_missing_referenced_object_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            storage.mkdir()
            key = "attachments/33333333-3333-3333-3333-333333333333.txt"
            env = {
                "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
                "BACKUP_DB_USER": "nexachat",
                "BACKUP_DB_PASSWORD": "local-only",
                "NEXACHAT_STORAGE_PROVIDER": "local",
                "NEXACHAT_STORAGE_ROOT": str(storage),
            }
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}):
                        with self.assertRaises(SystemExit) as ctx:
                            backup.run_backup("fixture", output, quiesced=True)
                        self.assertIn("missing", str(ctx.exception).lower())

    def test_active_writers_block_capture(self) -> None:
        with mock.patch.dict(
            os.environ,
            {
                "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
                "BACKUP_DB_USER": "nexachat",
                "BACKUP_DB_PASSWORD": "local-only",
            },
            clear=False,
        ):
            with mock.patch.object(backup, "active_writers", return_value=2):
                with self.assertRaises(SystemExit) as ctx:
                    backup.run_backup("fixture", self.output, quiesced=True)
                self.assertIn("Active writers", str(ctx.exception))

    def test_secret_redacting_formatter(self) -> None:
        formatter = manifest.SecretRedactingFormatter(["s3cr3t-pass"])
        record = logging.LogRecord("x", logging.INFO, "", 0, "connected password=s3cr3t-pass", (), None)
        with self.assertRaises(RuntimeError):
            formatter.format(record)

    def test_pg_dump_argv_never_embeds_password(self) -> None:
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "nexachat_v12_backup_src",
            "user": "nexachat",
            "password": "never-on-argv-pw",
        }
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "dump.sql"
            with mock.patch.object(backup, "pg_dump_client_major", return_value=18):
                with mock.patch.object(backup, "pg_server_major", return_value=16):
                    with mock.patch("subprocess.Popen") as popen_mock:
                        proc = mock.Mock()
                        proc.stdout = iter([b"-- dump\n"])
                        proc.stderr = mock.Mock(read=mock.Mock(return_value=b""))
                        proc.wait = mock.Mock(return_value=0)
                        popen_mock.return_value = proc
                        backup.run_pg_dump(db, dest)
            cmd = popen_mock.call_args[0][0]
            env = popen_mock.call_args[1].get("env") or {}
            self.assertEqual(env.get("PGPASSWORD"), "never-on-argv-pw")
            for token in cmd:
                self.assertNotIn("never-on-argv-pw", token)
            self.assertIn("PGPASSWORD", cmd)

    def test_strips_transaction_timeout_for_pg16_server(self) -> None:
        kept = backup.filter_dump_line(b"SELECT 1;\n", 16)
        self.assertEqual(kept, b"SELECT 1;\n")
        dropped = backup.filter_dump_line(b"SET transaction_timeout = 0;\n", 16)
        self.assertIsNone(dropped)
        kept17 = backup.filter_dump_line(b"SET transaction_timeout = 0;\n", 17)
        self.assertIsNotNone(kept17)

    def test_copy_data_starting_with_transaction_timeout_survives(self) -> None:
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "x",
            "user": "nexachat",
            "password": "pw",
        }
        dump_lines = [
            b"SET transaction_timeout = 0;\n",
            b"COPY public.messages (content) FROM stdin;\n",
            b"SET transaction_timeout = 0;\n",
            b"plain row\n",
            b"\\.\n",
            b"SET transaction_timeout = 0;\n",
        ]
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "dump.sql"
            with mock.patch.object(backup, "pg_dump_client_major", return_value=18):
                with mock.patch.object(backup, "pg_server_major", return_value=16):
                    with mock.patch("subprocess.Popen") as popen_mock:
                        proc = mock.Mock()
                        proc.stdout = iter(dump_lines)
                        proc.stderr = io.BytesIO(b"")
                        proc.wait = mock.Mock(return_value=0)
                        popen_mock.return_value = proc
                        backup.run_pg_dump(db, dest)
            written = dest.read_bytes()
        self.assertEqual(
            written,
            b"COPY public.messages (content) FROM stdin;\n"
            b"SET transaction_timeout = 0;\n"
            b"plain row\n"
            b"\\.\n",
        )

    def test_stderr_is_drained_while_stdout_is_streamed(self) -> None:
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "x",
            "user": "nexachat",
            "password": "pw",
        }
        child = (
            "import sys\n"
            "sys.stderr.write('e' * (2 * 1024 * 1024))\n"
            "sys.stderr.flush()\n"
            "sys.stdout.buffer.write(b'-- dump complete\\n')\n"
            "sys.stdout.buffer.flush()\n"
        )
        created: list[subprocess.Popen] = []
        real_popen = subprocess.Popen

        def _real_popen(*args: object, **kwargs: object) -> subprocess.Popen:
            proc = real_popen(*args, **kwargs)
            created.append(proc)
            return proc

        result: dict[str, object] = {}

        def _run() -> None:
            try:
                result["value"] = backup.run_pg_dump(db, dest)
            except BaseException as err:
                result["error"] = err

        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "dump.sql"
            with mock.patch.object(backup, "pg_dump_client_major", return_value=18):
                with mock.patch.object(backup, "pg_server_major", return_value=16):
                    with mock.patch.object(
                        backup, "build_pg_dump_command", return_value=[sys.executable, "-c", child]
                    ):
                        with mock.patch.object(backup.subprocess, "Popen", side_effect=_real_popen):
                            worker = threading.Thread(target=_run, daemon=True)
                            worker.start()
                            worker.join(30)
                            stalled = worker.is_alive()
                            if stalled:
                                for proc in created:
                                    proc.kill()
                                worker.join(10)
            if stalled:
                self.fail("pg_dump stalled: stderr was not drained while stdout stayed open")
            self.assertNotIn("error", result, result.get("error"))
            self.assertEqual(dest.read_bytes(), b"-- dump complete\n")

    def test_pg_dump_fails_when_client_older_than_server(self) -> None:
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "x",
            "user": "nexachat",
            "password": "pw",
        }
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "dump.sql"
            with mock.patch.object(backup, "pg_dump_client_major", return_value=15):
                with mock.patch.object(backup, "pg_server_major", return_value=16):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.run_pg_dump(db, dest)
            self.assertIn("older than server", str(ctx.exception))


class BackupCaptureTest(unittest.TestCase):
    def test_failed_second_capture_leaves_completed_bundle_intact(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            key = "attachments/11111111-1111-1111-1111-111111111111.txt"
            (storage / "attachments").mkdir(parents=True)
            (storage / key).write_bytes(b"hello-backup")
            env = _backup_env(storage)
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}):
                        with mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump):
                            backup.run_backup("fixture", output, quiesced=True)
            before = _snapshot(output)

            def _truncate_then_fail(_db: dict[str, str], dest: Path) -> dict[str, int]:
                dest.write_bytes(b"")
                raise SystemExit("pg_dump failed")

            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}):
                        with mock.patch.object(backup, "run_pg_dump", side_effect=_truncate_then_fail):
                            with self.assertRaises(SystemExit):
                                backup.run_backup("fixture", output, quiesced=True)
            self.assertEqual(_snapshot(output), before)

    def test_failed_dump_does_not_publish_a_partial_bundle(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            storage.mkdir()
            env = _backup_env(storage)

            def _truncate_then_fail(_db: dict[str, str], dest: Path) -> dict[str, int]:
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(b"partial-dump")
                raise SystemExit("pg_dump failed")

            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value=set()):
                        with mock.patch.object(backup, "run_pg_dump", side_effect=_truncate_then_fail):
                            with self.assertRaises(SystemExit):
                                backup.run_backup("fixture", output, quiesced=True)
            self.assertFalse((output / manifest.DUMP_NAME).exists())
            self.assertFalse(manifest.complete_marker_path(output).exists())
            self.assertFalse(manifest.lock_path(output).exists())

    def test_concurrent_lock_acquisition_has_one_winner(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            self._assert_one_lock_winner(Path(tmp) / "locked")

    def _assert_one_lock_winner(self, output: Path) -> None:
        real_exists = Path.exists

        def _hide_lock(path: Path) -> bool:
            if path.name == manifest.LOCK_NAME:
                return False
            return real_exists(path)

        barrier = threading.Barrier(2)
        outcomes: list[str] = []
        guard = threading.Lock()

        def _worker() -> None:
            barrier.wait(5)
            try:
                backup.acquire_lock(output, "owner")
                result = "acquired"
            except SystemExit:
                result = "rejected"
            with guard:
                outcomes.append(result)

        with mock.patch.object(Path, "exists", _hide_lock):
            threads = [threading.Thread(target=_worker) for _ in range(2)]
            for thread in threads:
                thread.start()
            for thread in threads:
                thread.join(5)
                self.assertFalse(thread.is_alive())
        self.assertEqual(sorted(outcomes), ["acquired", "rejected"])

    def test_release_leaves_a_lock_owned_by_someone_else(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp)
            lock = manifest.lock_path(output)
            lock.write_text("other-process\n", encoding="utf-8")
            try:
                backup.release_lock(output, "this-process")
            except TypeError:
                backup.release_lock(output)
            self.assertTrue(lock.is_file())
            self.assertEqual(lock.read_text(encoding="utf-8"), "other-process\n")

    def test_successful_capture_writes_complete_last(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            key_dir = storage / "attachments"
            key_dir.mkdir(parents=True)
            key = "attachments/11111111-1111-1111-1111-111111111111.txt"
            payload_bytes = b"hello-backup"
            (storage / key).write_bytes(payload_bytes)
            dump = b"-- synthetic dump\n"
            env = {
                "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
                "BACKUP_DB_USER": "nexachat",
                "BACKUP_DB_PASSWORD": "local-only",
                "NEXACHAT_STORAGE_PROVIDER": "local",
                "NEXACHAT_STORAGE_ROOT": str(storage),
                "BACKUP_PG_CONTAINER": "fake-db",
            }
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}):
                        def _fake_dump(_db: dict[str, str], dest: Path) -> dict[str, int]:
                            dest.write_bytes(dump)
                            return {"pg_dump_client_major": 18, "pg_server_major": 16}

                        with mock.patch.object(backup, "run_pg_dump", side_effect=_fake_dump):
                            with mock.patch("subprocess.run") as run_mock:
                                run_mock.return_value = mock.Mock(returncode=0, stdout="", stderr="")
                                backup.run_backup("fixture", output, quiesced=True)
            self.assertTrue(manifest.complete_marker_path(output).is_file())
            self.assertTrue(manifest.manifest_path(output).is_file())
            data = json.loads(manifest.manifest_path(output).read_text(encoding="utf-8"))
            self.assertEqual(data["reconciliation"]["referenced"], 1)
            self.assertEqual(data["reconciliation"]["present"], 1)
            obj_path = output / manifest.OBJECTS_DIR / backup.object_backup_name(key)
            self.assertEqual(manifest.sha256_bytes(payload_bytes), manifest.sha256_file(obj_path))

    @unittest.skipUnless(os.name == "posix", "file mode bits are POSIX-only")
    def test_capture_creates_owner_only_bundle_files(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            (storage / "attachments").mkdir(parents=True)
            key = "attachments/11111111-1111-1111-1111-111111111111.txt"
            (storage / key).write_bytes(b"owner-only")
            env = {
                "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
                "BACKUP_DB_USER": "nexachat",
                "BACKUP_DB_PASSWORD": "local-only",
                "NEXACHAT_STORAGE_PROVIDER": "local",
                "NEXACHAT_STORAGE_ROOT": str(storage),
                "BACKUP_PG_CONTAINER": "fake-db",
            }
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}):
                        def _fake_dump(_db: dict[str, str], dest: Path) -> dict[str, int]:
                            dest.write_bytes(b"-- synthetic dump\n")
                            return {"pg_dump_client_major": 18, "pg_server_major": 16}

                        with mock.patch.object(backup, "run_pg_dump", side_effect=_fake_dump):
                            with mock.patch("subprocess.run") as run_mock:
                                run_mock.return_value = mock.Mock(returncode=0, stdout="", stderr="")
                                backup.run_backup("fixture", output, quiesced=True)
            self.assertEqual(stat.S_IMODE(output.stat().st_mode), 0o700)
            self.assertEqual(stat.S_IMODE((output / manifest.DUMP_NAME).stat().st_mode), 0o600)

    def test_query_and_encoded_avatars_are_inventoried_once_and_restored(self) -> None:
        avatar_id = "550e8400-e29b-41d4-a716-446655440000"
        key = f"avatars/{avatar_id}.png"
        stdout = "\n".join(
            [
                f"/api/v1/files/{key}?v=2",
                f"/api/v1/files/avatars/{avatar_id}%2Epng#rev",
                f"https://cdn.example/api/v1/files/{key}?v=3",
            ]
        )
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "nexachat",
            "user": "nexachat",
            "password": "local-only",
        }
        with mock.patch.dict(os.environ, {"BACKUP_PG_CONTAINER": "fake-db"}, clear=False):
            with mock.patch("subprocess.run") as run_mock:
                run_mock.return_value = mock.Mock(returncode=0, stdout=stdout, stderr="")
                keys = backup.query_referenced_keys_psql(db)
        self.assertEqual(keys, {key})

        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            (storage / "avatars").mkdir(parents=True)
            payload_bytes = b"avatar-bytes"
            (storage / key).write_bytes(payload_bytes)
            env = _backup_env(storage)
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump):
                        with mock.patch("subprocess.run") as run_mock:
                            run_mock.return_value = mock.Mock(returncode=0, stdout=stdout + "\n", stderr="")
                            backup.run_backup("fixture", output, quiesced=True)
            data = json.loads(manifest.manifest_path(output).read_text(encoding="utf-8"))
            self.assertEqual(set(data["objects"]), {key})
            self.assertEqual(data["reconciliation"]["referenced"], 1)
            self.assertEqual(data["reconciliation"]["present"], 1)
            restored = Path(tmp) / "restored"
            restored.mkdir()
            restore.restore_objects(output, data, restored)
            self.assertEqual((restored / key).read_bytes(), payload_bytes)

    def test_feed_image_and_video_are_inventoried_and_restored(self) -> None:
        media = {
            "feed/11111111-1111-1111-1111-111111111111.png": ("image/png", b"feed image"),
            "feed/22222222-2222-2222-2222-222222222222.mp4": ("video/mp4", b"feed video"),
        }
        note_key = "notes/33333333-3333-3333-3333-333333333333.jpg"
        note_bytes = b"note image"
        cover_key = "avatars/44444444-4444-4444-4444-444444444444.jpg"
        cover_bytes = b"cover image"
        inventory = sqlite3.connect(":memory:")
        self.addCleanup(inventory.close)
        inventory.executescript(
            """
            CREATE TABLE message_attachments (storage_key TEXT);
            CREATE TABLE users (avatar_url TEXT, cover_url TEXT);
            CREATE TABLE conversations (avatar_url TEXT, wallpaper_image_key TEXT);
            CREATE TABLE public_images (storage_key TEXT, mime_type TEXT);
            CREATE TABLE account_notes (image_key TEXT);
            CREATE TABLE pending_presigned_uploads (storage_key TEXT);
            """
        )
        inventory.execute("INSERT INTO users (cover_url) VALUES (?)", ("/api/v1/files/" + cover_key,))
        inventory.executemany(
            "INSERT INTO public_images (storage_key, mime_type) VALUES (?, ?)",
            [(key, mime_type) for key, (mime_type, _) in media.items()],
        )
        inventory.execute("INSERT INTO account_notes (image_key) VALUES (?)", (note_key,))

        def query_inventory(argv: list[str], **_kwargs: object) -> subprocess.CompletedProcess:
            # Execute the SELECT inside PostgreSQL's COPY wrapper against the fixture.
            select = argv[-1].strip().removeprefix("COPY (").removesuffix(") TO STDOUT;")
            stdout = "".join(f"{key}\n" for (key,) in inventory.execute(select))
            return subprocess.CompletedProcess(argv, 0, stdout=stdout)

        with tempfile.TemporaryDirectory() as tmp:
            output = Path(tmp) / "backup"
            storage = Path(tmp) / "uploads"
            restored = Path(tmp) / "restored"
            (storage / "feed").mkdir(parents=True)
            (storage / "notes").mkdir(parents=True)
            for key, (_, content) in media.items():
                (storage / key).write_bytes(content)
            (storage / note_key).write_bytes(note_bytes)
            (storage / "avatars").mkdir()
            (storage / cover_key).write_bytes(cover_bytes)

            with (
                mock.patch.dict(os.environ, _backup_env(storage)),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                mock.patch.object(backup.subprocess, "run", side_effect=query_inventory),
            ):
                backup.run_backup("fixture", output, quiesced=True)

            manifest_file = manifest.manifest_path(output)
            data = manifest.load_manifest(manifest_file)
            expected_objects = set(media) | {note_key, cover_key}
            self.assertEqual(set(data["objects"]), expected_objects)
            self.assertEqual(data["reconciliation"], {"referenced": 4, "present": 4, "missing": []})

            with (
                mock.patch.dict(os.environ, {
                    "RESTORE_DB_USER": "nexachat",
                    "RESTORE_STORAGE_ROOT": str(restored),
                }),
                mock.patch.object(restore, "assert_empty_database"),
                mock.patch.object(restore, "restore_database"),
            ):
                restore.run_restore(
                    manifest_file, "nexachat_restore_fixture", require_empty=False, verify_only=False
                )
            for key, (_, content) in media.items():
                self.assertEqual((restored / key).read_bytes(), content)
            self.assertEqual((restored / note_key).read_bytes(), note_bytes)
            self.assertEqual((restored / cover_key).read_bytes(), cover_bytes)

    def test_distinct_canonical_keys_do_not_overwrite_backup_objects(self) -> None:
        # Flattening slash to "__" is not injective. Both paths are accepted
        # by the storage-key contract and contain different real fixture bytes.
        objects = {
            "attachments/a__b/c.bin": b"first-object",
            "attachments/a/b__c.bin": b"second-object",
        }
        self.assertTrue(all(manifest.is_canonical_storage_key(key) for key in objects))
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output, storage, restored = root / "backup", root / "uploads", root / "restored"
            for key, content in objects.items():
                source = storage / key
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_bytes(content)
            with (
                mock.patch.dict(os.environ, _backup_env(storage)),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "query_referenced_keys_psql", return_value=set(objects)),
                mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
            ):
                backup.run_backup("fixture", output, quiesced=True)
            self.assertTrue(manifest.complete_marker_path(output).is_file())
            data = manifest.load_manifest(manifest.manifest_path(output))
            # Previously the backup marked 2/2 captured but one file had
            # overwritten the other. Verify real hashes, then restore bytes.
            restore.verify_manifest_hashes(output, data)
            self.assertEqual(len({m["backup_name"] for m in data["objects"].values()}), 2)
            restore.restore_objects(output, data, restored)
            for key, content in objects.items():
                self.assertEqual((restored / key).read_bytes(), content)

    def test_unexpected_duplicate_destination_fails_closed(self) -> None:
        objects = {"attachments/one.bin", "attachments/two.bin"}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output, storage = root / "backup", root / "uploads"
            for key in objects:
                source = storage / key
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_bytes(key.encode())
            with (
                mock.patch.dict(os.environ, _backup_env(storage)),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "query_referenced_keys_psql", return_value=objects),
                mock.patch.object(backup, "object_backup_name", return_value="duplicate"),
                mock.patch.object(backup, "run_pg_dump") as dump,
            ):
                with self.assertRaisesRegex(SystemExit, "Duplicate object backup destination"):
                    backup.run_backup("fixture", output, quiesced=True)
            dump.assert_not_called()
            self.assertFalse(manifest.complete_marker_path(output).exists())
            self.assertFalse(manifest.manifest_path(output).exists())

    def test_unresolved_local_reference_fails_inventory(self) -> None:
        db = {
            "host": "localhost",
            "port": "5433",
            "database": "nexachat",
            "user": "nexachat",
            "password": "local-only",
        }
        stdout = "/api/v1/files/../secret\n"
        with mock.patch.dict(os.environ, {"BACKUP_PG_CONTAINER": "fake-db"}, clear=False):
            with mock.patch("subprocess.run") as run_mock:
                run_mock.return_value = mock.Mock(returncode=0, stdout=stdout, stderr="")
                with self.assertRaises(SystemExit) as ctx:
                    backup.query_referenced_keys_psql(db)
        self.assertIn("Unresolved", str(ctx.exception))


def _backup_env(storage: Path) -> dict[str, str]:
    return {
        "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
        "BACKUP_DB_USER": "nexachat",
        "BACKUP_DB_PASSWORD": "local-only",
        "NEXACHAT_STORAGE_PROVIDER": "local",
        "NEXACHAT_STORAGE_ROOT": str(storage),
        "BACKUP_PG_CONTAINER": "fake-db",
    }


def _successful_dump(_db: dict[str, str], dest: Path) -> dict[str, int]:
    dest.parent.mkdir(parents=True, exist_ok=True)
    dest.write_bytes(b"-- synthetic dump\n")
    return {"pg_dump_client_major": 18, "pg_server_major": 16}


def _snapshot(root: Path) -> dict[str, bytes]:
    return {
        path.relative_to(root).as_posix(): path.read_bytes()
        for path in root.rglob("*")
        if path.is_file()
    }


class BackupDbUrlSslTest(unittest.TestCase):
    """I-H1: TLS query parameters in the DB URL must survive parsing."""

    def test_parse_db_config_keeps_ssl_query_params(self) -> None:
        env = {
            "BACKUP_DB_URL": (
                "jdbc:postgresql://db.example.supabase.co:5432/nexachat"
                "?sslmode=require&sslrootcert=%2Fetc%2Fssl%2Fca.pem"
            ),
            "BACKUP_DB_USER": "u",
            "BACKUP_DB_PASSWORD": "p",
        }
        with mock.patch.dict(os.environ, env, clear=True):
            db = backup.parse_db_config()
        self.assertEqual(db["host"], "db.example.supabase.co")
        self.assertEqual(db["database"], "nexachat")
        self.assertEqual(db["sslmode"], "require")
        self.assertEqual(db["sslrootcert"], "/etc/ssl/ca.pem")

    def test_parse_db_config_without_query_has_no_ssl_keys(self) -> None:
        env = {
            "BACKUP_DB_URL": "postgresql://u:p@localhost:5432/nexachat",
            "BACKUP_DB_USER": "u",
            "BACKUP_DB_PASSWORD": "p",
        }
        with mock.patch.dict(os.environ, env, clear=True):
            db = backup.parse_db_config()
        self.assertNotIn("sslmode", db)
        self.assertNotIn("sslrootcert", db)

    def test_docker_pg_env_carries_sslmode_and_rootcert(self) -> None:
        db = {"password": "pw", "sslmode": "verify-full", "sslrootcert": "/ca.pem"}
        env = backup.docker_pg_env(db)
        self.assertEqual(env["PGPASSWORD"], "pw")
        self.assertEqual(env["PGSSLMODE"], "verify-full")
        self.assertEqual(env["PGSSLROOTCERT"], "/ca.pem")

    def test_docker_pg_env_omits_ssl_vars_when_absent(self) -> None:
        env = backup.docker_pg_env({"password": "pw"})
        self.assertEqual(env["PGPASSWORD"], "pw")
        self.assertNotIn("PGSSLMODE", env)
        self.assertNotIn("PGSSLROOTCERT", env)

    def test_docker_pg_tool_command_forwards_sslmode_env_without_password_on_argv(self) -> None:
        db = {
            "host": "h",
            "port": "5432",
            "database": "d",
            "user": "u",
            "password": "never-on-argv-pw",
            "sslmode": "require",
            "sslrootcert": "/ca.pem",
        }
        cmd = backup.build_docker_pg_tool_command("postgres:18", "psql", db, "host.docker.internal")
        flags = [cmd[i + 1] for i, tok in enumerate(cmd) if tok == "-e"]
        self.assertIn("PGPASSWORD", flags)
        self.assertIn("PGSSLMODE", flags)
        self.assertIn("PGSSLROOTCERT", flags)
        for token in cmd:
            self.assertNotIn("never-on-argv-pw", token)

    def test_docker_pg_tool_command_mounts_existing_sslrootcert_into_container(self) -> None:
        with tempfile.NamedTemporaryFile(suffix=".crt") as cert:
            db = {
                "host": "h",
                "port": "5432",
                "database": "d",
                "user": "u",
                "password": "pw",
                "sslmode": "verify-full",
                "sslrootcert": cert.name,
            }
            env = backup.docker_pg_env(db)
            cmd = backup.build_docker_pg_tool_command("postgres:18", "psql", db, "h")
        self.assertEqual(env["PGSSLROOTCERT"], "/run/pg-sslrootcert.crt")
        self.assertIn(f"{Path(cert.name).resolve()}:/run/pg-sslrootcert.crt:ro", cmd)

    def test_query_referenced_keys_psql_includes_account_notes_image_key(self) -> None:
        db = {"host": "h", "port": "5432", "database": "d", "user": "u", "password": "pw"}
        proc = mock.Mock(returncode=0, stdout="notes/11111111-1111-1111-1111-111111111111.jpg\n", stderr="")
        with mock.patch("subprocess.run", return_value=proc) as run_mock:
            keys = backup.query_referenced_keys_psql(db)
        self.assertEqual(keys, {"notes/11111111-1111-1111-1111-111111111111.jpg"})
        argv = run_mock.call_args[0][0]
        self.assertIn("account_notes", argv[-1])
        self.assertIn("image_key", argv[-1])
        self.assertIn("pending_presigned_uploads", argv[-1])
        self.assertIn("storage_key FROM pending_presigned_uploads", argv[-1])
        self.assertIn("wallpaper_image_key FROM conversations", argv[-1])


class _FakeClientError(Exception):
    def __init__(self, response: dict) -> None:
        super().__init__(str(response))
        self.response = response


def _install_fake_boto(recorder: dict, get_object_side_effect=None) -> mock._patch:
    """Install fake boto3/botocore modules so S3 paths are testable offline."""
    boto3 = types.ModuleType("boto3")
    botocore = types.ModuleType("botocore")
    botocore_config = types.ModuleType("botocore.config")
    botocore_exceptions = types.ModuleType("botocore.exceptions")

    class Config:
        def __init__(self, **kwargs) -> None:
            recorder["config"] = kwargs

    botocore_config.Config = Config  # type: ignore[attr-defined]
    botocore_exceptions.ClientError = _FakeClientError  # type: ignore[attr-defined]

    def client(service, **kwargs):
        recorder["service"] = service
        recorder["client_kwargs"] = kwargs
        fake_client = mock.Mock()
        if get_object_side_effect is not None:
            fake_client.get_object.side_effect = get_object_side_effect
        else:
            fake_client.get_object.return_value = {"Body": io.BytesIO(b"object-bytes")}
        return fake_client

    boto3.client = client  # type: ignore[attr-defined]
    botocore.config = botocore_config  # type: ignore[attr-defined]
    botocore.exceptions = botocore_exceptions  # type: ignore[attr-defined]
    return mock.patch.dict(
        sys.modules,
        {
            "boto3": boto3,
            "botocore": botocore,
            "botocore.config": botocore_config,
            "botocore.exceptions": botocore_exceptions,
        },
    )


class BackupS3Test(unittest.TestCase):
    """I-H1: S3 copy must honour region, path-style access, and ClientError mapping."""

    def _s3_env(self, **extra: str) -> dict[str, str]:
        env = {
            "NEXACHAT_STORAGE_S3_ENDPOINT": "https://s3.example.test",
            "NEXACHAT_STORAGE_S3_BUCKET": "bucket",
            "NEXACHAT_STORAGE_S3_ACCESS_KEY_ID": "ak",
            "NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY": "sk",
        }
        env.update(extra)
        return env

    def test_copy_s3_object_uses_region_and_path_style(self) -> None:
        recorder: dict = {}
        with _install_fake_boto(recorder):
            with mock.patch.dict(
                os.environ,
                self._s3_env(
                    NEXACHAT_STORAGE_S3_REGION="eu-central-1",
                    NEXACHAT_STORAGE_S3_PATH_STYLE_ACCESS="true",
                ),
                clear=False,
            ):
                with tempfile.TemporaryDirectory() as tmp:
                    dest = Path(tmp) / "obj"
                    size = backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", dest)
                    self.assertEqual(size, len(b"object-bytes"))
                    self.assertEqual(dest.read_bytes(), b"object-bytes")
        self.assertEqual(recorder["client_kwargs"]["region_name"], "eu-central-1")
        self.assertEqual(recorder["config"]["signature_version"], "s3v4")
        self.assertEqual(recorder["config"]["s3"], {"addressing_style": "path"})

    def test_copy_s3_object_defaults_to_auto_region_and_path_style(self) -> None:
        recorder: dict = {}
        with _install_fake_boto(recorder):
            with mock.patch.dict(os.environ, self._s3_env(AWS_REGION="us-east-1"), clear=False):
                with tempfile.TemporaryDirectory() as tmp:
                    backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", Path(tmp) / "obj")
        self.assertEqual(recorder["client_kwargs"]["region_name"], "us-east-1")
        self.assertEqual(recorder["config"]["s3"], {"addressing_style": "path"})

    def test_copy_s3_object_allows_virtual_host_style_when_explicitly_disabled(self) -> None:
        recorder: dict = {}
        with _install_fake_boto(recorder):
            with mock.patch.dict(
                os.environ,
                self._s3_env(NEXACHAT_STORAGE_S3_PATH_STYLE_ACCESS="false"),
                clear=False,
            ):
                with tempfile.TemporaryDirectory() as tmp:
                    backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", Path(tmp) / "obj")
        self.assertNotIn("s3", recorder["config"])

    def test_copy_s3_object_falls_back_to_auto_region(self) -> None:
        recorder: dict = {}
        with _install_fake_boto(recorder):
            with mock.patch.dict(os.environ, self._s3_env(), clear=False):
                with tempfile.TemporaryDirectory() as tmp:
                    backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", Path(tmp) / "obj")
        self.assertEqual(recorder["client_kwargs"]["region_name"], "auto")

    def test_copy_s3_object_maps_404_client_error_to_file_not_found(self) -> None:
        recorder: dict = {}
        not_found = _FakeClientError(
            {"Error": {"Code": "NoSuchKey"}, "ResponseMetadata": {"HTTPStatusCode": 404}}
        )
        with _install_fake_boto(recorder, get_object_side_effect=not_found):
            with mock.patch.dict(os.environ, self._s3_env(), clear=False):
                with tempfile.TemporaryDirectory() as tmp:
                    with self.assertRaises(FileNotFoundError):
                        backup.copy_s3_object("attachments/missing.txt", Path(tmp) / "obj")

    def test_copy_s3_object_maps_other_client_errors_to_system_exit(self) -> None:
        recorder: dict = {}
        denied = _FakeClientError(
            {"Error": {"Code": "AccessDenied"}, "ResponseMetadata": {"HTTPStatusCode": 403}}
        )
        with _install_fake_boto(recorder, get_object_side_effect=denied):
            with mock.patch.dict(os.environ, self._s3_env(), clear=False):
                with tempfile.TemporaryDirectory() as tmp:
                    with self.assertRaises(SystemExit) as ctx:
                        backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", Path(tmp) / "obj")
        self.assertIn("AccessDenied", str(ctx.exception))

    def test_copy_s3_object_streams_chunks_and_closes_body_and_client(self) -> None:
        recorder: dict = {}
        payload = b"A" * (65536 + 123)

        class TrackingBody:
            def __init__(self, data: bytes) -> None:
                self._buf = io.BytesIO(data)
                self.read_sizes: list[int | None] = []
                self.closed = False

            def read(self, amt: int | None = None) -> bytes:
                self.read_sizes.append(amt)
                return self._buf.read(amt)

            def close(self) -> None:
                self.closed = True

        body = TrackingBody(payload)
        with _install_fake_boto(recorder):
            original_client_factory = sys.modules["boto3"].client
            created_clients = []

            def counting_client(service, **kwargs):
                client = original_client_factory(service, **kwargs)
                client.get_object.side_effect = None
                client.get_object.return_value = {"Body": body}
                created_clients.append(client)
                return client

            sys.modules["boto3"].client = counting_client  # type: ignore[attr-defined]
            with mock.patch.dict(os.environ, self._s3_env(), clear=False):
                with tempfile.TemporaryDirectory() as tmp:
                    dest = Path(tmp) / "obj"
                    size = backup.copy_s3_object("attachments/22222222-2222-2222-2222-222222222222.txt", dest)
                    self.assertEqual(size, len(payload))
                    self.assertEqual(dest.read_bytes(), payload)
        self.assertTrue(body.closed)
        self.assertGreaterEqual(len(body.read_sizes), 2)
        self.assertTrue(all(s == 65536 for s in body.read_sizes))
        created_clients[0].close.assert_called_once()

    def test_capture_staged_reuses_single_s3_client_for_all_objects(self) -> None:
        recorder: dict = {}
        keys = {
            "attachments/11111111-1111-1111-1111-111111111111.txt",
            "attachments/22222222-2222-2222-2222-222222222222.txt",
        }
        with _install_fake_boto(recorder):
            original_client_factory = sys.modules["boto3"].client
            created_clients = []

            def counting_client(service, **kwargs):
                client = original_client_factory(service, **kwargs)
                client.get_object.side_effect = lambda **kw: {"Body": io.BytesIO(kw["Key"].encode("utf-8"))}
                created_clients.append(client)
                return client

            sys.modules["boto3"].client = counting_client  # type: ignore[attr-defined]
            env = {
                **self._s3_env(),
                "BACKUP_DB_URL": "jdbc:postgresql://localhost:5433/nexachat_v12_backup_src",
                "BACKUP_DB_USER": "nexachat",
                "BACKUP_DB_PASSWORD": "local-only",
                "NEXACHAT_STORAGE_PROVIDER": "s3",
            }
            with mock.patch.dict(os.environ, env, clear=False):
                with mock.patch.object(backup, "active_writers", return_value=0):
                    with mock.patch.object(backup, "query_referenced_keys_psql", return_value=keys):
                        with mock.patch.object(backup, "run_pg_dump", side_effect=lambda db, p: (p.write_bytes(b"dump"), {"pg_dump": "17"})[1]):
                            with tempfile.TemporaryDirectory() as tmp:
                                payload, total_bytes, count = backup.capture_staged("test", Path(tmp) / "stage")
                                self.assertEqual(count, 2)
                                self.assertEqual(total_bytes, sum(len(k.encode("utf-8")) for k in keys) + len(b"dump"))
                                self.assertEqual(set(payload["objects"].keys()), keys)
        self.assertEqual(len(created_clients), 1)
        created_clients[0].close.assert_called_once()


_AZURE_TEST_KEY_BYTES = b"synthetic-azure-fixture-key"
_AZURE_TEST_KEY_B64 = base64.b64encode(_AZURE_TEST_KEY_BYTES).decode("ascii")
_AZURE_TEST_KEY = "attachments/11111111-1111-1111-1111-111111111111.png"
_LEGACY_S3_ENV = {
    "NEXACHAT_STORAGE_S3_ENDPOINT": "https://legacy.storage.example",
    "NEXACHAT_STORAGE_S3_BUCKET": "legacy-bucket",
    "NEXACHAT_STORAGE_S3_ACCESS_KEY_ID": "legacy-access-key",
    "NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY": "legacy-secret-key",
    "NEXACHAT_STORAGE_S3_REGION": "ap-southeast-1",
}


def _azure_env(**extra: str) -> dict[str, str]:
    env = {
        "NEXACHAT_STORAGE_PROVIDER": "azure",
        "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME": "testacct",
        "NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY": _AZURE_TEST_KEY_B64,
        "NEXACHAT_STORAGE_AZURE_CONTAINER": "nexachat-uploads",
    }
    env.update(extra)
    return env


def _azure_config(endpoint: str = "https://testacct.blob.core.windows.net") -> backup.AzureStorageConfig:
    parsed = urlparse(endpoint)
    path = parsed.path
    return backup.AzureStorageConfig(
        account_name="testacct",
        container="nexachat-uploads",
        endpoint=endpoint.rstrip("/"),
        base_path="" if path in {"", "/"} else path,
        decoded_key=base64.b64decode(_AZURE_TEST_KEY_B64),
    )


class _AzureStubServer:
    """Minimal local Azure Blob endpoint capturing raw request path and headers."""

    def __init__(self, responder) -> None:
        self.requests: list[dict[str, object]] = []
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self) -> None:  # noqa: N802
                outer.requests.append(
                    {
                        "path": self.path,
                        "headers": {k.lower(): v for k, v in self.headers.items()},
                    }
                )
                status, headers, body = responder(self.path, self.headers)
                self.send_response(status)
                self.send_header("Content-Length", str(len(body)))
                for name, value in headers.items():
                    self.send_header(name, value)
                self.end_headers()
                if body:
                    self.wfile.write(body)

            def log_message(self, format: str, *args: object) -> None:
                return

        self._server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self._thread = threading.Thread(target=self._server.serve_forever, daemon=True)

    @property
    def endpoint(self) -> str:
        host, port = self._server.server_address[:2]
        return f"http://{host}:{port}"

    def __enter__(self) -> "_AzureStubServer":
        self._thread.start()
        return self

    def __exit__(self, *exc: object) -> None:
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(5)


class AzureStorageConfigTest(unittest.TestCase):
    def test_storage_kind_accepts_local_s3_and_azure(self) -> None:
        for provider in ("local", "s3", "azure", " Azure "):
            with self.subTest(provider=provider):
                with mock.patch.dict(os.environ, {"NEXACHAT_STORAGE_PROVIDER": provider}, clear=True):
                    self.assertEqual(backup.storage_kind(), provider.strip().lower())
        with mock.patch.dict(os.environ, {"NEXACHAT_STORAGE_PROVIDER": "gcs"}, clear=True):
            with self.assertRaises(SystemExit) as ctx:
                backup.storage_kind()
        self.assertEqual(str(ctx.exception), "NEXACHAT_STORAGE_PROVIDER must be local, s3 or azure.")

    def test_load_azure_config_requires_account_key_and_container(self) -> None:
        with mock.patch.dict(os.environ, {}, clear=True):
            with self.assertRaises(SystemExit) as ctx:
                backup.load_azure_config()
        message = str(ctx.exception)
        for name in (
            "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME",
            "NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY",
            "NEXACHAT_STORAGE_AZURE_CONTAINER",
        ):
            self.assertIn(name, message)

    def test_load_azure_config_rejects_non_base64_key_without_echoing_it(self) -> None:
        bad = "not-base64-secret-value!!"
        env = _azure_env(NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY=bad)
        with mock.patch.dict(os.environ, env, clear=True):
            with self.assertRaises(SystemExit) as ctx:
                backup.load_azure_config()
        self.assertIn("valid Base64", str(ctx.exception))
        self.assertNotIn(bad, str(ctx.exception))

    def test_load_azure_config_defaults_endpoint_and_hides_key_in_repr(self) -> None:
        with mock.patch.dict(os.environ, _azure_env(), clear=True):
            config = backup.load_azure_config()
        self.assertEqual(config.account_name, "testacct")
        self.assertEqual(config.container, "nexachat-uploads")
        self.assertEqual(config.endpoint, "https://testacct.blob.core.windows.net")
        self.assertEqual(config.base_path, "")
        self.assertEqual(config.decoded_key, _AZURE_TEST_KEY_BYTES)
        self.assertNotIn(_AZURE_TEST_KEY_B64, repr(config))
        self.assertNotIn(_AZURE_TEST_KEY_BYTES.decode("ascii"), repr(config))

    def test_load_azure_config_custom_endpoint_base_path(self) -> None:
        env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT="http://127.0.0.1:10000/devstoreaccount1///")
        with mock.patch.dict(os.environ, env, clear=True):
            config = backup.load_azure_config()
        self.assertEqual(config.endpoint, "http://127.0.0.1:10000/devstoreaccount1")
        self.assertEqual(config.base_path, "/devstoreaccount1")
        url, encoded = backup.build_azure_blob_url(config, "attachments/abc.png")
        self.assertEqual(
            url,
            "http://127.0.0.1:10000/devstoreaccount1/nexachat-uploads/attachments/abc.png",
        )
        self.assertEqual(encoded, "attachments/abc.png")
        self.assertEqual(
            backup.build_azure_canonical_resource(config, encoded),
            "/testacct/devstoreaccount1/nexachat-uploads/attachments/abc.png",
        )

    def test_load_azure_config_rejects_invalid_endpoints(self) -> None:
        invalid = [
            "ftp://acct.blob.core.windows.net",
            "/relative",
            "https://user:secretpw@acct.example",
            "https://acct.example/?x=1",
            "https://acct.example/#frag",
            "https://acct.example:badport",
        ]
        for endpoint in invalid:
            with self.subTest(endpoint=endpoint):
                env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=endpoint)
                with mock.patch.dict(os.environ, env, clear=True):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.load_azure_config()
                message = str(ctx.exception)
                self.assertIn("NEXACHAT_STORAGE_AZURE_ENDPOINT", message)
                self.assertNotIn("secretpw", message)

    def test_load_azure_config_reads_account_key_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            key_file = Path(tmp) / "azure-account-key.txt"
            key_file.write_text(_AZURE_TEST_KEY_B64 + "\n", encoding="utf-8")
            env = {
                "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME": "testacct",
                "NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY_FILE": str(key_file),
                "NEXACHAT_STORAGE_AZURE_CONTAINER": "nexachat-uploads",
            }
            with mock.patch.dict(os.environ, env, clear=True):
                config = backup.load_azure_config()
        self.assertEqual(config.decoded_key, _AZURE_TEST_KEY_BYTES)

    def test_configure_logging_registers_azure_key_for_redaction(self) -> None:
        root = logging.getLogger()
        previous_handlers = root.handlers[:]
        previous_level = root.level
        try:
            with mock.patch.dict(
                os.environ, {"NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY": _AZURE_TEST_KEY_B64}, clear=True
            ):
                backup.configure_logging()
            formatter = root.handlers[0].formatter
            assert formatter is not None
            record = logging.LogRecord(
                "x", logging.INFO, "", 0, f"leaked {_AZURE_TEST_KEY_B64}", (), None
            )
            with self.assertRaises(RuntimeError):
                formatter.format(record)
        finally:
            root.handlers[:] = previous_handlers
            root.setLevel(previous_level)


class AzureStorageSigningTest(unittest.TestCase):
    def test_shared_key_string_to_sign_and_authorization_matches_server_vector(self) -> None:
        config = _azure_config()
        url, encoded = backup.build_azure_blob_url(config, _AZURE_TEST_KEY)
        self.assertEqual(
            url,
            "https://testacct.blob.core.windows.net/nexachat-uploads/"
            "attachments/11111111-1111-1111-1111-111111111111.png",
        )
        self.assertEqual(encoded, _AZURE_TEST_KEY)
        resource = backup.build_azure_canonical_resource(config, encoded)
        self.assertEqual(
            resource,
            "/testacct/nexachat-uploads/attachments/11111111-1111-1111-1111-111111111111.png",
        )
        date = "Tue, 22 Dec 2026 12:00:00 GMT"
        headers = backup.build_azure_request_headers(config, "GET", resource, xms_date=date)
        self.assertEqual(headers["x-ms-date"], date)
        self.assertEqual(headers["x-ms-version"], "2023-11-03")
        # Cross-checked against AzureBlobStorageService.buildSharedKeyAuthorization.
        expected_signature = (
            "0EJGNkTVGQ3awdapmxco"
            "IOF8PnyTWEt64suV8MxAv1Q="
        )
        self.assertEqual(
            headers["Authorization"],
            "SharedKey testacct:" + expected_signature,
        )
        self.assertNotIn(_AZURE_TEST_KEY_B64, str(headers))
        self.assertNotIn(_AZURE_TEST_KEY_BYTES.decode("ascii"), str(headers))
        expected_sts = (
            "GET\n\n\n\n\n\n\n\n\n\n\n\n"
            f"x-ms-date:{date}\n"
            "x-ms-version:2023-11-03\n"
            f"{resource}"
        )
        self.assertEqual(
            backup.build_azure_string_to_sign(
                "GET", resource, {"x-ms-date": date, "x-ms-version": "2023-11-03"}
            ),
            expected_sts,
        )

    def test_canonical_headers_sort_case_insensitively_and_flatten_newlines(self) -> None:
        sts = backup.build_azure_string_to_sign(
            "get",
            "/acct/container/key",
            {
                "X-Ms-Version": "2023-11-03",
                "x-ms-date": " Tue, 22 Dec 2026 12:00:00 GMT ",
                "x-ms-meta-note": "a\nb\rc",
            },
        )
        self.assertTrue(sts.startswith("GET\n\n\n\n\n\n\n\n\n\n\n\n"))
        self.assertIn(
            "x-ms-date:Tue, 22 Dec 2026 12:00:00 GMT\n"
            "x-ms-meta-note:a b c\n"
            "x-ms-version:2023-11-03\n"
            "/acct/container/key",
            sts,
        )

    def test_special_key_segments_are_percent_encoded_like_uri_path(self) -> None:
        config = _azure_config()
        url, encoded = backup.build_azure_blob_url(config, "attachments/a b/c#d?.png")
        self.assertEqual(encoded, "attachments/a%20b/c%23d%3F.png")
        self.assertEqual(
            url, f"https://testacct.blob.core.windows.net/nexachat-uploads/{encoded}"
        )
        self.assertEqual(
            backup.build_azure_canonical_resource(config, encoded),
            f"/testacct/nexachat-uploads/{encoded}",
        )
        unicode_url, unicode_encoded = backup.build_azure_blob_url(
            config, "attachments/файл.png"
        )
        self.assertEqual(unicode_encoded, "attachments/%D1%84%D0%B0%D0%B9%D0%BB.png")
        self.assertTrue(unicode_url.endswith(unicode_encoded))

    def test_non_canonical_key_is_rejected_before_network(self) -> None:
        config = _azure_config()
        bad_key = "../escape"
        with mock.patch("urllib.request.urlopen") as urlopen_mock:
            with self.assertRaises(ValueError):
                backup.copy_azure_object(bad_key, Path("unused"), config=config)
        urlopen_mock.assert_not_called()


class AzureCopyTest(unittest.TestCase):
    def test_copy_azure_object_streams_bytes_and_signs_request(self) -> None:
        key = _AZURE_TEST_KEY
        payload = b"A" * (65536 + 123)
        with _AzureStubServer(lambda _path, _headers: (200, {"Content-Type": "image/png"}, payload)) as server:
            env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=server.endpoint + "/")
            with mock.patch.dict(os.environ, env, clear=True):
                with tempfile.TemporaryDirectory() as tmp:
                    dest = Path(tmp) / "obj.bin"
                    size = backup.copy_azure_object(key, dest)
                    self.assertEqual(size, len(payload))
                    self.assertEqual(dest.read_bytes(), payload)
                    self.assertEqual(manifest.sha256_file(dest), manifest.sha256_bytes(payload))
            self.assertEqual(len(server.requests), 1)
            request = server.requests[0]
            headers = request["headers"]
            assert isinstance(headers, dict)
            self.assertEqual(request["path"], f"/nexachat-uploads/{key}")
            self.assertEqual(headers["x-ms-version"], "2023-11-03")
            self.assertTrue(headers["x-ms-date"].endswith(" GMT"))
            self.assertTrue(headers["authorization"].startswith("SharedKey testacct:"))
            canonical_resource = f"/testacct/nexachat-uploads/{key}"
            sts = backup.build_azure_string_to_sign(
                "GET",
                canonical_resource,
                {
                    "x-ms-date": headers["x-ms-date"],
                    "x-ms-version": headers["x-ms-version"],
                },
            )
            expected_signature = base64.b64encode(
                hmac.new(_AZURE_TEST_KEY_BYTES, sts.encode("utf-8"), hashlib.sha256).digest()
            ).decode("ascii")
            self.assertEqual(
                headers["authorization"], f"SharedKey testacct:{expected_signature}"
            )

    def test_copy_azure_object_custom_endpoint_base_path_and_special_key(self) -> None:
        key = "attachments/a b#c?.png"
        with _AzureStubServer(lambda _path, _headers: (200, {}, b"special-key-bytes")) as server:
            env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=server.endpoint + "/devstoreaccount1")
            with mock.patch.dict(os.environ, env, clear=True):
                with tempfile.TemporaryDirectory() as tmp:
                    dest = Path(tmp) / "obj.bin"
                    size = backup.copy_azure_object(key, dest)
                    self.assertEqual(size, len(b"special-key-bytes"))
                    self.assertEqual(dest.read_bytes(), b"special-key-bytes")
            request = server.requests[0]
            headers = request["headers"]
            assert isinstance(headers, dict)
            self.assertEqual(
                request["path"],
                "/devstoreaccount1/nexachat-uploads/attachments/a%20b%23c%3F.png",
            )
            canonical_resource = (
                "/testacct/devstoreaccount1/nexachat-uploads/attachments/a%20b%23c%3F.png"
            )
            sts = backup.build_azure_string_to_sign(
                "GET",
                canonical_resource,
                {
                    "x-ms-date": headers["x-ms-date"],
                    "x-ms-version": headers["x-ms-version"],
                },
            )
            expected_signature = base64.b64encode(
                hmac.new(_AZURE_TEST_KEY_BYTES, sts.encode("utf-8"), hashlib.sha256).digest()
            ).decode("ascii")
            self.assertEqual(
                headers["authorization"], f"SharedKey testacct:{expected_signature}"
            )

    def test_copy_azure_object_404_maps_to_file_not_found(self) -> None:
        xml = b"<?xml version=\"1.0\"?><Error><Code>BlobNotFound</Code></Error>"
        with _AzureStubServer(lambda _path, _headers: (404, {"Content-Type": "application/xml"}, xml)) as server:
            env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=server.endpoint)
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp) / "missing.bin"
                with mock.patch.dict(os.environ, env, clear=True):
                    with self.assertRaises(FileNotFoundError) as ctx:
                        backup.copy_azure_object(_AZURE_TEST_KEY, dest)
                self.assertEqual(ctx.exception.args[0], _AZURE_TEST_KEY)
                self.assertFalse(dest.exists())

    def test_copy_azure_object_403_reports_status_and_code_without_secrets(self) -> None:
        secret_marker = _AZURE_TEST_KEY_B64
        body = (
            "<Error><Code>AuthenticationFailed</Code>"
            f"<Message>signature mismatch for {secret_marker}</Message></Error>"
        ).encode("utf-8")
        with _AzureStubServer(lambda _path, _headers: (403, {"Content-Type": "application/xml"}, body)) as server:
            env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=server.endpoint)
            with tempfile.TemporaryDirectory() as tmp:
                dest = Path(tmp) / "denied.bin"
                with mock.patch.dict(os.environ, env, clear=True):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.copy_azure_object(_AZURE_TEST_KEY, dest)
                message = str(ctx.exception)
                self.assertIn("403", message)
                self.assertIn("AuthenticationFailed", message)
                self.assertNotIn(secret_marker, message)
                self.assertNotIn("signature mismatch", message)
                self.assertFalse(dest.exists())

    def test_copy_azure_object_500_without_error_code_reports_status(self) -> None:
        with _AzureStubServer(lambda _path, _headers: (500, {}, b"upstream failed")) as server:
            env = _azure_env(NEXACHAT_STORAGE_AZURE_ENDPOINT=server.endpoint)
            with tempfile.TemporaryDirectory() as tmp:
                with mock.patch.dict(os.environ, env, clear=True):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.copy_azure_object(_AZURE_TEST_KEY, Path(tmp) / "obj")
                self.assertIn("HTTP 500", str(ctx.exception))

    def test_copy_azure_object_streams_in_64k_chunks_and_closes_response(self) -> None:
        key = _AZURE_TEST_KEY
        chunks = [b"x" * 65536, b"y" * 17, b""]

        class FakeResponse:
            status = 200

            def __init__(self) -> None:
                self.read_sizes: list[int | None] = []
                self.closed = False

            def read(self, amt: int | None = None) -> bytes:
                self.read_sizes.append(amt)
                return chunks.pop(0)

            def close(self) -> None:
                self.closed = True

        response = FakeResponse()
        with tempfile.TemporaryDirectory() as tmp:
            dest = Path(tmp) / "obj.bin"
            with mock.patch.dict(os.environ, _azure_env(), clear=True):
                with mock.patch("urllib.request.urlopen", return_value=response) as open_mock:
                    size = backup.copy_azure_object(key, dest)
            self.assertEqual(size, 65536 + 17)
            self.assertEqual(dest.read_bytes(), b"x" * 65536 + b"y" * 17)
            self.assertTrue(response.closed)
            self.assertGreaterEqual(len(response.read_sizes), 2)
            self.assertTrue(all(amount == 65536 for amount in response.read_sizes))
            request = open_mock.call_args.args[0]
            self.assertEqual(request.get_method(), "GET")
            self.assertEqual(open_mock.call_args.kwargs["timeout"], 60.0)

    def test_copy_azure_object_guards_read_errors_and_closes_response(self) -> None:
        for failure in (OSError("reset"), http.client.IncompleteRead(b"partial")):

            class FailingResponse:
                status = 200

                def __init__(self) -> None:
                    self.closed = False

                def read(self, amt: int | None = None) -> bytes:
                    raise failure

                def close(self) -> None:
                    self.closed = True

            response = FailingResponse()
            with self.subTest(failure=type(failure).__name__):
                with tempfile.TemporaryDirectory() as tmp:
                    with mock.patch.dict(os.environ, _azure_env(), clear=True):
                        with mock.patch("urllib.request.urlopen", return_value=response):
                            with self.assertRaises(SystemExit) as ctx:
                                backup.copy_azure_object(_AZURE_TEST_KEY, Path(tmp) / "obj")
                    self.assertIn("read failed", str(ctx.exception))
                    self.assertNotIn(_AZURE_TEST_KEY_B64, str(ctx.exception))
                    self.assertTrue(response.closed)

    def test_copy_azure_object_rejects_truncated_body_against_content_length(self) -> None:
        class TruncatedResponse:
            status = 200

            def __init__(self) -> None:
                self.reads = 0
                self.closed = False

            def getheader(self, name: str, default: object = None) -> object:
                if name == "Content-Length":
                    return "100"
                return default

            def read(self, amt: int | None = None) -> bytes:
                self.reads += 1
                return b"short" if self.reads == 1 else b""

            def close(self) -> None:
                self.closed = True

        response = TruncatedResponse()
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.dict(os.environ, _azure_env(), clear=True):
                with mock.patch("urllib.request.urlopen", return_value=response):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.copy_azure_object(_AZURE_TEST_KEY, Path(tmp) / "obj")
            self.assertIn("incomplete body", str(ctx.exception))
            self.assertTrue(response.closed)

    def test_copy_azure_object_maps_network_failure_without_secrets(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            with mock.patch.dict(os.environ, _azure_env(), clear=True):
                with mock.patch(
                    "urllib.request.urlopen",
                    side_effect=urllib.error.URLError("offline synthetic"),
                ):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.copy_azure_object(_AZURE_TEST_KEY, Path(tmp) / "obj")
            message = str(ctx.exception)
            self.assertIn("Azure Blob get failed", message)
            self.assertIn("offline synthetic", message)
            self.assertNotIn(_AZURE_TEST_KEY_B64, message)


class AzureCaptureFlowTest(unittest.TestCase):
    def _capture_env(self, storage: Path, **extra: str) -> dict[str, str]:
        env = _backup_env(storage)
        env.update(_azure_env())
        env.update(extra)
        return env

    def test_capture_azure_uses_legacy_s3_fallback_only_for_missing_keys(self) -> None:
        azure_objects = {
            "attachments/11111111-1111-1111-1111-111111111111.png": b"azure-attachment",
            "avatars/22222222-2222-2222-2222-222222222222.jpg": b"azure-avatar",
        }
        legacy_objects = {
            "attachments/33333333-3333-3333-3333-333333333333.txt": b"legacy-attachment",
            "avatars/44444444-4444-4444-4444-444444444444.jpg": b"legacy-avatar",
        }
        all_objects = {**azure_objects, **legacy_objects}
        azure_seen: list[str] = []
        s3_calls: list[tuple[str, str]] = []

        def fake_azure(key: str, dest: Path, config: object | None = None) -> int:
            azure_seen.append(key)
            if key not in azure_objects:
                raise FileNotFoundError(key)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(azure_objects[key])
            return len(azure_objects[key])

        def fake_s3_get(**kwargs: object) -> dict[str, object]:
            s3_calls.append((str(kwargs["Bucket"]), str(kwargs["Key"])))
            key = str(kwargs["Key"])
            if key not in legacy_objects:
                raise _FakeClientError(
                    {
                        "Error": {"Code": "NoSuchKey"},
                        "ResponseMetadata": {"HTTPStatusCode": 404},
                    }
                )
            return {"Body": io.BytesIO(legacy_objects[key])}

        recorder: dict = {}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output = root / "backup"
            storage = root / "uploads"
            restored = root / "restored"
            restored.mkdir()
            env = self._capture_env(
                storage,
                BACKUP_LEGACY_S3_FALLBACK="1",
                **_LEGACY_S3_ENV,
            )
            with _install_fake_boto(recorder, get_object_side_effect=fake_s3_get):
                base_factory = sys.modules["boto3"].client  # type: ignore[attr-defined]
                created_clients: list = []

                def counting_client(service: str, **kwargs: object) -> object:
                    client = base_factory(service, **kwargs)
                    created_clients.append(client)
                    return client

                sys.modules["boto3"].client = counting_client  # type: ignore[attr-defined]
                with (
                    mock.patch.dict(os.environ, env, clear=True),
                    mock.patch.object(backup, "active_writers", return_value=0),
                    mock.patch.object(
                        backup, "query_referenced_keys_psql", return_value=set(all_objects)
                    ),
                    mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                    mock.patch.object(backup, "copy_azure_object", side_effect=fake_azure),
                ):
                    backup.run_backup("fixture", output, quiesced=True)
                    data = manifest.load_manifest(manifest.manifest_path(output))
                    self.assertEqual(data["format_version"], manifest.FORMAT_VERSION)
                    self.assertEqual(data["storage_kind"], "azure")
                    self.assertEqual(
                        data["reconciliation"],
                        {"referenced": 4, "present": 4, "missing": []},
                    )
                    self.assertEqual(set(azure_seen), set(all_objects))
                    self.assertEqual(
                        s3_calls,
                        [("legacy-bucket", key) for key in sorted(legacy_objects)],
                    )
                    for key, content in all_objects.items():
                        entry = data["objects"][key]
                        expected_source = "azure" if key in azure_objects else "s3"
                        self.assertEqual(entry["source"], expected_source)
                        self.assertEqual(entry["size_bytes"], len(content))
                        self.assertEqual(entry["sha256"], manifest.sha256_bytes(content))
                        obj_path = output / manifest.OBJECTS_DIR / entry["backup_name"]
                        self.assertEqual(obj_path.read_bytes(), content)
                    restore.verify_manifest_hashes(output, data)
                    restore.restore_objects(output, data, restored)
                    for key, content in all_objects.items():
                        self.assertEqual((restored / key).read_bytes(), content)
                self.assertEqual(len(created_clients), 1)
                created_clients[0].close.assert_called_once()
        self.assertEqual(recorder["client_kwargs"]["endpoint_url"], "https://legacy.storage.example")
        self.assertEqual(recorder["client_kwargs"]["region_name"], "ap-southeast-1")
        self.assertEqual(recorder["config"]["s3"], {"addressing_style": "path"})

    def test_capture_azure_fallback_disabled_by_default_reports_missing(self) -> None:
        key = "attachments/33333333-3333-3333-3333-333333333333.txt"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            output = root / "backup"
            staging = root / "staging"
            env = self._capture_env(root / "uploads", **_LEGACY_S3_ENV)
            with (
                mock.patch.dict(os.environ, env, clear=True),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}),
                mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                mock.patch.object(backup, "copy_azure_object", side_effect=FileNotFoundError(key)),
                mock.patch.object(backup, "_build_s3_client") as build_s3,
            ):
                with self.assertRaises(SystemExit) as ctx:
                    backup.capture_staged("fixture", staging)
                build_s3.assert_not_called()
            self.assertIn("Referenced objects missing from storage", str(ctx.exception))
            self.assertIn(key, str(ctx.exception))
            self.assertFalse(manifest.complete_marker_path(staging).exists())
            self.assertFalse(manifest.manifest_path(staging).exists())
            self.assertFalse(output.exists())

    def test_capture_azure_fallback_missing_both_fails_closed(self) -> None:
        key = "attachments/33333333-3333-3333-3333-333333333333.txt"

        def missing_s3(**kwargs: object) -> dict[str, object]:
            raise _FakeClientError(
                {"Error": {"Code": "NoSuchKey"}, "ResponseMetadata": {"HTTPStatusCode": 404}}
            )

        recorder: dict = {}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            staging = root / "staging"
            env = self._capture_env(root / "uploads", BACKUP_LEGACY_S3_FALLBACK="1", **_LEGACY_S3_ENV)
            with _install_fake_boto(recorder, get_object_side_effect=missing_s3):
                with (
                    mock.patch.dict(os.environ, env, clear=True),
                    mock.patch.object(backup, "active_writers", return_value=0),
                    mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}),
                    mock.patch.object(backup, "run_pg_dump") as dump_mock,
                    mock.patch.object(
                        backup, "copy_azure_object", side_effect=FileNotFoundError(key)
                    ),
                ):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.capture_staged("fixture", staging)
            self.assertIn("Referenced objects missing from storage", str(ctx.exception))
            self.assertIn(key, str(ctx.exception))
            dump_mock.assert_not_called()
            self.assertFalse(manifest.complete_marker_path(staging).exists())
            self.assertFalse(manifest.manifest_path(staging).exists())

    def test_capture_azure_non_404_error_does_not_fall_back_and_closes_client(self) -> None:
        key = "attachments/33333333-3333-3333-3333-333333333333.txt"
        recorder: dict = {}
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            staging = root / "staging"
            env = self._capture_env(root / "uploads", BACKUP_LEGACY_S3_FALLBACK="1", **_LEGACY_S3_ENV)
            with _install_fake_boto(recorder) as _:
                base_factory = sys.modules["boto3"].client  # type: ignore[attr-defined]
                created_clients: list = []

                def counting_client(service: str, **kwargs: object) -> object:
                    client = base_factory(service, **kwargs)
                    created_clients.append(client)
                    return client

                sys.modules["boto3"].client = counting_client  # type: ignore[attr-defined]
                with (
                    mock.patch.dict(os.environ, env, clear=True),
                    mock.patch.object(backup, "active_writers", return_value=0),
                    mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}),
                    mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                    mock.patch.object(
                        backup,
                        "copy_azure_object",
                        side_effect=SystemExit("Azure Blob get failed: HTTP 403"),
                    ),
                ):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.capture_staged("fixture", staging)
                    self.assertIn("403", str(ctx.exception))
            self.assertEqual(len(created_clients), 1)
            # get_object must not be called on non-404 Azure errors.
            created_clients[0].get_object.assert_not_called()
            created_clients[0].close.assert_called_once()

    def test_capture_azure_fallback_enabled_without_s3_config_fails_closed(self) -> None:
        key = "attachments/33333333-3333-3333-3333-333333333333.txt"
        recorder: dict = {}
        with tempfile.TemporaryDirectory() as tmp:
            staging = Path(tmp) / "staging"
            env = self._capture_env(Path(tmp) / "uploads", BACKUP_LEGACY_S3_FALLBACK="1")
            with _install_fake_boto(recorder):
                with (
                    mock.patch.dict(os.environ, env, clear=True),
                    mock.patch.object(backup, "active_writers", return_value=0),
                    mock.patch.object(backup, "query_referenced_keys_psql", return_value={key}),
                ):
                    with self.assertRaises(SystemExit) as ctx:
                        backup.capture_staged("fixture", staging)
            self.assertIn("S3 env vars missing", str(ctx.exception))
            self.assertNotIn(_AZURE_TEST_KEY_B64, str(ctx.exception))

    def test_capture_staged_azure_without_fallback_records_azure_source(self) -> None:
        keys = {
            "attachments/11111111-1111-1111-1111-111111111111.png": b"azure-bytes",
            "feed/22222222-2222-2222-2222-222222222222.mp4": b"feed-bytes",
        }
        copies: list[str] = []

        def fake_azure(key: str, dest: Path, config: object | None = None) -> int:
            copies.append(key)
            self.assertIsNotNone(config)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(keys[key])
            return len(keys[key])

        with tempfile.TemporaryDirectory() as tmp:
            staging = Path(tmp) / "stage"
            env = self._capture_env(Path(tmp) / "uploads")
            with (
                mock.patch.dict(os.environ, env, clear=True),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "query_referenced_keys_psql", return_value=set(keys)),
                mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                mock.patch.object(backup, "copy_azure_object", side_effect=fake_azure),
                mock.patch.object(backup, "_build_s3_client") as build_s3,
            ):
                payload, total_bytes, count = backup.capture_staged("test", staging)
            self.assertEqual(copies, sorted(keys))
            self.assertEqual(count, 2)
            self.assertEqual(total_bytes, sum(len(v) for v in keys.values()) + len(b"-- synthetic dump\n"))
            self.assertEqual(payload["storage_kind"], "azure")
            assert isinstance(payload["objects"], dict)
            for key, content in keys.items():
                self.assertEqual(payload["objects"][key]["source"], "azure")
                self.assertEqual(payload["objects"][key]["size_bytes"], len(content))
            self.assertTrue(manifest.complete_marker_path(staging).is_file())
            build_s3.assert_not_called()


if __name__ == "__main__":
    unittest.main()

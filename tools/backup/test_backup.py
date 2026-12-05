"""Unit tests for paired backup capture."""

from __future__ import annotations

import io
import json
import logging
import os
import sqlite3
import subprocess
import sys
import tempfile
import threading
import unittest
from pathlib import Path
from unittest import mock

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
        inventory = sqlite3.connect(":memory:")
        self.addCleanup(inventory.close)
        inventory.executescript(
            """
            CREATE TABLE message_attachments (storage_key TEXT);
            CREATE TABLE users (avatar_url TEXT);
            CREATE TABLE conversations (avatar_url TEXT);
            CREATE TABLE public_images (storage_key TEXT, mime_type TEXT);
            """
        )
        inventory.executemany(
            "INSERT INTO public_images (storage_key, mime_type) VALUES (?, ?)",
            [(key, mime_type) for key, (mime_type, _) in media.items()],
        )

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
            for key, (_, content) in media.items():
                (storage / key).write_bytes(content)

            with (
                mock.patch.dict(os.environ, _backup_env(storage)),
                mock.patch.object(backup, "active_writers", return_value=0),
                mock.patch.object(backup, "run_pg_dump", side_effect=_successful_dump),
                mock.patch.object(backup.subprocess, "run", side_effect=query_inventory),
            ):
                backup.run_backup("fixture", output, quiesced=True)

            manifest_file = manifest.manifest_path(output)
            data = manifest.load_manifest(manifest_file)
            self.assertEqual(set(data["objects"]), set(media))
            self.assertEqual(data["reconciliation"], {"referenced": 2, "present": 2, "missing": []})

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


if __name__ == "__main__":
    unittest.main()

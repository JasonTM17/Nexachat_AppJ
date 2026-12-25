#!/usr/bin/env python3
"""Paired database + object backup for NexaChat (local fixture scope)."""

from __future__ import annotations

import argparse
import base64
import binascii
import hashlib
import hmac
import http.client
import logging
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass, field
from email.utils import formatdate
from pathlib import Path
from typing import BinaryIO
from urllib.parse import parse_qs, quote, urlparse

from manifest import (
    COMPLETE_MARKER,
    DUMP_NAME,
    FORMAT_VERSION,
    OBJECTS_DIR,
    Reconciliation,
    configure_logging,
    canonical_storage_reference,
    is_canonical_storage_key,
    lock_path,
    manifest_path,
    sha256_bytes,
    sha256_file,
    utc_now_iso,
    write_complete_marker,
    write_manifest,
)

LOGGER = logging.getLogger(__name__)
DOCKER_TOOL_TIMEOUT_SECONDS = 60
POSTGRES_QUERY_TIMEOUT_SECONDS = 120


def read_secret(name: str, file_var: str | None = None) -> str | None:
    value = os.environ.get(name)
    if value:
        return value
    file_key = file_var or f"{name}_FILE"
    file_path = os.environ.get(file_key)
    if not file_path:
        return None
    return Path(file_path).read_text(encoding="utf-8").strip()


def parse_db_config() -> dict[str, str]:
    raw = os.environ.get("BACKUP_DB_URL") or os.environ.get("DATABASE_URL")
    if not raw:
        raise SystemExit("Set BACKUP_DB_URL or DATABASE_URL for database access.")
    jdbc = raw.startswith("jdbc:")
    url = raw[5:] if jdbc else raw
    parsed = urlparse(url)
    host = parsed.hostname or "localhost"
    port = str(parsed.port or 5432)
    database = (parsed.path or "/").lstrip("/") or "nexachat"
    user = os.environ.get("BACKUP_DB_USER") or os.environ.get("DATABASE_USER")
    password = read_secret("BACKUP_DB_PASSWORD", "BACKUP_DB_PASSWORD_FILE") or read_secret(
        "DATABASE_PASSWORD", "DATABASE_PASSWORD_FILE"
    )
    if not user or not password:
        raise SystemExit("Database user/password must come from environment or *_FILE vars.")
    db = {
        "host": host,
        "port": port,
        "database": database,
        "user": user,
        "password": password,
    }
    # Providers such as Supabase require TLS parameters in the connection URL
    # (?sslmode=require&sslrootcert=...); keep them instead of silently
    # dropping the query string.
    query = parse_qs(parsed.query)
    for param in ("sslmode", "sslrootcert"):
        values = query.get(param)
        if values and values[-1]:
            db[param] = values[-1]
    return db


def storage_kind() -> str:
    provider = (os.environ.get("NEXACHAT_STORAGE_PROVIDER") or "local").strip().lower()
    if provider not in {"local", "s3", "azure"}:
        raise SystemExit("NEXACHAT_STORAGE_PROVIDER must be local, s3 or azure.")
    return provider


def local_storage_root() -> Path:
    root = os.environ.get("NEXACHAT_STORAGE_ROOT") or os.environ.get("STORAGE_ROOT") or "./data/uploads"
    return Path(root).expanduser().resolve()


def refuse_existing_destination(output_dir: Path) -> None:
    """Reject a destination that already holds a bundle before any write."""
    if not output_dir.exists():
        return
    if not output_dir.is_dir():
        raise SystemExit(f"Backup destination {output_dir} is not a directory.")
    if any(output_dir.iterdir()):
        raise SystemExit(
            "Backup destination is not empty; refusing to modify a completed or partial bundle."
        )


def acquire_lock(output_dir: Path, owner: str) -> str:
    """Create this process's lock with exclusive creation. Returns the owner token."""
    output_dir.mkdir(parents=True, exist_ok=True)
    lock = lock_path(output_dir)
    token = f"{owner}:{os.getpid()}:{uuid.uuid4()}"
    try:
        fd = os.open(lock, os.O_CREAT | os.O_EXCL | os.O_WRONLY)
    except FileExistsError:
        try:
            existing = lock.read_text(encoding="utf-8").strip()
        except OSError:
            existing = "(unreadable)"
        raise SystemExit(f"Concurrent or partial capture: lock exists ({existing!r}).")
    with os.fdopen(fd, "w", encoding="utf-8", newline="\n") as handle:
        handle.write(token + "\n")
    return token


def release_lock(output_dir: Path, token: str) -> None:
    """Remove the lock only when it still belongs to this capture."""
    lock = lock_path(output_dir)
    try:
        current = lock.read_text(encoding="utf-8").strip()
    except (FileNotFoundError, OSError):
        return
    if current != token:
        return
    try:
        lock.unlink()
    except FileNotFoundError:
        return


def publish_staging(staging: Path, output_dir: Path) -> None:
    """Move a finished staging tree into the destination, marker last."""
    entries = sorted(staging.iterdir(), key=lambda path: path.name == COMPLETE_MARKER)
    for entry in entries:
        dest = output_dir / entry.name
        if dest.exists():
            raise SystemExit("Refusing to overwrite backup destination content.")
        shutil.move(os.fspath(entry), os.fspath(dest))


def docker_db_host(db: dict[str, str]) -> str:
    if db["host"] in {"localhost", "127.0.0.1"}:
        return os.environ.get("BACKUP_DOCKER_DB_HOST", "host.docker.internal")
    return db["host"]


def docker_pg_env(db: dict[str, str]) -> dict[str, str]:
    env = os.environ.copy()
    env["PGPASSWORD"] = db["password"]
    # Forward TLS connection parameters (Supabase/Neon style) so the dockerized
    # pg tools negotiate the same TLS mode the URL asked for.
    if db.get("sslmode"):
        env["PGSSLMODE"] = db["sslmode"]
    if db.get("sslrootcert"):
        rootcert = db["sslrootcert"]
        env["PGSSLROOTCERT"] = "/run/pg-sslrootcert.crt" if Path(rootcert).is_file() else rootcert
    return env


def build_docker_pg_tool_command(image: str, tool: str, db: dict[str, str], host: str) -> list[str]:
    """Build docker argv for pg client tools; password is supplied via subprocess env only."""
    cmd = [
        "docker",
        "run",
        "--rm",
        "-e",
        "PGPASSWORD",
    ]
    if db.get("sslmode"):
        cmd += ["-e", "PGSSLMODE"]
    if db.get("sslrootcert"):
        cert_path = Path(db["sslrootcert"])
        if cert_path.is_file():
            cmd += ["-v", f"{cert_path.resolve()}:/run/pg-sslrootcert.crt:ro"]
        cmd += ["-e", "PGSSLROOTCERT"]
    cmd += [
        image,
        tool,
        "-h",
        host,
        "-p",
        db["port"],
        "-U",
        db["user"],
        "-d",
        db["database"],
    ]
    return cmd


def build_pg_dump_command(db: dict[str, str], image: str | None = None) -> list[str]:
    image = image or os.environ.get("BACKUP_PGDOCKER_IMAGE", "postgres:18-alpine@sha256:5a7b763f3942d5a6fb42d1d966db8b86de69dfb6ebe7a95670231bc110622a9d")
    host = docker_db_host(db)
    return build_docker_pg_tool_command(image, "pg_dump", db, host) + [
        "--no-owner",
        "--no-privileges",
    ]


def pg_dump_client_major(image: str, env: dict[str, str]) -> int:
    try:
        proc = subprocess.run(
            ["docker", "run", "--rm", image, "pg_dump", "--version"],
            capture_output=True,
            text=True,
            check=False,
            timeout=DOCKER_TOOL_TIMEOUT_SECONDS,
        )
    except subprocess.TimeoutExpired as exc:
        raise SystemExit(f"pg_dump --version timed out after {DOCKER_TOOL_TIMEOUT_SECONDS}s") from exc
    if proc.returncode != 0:
        raise SystemExit(f"pg_dump --version failed: {proc.stderr.strip()}")
    match = re.search(r"(\d+)\.", proc.stdout or proc.stderr)
    if not match:
        raise SystemExit(f"cannot parse pg_dump version from {proc.stdout!r}")
    return int(match.group(1))


def pg_server_major(db: dict[str, str], image: str, env: dict[str, str], host: str) -> int:
    cmd = build_docker_pg_tool_command(image, "psql", db, host) + ["-At", "-c", "SHOW server_version_num;"]
    try:
        proc = subprocess.run(
            cmd,
            capture_output=True,
            text=True,
            env=env,
            check=False,
            timeout=POSTGRES_QUERY_TIMEOUT_SECONDS,
        )
    except subprocess.TimeoutExpired as exc:
        raise SystemExit(f"server version query timed out after {POSTGRES_QUERY_TIMEOUT_SECONDS}s") from exc
    if proc.returncode != 0:
        raise SystemExit(f"server version query failed: {proc.stderr.strip()}")
    raw = (proc.stdout or "").strip()
    if not raw.isdigit():
        raise SystemExit(f"unexpected server_version_num {raw!r}")
    return int(raw) // 10000


COPY_FROM_STDIN_RE = re.compile(r"^\s*COPY\b.*\bFROM\s+stdin\s*;\s*$", re.IGNORECASE)


class DumpLineFilter:
    """Rewrite pg_dump statements without touching COPY data rows.

    A line-based filter is unsafe on its own: a table row can begin with the same
    text as a GUC statement. Only strip while outside a ``COPY ... FROM stdin;``
    block, which ends at the ``\\.`` terminator line.
    """

    def __init__(self, server_major: int) -> None:
        self._server_major = server_major
        self._in_copy_data = False

    def feed(self, line: bytes) -> bytes | None:
        if self._server_major >= 17:
            return line
        try:
            text = line.decode("utf-8")
        except UnicodeDecodeError:
            return line
        if self._in_copy_data:
            if text.rstrip("\r\n") == "\\.":
                self._in_copy_data = False
            return line
        if COPY_FROM_STDIN_RE.match(text):
            self._in_copy_data = True
            return line
        if text.lstrip().startswith("SET transaction_timeout"):
            return None
        return line


def filter_dump_line(line: bytes, server_major: int) -> bytes | None:
    """Filter one isolated statement line; complete dumps must use ``DumpLineFilter``."""
    return DumpLineFilter(server_major).feed(line)


class StderrCollector:
    """Read a child's stderr on its own thread so a full pipe cannot stall the child."""

    def __init__(self, stream: BinaryIO) -> None:
        self._stream = stream
        self._chunks: list[bytes] = []
        self._thread = threading.Thread(target=self._drain, daemon=True)

    def _drain(self) -> None:
        while True:
            chunk = self._stream.read(65536)
            if not chunk:
                return
            self._chunks.append(chunk)

    def start(self) -> None:
        self._thread.start()

    def finish(self) -> bytes:
        self._thread.join()
        return b"".join(self._chunks)


def run_pg_dump(db: dict[str, str], dest: Path) -> dict[str, int]:
    image = os.environ.get("BACKUP_PGDOCKER_IMAGE", "postgres:18-alpine@sha256:5a7b763f3942d5a6fb42d1d966db8b86de69dfb6ebe7a95670231bc110622a9d")
    host = docker_db_host(db)
    env = docker_pg_env(db)
    client_major = pg_dump_client_major(image, env)
    server_major = pg_server_major(db, image, env, host)
    if client_major < server_major:
        raise SystemExit(
            f"pg_dump client major {client_major} is older than server major {server_major}; "
            f"raise BACKUP_PGDOCKER_IMAGE"
        )
    cmd = build_pg_dump_command(db, image)
    dest.parent.mkdir(parents=True, exist_ok=True)
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, env=env)
    assert proc.stdout is not None
    assert proc.stderr is not None
    stderr_collector = StderrCollector(proc.stderr)
    stderr_collector.start()
    line_filter = DumpLineFilter(server_major)
    with dest.open("wb") as out:
        for line in proc.stdout:
            filtered = line_filter.feed(line)
            if filtered is not None:
                out.write(filtered)
    rc = proc.wait()
    stderr = stderr_collector.finish()
    if rc != 0:
        raise SystemExit(f"pg_dump via {image} failed: {stderr.decode(errors='replace')}")
    return {"pg_dump_client_major": client_major, "pg_server_major": server_major}


def inventory_storage_keys(lines: list[str]) -> set[str]:
    """Resolve stored media keys and avatar URLs to one set of canonical keys.

    Avatar URLs are decoded with the same query, fragment, and percent-encoding
    rules as the server. A local reference that does not resolve is an error;
    it is not dropped from the reconciliation count.
    """
    keys: set[str] = set()
    unresolved: list[str] = []
    for line in lines:
        raw = line.strip()
        if not raw:
            continue
        key = canonical_storage_reference(raw)
        if not is_canonical_storage_key(key):
            unresolved.append(raw)
            continue
        keys.add(key)
    if unresolved:
        raise SystemExit("Unresolved local storage reference: " + ", ".join(unresolved))
    return keys


def query_referenced_keys_psql(db: dict[str, str]) -> set[str]:
    """Collect keys using only docker/psql (stdlib rehearsal path)."""
    sql = """
COPY (
  SELECT storage_key FROM message_attachments
  UNION
  SELECT storage_key FROM public_images
  UNION
  SELECT image_key FROM account_notes WHERE image_key IS NOT NULL AND trim(image_key) <> ''
  UNION
  SELECT storage_key FROM pending_presigned_uploads WHERE storage_key IS NOT NULL AND trim(storage_key) <> ''
  UNION
  SELECT cover_url FROM users WHERE cover_url LIKE '%/api/v1/files/%'
  UNION
  SELECT avatar_url FROM users WHERE avatar_url LIKE '%/api/v1/files/%'
  UNION
  SELECT avatar_url FROM conversations WHERE avatar_url LIKE '%/api/v1/files/%'
  UNION
  SELECT wallpaper_image_key FROM conversations WHERE wallpaper_image_key IS NOT NULL AND trim(wallpaper_image_key) <> ''
) TO STDOUT;
"""
    container = os.environ.get("BACKUP_PG_CONTAINER")
    try:
        if container:
            proc = subprocess.run(
                ["docker", "exec", "-i", container, "psql", "-U", db["user"], "-d", db["database"], "-At", "-c", sql],
                capture_output=True,
                text=True,
                check=False,
                timeout=POSTGRES_QUERY_TIMEOUT_SECONDS,
            )
        else:
            env = docker_pg_env(db)
            proc = subprocess.run(
                build_docker_pg_tool_command(
                    os.environ.get("BACKUP_PGDOCKER_IMAGE", "postgres:18-alpine@sha256:5a7b763f3942d5a6fb42d1d966db8b86de69dfb6ebe7a95670231bc110622a9d"),
                    "psql",
                    db,
                    docker_db_host(db),
                )
                + ["-At", "-c", sql],
                capture_output=True,
                text=True,
                check=False,
                env=env,
                timeout=POSTGRES_QUERY_TIMEOUT_SECONDS,
            )
    except subprocess.TimeoutExpired as exc:
        raise SystemExit(f"Storage reference inventory timed out after {POSTGRES_QUERY_TIMEOUT_SECONDS}s") from exc
    if proc.returncode != 0:
        raise SystemExit(f"Failed to inventory storage references: {proc.stderr.strip()}")
    return inventory_storage_keys(proc.stdout.splitlines())


def active_writers(db: dict[str, str]) -> int:
    sql = """
SELECT count(*)::text FROM pg_stat_activity
WHERE datname = current_database()
  AND pid <> pg_backend_pid()
  AND state <> 'idle';
"""
    container = os.environ.get("BACKUP_PG_CONTAINER")
    try:
        if container:
            proc = subprocess.run(
                ["docker", "exec", container, "psql", "-U", db["user"], "-d", db["database"], "-At", "-c", sql],
                capture_output=True,
                text=True,
                check=False,
                timeout=POSTGRES_QUERY_TIMEOUT_SECONDS,
            )
        else:
            env = docker_pg_env(db)
            proc = subprocess.run(
                build_docker_pg_tool_command(
                    os.environ.get("BACKUP_PGDOCKER_IMAGE", "postgres:18-alpine@sha256:5a7b763f3942d5a6fb42d1d966db8b86de69dfb6ebe7a95670231bc110622a9d"),
                    "psql",
                    db,
                    docker_db_host(db),
                )
                + ["-At", "-c", sql],
                capture_output=True,
                text=True,
                check=False,
                env=env,
                timeout=POSTGRES_QUERY_TIMEOUT_SECONDS,
            )
    except subprocess.TimeoutExpired as exc:
        raise SystemExit(f"Active writers query timed out after {POSTGRES_QUERY_TIMEOUT_SECONDS}s") from exc
    if proc.returncode != 0:
        raise SystemExit(f"Failed to check active writers: {proc.stderr.strip()}")
    return int((proc.stdout or "0").strip() or "0")


def copy_local_object(storage_root: Path, storage_key: str, dest: Path) -> int:
    if not is_canonical_storage_key(storage_key):
        raise ValueError(f"refusing unsafe storage key {storage_key!r}")
    root = storage_root.resolve()
    source = (root / storage_key).resolve()
    if not source.is_relative_to(root):
        raise ValueError(f"traversal blocked for key {storage_key!r}")
    if not source.is_file():
        raise FileNotFoundError(storage_key)
    dest.parent.mkdir(parents=True, exist_ok=True)
    data = source.read_bytes()
    dest.write_bytes(data)
    return len(data)


def _env_flag_enabled(value: str | None) -> bool:
    return bool(value and value.strip().lower() in {"1", "true", "yes", "on"})


AZURE_API_VERSION = "2023-11-03"
AZURE_REQUEST_TIMEOUT_SECONDS = 60.0
LEGACY_S3_FALLBACK_ENV = "BACKUP_LEGACY_S3_FALLBACK"
_AZURE_ERROR_CODE_RE = re.compile(r"<Code>\s*([^<]{1,100})\s*</Code>")


@dataclass(frozen=True)
class AzureStorageConfig:
    """Validated Azure Blob coordinates; the decoded account key is hidden from repr."""

    account_name: str
    container: str
    endpoint: str
    base_path: str
    decoded_key: bytes = field(repr=False)


def load_azure_config() -> AzureStorageConfig:
    """Read and validate Azure Blob settings from environment/secret-file variables."""
    account = (os.environ.get("NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME") or "").strip()
    container = (os.environ.get("NEXACHAT_STORAGE_AZURE_CONTAINER") or "").strip()
    raw_key = (read_secret("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY") or "").strip()
    missing: list[str] = []
    if not account:
        missing.append("NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME")
    if not raw_key:
        missing.append("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY")
    if not container:
        missing.append("NEXACHAT_STORAGE_AZURE_CONTAINER")
    if missing:
        raise SystemExit("Azure storage backup requires " + ", ".join(missing) + ".")
    for value, variable, label in (
        (account, "NEXACHAT_STORAGE_AZURE_ACCOUNT_NAME", "account"),
        (container, "NEXACHAT_STORAGE_AZURE_CONTAINER", "container"),
    ):
        if any(ch.isspace() or ch in "/\\?#" for ch in value) or any(ord(ch) < 32 for ch in value):
            raise SystemExit(f"{variable} is not a valid Azure {label} name.")
    try:
        decoded_key = base64.b64decode(raw_key, validate=True)
    except (binascii.Error, ValueError):
        raise SystemExit("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY must be valid Base64.") from None
    if not decoded_key:
        raise SystemExit("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY must not be empty.")
    endpoint = (os.environ.get("NEXACHAT_STORAGE_AZURE_ENDPOINT") or "").strip()
    if endpoint:
        endpoint = endpoint.rstrip("/")
        parsed = urlparse(endpoint)
        try:
            parsed.port
        except ValueError:
            parsed = None
        if (
            parsed is None
            or parsed.scheme.lower() not in {"http", "https"}
            or not parsed.hostname
            or parsed.username is not None
            or parsed.password is not None
            or "?" in endpoint
            or "#" in endpoint
            or any(ch.isspace() or ord(ch) < 32 for ch in endpoint)
        ):
            raise SystemExit("NEXACHAT_STORAGE_AZURE_ENDPOINT must be an absolute HTTP(S) URL.")
    else:
        endpoint = f"https://{account}.blob.core.windows.net"
    raw_path = urlparse(endpoint).path
    base_path = "" if raw_path in {"", "/"} else raw_path
    return AzureStorageConfig(
        account_name=account,
        container=container,
        endpoint=endpoint,
        base_path=base_path,
        decoded_key=decoded_key,
    )


def _quote_azure_key(storage_key: str) -> str:
    return "/".join(quote(segment, safe="") for segment in storage_key.split("/"))


def build_azure_blob_url(config: AzureStorageConfig, storage_key: str) -> tuple[str, str]:
    """Return (request URL, encoded key path) for one canonical storage key."""
    if not is_canonical_storage_key(storage_key):
        raise ValueError(f"refusing unsafe storage key {storage_key!r}")
    encoded_key = _quote_azure_key(storage_key)
    url = f"{config.endpoint}/{config.container}/{encoded_key}"
    return url, encoded_key


def build_azure_canonical_resource(config: AzureStorageConfig, encoded_key: str) -> str:
    """SharedKey CanonicalizedResource for a GET without query parameters."""
    return f"/{config.account_name}{config.base_path}/{config.container}/{encoded_key}"


def _canonical_azure_headers(xms_headers: dict[str, str]) -> str:
    normalized: list[tuple[str, str]] = []
    for name, value in xms_headers.items():
        clean_name = name.lower().strip()
        clean_value = value.strip().replace("\r", " ").replace("\n", " ")
        normalized.append((clean_name, clean_value))
    normalized.sort(key=lambda item: item[0])
    return "".join(f"{name}:{value}\n" for name, value in normalized)


def build_azure_string_to_sign(
    method: str, canonical_resource: str, xms_headers: dict[str, str]
) -> str:
    """SharedKey StringToSign matching AzureBlobStorageService.buildSharedKeyAuthorization."""
    canonical_headers = _canonical_azure_headers(xms_headers)
    fields = [method.upper(), "", "", "", "", "", "", "", "", "", "", ""]
    return "\n".join(fields) + "\n" + canonical_headers + canonical_resource


def build_azure_request_headers(
    config: AzureStorageConfig,
    method: str,
    canonical_resource: str,
    xms_date: str | None = None,
    api_version: str = AZURE_API_VERSION,
) -> dict[str, str]:
    date_value = xms_date or formatdate(usegmt=True)
    xms_headers = {"x-ms-date": date_value, "x-ms-version": api_version}
    string_to_sign = build_azure_string_to_sign(method, canonical_resource, xms_headers)
    signature = base64.b64encode(
        hmac.new(config.decoded_key, string_to_sign.encode("utf-8"), hashlib.sha256).digest()
    ).decode("ascii")
    return {
        "x-ms-date": date_value,
        "x-ms-version": api_version,
        "Authorization": f"SharedKey {config.account_name}:{signature}",
    }


def _extract_azure_error_code(data: bytes | bytearray | str) -> str:
    if isinstance(data, (bytes, bytearray)):
        text = bytes(data).decode("utf-8", errors="replace")
    else:
        text = data
    match = _AZURE_ERROR_CODE_RE.search(text)
    if not match:
        return ""
    return "".join(ch for ch in match.group(1).strip() if ch.isprintable())


def _read_azure_error_code(response: object) -> str:
    try:
        body = response.read(65536)  # type: ignore[attr-defined]
    except (OSError, ValueError, AttributeError, http.client.HTTPException):
        return ""
    return _extract_azure_error_code(body)


def copy_azure_object(
    storage_key: str,
    dest: Path,
    config: AzureStorageConfig | None = None,
) -> int:
    """Stream one blob from Azure Blob Storage over stdlib SharedKey REST."""
    if not is_canonical_storage_key(storage_key):
        raise ValueError(f"refusing unsafe storage key {storage_key!r}")
    if config is None:
        config = load_azure_config()
    url, encoded_key = build_azure_blob_url(config, storage_key)
    canonical_resource = build_azure_canonical_resource(config, encoded_key)
    headers = build_azure_request_headers(config, "GET", canonical_resource)
    request = urllib.request.Request(url, headers=headers, method="GET")
    try:
        response = urllib.request.urlopen(request, timeout=AZURE_REQUEST_TIMEOUT_SECONDS)
    except urllib.error.HTTPError as exc:
        status = exc.code
        try:
            code = _read_azure_error_code(exc)
        finally:
            _close_quietly(exc)
        if status == 404:
            raise FileNotFoundError(storage_key) from None
        detail = f" ({code})" if code else ""
        raise SystemExit(f"Azure Blob get failed for {storage_key!r}: HTTP {status}{detail}.") from None
    except (urllib.error.URLError, OSError, ValueError) as exc:
        reason = getattr(exc, "reason", None) or type(exc).__name__
        raise SystemExit(f"Azure Blob get failed for {storage_key!r}: {reason}") from None
    try:
        status = getattr(response, "status", None)
        if status is None and hasattr(response, "getcode"):
            status = response.getcode()
        if status is not None and not (200 <= int(status) < 300):
            code = _read_azure_error_code(response)
            detail = f" ({code})" if code else ""
            raise SystemExit(
                f"Azure Blob get failed for {storage_key!r}: HTTP {status}{detail}."
            )
        expected_length: int | None = None
        getheader = getattr(response, "getheader", None)
        if callable(getheader):
            raw_length = getheader("Content-Length")
            if raw_length is not None and str(raw_length).strip().isdigit():
                expected_length = int(str(raw_length).strip())
        dest.parent.mkdir(parents=True, exist_ok=True)
        total_bytes = 0
        with dest.open("wb") as handle:
            while True:
                try:
                    chunk = response.read(65536)
                except (OSError, http.client.HTTPException) as exc:
                    raise SystemExit(
                        f"Azure Blob read failed for {storage_key!r}: {type(exc).__name__}"
                    ) from None
                if not chunk:
                    break
                handle.write(chunk)
                total_bytes += len(chunk)
        if expected_length is not None and total_bytes != expected_length:
            raise SystemExit(
                f"Azure Blob read failed for {storage_key!r}: incomplete body "
                f"({total_bytes} of {expected_length} bytes)"
            )
        return total_bytes
    finally:
        _close_quietly(response)


def _build_s3_client() -> tuple[object, str]:
    try:
        import boto3  # type: ignore[import-not-found]
        from botocore.config import Config  # type: ignore[import-not-found]
    except ImportError as exc:
        raise SystemExit("S3 backup requires boto3 installed in the operator environment.") from exc
    endpoint = os.environ.get("NEXACHAT_STORAGE_S3_ENDPOINT")
    bucket = os.environ.get("NEXACHAT_STORAGE_S3_BUCKET")
    access = os.environ.get("NEXACHAT_STORAGE_S3_ACCESS_KEY_ID")
    secret = os.environ.get("NEXACHAT_STORAGE_S3_SECRET_ACCESS_KEY")
    if not all([endpoint, bucket, access, secret]):
        raise SystemExit("S3 env vars missing for backup.")
    # Region is required for AWS SigV4 buckets outside the default partition;
    # "auto" lets S3-compatible providers (Cloudflare R2, MinIO) pick theirs.
    region = (
        os.environ.get("NEXACHAT_STORAGE_S3_REGION")
        or os.environ.get("AWS_REGION")
        or "auto"
    )
    config_kwargs: dict[str, object] = {"signature_version": "s3v4"}
    raw_path_style = os.environ.get("NEXACHAT_STORAGE_S3_PATH_STYLE_ACCESS")
    # Match S3StorageConfiguration.java: path-style addressing is the default
    # for Supabase Storage / MinIO / R2 unless explicitly opted out.
    if raw_path_style is None or not raw_path_style.strip() or _env_flag_enabled(raw_path_style):
        config_kwargs["s3"] = {"addressing_style": "path"}
    client = boto3.client(
        "s3",
        endpoint_url=endpoint,
        aws_access_key_id=access,
        aws_secret_access_key=secret,
        region_name=region,
        config=Config(**config_kwargs),  # type: ignore[arg-type]
    )
    return client, str(bucket)


def _close_quietly(resource: object | None) -> None:
    if resource is None:
        return
    closer = getattr(resource, "close", None)
    if callable(closer):
        closer()


def copy_s3_object(
    storage_key: str,
    dest: Path,
    client: object | None = None,
    bucket: str | None = None,
) -> int:
    try:
        from botocore.exceptions import ClientError  # type: ignore[import-not-found]
    except ImportError as exc:
        raise SystemExit("S3 backup requires boto3 installed in the operator environment.") from exc
    if not is_canonical_storage_key(storage_key):
        raise ValueError(f"refusing unsafe storage key {storage_key!r}")
    owns_client = client is None
    if client is None or not bucket:
        created_client, resolved_bucket = _build_s3_client()
        if client is None:
            client = created_client
        else:
            _close_quietly(created_client)
        if not bucket:
            bucket = resolved_bucket
    dest.parent.mkdir(parents=True, exist_ok=True)
    try:
        try:
            response = client.get_object(Bucket=bucket, Key=storage_key)  # type: ignore[attr-defined]
        except ClientError as exc:
            response_meta = getattr(exc, "response", None) or {}
            error = response_meta.get("Error") or {}
            code = str(error.get("Code") or "")
            status = (response_meta.get("ResponseMetadata") or {}).get("HTTPStatusCode")
            if code in {"NoSuchKey", "404"} or status == 404:
                raise FileNotFoundError(storage_key) from exc
            raise SystemExit(
                f"S3 get_object failed for {storage_key!r}: {code or 'ClientError'} (HTTP {status})"
            ) from exc
        body = response["Body"]
        total_bytes = 0
        try:
            with dest.open("wb") as handle:
                while True:
                    chunk = body.read(65536)
                    if not chunk:
                        break
                    handle.write(chunk)
                    total_bytes += len(chunk)
        finally:
            _close_quietly(body)
        return total_bytes
    finally:
        if owns_client:
            _close_quietly(client)


def object_backup_name(storage_key: str) -> str:
    """Use a fixed-length key-derived filename, not an ambiguous path flattening."""
    return sha256_bytes(storage_key.encode("utf-8"))


def capture_staged(target: str, staging: Path) -> tuple[dict[str, object], int, int]:
    """Write a complete bundle into an empty staging directory.

    Returns the manifest payload, total captured bytes, and object count.
    """
    db = parse_db_config()
    kind = storage_kind()
    writers = active_writers(db)
    if writers > 0:
        raise SystemExit(f"Active writers detected ({writers}); quiesce synthetic jobs first.")
    referenced = sorted(query_referenced_keys_psql(db))
    objects_dir = staging / OBJECTS_DIR
    objects_dir.mkdir(parents=True, exist_ok=True)
    present: list[str] = []
    missing: list[str] = []
    object_entries: dict[str, dict[str, object]] = {}
    root = local_storage_root()
    s3_client: object | None = None
    s3_bucket: str | None = None
    azure_config: AzureStorageConfig | None = None
    legacy_s3_client: object | None = None
    legacy_s3_bucket: str | None = None
    if kind != "local" and referenced:
        if kind == "azure":
            azure_config = load_azure_config()
            if _env_flag_enabled(os.environ.get(LEGACY_S3_FALLBACK_ENV)):
                legacy_s3_client, legacy_s3_bucket = _build_s3_client()
        else:
            s3_client, s3_bucket = _build_s3_client()
    try:
        for key in referenced:
            rel = object_backup_name(key)
            dest = objects_dir / rel
            if dest.exists():
                raise SystemExit("Duplicate object backup destination; refusing to overwrite.")
            try:
                source: str | None = None
                if kind == "local":
                    size = copy_local_object(root, key, dest)
                elif kind == "azure":
                    assert azure_config is not None
                    try:
                        size = copy_azure_object(key, dest, config=azure_config)
                        source = "azure"
                    except FileNotFoundError:
                        if legacy_s3_client is None:
                            raise
                        assert legacy_s3_bucket is not None
                        size = copy_s3_object(
                            key, dest, client=legacy_s3_client, bucket=legacy_s3_bucket
                        )
                        source = "s3"
                else:
                    size = copy_s3_object(key, dest, client=s3_client, bucket=s3_bucket)
                present.append(key)
                entry: dict[str, object] = {
                    "backup_name": rel,
                    "sha256": sha256_file(dest),
                    "size_bytes": size,
                }
                if source is not None:
                    entry["source"] = source
                object_entries[key] = entry
            except FileNotFoundError:
                missing.append(key)
            except ValueError as err:
                raise SystemExit(str(err)) from err
    finally:
        _close_quietly(s3_client)
        _close_quietly(legacy_s3_client)
    reconciliation = Reconciliation(len(referenced), len(present), missing)
    if missing:
        raise SystemExit(f"Referenced objects missing from storage: {missing}")
    dump_path = staging / DUMP_NAME
    pg_versions = run_pg_dump(db, dump_path)
    payload: dict[str, object] = {
        "format_version": FORMAT_VERSION,
        "target": target,
        "created_at": utc_now_iso(),
        "storage_kind": kind,
        "database": {
            "name": db["database"],
            "host": db["host"],
            "port": db["port"],
            "dump_file": DUMP_NAME,
            "sha256": sha256_file(dump_path),
            **pg_versions,
        },
        "objects": object_entries,
        "reconciliation": reconciliation.as_dict(),
    }
    write_manifest(manifest_path(staging), payload)
    write_complete_marker(staging)
    total_bytes = dump_path.stat().st_size + sum(
        int(entry["size_bytes"]) for entry in object_entries.values()
    )
    return payload, total_bytes, len(object_entries)


def run_backup(target: str, output_dir: Path, quiesced: bool) -> dict[str, object]:
    if not quiesced:
        raise SystemExit("Refusing backup without --quiesced acknowledgement.")
    # A bundle holds the full database dump and media; keep every created file
    # and directory owner-only instead of the process default umask.
    previous_umask = os.umask(0o077)
    token: str | None = None
    staging: Path | None = None
    try:
        refuse_existing_destination(output_dir)
        token = acquire_lock(output_dir, target)
        staging = Path(tempfile.mkdtemp(prefix=f".{output_dir.name}.staging-", dir=output_dir.parent))
        payload, total_bytes, object_count = capture_staged(target, staging)
        publish_staging(staging, output_dir)
        LOGGER.info(
            "backup complete target=%s bytes=%s objects=%s",
            target,
            total_bytes,
            object_count,
        )
        return payload
    finally:
        if staging is not None and staging.exists():
            shutil.rmtree(staging, ignore_errors=True)
        if token is not None:
            release_lock(output_dir, token)
        os.umask(previous_umask)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="NexaChat paired DB + object backup")
    parser.add_argument("--target", required=True, help="Non-secret capture identity label")
    parser.add_argument("--output", required=True, type=Path, help="Private backup output directory")
    parser.add_argument(
        "--quiesced",
        action="store_true",
        help="Acknowledge writers are quiesced before capture",
    )
    return parser


def main(argv: list[str] | None = None) -> int:
    configure_logging()
    args = build_parser().parse_args(argv)
    output_dir = args.output.expanduser().resolve()
    run_backup(args.target, output_dir, args.quiesced)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

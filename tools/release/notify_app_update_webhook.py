#!/usr/bin/env python3
"""Send an HMAC-SHA256 signed release notification to NexaChat's backend webhook.

Reads the shared secret strictly from the APP_UPDATE_WEBHOOK_SECRET environment
variable so it never appears on the command line or in process listings.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Callable, Optional, Tuple

VERSION_RE = re.compile(r"^v?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)$")
SHA256_RE = re.compile(r"^[0-9a-fA-F]{64}$")
MAX_VERSION_CODE = 2_100_000_000


def parse_version(tag: str) -> Tuple[int, str]:
    match = VERSION_RE.fullmatch(tag.strip())
    if not match:
        raise ValueError(f"Invalid release tag '{tag}'. Expected vMAJOR.MINOR.PATCH.")
    major, minor, patch = (int(part) for part in match.groups())
    if minor >= 1000 or patch >= 1000:
        raise ValueError(f"Minor and patch components must be < 1000 in '{tag}'.")
    version_code = major * 1_000_000 + minor * 1_000 + patch
    if version_code <= 0 or version_code > MAX_VERSION_CODE:
        raise ValueError(f"Derived versionCode {version_code} is out of Android bounds.")
    return version_code, f"{major}.{minor}.{patch}"


def read_sha256(path: Path) -> str:
    content = path.read_text(encoding="utf-8").strip()
    if not content:
        raise ValueError(f"Checksum file is empty: {path}")
    digest = content.split()[0].strip().lower()
    if not SHA256_RE.fullmatch(digest):
        raise ValueError(f"Invalid SHA-256 digest in {path}")
    return digest


def _strip_markdown(text: str) -> str:
    text = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", text)
    text = text.replace("**", "").replace("__", "").replace("`", "")
    text = re.sub(r"\s+", " ", text).strip()
    return text


def extract_release_summary(notes_path: Path, max_len: int = 500) -> str:
    if not notes_path.is_file():
        return ""
    raw = notes_path.read_text(encoding="utf-8")
    vi_match = re.search(
        r"(?ms)^##\s+Tiếng Việt\s*$(.*?)(?=^##\s+|\Z)",
        raw,
    )
    section = vi_match.group(1) if vi_match else raw
    bullets: list[str] = []
    current_bullet: list[str] = []
    in_bullet = False
    for line in section.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            if current_bullet:
                cleaned = _strip_markdown(" ".join(current_bullet))
                if cleaned:
                    bullets.append(cleaned)
                current_bullet = []
            in_bullet = False
            continue
        if stripped.startswith(("- ", "* ")):
            if current_bullet:
                cleaned = _strip_markdown(" ".join(current_bullet))
                if cleaned:
                    bullets.append(cleaned)
            current_bullet = [stripped[2:]]
            in_bullet = True
        elif in_bullet:
            current_bullet.append(stripped)
    if current_bullet:
        cleaned = _strip_markdown(" ".join(current_bullet))
        if cleaned:
            bullets.append(cleaned)
    summary = " ".join(bullets) if bullets else _strip_markdown(section)
    if len(summary) <= max_len:
        return summary
    truncated = summary[: max_len - 1].rsplit(" ", 1)[0].rstrip(" ,;:-")
    return f"{truncated}…" if truncated else summary[:max_len]


def build_payload(
    tag: str,
    repo: str,
    sha256_file: Path,
    notes_file: Path,
    released_at: Optional[str] = None,
    min_supported_version_code: int = 0,
    grace_period_days: Optional[int] = None,
) -> dict:
    version_code, version_name = parse_version(tag)
    normalized_tag = tag.strip() if tag.strip().startswith("v") else f"v{version_name}"
    sha256 = read_sha256(sha256_file)
    release_notes = extract_release_summary(notes_file)
    timestamp = released_at.strip() if released_at else datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    apk_url = f"https://github.com/{repo.strip().strip('/')}/releases/download/{normalized_tag}/nexachat-{normalized_tag}.apk"
    payload = {
        "latestVersionCode": version_code,
        "latestVersionName": version_name,
        "minSupportedVersionCode": max(0, int(min_supported_version_code)),
        "releasedAt": timestamp,
        "apkUrl": apk_url,
        "sha256": sha256,
        "releaseNotes": release_notes,
    }
    if grace_period_days is not None:
        payload["gracePeriodDays"] = int(grace_period_days)
    return payload


def sign_payload(secret: str, timestamp: str, body_bytes: bytes) -> str:
    mac = hmac.new(secret.encode("utf-8"), digestmod=hashlib.sha256)
    mac.update(f"{timestamp}.".encode("utf-8"))
    mac.update(body_bytes)
    return "sha256=" + mac.hexdigest()


def _default_urlopen(req: urllib.request.Request, timeout: int):
    return urllib.request.urlopen(req, timeout=timeout)


def send_webhook(
    url: str,
    secret: str,
    payload: dict,
    retries: int = 3,
    timeout: int = 20,
    opener: Optional[Callable] = None,
    sleep_fn: Callable[[float], None] = time.sleep,
    clock_fn: Callable[[], int] = lambda: int(time.time()),
) -> Tuple[int, str]:
    if not url.startswith("https://"):
        raise ValueError("Webhook URL must use https://")
    if not secret:
        raise ValueError("APP_UPDATE_WEBHOOK_SECRET must not be empty")
    body = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    open_fn = opener or _default_urlopen
    last_error = ""
    attempts = max(1, retries)
    for attempt in range(1, attempts + 1):
        ts = str(clock_fn())
        sig = sign_payload(secret, ts, body)
        req = urllib.request.Request(
            url,
            data=body,
            method="POST",
            headers={
                "Content-Type": "application/json; charset=utf-8",
                "Accept": "application/json",
                "User-Agent": "NexaChat-Release-Webhook/1.0",
                "X-NexaChat-Timestamp": ts,
                "X-NexaChat-Signature": sig,
            },
        )
        try:
            with open_fn(req, timeout=timeout) as resp:
                status = getattr(resp, "status", 200)
                raw = resp.read().decode("utf-8", errors="replace")
                return status, raw
        except urllib.error.HTTPError as err:
            raw = err.read().decode("utf-8", errors="replace") if hasattr(err, "read") else ""
            if err.code == 409:
                return err.code, raw
            last_error = f"HTTP {err.code}"
            if 400 <= err.code < 500:
                raise RuntimeError(f"Webhook rejected with {last_error}: {raw}") from err
        except (urllib.error.URLError, TimeoutError, OSError) as err:
            last_error = type(err).__name__
        if attempt < attempts:
            sleep_fn(float(2 ** (attempt - 1)))
    raise RuntimeError(f"Webhook failed after {attempts} attempts ({last_error})")


def main(argv: Optional[list[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Notify NexaChat backend of a published release.")
    parser.add_argument("--url", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--sha256-file", required=True, type=Path)
    parser.add_argument("--notes-file", required=True, type=Path)
    parser.add_argument("--repo", default="JasonTM17/Nexachat_AppJ")
    parser.add_argument("--released-at", default=None)
    parser.add_argument("--min-supported-version-code", type=int, default=0)
    parser.add_argument("--grace-period-days", type=int, default=None)
    parser.add_argument("--retries", type=int, default=3)
    parser.add_argument("--timeout", type=int, default=20)
    args = parser.parse_args(argv)

    secret = os.environ.get("APP_UPDATE_WEBHOOK_SECRET", "").strip()
    if not secret:
        print("::error::APP_UPDATE_WEBHOOK_SECRET environment variable is required.", file=sys.stderr)
        return 1

    payload = build_payload(
        tag=args.tag,
        repo=args.repo,
        sha256_file=args.sha256_file,
        notes_file=args.notes_file,
        released_at=args.released_at,
        min_supported_version_code=args.min_supported_version_code,
        grace_period_days=args.grace_period_days,
    )
    status, body = send_webhook(
        url=args.url.strip(),
        secret=secret,
        payload=payload,
        retries=args.retries,
        timeout=args.timeout,
    )
    if status == 409:
        print(
            f"App-update webhook acknowledged HTTP 409 (server already on newer/equal version) for {args.tag}: {body}"
        )
        return 0
    if 200 <= status < 300:
        print(f"App-update webhook delivered HTTP {status} for {args.tag} (versionCode={payload['latestVersionCode']}).")
        return 0
    print(f"::error::Unexpected webhook status HTTP {status}: {body}", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())

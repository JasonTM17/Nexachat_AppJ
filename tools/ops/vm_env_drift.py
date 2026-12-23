#!/usr/bin/env python3
"""Read-only key-name audit for a VM .env / Compose override / container env.

Prints only environment variable NAMES and JSON summary counts — never values
and never absolute host paths. Intended for the untracked production VM config:
compare the env file against docker-compose.yml + docker-compose.override.yml,
optionally against a snapshot of the running container's env keys.

Exit codes:
  0  no key-name drift
  1  usage or unreadable input error
  2  drift found (stale env keys, missing required keys, or container mismatch)
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from typing import Any

ENV_KEY_RE = re.compile(r"^[A-Za-z_][A-Za-z0-9_]*$")
VAR_REF_RE = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)([^}]*)\}")
REQUIRED_RE = re.compile(r"^\??:\?")
APP_PREFIXES = (
    "NEXACHAT_",
    "DATABASE_",
    "JWT_",
    "STORAGE_ROOT",
    "FCM_",
    "FIREBASE_",
    "TURN_",
    "RESEND_",
    "MAIL_",
    "SPRING_",
    "MANAGEMENT_",
    "HARDEN_",
)
APP_SERVICE_NAMES = {"app", "nexachat-app", "nexachat", "nexachat-api"}


def parse_env_keys(path: Path) -> set[str]:
    """Return env variable names only; values are discarded while parsing."""
    keys: set[str] = set()
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line or line.startswith("#"):
            continue
        if line.startswith("export "):
            line = line[len("export ") :].strip()
        if "=" not in line:
            continue
        key = line.split("=", 1)[0].strip()
        if ENV_KEY_RE.match(key):
            keys.add(key)
    return keys


def parse_container_keys(path: Path) -> set[str]:
    text = path.read_text(encoding="utf-8").strip()
    entries: list[str] = []
    if text.startswith("[") or text.startswith("{"):
        payload = json.loads(text)
        if isinstance(payload, dict):
            payload = payload.get("Config", {}).get("Env", []) if isinstance(payload.get("Config"), dict) else []
        if isinstance(payload, list):
            entries = [str(item) for item in payload]
    else:
        entries = [line.strip() for line in text.splitlines() if line.strip()]
    keys: set[str] = set()
    for entry in entries:
        if "=" not in entry:
            continue
        key = entry.split("=", 1)[0].strip()
        if ENV_KEY_RE.match(key):
            keys.add(key)
    return keys


def _strip_quotes(value: str) -> str:
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in ("'", '"'):
        return value[1:-1]
    return value


def _extract_vars(text: str) -> tuple[set[str], set[str]]:
    refs: set[str] = set()
    required: set[str] = set()
    for match in VAR_REF_RE.finditer(text):
        name, suffix = match.group(1), match.group(2)
        refs.add(name)
        if suffix.startswith(":?") or suffix.startswith("?"):
            required.add(name)
    return refs, required


def parse_compose(path: Path) -> dict[str, Any]:
    """Tiny indentation parser for compose services' environment/env_file keys."""
    services: dict[str, dict[str, Any]] = {}
    all_refs: set[str] = set()
    all_required: set[str] = set()
    lines = path.read_text(encoding="utf-8").splitlines()

    in_services = False
    service_indent: int | None = None
    current_service: str | None = None
    block: str | None = None
    block_indent: int | None = None

    for raw_line in lines:
        stripped = raw_line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        refs, required = _extract_vars(stripped.split("#", 1)[0])
        all_refs |= refs
        all_required |= required

        indent = len(raw_line) - len(raw_line.lstrip(" "))
        content = raw_line.strip()

        if indent == 0:
            in_services = content == "services:"
            current_service = None
            block = None
            block_indent = None
            continue
        if not in_services:
            continue

        if block is not None and block_indent is not None and indent <= block_indent:
            block = None
            block_indent = None

        if current_service is None or (service_indent is not None and indent <= service_indent):
            if content.endswith(":") and not content.startswith("-"):
                service_indent = indent
                current_service = _strip_quotes(content[:-1])
                services.setdefault(current_service, {"env_keys": set(), "env_files": [], "image": ""})
                block = None
                block_indent = None
                continue

        if current_service is None:
            continue
        service = services[current_service]

        if block is None:
            if content.startswith("image:"):
                service["image"] = _strip_quotes(content.split(":", 1)[1].split("#", 1)[0])
            elif content == "environment:":
                block = "environment"
                block_indent = indent
            elif content.startswith("env_file:"):
                block = "env_file"
                block_indent = indent
                inline = content.split(":", 1)[1].split("#", 1)[0].strip()
                if inline:
                    if inline.startswith("["):
                        for item in inline.strip("[]").split(","):
                            item = _strip_quotes(item)
                            if item:
                                service["env_files"].append(item)
                    else:
                        service["env_files"].append(_strip_quotes(inline))
            continue

        if block == "environment":
            if content.startswith("-"):
                item = _strip_quotes(content[1:].strip())
                key = item.split("=", 1)[0].strip() if "=" in item else item
                if ENV_KEY_RE.match(key):
                    service["env_keys"].add(key)
            elif ":" in content:
                key = _strip_quotes(content.split(":", 1)[0].strip())
                if ENV_KEY_RE.match(key):
                    service["env_keys"].add(key)
        elif block == "env_file":
            if content.startswith("-"):
                item = _strip_quotes(content[1:].strip())
                if item:
                    service["env_files"].append(item)
            elif content and not content.startswith("#"):
                block = None
                block_indent = None

    return {
        "services": services,
        "refs": all_refs,
        "required": all_required,
    }


def _app_services(parsed: dict[str, Any]) -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    for name, service in parsed["services"].items():
        image = str(service.get("image", ""))
        if (
            name in APP_SERVICE_NAMES
            or "nexachat-app" in image
            or "nexachat-server" in image
        ):
            result.append(service)
    if not result:
        # Override files may only carry environment/env_file under an arbitrary app service.
        result = [
            service
            for name, service in parsed["services"].items()
            if name not in {"db", "postgres", "redis", "pgbouncer"}
            and (service.get("env_keys") or service.get("env_files"))
        ]
    return result


def audit(
    env_keys: set[str],
    compose_parses: list[dict[str, Any]],
    container_keys: set[str] | None = None,
) -> dict[str, Any]:
    app_env_keys: set[str] = set()
    forward_all = False
    refs: set[str] = set()
    required: set[str] = set()
    for parsed in compose_parses:
        refs |= parsed["refs"]
        required |= parsed["required"]
        for service in _app_services(parsed):
            app_env_keys |= set(service.get("env_keys", set()))
            if service.get("env_files"):
                forward_all = True

    stale_env = [] if forward_all else sorted(env_keys - refs - app_env_keys)
    missing_required = sorted(required - env_keys)
    compose_literal = sorted(app_env_keys - refs) if not forward_all else sorted(app_env_keys - env_keys - refs)
    expected_container = set(app_env_keys)
    if forward_all:
        expected_container |= env_keys

    result: dict[str, Any] = {
        "ok": True,
        "envKeyCount": len(env_keys),
        "forwardAllViaEnvFile": forward_all,
        "staleEnvKeys": stale_env,
        "missingRequiredEnvKeys": missing_required,
        "composeLiteralKeys": compose_literal,
        "expectedContainerKeyCount": len(expected_container),
        "containerChecked": container_keys is not None,
        "missingInContainer": [],
        "extraInContainer": [],
    }
    if container_keys is not None:
        missing_in_container = sorted(expected_container - container_keys)
        extra_in_container = sorted(
            key
            for key in container_keys
            if key not in expected_container and key.startswith(APP_PREFIXES)
        )
        result["missingInContainer"] = missing_in_container
        result["extraInContainer"] = extra_in_container

    drift = bool(
        result["staleEnvKeys"]
        or result["missingRequiredEnvKeys"]
        or result["missingInContainer"]
        or result["extraInContainer"]
    )
    result["ok"] = not drift
    result["status"] = "OK" if not drift else "DRIFT"
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--env-file", required=True, help="Path to the VM env file (values are never printed).")
    parser.add_argument("--compose-file", required=True, help="Base compose YAML file.")
    parser.add_argument("--override-file", help="Optional operator compose override YAML file.")
    parser.add_argument(
        "--container-env-file",
        help="Optional snapshot of running container env (docker inspect lines or JSON array).",
    )
    parser.add_argument("--output", choices=["json", "text"], default="json")
    args = parser.parse_args(argv)
    try:
        env_path = Path(args.env_file)
        compose_path = Path(args.compose_file)
        if not env_path.is_file() or not compose_path.is_file():
            print(json.dumps({"ok": False, "error": "unreadable_input"}, sort_keys=True))
            return 1
        env_keys = parse_env_keys(env_path)
        parses = [parse_compose(compose_path)]
        if args.override_file:
            override_path = Path(args.override_file)
            if not override_path.is_file():
                print(json.dumps({"ok": False, "error": "unreadable_override"}, sort_keys=True))
                return 1
            parses.append(parse_compose(override_path))
        container_keys = None
        if args.container_env_file:
            container_path = Path(args.container_env_file)
            if not container_path.is_file():
                print(json.dumps({"ok": False, "error": "unreadable_container_env"}, sort_keys=True))
                return 1
            container_keys = parse_container_keys(container_path)
    except (OSError, ValueError) as exc:
        print(json.dumps({"ok": False, "error": f"parse_error:{exc.__class__.__name__}"}, sort_keys=True))
        return 1

    summary = audit(env_keys, parses, container_keys)
    if args.output == "text":
        print(f"{summary['status']} env_keys={summary['envKeyCount']} "
              f"stale={len(summary['staleEnvKeys'])} "
              f"missing_required={len(summary['missingRequiredEnvKeys'])} "
              f"missing_in_container={len(summary['missingInContainer'])} "
              f"extra_in_container={len(summary['extraInContainer'])}")
        for label in ("staleEnvKeys", "missingRequiredEnvKeys", "missingInContainer", "extraInContainer"):
            if summary[label]:
                print(f"{label}: {', '.join(summary[label])}")
    else:
        print(json.dumps(summary, indent=2, sort_keys=True))
    return 0 if summary["ok"] else 2


if __name__ == "__main__":
    sys.exit(main())

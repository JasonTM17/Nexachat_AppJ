"""Fail-closed Docker identity for disposable E2E database operations.

A symbolic container name or loopback API is not proof of DB isolation.
A fixture provisioner must label its newly created DB and export the matching
per-run UUID and exact DB name. Never label an existing production database.
"""
from __future__ import annotations

import os
import re
import subprocess
import uuid
from dataclasses import dataclass


class FixtureDbRefused(ValueError):
    """No SQL may run when the selected target cannot be attested."""


@dataclass(frozen=True)
class FixtureDb:
    host: str
    container_id: str
    environment: dict[str, str]

    def exec_args(self, *args: str) -> list[str]:
        return ["docker", "--host", self.host, "exec", "-i", self.container_id, *args]


def _checked_text(argv: list[str], env: dict[str, str]) -> str:
    try:
        result = subprocess.run(argv, env=env, capture_output=True, text=True,
                                timeout=10, check=False)
    except (OSError, subprocess.TimeoutExpired) as err:
        raise FixtureDbRefused("Docker fixture inspection unavailable") from err
    if result.returncode != 0:
        raise FixtureDbRefused("Docker fixture inspection failed")
    return result.stdout.strip()


def attest_fixture_db(container: str, db_name: str) -> FixtureDb:
    """Inspect local Docker only and pin the exact running container ID.

    Inspect only non-secret metadata; do not print or read Config.Env.
    Reject absent/mismatched opt-in before psql. Explicit --host and a
    scrubbed environment ensure inspection and SQL use the same local daemon.
    """
    expected = os.environ.get("NEXACHAT_E2E_FIXTURE_ID", "")
    try:
        if str(uuid.UUID(expected)) != expected:
            raise ValueError()
    except (ValueError, AttributeError):
        raise FixtureDbRefused("NEXACHAT_E2E_FIXTURE_ID must be a per-run UUID") from None
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", container):
        raise FixtureDbRefused("Invalid fixture container identifier")
    if (container != os.environ.get("NEXACHAT_E2E_DB_CONTAINER")
            or db_name != os.environ.get("NEXACHAT_E2E_DB_NAME")
            or not re.fullmatch(r"[A-Za-z0-9_]+", db_name)):
        raise FixtureDbRefused("DB target must match explicit fixture bindings")
    env = dict(os.environ)
    host, context = env.get("DOCKER_HOST"), env.get("DOCKER_CONTEXT")
    if host and context:
        raise FixtureDbRefused("Conflicting Docker endpoint selections")
    if not host:
        argv = ["docker", "context", "inspect"]
        if context:
            argv.append(context)
        argv.extend(["--format", "{{.Endpoints.docker.Host}}"])
        host = _checked_text(argv, env)
    # Local Unix sockets or the local Windows named-pipe namespace only.
    if not (re.fullmatch(r"unix:///[^\r\n]+", host)
            or re.fullmatch(r"npipe:////\./pipe/[A-Za-z0-9_.-]+", host)):
        raise FixtureDbRefused("Docker endpoint is not a local socket")
    for key in ("DOCKER_HOST", "DOCKER_CONTEXT", "DOCKER_TLS_VERIFY", "DOCKER_CERT_PATH"):
        env.pop(key, None)
    fmt = ('{{.Id}}|{{.State.Running}}|{{index .Config.Labels "io.nexachat.e2e.fixture"}}'
           '|{{index .Config.Labels "io.nexachat.e2e.db"}}')
    fields = _checked_text(["docker", "--host", host, "inspect", "--type", "container",
                            "--format", fmt, container], env).split("|")
    if (len(fields) != 4 or not re.fullmatch(r"[0-9a-f]{64}", fields[0])
            or fields[1:] != ["true", expected, db_name]):
        raise FixtureDbRefused("Running Docker DB lacks the matching disposable fixture labels")
    return FixtureDb(host, fields[0], env)

"""Offline tests for tools/ops/vm_env_drift.py (synthetic temp files only)."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent
if str(TOOLS) not in sys.path:
    sys.path.insert(0, str(TOOLS))

import vm_env_drift  # noqa: E402

SECRET_A = "synthetic-secret-value-alpha-123"
SECRET_B = "synthetic-secret-value-bravo-456"

BASE_COMPOSE = """
services:
  app:
    image: nexachat-app:1.0.0
    environment:
      SPRING_PROFILES_ACTIVE: prod,json-logs
      DATABASE_URL: ${DATABASE_URL:-jdbc:postgresql://db:5432/nexachat}
      DATABASE_USER: ${DATABASE_USER:?Set DATABASE_USER}
      DATABASE_PASSWORD: ${DATABASE_PASSWORD:?Set DATABASE_PASSWORD}
      JWT_SECRET: ${JWT_SECRET:?Set JWT_SECRET}
      NEXACHAT_TRUSTED_PROXY_CIDRS: ${NEXACHAT_TRUSTED_PROXY_CIDRS:-}
    ports:
      - "${APP_BIND_ADDR:-127.0.0.1}:8080:8080"
  db:
    image: postgres:16-alpine
    environment:
      POSTGRES_PASSWORD: ${DATABASE_PASSWORD:?Set DATABASE_PASSWORD}
"""

OVERRIDE_COMPOSE = """
services:
  app:
    image: nexachat-app:azure-prod
    environment:
      SPRING_PROFILES_ACTIVE: prod,json-logs,render
      NEXACHAT_OPERATOR_EXTRA: ${NEXACHAT_OPERATOR_EXTRA:?Set NEXACHAT_OPERATOR_EXTRA}
"""


class VmEnvDriftTests(unittest.TestCase):
    def _write(self, root: Path, name: str, content: str) -> Path:
        path = root / name
        path.write_text(content, encoding="utf-8")
        return path

    def test_clean_files_exit_zero_and_never_print_secret_values(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = self._write(
                root,
                "prod.env",
                "\n".join(
                    [
                        f"DATABASE_URL=jdbc:postgresql://db:5432/nexachat?password={SECRET_A}",
                        "DATABASE_USER=nexachat",
                        f"DATABASE_PASSWORD={SECRET_A}",
                        f"JWT_SECRET={SECRET_B}",
                        "APP_BIND_ADDR=127.0.0.1",
                        "NEXACHAT_OPERATOR_EXTRA=enabled",
                        f"UNUSED_LOOKALIKE={SECRET_A}",
                    ]
                )
                + "\n",
            )
            # Remove the intentionally stale key for the clean case.
            env.write_text(
                "\n".join(
                    [
                        f"DATABASE_URL=jdbc:postgresql://db:5432/nexachat?password={SECRET_A}",
                        "DATABASE_USER=nexachat",
                        f"DATABASE_PASSWORD={SECRET_A}",
                        f"JWT_SECRET={SECRET_B}",
                        "NEXACHAT_TRUSTED_PROXY_CIDRS=127.0.0.1/32",
                        "APP_BIND_ADDR=127.0.0.1",
                        "NEXACHAT_OPERATOR_EXTRA=enabled",
                    ]
                )
                + "\n",
                encoding="utf-8",
            )
            compose = self._write(root, "compose.yml", BASE_COMPOSE)
            override = self._write(root, "override.yml", OVERRIDE_COMPOSE)
            container = self._write(
                root,
                "container.env",
                "\n".join(
                    [
                        "DATABASE_URL=jdbc:postgresql://db/nexachat",
                        "DATABASE_USER=nexachat",
                        f"DATABASE_PASSWORD={SECRET_A}",
                        "JWT_SECRET=redacted",
                        "NEXACHAT_TRUSTED_PROXY_CIDRS=127.0.0.1/32",
                        "SPRING_PROFILES_ACTIVE=prod,json-logs,render",
                        "NEXACHAT_OPERATOR_EXTRA=enabled",
                    ]
                )
                + "\n",
            )

            summary = vm_env_drift.audit(
                vm_env_drift.parse_env_keys(env),
                [vm_env_drift.parse_compose(compose), vm_env_drift.parse_compose(override)],
                vm_env_drift.parse_container_keys(container),
            )

            self.assertTrue(summary["ok"], summary)
            self.assertEqual(summary["status"], "OK")
            self.assertEqual(summary["staleEnvKeys"], [])
            self.assertEqual(summary["missingRequiredEnvKeys"], [])
            rendered = json.dumps(summary)
            self.assertNotIn(SECRET_A, rendered)
            self.assertNotIn(SECRET_B, rendered)
            self.assertNotIn(tmp, rendered)

    def test_stale_env_key_missing_required_and_container_drift_exit_two(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = self._write(
                root,
                "prod.env",
                f"DATABASE_USER=nexachat\nOLD_STALE_KEY={SECRET_A}\nAPP_BIND_ADDR=127.0.0.1\n",
            )
            compose = self._write(root, "compose.yml", BASE_COMPOSE)
            override = self._write(root, "override.yml", OVERRIDE_COMPOSE)
            container = self._write(
                root,
                "container.env",
                f"NEXACHAT_LEGACY_OVERRIDE={SECRET_A}\nPATH=/usr/bin\n",
            )

            result = vm_env_drift.audit(
                vm_env_drift.parse_env_keys(env),
                [vm_env_drift.parse_compose(compose), vm_env_drift.parse_compose(override)],
                vm_env_drift.parse_container_keys(container),
            )

            self.assertFalse(result["ok"])
            self.assertEqual(result["status"], "DRIFT")
            self.assertIn("OLD_STALE_KEY", result["staleEnvKeys"])
            self.assertIn("DATABASE_PASSWORD", result["missingRequiredEnvKeys"])
            self.assertIn("JWT_SECRET", result["missingRequiredEnvKeys"])
            self.assertIn("NEXACHAT_OPERATOR_EXTRA", result["missingRequiredEnvKeys"])
            self.assertIn("DATABASE_PASSWORD", result["missingInContainer"])
            self.assertIn("NEXACHAT_LEGACY_OVERRIDE", result["extraInContainer"])
            self.assertNotIn("PATH", result["extraInContainer"])

    def test_env_file_forwarding_skips_stale_and_expects_env_keys_in_container(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = self._write(root, "prod.env", "OLD_STALE_KEY=1\nDATABASE_USER=nexachat\n")
            base = self._write(root, "compose.yml", BASE_COMPOSE)
            override = self._write(
                root,
                "override.yml",
                "services:\n  app:\n    env_file:\n      - /opt/nexachat/prod.env\n",
            )
            parsed = [vm_env_drift.parse_compose(base), vm_env_drift.parse_compose(override)]
            result = vm_env_drift.audit(vm_env_drift.parse_env_keys(env), parsed, set())
            self.assertTrue(result["forwardAllViaEnvFile"])
            self.assertEqual(result["staleEnvKeys"], [])
            self.assertIn("OLD_STALE_KEY", result["missingInContainer"])

    def test_cli_exit_codes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            env = self._write(root, "prod.env", "DATABASE_USER=nexachat\n")
            compose = self._write(root, "compose.yml", BASE_COMPOSE)
            code = vm_env_drift.main(
                ["--env-file", str(env), "--compose-file", str(compose), "--output", "text"]
            )
            self.assertEqual(code, 2)
            missing = vm_env_drift.main(
                ["--env-file", str(root / "missing.env"), "--compose-file", str(compose)]
            )
            self.assertEqual(missing, 1)


if __name__ == "__main__":
    unittest.main()

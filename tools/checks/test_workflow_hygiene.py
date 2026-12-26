"""Static guardrails for CI/release workflow hygiene."""

from __future__ import annotations

import re
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
WORKFLOWS = REPO_ROOT / ".github" / "workflows"


def workflow_text(name: str) -> str:
    return (WORKFLOWS / name).read_text(encoding="utf-8")


def job_blocks(text: str) -> dict[str, list[str]]:
    lines = text.splitlines()
    jobs: dict[str, list[str]] = {}
    in_jobs = False
    current: str | None = None
    for line in lines:
        if line.strip() == "jobs:" and not line.startswith(" "):
            in_jobs = True
            continue
        if not in_jobs:
            continue
        if line.strip() and not line.startswith(" "):
            break
        if line.strip() and not line.lstrip().startswith("#"):
            match = re.match(r"^  ([A-Za-z0-9_-]+):\s*$", line)
            if match:
                current = match.group(1)
                jobs[current] = []
                continue
        if current is not None:
            jobs[current].append(line)
    return jobs


class CiWorkflowHygieneTest(unittest.TestCase):
    def setUp(self) -> None:
        self.ci = workflow_text("ci.yml")
        self.jobs = job_blocks(self.ci)

    def test_every_ci_job_has_a_timeout(self) -> None:
        self.assertGreaterEqual(len(self.jobs), 10)
        for name, block in self.jobs.items():
            with self.subTest(job=name):
                matches = re.findall(
                    r"(?m)^    timeout-minutes:\s*(\d+)\s*$", "\n".join(block)
                )
                self.assertEqual(len(matches), 1, f"{name} must set one timeout-minutes")
                self.assertGreater(int(matches[0]), 0)
                self.assertLessEqual(int(matches[0]), 120)

    def test_admin_web_does_not_build_the_spa_twice(self) -> None:
        block = "\n".join(
            line for line in self.jobs["admin-web"] if not line.lstrip().startswith("#")
        )
        self.assertNotIn("npm run build", block)
        for required in (
            "npm run lint",
            "npm run typecheck",
            "npm test",
            "bash admin-web/scripts/build-site-bundle.sh",
        ):
            with self.subTest(required=required):
                self.assertIn(required, block)

    def test_desktop_jobs_use_npm_cache(self) -> None:
        for workflow, job in (
            ("ci.yml", "desktop-test"),
            ("desktop-release.yml", "build"),
        ):
            with self.subTest(workflow=workflow, job=job):
                block = "\n".join(job_blocks(workflow_text(workflow))[job])
                self.assertIn("cache: npm", block)
                self.assertIn("cache-dependency-path: desktop/package-lock.json", block)

    def test_publish_container_pins_docker_actions_and_enables_gha_cache(self) -> None:
        block = "\n".join(self.jobs["publish-container"])
        self.assertRegex(
            block, r"uses:\s+docker/setup-buildx-action@[0-9a-f]{40}\s+#\s+v"
        )
        self.assertRegex(
            block, r"uses:\s+docker/build-push-action@[0-9a-f]{40}\s+#\s+v"
        )
        self.assertIn("cache-from: type=gha,scope=nexachat-server-image", block)
        self.assertIn("cache-to: type=gha,mode=max,scope=nexachat-server-image", block)


class DesktopReleaseWorkflowTest(unittest.TestCase):
    def test_stage_release_is_limited_to_desktop_tags(self) -> None:
        text = workflow_text("desktop-release.yml")
        stage = "\n".join(job_blocks(text)["stage-release"])
        conditions = re.findall(r"(?m)^    if:\s*(.+?)\s*$", stage)
        self.assertEqual(conditions, ["startsWith(github.ref, 'refs/tags/desktop-v')"])
        self.assertNotIn("--draft", stage)

    def test_publish_release_still_uploads_desktop_artifacts(self) -> None:
        publish = workflow_text("publish-release.yml")
        self.assertIn("nexachat-desktop-macos", publish)
        self.assertIn("nexachat-desktop-windows", publish)
        self.assertIn("nexachat-desktop-linux", publish)
        self.assertIn("gh release upload", publish)


if __name__ == "__main__":
    unittest.main()

"""Contract test ensuring container builds bake release identity metadata."""

from pathlib import Path
import re
import unittest

REPO_ROOT = Path(__file__).resolve().parents[2]
REQUIRED_VARS = (
    "NEXACHAT_BUILD_SHA",
    "NEXACHAT_BUILD_VERSION",
    "NEXACHAT_BUILD_BUILT_AT",
)


class DockerfileBuildMetadataTest(unittest.TestCase):
    def test_dockerfile_declares_metadata_args_and_envs_in_final_stage(self) -> None:
        text = (REPO_ROOT / "server" / "Dockerfile").read_text(encoding="utf-8")
        marker = "FROM runtime AS final"
        self.assertIn(marker, text)
        final_stage = text.split(marker, 1)[1]

        cds_copy = "COPY --from=cds /app/application.jsa /app/application.jsa"
        self.assertIn(cds_copy, final_stage)
        after_cds = final_stage.split(cds_copy, 1)[1]

        for name in REQUIRED_VARS:
            with self.subTest(var=name):
                self.assertRegex(after_cds, rf"(?m)^ARG\s+{re.escape(name)}=")
                self.assertRegex(after_cds, rf"{re.escape(name)}=\$\{{{re.escape(name)}\}}")

        self.assertIn("COPY --chown=nexachat:nexachat RELEASE_VERSION /app/release-version", after_cds)
        self.assertIn("date -u +%Y-%m-%dT%H:%M:%SZ > /app/build-built-at", after_cds)

    def test_server_release_version_matches_newest_changelog_heading(self) -> None:
        release_version = (REPO_ROOT / "server" / "RELEASE_VERSION").read_text(encoding="utf-8").strip()
        changelog = (REPO_ROOT / "CHANGELOG.md").read_text(encoding="utf-8")
        match = re.search(r"(?m)^## \[(\d+\.\d+\.\d+)\]", changelog)
        self.assertIsNotNone(match, "CHANGELOG.md has no released semver heading")
        self.assertEqual(release_version, match.group(1))

    def test_ci_publish_container_passes_metadata_build_args(self) -> None:
        text = (REPO_ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
        self.assertIn("publish-container:", text)
        publish_section = text.split("publish-container:", 1)[1]

        for name in REQUIRED_VARS:
            with self.subTest(var=name):
                self.assertIn(f'--build-arg "{name}=', publish_section)

        self.assertIn("tools/checks/test_dockerfile_build_metadata.py", text)

    def test_ops_release_metadata_reads_same_env_vars(self) -> None:
        java_path = (
            REPO_ROOT
            / "server"
            / "src"
            / "main"
            / "java"
            / "com"
            / "nexachat"
            / "admin"
            / "model"
            / "OpsReleaseMetadata.java"
        )
        text = java_path.read_text(encoding="utf-8")
        for name in REQUIRED_VARS:
            with self.subTest(var=name):
                self.assertIn(f'"{name}"', text)


if __name__ == "__main__":
    unittest.main()

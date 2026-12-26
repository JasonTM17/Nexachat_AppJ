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

    def test_ci_publish_container_uses_cached_buildx_with_metadata(self) -> None:
        text = (REPO_ROOT / ".github" / "workflows" / "ci.yml").read_text(encoding="utf-8")
        self.assertIn("publish-container:", text)
        publish_section = text.split("publish-container:", 1)[1]

        buildx = re.search(
            r"uses:\s+docker/setup-buildx-action@([0-9a-f]{40})\b", publish_section
        )
        self.assertIsNotNone(buildx, "publish-container must pin docker/setup-buildx-action to a full SHA")
        build_push = re.search(
            r"uses:\s+docker/build-push-action@([0-9a-f]{40})\b", publish_section
        )
        self.assertIsNotNone(build_push, "publish-container must pin docker/build-push-action to a full SHA")
        self.assertLess(buildx.start(), build_push.start(), "Buildx must be set up before the build")

        for expected in (
            "context: server",
            "file: server/Dockerfile",
            "push: true",
            "cache-from: type=gha,scope=nexachat-server-image",
            "cache-to: type=gha,mode=max,scope=nexachat-server-image",
            "echo \"short_sha=${SHA::7}\"",
            "docker login ghcr.io",
        ):
            with self.subTest(expected=expected):
                self.assertIn(expected, publish_section)

        build_args = self._yaml_block(publish_section, "build-args")
        self.assertEqual(
            build_args,
            [
                "NEXACHAT_BUILD_SHA=${{ github.sha }}",
                "NEXACHAT_BUILD_VERSION=${{ steps.meta.outputs.version }}",
                "NEXACHAT_BUILD_BUILT_AT=${{ steps.meta.outputs.built_at }}",
            ],
        )
        self.assertEqual(
            set(name.split("=", 1)[0] for name in build_args),
            set(REQUIRED_VARS),
        )
        self.assertNotIn("secrets.", "\n".join(build_args))
        self.assertNotIn("TOKEN", "\n".join(build_args))

        self.assertEqual(
            self._yaml_block(publish_section, "labels"),
            [
                "org.opencontainers.image.source=https://github.com/${{ github.repository }}",
                "org.opencontainers.image.revision=${{ github.sha }}",
                "org.opencontainers.image.version=${{ steps.meta.outputs.version }}",
                "org.opencontainers.image.created=${{ steps.meta.outputs.built_at }}",
            ],
        )
        self.assertEqual(
            self._yaml_block(publish_section, "tags"),
            [
                "${{ steps.meta.outputs.image }}:latest",
                "${{ steps.meta.outputs.image }}:sha-${{ steps.meta.outputs.short_sha }}",
            ],
        )
        self.assertIn("tools/checks/test_dockerfile_build_metadata.py", text)

    def _yaml_block(self, section: str, key: str) -> list[str]:
        lines = section.splitlines()
        for index, line in enumerate(lines):
            if line.strip() == f"{key}: |":
                indent = len(line) - len(line.lstrip())
                values: list[str] = []
                for following in lines[index + 1 :]:
                    if not following.strip():
                        continue
                    following_indent = len(following) - len(following.lstrip())
                    if following_indent <= indent:
                        break
                    values.append(following.strip())
                return values
        self.fail(f"missing `{key}: |` block in publish-container job")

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

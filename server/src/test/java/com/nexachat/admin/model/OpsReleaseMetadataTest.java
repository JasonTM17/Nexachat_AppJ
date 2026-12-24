package com.nexachat.admin.model;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.admin.controller.RuntimeMetaController;
class OpsReleaseMetadataTest {

    @Test
    void releaseShaFallsBackThroughDocumentedEnvironmentVariables() {
        for (String key : new String[]{"NEXACHAT_BUILD_SHA", "SOURCE_COMMIT", "GITHUB_SHA",
                "RENDER_GIT_COMMIT", "VERCEL_GIT_COMMIT_SHA"}) {
            MockEnvironment env = new MockEnvironment();
            env.setProperty(key, "3D1273BE4");
            assertThat(OpsReleaseMetadata.resolve(env).releaseSha())
                    .as(key)
                    .isEqualTo("3d1273be4");
        }

        MockEnvironment precedence = new MockEnvironment();
        precedence.setProperty("SOURCE_COMMIT", "1111111");
        precedence.setProperty("NEXACHAT_BUILD_SHA", "2222222");
        assertThat(OpsReleaseMetadata.resolve(precedence).releaseSha()).isEqualTo("2222222");

        assertThat(OpsReleaseMetadata.resolve(new MockEnvironment()))
                .isEqualTo(OpsReleaseMetadata.ReleaseMetadata.unknown());
    }

    @Test
    void versionBuiltAtAndUnsafeValuesAreSanitized() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("nexachat.build.version", "v1.2.103");
        env.setProperty("NEXACHAT_BUILD_BUILT_AT", "2026-12-23T01:02:03Z");
        OpsReleaseMetadata.ReleaseMetadata info = OpsReleaseMetadata.resolve(env);
        assertThat(info.version()).isEqualTo("v1.2.103");
        assertThat(info.builtAt()).isEqualTo("2026-12-23T01:02:03Z");
        assertThat(info.hasVersion()).isTrue();
        assertThat(info.hasReleaseSha()).isFalse();

        MockEnvironment epoch = new MockEnvironment();
        epoch.setProperty("SOURCE_DATE_EPOCH", "1797987723");
        assertThat(OpsReleaseMetadata.resolve(epoch).builtAt()).isEqualTo("2026-12-23T01:02:03Z");

        MockEnvironment unsafe = new MockEnvironment();
        unsafe.setProperty("nexachat.build.sha", "<script>alert(1)</script>");
        unsafe.setProperty("nexachat.build.version", "bad value with spaces");
        unsafe.setProperty("BUILD_TIMESTAMP", "2026-12-23T01:02:03Z\ninjected");
        OpsReleaseMetadata.ReleaseMetadata dropped = OpsReleaseMetadata.resolve(unsafe);
        assertThat(dropped.releaseSha()).isEqualTo("unknown");
        assertThat(dropped.version()).isEqualTo("unknown");
        assertThat(dropped.builtAt()).isEqualTo("unknown");
    }

    @Test
    void runtimeMetaControllerReturnsMinimalNoStorePayload() {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("GITHUB_SHA", "3d1273be4");
        env.setProperty("NEXACHAT_APP_VERSION", "v1.2.102");
        env.setProperty("BUILD_TIMESTAMP", "2026-12-23T02:00:00Z");
        RuntimeMetaController controller = new RuntimeMetaController(new OpsReleaseMetadata(env));

        ResponseEntity<OpsReleaseMetadata.ReleaseMetadata> response = controller.runtime();

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isEqualTo(
                new OpsReleaseMetadata.ReleaseMetadata("3d1273be4", "v1.2.102", "2026-12-23T02:00:00Z"));
    }
}

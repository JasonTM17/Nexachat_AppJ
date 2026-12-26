package com.nexachat.notification.webpush;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebPushEndpointValidatorTest {

    @Test
    void acceptsKnownBrowserPushServicesAndExtractsOrigin() {
        for (String url : List.of(
                "https://fcm.googleapis.com/fcm/send/abc123",
                "https://updates.push.services.mozilla.com/wpush/v2/xyz",
                "https://wns2-bn3p.notify.windows.com/w/?token=1",
                "https://web.push.apple.com/QAbc123")) {
            URI parsed = WebPushEndpointValidator.validateAndParse(url, List.of());
            assertThat(parsed.getScheme()).isEqualTo("https");
            assertThat(WebPushEndpointValidator.extractOrigin(parsed))
                    .isEqualTo("https://" + parsed.getHost().toLowerCase());
        }
    }

    @Test
    void rejectsSsrfVectorsAndUnsupportedHosts() {
        for (String bad : List.of(
                "",
                "http://fcm.googleapis.com/fcm/send/abc",
                "https://localhost/push",
                "https://127.0.0.1/push",
                "https://169.254.169.254/latest/meta-data",
                "https://[::1]/push",
                "https://user:pass@fcm.googleapis.com/fcm/send/abc",
                "https://evil.example.com/push",
                "https://fcm.googleapis.com.evil.com/push",
                "https://fcm.googleapis.com/" + "a".repeat(2050))) {
            assertThatThrownBy(() -> WebPushEndpointValidator.validateAndParse(bad, List.of()))
                    .as("Expected rejection for: " + bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void allowsConfiguredTestHostOverride() {
        URI uri = WebPushEndpointValidator.validateAndParse("http://127.0.0.1:18080/push", List.of("127.0.0.1"));
        assertThat(WebPushEndpointValidator.extractOrigin(uri)).isEqualTo("http://127.0.0.1:18080");
    }
}

package com.nexachat.admin.service;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.admin.config.AdminProperties;
class AdminPasskeyServiceTest {

    @Test
    void labelsAreStrippedBoundedAndRejectNul() {
        assertThat(AdminPasskeyService.normalizeLabel(null)).isNull();
        assertThat(AdminPasskeyService.normalizeLabel("   ")).isNull();
        assertThat(AdminPasskeyService.normalizeLabel("  Windows Hello  ")).isEqualTo("Windows Hello");
        assertThat(AdminPasskeyService.normalizeLabel("x".repeat(100))).hasSize(100);
        assertThat(AdminPasskeyService.normalizeLabel("  " + "x".repeat(100) + "  ")).hasSize(100);

        IllegalArgumentException tooLong = catchThrowableOfType(IllegalArgumentException.class,
                () -> AdminPasskeyService.normalizeLabel("x".repeat(101)));
        assertThat(tooLong).isNotNull().hasMessage("label-too-long");

        IllegalArgumentException rawTooLong = catchThrowableOfType(IllegalArgumentException.class,
                () -> AdminPasskeyService.normalizeLabel(" ".repeat(150) + "x".repeat(60)));
        assertThat(rawTooLong).isNotNull().hasMessage("label-too-long");

        IllegalArgumentException nul = catchThrowableOfType(IllegalArgumentException.class,
                () -> AdminPasskeyService.normalizeLabel("Yubi\u0000Key"));
        assertThat(nul).isNotNull().hasMessage("label-invalid");
    }

    @Test
    void transportsKeepOrderDedupeAndDropUnknownOrBlankValues() {
        assertThat(AdminPasskeyService.normalizeTransports(null)).isEmpty();
        assertThat(AdminPasskeyService.normalizeTransports(List.of())).isEmpty();
        assertThat(AdminPasskeyService.normalizeTransports(List.of(" USB ", "internal", "internal", "unknown", "Hybrid")))
                .containsExactly("usb", "internal", "hybrid");
        assertThat(AdminPasskeyService.normalizeTransports(Arrays.asList("nfc", null, "", "ble")))
                .containsExactly("nfc", "ble");
        assertThat(AdminPasskeyService.normalizeTransports(List.of("smart-card"))).isEmpty();
        assertThat(String.join(",", AdminPasskeyService.normalizeTransports(
                List.of("internal", "hybrid", "usb", "nfc", "ble"))))
                .hasSizeLessThanOrEqualTo(64);
    }

    @Test
    void passkeyPropertiesDefaultDeriveRpIdAndClampTimeout() {
        AdminProperties defaults = new AdminProperties(null, null, null, null);
        assertThat(defaults.passkey().rpId()).isEmpty();
        assertThat(defaults.passkey().rpName()).isEqualTo("NexaChat Admin");
        assertThat(defaults.passkey().timeoutMs()).isEqualTo(300_000L);
        assertThat(defaults.effectivePasskeyRpId()).isEqualTo("nexachat.io.vn");

        AdminProperties derived = new AdminProperties(
                List.of(" https://admin.nexachat.test ", "https://other.example"), null, null, null);
        // Leading whitespace makes the first origin invalid for URI parsing; the
        // next valid origin supplies the RP ID host.
        assertThat(derived.effectivePasskeyRpId()).isEqualTo("other.example");

        AdminProperties firstValid = new AdminProperties(
                List.of("https://admin.nexachat.test", "https://other.example"), null, null, null);
        assertThat(firstValid.effectivePasskeyRpId()).isEqualTo("admin.nexachat.test");
        assertThat(firstValid.isAllowedOrigin("https://admin.nexachat.test")).isTrue();
        assertThat(firstValid.isAllowedOrigin("https://admin.nexachat.test/")).isFalse();

        AdminProperties configured = new AdminProperties(
                List.of("https://admin.nexachat.test"), null, null,
                new AdminProperties.Passkey(" nexachat.io.vn ", " Custom RP ", 120_000L));
        assertThat(configured.effectivePasskeyRpId()).isEqualTo("nexachat.io.vn");
        assertThat(configured.passkey().rpName()).isEqualTo("Custom RP");
        assertThat(configured.passkey().timeoutMs()).isEqualTo(120_000L);

        assertThat(new AdminProperties.Passkey("", " ", 5_000L).timeoutMs()).isEqualTo(300_000L);
        assertThat(new AdminProperties.Passkey("", " ", null).timeoutMs()).isEqualTo(300_000L);
        assertThat(new AdminProperties.Passkey("", null, 10_000_000L).timeoutMs()).isEqualTo(300_000L);
        assertThat(new AdminProperties.Passkey("", null, 10_000L).timeoutMs()).isEqualTo(10_000L);
        assertThat(new AdminProperties.Passkey("", null, 600_000L).rpName()).isEqualTo("NexaChat Admin");
    }
}

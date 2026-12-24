package com.nexachat.admin.support;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class TotpCodecTest {

    /** RFC 6238 Appendix B test secret "12345678901234567890" in base32. */
    private static final String RFC_VECTOR = "GEZDGNBV" + "GY3TQOJQ" + "GEZDGNBV" + "GY3TQOJQ";

    @Test
    void matchesRfc6238Sha1VectorsTruncatedToSixDigits() {
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(59L))).isEqualTo("287082");
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(1111111109L))).isEqualTo("081804");
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(1111111111L))).isEqualTo("050471");
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(1234567890L))).isEqualTo("005924");
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(2000000000L))).isEqualTo("279037");
        assertThat(TotpCodec.codeAt(RFC_VECTOR, TotpCodec.currentStep(20000000000L))).isEqualTo("353130");
    }

    @Test
    void generatesBase32SecretAndOtpauthUri() {
        String secret = TotpCodec.generateSecret();
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(TotpCodec.generateSecret()).isNotEqualTo(secret);

        String uri = TotpCodec.otpauthUri(secret, "NexaChat Admin", "owner@example.com");
        assertThat(uri)
                .startsWith("otpauth://totp/NexaChat%20Admin:owner%40example.com?")
                .contains("secret=" + secret)
                .contains("issuer=NexaChat%20Admin")
                .contains("algorithm=SHA1")
                .contains("digits=6")
                .contains("period=30");
    }

    @Test
    void verifyAcceptsOneStepSkewAndRejectsOutsideWindowOrMalformedCodes() {
        long step = TotpCodec.currentStep(1_800_000_000L);
        String current = TotpCodec.codeAt(RFC_VECTOR, step);
        assertThat(TotpCodec.verify(RFC_VECTOR, current, step, TotpCodec.DEFAULT_WINDOW)).isEqualTo(step);
        assertThat(TotpCodec.verify(RFC_VECTOR, TotpCodec.codeAt(RFC_VECTOR, step - 1), step, 1))
                .isEqualTo(step - 1);
        assertThat(TotpCodec.verify(RFC_VECTOR, TotpCodec.codeAt(RFC_VECTOR, step + 1), step, 1))
                .isEqualTo(step + 1);
        assertThat(TotpCodec.verify(RFC_VECTOR, TotpCodec.codeAt(RFC_VECTOR, step + 2), step, 1))
                .isEqualTo(-1L);
        assertThat(TotpCodec.verify(RFC_VECTOR, "12345", step, 1)).isEqualTo(-1L);
        assertThat(TotpCodec.verify(RFC_VECTOR, "abcdef", step, 1)).isEqualTo(-1L);
        assertThat(TotpCodec.verify(RFC_VECTOR, null, step, 1)).isEqualTo(-1L);
        assertThatThrownBy(() -> TotpCodec.codeAt("not-base32!", 1)).isInstanceOf(IllegalArgumentException.class);
    }
}

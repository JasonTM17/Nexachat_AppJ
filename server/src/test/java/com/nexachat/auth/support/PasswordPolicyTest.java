package com.nexachat.auth.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
public class PasswordPolicyTest {

    @Test
    public void bcryptRejectsPast72BytesAndThePolicyRejectsThatSecret() {
        String full = "é".repeat(40);
        byte[] utf8 = full.getBytes(StandardCharsets.UTF_8);
        assertThat(utf8.length).isGreaterThan(PasswordPolicy.MAX_UTF8_BYTES);

        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
        assertThatThrownBy(() -> encoder.encode(full))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("72 bytes");

        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable(full))
                .isInstanceOf(ApiException.class);
        String prefix = new String(Arrays.copyOf(utf8, PasswordPolicy.MAX_UTF8_BYTES), StandardCharsets.UTF_8);
        assertThat(PasswordPolicy.fitsBcrypt(prefix)).isTrue();
        assertThat(encoder.matches(prefix, encoder.encode(prefix))).isTrue();
        assertThat(PasswordPolicy.fitsBcrypt("secret123\u0000more")).isFalse();
    }

    @Test
    public void registerablePasswordsRequireEightCharactersWhileLoginCandidatesStayPermissive() {
        // Login still compares short legacy secrets; only new passwords have a floor.
        assertThat(PasswordPolicy.fitsBcrypt("short")).isTrue();

        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable("a"))
                .isInstanceOf(ApiException.class)
                .extracting(exception -> ((ApiException) exception).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable("1234567"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable("é".repeat(4)))
                .isInstanceOf(ApiException.class);

        PasswordPolicy.requireRegisterable("12345678");
        PasswordPolicy.requireRegisterable("a".repeat(72));

        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable("a".repeat(73)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable("secret12\u0000"))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> PasswordPolicy.requireRegisterable(null))
                .isInstanceOf(ApiException.class);
    }
}

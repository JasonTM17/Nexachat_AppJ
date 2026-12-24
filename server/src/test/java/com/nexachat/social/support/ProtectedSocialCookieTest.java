package com.nexachat.social.support;

import com.nexachat.auth.config.JwtProperties;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
public class ProtectedSocialCookieTest {
    private final ProtectedSocialCookie codec = new ProtectedSocialCookie(
            new JwtProperties("isolated-cookie-fixture-not-a-production-key", 900, 14));

    @Test
    public void theProofBindsToAnAuthenticatedCookieAndSurvivesRotation() {
        String proof = codec.newProof();
        String credential = "A".repeat(64);
        String successor = "B".repeat(64);
        var first = codec.decode(codec.encode(credential, proof));
        var rotated = codec.decode(codec.encode(successor, proof));

        assertThat(first.refreshToken()).isEqualTo(credential);
        assertThat(rotated.refreshToken()).isEqualTo(successor);
        assertThat(ProtectedSocialCookie.matches(first.proof(), rotated.proof())).isTrue();
        assertThat(ProtectedSocialCookie.matches(first.proof(), codec.newProof())).isFalse();
    }

    @Test
    public void malformedOrUnauthenticatedCookieHasNoSessionValue() {
        String cookie = codec.encode("A".repeat(64), codec.newProof());
        var differentKey = new ProtectedSocialCookie(
                new JwtProperties("independent-cookie-fixture-not-a-production-key", 900, 14));

        assertThat(differentKey.decode(cookie)).isNull();
        assertThat(codec.decode("A".repeat(64))).isNull();
        assertThat(codec.decode(cookie + ".extra")).isNull();
    }
}

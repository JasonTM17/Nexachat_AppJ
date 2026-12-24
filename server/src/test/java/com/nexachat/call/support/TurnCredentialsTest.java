package com.nexachat.call.support;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import com.nexachat.call.config.CallIceConfig;
/** TURN credential selection for {@link TurnCredentials} and the offer payload. */
public class TurnCredentialsTest {

    @Test
    public void noTurnUrlsYieldNoServerAndPlainStunRemains() {
        assertThat(TurnCredentials.turnServer("", "user", "pass", "secret")).isNull();
        assertThat(TurnCredentials.turnServer(null, null, null, null)).isNull();
    }

    @Test
    public void staticCredentialsPassThroughVerbatim() {
        CallIceConfig.IceServer server = TurnCredentials.turnServer(
                "turn:turn.example.com:3478?transport=udp",
                "relay-account", "relay-password", null);
        assertThat(server).isNotNull();
        assertThat(server.urls()).containsExactly("turn:turn.example.com:3478?transport=udp");
        assertThat(server.username()).isEqualTo("relay-account");
        assertThat(server.credential()).isEqualTo("relay-password");
    }

    @Test
    public void sharedSecretGeneratesCoturnEphemeralHmacCredentials() {
        CallIceConfig.IceServer server = TurnCredentials.turnServer(
                "turn:turn.example.com:3478", "", "", "topsecret");
        assertThat(server).isNotNull();
        String username = server.username();
        assertThat(username).contains(":");
        long expiry = Long.parseLong(username.substring(0, username.indexOf(':')));
        long now = Instant.now().getEpochSecond();
        assertThat(expiry).isBetween(now, now + 25 * 60 * 60L);
        assertThat(username.substring(username.indexOf(':') + 1)).isEqualTo("nexachat");
        assertThat(server.credential()).isEqualTo(
                TurnCredentials.ephemeralCredential("topsecret", username));
        // base64(HMAC-SHA1) is exactly 28 chars for a 20-byte digest.
        assertThat(Base64.getDecoder().decode(server.credential())).hasSize(20);
    }

    @Test
    public void customIdentityIsKeptInsideTheEphemeralUsername() {
        CallIceConfig.IceServer server = TurnCredentials.turnServer(
                "turns:turn.example.com:5349", "mobile-app", "", "shared");
        assertThat(server.username()).endsWith(":mobile-app");
        assertThat(server.credential()).isEqualTo(
                TurnCredentials.ephemeralCredential("shared", server.username()));
    }

    @Test
    public void unauthenticatedRelayKeepsNullCredentials() {
        CallIceConfig.IceServer server = TurnCredentials.turnServer(
                "turn:open.example.com:3478", null, null, null);
        assertThat(server).isNotNull();
        assertThat(server.username()).isNull();
        assertThat(server.credential()).isNull();
    }
}

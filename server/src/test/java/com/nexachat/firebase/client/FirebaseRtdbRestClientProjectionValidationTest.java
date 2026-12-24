package com.nexachat.firebase.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.GoogleCredentials;
import com.nexachat.firebase.config.support.FirebaseDatabaseUrl;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import com.nexachat.firebase.client.exception.FirebaseProviderException;
import com.nexachat.firebase.client.service.FirebaseRtdbRestClient;
public class FirebaseRtdbRestClientProjectionValidationTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");

    private final FirebaseRtdbRestClient client = new FirebaseRtdbRestClient(
            FirebaseDatabaseUrl.parse("https://nexachat.firebaseio.com"),
            GoogleCredentials.create(new AccessToken("test-token", null)),
            new ObjectMapper(), Duration.ofSeconds(1), Duration.ofSeconds(1));

    @Test
    public void projectionPatchRejectsPathsOutsideAuthorizationMirrors() {
        assertThatThrownBy(() -> client.applyAuthorizationProjection(Map.of("messages/" + USER_ID, "private")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void accountProjectionRequiresExactServerOwnedFields() {
        assertThatThrownBy(() -> client.applyAuthorizationProjection(Map.of(
                "accounts/" + USER_ID, Map.of("active", true, "showPresence", true, "email", "private"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void presenceReaderProjectionRequiresExplicitDirectConversationMetadata() {
        assertThatThrownBy(() -> client.applyAuthorizationProjection(Map.of(
                "presenceReaders/" + USER_ID + "/" + USER_ID, USER_ID.toString())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.applyAuthorizationProjection(Map.of(
                "presenceReaders/" + USER_ID + "/" + USER_ID,
                Map.of("cid", USER_ID.toString(), "type", "GROUP"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void presencePrivacyMigrationMarkerOnlyAcceptsVersionTwo() {
        assertThatThrownBy(() -> client.applyAuthorizationProjection(
                Map.of("control/presencePrivacyVersion", 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void administrativeDisableMarkerParserFailsClosedForUnexpectedTypes() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        assertThat(FirebaseRtdbRestClient.parseAdministrativeDisablement(mapper.readTree("true"))).isTrue();
        assertThat(FirebaseRtdbRestClient.parseAdministrativeDisablement(mapper.readTree("false"))).isFalse();
        assertThat(FirebaseRtdbRestClient.parseAdministrativeDisablement(mapper.readTree("null"))).isFalse();
        assertThatThrownBy(() -> FirebaseRtdbRestClient.parseAdministrativeDisablement(mapper.readTree("1")))
                .isInstanceOf(FirebaseProviderException.class);
    }

    @Test
    public void patchesCannotContainOverlappingParentAndChildPaths() {
        Map<String, Object> updates = new LinkedHashMap<>();
        updates.put("sessions/" + USER_ID, null);
        updates.put("sessions/" + USER_ID + "/22222222-2222-4222-8222-222222222222", null);

        assertThatThrownBy(() -> client.applyAuthorizationProjection(updates))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void expirySweepRejectsArbitraryDatabasePathsOrUnboundedBatches() {
        assertThatThrownBy(() -> client.deleteExpiredChildren("messages", "$value", 1L, 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.deleteExpiredChildren("members/" + USER_ID, "$value", 1L, 501))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> client.expirePresenceEntries(USER_ID, 1L, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void callExpirySweepAcceptsOnlyTheIndexedRootAndBoundedBatch() {
        assertThatCode(() -> FirebaseRtdbRestClient.validateSweep("calls", "expiresAt", 100))
                .doesNotThrowAnyException();
        assertThatCode(() -> FirebaseRtdbRestClient.validateSweep("calls", "expiresAt", 500))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> FirebaseRtdbRestClient.validateSweep("calls/" + USER_ID, "expiresAt", 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FirebaseRtdbRestClient.validateSweep("calls/", "expiresAt", 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FirebaseRtdbRestClient.validateSweep("calls", "updatedAt", 100))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FirebaseRtdbRestClient.validateSweep("calls", "expiresAt", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FirebaseRtdbRestClient.validateSweep("calls", "expiresAt", 501))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void callStatusProjectionRequiresOnlyBoundedParticipantFields() {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("cid", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        call.put("callerId", USER_ID.toString());
        call.put("calleeId", "22222222-2222-4222-8222-222222222222");
        call.put("state", "ACTIVE");
        call.put("updatedAt", 1_000L);
        call.put("expiresAt", 121_000L);

        assertThatCode(() -> FirebaseRtdbRestClient.validateCallStatusProjection(
                Map.of("calls/" + USER_ID, call))).doesNotThrowAnyException();

        assertThatThrownBy(() -> client.applyCallStatusProjection(Map.of(
                "messages/" + USER_ID, call)))
                .isInstanceOf(IllegalArgumentException.class);
        call.put("sdp", "must not be projected");
        assertThatThrownBy(() -> client.applyCallStatusProjection(Map.of("calls/" + USER_ID, call)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    public void callStatusProjectionRejectsUnboundedOrInvalidStates() {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("cid", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        call.put("callerId", USER_ID.toString());
        call.put("calleeId", "22222222-2222-4222-8222-222222222222");
        call.put("state", "ACTIVE");
        call.put("updatedAt", 1_000L);
        call.put("expiresAt", 121_001L);

        assertThatThrownBy(() -> client.applyCallStatusProjection(Map.of("calls/" + USER_ID, call)))
                .isInstanceOf(IllegalArgumentException.class);
        call.put("state", "RINGING");
        assertThatThrownBy(() -> client.applyCallStatusProjection(Map.of("calls/" + USER_ID, call)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

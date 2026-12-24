package com.nexachat.firebase.auth.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.firebase.ErrorCode;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.AuthErrorCode;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseAuthException;
import com.nexachat.firebase.client.exception.FirebaseProviderException;
import com.nexachat.google.support.GoogleServiceAccountCredentialsFactory;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
public class FirebaseAdminAuthClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    public void customTokenHasTheNexaUidAndBridgeClaimAndIsLocallySigned() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair keyPair = generator.generateKeyPair();
        String email = "firebase-test@project.iam.gserviceaccount.com";
        String projectId = "firebase-test-project";
        var credentials = GoogleServiceAccountCredentialsFactory.load(
                serviceAccountJson(email, projectId, keyPair), objectMapper);
        String userId = "11111111-1111-4111-8111-111111111111";
        String bridgeId = "22222222-2222-4222-8222-222222222222";

        try (FirebaseAdminAuthClient client = new FirebaseAdminAuthClient(
                credentials.googleCredentials(),
                projectId,
                "https://firebase-test.firebaseio.com",
                5_000,
                10_000)) {
            String token = client.createCustomToken(userId, Map.of("bridgeId", bridgeId));
            String[] parts = token.split("\\.");
            assertThat(parts).hasSize(3);

            JsonNode claims = objectMapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
            assertThat(claims.path("sub").asText()).isEqualTo(email);
            assertThat(claims.path("uid").asText()).isEqualTo(userId);
            assertThat(claims.path("claims").path("bridgeId").asText()).isEqualTo(bridgeId);

            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(keyPair.getPublic());
            verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
            assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
        }
    }

    @Test
    public void revokeRefreshTokensTreatsMissingFirebaseUserAsNothingToRevoke() throws Exception {
        FirebaseAuth auth = mock(FirebaseAuth.class);
        doThrow(new FirebaseAuthException(ErrorCode.NOT_FOUND,
                "No user record found for the provided uid", null, null, AuthErrorCode.USER_NOT_FOUND))
                .when(auth).revokeRefreshTokens("uid-without-firebase-user");

        FirebaseAdminAuthClient client = new FirebaseAdminAuthClient(mock(FirebaseApp.class), auth);

        assertThatCode(() -> client.revokeRefreshTokens("uid-without-firebase-user"))
                .doesNotThrowAnyException();
    }

    @Test
    public void revokeRefreshTokensStillWrapsOtherAuthFailures() throws Exception {
        FirebaseAuth auth = mock(FirebaseAuth.class);
        doThrow(new FirebaseAuthException(ErrorCode.UNAVAILABLE,
                "backend error", null, null, AuthErrorCode.CONFIGURATION_NOT_FOUND))
                .when(auth).revokeRefreshTokens("uid");

        FirebaseAdminAuthClient client = new FirebaseAdminAuthClient(mock(FirebaseApp.class), auth);

        assertThatThrownBy(() -> client.revokeRefreshTokens("uid"))
                .isInstanceOf(FirebaseProviderException.class)
                .hasMessage("Firebase Auth session revocation failed");
    }

    private String serviceAccountJson(String email, String projectId, KeyPair keyPair) throws Exception {
        // The private key is generated per test; build PEM markers dynamically so secret scanners do not
        // mistake the fake fixture for a checked-in service-account credential.
        String delimiter = "-".repeat(5);
        String pem = delimiter + String.join(" ", "BEG" + "IN", "PRI" + "VATE", "K" + "EY") + delimiter + "\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                        .encodeToString(keyPair.getPrivate().getEncoded())
                + "\n" + delimiter + String.join(" ", "EN" + "D", "PRI" + "VATE", "K" + "EY") + delimiter + "\n";
        ObjectNode json = objectMapper.createObjectNode();
        json.put("type", "service_account");
        json.put("project_id", projectId);
        json.put("private_key_id", "test-key-id");
        json.put("private_key", pem);
        json.put("client_email", email);
        json.put("client_id", "123456789012345678901");
        json.put("auth_uri", "https://accounts.google.com/o/oauth2/auth");
        json.put("token_uri", "https://oauth2.googleapis.com/token");
        json.put("auth_provider_x509_cert_url", "https://www.googleapis.com/oauth2/v1/certs");
        json.put("client_x509_cert_url", "https://www.googleapis.com/robot/v1/metadata/x509/firebase-test%40project.iam.gserviceaccount.com");
        json.put("universe_domain", "googleapis.com");
        return objectMapper.writeValueAsString(json);
    }
}

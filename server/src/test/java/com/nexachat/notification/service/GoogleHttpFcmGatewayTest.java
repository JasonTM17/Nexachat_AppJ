package com.nexachat.notification.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.google.support.GoogleServiceAccountCredentials;
import com.nexachat.google.support.GoogleServiceAccountCredentialsFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.notification.FakeGoogleServers;
import com.nexachat.notification.config.FcmProperties;
import com.nexachat.notification.model.PushResult;
public class GoogleHttpFcmGatewayTest {

    private static final String DEVICE_TOKEN = "SECRET-DEVICE-TOKEN";
    private static final String PRIVATE_KEY_MARKER = "PRIVATE KEY";
    private static final String ACCESS_TOKEN_MARKER = "test-access-token";
    private static final String TOKEN_BODY_MARKER = "SECRET-TOKEN-ENDPOINT-BODY";
    private static final String CLIENT_EMAIL = "test@example.iam.gserviceaccount.com";

    private FakeGoogleServers servers;
    private FcmProperties properties;
    private GoogleHttpFcmGateway gateway;

    @BeforeEach
    public void setUp() throws Exception {
        servers = new FakeGoogleServers();
        properties = new FcmProperties();
        properties.setEnabled(true);
        properties.setProjectId("test-project");
        properties.setServiceAccountJson(servers.serviceAccountJson());
        properties.setTokenUri(servers.tokenUrl());
        properties.setApiUrl(servers.fcmUrl());
        properties.setConnectTimeoutSeconds(5);
        properties.setReadTimeoutSeconds(10);
        properties.setMaxRetries(2);
        properties.setRetryBaseDelayMillis(1);
        gateway = newGateway(properties);
    }

    @AfterEach
    public void tearDown() throws Exception {
        if (servers != null) {
            servers.close();
        }
    }

    private GoogleHttpFcmGateway newGateway(FcmProperties props) {
        return new GoogleHttpFcmGateway(props, new ObjectMapper());
    }

    private PushResult send(String token) throws Exception {
        return send(token, Map.of("type", "NEW_MESSAGE"));
    }

    private PushResult send(String token, Map<String, String> data) throws Exception {
        return gateway.sendDataPush(token, data, "HIGH", 60)
                .get(10, TimeUnit.SECONDS);
    }

    @Test
    public void sendsBearerTokenOnFcmRequest() throws Exception {
        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.tokenRequestBodies()).hasSize(1);
        assertThat(servers.tokenRequestContentTypes().get(0))
                .isEqualTo("application/x-www-form-urlencoded");
        assertThat(servers.fcmRequests()).hasSize(1);
        assertThat(servers.fcmRequests().get(0).authorization())
                .isEqualTo("Bearer test-access-token-1");
        assertThat(servers.fcmRequests().get(0).contentType())
                .startsWith("application/json");
        assertThat(servers.fcmRequests().get(0).body()).contains("\"type\":\"NEW_MESSAGE\"");

        String form = servers.tokenRequestBodies().get(0);
        assertThat(form).contains("grant_type=" + URLEncoder.encode(
                "urn:ietf:params:oauth:grant-type:jwt-bearer", StandardCharsets.UTF_8));
        assertThat(form).contains("assertion=");
    }

    @Test
    public void reusesTokenAcrossSends() throws Exception {
        assertThat(send(DEVICE_TOKEN).success()).isTrue();
        assertThat(send(DEVICE_TOKEN).success()).isTrue();

        assertThat(servers.tokenRequestBodies()).hasSize(1);
        assertThat(servers.fcmRequests()).hasSize(2);
        assertThat(servers.fcmRequests().get(0).authorization())
                .isEqualTo(servers.fcmRequests().get(1).authorization());
    }

    @Test
    public void refreshesTokenNearExpiry() throws Exception {
        servers.setExpiresInSeconds(299);

        assertThat(send(DEVICE_TOKEN).success()).isTrue();
        assertThat(send(DEVICE_TOKEN).success()).isTrue();

        assertThat(servers.tokenRequestBodies()).hasSize(2);
        assertThat(servers.fcmRequests().get(0).authorization())
                .isNotEqualTo(servers.fcmRequests().get(1).authorization());
    }

    @Test
    public void refreshesOnceAndRetriesOn401() throws Exception {
        servers.setUnauthorizedResponses(1);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.fcmRequests()).hasSize(2);
        assertThat(servers.fcmRequests().get(0).authorization())
                .isEqualTo("Bearer test-access-token-1");
        assertThat(servers.fcmRequests().get(1).authorization())
                .isEqualTo("Bearer test-access-token-2");
        assertThat(servers.tokenRequestBodies()).hasSize(2);
    }

    @Test
    public void doesNotRetry401Twice() throws Exception {
        servers.setUnauthorizedResponses(2);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("HTTP_401");
        assertThat(servers.fcmRequests()).hasSize(2);
        assertThat(servers.tokenRequestBodies()).hasSize(2);
    }

    @Test
    public void jwtAssertionCarriesServiceAccountClaimsAndValidSignature() throws Exception {
        assertThat(send(DEVICE_TOKEN).success()).isTrue();

        assertThat(servers.tokenAssertions()).hasSize(1);
        String[] parts = servers.tokenAssertions().get(0).split("\\.");
        assertThat(parts).hasSize(3);

        ObjectMapper mapper = new ObjectMapper();
        JsonNode header = mapper.readTree(Base64.getUrlDecoder().decode(parts[0]));
        assertThat(header.get("alg").asText()).isEqualTo("RS256");

        JsonNode claims = mapper.readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertThat(claims.get("iss").asText()).isEqualTo(CLIENT_EMAIL);
        assertThat(claims.get("scope").asText())
                .isEqualTo("https://www.googleapis.com/auth/firebase.messaging");
        assertThat(claims.get("aud").asText()).isEqualTo(servers.tokenUrl());
        assertThat(claims.get("exp").asLong() - claims.get("iat").asLong()).isEqualTo(3600L);

        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initVerify(servers.publicKey());
        signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(signature.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();
    }

    @Test
    public void notFoundTokenReturnsUnregisteredResult() throws Exception {
        servers.setFcmStatus(404);
        servers.setFcmResponseBody("{\"error\":{\"code\":404,\"status\":\"NOT_FOUND\"}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.unregistered()).isTrue();
        assertThat(result.success()).isFalse();
    }

    @Test
    public void bareNotFoundKeepsTokenInsteadOfWipingRegistrations() throws Exception {
        servers.setFcmStatus(404);
        servers.setFcmResponseBody("<html><body>404 Not Found</body></html>");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.unregistered()).isFalse();
        assertThat(result.errorCode()).isEqualTo("HTTP_404");
        assertThat(servers.fcmRequests()).hasSize(1);
    }

    @Test
    public void invalidArgumentFromFcmErrorRemovesToken() throws Exception {
        // Real shape for an invalid registration token: Google answers
        // INVALID_ARGUMENT with an FcmError detail naming the token failure.
        servers.setFcmStatus(400);
        servers.setFcmResponseBody("{\"error\":{\"code\":400,"
                + "\"status\":\"INVALID_ARGUMENT\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"INVALID_ARGUMENT\"}]}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.unregistered()).isTrue();
        assertThat(result.errorCode()).isEqualTo("INVALID_ARGUMENT");
    }

    @Test
    public void badRequestInvalidArgumentKeepsToken() throws Exception {
        // A request-shaped INVALID_ARGUMENT (bad data key, oversized payload,
        // bad TTL) carries a BadRequest detail and no FcmError code: the
        // registration token itself may still be valid and must not be removed.
        servers.setFcmStatus(400);
        servers.setFcmResponseBody("{\"error\":{\"code\":400,"
                + "\"status\":\"INVALID_ARGUMENT\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.rpc.BadRequest\","
                + "\"fieldViolations\":[{\"field\":\"message.data[0].value\"}]}]}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.unregistered()).isFalse();
        assertThat(result.errorCode()).isEqualTo("HTTP_400");
        assertThat(servers.fcmRequests()).hasSize(1);
    }

    @Test
    public void unregisteredFromNestedErrorCodeRemovesToken() throws Exception {
        servers.setFcmStatus(404);
        servers.setFcmResponseBody("{\"error\":{\"code\":404,"
                + "\"status\":\"NOT_FOUND\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"UNREGISTERED\"}]}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.unregistered()).isTrue();
        assertThat(result.errorCode()).isEqualTo("UNREGISTERED");
    }

    @Test
    public void senderIdMismatchKeepsToken() throws Exception {
        // A sender mismatch is a configuration error, not a dead token: Google
        // says to abort, and removing every token would be destructive.
        servers.setFcmStatus(403);
        servers.setFcmResponseBody("{\"error\":{\"code\":403,"
                + "\"status\":\"PERMISSION_DENIED\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"SENDER_ID_MISMATCH\"}]}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.unregistered()).isFalse();
        assertThat(result.errorCode()).isEqualTo("HTTP_403");
        assertThat(servers.fcmRequests()).hasSize(1);
    }

    @Test
    public void quotaExceededIsRetriedAfterRetryAfter() throws Exception {
        servers.setQuotaResponses(1);
        servers.setFcmResponseBody("{\"error\":{\"code\":429,"
                + "\"status\":\"RESOURCE_EXHAUSTED\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"QUOTA_EXCEEDED\"}]}}");
        servers.setFcmRetryAfter("0");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.fcmRequests()).hasSize(2);
    }

    @Test
    public void quotaExceededGivesUpAfterBoundedRetries() throws Exception {
        servers.setFcmStatus(429);
        servers.setFcmResponseBody("{\"error\":{\"code\":429,"
                + "\"status\":\"RESOURCE_EXHAUSTED\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"QUOTA_EXCEEDED\"}]}}");
        servers.setFcmRetryAfter("0");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("RESOURCE_EXHAUSTED");
        assertThat(servers.fcmRequests()).hasSize(3);
    }

    @Test
    public void timeCriticalCallRetryPastExpiryDeadlineIsSkipped() throws Exception {
        servers.setQuotaResponses(1);
        servers.setFcmResponseBody("{\"error\":{\"code\":429,"
                + "\"status\":\"RESOURCE_EXHAUSTED\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"QUOTA_EXCEEDED\"}]}}");
        servers.setFcmRetryAfter("60");
        Map<String, String> callInvite = Map.of(
                "type", "CALL_INVITE",
                "ringExpiresAt", String.valueOf(System.currentTimeMillis() + 10_000L));

        PushResult result = send(DEVICE_TOKEN, callInvite);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("RESOURCE_EXHAUSTED");
        assertThat(servers.fcmRequests()).hasSize(1);
    }

    @Test
    public void unavailableIsRetried() throws Exception {
        servers.setUnavailableResponses(1);
        servers.setFcmResponseBody("{\"error\":{\"code\":503,"
                + "\"status\":\"UNAVAILABLE\","
                + "\"details\":[{"
                + "\"@type\":\"type.googleapis.com/google.firebase.fcm.v1.FcmError\","
                + "\"errorCode\":\"UNAVAILABLE\"}]}}");

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.fcmRequests()).hasSize(2);
    }

    @Test
    public void retryDelayHonoursRetryAfterThenQuotaFloorThenBackoff() {
        assertThat(gateway.retryDelayMillis("RESOURCE_EXHAUSTED", 0, 5_000L))
                .isEqualTo(5_000L);
        assertThat(gateway.retryDelayMillis("RESOURCE_EXHAUSTED", 0, -1L))
                .isGreaterThanOrEqualTo(60_000L);
        assertThat(gateway.retryDelayMillis("HTTP_500", 0, -1L))
                .isLessThan(60_000L);
    }

    @Test
    public void retriesTransientServerError() throws Exception {
        servers.setServerErrorResponses(2);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.fcmRequests()).hasSize(3);
    }

    @Test
    public void givesUpAfterBoundedRetries() throws Exception {
        servers.setFcmStatus(500);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("HTTP_500");
        assertThat(servers.fcmRequests()).hasSize(3);
    }

    @Test
    public void tokenEndpointFailureReturnsFailureAfterBoundedRetries() throws Exception {
        servers.setTokenStatus(500);
        gateway = newGateway(properties);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("TOKEN_UNAVAILABLE");
        assertThat(servers.tokenRequestBodies()).hasSize(3);
    }

    @Test
    public void tokenEndpointTransientFailureIsRetriedWithinBounds() throws Exception {
        servers.setTokenFailures(1);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.tokenRequestBodies()).hasSize(2);
        assertThat(servers.fcmRequests()).hasSize(1);
    }

    @Test
    public void malformedTokenResponseReturnsFailureWithoutRetry() throws Exception {
        servers.setTokenSuccessBody("not-json");
        gateway = newGateway(properties);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isFalse();
        assertThat(result.errorCode()).isEqualTo("TOKEN_UNAVAILABLE");
        assertThat(servers.tokenRequestBodies()).hasSize(1);
    }

    @Test
    public void tokenRefreshAfter401RetriesTransientRefreshFailure() throws Exception {
        servers.setUnauthorizedResponses(1);
        servers.setTokenFailuresAfter(1, 1);

        PushResult result = send(DEVICE_TOKEN);

        assertThat(result.success()).isTrue();
        assertThat(servers.tokenRequestBodies()).hasSize(3);
        assertThat(servers.fcmRequests()).hasSize(2);
        assertThat(servers.fcmRequests().get(1).authorization())
                .isEqualTo("Bearer test-access-token-2");
    }

    @Test
    public void malformedServiceAccountJsonFailsFast() {
        properties.setServiceAccountJson("not-json");

        assertThatThrownBy(() -> newGateway(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("malformed");
    }

    @Test
    public void missingCredentialsFailFast() {
        properties.setServiceAccountJson("");

        assertThatThrownBy(() -> newGateway(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("service-account-json");
    }

    @Test
    public void missingProjectIdFailsFast() {
        properties.setProjectId("");

        assertThatThrownBy(() -> newGateway(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("project-id");
    }

    @Test
    public void rejectsNonGoogleTokenEndpoint() {
        properties.setServiceAccountJson(servers.serviceAccountJson("https://evil.example.com/token"));
        properties.setTokenUri("");

        assertThatThrownBy(() -> newGateway(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("oauth2.googleapis.com");
    }

    @Test
    public void rejectsInsecureTokenEndpoint() {
        properties.setServiceAccountJson(servers.serviceAccountJson("http://oauth2.googleapis.com/token"));
        properties.setTokenUri("");

        assertThatThrownBy(() -> newGateway(properties))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("https");
    }

    @Test
    public void readsServiceAccountJsonFromPath() throws Exception {
        Path tempFile = Files.createTempFile("fcm-service-account", ".json");
        try {
            Files.writeString(tempFile, servers.serviceAccountJson(), StandardCharsets.UTF_8);
            properties.setServiceAccountJson(tempFile.toString());
            gateway = newGateway(properties);

            PushResult result = send(DEVICE_TOKEN);

            assertThat(result.success()).isTrue();
            assertThat(servers.fcmRequests().get(0).authorization())
                    .isEqualTo("Bearer test-access-token-1");
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    public void redactsServiceAccountJsonInToString() throws Exception {
        FcmProperties props = new FcmProperties();
        props.setServiceAccountJson("{\"private_key\":\"FAKE-REDACTION-PROBE\"}");
        assertThat(props.toString())
                .doesNotContain("FAKE-REDACTION-PROBE")
                .doesNotContain("private_key");

        GoogleServiceAccountCredentials credentials =
                GoogleServiceAccountCredentialsFactory.load(servers.serviceAccountJson(), new ObjectMapper());
        assertThat(credentials.toString())
                .doesNotContain(PRIVATE_KEY_MARKER)
                .doesNotContain(CLIENT_EMAIL)
                .doesNotContain("FAKE-REDACTION-PROBE");
    }

    @Test
    public void noSecretsAppearInLogs() throws Exception {
        ch.qos.logback.classic.Logger gatewayLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(GoogleHttpFcmGateway.class);
        ch.qos.logback.classic.Logger tokenLogger =
                (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(FcmTokenProvider.class);
        ch.qos.logback.classic.Level gatewayLevel = gatewayLogger.getLevel();
        ch.qos.logback.classic.Level tokenLevel = tokenLogger.getLevel();
        gatewayLogger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        tokenLogger.setLevel(ch.qos.logback.classic.Level.DEBUG);

        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        gatewayLogger.addAppender(appender);
        tokenLogger.addAppender(appender);
        try {
            // Success path.
            assertThat(send(DEVICE_TOKEN).success()).isTrue();

            // 401 -> refresh -> retry.
            servers.setUnauthorizedResponses(1);
            assertThat(send(DEVICE_TOKEN).success()).isTrue();

            // Token endpoint failure with a secret-bearing body.
            servers.setTokenStatus(500);
            gateway = newGateway(properties);
            assertThat(send(DEVICE_TOKEN).success()).isFalse();
            servers.setTokenStatus(200);

            // Unregistered token.
            servers.setFcmStatus(404);
            servers.setFcmResponseBody("{\"error\":{\"status\":\"NOT_FOUND\"}}");
            gateway = newGateway(properties);
            assertThat(send(DEVICE_TOKEN).unregistered()).isTrue();
            servers.setFcmStatus(200);

            // Transient server error -> bounded retries.
            servers.setFcmStatus(500);
            gateway = newGateway(properties);
            assertThat(send(DEVICE_TOKEN).success()).isFalse();
        } finally {
            gatewayLogger.detachAppender(appender);
            tokenLogger.detachAppender(appender);
            gatewayLogger.setLevel(gatewayLevel);
            tokenLogger.setLevel(tokenLevel);
        }

        assertThat(appender.list)
                .as("logs must not carry credentials")
                .noneMatch(event -> {
                    String text = eventText(event);
                    return text.contains(DEVICE_TOKEN)
                            || text.contains(ACCESS_TOKEN_MARKER)
                            || text.contains(TOKEN_BODY_MARKER)
                            || text.contains(PRIVATE_KEY_MARKER)
                            || text.contains(CLIENT_EMAIL);
                });
    }

    @Test
    public void concurrentSendsShareASingleTokenExchange() throws Exception {
        servers.setTokenDelayMillis(50);
        int senders = 20;
        ExecutorService executor = Executors.newFixedThreadPool(senders);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<PushResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < senders; i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    start.await();
                    return gateway.sendDataPush("concurrent-token-" + index,
                            Map.of("type", "NEW_MESSAGE"), "HIGH", 60).get(10, TimeUnit.SECONDS);
                }));
            }
            start.countDown();
            for (Future<PushResult> future : futures) {
                assertThat(future.get(15, TimeUnit.SECONDS).success()).isTrue();
            }
        } finally {
            executor.shutdownNow();
        }

        assertThat(servers.tokenRequestBodies()).hasSize(1);
        assertThat(servers.fcmRequests()).hasSize(senders);
    }

    @Test
    void topicPushSendsTopicFieldAndRejectsInvalidTopics() throws Exception {
        PushResult invalid = gateway.sendTopicDataPush("bad topic!", Map.of("type", "APP_UPDATE_AVAILABLE"), "HIGH", 60)
                .get(5, TimeUnit.SECONDS);
        assertThat(invalid.success()).isFalse();
        assertThat(invalid.errorCode()).isEqualTo("INVALID_TARGET");
        assertThat(servers.fcmRequests()).isEmpty();

        PushResult valid = gateway.sendTopicDataPush(
                "app_updates",
                Map.of("type", "APP_UPDATE_AVAILABLE", "latestVersionCode", "1002100"),
                "HIGH",
                604800).get(10, TimeUnit.SECONDS);
        assertThat(valid.success()).isTrue();
        assertThat(servers.fcmRequests()).hasSize(1);
        com.fasterxml.jackson.databind.JsonNode root = new ObjectMapper().readTree(servers.fcmRequests().get(0).body());
        assertThat(root.path("message").path("topic").asText()).isEqualTo("app_updates");
        assertThat(root.path("message").has("token")).isFalse();
        assertThat(root.path("message").path("data").path("type").asText()).isEqualTo("APP_UPDATE_AVAILABLE");
        assertThat(root.path("message").path("android").path("ttl").asText()).isEqualTo("604800s");
    }

    private static String eventText(ch.qos.logback.classic.spi.ILoggingEvent event) {
        StringBuilder text = new StringBuilder(event.getFormattedMessage());
        if (event.getThrowableProxy() != null) {
            text.append(' ').append(event.getThrowableProxy().getMessage());
        }
        if (event.getArgumentArray() != null) {
            for (Object argument : event.getArgumentArray()) {
                if (argument != null) {
                    text.append(' ').append(argument);
                }
            }
        }
        return text.toString();
    }
}

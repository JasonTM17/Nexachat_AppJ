package com.nexachat.social.controller;


import com.nexachat.social.service.AppUpdateEmailAnnouncer;
import com.nexachat.social.service.AppUpdateReleaseAnnouncer;
import com.nexachat.social.service.AppUpdateStateService;
import com.nexachat.social.config.AppUpdateWebhookProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.error.ApiException;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Receives HMAC-SHA256 signed release notifications from GitHub Actions
 * ({@code publish-release.yml}) right after a GitHub Release is published.
 *
 * <p>Authentication is fail-closed: returns {@code 503} when the shared secret
 * is unconfigured, and {@code 401} when the timestamp is missing, outside the
 * replay window, or the signature fails constant-time verification.</p>
 */
@RestController
public class AppUpdateWebhookController {

    private static final Logger log = LoggerFactory.getLogger(AppUpdateWebhookController.class);

    public static final String PATH = "/api/v1/internal/app-update/publish";
    public static final String HEADER_TIMESTAMP = "X-NexaChat-Timestamp";
    public static final String HEADER_SIGNATURE = "X-NexaChat-Signature";
    static final String SIGNATURE_PREFIX = "sha256=";
    private static final String HMAC_ALGORITHM = "HmacSHA256";

    public record PublishPayload(
            Integer latestVersionCode,
            String latestVersionName,
            Integer minSupportedVersionCode,
            String releasedAt,
            Integer gracePeriodDays,
            String apkUrl,
            String sha256,
            String releaseNotes) {
    }

    private final AppUpdateWebhookProperties webhookProperties;
    private final AppUpdateStateService stateService;
    private final AppUpdateReleaseAnnouncer releaseAnnouncer;
    private final AppUpdateEmailAnnouncer emailAnnouncer;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public AppUpdateWebhookController(
            AppUpdateWebhookProperties webhookProperties,
            AppUpdateStateService stateService,
            AppUpdateReleaseAnnouncer releaseAnnouncer,
            AppUpdateEmailAnnouncer emailAnnouncer,
            ObjectMapper objectMapper) {
        this(webhookProperties, stateService, releaseAnnouncer, emailAnnouncer,
                objectMapper, Clock.systemUTC());
    }

    public AppUpdateWebhookController(
            AppUpdateWebhookProperties webhookProperties,
            AppUpdateStateService stateService,
            AppUpdateReleaseAnnouncer releaseAnnouncer,
            AppUpdateEmailAnnouncer emailAnnouncer,
            ObjectMapper objectMapper,
            Clock clock) {
        this.webhookProperties = webhookProperties;
        this.stateService = stateService;
        this.releaseAnnouncer = releaseAnnouncer;
        this.emailAnnouncer = emailAnnouncer;
        this.objectMapper = objectMapper;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    @PostMapping(value = "/api/v1/internal/app-update/publish",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> publish(
            @RequestHeader(value = HEADER_TIMESTAMP, required = false) @Nullable String timestampHeader,
            @RequestHeader(value = HEADER_SIGNATURE, required = false) @Nullable String signatureHeader,
            @RequestBody(required = false) @Nullable byte[] rawBody) {
        if (!webhookProperties.isConfigured()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "WEBHOOK_NOT_CONFIGURED"));
        }

        if (timestampHeader == null || timestampHeader.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "INVALID_TIMESTAMP"));
        }
        String trimmedTimestamp = timestampHeader.trim();
        long timestampSeconds;
        try {
            timestampSeconds = Long.parseLong(trimmedTimestamp);
        } catch (NumberFormatException ex) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "INVALID_TIMESTAMP"));
        }
        long nowSeconds = clock.instant().getEpochSecond();
        if (Math.abs(nowSeconds - timestampSeconds) > webhookProperties.maxClockSkewSeconds()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "INVALID_TIMESTAMP"));
        }

        byte[] body = rawBody == null ? new byte[0] : rawBody;
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "INVALID_SIGNATURE"));
        }
        String expected = computeSignature(webhookProperties.secret(), trimmedTimestamp, body);
        boolean valid = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signatureHeader.trim().getBytes(StandardCharsets.UTF_8));
        if (!valid) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("error", "INVALID_SIGNATURE"));
        }

        PublishPayload payload;
        try {
            payload = objectMapper.readValue(body, PublishPayload.class);
        } catch (IOException | IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "INVALID_PAYLOAD"));
        }
        if (payload == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "INVALID_PAYLOAD"));
        }

        AppUpdateStateService.PublishOutcome outcome;
        try {
            outcome = stateService.publishRelease(new AppUpdateStateService.PublishCommand(
                    payload.latestVersionCode() == null ? 0 : payload.latestVersionCode(),
                    payload.latestVersionName(),
                    payload.minSupportedVersionCode() == null ? 0 : payload.minSupportedVersionCode(),
                    payload.releasedAt(),
                    payload.gracePeriodDays(),
                    payload.apkUrl(),
                    payload.sha256(),
                    payload.releaseNotes()));
        } catch (ApiException ex) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "VALIDATION_FAILED", "message", ex.getMessage()));
        }

        if (!outcome.accepted()) {
            Map<String, Object> bodyOut = new LinkedHashMap<>();
            bodyOut.put("accepted", false);
            bodyOut.put("updated", false);
            bodyOut.put("latestVersionCode", outcome.latestVersionCode());
            bodyOut.put("latestVersionName", outcome.latestVersionName());
            bodyOut.put("reason", outcome.reason());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(bodyOut);
        }

        releaseAnnouncer.triggerAsync();
        emailAnnouncer.triggerAsync();
        log.info("Accepted app-update release webhook: versionCode={} versionName={}",
                outcome.latestVersionCode(), outcome.latestVersionName());

        Map<String, Object> bodyOut = new LinkedHashMap<>();
        bodyOut.put("accepted", true);
        bodyOut.put("updated", true);
        bodyOut.put("latestVersionCode", outcome.latestVersionCode());
        bodyOut.put("latestVersionName", outcome.latestVersionName());
        bodyOut.put("fcmTriggered", true);
        bodyOut.put("emailTriggered", true);
        return ResponseEntity.ok(bodyOut);
    }

    public static String computeSignature(String secret, String timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            byte[] digest = mac.doFinal(rawBody == null ? new byte[0] : rawBody);
            return SIGNATURE_PREFIX + HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Unable to compute HMAC-SHA256 signature", ex);
        }
    }
}

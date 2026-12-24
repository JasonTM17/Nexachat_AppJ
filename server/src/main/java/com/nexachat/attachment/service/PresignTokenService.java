package com.nexachat.attachment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
/**
 * Mints and verifies short-lived HMAC-SHA256 upload tokens binding a presigned S3
 * storage key to the issuing user, upload ID, scope, and validated metadata so
 * {@code /finalize} stays stateless across instances without any DB staging table.
 */
@Service
public class PresignTokenService {

    public static final String SCOPE_ATTACHMENT = "ATTACHMENT";
    public static final String SCOPE_FEED = "FEED";

    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String KEY_DOMAIN = "nexachat/presign-upload-token/v1|";
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    private final SecretKeySpec key;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public PresignTokenService(JwtProperties properties, ObjectMapper objectMapper, Clock clock) {
        this.objectMapper = objectMapper;
        this.clock = clock;
        String secret = properties == null || properties.secret() == null ? "" : properties.secret();
        this.key = new SecretKeySpec(sha256(KEY_DOMAIN + secret), HMAC_ALGORITHM);
    }

    public PresignTokenService(JwtProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, Clock.systemUTC());
    }

    public record UploadClaims(
            UUID uploadId,
            UUID ownerId,
            String scope,
            String storageKey,
            String mimeType,
            long declaredSizeBytes,
            String originalName,
            Integer width,
            Integer height,
            Integer durationMs,
            String blurHash,
            long expiresAtEpochSeconds
    ) {
    }

    public String issue(UploadClaims claims) {
        try {
            byte[] json = objectMapper.writeValueAsBytes(claims);
            String body = B64_ENC.encodeToString(json);
            String sig = B64_ENC.encodeToString(mac(body.getBytes(StandardCharsets.US_ASCII)));
            return body + "." + sig;
        } catch (JsonProcessingException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Could not issue upload token");
        }
    }

    public UploadClaims verify(String token, UUID expectedOwnerId, UUID expectedUploadId, String expectedScope) {
        if (token == null || token.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "uploadToken is required");
        }
        int dot = token.indexOf('.');
        if (dot <= 0 || dot >= token.length() - 1 || token.indexOf('.', dot + 1) >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid uploadToken");
        }
        String body = token.substring(0, dot);
        String sig = token.substring(dot + 1);
        final byte[] actualSig;
        final byte[] decodedBody;
        try {
            actualSig = B64_DEC.decode(sig);
            decodedBody = B64_DEC.decode(body);
        } catch (IllegalArgumentException invalid) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid uploadToken");
        }
        byte[] expectedSig = mac(body.getBytes(StandardCharsets.US_ASCII));
        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid uploadToken");
        }
        final UploadClaims claims;
        try {
            claims = objectMapper.readValue(decodedBody, UploadClaims.class);
        } catch (Exception invalid) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid uploadToken");
        }
        Instant now = clock.instant();
        if (claims == null
                || claims.uploadId() == null || !claims.uploadId().equals(expectedUploadId)
                || claims.ownerId() == null || !claims.ownerId().equals(expectedOwnerId)
                || !expectedScope.equals(claims.scope())
                || claims.expiresAtEpochSeconds() < now.getEpochSecond()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Expired or mismatched uploadToken");
        }
        return claims;
    }

    private byte[] mac(byte[] input) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(key);
            return mac.doFinal(input);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 unavailable", failure);
        }
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }
}

package com.nexachat.bot.dto;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.nexachat.bot.support.BotCatalog;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Owner bootstrap API request/response shapes. Stable DTOs never expose token
 * hashes, raw tokens or webhook secret material; the one-time credential
 * response is a separate type with a redacted {@link #toString()}.
 */
public final class BotOwnerDtos {

    /** General owner/bot JSON limit (64 KiB). */
    public static final int MAX_GENERAL_BODY_BYTES = 64 * 1024;
    /** Only command-only requests may carry raw serialized UTF-8 JSON up to 512 KiB. */
    public static final int MAX_COMMAND_BODY_BYTES = 512 * 1024;

    private static final int READ_BUFFER_BYTES = 8192;

    private BotOwnerDtos() {
    }

    public record CreateBotRequest(String username, String displayName, String description) {
    }

    public record PatchBotRequest(String displayName, String description, Boolean enabled) {
    }

    public record OwnerCommandRequest(String command, String description, String usageSuffix) {
    }

    public record CommandsRequest(List<OwnerCommandRequest> commands) {
    }

    /**
     * Owner PUT webhook body. {@code secretToken} is optional and redacted from
     * {@link #toString()} so accidental log/APM capture cannot leak it.
     */
    public record WebhookRequest(String url, String secretAction, String secretToken,
                                 Boolean dropPendingUpdates) {
        @Override
        public String toString() {
            return "WebhookRequest[url=" + url + ", secretAction=" + secretAction
                    + ", secretToken=" + (secretToken == null ? "null" : "<redacted>")
                    + ", dropPendingUpdates=" + dropPendingUpdates + "]";
        }
    }

    public record CommandsDto(List<BotCatalog.BotCommandDto> commands, long metadataVersion) {
    }

    public record DeliveryDto(String mode, String url, boolean secretConfigured,
                              long pendingUpdateCount, long inFlightCount,
                              Instant lastSuccessAt, Instant lastErrorAt,
                              String lastErrorCode, Instant nextRetryAt, long generation) {
    }

    /** Safe outcome of an explicit owner webhook ping test (never leaks body or secret). */
    public record WebhookTestResultDto(boolean reachable, int statusCode, String errorCode,
                                       long durationMs, Instant testedAt) {
    }

    public record OwnerBotDto(UUID id, String username, String displayName, String description,
                              boolean enabled, List<BotCatalog.BotCommandDto> commands,
                              long metadataVersion, boolean credentialActive,
                              long credentialGeneration, Instant createdAt,
                              DeliveryDto delivery, boolean adminDisabled,
                              String adminDisabledReason) {
        /** Legacy 11-arg constructor kept for compatible callers. */
        public OwnerBotDto(UUID id, String username, String displayName, String description,
                           boolean enabled, List<BotCatalog.BotCommandDto> commands,
                           long metadataVersion, boolean credentialActive,
                           long credentialGeneration, Instant createdAt,
                           DeliveryDto delivery) {
            this(id, username, displayName, description, enabled, commands,
                    metadataVersion, credentialActive, credentialGeneration, createdAt,
                    delivery, false, null);
        }
    }

    public record OwnerBotPage(List<OwnerBotDto> items, String nextCursor) {
    }

    /**
     * First-response credential envelope. The raw token is only ever returned
     * here; {@code toString()} intentionally redacts it so accidental log/APM
     * capture cannot leak the secret.
     */
    public record FreshBotCredential(OwnerBotDto bot, String token, long credentialGeneration) {
        @Override
        public String toString() {
            return "FreshBotCredential[bot=" + bot
                    + ", token=<redacted>, credentialGeneration=" + credentialGeneration + "]";
        }
    }

    /** Raised when a raw request body exceeds the endpoint's byte budget. */
    public static final class BodyTooLargeException extends RuntimeException {
        public BodyTooLargeException() {
            super("Request body exceeds the maximum allowed size", null, false, false);
        }
    }

    private static final ObjectMapper STRICT_MAPPER = createStrictMapper();

    private static ObjectMapper createStrictMapper() {
        JsonFactory factory = JsonFactory.builder()
                .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(StreamReadConstraints.builder()
                        .maxNestingDepth(16)
                        .maxNumberLength(64)
                        .maxStringLength(16_384)
                        .maxNameLength(64)
                        .maxDocumentLength(1_048_576L)
                        .build())
                .build();
        ObjectMapper mapper = new ObjectMapper(factory);
        mapper.enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
        return mapper;
    }

    public static ObjectMapper strictMapper() {
        return STRICT_MAPPER;
    }

    /**
     * Reads at most {@code maxBytes} bytes of the raw request body. The byte
     * budget counts every raw byte including whitespace and JSON escapes; the
     * body is rejected before any JSON parser sees it.
     */
    public static byte[] readBoundedBody(HttpServletRequest request, int maxBytes) throws IOException {
        long declared = request.getContentLengthLong();
        if (declared > maxBytes) {
            throw new BodyTooLargeException();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[READ_BUFFER_BYTES];
        int total = 0;
        try (InputStream input = request.getInputStream()) {
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new BodyTooLargeException();
                }
                output.write(buffer, 0, read);
            }
        }
        return output.toByteArray();
    }

    /**
     * Parses a bounded JSON object with strict duplicate/unknown/trailing-token checks.
     * JSON constraints (syntax, nesting depth, string/number/name length, duplicate
     * and trailing tokens) are validated in a tree pass before strict DTO binding so
     * constraint violations take precedence over unknown-field rejection.
     */
    public static <T> T parseStrict(byte[] body, Class<T> type) {
        try {
            JsonNode tree = STRICT_MAPPER.readValue(body, JsonNode.class);
            return STRICT_MAPPER.readValue(STRICT_MAPPER.treeAsTokens(tree), type);
        } catch (UnrecognizedPropertyException unsupported) {
            throw ApiException.of(ApiErrorCode.UNSUPPORTED_FIELD, "Unsupported request field");
        } catch (java.io.IOException malformed) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Malformed or unreadable request body");
        }
    }
}

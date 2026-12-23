package com.nexachat.bot.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Exact snake_case Bot API request/response DTOs and the {@code {ok, result}}
 * / {@code {ok:false, error_code, code, description, parameters?}} envelope.
 * Strict parsing rejects unknown fields (including camelCase aliases and
 * Telegram-only fields such as {@code parse_mode}, {@code entities} or
 * {@code scope}) before any handler runs.
 */
public final class BotApiDtos {

    private BotApiDtos() {
    }

    /** Empty-object request capsule: any supplied field is rejected by strict parsing. */
    public record EmptyRequest() {
    }

    public record GetUpdatesRequest(Long offset, Integer limit, Integer timeout) {
    }

    /** Exact five-field Bot API sendMessage request (snake_case). */
    public record SendMessageRequest(
            @JsonProperty("chat_id") UUID chatId,
            @JsonProperty("text") String text,
            @JsonProperty("source_update_id") Long sourceUpdateId,
            @JsonProperty("reply_to_message_id") UUID replyToMessageId,
            @JsonProperty("client_message_id") UUID clientMessageId) {
    }

    /** One command row in setMyCommands; usage_suffix is optional. */
    public record ApiCommand(
            String command,
            String description,
            @JsonProperty("usage_suffix") String usageSuffix) {
    }

    public record SetMyCommandsRequest(List<ApiCommand> commands) {
    }

    /** Exact snake_case setWebhook request; null secret_token means omitted (KEEP). */
    public record SetWebhookRequest(
            @JsonProperty("url") String url,
            @JsonProperty("secret_token") String secretToken,
            @JsonProperty("drop_pending_updates") Boolean dropPendingUpdates) {
        @Override
        public String toString() {
            return "SetWebhookRequest[url=" + url
                    + ", secret_token=" + (secretToken == null ? "null" : "<redacted>")
                    + ", drop_pending_updates=" + dropPendingUpdates + "]";
        }
    }

    /** Exact snake_case deleteWebhook request. */
    public record DeleteWebhookRequest(
            @JsonProperty("drop_pending_updates") Boolean dropPendingUpdates) {
    }

    /** Success envelope {@code {ok:true, result}} with no-store caching. */
    public static ResponseEntity<Map<String, Object>> success(Object result) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("result", result);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(body);
    }

    /** Failure envelope for a typed {@link ApiException}. */
    public static ResponseEntity<Map<String, Object>> errorResponse(ApiException exception) {
        return errorResponse(exception.getHttpStatus(), exception.getCode().getCode(),
                exception.getMessage() == null || exception.getMessage().isBlank()
                        ? exception.getCode().getCode() : exception.getMessage(),
                exception.getCode(), exception.getDetails());
    }

    public static ResponseEntity<Map<String, Object>> errorResponse(int status, String code,
                                                                   String description) {
        return errorResponse(status, code, description, null, Map.of());
    }

    private static ResponseEntity<Map<String, Object>> errorResponse(int status, String code,
                                                                    String description,
                                                                    ApiErrorCode errorCode,
                                                                    Map<String, Object> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error_code", status);
        body.put("code", code);
        body.put("description", description);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                .header(HttpHeaders.CACHE_CONTROL, "no-store");
        boolean rateLimited = errorCode == ApiErrorCode.RATE_LIMITED
                || errorCode == ApiErrorCode.BOT_QUEUE_FULL
                || "RATE_LIMITED".equals(code) || "BOT_QUEUE_FULL".equals(code);
        Object retry = details == null ? null : details.get("retryAfterSeconds");
        if (rateLimited && retry instanceof Number number && number.longValue() > 0) {
            long retryAfter = number.longValue();
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
            Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("retry_after", retryAfter);
            body.put("parameters", parameters);
        }
        return builder.body(body);
    }
}

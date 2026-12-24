package com.nexachat.summary.llm.service;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nexachat.common.util.BoundedHttpResponse;
import com.nexachat.common.error.ApiException;
import com.nexachat.summary.model.SummaryFallbackReason;
import com.nexachat.summary.exception.SummaryProviderException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.model.Prompt;
@Component
public final class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);
    private static final int MAX_RESPONSE_BYTES = 256 * 1024;
    /** Pause before the one permitted 5xx retry, capped by the request deadline. */
    private static final long RETRY_BACKOFF_MS = 250;

    public enum ProviderTier { PRIMARY, FALLBACK, LOCAL, UNSPECIFIED }

    public record TargetConfig(URI endpoint, String apiKey, String model, int timeoutMs, int maxOutputTokens,
                               ProviderTier tier) {

        public TargetConfig(URI endpoint, String apiKey, String model, int timeoutMs, int maxOutputTokens) {
            this(endpoint, apiKey, model, timeoutMs, maxOutputTokens, ProviderTier.UNSPECIFIED);
        }

        @Override
        public String toString() {
            return "TargetConfig[endpoint=" + endpoint + ", apiKey=***, model=" + model
                    + ", timeoutMs=" + timeoutMs + ", maxOutputTokens=" + maxOutputTokens + "]";
        }
    }

    /**
     * A validated completion plus the provider that produced it. The label is
     * additive metadata only: it never carries a key or a model identifier.
     */
    public record LlmCallResult(
            String content,
            String model,
            Integer promptTokens,
            Integer completionTokens,
            boolean fallbackUsed) {
    }

    public record LlmCompletion(String content, Integer promptTokens, Integer completionTokens) {
    }

    private final LlmProperties properties;
    private final LlmFallbackProperties fallbackProperties;
    private final ObjectMapper objectMapper;
    private final ThreadPoolExecutor executor;
    private final HttpClient httpClient;

    public LlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this(properties, new LlmFallbackProperties(), objectMapper);
    }

    @Autowired
    public LlmClient(
            LlmProperties properties,
            LlmFallbackProperties fallbackProperties,
            ObjectMapper objectMapper) {
        this.properties = properties;
        this.fallbackProperties = fallbackProperties;
        this.objectMapper = objectMapper;
        this.executor = new ThreadPoolExecutor(
                2,
                4,
                30,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32),
                daemonThreads(),
                new ThreadPoolExecutor.AbortPolicy());
        this.executor.allowCoreThreadTimeOut(true);
        int maxTimeout = Math.max(1, Math.max(properties.getTimeoutMs(),
                Math.max(properties.getLocalTimeoutMs(), fallbackProperties.getTimeoutMs())));
        this.httpClient = HttpClient.newBuilder()
                .executor(executor)
                .connectTimeout(Duration.ofMillis(maxTimeout))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    public TargetConfig cloudTarget() {
        if (!properties.isUsable()) {
            return null;
        }
        return new TargetConfig(
                properties.endpoint(),
                properties.getApiKey(),
                properties.getModel(),
                properties.getTimeoutMs(),
                properties.getMaxOutputTokens(),
                ProviderTier.PRIMARY);
    }

    public TargetConfig localTarget() {
        if (!properties.isLocalUsable()) {
            return null;
        }
        return new TargetConfig(
                properties.localEndpoint(),
                properties.getLocalApiKey(),
                properties.getLocalModel(),
                properties.getLocalTimeoutMs(),
                properties.getMaxOutputTokens(),
                ProviderTier.LOCAL);
    }

    /**
     * The fallback provider target, or {@code null} when it is disabled or
     * unusable. The fallback reuses the primary output-token budget because
     * it receives the same prompt.
     */
    public TargetConfig fallbackTarget() {
        if (!fallbackProperties.isUsable()) {
            return null;
        }
        return new TargetConfig(
                fallbackProperties.endpoint(),
                fallbackProperties.getApiKey(),
                fallbackProperties.getModel(),
                fallbackProperties.getTimeoutMs(),
                properties.getMaxOutputTokens(),
                ProviderTier.FALLBACK);
    }

    public String complete(Prompt prompt) {
        return completeWithUsage(prompt).content();
    }

    public LlmCompletion completeWithUsage(Prompt prompt) {
        TargetConfig target = cloudTarget();
        if (target == null) {
            target = localTarget();
        }
        if (target == null) {
            throw unavailable();
        }
        return completeWithTarget(prompt, target);
    }

    /**
     * Calls the primary target and, only when the primary fails with a
     * retryable error, tries the fallback once. A non-retryable primary
     * failure (bad request, auth, malformed output) is rethrown unchanged.
     */
    public LlmCallResult completeWithFallback(Prompt prompt, TargetConfig primary, TargetConfig fallback) {
        return completeWithFallback(prompt, primary, fallback, null);
    }

    /**
     * Same as {@link #completeWithFallback(Prompt, TargetConfig, TargetConfig)}, but
     * {@code outboundAllowed} is read immediately before every outbound attempt,
     * including a 5xx retry and the fallback target. A false result cancels that
     * attempt and does not try another target.
     */
    public LlmCallResult completeWithFallback(
            Prompt prompt, TargetConfig primary, TargetConfig fallback, BooleanSupplier outboundAllowed) {
        if (primary == null) {
            if (fallback == null) {
                throw unavailable();
            }
            return completeFallback(prompt, fallback, outboundAllowed);
        }
        try {
            return toResult(completeWithTarget(prompt, primary, outboundAllowed), primary, false);
        } catch (SummaryProviderException exception) {
            if (exception.fallbackReason() == SummaryFallbackReason.NO_CONSENT) {
                throw exception;
            }
            if (exception.isRetryable() && fallback != null) {
                return completeFallback(prompt, fallback, outboundAllowed);
            }
            throw exception;
        }
    }

    /** Plain-text variant of {@link #completeWithFallback}. */
    public LlmCallResult completeTextWithFallback(
            String systemMessage, String userMessage, TargetConfig primary, TargetConfig fallback) {
        return completeTextWithFallback(systemMessage, userMessage, primary, fallback, null);
    }

    public LlmCallResult completeTextWithFallback(
            String systemMessage, String userMessage, TargetConfig primary, TargetConfig fallback,
            BooleanSupplier outboundAllowed) {
        Prompt prompt = new Prompt(systemMessage, userMessage, java.util.Map.of(),
                java.util.Map.of(), java.util.List.of(), com.nexachat.summary.model.SummaryLanguage.EN);
        return completeWithFallback(prompt, primary, fallback, outboundAllowed);
    }

    public LlmCallResult completeWithTargetResult(Prompt prompt, TargetConfig target) {
        return completeWithTargetResult(prompt, target, null);
    }

    public LlmCallResult completeWithTargetResult(Prompt prompt, TargetConfig target, BooleanSupplier outboundAllowed) {
        return toResult(completeWithTarget(prompt, target, outboundAllowed), target, false);
    }

    public LlmCallResult completeTextWithTargetResult(String systemMessage, String userMessage, TargetConfig target) {
        return completeTextWithTargetResult(systemMessage, userMessage, target, null);
    }

    public LlmCallResult completeTextWithTargetResult(
            String systemMessage, String userMessage, TargetConfig target, BooleanSupplier outboundAllowed) {
        return completeTextWithTargetResult(systemMessage, userMessage, target, outboundAllowed, null);
    }

    /** Checks outbound policy and reports each permitted HTTP attempt after the deadline check. */
    public LlmCallResult completeTextWithTargetResult(
            String systemMessage, String userMessage, TargetConfig target,
            BooleanSupplier outboundAllowed, Runnable beforeSend) {
        Prompt prompt = new Prompt(systemMessage, userMessage, java.util.Map.of(),
                java.util.Map.of(), java.util.List.of(), com.nexachat.summary.model.SummaryLanguage.EN);
        return toResult(completeWithTarget(prompt, target, outboundAllowed, beforeSend), target, false);
    }

    /**
     * Plain-text completion for callers outside the summary package. The
     * summary {@link Prompt} record stays package-private; only the two prompt
     * strings are needed to build the OpenAI-compatible request body.
     */
    public String completeTextWithTarget(String systemMessage, String userMessage, TargetConfig target) {
        Prompt prompt = new Prompt(systemMessage, userMessage, java.util.Map.of(),
                java.util.Map.of(), java.util.List.of(), com.nexachat.summary.model.SummaryLanguage.EN);
        return completeWithTarget(prompt, target).content();
    }

    public LlmCompletion completeWithTarget(Prompt prompt, TargetConfig target) {
        return completeWithTarget(prompt, target, null);
    }

    public LlmCompletion completeWithTarget(Prompt prompt, TargetConfig target, BooleanSupplier outboundAllowed) {
        return completeWithTarget(prompt, target, outboundAllowed, null);
    }

    private LlmCompletion completeWithTarget(
            Prompt prompt, TargetConfig target, BooleanSupplier outboundAllowed, Runnable beforeSend) {
        if (target == null || target.endpoint() == null || target.model() == null) {
            throw unavailable();
        }
        byte[] requestBody;
        try {
            requestBody = requestBody(prompt, target);
        } catch (JsonProcessingException | RuntimeException exception) {
            logFailure(target.tier(), "request_serialization");
            throw badOutput();
        }

        long budgetNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(100, target.timeoutMs()));
        long deadline = System.nanoTime() + budgetNanos;
        for (int attempt = 0; attempt < 2; attempt++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                logFailure(target.tier(), "attempt_budget");
                throw timeout();
            }
            if (outboundAllowed != null) {
                if (!authorizeOutbound(outboundAllowed, target.tier())) {
                    throw new SummaryProviderException(SummaryFallbackReason.NO_CONSENT);
                }
                remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    logFailure(target.tier(), "authorization_budget");
                    throw timeout();
                }
            }
            String key = target.apiKey() == null ? "" : target.apiKey().trim();
            if (key.isEmpty()) {
                key = "local-key";
            }
            HttpRequest request;
            try {
                request = HttpRequest.newBuilder(target.endpoint())
                        .timeout(Duration.ofNanos(remaining))
                        .header("Authorization", "Bearer " + key)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(requestBody))
                        .build();
            } catch (RuntimeException exception) {
                logFailure(target.tier(), "request_setup");
                throw exception;
            }
            try {
                var response = BoundedHttpResponse.send(httpClient, request, deadline, MAX_RESPONSE_BYTES, beforeSend);
                int status = response.statusCode();
                if (status < 200 || status >= 300) {
                    log.warn("LLM provider failure tier={} kind=http_status status={}", target.tier(), status);
                    if (status >= 500 && status <= 599 && attempt == 0) {
                        if (deadline - System.nanoTime() > 0) {
                            backoffBeforeRetry(target.tier(), deadline);
                            continue;
                        }
                        throw timeout();
                    }
                    throw httpError(isRetryableStatus(status));
                }
                if (response.body().length == 0) {
                    logFailure(target.tier(), "empty_body");
                    throw badOutput();
                }
                return parseCompletion(response.body(), target.tier());
            } catch (HttpTimeoutException exception) {
                logFailure(target.tier(), exception instanceof HttpConnectTimeoutException
                        ? "connect_timeout" : "response_timeout");
                throw timeout();
            } catch (BoundedHttpResponse.BodyTooLargeException exception) {
                logFailure(target.tier(), "body_too_large");
                throw badOutput();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                logFailure(target.tier(), "interrupted");
                throw timeout();
            } catch (SummaryProviderException exception) {
                throw exception;
            } catch (IOException | RuntimeException exception) {
                logFailure(target.tier(), transportFailureKind(exception));
                throw httpError(true);
            }
        }
        throw httpError(true);
    }

    @PreDestroy
    public void close() {
        executor.shutdownNow();
    }

    /**
     * Bounded pause before the single 5xx retry so a struggling provider is
     * not hit again immediately. The sleep never outlives the request
     * deadline; an interrupt during the pause is reported as a timeout.
     */
    private static void backoffBeforeRetry(ProviderTier tier, long deadlineNanos) {
        long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
        long sleepMs = Math.min(RETRY_BACKOFF_MS, remainingMs);
        if (sleepMs <= 0) {
            return;
        }
        try {
            Thread.sleep(sleepMs);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            logFailure(tier, "retry_interrupted");
            throw timeout();
        }
    }

    private byte[] requestBody(Prompt prompt, TargetConfig target) throws JsonProcessingException {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", target.model().trim());
        body.put("max_tokens", target.maxOutputTokens());
        body.put("temperature", 0);
        ObjectNode format = body.putObject("response_format");
        if (prompt.structuredOutput() && supportsJsonSchema(target)) {
            format.put("type", "json_schema");
            ObjectNode jsonSchema = format.putObject("json_schema");
            jsonSchema.put("name", "summary");
            jsonSchema.set("schema", summarySchema());
        } else {
            format.put("type", "json_object");
        }
        ArrayNode messages = body.putArray("messages");
        ObjectNode system = messages.addObject();
        system.put("role", "system");
        system.put("content", prompt.systemMessage());
        ObjectNode user = messages.addObject();
        user.put("role", "user");
        user.put("content", prompt.userMessage());
        return objectMapper.writeValueAsBytes(body);
    }

    private ObjectNode summarySchema() {
        ObjectNode schema = objectMapper.createObjectNode();
        schema.put("type", "object");
        ObjectNode properties = schema.putObject("properties");
        properties.putObject("overview").put("type", "string");
        properties.set("keyPoints", citedItemArray(objectMapper));
        properties.set("decisions", citedItemArray(objectMapper));
        ObjectNode actionItem = objectMapper.createObjectNode();
        actionItem.put("type", "object");
        ObjectNode actionProps = actionItem.putObject("properties");
        actionProps.putObject("text").put("type", "string");
        actionProps.putObject("owner").putArray("type").add("string").add("null");
        actionProps.putObject("dueHint").putArray("type").add("string").add("null");
        actionProps.set("citations", citationsArray(objectMapper));
        actionItem.putArray("required").add("text").add("owner").add("dueHint").add("citations");
        ObjectNode actionItems = objectMapper.createObjectNode();
        actionItems.put("type", "array");
        actionItems.set("items", actionItem);
        properties.set("actionItems", actionItems);
        properties.set("questions", citedItemArray(objectMapper));
        ObjectNode topics = objectMapper.createObjectNode();
        topics.put("type", "array");
        topics.putObject("items").put("type", "string");
        properties.set("topics", topics);
        ArrayNode required = schema.putArray("required");
        required.add("overview").add("keyPoints").add("decisions").add("actionItems").add("questions").add("topics");
        return schema;
    }

    private static ObjectNode citedItemArray(ObjectMapper objectMapper) {
        ObjectNode item = objectMapper.createObjectNode();
        item.put("type", "object");
        ObjectNode itemProps = item.putObject("properties");
        itemProps.putObject("text").put("type", "string");
        itemProps.set("citations", citationsArray(objectMapper));
        item.putArray("required").add("text").add("citations");
        ObjectNode array = objectMapper.createObjectNode();
        array.put("type", "array");
        array.set("items", item);
        return array;
    }

    private static ObjectNode citationsArray(ObjectMapper objectMapper) {
        ObjectNode citations = objectMapper.createObjectNode();
        citations.put("type", "array");
        citations.putObject("items").put("type", "integer");
        return citations;
    }

    private LlmCompletion parseCompletion(byte[] responseBody, ProviderTier tier) {
        try (JsonParser parser = objectMapper.getFactory().createParser(responseBody)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw badOutput();
            }
            String content = null;
            Integer promptTokens = null;
            Integer completionTokens = null;
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token == null) {
                    throw badOutput();
                }
                String field = parser.currentName();
                token = parser.nextToken();
                if ("choices".equals(field) && token == JsonToken.START_ARRAY) {
                    while (parser.nextToken() != JsonToken.END_ARRAY) {
                        if (parser.currentToken() == JsonToken.START_OBJECT) {
                            String choiceContent = readChoice(parser);
                            if (content == null && choiceContent != null) {
                                content = choiceContent;
                            }
                        } else {
                            parser.skipChildren();
                        }
                    }
                } else if ("usage".equals(field) && token == JsonToken.START_OBJECT) {
                    while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                        if (token == null) {
                            throw badOutput();
                        }
                        String usageField = parser.currentName();
                        token = parser.nextToken();
                        if ("prompt_tokens".equals(usageField) && token.isNumeric()) {
                            promptTokens = parser.getIntValue();
                        } else if ("completion_tokens".equals(usageField) && token.isNumeric()) {
                            completionTokens = parser.getIntValue();
                        } else {
                            parser.skipChildren();
                        }
                    }
                } else {
                    parser.skipChildren();
                }
            }
            if (content != null && !content.isBlank()) {
                return new LlmCompletion(content, promptTokens, completionTokens);
            }
        } catch (JsonProcessingException exception) {
            logFailure(tier, "envelope_json");
            throw badOutput();
        } catch (SummaryProviderException exception) {
            logFailure(tier, "envelope_shape");
            throw exception;
        } catch (IOException exception) {
            logFailure(tier, "envelope_read");
            throw httpError(true);
        }
        logFailure(tier, "missing_content");
        throw badOutput();
    }

    private static String readChoice(JsonParser parser) throws IOException {
        String content = null;
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
            if (token == null) {
                throw badOutput();
            }
            String field = parser.currentName();
            token = parser.nextToken();
            if ("message".equals(field) && token == JsonToken.START_OBJECT) {
                String messageContent = readMessage(parser);
                if (content == null) {
                    content = messageContent;
                }
            } else {
                parser.skipChildren();
            }
        }
        return content;
    }

    private static String readMessage(JsonParser parser) throws IOException {
        String content = null;
        JsonToken token;
        while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
            if (token == null) {
                throw badOutput();
            }
            String field = parser.currentName();
            token = parser.nextToken();
            if ("content".equals(field) && token == JsonToken.VALUE_STRING) {
                content = parser.getText();
            } else {
                parser.skipChildren();
            }
        }
        return content;
    }

    private static ThreadFactory daemonThreads() {
        AtomicInteger sequence = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, "summary-llm-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    private static boolean authorizeOutbound(BooleanSupplier check, ProviderTier tier) {
        try {
            return check.getAsBoolean();
        } catch (ApiException | SummaryProviderException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            logFailure(tier, "authorization_check");
            throw exception;
        }
    }

    private static String transportFailureKind(Exception failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof UnknownHostException || cause instanceof UnresolvedAddressException) {
                return "dns";
            }
            if (cause instanceof SSLException) {
                return "tls";
            }
        }
        if (failure instanceof ConnectException) {
            return "connect";
        }
        return failure instanceof IOException ? "transport_io" : "transport_runtime";
    }

    private static void logFailure(ProviderTier tier, String kind) {
        // Fixed labels only. Provider and parser exceptions can contain endpoint or body text.
        log.warn("LLM provider failure tier={} kind={}", tier, kind);
    }

    private static SummaryProviderException unavailable() {
        return new SummaryProviderException(SummaryFallbackReason.LLM_DISABLED);
    }

    private static SummaryProviderException timeout() {
        return new SummaryProviderException(SummaryFallbackReason.LLM_TIMEOUT, true);
    }

    private static SummaryProviderException httpError(boolean retryable) {
        return new SummaryProviderException(SummaryFallbackReason.LLM_HTTP_ERROR, retryable);
    }

    private static SummaryProviderException badOutput() {
        return new SummaryProviderException(SummaryFallbackReason.LLM_BAD_OUTPUT);
    }

    private static boolean isRetryableStatus(int status) {
        return status == 429 || (status >= 500 && status <= 599);
    }

    private static boolean supportsJsonSchema(TargetConfig target) {
        if (target.tier() == ProviderTier.FALLBACK) {
            return false;
        }
        String host = target.endpoint() == null ? null : target.endpoint().getHost();
        return host == null || !host.toLowerCase(java.util.Locale.ROOT).contains("deepseek");
    }

    private static LlmCallResult toResult(LlmCompletion completion, TargetConfig target, boolean fallbackUsed) {
        return new LlmCallResult(
                completion.content(),
                target.model(),
                completion.promptTokens(),
                completion.completionTokens(),
                fallbackUsed);
    }

    private LlmCallResult completeFallback(Prompt prompt, TargetConfig fallback, BooleanSupplier outboundAllowed) {
        return toResult(completeWithTarget(prompt, fallback, outboundAllowed), fallback, true);
    }
}

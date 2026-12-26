package com.nexachat.mail.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.nexachat.mail.model.AnnouncementEmail;
import com.nexachat.mail.model.AnnouncementMailContent;
import com.nexachat.mail.model.OtpEmail;
import com.nexachat.mail.model.OtpMailContent;
import com.nexachat.mail.model.WelcomeEmail;
import com.nexachat.mail.model.WelcomeMailContent;
/**
 * Sends security codes through the Resend HTTP API.
 *
 * <p>A send is attempted twice at most, and only after a rate limit, a server error or a network
 * failure. The idempotency key makes the second attempt safe: Resend delivers one message per key.
 * Logs carry the status and Resend's error name, never the recipient, the code or the request body.
 */
public final class ResendMailSender implements MailSender {

    private static final Logger log = LoggerFactory.getLogger(ResendMailSender.class);
    private static final String ENDPOINT = "https://api.resend.com/emails";
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofMillis(500);
    private static final Pattern ERROR_NAME = Pattern.compile("\"name\"\\s*:\\s*\"([a-z_]{1,64})\"");

    private final RestClient restClient;
    private final String apiKey;
    private final String from;
    private final Duration retryDelay;

    public ResendMailSender(RestClient restClient, String apiKey, String from) {
        this(restClient, apiKey, from, DEFAULT_RETRY_DELAY);
    }

    public ResendMailSender(RestClient restClient, String apiKey, String from, Duration retryDelay) {
        this.restClient = restClient;
        this.apiKey = apiKey;
        this.from = from;
        this.retryDelay = retryDelay;
    }

    @Override
    public boolean isAvailable() {
        return apiKey != null && !apiKey.isBlank() && from != null && !from.isBlank();
    }

    @Override
    public void sendOtp(OtpEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("Resend mail is not configured");
        }
        OtpMailContent content = OtpMailContent.forCode(email.purpose(), email.code(), email.locale());
        Map<String, Object> body = Map.of(
                "from", from,
                "to", List.of(email.recipient()),
                "subject", content.subject(),
                "text", content.text(),
                "html", content.html(),
                "headers", Map.of(
                        "Auto-Submitted", "auto-generated",
                        "X-Auto-Response-Suppress", "All"),
                "tags", List.of(
                        Map.of("name", "category", "value", "otp"),
                        Map.of("name", "purpose", "value", email.purpose().name().toLowerCase(Locale.ROOT))));
        deliver(body, email.idempotencyKey(), "an OTP message");
    }

    @Override
    public void sendWelcome(WelcomeEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("Resend mail is not configured");
        }
        WelcomeMailContent content = WelcomeMailContent.forGoogleSignUp(
                email.displayName(), email.recipient(), email.createdAt(), email.locale(),
                email.unsubscribeUrl());
        Map<String, Object> body = Map.of(
                "from", from,
                "to", List.of(email.recipient()),
                "subject", content.subject(),
                "text", content.text(),
                "html", content.html(),
                "headers", headersWithUnsubscribe(email.unsubscribeUrl()),
                "tags", List.of(
                        Map.of("name", "category", "value", "welcome"),
                        Map.of("name", "provider", "value", "google")));
        deliver(body, email.idempotencyKey(), "a welcome message");
    }

    @Override
    public void sendAnnouncement(AnnouncementEmail email) {
        if (!isAvailable()) {
            throw new IllegalStateException("Resend mail is not configured");
        }
        AnnouncementMailContent content = AnnouncementMailContent.forAnnouncement(email);
        String typeTag = email.category().name().toLowerCase(Locale.ROOT);
        Map<String, Object> body = Map.of(
                "from", from,
                "to", List.of(email.recipient()),
                "subject", content.subject(),
                "text", content.text(),
                "html", content.html(),
                "headers", headersWithUnsubscribe(email.unsubscribeUrl()),
                "tags", List.of(
                        Map.of("name", "category", "value", "announcement"),
                        Map.of("name", "type", "value", typeTag)));
        deliver(body, email.idempotencyKey(), "an announcement message");
    }

    private static Map<String, String> headersWithUnsubscribe(String unsubscribeUrl) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Auto-Submitted", "auto-generated");
        headers.put("X-Auto-Response-Suppress", "All");
        if (unsubscribeUrl != null && !unsubscribeUrl.isBlank()) {
            headers.put("List-Unsubscribe", "<" + unsubscribeUrl.trim() + ">");
            headers.put("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
        }
        return headers;
    }

    private void deliver(Map<String, Object> body, String idempotencyKey, String label) {
        for (int attempt = 1; ; attempt++) {
            Duration pauseDuration = retryDelay;
            try {
                post(body, idempotencyKey);
                return;
            } catch (RestClientResponseException exception) {
                HttpStatusCode status = exception.getStatusCode();
                boolean transientFailure = status.value() == 429 || status.is5xxServerError();
                log.warn("Resend rejected {}: status={} error={} attempt={}",
                        label, status.value(), errorName(exception), attempt);
                if (!transientFailure || attempt >= 2) {
                    throw new IllegalStateException("Resend delivery failed with status " + status.value());
                }
                if (status.value() == 429) {
                    pauseDuration = retryAfterDelay(exception, retryDelay);
                }
            } catch (ResourceAccessException exception) {
                log.warn("Resend could not be reached for {}: attempt={}", label, attempt);
                if (attempt >= 2) {
                    throw new IllegalStateException("Resend delivery failed: provider unreachable");
                }
            }
            pause(pauseDuration);
        }
    }

    private static Duration retryAfterDelay(RestClientResponseException exception, Duration fallback) {
        if (fallback == null || fallback.isZero() || fallback.isNegative()) {
            return fallback == null ? Duration.ZERO : fallback;
        }
        HttpHeaders headers = exception.getResponseHeaders();
        String raw = headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            long seconds = Long.parseLong(raw.trim());
            return Duration.ofSeconds(Math.clamp(seconds, 1L, 10L));
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void post(Map<String, Object> body, String idempotencyKey) {
        RestClient.RequestBodySpec request = restClient.post()
                .uri(ENDPOINT)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                .contentType(MediaType.APPLICATION_JSON);
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            request = request.header("Idempotency-Key", idempotencyKey);
        }
        request.body(body).retrieve().toBodilessEntity();
    }

    private void pause(Duration delay) {
        if (delay == null || delay.isZero() || delay.isNegative()) {
            return;
        }
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Resend delivery interrupted");
        }
    }

    private static String errorName(RestClientResponseException exception) {
        Matcher matcher = ERROR_NAME.matcher(exception.getResponseBodyAsString());
        return matcher.find() ? matcher.group(1) : "unknown";
    }

    public static RestClient createClient() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        org.springframework.http.client.JdkClientHttpRequestFactory requestFactory =
                new org.springframework.http.client.JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(requestFactory).build();
    }
}

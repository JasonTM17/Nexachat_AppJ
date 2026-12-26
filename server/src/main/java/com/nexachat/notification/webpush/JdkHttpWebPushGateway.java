package com.nexachat.notification.webpush;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
public class JdkHttpWebPushGateway implements WebPushGateway {

    private static final Logger log = LoggerFactory.getLogger(JdkHttpWebPushGateway.class);
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient httpClient;

    public JdkHttpWebPushGateway() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public Outcome send(URI endpoint, byte[] encryptedBody, int ttlSeconds, String vapidAuthorizationHeader) {
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/octet-stream")
                .header("Content-Encoding", "aes128gcm")
                .header("TTL", String.valueOf(ttlSeconds))
                .header("Urgency", "normal")
                .header("Authorization", vapidAuthorizationHeader)
                .POST(HttpRequest.BodyPublishers.ofByteArray(encryptedBody))
                .build();
        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return Outcome.DELIVERED;
            }
            if (status == 404 || status == 410) {
                return Outcome.EXPIRED;
            }
            log.warn("Web Push delivery returned HTTP {} for host {}", status, endpoint.getHost());
            return Outcome.TRANSIENT_ERROR;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Outcome.TRANSIENT_ERROR;
        } catch (IOException ex) {
            log.warn("Web Push delivery failed for host {}: {}", endpoint.getHost(), ex.getClass().getSimpleName());
            return Outcome.TRANSIENT_ERROR;
        }
    }
}

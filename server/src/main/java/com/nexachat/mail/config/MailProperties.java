package com.nexachat.mail.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "nexachat.mail")
public record MailProperties(
        String provider,
        String from,
        Smtp smtp,
        Resend resend,
        String unsubscribeSecret,
        String publicApiBaseUrl
) {

    /** Backward-compatible 4-arg constructor predating RFC 8058 unsubscribe links. */
    public MailProperties(String provider, String from, Smtp smtp, Resend resend) {
        this(provider, from, smtp, resend, null, null);
    }

    public record Smtp(String host, int port, String username, String password, String from) {
    }

    public record Resend(String apiKey) {
    }
}

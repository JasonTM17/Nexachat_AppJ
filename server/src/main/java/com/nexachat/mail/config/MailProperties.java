package com.nexachat.mail.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "nexachat.mail")
public record MailProperties(
        String provider,
        String from,
        Smtp smtp,
        Resend resend,
        String unsubscribeSecret,
        String publicApiBaseUrl
) {

    @ConstructorBinding
    public MailProperties(
            String provider,
            String from,
            Smtp smtp,
            Resend resend,
            String unsubscribeSecret,
            String publicApiBaseUrl
    ) {
        this.provider = provider;
        this.from = from;
        this.smtp = smtp;
        this.resend = resend;
        this.unsubscribeSecret = unsubscribeSecret;
        this.publicApiBaseUrl = publicApiBaseUrl;
    }

    /** Backward-compatible 4-arg constructor predating RFC 8058 unsubscribe links. */
    public MailProperties(String provider, String from, Smtp smtp, Resend resend) {
        this(provider, from, smtp, resend, null, null);
    }

    public record Smtp(String host, int port, String username, String password, String from) {
    }

    public record Resend(String apiKey) {
    }
}

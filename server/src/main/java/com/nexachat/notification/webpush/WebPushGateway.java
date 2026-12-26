package com.nexachat.notification.webpush;

import java.net.URI;

public interface WebPushGateway {

    enum Outcome {
        DELIVERED,
        EXPIRED,
        TRANSIENT_ERROR
    }

    Outcome send(URI endpoint, byte[] encryptedBody, int ttlSeconds, String vapidAuthorizationHeader);
}

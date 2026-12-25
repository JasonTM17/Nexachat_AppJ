package com.nexachat.notification.exception;

/**
 * Raised when an OAuth2 access token cannot be obtained. The message is safe to
 * log: it never carries the private key, the access token, or the token
 * endpoint response body.
 */
public final class FcmTokenException extends RuntimeException {

    private final boolean retryable;

    public FcmTokenException(String message) {
        this(message, true);
    }

    public FcmTokenException(String message, boolean retryable) {
        super(message);
        this.retryable = retryable;
    }

    /** True for transient endpoint/network failures that may succeed on a bounded retry. */
    public boolean isRetryable() {
        return retryable;
    }
}

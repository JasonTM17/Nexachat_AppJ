package com.nexachat.admin.exception;

/**
 * Typed WebAuthn verification failure carrying a short, non-sensitive reason
 * code suitable for audit details ({@code invalid-challenge},
 * {@code invalid-signature}, {@code sign-count}, ...). Messages never include
 * key material, signatures or challenge values.
 */
public class WebAuthnException extends Exception {

    private final String reason;

    public WebAuthnException(String reason) {
        super(reason);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}

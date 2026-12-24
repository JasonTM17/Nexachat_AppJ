package com.nexachat.auth.model;

import java.util.UUID;
/** Published inside the issuance transaction, never for token rotation or identity linking. */
public record LoginIssued(UUID userId, Method method, boolean registration) {
    public enum Method { PHONE, EMAIL, GOOGLE }
}

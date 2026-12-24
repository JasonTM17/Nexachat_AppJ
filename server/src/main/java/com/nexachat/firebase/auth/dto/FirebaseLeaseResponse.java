package com.nexachat.firebase.auth.dto;

import java.time.Instant;
public record FirebaseLeaseResponse(Instant leaseUntil, String transport) {
}

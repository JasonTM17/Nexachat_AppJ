package com.nexachat.contact.dto;

import jakarta.validation.constraints.Size;
/**
 * POST /contacts body. Exactly one of {@code phone}, {@code email}, or
 * {@code userId} must be supplied — the XOR is enforced in
 * {@link com.nexachat.contact.controller.ContactController}.
 * {@code phone} accepts local or international format (E.164 in
 * {@code PhoneService}); {@code email} is trimmed, lowercased, and validated
 * like recovery email ({@code EmailOtpService.normalizeEmail}); {@code userId}
 * targets a user discovered by name/email search, QR scan, or profile tap,
 * whose private {@code phone}/{@code email} the client never received.
 */
public record AddContactRequest(
        @Size(max = 32) String phone,
        @Size(max = 254) String email,
        @Size(max = 64) String userId
) {
}

package com.nexachat.feature.contacts.model;

/**
 * Decides whether an add-by-phone attempt targets the signed-in account.
 * Comparison uses the same E.164 normalization as the contact request.
 */
public final class SelfContactGuard {

    public static final String ERROR_CODE = "CANNOT_ADD_SELF";

    private SelfContactGuard() {
    }

    public static boolean isOwnPhone(String candidate, String ownPhone) {
        if (candidate == null || ownPhone == null || ownPhone.isBlank()) {
            return false;
        }
        String left = com.nexachat.core.common.PhoneNormalizer.toE164(candidate);
        String right = com.nexachat.core.common.PhoneNormalizer.toE164(ownPhone);
        return !left.isEmpty() && left.equals(right);
    }

    public static boolean isOwnEmail(String candidate, String ownEmail) {
        if (candidate == null || ownEmail == null) {
            return false;
        }
        return candidate.trim().equalsIgnoreCase(ownEmail.trim());
    }

    /** Exact id match; both sides are server-issued UUID strings. */
    public static boolean isOwnId(String candidate, String ownId) {
        if (candidate == null || ownId == null) {
            return false;
        }
        return candidate.trim().equalsIgnoreCase(ownId.trim());
    }
}

package com.nexachat.feature.contacts.model;

import androidx.annotation.NonNull;
import com.nexachat.feature.profile.model.RecoveryEmailAddressValidator;
import java.util.Locale;
import java.util.Objects;
/** Classifies add-contact sheet input as a phone lookup or an email lookup. */
public final class AddContactInputDetector {

    public enum Kind {
        PHONE,
        EMAIL,
        INVALID
    }

    private AddContactInputDetector() {
    }

  public static boolean containsEmailHint(@NonNull String raw) {
        Objects.requireNonNull(raw, "raw");
        return raw.indexOf('@') >= 0;
    }

    @NonNull
    public static Kind classify(@NonNull String raw) {
        Objects.requireNonNull(raw, "raw");
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return Kind.INVALID;
        }
        if (containsEmailHint(trimmed)) {
            return RecoveryEmailAddressValidator.isValid(trimmed) ? Kind.EMAIL : Kind.INVALID;
        }
        return looksLikePhone(trimmed) ? Kind.PHONE : Kind.INVALID;
    }

    /** Accepts an optional leading plus, separators, and 8-15 digits. */
    private static boolean looksLikePhone(@NonNull String value) {
        int digits = 0;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (Character.isDigit(current)) {
                digits++;
                continue;
            }
            if (current == '+' && index == 0) {
                continue;
            }
            if (current == ' ' || current == '-' || current == '.'
                    || current == '(' || current == ')') {
                continue;
            }
            return false;
        }
        return digits >= 8 && digits <= 15;
    }

    @NonNull
    public static String normalizeEmail(@NonNull String raw) {
        Objects.requireNonNull(raw, "raw");
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}

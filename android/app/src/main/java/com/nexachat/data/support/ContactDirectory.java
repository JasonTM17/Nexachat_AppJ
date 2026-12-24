package com.nexachat.data.support;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable snapshot of the owner's contacts for resolving the private alias
 * (the "nickname" only this account sees) in every screen that renders a peer.
 */
public final class ContactDirectory {

    private record Entry(@NonNull String displayName, @Nullable String aliasName) { }

    private static final ContactDirectory EMPTY = new ContactDirectory(Map.of());

    private final Map<String, Entry> byUserId;

    private ContactDirectory(@NonNull Map<String, Entry> byUserId) {
        this.byUserId = byUserId;
    }

    @NonNull
    public static ContactDirectory empty() {
        return EMPTY;
    }

    @NonNull
    public static ContactDirectory from(@Nullable List<Contact> contacts) {
        if (contacts == null || contacts.isEmpty()) {
            return EMPTY;
        }
        Map<String, Entry> indexed = new LinkedHashMap<>();
        for (Contact contact : contacts) {
            if (contact == null || contact.getUserId().isBlank()) {
                continue;
            }
            indexed.put(contact.getUserId(),
                    new Entry(contact.getDisplayName(), cleanAlias(contact.getAliasName())));
        }
        return indexed.isEmpty()
                ? EMPTY
                : new ContactDirectory(Collections.unmodifiableMap(indexed));
    }

    @Nullable
    private static String cleanAlias(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public boolean isEmpty() {
        return byUserId.isEmpty();
    }

    /** Non-blank alias saved for {@code userId}, or null when none is set. */
    @Nullable
    public String aliasOf(@Nullable String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        Entry entry = byUserId.get(userId);
        return entry == null ? null : entry.aliasName();
    }

    public boolean hasAlias(@Nullable String userId) {
        return aliasOf(userId) != null;
    }

    /** Real profile name from the contact row, or null when unknown. */
    @Nullable
    public String realNameOf(@Nullable String userId) {
        if (userId == null || userId.isBlank()) {
            return null;
        }
        Entry entry = byUserId.get(userId);
        if (entry == null) {
            return null;
        }
        String name = entry.displayName();
        return name == null || name.isBlank() ? null : name.trim();
    }

    /**
     * The owner-facing label for a peer: the saved alias wins, otherwise the
     * supplied runtime name, otherwise the contact profile name.
     */
    @NonNull
    public String labelFor(@Nullable String userId, @Nullable String fallbackName) {
        String alias = aliasOf(userId);
        if (alias != null) {
            return alias;
        }
        if (fallbackName != null && !fallbackName.isBlank()) {
            return fallbackName;
        }
        String realName = realNameOf(userId);
        return realName != null ? realName : "";
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ContactDirectory directory)) {
            return false;
        }
        return byUserId.equals(directory.byUserId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(byUserId);
    }
}

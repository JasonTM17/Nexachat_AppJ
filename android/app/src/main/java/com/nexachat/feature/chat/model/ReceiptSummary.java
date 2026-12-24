package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import java.util.List;
import java.util.Objects;
/**
 * Per-message group read-receipt roster: members who have read the message
 * ({@code lastReadSeq >= seq}) and visible members who have not yet. Only
 * members whose watermark the server exposed are present; names already fall
 * back to user ids when a roster display name is blank.
 */
public final class ReceiptSummary {

    @NonNull private final List<String> seenNames;
    @NonNull private final List<String> unseenNames;

    public ReceiptSummary(@NonNull List<String> seenNames, @NonNull List<String> unseenNames) {
        this.seenNames = List.copyOf(seenNames);
        this.unseenNames = List.copyOf(unseenNames);
    }

    @NonNull
    public List<String> getSeenNames() {
        return seenNames;
    }

    @NonNull
    public List<String> getUnseenNames() {
        return unseenNames;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ReceiptSummary that)) return false;
        return seenNames.equals(that.seenNames) && unseenNames.equals(that.unseenNames);
    }

    @Override
    public int hashCode() {
        return Objects.hash(seenNames, unseenNames);
    }

    @NonNull
    @Override
    public String toString() {
        return "ReceiptSummary{seen=" + seenNames + ", unseen=" + unseenNames + "}";
    }
}

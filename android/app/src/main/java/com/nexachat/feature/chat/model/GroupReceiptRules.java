package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.GroupMember;
import com.nexachat.feature.chat.adapter.MessageViewTypeMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
/**
 * Pure rules for per-member group read receipts and the roster watermarks that
 * feed them. No Android runtime is required, so the whole contract (summary
 * partitioning, eligibility, monotonic merge, realtime advance) stays directly
 * unit-testable.
 */
public final class GroupReceiptRules {

    private GroupReceiptRules() {}

    /**
     * Only a live, sent own message with a real server sequence can carry a
     * read receipt. Pending/failed rows, tombstones and system notices never
     * can.
     */
    public static boolean isEligibleOwnMessage(@Nullable ChatMessage message) {
        if (message == null || !message.getMine() || message.isDeleted()) {
            return false;
        }
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            return false;
        }
        Long seq = message.getSeq();
        if (seq == null || seq <= 0L) {
            return false;
        }
        DeliveryStatus status = message.getStatus();
        return status == DeliveryStatus.SENT
                || status == DeliveryStatus.DELIVERED
                || status == DeliveryStatus.READ;
    }

    /**
     * Builds the receipt summary for one eligible own GROUP message. Returns
     * null when receipts are off, the conversation is direct, the message is
     * ineligible, or no non-self member exposes a read watermark (legacy
     * server, hidden privacy, or only hidden members). Hidden members
     * ({@code lastReadSeq == null}) are excluded from both lists.
     */
    @Nullable
    public static ReceiptSummary summaryFor(
            boolean isGroup,
            boolean showSeen,
            @Nullable String myUserId,
            @Nullable ChatMessage message,
            @Nullable List<GroupMember> members) {
        if (!isGroup || !showSeen || !isEligibleOwnMessage(message) || members == null
                || members.isEmpty()) {
            return null;
        }
        long seq = message.getSeq();
        List<String> seen = new ArrayList<>();
        List<String> unseen = new ArrayList<>();
        for (GroupMember member : members) {
            if (member == null) continue;
            String userId = member.getUserId();
            if (myUserId != null && !myUserId.isBlank() && myUserId.equals(userId)) {
                continue;
            }
            Long lastRead = member.getLastReadSeq();
            if (lastRead == null) {
                continue;
            }
            String label = displayLabel(member);
            if (lastRead >= seq) {
                seen.add(label);
            } else {
                unseen.add(label);
            }
        }
        if (seen.isEmpty() && unseen.isEmpty()) {
            return null;
        }
        return new ReceiptSummary(seen, unseen);
    }

    @NonNull
    private static String displayLabel(@NonNull GroupMember member) {
        String name = member.getDisplayName();
        String trimmed = name == null ? "" : name.trim();
        if (!trimmed.isEmpty()) {
            return trimmed;
        }
        String userId = member.getUserId();
        return userId == null ? "" : userId;
    }

    /** Resource for the receipt text: seen-only, unseen-only, or both. */
    @StringRes
    public static int receiptTemplateRes(@NonNull ReceiptSummary summary) {
        boolean hasSeen = !summary.getSeenNames().isEmpty();
        boolean hasUnseen = !summary.getUnseenNames().isEmpty();
        if (hasSeen && hasUnseen) {
            return R.string.receipt_seen_and_unseen;
        }
        if (hasUnseen) {
            return R.string.receipt_unseen_names;
        }
        if (hasSeen) {
            return R.string.receipt_seen_names;
        }
        return 0;
    }

    /** Joins display names for the receipt line with the shared separator. */
    @NonNull
    public static String joinNames(@NonNull List<String> names) {
        return String.join(", ", names);
    }

    /**
     * Merges a freshly fetched roster's per-member watermarks with the ones
     * already on screen. A visible fetched watermark advances monotonically
     * when the existing value is also visible; a null fetched watermark means
     * the server hid or removed visibility, so null wins and the member stays
     * hidden. Roster identity/name/avatar/role always come from the fresh
     * fetch; members absent from it are dropped.
     */
    @NonNull
    public static List<GroupMember> mergeWatermarks(
            @Nullable List<GroupMember> existingMembers,
            @NonNull List<GroupMember> fetchedMembers) {
        Map<String, GroupMember> existingById = new HashMap<>();
        if (existingMembers != null) {
            for (GroupMember member : existingMembers) {
                if (member != null) existingById.put(member.getUserId(), member);
            }
        }
        List<GroupMember> merged = new ArrayList<>(fetchedMembers.size());
        for (GroupMember fetched : fetchedMembers) {
            if (fetched == null) continue;
            GroupMember existing = existingById.get(fetched.getUserId());
            Long read = mergeWatermark(
                    existing == null ? null : existing.getLastReadSeq(), fetched.getLastReadSeq());
            Long delivered = mergeWatermark(
                    existing == null ? null : existing.getLastDeliveredSeq(),
                    fetched.getLastDeliveredSeq());
            merged.add(new GroupMember(
                    fetched.getUserId(),
                    fetched.getDisplayName(),
                    fetched.getPhone(),
                    fetched.getAvatarUrl(),
                    fetched.getRole(),
                    read,
                    delivered));
        }
        return Collections.unmodifiableList(merged);
    }

    @Nullable
    private static Long mergeWatermark(@Nullable Long existing, @Nullable Long fetched) {
        if (fetched == null) return null;
        if (existing == null) return fetched;
        return Math.max(existing, fetched);
    }

    /**
     * Applies a realtime read event to the roster: advances only the matching
     * member in this conversation whose existing watermark is visible
     * (non-null), monotonically, and never for self, hidden members, unknown
     * users, or another conversation. Returns the same list instance when
     * nothing changed so callers can cheaply skip republishing.
     */
    @NonNull
    public static List<GroupMember> applyReadEvent(
            @NonNull List<GroupMember> members,
            @Nullable String eventConversationId,
            @Nullable String activeConversationId,
            @Nullable String myUserId,
            @Nullable String userId,
            @Nullable Long upToSeq) {
        if (members.isEmpty() || eventConversationId == null || activeConversationId == null
                || !eventConversationId.equals(activeConversationId)
                || userId == null || userId.isBlank() || upToSeq == null
                || userId.equals(myUserId)) {
            return members;
        }
        for (int index = 0; index < members.size(); index++) {
            GroupMember member = members.get(index);
            if (member == null || !userId.equals(member.getUserId())) continue;
            Long existing = member.getLastReadSeq();
            if (existing == null) return members;
            long advanced = Math.max(existing, upToSeq);
            if (advanced == existing) return members;
            List<GroupMember> updated = new ArrayList<>(members);
            updated.set(index, member.withLastReadSeq(advanced));
            return Collections.unmodifiableList(updated);
        }
        return members;
    }

    /**
     * Stable memo key for everything in the roster that can change a rendered
     * group receipt row (caller visibility, viewer identity, member names and
     * read watermarks). Equal signatures must not trigger a row rebuild.
     */
    @NonNull
    public static String rosterSignature(
            boolean showSeen,
            @Nullable String myUserId,
            @Nullable List<GroupMember> members) {
        StringBuilder signature = new StringBuilder(64);
        signature.append(showSeen ? '1' : '0').append('|');
        if (myUserId != null) signature.append(myUserId);
        if (members != null) {
            for (GroupMember member : members) {
                if (member == null) continue;
                signature.append('|')
                        .append(member.getUserId())
                        .append('=')
                        .append(member.getDisplayName())
                        .append(':')
                        .append(member.getLastReadSeq());
            }
        }
        return signature.toString();
    }
}

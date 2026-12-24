package com.nexachat.data.support;

import androidx.annotation.Nullable;
import java.util.Objects;
/**
 * Group member projection. Role stays nullable because early server payloads
 * may omit it; a missing role hides admin affordances while the server remains
 * the authorization boundary.
 *
 * <p>Per-member read/delivered watermarks are nullable: null means the server
 * hid them (self, blocked, privacy, or an older server) and must never be
 * treated as zero or shown in a receipt summary.
 */
public final class GroupMember {

    public static final String ROLE_ADMIN = "ADMIN";

    private final String userId;
    private final String displayName;
    @Nullable private final String phone;
    @Nullable private final String avatarUrl;
    @Nullable private final String role;
    @Nullable private final Long lastReadSeq;
    @Nullable private final Long lastDeliveredSeq;

    public GroupMember(
            String userId,
            String displayName,
            @Nullable String phone,
            @Nullable String avatarUrl,
            @Nullable String role) {
        this(userId, displayName, phone, avatarUrl, role, null, null);
    }

    public GroupMember(
            String userId,
            String displayName,
            @Nullable String phone,
            @Nullable String avatarUrl,
            @Nullable String role,
            @Nullable Long lastReadSeq,
            @Nullable Long lastDeliveredSeq) {
        this.userId = Objects.requireNonNull(userId, "userId");
        this.displayName = Objects.requireNonNull(displayName, "displayName");
        this.phone = phone;
        this.avatarUrl = avatarUrl;
        this.role = role;
        this.lastReadSeq = lastReadSeq;
        this.lastDeliveredSeq = lastDeliveredSeq;
    }

    public String getUserId() { return userId; }
    public String getDisplayName() { return displayName; }
    @Nullable public String getPhone() { return phone; }
    @Nullable public String getAvatarUrl() { return avatarUrl; }
    @Nullable public String getRole() { return role; }
    @Nullable public Long getLastReadSeq() { return lastReadSeq; }
    @Nullable public Long getLastDeliveredSeq() { return lastDeliveredSeq; }

    public boolean isAdmin() {
        return ROLE_ADMIN.equals(role);
    }

    /** Returns a copy with a new read watermark, preserving every other field. */
    public GroupMember withLastReadSeq(@Nullable Long nextLastReadSeq) {
        return new GroupMember(
                userId, displayName, phone, avatarUrl, role, nextLastReadSeq, lastDeliveredSeq);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof GroupMember that)) return false;
        return userId.equals(that.userId)
                && displayName.equals(that.displayName)
                && Objects.equals(phone, that.phone)
                && Objects.equals(avatarUrl, that.avatarUrl)
                && Objects.equals(role, that.role)
                && Objects.equals(lastReadSeq, that.lastReadSeq)
                && Objects.equals(lastDeliveredSeq, that.lastDeliveredSeq);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                userId, displayName, phone, avatarUrl, role, lastReadSeq, lastDeliveredSeq);
    }
}

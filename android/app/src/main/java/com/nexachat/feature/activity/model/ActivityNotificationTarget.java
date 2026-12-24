package com.nexachat.feature.activity.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.List;
/**
 * Social-activity notification target carried into the Activity Center. The Activity
 * Center opens the matching row through its normal admission-aware route (post detail,
 * chat, friend dialog, author profile, contacts), once the row is present in the list.
 */
public record ActivityNotificationTarget(
        @Nullable String notificationId,
        @Nullable String kind,
        @Nullable String targetId,
        @Nullable String actorId,
        @Nullable String actorName,
        long sessionEpoch) {

    @Nullable
    public static ActivityRow match(
            @NonNull ActivityNotificationTarget target,
            @NonNull List<ActivityRow> rows) {
        for (ActivityRow row : rows) {
            if (matches(target, row)) {
                return row;
            }
        }
        return null;
    }

    public static boolean matches(@NonNull ActivityNotificationTarget target, @NonNull ActivityRow row) {
        String notificationId = normalize(target.notificationId);
        if (notificationId != null && notificationId.equals(row.id())) {
            return true;
        }
        String kind = normalize(target.kind);
        if (kind != null && !kind.equals(row.kind())) {
            return false;
        }
        String targetId = normalize(target.targetId);
        String actorId = normalize(target.actorId);
        // Never open an arbitrary row when only the notification id failed to match.
        if (targetId == null && actorId == null) {
            return false;
        }
        if (targetId != null && !targetId.equals(row.targetId())) {
            return false;
        }
        return actorId == null || actorId.equals(row.actorId());
    }

    @Nullable
    private static String normalize(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

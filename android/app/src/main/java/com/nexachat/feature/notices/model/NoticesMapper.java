package com.nexachat.feature.notices.model;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import com.nexachat.feature.notices.dto.NoticeDto;
import com.nexachat.feature.notices.repository.NoticesRepository;
/** Pure mapping between the notices wire DTO and the immutable row model. */
public final class NoticesMapper {

    private NoticesMapper() {
    }

    /** Drops malformed rows (null entry or blank id) instead of rendering empty cards. */
    public static List<NoticesRepository.StaffNotice> map(@Nullable List<NoticeDto> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        List<NoticesRepository.StaffNotice> mapped = new ArrayList<>(rows.size());
        for (NoticeDto row : rows) {
            if (row == null) {
                continue;
            }
            String id = trimToNull(row.getId());
            if (id == null) {
                continue;
            }
            mapped.add(new NoticesRepository.StaffNotice(
                    id,
                    normalizeKind(row.getKind()),
                    row.getBody() == null ? "" : row.getBody().trim(),
                    trimToNull(row.getAlertId()),
                    trimToNull(row.getCreatedAt()),
                    trimToNull(row.getReadAt())));
        }
        return List.copyOf(mapped);
    }

    public static int unreadCount(@Nullable List<NoticesRepository.StaffNotice> notices) {
        if (notices == null) {
            return 0;
        }
        int count = 0;
        for (NoticesRepository.StaffNotice notice : notices) {
            if (notice != null && notice.unread()) {
                count++;
            }
        }
        return count;
    }

    /**
     * Re-applies an optimistic read after a list reload so a refresh racing an
     * in-flight acknowledgement does not flash the notice back to unread.
     */
    public static List<NoticesRepository.StaffNotice> withPendingRead(
            List<NoticesRepository.StaffNotice> notices,
            @Nullable Set<String> pendingReadIds,
            String readAtIso) {
        if (notices == null || notices.isEmpty()
                || pendingReadIds == null || pendingReadIds.isEmpty()) {
            return notices == null ? List.of() : notices;
        }
        List<NoticesRepository.StaffNotice> result = new ArrayList<>(notices.size());
        for (NoticesRepository.StaffNotice notice : notices) {
            if (notice != null && notice.unread() && pendingReadIds.contains(notice.id())) {
                result.add(notice.markedRead(readAtIso));
            } else {
                result.add(notice);
            }
        }
        return List.copyOf(result);
    }

    public static String normalizeKind(@Nullable String kind) {
        String trimmed = trimToNull(kind);
        return trimmed == null ? "" : trimmed.toUpperCase(Locale.ROOT);
    }

    @Nullable
    private static String trimToNull(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

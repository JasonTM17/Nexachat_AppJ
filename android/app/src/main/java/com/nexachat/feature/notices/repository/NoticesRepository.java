package com.nexachat.feature.notices.repository;

import androidx.annotation.Nullable;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
/** Read and acknowledge surface for moderation notices addressed to the caller. */
public interface NoticesRepository {

    /** One immutable notice row; {@code readAt == null} means it is still unread. */
    record StaffNotice(
            String id,
            String kind,
            String body,
            @Nullable String alertId,
            @Nullable String createdAt,
            @Nullable String readAt) {

        public boolean unread() {
            return readAt == null || readAt.isBlank();
        }

        public StaffNotice markedRead(@Nullable String readAtIso) {
            return new StaffNotice(id, kind, body, alertId, createdAt, readAtIso);
        }
    }

    Single<List<StaffNotice>> listNotices();

    Completable markRead(String noticeId);
}

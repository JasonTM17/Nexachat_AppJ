package com.nexachat.feature.activity.dto;

import androidx.annotation.Keep;
import androidx.annotation.Nullable;
import java.util.List;
@Keep
public final class ActivityDto {

    private ActivityDto() {
    }

    @Keep
    public static final class ActivityItem {
        @Nullable public String id;
        @Nullable public String kind;
        @Nullable public String actorId;
        @Nullable public String actorName;
        @Nullable public String actorAvatarUrl;
        @Nullable public String targetId;
        @Nullable public String secondaryId;
        @Nullable public String snippet;
        public boolean read;
        @Nullable public String createdAt;
    }

    @Keep
    public static final class ActivityPage {
        @Nullable public List<ActivityItem> items;
        @Nullable public String nextCursor;
        public long unreadCount;
    }

    @Keep
    public static final class UnreadCount {
        public long count;
    }

    @Keep
    public static final class MarkReadRequest {
        @Nullable public final List<String> ids;

        public MarkReadRequest(@Nullable List<String> ids) {
            this.ids = ids;
        }
    }
}

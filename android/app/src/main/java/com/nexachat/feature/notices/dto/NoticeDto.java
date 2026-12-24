package com.nexachat.feature.notices.dto;

import androidx.annotation.Nullable;
/** One moderation notice row returned by {@code GET /api/v1/users/me/notices}. */
public final class NoticeDto {
    @Nullable private String id;
    @Nullable private String kind;
    @Nullable private String body;
    @Nullable private String alertId;
    @Nullable private String createdAt;
    @Nullable private String readAt;

    public NoticeDto() {
    }

    public NoticeDto(
            @Nullable String id,
            @Nullable String kind,
            @Nullable String body,
            @Nullable String alertId,
            @Nullable String createdAt,
            @Nullable String readAt) {
        this.id = id;
        this.kind = kind;
        this.body = body;
        this.alertId = alertId;
        this.createdAt = createdAt;
        this.readAt = readAt;
    }

    @Nullable public String getId() {
        return id;
    }

    @Nullable public String getKind() {
        return kind;
    }

    @Nullable public String getBody() {
        return body;
    }

    @Nullable public String getAlertId() {
        return alertId;
    }

    @Nullable public String getCreatedAt() {
        return createdAt;
    }

    @Nullable public String getReadAt() {
        return readAt;
    }
}

package com.nexachat.social.event;

import com.nexachat.mail.model.AnnouncementEmailCategory;
import java.time.Instant;
import com.nexachat.social.service.SocialSettingsService;
/** Published when an admin publishes a live announcement and elects to notify users by email. */
public record AnnouncementPublishedEvent(
        long revision,
        AnnouncementEmailCategory category,
        SocialSettingsService.Announcement announcement,
        Instant publishedAt
) {

    /** Keep announcement copy out of logs and exception messages. */
    @Override
    public String toString() {
        return "AnnouncementPublishedEvent[revision=" + revision + ", category=" + category + "]";
    }
}

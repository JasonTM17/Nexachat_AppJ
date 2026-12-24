package com.nexachat.activity.service;

import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityItem;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.dto.ActivityModels.ActivityPage;
import com.nexachat.activity.dto.ActivityModels.CursorPosition;
import com.nexachat.activity.dto.ActivityModels.UnreadCount;
import com.nexachat.user.repository.UserBlockRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.repository.ActivityRepository;
@Service
public class ActivityService {

    public static final int DEFAULT_PAGE_SIZE = 30;
    public static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_SNIPPET_LENGTH = 140;
    /** Reaction emoji changes re-notify at most once per window (M-08). */
    public static final Duration REACTION_NOTIFY_COOLDOWN = Duration.ofMinutes(5);
    /** Reply edits/repeats on one note re-notify at most once per window (M-08). */
    public static final Duration NOTE_REPLY_NOTIFY_COOLDOWN = Duration.ofMinutes(5);
    /** Follow rows are deleted on unfollow, so the follow caller gates its own cooldown. */
    public static final Duration FOLLOW_NOTIFY_COOLDOWN = Duration.ofMinutes(10);

    private final ActivityRepository repository;
    private final UserBlockRepository blockRepository;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public ActivityService(ActivityRepository repository,
                           UserBlockRepository blockRepository,
                           ApplicationEventPublisher events,
                           Clock clock) {
        this.repository = repository;
        this.blockRepository = blockRepository;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public void record(UUID recipientId,
                       UUID actorId,
                       ActivityKind kind,
                       UUID targetId,
                       UUID secondaryId,
                       String rawSnippet) {
        if (recipientId == null || actorId == null || kind == null || targetId == null) {
            return;
        }
        if (recipientId.equals(actorId)) {
            return;
        }
        if (blockRepository != null && blockRepository.existsBetweenEitherDirection(recipientId, actorId)) {
            return;
        }
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        String snippet = truncateSnippet(rawSnippet);
        UUID notificationId = id;
        boolean refreshed = true;
        if (kind == ActivityKind.POST_REACTION) {
            ActivityRepository.Recorded recorded = repository.upsertReaction(
                    id, recipientId, actorId, targetId, snippet, now,
                    now.minus(REACTION_NOTIFY_COOLDOWN));
            notificationId = recorded.id();
            refreshed = recorded.refreshed();
        } else if (kind == ActivityKind.USER_FOLLOWED) {
            ActivityRepository.Recorded recorded = repository.upsertFollow(
                    id, recipientId, actorId, now, now.minus(FOLLOW_NOTIFY_COOLDOWN));
            notificationId = recorded.id();
            refreshed = recorded.refreshed();
        } else if (kind == ActivityKind.NOTE_REPLY && secondaryId != null) {
            ActivityRepository.Recorded recorded = repository.upsertNoteReply(
                    id, recipientId, actorId, targetId, secondaryId, snippet, now,
                    now.minus(NOTE_REPLY_NOTIFY_COOLDOWN));
            notificationId = recorded.id();
            refreshed = recorded.refreshed();
        } else {
            repository.insert(id, recipientId, actorId, kind, targetId, secondaryId, snippet, now);
        }
        if (refreshed && events != null) {
            events.publishEvent(new ActivityCreatedEvent(
                    notificationId, recipientId, actorId, kind, targetId));
        }
    }

    /** Drops reaction/comment activity once its post is deleted or hidden. */
    @Transactional
    public void removePostActivity(UUID postId) {
        repository.removePostActivity(postId);
    }

    /** Drops the activity row of a deleted or hidden comment. */
    @Transactional
    public void removeCommentActivity(UUID commentId) {
        repository.removeCommentActivity(commentId);
    }

    /** Drops the reaction activity when its actor removes the reaction. */
    @Transactional
    public void removeReactionActivity(UUID recipientId, UUID actorId, UUID postId) {
        repository.removeReactionActivity(recipientId, actorId, postId);
    }

    /** Drops note-reply activity for a deleted note. */
    @Transactional
    public void removeNoteReplies(UUID noteId) {
        repository.removeNoteReplies(noteId);
    }

    /** Removes note-reply rows whose note expired or was moderation-hidden. */
    @Transactional
    public void removeExpiredNoteReplies(Instant now) {
        repository.removeExpiredNoteReplies(now);
    }

    @Transactional
    public void removeFriendRequest(UUID recipientId, UUID senderId) {
        repository.removeFriendRequest(recipientId, senderId);
    }

    @Transactional
    public void removeFollow(UUID recipientId, UUID actorId) {
        repository.removeUserFollow(recipientId, actorId);
    }

    @Transactional(readOnly = true)
    public ActivityPage list(UUID recipientId, Integer limit, String cursorToken) {
        int pageSize = normalizeLimit(limit);
        CursorPosition cursor = cursorToken == null || cursorToken.isBlank()
                ? null : ActivityModels.decodeCursor(cursorToken);
        List<ActivityItem> rows = repository.listPage(recipientId, cursor, pageSize + 1);
        boolean hasMore = rows.size() > pageSize;
        List<ActivityItem> items = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore && !items.isEmpty()
                ? ActivityModels.encodeCursor(new CursorPosition(
                        items.get(items.size() - 1).createdAt(),
                        items.get(items.size() - 1).id()))
                : null;
        return new ActivityPage(items, nextCursor, repository.unreadCount(recipientId));
    }

    @Transactional(readOnly = true)
    public UnreadCount unreadCount(UUID recipientId) {
        return new UnreadCount(repository.unreadCount(recipientId));
    }

    @Transactional
    public UnreadCount markRead(UUID recipientId, List<UUID> ids) {
        Instant now = clock.instant();
        if (ids == null || ids.isEmpty()) {
            repository.markAllRead(recipientId, now);
        } else {
            repository.markReadIds(recipientId, ids, now);
        }
        return new UnreadCount(repository.unreadCount(recipientId));
    }

    private static int normalizeLimit(Integer raw) {
        if (raw == null) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.max(1, Math.min(raw, MAX_PAGE_SIZE));
    }

    private static String truncateSnippet(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().replaceAll("\\s+", " ");
        if (normalized.isEmpty()) {
            return null;
        }
        if (normalized.length() <= MAX_SNIPPET_LENGTH) {
            return normalized;
        }
        return com.nexachat.common.util.TextTruncation.truncateUtf16Safe(normalized, MAX_SNIPPET_LENGTH - 1) + "…";
    }
}

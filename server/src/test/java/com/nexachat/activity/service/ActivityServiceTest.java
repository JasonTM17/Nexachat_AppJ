package com.nexachat.activity.service;

import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityItem;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.dto.ActivityModels.ActivityPage;
import com.nexachat.user.repository.UserBlockRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.activity.repository.ActivityRepository;
public class ActivityServiceTest {

    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final UserBlockRepository blockRepository = mock(UserBlockRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC);
    private final ActivityService service = new ActivityService(repository, blockRepository, events, clock);

    @Test
    public void suppressesSelfActionsAndBlockedPairs() {
        UUID userId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();

        service.record(userId, userId, ActivityKind.POST_REACTION, targetId, null, "❤️");
        verifyNoInteractions(repository, events);

        when(blockRepository.existsBetweenEitherDirection(userId, otherId)).thenReturn(true);
        service.record(userId, otherId, ActivityKind.POST_COMMENT, targetId, UUID.randomUUID(), "hi");
        verifyNoInteractions(repository, events);
    }

    @Test
    public void insertsTruncatedSnippetAndPublishesAfterCommitEvent() {
        UUID recipient = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        String longSnippet = "a".repeat(200);

        service.record(recipient, actor, ActivityKind.NOTE_REPLY, target, null, longSnippet);

        verify(repository).insert(any(), eq(recipient), eq(actor),
                eq(ActivityKind.NOTE_REPLY), eq(target), eq(null),
                eq("a".repeat(139) + "…"), eq(clock.instant()));
        verify(events).publishEvent(any(ActivityCreatedEvent.class));
    }

    @Test
    public void listEncodesKeysetCursorWhenPageHasMoreItems() {
        UUID recipient = UUID.randomUUID();
        Instant t1 = Instant.parse("2026-12-10T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-10T09:59:00Z");
        UUID id1 = UUID.randomUUID();
        UUID id2 = UUID.randomUUID();
        when(repository.listPage(eq(recipient), eq(null), eq(2))).thenReturn(List.of(
                new ActivityItem(id1, ActivityKind.POST_REACTION, UUID.randomUUID(), "An", null,
                        UUID.randomUUID(), null, "❤️", false, t1),
                new ActivityItem(id2, ActivityKind.CONTACT_ADDED, UUID.randomUUID(), "Bình", null,
                        UUID.randomUUID(), null, null, true, t2)));
        when(repository.unreadCount(recipient)).thenReturn(1L);

        ActivityPage page = service.list(recipient, 1, null);

        assertThat(page.items()).hasSize(1);
        assertThat(page.unreadCount()).isEqualTo(1L);
        assertThat(page.nextCursor()).isNotBlank();
    }

    @Test
    public void recordTruncatesSnippetWithoutSplittingTrailingSurrogatePair() {
        UUID recipient = UUID.randomUUID();
        UUID actor = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        String emojiBoundary = "a".repeat(138) + "\uD83D\uDE00" + "trailing";

        service.record(recipient, actor, ActivityKind.NOTE_REPLY, target, null, emojiBoundary);

        verify(repository).insert(any(), eq(recipient), eq(actor),
                eq(ActivityKind.NOTE_REPLY), eq(target), eq(null),
                eq("a".repeat(138) + "…"), eq(clock.instant()));
    }
}

package com.nexachat.feature.activity.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import org.junit.Test;
import com.nexachat.feature.activity.adapter.ActivityAdapter;
import com.nexachat.feature.activity.dto.ActivityDto;
import com.nexachat.feature.activity.repository.ActivityRepository;
public final class ActivityRowTest {
    @Test
    public void markingReadRebindsTheSameRowWithoutMutatingThePreviousList() {
        ActivityRow unread = ActivityRepository.map(invitation());
        ActivityRow read = unread.asRead();
        assertFalse(unread.read());
        assertTrue(read.read());
        assertTrue(ActivityAdapter.DIFF.areItemsTheSame(unread, read));
        assertFalse(ActivityAdapter.DIFF.areContentsTheSame(unread, read));
        unread = unread.asRead();
        assertTrue(ActivityAdapter.DIFF.areContentsTheSame(unread, read));
    }

    @Test
    public void updatedSenderAndNavigationTargetRequireNewBindings() {
        ActivityRow old = ActivityRepository.map(invitation());
        ActivityDto.ActivityItem next = invitation();
        next.actorName = "An";
        assertFalse(ActivityAdapter.DIFF.areContentsTheSame(old, ActivityRepository.map(next)));
        next.actorName = old.actorName();
        next.targetId = "second";
        assertFalse(ActivityAdapter.DIFF.areContentsTheSame(old, ActivityRepository.map(next)));
    }

    @Test
    public void adapterMapsUserFollowedToDedicatedCopy() {
        assertEquals(R.string.activity_user_followed, ActivityAdapter.bodyStringRes("USER_FOLLOWED", false));
        assertEquals(R.string.activity_friend_accepted, ActivityAdapter.bodyStringRes("FRIEND_ACCEPTED", false));
    }

    private static ActivityDto.ActivityItem invitation() {
        ActivityDto.ActivityItem item = new ActivityDto.ActivityItem();
        item.id = "invite";
        item.kind = "FRIEND_REQUEST";
        item.actorId = "sender";
        item.actorName = "Minh";
        item.actorAvatarUrl = "avatar";
        item.createdAt = "2026-12-16T07:00:00Z";
        item.targetId = "first";
        return item;
    }
}

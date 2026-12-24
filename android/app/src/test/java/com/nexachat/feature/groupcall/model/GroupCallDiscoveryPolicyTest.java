package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
public final class GroupCallDiscoveryPolicyTest {
    @Test
    public void pollsOnlyWhileResumedInAGroupWithConversationId() {
        assertTrue(GroupCallDiscoveryPolicy.shouldPoll(true, true, true));
        assertFalse(GroupCallDiscoveryPolicy.shouldPoll(false, true, true));
        assertFalse(GroupCallDiscoveryPolicy.shouldPoll(true, false, true));
        assertFalse(GroupCallDiscoveryPolicy.shouldPoll(true, true, false));
        assertEquals(3000L, GroupCallDiscoveryPolicy.pollIntervalMs());
    }

    @Test
    public void stompConnectedReconcilesEveryThirtySecondsOtherwiseThreeSecondFallback() {
        assertEquals(30_000L, GroupCallDiscoveryPolicy.RECONCILE_INTERVAL_MS);
        assertEquals(3000L, GroupCallDiscoveryPolicy.POLL_INTERVAL_MS);
        assertEquals(30_000L, GroupCallDiscoveryPolicy.pollIntervalMs(true));
        assertEquals(3000L, GroupCallDiscoveryPolicy.pollIntervalMs(false));
    }

    @Test
    public void bannerRequiresGroupChatAndActiveRoomWithParticipants() {
        GroupCallActiveDto active = new GroupCallActiveDto(true, 2, true);
        assertTrue(GroupCallDiscoveryPolicy.shouldShowBanner(true, active));
        assertFalse(GroupCallDiscoveryPolicy.shouldShowBanner(false, active));
        assertFalse(GroupCallDiscoveryPolicy.shouldShowBanner(true, null));
        assertFalse(GroupCallDiscoveryPolicy.shouldShowBanner(true, GroupCallActiveDto.inactive()));
        assertFalse(GroupCallDiscoveryPolicy.shouldShowBanner(
                true, new GroupCallActiveDto(true, 0, true)));
        assertFalse(GroupCallDiscoveryPolicy.shouldShowBanner(
                true, new GroupCallActiveDto(false, 2, false)));
    }

    @Test
    public void bannerTextUpdatesOnlyWhenRenderedTextChanges() {
        assertTrue(GroupCallDiscoveryPolicy.shouldUpdateBannerText(null, "Group call · 2"));
        assertFalse(GroupCallDiscoveryPolicy.shouldUpdateBannerText(
                "Group call · 2", "Group call · 2"));
        assertTrue(GroupCallDiscoveryPolicy.shouldUpdateBannerText(
                "Group call · 2", "Group call · 3"));
        assertFalse(GroupCallDiscoveryPolicy.shouldUpdateBannerText("Group call · 2", null));
    }
}

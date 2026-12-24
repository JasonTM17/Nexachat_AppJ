package com.nexachat.notification.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class SocialActivityAlertPolicyTest {

    @Test
    public void friendKindsUseDedicatedHighPriorityChannel() {
        assertEquals(SocialActivityAlertPolicy.CHANNEL_FRIEND_REQUESTS,
                SocialActivityAlertPolicy.channelIdFor("FRIEND_REQUEST"));
        assertEquals(SocialActivityAlertPolicy.CHANNEL_FRIEND_REQUESTS,
                SocialActivityAlertPolicy.channelIdFor("FRIEND_ACCEPTED"));
        assertEquals("friend_requests",
                SocialActivityAlertPolicy.channelIdFor("FRIEND_REQUEST"));
    }

    @Test
    public void otherKindsKeepSocialActivityChannelAndVisibleSuppression() {
        for (String kind : new String[]{
                "POST_REACTION", "POST_COMMENT", "NOTE_REPLY", "USER_FOLLOWED", null}) {
            assertEquals(SocialActivityAlertPolicy.CHANNEL_SOCIAL_ACTIVITY,
                    SocialActivityAlertPolicy.channelIdFor(kind));
            assertTrue(SocialActivityAlertPolicy.suppressWhileVisible(kind));
        }
    }

    @Test
    public void friendKindsAreNeverSuppressedWhileVisible() {
        assertTrue(SocialActivityAlertPolicy.isFriendRequestKind("FRIEND_REQUEST"));
        assertTrue(SocialActivityAlertPolicy.isFriendRequestKind("FRIEND_ACCEPTED"));
        assertFalse(SocialActivityAlertPolicy.suppressWhileVisible("FRIEND_REQUEST"));
        assertFalse(SocialActivityAlertPolicy.suppressWhileVisible("FRIEND_ACCEPTED"));
    }

    @Test
    public void friendRequestPostsEvenWhenAppVisible() {
        assertTrue(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "FRIEND_REQUEST", true, true, true));
        assertTrue(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "FRIEND_ACCEPTED", false, true, true));
    }

    @Test
    public void otherSocialActivityStaysQuietInForegroundButPostsInBackground() {
        assertFalse(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "USER_FOLLOWED", true, true, true));
        assertTrue(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "USER_FOLLOWED", false, true, true));
    }

    @Test
    public void notificationsDisabledOrPermissionMissingNeverPosts() {
        assertFalse(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "FRIEND_REQUEST", true, false, true));
        assertFalse(SocialActivityAlertPolicy.shouldPostSystemNotification(
                "FRIEND_REQUEST", false, true, false));
    }
}

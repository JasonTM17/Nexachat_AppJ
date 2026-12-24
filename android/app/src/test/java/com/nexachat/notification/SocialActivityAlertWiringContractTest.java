package com.nexachat.notification;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Source-level wiring guards for foreground friend-request alerts and FCM routing. */
public final class SocialActivityAlertWiringContractTest {

    @Test
    public void notificationsUseFriendRequestChannelAndLedgerDedupe() throws Exception {
        String source = read("com/nexachat/notification/service/SocialActivityNotifications.java");
        assertTrue(source.contains("IMPORTANCE_HIGH"));
        assertTrue(source.contains("R.string.friend_request_notification_channel"));
        assertTrue(source.contains("SocialActivityAlertPolicy.shouldPostSystemNotification"));
        assertTrue(source.contains("SocialActivityAlertPolicy.channelIdFor(kind)"));
        assertTrue(source.contains("alertLedger.tryClaim("));
        assertTrue(source.contains("alertLedger.release("));
        assertTrue(source.contains("FRIEND_REQUEST_CHANNEL_ID.equals(channelId)"));
    }

    @Test
    public void fcmKeepsFriendPushesWhenAppVisible() throws Exception {
        String source = read("com/nexachat/notification/service/FcmMessageProcessor.java");
        assertTrue(source.contains("SocialActivityAlertPolicy.isFriendRequestKind(kind)"));
        assertTrue(source.contains("if (!friendAlert && appVisibility.isVisible())"));
        assertTrue(source.contains("if (friendAlert || !appVisibility.isVisible())"));
    }

    @Test
    public void hostShowsAndClearsInAppFriendRequestAlertAcrossAllScreens() throws Exception {
        String host = read("com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue(host.contains("new SocialActivityAlertController("));
        assertTrue(host.contains("socialActivityEvents.events()"));
        assertTrue(host.contains("tokenRefresher::sessionEpoch"));
        assertTrue(host.contains("tokenRefresher::isSessionCurrent"));
        assertTrue(host.contains("showSocialActivityAlert(activity, sessionEpoch)"));
        assertTrue(host.contains("R.string.social_activity_alert_view_request"));
        assertTrue(host.contains("R.string.social_activity_alert_view_friends"));
        assertTrue(host.contains("R.string.activity_friend_request"));
        assertTrue(host.contains("R.string.activity_friend_accepted"));
        assertTrue(host.contains("openActivityCenterFromInAppAlert"));
        assertTrue(host.contains("dismissSocialActivityAlert()"));
        assertTrue("alert subscription starts with the visible host",
                host.contains("socialActivityAlertController.start();"));
        assertTrue("alert subscription stops when the host leaves foreground",
                host.contains("socialActivityAlertController.stop();"));
        assertTrue("session end clears pending alerts",
                host.contains("pendingSocialActivity = null;\n        dismissSocialActivityAlert();"));
    }

    @Test
    public void realtimeSubscribesActivityQueueAndDecodesEvent() throws Exception {
        String session = read("com/nexachat/core/network/stomp/RealtimeSession.java");
        assertTrue(session.contains("USER_ACTIVITY_DESTINATION = \"/user/queue/activity\""));
        assertTrue(session.contains("stompClient.subscribe(USER_ACTIVITY_DESTINATION);"));
        assertTrue(session.contains("EVENT_ACTIVITY_CREATED = \"ACTIVITY_CREATED\""));
        assertTrue(session.contains("new ChatEvent.ActivityCreated("));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}

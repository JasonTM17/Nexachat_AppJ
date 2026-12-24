package com.nexachat.notification;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Regression contract for audit B-08: social activity taps open the matching target. */
public final class SocialActivityDeepLinkContractTest {

    @Test
    public void fcmForwardsTargetIdsAndSessionEpochToNotification() throws Exception {
        String source = read("src/main/java/com/nexachat/notification/service/FcmMessageProcessor.java");
        assertTrue(source.contains("String targetId = data.get(\"targetId\");"));
        assertTrue(source.contains("String actorId = data.get(\"actorId\");"));
        assertTrue(source.contains(
                "socialActivityNotifications.show(notificationId, kind, actorName,\n"
                        + "                                    targetId, actorId, credential.sessionEpoch);"));
    }

    @Test
    public void pendingIntentCarriesTargetExtrasAndStaysImmutable() throws Exception {
        String source = read(
                "src/main/java/com/nexachat/notification/service/SocialActivityNotifications.java");
        assertTrue(source.contains("NexaHostActivity.EXTRA_OPEN_ACTIVITY_CENTER"));
        assertTrue(source.contains("NexaHostActivity.EXTRA_ACTIVITY_NOTIFICATION_ID"));
        assertTrue(source.contains("NexaHostActivity.EXTRA_ACTIVITY_KIND"));
        assertTrue(source.contains("NexaHostActivity.EXTRA_ACTIVITY_TARGET_ID, bound(targetId)"));
        assertTrue(source.contains("NexaHostActivity.EXTRA_ACTIVITY_ACTOR_ID, bound(actorId)"));
        assertTrue(source.contains("NexaHostActivity.EXTRA_ACTIVITY_SESSION_EPOCH, sessionEpoch"));
        assertTrue(source.contains("PendingIntent.FLAG_IMMUTABLE"));
        assertTrue("activity notification must trampoline through the non-exported activity",
                source.contains("new Intent(localized, NotificationOpenActivity.class)"));
        assertFalse("exported MainActivity must not receive activity target extras from the OS",
                source.contains("new Intent(localized, MainActivity.class)"));
    }

    @Test
    public void notificationTrampolineMintsActivityHandoffNonce() throws Exception {
        String open = read("src/main/java/com/nexachat/notification/ui/NotificationOpenActivity.java");
        assertTrue(open.contains("NexaHostActivity.EXTRA_OPEN_ACTIVITY_CENTER"));
        assertTrue(open.contains("InternalLaunchHandoff.prepareActivity(target)"));
        assertTrue(open.contains("InternalLaunchHandoff.EXTRA_NONCE"));
    }

    @Test
    public void hostChecksSessionAndRoutesToActivityCenterWithTargetArgs() throws Exception {
        String host = read("src/main/java/com/nexachat/core/ui/activity/NexaHostActivity.java");
        assertTrue(host.contains("EXTRA_OPEN_ACTIVITY_CENTER"));
        assertTrue("activity center extras must require the one-shot in-app handoff nonce",
                host.contains("InternalLaunchHandoff.takeActivity(nonce)"));
        assertFalse("activity center target extras from external intents must not be read directly",
                host.contains("intent.getBooleanExtra(EXTRA_OPEN_ACTIVITY_CENTER")
                        || host.contains("intent.getStringExtra(EXTRA_ACTIVITY_KIND)")
                        || host.contains("intent.getLongExtra(EXTRA_ACTIVITY_SESSION_EPOCH"));
        assertTrue(host.contains("tokenRefresher.isSessionCurrent(social.sessionEpoch())"));
        assertTrue("activity center relaunches replace any existing Activity Center entry",
                host.contains("nav.navigate(R.id.activityFragment, args, relaunchOptions(R.id.activityFragment))"));
        assertTrue("singleTop + inclusive popUpTo are applied through the shared policy",
                host.contains("setLaunchSingleTop(NotificationNavigationPolicy.singleTop(destinationId))")
                        && host.contains("NotificationNavigationPolicy.popUpToInclusive(destinationId)")
                        && host.contains("builder.setPopUpTo(popUpTo, true)"));
        assertTrue("short clips relaunch without stacking duplicate Shorts entries",
                host.contains("nav.navigate(R.id.shortVideoFragment, args, relaunchOptions(R.id.shortVideoFragment))"));
        assertTrue("pending social activity must dispatch after leaving splash",
                host.contains("pendingOpenConversationId != null || pendingOpenClipPostId != null\n"
                        + "                            || pendingSocialActivity != null"));
        assertTrue(host.contains("ActivityFragment.ARG_NOTIFICATION_ID"));
        assertTrue(host.contains("ActivityFragment.ARG_TARGET_ID"));
        assertTrue(host.contains("ActivityFragment.ARG_ACTOR_ID"));
    }

    @Test
    public void activityCenterOpensMatchingRowOnceWithExistingAdmissionRoute() throws Exception {
        String fragment = read(
                "src/main/java/com/nexachat/feature/activity/ui/ActivityFragment.java");
        assertTrue(fragment.contains("ActivityNotificationTarget.match(pendingTarget, rows)"));
        assertTrue(fragment.contains("openTarget(match);"));
        assertTrue("a target beyond the first page starts bounded auto-paging",
                fragment.contains("model.seekTarget(pendingTarget);"));
        assertTrue("opening once survives recreation",
                fragment.contains("STATE_PENDING_TARGET_RESOLVED")
                        && fragment.contains("pendingTargetResolved = true;"));
        assertTrue("existing route must stay admission-aware",
                fragment.contains("model.markRead(item);")
                        && fragment.contains("nav.navigate(R.id.postDetailFragment, args)")
                        && fragment.contains("nav.navigate(R.id.chatFragment, args)"));
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android/app").resolve(source);
        }
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}

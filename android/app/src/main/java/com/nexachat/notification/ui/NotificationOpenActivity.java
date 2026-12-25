package com.nexachat.notification.ui;

import android.content.Intent;
import android.os.Bundle;
import androidx.activity.ComponentActivity;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.ui.support.InternalLaunchHandoff;
import com.nexachat.core.ui.activity.NexaHostActivity;
import com.nexachat.MainActivity;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationWorkRequest;
/** Revalidates account, session and conversation membership before following a notification link. */
@AndroidEntryPoint
public final class NotificationOpenActivity extends ComponentActivity {
    /** Bound the online refresh so a cold or offline server never leaves a tapped notification dead. */
    private static final long SYNC_TIMEOUT_SECONDS = 2L;
    @Inject public NotificationAdmission admission;
    @Nullable private Disposable validation;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent launch = getIntent();
        if (launch != null
                && launch.getBooleanExtra(NexaHostActivity.EXTRA_OPEN_ACTIVITY_CENTER, false)) {
            openActivityCenter(launch);
            finish();
            return;
        }
        if (launch != null
                && launch.getBooleanExtra(
                        com.nexachat.feature.groupcall.service.GroupCallNotifications.EXTRA_JOIN_GROUP_CALL,
                        false)) {
            handleJoinGroupCall(launch);
            return;
        }
        NotificationWorkRequest request = NotificationWorkRequest.fromIntent(launch);
        if (request == null) {
            finish();
            return;
        }
        validation = revalidate(request.getRecipientId(), request.getSessionEpoch(),
                        request.getConversationId())
                .map(allowed -> allowed
                        ? admitConversation(request.getRecipientId(), request.getSessionEpoch(),
                                request.getConversationId())
                        : AdmittedConversation.DENIED)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(admitted -> {
                    if (isFinishing() || isDestroyed()) return;
                    // The Activity launch runs on the main thread, after runIfCurrent has
                    // released the session lock and Room transaction.
                    if (admitted.admitted()) {
                        open(request, admitted.group());
                    } else if (NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
                        openMainOnStaleShortcut();
                    }
                    finish();
                }, ignored -> {
                    if (NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
                        openMainOnStaleShortcut();
                    }
                    finish();
                });
    }

    /**
     * Snapshots membership under the same session lock and Room transaction fence,
     * copying only the conversation type so no Activity launch runs inside those locks.
     */
    private AdmittedConversation admitConversation(
            @NonNull String recipientId, long sessionEpoch, @NonNull String conversationId) {
        String[] type = new String[1];
        boolean admitted = admission.runIfCurrent(recipientId, sessionEpoch, conversationId,
                conversation -> type[0] = conversation.getType());
        return admitted
                ? new AdmittedConversation(true, "GROUP".equalsIgnoreCase(type[0]))
                : AdmittedConversation.DENIED;
    }

    private record AdmittedConversation(boolean admitted, boolean group) {
        private static final AdmittedConversation DENIED = new AdmittedConversation(false, false);
    }

    /**
     * A stale launcher shortcut (logged out, rotated session, lost membership)
     * still lands the user in the app; notification links stay silent.
     */
    private void openMainOnStaleShortcut() {
        startActivity(mainIntent());
    }

    private Intent mainIntent() {
        return new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override
    protected void onDestroy() {
        if (validation != null) validation.dispose();
        super.onDestroy();
    }

    private void open(NotificationWorkRequest request, boolean isGroup) {
        var target = new InternalLaunchHandoff.NotificationTarget(request.getConversationId(),
                request.getSessionEpoch(), NotificationWorkRequest.TYPE_REMINDER.equals(request.getType()), isGroup);
        startActivity(mainIntent().putExtra(InternalLaunchHandoff.EXTRA_NONCE,
                InternalLaunchHandoff.prepareNotification(target)));
    }

    private void handleJoinGroupCall(@NonNull Intent launch) {
        String conversationId = bound(launch,
                com.nexachat.feature.groupcall.service.GroupCallNotifications.EXTRA_GROUP_CALL_CONVERSATION_ID);
        String recipientId = bound(launch,
                com.nexachat.feature.groupcall.service.GroupCallNotifications.EXTRA_GROUP_CALL_RECIPIENT_ID);
        boolean video = launch.getBooleanExtra(
                com.nexachat.feature.groupcall.service.GroupCallNotifications.EXTRA_GROUP_CALL_VIDEO, false);
        long sessionEpoch = launch.getLongExtra(
                com.nexachat.feature.groupcall.service.GroupCallNotifications.EXTRA_GROUP_CALL_SESSION_EPOCH, -1L);
        if (conversationId == null || recipientId == null || sessionEpoch < 0L) {
            finish();
            return;
        }
        validation = revalidate(recipientId, sessionEpoch, conversationId)
                .map(allowed -> allowed
                        ? admitConversation(recipientId, sessionEpoch, conversationId)
                        : AdmittedConversation.DENIED)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(admitted -> {
                    if (admitted.admitted() && admitted.group()
                            && !isFinishing() && !isDestroyed()) {
                        com.nexachat.feature.groupcall.service.GroupCallNotifications
                                .cancelIncoming(this, conversationId);
                        com.nexachat.feature.groupcall.ui.GroupCallActivity.start(
                                this, conversationId, video);
                    }
                    finish();
                }, ignored -> finish());
    }

    /**
     * Attempts an authoritative refresh first, then falls back to the cached
     * account/epoch/membership check when offline or the server is still cold.
     */
    private Single<Boolean> revalidate(String recipientId, long sessionEpoch, String conversationId) {
        return admission.syncAndCheck(recipientId, sessionEpoch, conversationId)
                .timeout(SYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .onErrorResumeNext(error -> admission.isCurrent(
                        recipientId, sessionEpoch, conversationId));
    }

    private void openActivityCenter(@NonNull Intent launch) {
        var target = new InternalLaunchHandoff.ActivityTarget(
                bound(launch, NexaHostActivity.EXTRA_ACTIVITY_NOTIFICATION_ID),
                bound(launch, NexaHostActivity.EXTRA_ACTIVITY_KIND),
                bound(launch, NexaHostActivity.EXTRA_ACTIVITY_TARGET_ID),
                bound(launch, NexaHostActivity.EXTRA_ACTIVITY_ACTOR_ID),
                bound(launch, NexaHostActivity.EXTRA_ACTIVITY_ACTOR_NAME),
                launch.getLongExtra(NexaHostActivity.EXTRA_ACTIVITY_SESSION_EPOCH, -1L));
        startActivity(mainIntent().putExtra(InternalLaunchHandoff.EXTRA_NONCE,
                InternalLaunchHandoff.prepareActivity(target)));
    }

    @Nullable
    private static String bound(@NonNull Intent launch, @NonNull String key) {
        String value = launch.getStringExtra(key);
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.isEmpty()) return null;
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }
}

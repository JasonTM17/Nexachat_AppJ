package com.nexachat.notification.receiver;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.RemoteInput;
import com.nexachat.data.repository.MessageRepository;
import dagger.hilt.EntryPoint;
import dagger.hilt.InstallIn;
import dagger.hilt.android.EntryPointAccessors;
import dagger.hilt.components.SingletonComponent;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.service.MessageNotifications;
/**
 * Handles inline notification replies from {@link RemoteInput}, revalidating account and
 * conversation membership before persisting the outgoing message to the durable outbox.
 */
public final class QuickReplyReceiver extends BroadcastReceiver {

    public static final String ACTION_QUICK_REPLY = "com.nexachat.action.QUICK_REPLY";
    public static final String KEY_TEXT_REPLY = "key_quick_reply";
    public static final int MAX_REPLY_LENGTH = 4000;
    static final long ADMISSION_TIMEOUT_SECONDS = 2L;
    static final long REPLY_TIMEOUT_SECONDS = 5L;

    @EntryPoint
    @InstallIn(SingletonComponent.class)
    public interface QuickReplyEntryPoint {
        NotificationAdmission notificationAdmission();
        MessageRepository messageRepository();
        MessageNotifications messageNotifications();
    }

    @Override
    public void onReceive(@NonNull Context context, @Nullable Intent intent) {
        if (intent == null || !ACTION_QUICK_REPLY.equals(intent.getAction())) {
            return;
        }
        NotificationWorkRequest request = NotificationWorkRequest.fromIntent(intent);
        String replyText = extractReplyText(intent == null ? null : RemoteInput.getResultsFromIntent(intent));
        if (request == null || replyText == null) {
            return;
        }
        Context appContext = context.getApplicationContext();
        PendingResult pendingResult = goAsync();
        Schedulers.io().scheduleDirect(() -> {
            try {
                QuickReplyEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                        appContext, QuickReplyEntryPoint.class);
                if (!awaitAdmission(
                        entryPoint.notificationAdmission().isCurrent(
                                request.getRecipientId(),
                                request.getSessionEpoch(),
                                request.getConversationId()),
                        ADMISSION_TIMEOUT_SECONDS)) {
                    // Session/membership is no longer current: clear any inline
                    // reply spinner instead of leaving the notification stuck.
                    entryPoint.messageNotifications().refreshAfterQuickReplyFailure(request);
                    return;
                }
                Single<Boolean> send = entryPoint.messageRepository()
                        .sendNotificationReply(request.getConversationId(), replyText);
                if (awaitReply(send, REPLY_TIMEOUT_SECONDS)) {
                    entryPoint.messageNotifications().updateAfterQuickReply(request, replyText);
                } else {
                    entryPoint.messageNotifications().refreshAfterQuickReplyFailure(request);
                }
            } catch (RuntimeException ignored) {
                // Broadcast receivers must not crash system notification dispatch on teardown.
            } finally {
                pendingResult.finish();
            }
        });
    }

    /** Bounds admission checks so a stalled store lookup cannot exceed the broadcast window. */
    static boolean awaitAdmission(Single<Boolean> admission, long timeoutSeconds) {
        Boolean allowed = admission
                .timeout(Math.max(0L, timeoutSeconds), TimeUnit.SECONDS)
                .onErrorReturnItem(false)
                .blockingGet();
        return Boolean.TRUE.equals(allowed);
    }

    /** A timeout or terminal rejection leaves the reply unsent; never append it as sent. */
    static boolean awaitReply(Single<Boolean> send, long timeoutSeconds) {
        AtomicReference<Boolean> outcome = new AtomicReference<>();
        CountDownLatch finished = new CountDownLatch(1);
        Disposable disposable = send.subscribe(
                accepted -> {
                    outcome.set(Boolean.TRUE.equals(accepted));
                    finished.countDown();
                },
                failure -> finished.countDown());
        try {
            return finished.await(Math.max(0L, timeoutSeconds), TimeUnit.SECONDS)
                    && Boolean.TRUE.equals(outcome.get());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } finally {
            disposable.dispose();
        }
    }

    /** Extracts and trims inline notification reply text, returning null if empty or invalid. */
    @VisibleForTesting
    @Nullable
    public static String extractReplyText(@Nullable Bundle remoteInputBundle) {
        if (remoteInputBundle == null) {
            return null;
        }
        CharSequence raw = remoteInputBundle.getCharSequence(KEY_TEXT_REPLY);
        if (raw == null) {
            return null;
        }
        String trimmed = raw.toString().trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > MAX_REPLY_LENGTH
                ? trimmed.substring(0, MAX_REPLY_LENGTH)
                : trimmed;
    }
}

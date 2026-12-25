package com.nexachat.notification.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.support.TimeAndJwt;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.FirebaseTokenProvider;
import com.nexachat.notification.policy.NotificationWorkRequest;

/**
 * Best-effort local notification supplement for builds/devices where FCM is
 * unavailable (no Firebase config or no Google Play Services) while the app
 * process is alive and its STOMP socket is connected. Every event is handed to
 * the same durable deferred worker as an FCM push, so the occurrence ledger and
 * per-conversation sequence watermark deduplicate both paths and apply the
 * same foreground-chat suppression, mute, and membership rules.
 */
@Singleton
public final class LocalMessageNotificationBridge {
    private final RealtimeSession session;
    private final TokenStore tokenStore;
    private final NotificationWorkScheduler scheduler;
    private final FirebaseTokenProvider firebaseTokenProvider;
    private final Moshi moshi;
    private final AtomicBoolean started = new AtomicBoolean();
    @Nullable private Disposable subscription;

    @Inject
    public LocalMessageNotificationBridge(
            @NonNull RealtimeSession session,
            @NonNull TokenStore tokenStore,
            @NonNull NotificationWorkScheduler scheduler,
            @NonNull FirebaseTokenProvider firebaseTokenProvider,
            @NonNull Moshi moshi) {
        this.session = Objects.requireNonNull(session, "session");
        this.tokenStore = Objects.requireNonNull(tokenStore, "tokenStore");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.firebaseTokenProvider = Objects.requireNonNull(
                firebaseTokenProvider, "firebaseTokenProvider");
        this.moshi = Objects.requireNonNull(moshi, "moshi");
    }

    /**
     * Starts observing realtime events only when the FCM lane cannot work on
     * this device/build. Healthy FCM installs keep their existing path without
     * extra WorkManager enqueues per incoming message.
     */
    public boolean start() {
        boolean firebaseConfigured;
        boolean playServicesAvailable;
        try {
            firebaseConfigured = firebaseTokenProvider.isConfigured();
            playServicesAvailable = firebaseTokenProvider.isPlayServicesAvailable();
        } catch (RuntimeException unavailable) {
            firebaseConfigured = false;
            playServicesAvailable = false;
        }
        if (!shouldUseLocalFallback(firebaseConfigured, playServicesAvailable)) {
            return false;
        }
        if (!started.compareAndSet(false, true)) {
            return true;
        }
        return subscribe(session.getEvents());
    }

    @VisibleForTesting
    boolean subscribe(Flowable<ChatEvent> events) {
        subscription = events
                .filter(event -> event instanceof ChatEvent.MessageCreated)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        event -> onMessageCreated((ChatEvent.MessageCreated) event),
                        ignored -> { });
        return true;
    }

    public void stop() {
        Disposable current = subscription;
        subscription = null;
        started.set(false);
        if (current != null) current.dispose();
    }

    @VisibleForTesting
    static boolean shouldUseLocalFallback(
            boolean firebaseConfigured, boolean playServicesAvailable) {
        return !firebaseConfigured || !playServicesAvailable;
    }

    @VisibleForTesting
    void onMessageCreated(@Nullable ChatEvent.MessageCreated event) {
        if (event == null || event.message() == null) return;
        try {
            MessageDto message = event.message();
            String conversationId = event.conversationId() != null
                    ? event.conversationId() : message.getConversationId();
            String messageId = message.getId();
            Long sequence = message.getSeq();
            long seq = sequence == null ? 0L : sequence;
            if (conversationId == null || conversationId.isBlank()
                    || messageId == null || messageId.isBlank() || seq <= 0L) {
                return;
            }
            if ("SYSTEM".equalsIgnoreCase(message.getType())
                    && message.getContent() != null
                    && message.getContent().startsWith("CALL|")) {
                // Call lifecycle notifications have their own dedicated alerts;
                // the ordinary message alert must not double-notify the summary row.
                return;
            }
            SessionSnapshot snapshot = tokenStore.readSessionSnapshot().blockingGet();
            if (snapshot == null || !snapshot.admitsRefresh()) return;
            Tokens tokens = tokenStore.readTokensForSession(snapshot.getEpoch()).blockingGet();
            if (tokens == null) return;
            String recipientId = TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi);
            if (recipientId == null || recipientId.isBlank()) return;
            if (recipientId.equals(message.getSenderId())) return;
            scheduler.enqueue(NotificationWorkRequest.deferredMessage(
                    recipientId, conversationId, messageId, seq));
        } catch (RuntimeException unavailable) {
            // Best-effort supplement: FCM (when available) remains authoritative;
            // a local storage/WorkManager failure must never break STOMP delivery.
        }
    }
}

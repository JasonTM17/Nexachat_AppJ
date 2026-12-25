package com.nexachat.notification.service;

import androidx.annotation.NonNull;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.sync.SyncEngine;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationOccurrenceLedger;
import com.nexachat.notification.policy.NotificationWorkRequest;
/**
 * Fetches the pointed event, rechecks access and publishes only a generic
 * notification. Alert suppression is scoped to the conversation the user is
 * actively viewing; other visible screens still receive heads-up alerts.
 */
@Singleton
public final class NotificationWorkExecutor {
    public enum Outcome { SUCCESS, RETRY, FAILURE }

    private final NotificationAdmission admission;
    private final SyncEngine syncEngine;
    private final MessageDao messageDao;
    private final ForegroundConversationTracker foreground;
    private final NotificationOccurrenceLedger occurrenceLedger;
    private final MessageNotifications messageNotifications;
    private final ReminderNotifications reminderNotifications;

    @Inject
    public NotificationWorkExecutor(
            @NonNull NotificationAdmission admission,
            @NonNull SyncEngine syncEngine,
            @NonNull MessageDao messageDao,
            @NonNull ForegroundConversationTracker foreground,
            @NonNull NotificationOccurrenceLedger occurrenceLedger,
            @NonNull MessageNotifications messageNotifications,
            @NonNull ReminderNotifications reminderNotifications) {
        this.admission = admission;
        this.syncEngine = syncEngine;
        this.messageDao = messageDao;
        this.foreground = foreground;
        this.occurrenceLedger = occurrenceLedger;
        this.messageNotifications = messageNotifications;
        this.reminderNotifications = reminderNotifications;
    }

    @NonNull
    public Single<Outcome> execute(@NonNull NotificationWorkRequest request) {
        if (!request.isValid()) return Single.just(Outcome.FAILURE);
        if (NotificationWorkRequest.TYPE_SHORTCUT.equals(request.getType())) {
            // Shortcut payloads only travel inside launcher intents; they must
            // never reach the notification pipeline.
            return Single.just(Outcome.SUCCESS);
        }
        if (NotificationWorkRequest.TYPE_STREAK_REMINDER.equals(request.getType())) {
            // Streak reminders are posted directly by the push handler; they
            // carry no fetchable event and must never reach the reminder path.
            return Single.just(Outcome.SUCCESS);
        }
        if (foreground.isForegroundConversation(request.getConversationId())) {
            return Single.just(Outcome.SUCCESS);
        }
        // A push that already posted inline (or an older pointer superseded by
        // a newer delivered message) must finish the durable worker without a
        // redundant sync, hydration, or payload fetch.
        if (occurrenceLedger.isDelivered(request.occurrenceKey())
                || ((NotificationWorkRequest.TYPE_MESSAGE.equals(request.getType())
                        || NotificationWorkRequest.TYPE_DEFERRED_MESSAGE.equals(request.getType()))
                        && occurrenceLedger.isMessageDelivered(
                                request.getRecipientId(), request.getConversationId(),
                                request.getSequence()))) {
            return Single.just(Outcome.SUCCESS);
        }
        if (NotificationWorkRequest.TYPE_DEFERRED_MESSAGE.equals(request.getType())) {
            // The FCM wake captured the payload while token/session admission was
            // unavailable. Resolve the current audience now; an empty session is
            // retried with WorkManager backoff until the worker attempt cap.
            return admission.admitAudience(request.getRecipientId())
                    .flatMap(session -> {
                        if (foreground.isForegroundConversation(request.getConversationId())) {
                            return Maybe.just(Outcome.SUCCESS);
                        }
                        NotificationWorkRequest resolved = NotificationWorkRequest.message(
                                request.getRecipientId(), session.sessionEpoch(),
                                request.getConversationId(), request.getMessageId(),
                                request.getSequence());
                        return execute(resolved).toMaybe();
                    })
                    .switchIfEmpty(Single.just(Outcome.RETRY))
                    .onErrorReturn(ignored -> Outcome.RETRY);
        }

        // A background push may be picked up after the user enters another screen.
        // Still perform the queued sync, then alert unless this exact conversation
        // is open (the foreground tracker is rechecked before publishing).
        return admission.ensureCurrent(request.getRecipientId(), request.getSessionEpoch(),
                        request.getConversationId())
                .subscribeOn(Schedulers.io())
                .flatMap(current -> {
                    if (!current) return Single.just(Outcome.SUCCESS);
                    return syncEngine.sync()
                            .andThen(admission.isCurrent(request.getRecipientId(),
                                    request.getSessionEpoch(), request.getConversationId()))
                            .flatMap(stillCurrent -> {
                                if (!stillCurrent) return Single.just(Outcome.SUCCESS);
                                return hasFetchedEvent(request).flatMap(found -> found
                                        ? publish(request)
                                        : Single.just(Outcome.SUCCESS));
                            });
                })
                .onErrorReturn(ignored -> Outcome.RETRY);
    }

    private Single<Boolean> hasFetchedEvent(NotificationWorkRequest request) {
        if (!NotificationWorkRequest.TYPE_MESSAGE.equals(request.getType())) {
            // Reminder pushes are occurrence snapshots; the recurring row may
            // already have advanced by the time this durable worker runs.
            return Single.just(true);
        }
        return messageDao.byId(request.getMessageId())
                .map(message -> matchesPointer(request, message))
                .defaultIfEmpty(false)
                .flatMap(found -> found ? Single.just(true) : hydrateMissingMessage(request));
    }

    /**
     * A brand-new conversation hydrated from the inbox can have a watermark
     * ahead of the local message table. Fetch the pointed message through the
     * authoritative history endpoint so the alert still renders content.
     */
    private Single<Boolean> hydrateMissingMessage(NotificationWorkRequest request) {
        Single<Boolean> hydration = syncEngine.hydrateMessageForNotification(
                request.getConversationId(), request.getSequence());
        if (hydration == null) return Single.just(false);
        return hydration.flatMap(hydrated -> {
            if (!hydrated) return Single.just(false);
            return messageDao.byId(request.getMessageId())
                    .map(message -> matchesPointer(request, message))
                    .defaultIfEmpty(false)
                    .flatMap(found -> found
                            ? Single.just(true)
                            : Single.error(new IOException(
                                    "Notification message missing after hydration")));
        });
    }

    private Single<Outcome> publish(NotificationWorkRequest request) {
        return admission.isCurrent(request.getRecipientId(), request.getSessionEpoch(),
                        request.getConversationId())
                .map(current -> {
                    if (!current || suppressAlert(request)) {
                        return Outcome.SUCCESS;
                    }
                    boolean message = NotificationWorkRequest.TYPE_MESSAGE.equals(request.getType());
                    boolean enabled = message
                            ? messageNotifications.isEnabled()
                            : reminderNotifications.isEnabled();
                    if (!enabled) return Outcome.SUCCESS;

                    final boolean isMessage = message;
                    AtomicReference<Outcome> outcome = new AtomicReference<>(Outcome.SUCCESS);
                    boolean applied = admission.runIfCurrent(
                            request.getRecipientId(), request.getSessionEpoch(),
                            request.getConversationId(), conversation -> {
                                if (suppressAlert(request)) return;
                                // A delayed FCM pointer may arrive after leaving a chat
                                // already read here. A lagging inbox cannot prove that.
                                if (isMessage && conversation.getLastMessageSeq() >= request.getSequence()
                                        && conversation.getUnreadCount() == 0) return;
                                if (isMessage && suppressedByMute(request, conversation)) return;
                                boolean delivered;
                                if (isMessage) {
                                    delivered = occurrenceLedger.deliverMessageOnce(
                                            request.getRecipientId(), request.getConversationId(),
                                            request.getSequence(),
                                            request.occurrenceKey(),
                                            () -> messageNotifications.show(request));
                                } else {
                                    delivered = occurrenceLedger.deliverOnce(
                                            request.occurrenceKey(),
                                            () -> reminderNotifications.show(request));
                                }
                                if (!delivered) outcome.set(Outcome.RETRY);
                            });
                    return applied ? outcome.get() : Outcome.SUCCESS;
                });
    }

    private boolean suppressAlert(NotificationWorkRequest request) {
        // Only the conversation the user is actively viewing suppresses its own
        // alert; other visible screens still receive heads-up/bubble notifications.
        return foreground.isForegroundConversation(request.getConversationId());
    }

    private boolean suppressedByMute(NotificationWorkRequest request, ConversationEntity conversation) {
        if (!conversation.isMuted()) return false;
        Long mutedUntil = conversation.getMutedUntilEpochMs();
        if (mutedUntil != null && mutedUntil <= System.currentTimeMillis()) return false;

        MessageEntity current = messageDao.byIdInTransaction(request.getMessageId());
        if (!matchesPointer(request, current)) return true;
        // The durable pointer cannot distinguish targeted SYSTEM notifications.
        if ("SYSTEM".equals(current.getType())) return false;
        return !current.isMentionAll() && MessageMentionCodec.decode(current.getMentionsJson()).stream()
                .noneMatch(mention -> request.getRecipientId().equals(mention.getUserId()));
    }

    private static boolean matchesPointer(NotificationWorkRequest request, MessageEntity message) {
        return message != null && request.getMessageId().equals(message.getId())
                && request.getConversationId().equals(message.getConversationId())
                && request.getSequence() == message.getSeq();
    }
}

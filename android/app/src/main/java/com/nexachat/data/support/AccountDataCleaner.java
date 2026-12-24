package com.nexachat.data.support;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.media.MediaCacheCleaner;
import com.nexachat.core.media.VideoThumbnailLoader;
import com.nexachat.core.telemetry.CrashReporter;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
import com.nexachat.feature.chat.live.service.LiveLocationShareService;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import java.util.concurrent.CancellationException;
import java.util.Objects;
import java.util.function.Supplier;
import javax.inject.Inject;
import javax.inject.Provider;
import javax.inject.Singleton;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.sync.OfflineOutboxScheduler;
/** Serializes account data cleanup and activation across session boundaries. */
@Singleton
public final class AccountDataCleaner {
    private final Object lock = new Object();
    private final Provider<AppDatabase> database;
    private final Supplier<Completable> cancelOutbox;
    private final Runnable scheduleOutbox;
    @Nullable private final Provider<AttachmentRepository> attachments;
    @Nullable private final Provider<E2eeSession> e2eeSession;
    @Nullable private final Provider<InboxReadWatermarkCache> watermarkCache;
    @Nullable private final Provider<MediaCacheCleaner> mediaCacheCleaner;
    @Nullable private final Provider<ContactsRepository> contactsRepository;
    @Nullable private final Provider<ConversationRepository> conversationRepository;
    @Nullable private final Context applicationContext;
    @Nullable private final Provider<LiveLocationSender> liveLocationSender;
    @Nullable private final Provider<LiveLocationTracker> liveLocationTracker;
    private static final long NO_ATTEMPT = Long.MIN_VALUE;

    private final SessionOperationTracker operationTracker;
    private CompletableSubject transitionTail;

    public AccountDataCleaner(
            @NonNull AppDatabase database,
            @NonNull OfflineOutboxScheduler outboxScheduler,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull Provider<AttachmentRepository> attachments,
            @NonNull Provider<E2eeSession> e2eeSession,
            @NonNull Provider<InboxReadWatermarkCache> watermarkCache) {
        this(
                database,
                outboxScheduler,
                operationTracker,
                attachments,
                e2eeSession,
                watermarkCache,
                null,
                null);
    }

    public AccountDataCleaner(
            @NonNull AppDatabase database,
            @NonNull OfflineOutboxScheduler outboxScheduler,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull Provider<AttachmentRepository> attachments,
            @NonNull Provider<E2eeSession> e2eeSession,
            @NonNull Provider<InboxReadWatermarkCache> watermarkCache,
            @Nullable Provider<MediaCacheCleaner> mediaCacheCleaner,
            @Nullable Provider<ContactsRepository> contactsRepository) {
        this(
                database,
                outboxScheduler,
                operationTracker,
                attachments,
                e2eeSession,
                watermarkCache,
                mediaCacheCleaner,
                contactsRepository,
                null,
                null,
                null,
                null);
    }

    public AccountDataCleaner(
            @NonNull AppDatabase database,
            @NonNull OfflineOutboxScheduler outboxScheduler,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull Provider<AttachmentRepository> attachments,
            @NonNull Provider<E2eeSession> e2eeSession,
            @NonNull Provider<InboxReadWatermarkCache> watermarkCache,
            @Nullable Provider<MediaCacheCleaner> mediaCacheCleaner,
            @Nullable Provider<ContactsRepository> contactsRepository,
            @Nullable Provider<ConversationRepository> conversationRepository,
            @Nullable @ApplicationContext Context applicationContext,
            @Nullable Provider<LiveLocationSender> liveLocationSender,
            @Nullable Provider<LiveLocationTracker> liveLocationTracker) {
        this(
                () -> database,
                outboxScheduler,
                operationTracker,
                attachments,
                e2eeSession,
                watermarkCache,
                mediaCacheCleaner,
                contactsRepository,
                conversationRepository,
                applicationContext,
                liveLocationSender,
                liveLocationTracker);
    }

    /**
     * Hilt entry point: resolves Room only when a session transition or cleanup actually
     * touches the database, keeping database injection out of Application start-up.
     */
    @Inject
    public AccountDataCleaner(
            @NonNull Provider<AppDatabase> databaseProvider,
            @NonNull OfflineOutboxScheduler outboxScheduler,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull Provider<AttachmentRepository> attachments,
            @NonNull Provider<E2eeSession> e2eeSession,
            @NonNull Provider<InboxReadWatermarkCache> watermarkCache,
            @Nullable Provider<MediaCacheCleaner> mediaCacheCleaner,
            @Nullable Provider<ContactsRepository> contactsRepository,
            @Nullable Provider<ConversationRepository> conversationRepository,
            @Nullable @ApplicationContext Context applicationContext,
            @Nullable Provider<LiveLocationSender> liveLocationSender,
            @Nullable Provider<LiveLocationTracker> liveLocationTracker) {
        this.database = Objects.requireNonNull(databaseProvider, "databaseProvider");
        OfflineOutboxScheduler scheduler = Objects.requireNonNull(outboxScheduler, "outboxScheduler");
        this.cancelOutbox = scheduler::cancelPending;
        this.scheduleOutbox = scheduler::schedule;
        this.operationTracker = Objects.requireNonNull(operationTracker, "operationTracker");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.e2eeSession = Objects.requireNonNull(e2eeSession, "e2eeSession");
        this.watermarkCache = Objects.requireNonNull(watermarkCache, "watermarkCache");
        this.mediaCacheCleaner = mediaCacheCleaner;
        this.contactsRepository = contactsRepository;
        this.conversationRepository = conversationRepository;
        this.applicationContext = applicationContext == null ? null : applicationContext.getApplicationContext();
        this.liveLocationSender = liveLocationSender;
        this.liveLocationTracker = liveLocationTracker;
    }

    public AccountDataCleaner(
            @NonNull AppDatabase database,
            @NonNull SessionOperationTracker operationTracker,
            @NonNull Supplier<Completable> cancelOutbox) {
        this.database = () -> Objects.requireNonNull(database, "database");
        this.operationTracker = Objects.requireNonNull(operationTracker, "operationTracker");
        this.cancelOutbox = Objects.requireNonNull(cancelOutbox, "cancelOutbox");
        this.scheduleOutbox = () -> {};
        this.attachments = null;
        this.e2eeSession = null;
        this.watermarkCache = null;
        this.mediaCacheCleaner = null;
        this.contactsRepository = null;
        this.conversationRepository = null;
        this.applicationContext = null;
        this.liveLocationSender = null;
        this.liveLocationTracker = null;
    }

    /** Binds ownerless v12 message rows only to the identity of a stored startup session. */
    @NonNull
    public Completable assignLegacyOutboxOwner(@NonNull String ownerUserId) {
        if (ownerUserId.isBlank()) return Completable.complete();
        return database.get().outboxDao().assignLegacyOwner(ownerUserId);
    }

    /** Closes the upgrade claim window when no stored session can prove ownership. */
    @NonNull
    public Completable sealUnassignedLegacyOutboxOwners() {
        return database.get().outboxDao().sealUnassignedLegacyOwners();
    }

    /** Schedules retained messages after startup restore confirms a session remains usable. */
    public void scheduleOutbox() {
        scheduleOutbox.run();
    }

    /** Invalidates accepted work, stops scheduled delivery, and clears account cache. */
    @NonNull
    public Completable clearForSessionBoundary() {
        return enqueueTransition(Completable.complete(), false, false, Completable.complete());
    }

    /**
     * Clears account data, persists the new session, then enables its work before
     * publishing availability. A newer queued boundary prevents a stale activation.
     */
    @NonNull
    public Completable startSession(
            @NonNull Completable persistSession,
            @NonNull Completable publishSessionAvailable) {
        return enqueueTransition(persistSession, true, false, publishSessionAvailable);
    }

    /** The session boundary a sign-in request starts under. */
    public long sessionBoundary() {
        return operationTracker.currentGeneration();
    }

    /**
     * Like {@link #startSession(Completable, Completable)}, but a response that arrives after another
     * boundary (a logout or another sign-in) is dropped instead of replacing the newer session.
     */
    @NonNull
    public Completable startSession(
            @NonNull Completable persistSession,
            @NonNull Completable publishSessionAvailable,
            long attemptBoundary) {
        return enqueueTransition(persistSession, true, false, publishSessionAvailable, attemptBoundary);
    }

    /** Serializes cleanup and token/event updates as one logout transition. */
    @NonNull
    public Completable clearForLogout(@NonNull Completable finishBoundary) {
        return clearForLogout(finishBoundary, false);
    }

    /** Explicit logout-all/account removal also deletes every queued send. */
    @NonNull
    public Completable clearForLogout(@NonNull Completable finishBoundary, boolean clearOutbox) {
        return enqueueTransition(finishBoundary, false, clearOutbox, Completable.complete());
    }

    private Completable enqueueTransition(
            @NonNull Completable finishBeforeActivation,
            boolean activateSession,
            boolean clearOutbox,
            @NonNull Completable finishAfterActivation) {
        return enqueueTransition(finishBeforeActivation, activateSession, clearOutbox,
                finishAfterActivation, NO_ATTEMPT);
    }

    private Completable enqueueTransition(
            @NonNull Completable finishBeforeActivation,
            boolean activateSession,
            boolean clearOutbox,
            @NonNull Completable finishAfterActivation,
            long attemptBoundary) {
        return Completable.defer(() -> {
            Completable prior;
            CompletableSubject transition = CompletableSubject.create();
            long generation;
            synchronized (lock) {
                generation = attemptBoundary == NO_ATTEMPT
                        ? operationTracker.invalidate()
                        : operationTracker.invalidateIfCurrent(attemptBoundary);
                if (generation < 0) {
                    return Completable.error(new CancellationException(
                            "A newer account boundary superseded this sign-in"));
                }
                if (conversationRepository != null) {
                    ConversationRepository repo = conversationRepository.get();
                    if (repo != null) {
                        repo.resetPreferenceQueuesForSessionBoundary();
                    }
                }
                prior = transitionTail == null
                        ? Completable.complete()
                        : transitionTail.hide().onErrorComplete();
                transitionTail = transition;
            }
            Disposable disposable = prior.andThen(cancelOutbox.get())
                    .andThen(Completable.fromAction(() -> {
                        AppDatabase db = database.get();
                        if (clearOutbox) db.clearAllTables();
                        else db.clearAccountDataPreservingOutbox();
                        if (attachments != null) {
                            AttachmentRepository repository = attachments.get();
                            repository.clearWorkingCopies();
                            repository.pruneStagedUploads(db.outboxDao());
                        }
                        if (watermarkCache != null) watermarkCache.get().clear();
                        if (contactsRepository != null) contactsRepository.get().clearCache();
                        if (conversationRepository != null) {
                            conversationRepository.get().clearForSessionBoundary();
                        }
                        clearLiveLocationForSessionBoundary();
                        VideoThumbnailLoader.clear();
                        if (applicationContext != null) {
                            CrashReporter.clearStoredReports(applicationContext);
                        }
                        if (mediaCacheCleaner != null) {
                            Completable mediaWipe = clearOutbox
                                    ? mediaCacheCleaner.get().clearForAccountDeletion()
                                    : mediaCacheCleaner.get().clearForSessionBoundary();
                            mediaWipe.onErrorComplete().blockingAwait();
                        }
                        if (e2eeSession != null && !activateSession) e2eeSession.get().wipeCurrent();
                    }))
                    .andThen(Completable.defer(() -> activateSession
                            ? sealUnassignedLegacyOutboxOwners()
                            : Completable.complete()))
                    .andThen(finishBeforeActivation)
                    .andThen(activateSession
                            ? Completable.fromAction(() -> {
                                if (!operationTracker.activate(generation)) {
                                    throw new CancellationException(
                                            "A newer account boundary superseded login");
                                }
                            })
                            : Completable.complete())
                    .andThen(finishAfterActivation)
                    .subscribeOn(Schedulers.io())
                    .subscribe(() -> finish(transition, null),
                            error -> finish(transition, error));
            return transition.hide();
        });
    }

    private void finish(CompletableSubject barrier, Throwable error) {
        synchronized (lock) {
            if (transitionTail == barrier) transitionTail = null;
        }
        if (error == null) barrier.onComplete();
        else barrier.onError(error);
    }

    /**
     * A session boundary must not leave the previous account's live location
     * running: the foreground service is stopped and both in-memory
     * live-location components are reset to idle/empty.
     */
    private void clearLiveLocationForSessionBoundary() {
        if (applicationContext != null) {
            LiveLocationShareService.stop(applicationContext);
        }
        if (liveLocationSender != null) {
            liveLocationSender.get().resetForSessionBoundary();
        }
        if (liveLocationTracker != null) {
            liveLocationTracker.get().clearAll();
        }
    }
}

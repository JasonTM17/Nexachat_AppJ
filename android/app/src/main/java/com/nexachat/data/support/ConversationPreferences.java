package com.nexachat.data.support;

import static com.nexachat.data.support.ConversationCalls.successVoid;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.network.api.ConversationSettingsApi;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.dto.MuteRequest;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import retrofit2.Call;
/** Orders optimistic archive, mute and pin writes and reconciles them with incoming inbox pages. */
public final class ConversationPreferences {
    private final ConversationSettingsApi settingsApi;
    private final MessageApi messageApi;
    private final ConversationDao conversationDao;
    private final SessionOperationTracker operationTracker;
    private final ConversationPreferenceLanes preferenceLanes = new ConversationPreferenceLanes();
    private final ConversationPreferenceNetworkQueue preferenceNetwork;

    public ConversationPreferences(ConversationSettingsApi settingsApi, MessageApi messageApi,
            ConversationDao conversationDao, SessionOperationTracker operationTracker) {
        this.settingsApi = settingsApi;
        this.messageApi = messageApi;
        this.conversationDao = conversationDao;
        this.operationTracker = operationTracker;
        this.preferenceNetwork = new ConversationPreferenceNetworkQueue(
                ConversationCalls::callVoid,
                new ConversationPreferenceNetworkQueue.OutcomeHandler() {
                    // The queue drains caller intents; this handler resolves
                    // each completed flight against lane ordering and Room.
                    @Override
                    @NonNull
                    public Single<Result<Void>> onArchiveNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            boolean attemptedArchived,
                            @NonNull Result<Void> result) {
                        return resolveArchiveNetwork(conversationId, version, result);
                    }

                    @Override
                    @NonNull
                    public Single<Result<Void>> onMuteNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            @NonNull ConversationPreferenceNetworkQueue.MuteState attempted,
                            @NonNull Result<Void> result) {
                        return resolveMuteNetwork(conversationId, version, result);
                    }

                    @Override
                    @NonNull
                    public Single<Result<Void>> onPinNetworkComplete(
                            @NonNull String conversationId,
                            long version,
                            @NonNull ConversationPreferenceNetworkQueue.PinState attempted,
                            @NonNull Result<Void> result) {
                        return resolvePinNetwork(conversationId, version, result);
                    }
                },
                preferenceLanes);
    }

    public Single<Result<Void>> muteConversation(
            @NonNull String conversationId, @NonNull java.time.Instant until) {
        return operationTracker.track(orderedMute(
                conversationId,
                true,
                until.toEpochMilli(),
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Void>> muteConversationForever(@NonNull String conversationId) {
        return operationTracker.track(orderedMute(
                conversationId,
                true,
                null,
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Void>> unmuteConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedMute(
                conversationId,
                false,
                null,
                state -> muteCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Void>> setConversationArchived(
            @NonNull String conversationId, boolean archived) {
        return operationTracker.track(orderedArchive(
                conversationId,
                archived,
                isArchived -> isArchived
                        ? settingsApi.archive(conversationId)
                        : settingsApi.unarchive(conversationId))
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Void>> pinConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedPin(
                conversationId,
                true,
                state -> pinCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Void>> unpinConversation(@NonNull String conversationId) {
        return operationTracker.track(orderedPin(
                conversationId,
                false,
                state -> pinCallFor(conversationId, state))
                .subscribeOn(Schedulers.io()));
    }

    public void clearForSessionBoundary() {
        preferenceLanes.resetForTests();
        preferenceNetwork.resetForSessionBoundary();
    }

    public void resetQueuesForSessionBoundary() {
        preferenceNetwork.resetForSessionBoundary();
        preferenceLanes.resetForTests();
    }

    public void noteServer(ConversationEntity row) {
        String conversationId = row.getId();
        if (!preferenceLanes.preserveLocalOverServer(
                conversationId, ConversationPreferenceLanes.Kind.MUTE)) {
            preferenceNetwork.noteServerMute(
                    conversationId, row.isMuted(), row.getMutedUntilEpochMs());
        }
        if (!preferenceLanes.preserveLocalOverServer(
                conversationId, ConversationPreferenceLanes.Kind.ARCHIVE)) {
            preferenceNetwork.noteServerArchive(conversationId, row.isArchived());
        }
        if (!preferenceLanes.preserveLocalOverServer(
                conversationId, ConversationPreferenceLanes.Kind.PIN)) {
            preferenceNetwork.noteServerPin(
                    conversationId, row.isPinned(), row.getPinnedAt());
        }
    }

    @NonNull
    private Single<Result<Void>> orderedArchive(
            @NonNull String conversationId,
            boolean archived,
            @NonNull Function<Boolean, Call<Void>> callForArchived) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.ARCHIVE);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedArchiveIfUnknown(conversationId, existing.isArchived());
                        return conversationDao.updateArchived(conversationId, archived)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitArchive(
                                            conversationId, ticket, archived, callForArchived);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.ARCHIVE,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> orderedMute(
            @NonNull String conversationId,
            boolean muted,
            @Nullable Long mutedUntilEpochMs,
            @NonNull Function<ConversationPreferenceNetworkQueue.MuteState, Call<Void>> callForState) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.MUTE);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            ConversationPreferenceNetworkQueue.MuteState desired =
                    new ConversationPreferenceNetworkQueue.MuteState(muted, mutedUntilEpochMs);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedMuteIfUnknown(
                                conversationId, existing.isMuted(), existing.getMutedUntilEpochMs());
                        return conversationDao.updateMute(conversationId, muted, mutedUntilEpochMs)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitMute(
                                            conversationId, ticket, desired, callForState);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.MUTE,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> orderedPin(
            @NonNull String conversationId,
            boolean pinned,
            @NonNull Function<ConversationPreferenceNetworkQueue.PinState, Call<Void>> callForState) {
        return Single.defer(() -> {
            ConversationPreferenceLanes.Ticket ticket =
                    preferenceLanes.begin(conversationId, ConversationPreferenceLanes.Kind.PIN);
            AtomicBoolean handedToQueue = new AtomicBoolean(false);
            long pinnedAt = pinned ? System.currentTimeMillis() : 0L;
            Long appliedPinnedAt = pinned ? pinnedAt : null;
            ConversationPreferenceNetworkQueue.PinState desired =
                    new ConversationPreferenceNetworkQueue.PinState(pinned, appliedPinnedAt);
            return conversationDao.byId(conversationId)
                    .flatMapSingle(existing -> {
                        preferenceNetwork.seedPinIfUnknown(
                                conversationId, existing.isPinned(), existing.getPinnedAt());
                        return conversationDao.updatePin(conversationId, pinned, appliedPinnedAt)
                                .andThen(Single.defer(() -> {
                                    handedToQueue.set(true);
                                    return preferenceNetwork.submitPin(
                                            conversationId, ticket, desired, callForState);
                                }));
                    })
                    .switchIfEmpty(Single.just(Result.failure(
                            new ApiError.Unknown("CONVERSATION_NOT_FOUND"))))
                    .doFinally(() -> {
                        if (!handedToQueue.get()) {
                            preferenceLanes.finish(
                                    conversationId,
                                    ConversationPreferenceLanes.Kind.PIN,
                                    ticket.version);
                        }
                    });
        });
    }

    @NonNull
    private Single<Result<Void>> resolveArchiveNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.ARCHIVE,
                version,
                result,
                rollbackArchive(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Single<Result<Void>> resolveMuteNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.MUTE,
                version,
                result,
                rollbackMute(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Single<Result<Void>> resolvePinNetwork(
            @NonNull String conversationId,
            long version,
            @NonNull Result<Void> result) {
        return resolveOrderedPreferenceResult(
                conversationId,
                ConversationPreferenceLanes.Kind.PIN,
                version,
                result,
                rollbackPin(conversationId).andThen(Single.just(result)));
    }

    @NonNull
    private Completable rollbackArchive(@NonNull String conversationId) {
        return conversationDao.updateArchived(
                conversationId, preferenceNetwork.confirmedArchived(conversationId));
    }

    @NonNull
    private Completable rollbackMute(@NonNull String conversationId) {
        ConversationPreferenceNetworkQueue.MuteState confirmed =
                preferenceNetwork.confirmedMute(conversationId);
        return conversationDao.updateMute(
                conversationId, confirmed.muted, confirmed.mutedUntilEpochMs);
    }

    @NonNull
    private Completable rollbackPin(@NonNull String conversationId) {
        ConversationPreferenceNetworkQueue.PinState confirmed =
                preferenceNetwork.confirmedPin(conversationId);
        return conversationDao.updatePin(
                conversationId, confirmed.pinned, confirmed.pinnedAtEpochMs);
    }

    @NonNull
    private Call<Void> muteCallFor(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceNetworkQueue.MuteState state) {
        if (!state.muted) {
            return settingsApi.unmute(conversationId);
        }
        if (state.mutedUntilEpochMs == null) {
            return settingsApi.mute(conversationId, MuteRequest.forever());
        }
        return settingsApi.mute(
                conversationId,
                MuteRequest.until(java.time.Instant.ofEpochMilli(state.mutedUntilEpochMs)));
    }

    @NonNull
    private Call<Void> pinCallFor(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceNetworkQueue.PinState state) {
        return state.pinned
                ? messageApi.pinConversation(conversationId)
                : messageApi.unpinConversation(conversationId);
    }

    @NonNull
    private Single<Result<Void>> resolveOrderedPreferenceResult(
            @NonNull String conversationId,
            @NonNull ConversationPreferenceLanes.Kind kind,
            long version,
            @NonNull Result<Void> result,
            @NonNull Single<Result<Void>> rollback) {
        if (preferenceLanes.isStale(conversationId, kind, version)) {
            preferenceLanes.finish(conversationId, kind, version);
            return Single.just(successVoid());
        }
        if (result instanceof Result.Failure<?>) {
            return rollback.doOnSuccess(ignored ->
                    preferenceLanes.finish(conversationId, kind, version));
        }
        preferenceLanes.finish(conversationId, kind, version);
        return Single.just(successVoid());
    }

    public boolean preservePreferenceMuted(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.MUTE)) {
            return old.isMuted();
        }
        return row.isMuted();
    }

    @Nullable
    public Long preservePreferenceMutedUntil(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.MUTE)) {
            return old.getMutedUntilEpochMs();
        }
        return row.getMutedUntilEpochMs();
    }

    public boolean preservePreferenceArchived(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.ARCHIVE)) {
            return old.isArchived();
        }
        return row.isArchived();
    }

    public boolean preservePreferencePinned(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.PIN)) {
            return old.isPinned();
        }
        return row.isPinned();
    }

    @Nullable
    public Long preservePreferencePinnedAt(
            @Nullable ConversationEntity old, @NonNull ConversationEntity row, @NonNull String id) {
        if (old != null
                && preferenceLanes.preserveLocalOverServer(
                        id, ConversationPreferenceLanes.Kind.PIN)) {
            return old.getPinnedAt();
        }
        return row.getPinnedAt();
    }
}

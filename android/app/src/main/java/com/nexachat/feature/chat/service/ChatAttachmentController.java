package com.nexachat.feature.chat.service;

import android.net.Uri;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.model.AttachmentSendTicket;
import com.nexachat.data.model.AttachmentUploadEvent;
import com.nexachat.data.support.LocalAttachment;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.ReplyTarget;
import com.nexachat.feature.media.model.PendingAttachment;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import com.nexachat.feature.chat.repository.ChatUiStore;
/** Owns pending rows and the staging, cancellation and retry lifecycle of singles and albums. */
public final class ChatAttachmentController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final AttachmentRepository attachmentRepository;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    private final Map<String, CompositeDisposable> uploadDisposables = new LinkedHashMap<>();
    /** Reply id captured when an upload batch starts, keyed by that batch's local ids. */
    private final Map<String, AttachmentSelection> attachmentSelections = new HashMap<>();
    private final Map<String, AlbumSelection> albumSelections = new HashMap<>();

    public ChatAttachmentController(
            String conversationId,
            MessageRepository messageRepository,
            AttachmentRepository attachmentRepository,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.attachmentRepository = attachmentRepository;
        this.ui = ui;
        this.disposables = disposables;
    }

    public void observeProgress() {
        Flowable<MessageRepository.UploadProgress> uploadProgress = messageRepository.uploadProgressFlow();
        if (uploadProgress != null) {
            disposables.add(uploadProgress
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(p -> updatePending(rows -> mapPending(rows, p.clientMessageId(),
                                    row -> row.withProgress(p.progress()))),
                            ignored -> { }));
        }
    }

    public void sendAttachments(List<Uri> uris, @Nullable Long durationMs) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        ReplyTarget batchReply = ui.current().getReplyTarget();
        String batchReplyId = batchReply == null ? null : batchReply.getMessageId();
        if (durationMs != null || uris.size() == 1) {
            for (int index = 0; index < uris.size(); index++) {
                Uri uri = uris.get(index);
                Long attachmentDurationMs = index == 0 ? durationMs : null;
                startUpload(uri, uri.getLastPathSegment(), attachmentDurationMs, batchReplyId);
            }
            return;
        }
        List<Uri> snapshot = new ArrayList<>(uris);
        disposables.add(Flowable.fromIterable(snapshot)
                .concatMapSingle(uri -> attachmentRepository.describe(uri))
                .toList()
                .onErrorReturn(ignored -> java.util.Collections.emptyList())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(described -> {
                    boolean allImages = described != null && described.size() == snapshot.size();
                    if (allImages) {
                        for (LocalAttachment item : described) {
                            if (!MessageDto.TYPE_IMAGE.equals(item.getType())) {
                                allImages = false;
                                break;
                            }
                        }
                    }
                    if (!allImages) {
                        for (Uri uri : snapshot) {
                            startUpload(uri, uri.getLastPathSegment(), null, batchReplyId);
                        }
                        return;
                    }
                    for (int offset = 0; offset < snapshot.size(); offset += 10) {
                        int end = Math.min(snapshot.size(), offset + 10);
                        List<Uri> chunk = snapshot.subList(offset, end);
                        if (chunk.size() == 1) {
                            startUpload(chunk.get(0), chunk.get(0).getLastPathSegment(), null, batchReplyId);
                        } else {
                            startAlbumUpload(chunk, batchReplyId);
                        }
                    }
                }, ignored -> {
                    for (Uri uri : snapshot) {
                        startUpload(uri, uri.getLastPathSegment(), null, batchReplyId);
                    }
                }));
    }

    private void startAlbumUpload(List<Uri> uris, @Nullable String replyToId) {
        List<Uri> batch = new ArrayList<>(uris);
        if (batch.isEmpty()) {
            return;
        }
        String localId = "album-" + UUID.randomUUID();
        albumSelections.put(localId, new AlbumSelection(batch, replyToId));
        CompositeDisposable uploadTask = new CompositeDisposable();
        uploadDisposables.put(localId, uploadTask);
        disposables.add(uploadTask);
        updatePending(rows -> {
            List<PendingAttachment> next = new ArrayList<>(rows);
            next.add(new PendingAttachment(
                    localId,
                    batch.get(0),
                    batch.get(0).getLastPathSegment(),
                    "image/*",
                    MessageDto.TYPE_IMAGE,
                    0f,
                    PendingAttachment.PendingState.UPLOADING));
            return next;
        });
        final int total = batch.size();
        uploadTask.add(Flowable.range(0, total)
                .concatMapSingle(index -> attachmentRepository.upload(batch.get(index))
                        .doOnNext(event -> {
                            if (event instanceof AttachmentUploadEvent.Progress progress) {
                                float fraction = Math.max(0f, Math.min(1f,
                                        (index + progress.getFraction()) / (float) total));
                                AndroidSchedulers.mainThread().scheduleDirect(() -> {
                                    if (!uploadTask.isDisposed()) {
                                        updatePending(rows -> mapPending(rows, localId,
                                                row -> row.withProgress(fraction)));
                                    }
                                });
                            }
                        })
                        .filter(event -> !(event instanceof AttachmentUploadEvent.Progress))
                        .firstOrError()
                        .flatMap(event -> {
                            if (event instanceof AttachmentUploadEvent.Failed failed) {
                                return Single.error(new AlbumUploadFailedException(failed.getError()));
                            }
                            return Single.just(((AttachmentUploadEvent.Uploaded) event).getAttachment());
                        }))
                .toList()
                .flatMapCompletable(attachments -> messageRepository.send(
                        conversationId, null, replyToId, MessageDto.TYPE_IMAGE, attachments))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    albumSelections.remove(localId);
                    updatePending(rows -> filterPending(rows, localId));
                    uploadDisposables.remove(localId);
                    consumeReplyTarget(replyToId);
                }, error -> {
                    if (error instanceof MessageRepository.QueuedForDeliveryException queued) {
                        albumSelections.remove(localId);
                        updatePending(rows -> filterPending(rows, localId));
                        uploadDisposables.remove(localId);
                        consumeReplyTarget(replyToId);
                        ui.update(current -> current.withSendError(ChatUiStore.toApiError(queued.getCause()), null));
                        return;
                    }
                    ApiError apiError = error instanceof AlbumUploadFailedException failed
                            ? failed.apiError
                            : ChatUiStore.toApiError(error);
                    markUploadFailed(localId, apiError);
                }));
    }

    private void startUpload(
            Uri uri,
            @Nullable String displayName,
            @Nullable Long durationMs,
            @Nullable String replyToId) {
        AttachmentSendTicket ticket = new AttachmentSendTicket();
        String localId = ticket.id();
        attachmentSelections.put(localId, new AttachmentSelection(ticket, durationMs, replyToId));
        CompositeDisposable uploadTask = new CompositeDisposable();
        uploadDisposables.put(localId, uploadTask);
        disposables.add(uploadTask);
        String provisionalMime = com.nexachat.core.network.dto.AttachmentDto
                .inferMimeFromNameOrUri(displayName, uri.toString());
        String provisionalType = com.nexachat.core.network.dto.AttachmentDto
                .messageTypeForMime(provisionalMime);
        updatePending(rows -> {
            List<PendingAttachment> next = new ArrayList<>(rows);
            next.add(new PendingAttachment(
                    localId,
                    uri,
                    displayName,
                    provisionalMime,
                    provisionalType,
                    0f,
                    PendingAttachment.PendingState.UPLOADING));
            return next;
        });
        uploadTask.add(messageRepository.queueAttachment(conversationId, uri, durationMs, replyToId, ticket)
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(() -> messageRepository.finishAttachmentStaging(ticket))
                .subscribe(() -> {
                    attachmentSelections.remove(localId);
                    updatePending(rows -> filterPending(rows, localId));
                    uploadDisposables.remove(localId);
                    consumeReplyTarget(replyToId);
                },
                error -> markUploadFailed(localId, error instanceof EncryptedAttachmentStore.OversizeException
                        ? new ApiError.Unknown(AttachmentRepository.ERROR_TOO_LARGE)
                        : new ApiError.Network(error.getMessage()))));
    }

    private void consumeReplyTarget(@Nullable String replyToId) {
        if (replyToId == null) {
            return;
        }
        ui.update(state -> {
            ReplyTarget current = state.getReplyTarget();
            if (current != null && replyToId.equals(current.getMessageId())) {
                return state.withReplyTarget(null);
            }
            return state;
        });
    }

    private void markUploadFailed(String localId, @Nullable ApiError error) {
        updatePending(rows -> mapPending(rows, localId, row -> row.withError(
                PendingAttachment.PendingState.FAILED, error)));
        uploadDisposables.remove(localId);
    }

    public void removePendingAttachment(String localId) {
        AttachmentSelection selection = attachmentSelections.get(localId);
        if (selection == null) {
            dismissPendingAttachment(localId);
            return;
        }
        disposables.add(messageRepository.cancelAttachmentStaging(selection.ticket())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cancelled -> {
                    if (cancelled) dismissPendingAttachment(localId);
                }, ui::surfaceStreamFailure));
    }

    private void dismissPendingAttachment(String localId) {
        attachmentSelections.remove(localId);
        albumSelections.remove(localId);
        CompositeDisposable task = uploadDisposables.remove(localId);
        if (task != null) {
            task.dispose();
        }
        updatePending(rows -> filterPending(rows, localId));
    }

    /** Re-runs the upload for a FAILED pending row, keeping its retained Uri. */
    public void retryPendingAttachment(String localId) {
        PendingAttachment row = null;
        for (PendingAttachment candidate : ui.current().getPendingAttachments()) {
            if (localId.equals(candidate.getLocalId())) {
                row = candidate;
                break;
            }
        }
        if (row == null || !canRetryPendingAttachment(row)) {
            return;
        }
        AlbumSelection album = albumSelections.remove(localId);
        if (album != null) {
            updatePending(rows -> filterPending(rows, localId));
            startAlbumUpload(album.uris(), album.replyToId());
            return;
        }
        AttachmentSelection selection = attachmentSelections.remove(localId);
        updatePending(rows -> filterPending(rows, localId));
        startUpload(row.getUri(), row.getDisplayName(), selection == null ? null : selection.durationMs(),
                selection == null ? null : selection.replyToId());
    }

    public static boolean canRetryPendingAttachment(PendingAttachment row) {
        if (row.getState() != PendingAttachment.PendingState.FAILED) return false;
        return !(row.getError() instanceof ApiError.Unknown unknown
                && (AttachmentRepository.ERROR_TOO_LARGE.equals(unknown.getCode())
                || AttachmentRepository.ERROR_MIME_NOT_ALLOWED.equals(unknown.getCode())));
    }

    private record AttachmentSelection(AttachmentSendTicket ticket, @Nullable Long durationMs,
                                       @Nullable String replyToId) {}

    private record AlbumSelection(List<Uri> uris, @Nullable String replyToId) {}

    private static final class AlbumUploadFailedException extends RuntimeException {
        public final ApiError apiError;

        public AlbumUploadFailedException(ApiError apiError) {
            this.apiError = apiError;
        }
    }

    private static List<PendingAttachment> filterPending(
            List<PendingAttachment> rows, String localId) {
        List<PendingAttachment> next = new ArrayList<>();
        for (PendingAttachment row : rows) {
            if (!localId.equals(row.getLocalId())) {
                next.add(row);
            }
        }
        return next;
    }

    private static List<PendingAttachment> mapPending(
            List<PendingAttachment> rows,
            String localId,
            java.util.function.Function<PendingAttachment, PendingAttachment> mapper) {
        List<PendingAttachment> next = new ArrayList<>(rows.size());
        for (PendingAttachment row : rows) {
            next.add(localId.equals(row.getLocalId()) ? mapper.apply(row) : row);
        }
        return next;
    }

    private void updatePending(UnaryOperator<List<PendingAttachment>> transform) {
        ui.update(state -> state.withPendingAttachments(transform.apply(state.getPendingAttachments())));
    }

    /** FILE bubble tap. The empty case represents a download failure. */
    public Maybe<File> attachmentFile(AttachmentDto attachment) {
        String id = attachment.getId();
        if (id == null) {
            return Maybe.empty();
        }
        return attachmentRepository.downloadToCache(id, attachment.getOriginalName())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .flatMapMaybe(result -> {
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof File file) {
                        return Maybe.just(file);
                    }
                    return Maybe.empty();
                });
    }

    public void clearSelections() {
        uploadDisposables.clear();
        attachmentSelections.clear();
        albumSelections.clear();
    }
}

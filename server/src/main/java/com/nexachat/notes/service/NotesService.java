package com.nexachat.notes.service;

import com.nexachat.activity.dto.ActivityModels;
import com.nexachat.activity.service.ActivityService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.StorageTransactionCleanup;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.service.ConversationService;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.notes.dto.NotesModels.CloseFriend;
import com.nexachat.notes.dto.NotesModels.Feed;
import com.nexachat.notes.dto.NotesModels.Note;
import com.nexachat.notes.dto.NotesModels.Reply;
import com.nexachat.notes.dto.NotesModels.ReplyRequest;
import com.nexachat.notes.dto.NotesModels.SaveRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import com.nexachat.notes.repository.NotesRepository;
@Service
public class NotesService {
    private static final Logger log = LoggerFactory.getLogger(NotesService.class);
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final int MAX_GRAPHEMES = 80;
    public static final int MAX_NOTE_IMAGE_BYTES = 5 * 1024 * 1024;
    private static final Pattern GRAPHEME = Pattern.compile("\\X");

    private final NotesRepository repository;
    private final ConversationService conversations;
    private final MessageService messages;
    private final ObjectProvider<ActivityService> activityService;
    private final ObjectProvider<StorageService> storageService;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final ObjectProvider<UploadAdmission> uploadAdmissionProvider;
    private final boolean enabled;

    public NotesService(NotesRepository repository, ConversationService conversations,
                        MessageService messages, @Value("${nexachat.notes.enabled:true}") boolean enabled) {
        this(repository, conversations, messages, enabled, null, null, null, null);
    }

    public NotesService(NotesRepository repository,
                        ConversationService conversations,
                        MessageService messages,
                        @Value("${nexachat.notes.enabled:true}") boolean enabled,
                        ObjectProvider<ActivityService> activityService,
                        ObjectProvider<StorageService> storageService) {
        this(repository, conversations, messages, enabled, activityService, storageService, null, null);
    }

    @Autowired
    public NotesService(NotesRepository repository,
                        ConversationService conversations,
                        MessageService messages,
                        @Value("${nexachat.notes.enabled:true}") boolean enabled,
                        ObjectProvider<ActivityService> activityService,
                        ObjectProvider<StorageService> storageService,
                        ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                        ObjectProvider<UploadAdmission> uploadAdmissionProvider) {
        this.repository = repository;
        this.conversations = conversations;
        this.messages = messages;
        this.enabled = enabled;
        this.activityService = activityService;
        this.storageService = storageService;
        this.transactionManagerProvider = transactionManagerProvider;
        this.uploadAdmissionProvider = uploadAdmissionProvider;
    }

    @Transactional(readOnly = true)
    public Feed list(UUID viewer) {
        requireEnabled();
        Instant now = Instant.now();
        return new Feed(now, repository.own(viewer, now).orElse(null), repository.feed(viewer, now));
    }

    @Transactional
    public Note save(UUID viewer, SaveRequest request) {
        requireEnabled();
        if ((request.noteId() == null) != (request.expectedRevision() == null)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Note edits require an ID and revision");
        }
        String text = normalize(request.text());
        if (repository.lockActiveUsers(viewer, viewer) != 1) {
            throw unavailable();
        }
        Instant now = Instant.now();
        String previousKey = request.noteId() == null ? repository.anyImageKey(viewer).orElse(null) : null;
        int changed = request.noteId() == null
                ? repository.create(viewer, UUID.randomUUID(), text, request.audience(), now, now.plus(LIFETIME))
                : repository.edit(viewer, request.noteId(), request.expectedRevision(), text, request.audience(), now);
        if (changed != 1) {
            throw ApiException.of(ApiErrorCode.NOTE_CONFLICT, "Your note changed. Refresh and try again");
        }
        if (previousKey != null && !previousKey.isBlank()) {
            StorageService storage = storageService == null ? null : storageService.getIfAvailable();
            if (storage != null) {
                registerCommitDelete(storage, previousKey);
            }
        }
        return repository.own(viewer, now).orElseThrow(NotesService::unavailable);
    }

    @Transactional
    public void delete(UUID viewer, UUID noteId) {
        requireEnabled();
        if (repository.lockActiveUsers(viewer, viewer) != 1) {
            throw unavailable();
        }
        Instant now = Instant.now();
        // The image key is captured by the DELETE itself, WITHOUT the
        // hidden_at IS NULL filter ownImageKey applies: a moderation-hidden
        // note still has its stored image deleted after commit instead of
        // leaking the file.
        var deleted = repository.deleteReturningImageKey(viewer, noteId, now);
        if (deleted.isEmpty()) {
            throw unavailable();
        }
        removeNoteReplies(noteId);
        String imageKey = deleted.get().imageKey();
        if (imageKey != null && !imageKey.isBlank()) {
            StorageService storage = storageService == null ? null : storageService.getIfAvailable();
            if (storage != null) {
                registerCommitDelete(storage, imageKey);
            }
        }
    }

    @Transactional(readOnly = true)
    public List<CloseFriend> closeFriends(UUID viewer) {
        requireEnabled();
        return repository.closeFriends(viewer);
    }

    @Transactional
    public void selectCloseFriend(UUID viewer, UUID other) {
        requireEnabled();
        if (viewer.equals(other) || !repository.eligibleFriend(viewer, other)) {
            throw unavailable();
        }
        lockActiveFriends(viewer, other);
        if (!repository.eligibleFriend(viewer, other)) {
            throw unavailable();
        }
        repository.selectCloseFriend(viewer, other);
    }

    @Transactional
    public void deselectCloseFriend(UUID viewer, UUID other) {
        requireEnabled();
        if (viewer.equals(other) || !repository.isCloseFriend(viewer, other)) {
            return;
        }
        if (repository.lockActiveUsers(viewer, viewer) == 1) {
            repository.deselectCloseFriend(viewer, other);
        }
    }

    @Transactional
    public Reply reply(UUID viewer, UUID noteId, ReplyRequest request) {
        requireEnabled();
        UUID author = repository.visible(viewer, noteId, Instant.now(), false)
                .orElseThrow(NotesService::unavailable).authorId();
        // The explicit user locks also serialize against either direction of
        // block creation. Contact removals take row locks on the two edges.
        lockActiveFriends(viewer, author);
        Note note = repository.visible(viewer, noteId, Instant.now(), true)
                .orElseThrow(NotesService::unavailable);
        UUID conversationId = conversations.openDirectForLockedUsers(viewer, author);
        var sent = messages.sendWithAdmission(viewer, conversationId,
                new SendMessageRequest(request.clientMessageId(), "TEXT", request.text(), null, List.of()),
                () -> {
                    if (!note.expiresAt().isAfter(Instant.now())) {
                        throw unavailable();
                    }
                });
        // An idempotent retry (same clientMessageId) returns the stored message
        // with created=false; it must not add another activity row or FCM push.
        ActivityService activity = activity();
        if (sent.created() && activity != null) {
            // secondary_id stores the note id so replies can be removed when
            // the note is deleted, hidden or expires (M-08).
            activity.record(author, viewer, ActivityModels.ActivityKind.NOTE_REPLY,
                    conversationId, noteId, request.text());
        }
        return new Reply(conversationId, sent.message().id());
    }

    public record NoteImageContent(String mimeType, StorageService.StreamHandle stream)
            implements AutoCloseable {
        @Override
        public void close() throws IOException {
            stream.close();
        }
    }

    /** Visibility-checked reference to the stored note image, resolved before any variant work. */
    public record NoteImageReference(String storageKey, String mimeType) {
    }

    public Note attachImage(UUID viewer, MultipartFile file) {
        requireEnabled();
        StorageService storage = requireStorage();
        if (file == null || file.isEmpty()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Image file is required");
        }
        if (file.getSize() > MAX_NOTE_IMAGE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        UploadAdmission admission = uploadAdmissionProvider == null
                ? null : uploadAdmissionProvider.getIfAvailable();
        try (UploadAdmission.Permit ignored = admission == null ? null : admission.acquire()) {
            byte[] bytes = readNoteImageBytes(file);
            String mime = MagicBytes.sniff(bytes);
            if (mime == null || !StorageService.STILL_IMAGE_MIME_TYPES.contains(mime)) {
                throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
            }
            PlatformTransactionManager txManager = transactionManagerProvider == null
                    ? null : transactionManagerProvider.getIfAvailable();
            if (txManager != null) {
                TransactionTemplate precheckTx = new TransactionTemplate(txManager);
                precheckTx.setReadOnly(true);
                precheckTx.executeWithoutResult(status -> {
                    Note active = repository.own(viewer, Instant.now())
                            .orElseThrow(NotesService::unavailable);
                    if (active.moderationHidden()) {
                        throw unavailable();
                    }
                });
            }
            StorageService.StoredFile stored = txManager == null
                    ? storage.store("notes", file.getOriginalFilename(), mime, bytes)
                    : StorageTransactionCleanup.outsideCallerTransaction(txManager,
                            () -> storage.store("notes", file.getOriginalFilename(), mime, bytes));
            if (txManager == null) {
                try {
                    return bindNoteImage(viewer, storage, stored.storageKey());
                } catch (RuntimeException | Error err) {
                    try {
                        storage.deleteIfExists(stored.storageKey());
                    } catch (RuntimeException | Error cleanupErr) {
                        log.warn("Could not delete stored note image {} after bind failure",
                                stored.storageKey(), cleanupErr);
                    }
                    throw err;
                }
            }
            return StorageTransactionCleanup.bind(storage, stored.storageKey(),
                    new TransactionTemplate(txManager),
                    () -> bindNoteImage(viewer, storage, stored.storageKey()));
        }
    }

    private Note bindNoteImage(UUID viewer, StorageService storage, String storageKey) {
        if (repository.lockActiveUsers(viewer, viewer) != 1) {
            throw unavailable();
        }
        Instant now = Instant.now();
        String previousKey = repository.ownImageKey(viewer, now).orElse(null);
        if (repository.updateImageKey(viewer, storageKey, now) != 1) {
            throw unavailable();
        }
        if (previousKey != null && !previousKey.isBlank() && !previousKey.equals(storageKey)) {
            StorageTransactionCleanup.deleteAfterCommit(storage, previousKey);
        }
        return repository.own(viewer, now).orElseThrow(NotesService::unavailable);
    }

    private ActivityService activity() {
        return activityService == null ? null : activityService.getIfAvailable();
    }

    private void removeNoteReplies(UUID noteId) {
        ActivityService activity = activity();
        if (activity != null && noteId != null) {
            activity.removeNoteReplies(noteId);
        }
    }

    @Transactional
    public Note clearImage(UUID viewer) {
        requireEnabled();
        if (repository.lockActiveUsers(viewer, viewer) != 1) {
            throw unavailable();
        }
        Instant now = Instant.now();
        String previousKey = repository.ownImageKey(viewer, now).orElse(null);
        if (repository.updateImageKey(viewer, null, now) != 1) {
            throw unavailable();
        }
        StorageService storage = storageService == null ? null : storageService.getIfAvailable();
        if (storage != null && previousKey != null && !previousKey.isBlank()) {
            registerCommitDelete(storage, previousKey);
        }
        return repository.own(viewer, now).orElseThrow(NotesService::unavailable);
    }

    public NoteImageContent openImage(UUID viewer, UUID noteId) {
        return openImage(resolveImage(viewer, noteId));
    }

    /**
     * Resolves the caller's visible note image without opening storage, so
     * variant responses can check their validator and cache only after the
     * exact same authentication and visibility rules as the full-size stream.
     */
    public NoteImageReference resolveImage(UUID viewer, UUID noteId) {
        requireEnabled();
        requireStorage();
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        final String key;
        if (txManager != null) {
            TransactionTemplate readTx = new TransactionTemplate(txManager);
            readTx.setReadOnly(true);
            key = readTx.execute(status -> repository.visibleImageKey(viewer, noteId, Instant.now())
                    .orElseThrow(NotesService::unavailable));
        } else {
            key = repository.visibleImageKey(viewer, noteId, Instant.now())
                    .orElseThrow(NotesService::unavailable);
        }
        return new NoteImageReference(key, mimeFromKey(key));
    }

    public NoteImageContent openImage(NoteImageReference reference) {
        StorageService storage = requireStorage();
        return new NoteImageContent(reference.mimeType(), storage.open(reference.storageKey()));
    }

    /**
     * Reads one bounded copy of a note image for variant rendering. The known
     * stored size is checked before reading, and the stream is capped so an
     * oversized or non-image source never buffers more than {@code maxBytes}.
     */
    public Optional<byte[]> readImageBytes(NoteImageReference reference, long maxBytes) {
        StorageService storage = requireStorage();
        try (StorageService.StreamHandle handle = storage.open(reference.storageKey())) {
            if (handle == null || handle.sizeBytes() < 0 || handle.sizeBytes() > maxBytes) {
                return Optional.empty();
            }
            return readBoundedBytes(handle.content(), maxBytes);
        } catch (IOException failure) {
            return Optional.empty();
        }
    }

    private static Optional<byte[]> readBoundedBytes(InputStream input, long maxBytes) throws IOException {
        if (input == null) {
            return Optional.empty();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                return Optional.empty();
            }
            out.write(buffer, 0, read);
        }
        return Optional.of(out.toByteArray());
    }

    private StorageService requireStorage() {
        StorageService service = storageService == null ? null : storageService.getIfAvailable();
        if (service == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Note media storage unavailable");
        }
        return service;
    }

    private static byte[] readNoteImageBytes(MultipartFile file) {
        try (InputStream in = file.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_NOTE_IMAGE_BYTES) {
                    throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException error) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Could not read image upload");
        }
    }

    private static String mimeFromKey(String key) {
        String lower = key.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    private static void registerRollbackDelete(StorageService storage, String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        try {
                            storage.deleteIfExists(key);
                        } catch (RuntimeException | Error ex) {
                            log.warn("Could not delete stored note image {} after transaction rollback", key, ex);
                        }
                    }
                }
            });
        }
    }

    private static void registerCommitDelete(StorageService storage, String key) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        storage.deleteIfExists(key);
                    } catch (RuntimeException | Error ex) {
                        log.warn("Could not delete stored note image {} after transaction commit", key, ex);
                    }
                }
            });
        }
    }

    public record ReportTarget(UUID authorId, String text, int revision) {}

    /** Locks visibility with the caller's report transaction through the evidence write. */
    @Transactional(propagation = Propagation.MANDATORY)
    public ReportTarget reportTarget(UUID viewer, UUID noteId, UUID expectedVersion) {
        requireEnabled();
        UUID author = repository.visible(viewer, noteId, Instant.now(), false)
                .orElseThrow(NotesService::unavailable).authorId();
        if (repository.lockActiveUsers(viewer, author) != 2) {
            throw unavailable();
        }
        // Everyone can report without a contact edge. Lock the existing edges
        // so a Friends or Close friends report cannot race a contact removal.
        repository.lockReciprocalContacts(viewer, author);
        Note note = repository.visible(viewer, noteId, Instant.now(), true)
                .orElseThrow(NotesService::unavailable);
        if (!note.reportVersion().equals(expectedVersion)) {
            throw ApiException.of(ApiErrorCode.NOTE_CONFLICT, "The note was edited. Reopen it before reporting");
        }
        return new ReportTarget(note.authorId(), note.text(), repository.revision(note.id()));
    }

    private void lockActiveFriends(UUID viewer, UUID author) {
        if (viewer.equals(author) || repository.lockActiveUsers(viewer, author) != 2
                || !repository.lockReciprocalContacts(viewer, author)) {
            throw unavailable();
        }
    }

    private void requireEnabled() {
        if (!enabled) {
            throw ApiException.of(ApiErrorCode.NOTES_DISABLED, "Notes are currently unavailable");
        }
    }

    private static ApiException unavailable() {
        return ApiException.of(ApiErrorCode.NOTE_UNAVAILABLE, "This note or contact is unavailable");
    }

    public static String normalize(String raw) {
        String text = raw.strip();
        if (text.isEmpty() || text.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                || cp == '\u2028' || cp == '\u2029')
                || GRAPHEME.matcher(text).results().limit(MAX_GRAPHEMES + 1).count() > MAX_GRAPHEMES) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Enter one line of at most 80 characters");
        }
        return text;
    }
}

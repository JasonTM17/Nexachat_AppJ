package com.nexachat.notes;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.ConversationService;
import com.nexachat.message.MessageService;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.notes.NotesModels.CloseFriend;
import com.nexachat.notes.NotesModels.Feed;
import com.nexachat.notes.NotesModels.Note;
import com.nexachat.notes.NotesModels.Reply;
import com.nexachat.notes.NotesModels.ReplyRequest;
import com.nexachat.notes.NotesModels.SaveRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class NotesService {
    private static final Duration LIFETIME = Duration.ofHours(24);
    private static final int MAX_GRAPHEMES = 80;
    private static final Pattern GRAPHEME = Pattern.compile("\\X");

    private final NotesRepository repository;
    private final ConversationService conversations;
    private final MessageService messages;
    private final boolean enabled;

    public NotesService(NotesRepository repository, ConversationService conversations,
                        MessageService messages, @Value("${nexachat.notes.enabled:true}") boolean enabled) {
        this.repository = repository;
        this.conversations = conversations;
        this.messages = messages;
        this.enabled = enabled;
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
        int changed = request.noteId() == null
                ? repository.create(viewer, UUID.randomUUID(), text, request.audience(), now, now.plus(LIFETIME))
                : repository.edit(viewer, request.noteId(), request.expectedRevision(), text, request.audience(), now);
        if (changed != 1) {
            throw ApiException.of(ApiErrorCode.NOTE_CONFLICT, "Your note changed. Refresh and try again");
        }
        return repository.own(viewer, now).orElseThrow(NotesService::unavailable);
    }

    @Transactional
    public void delete(UUID viewer, UUID noteId) {
        requireEnabled();
        if (repository.lockActiveUsers(viewer, viewer) != 1
                || repository.delete(viewer, noteId, Instant.now()) != 1) {
            throw unavailable();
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
        return new Reply(conversationId, sent.message().id());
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

    static String normalize(String raw) {
        String text = raw.strip();
        if (text.isEmpty() || text.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                || cp == '\u2028' || cp == '\u2029')
                || GRAPHEME.matcher(text).results().limit(MAX_GRAPHEMES + 1).count() > MAX_GRAPHEMES) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Enter one line of at most 80 characters");
        }
        return text;
    }
}

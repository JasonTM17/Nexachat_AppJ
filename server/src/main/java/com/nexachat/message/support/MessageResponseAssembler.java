package com.nexachat.message.support;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.e2ee.support.E2eeEnvelopes;
import com.nexachat.message.dto.AttachmentResponse;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.MessageMentionResponse;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionView;
import com.nexachat.message.dto.ReplyRefResponse;
import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.MessageSidecarSnapshot;
import com.nexachat.message.dto.MessageSidecarSnapshot.AttachmentRow;
import com.nexachat.message.dto.ReplyRefRow;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageMentionRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.MessageSidecarRepository;
/**
 * Builds wire projections in the caller's transaction. Only shared realtime
 * frames defer reply admission checks to per-recipient delivery.
 */
public final class MessageResponseAssembler {
    private enum Audience {
        BROADCAST, VIEWER, SYNC
    }

    private final MessageRepository messageRepository;
    private final MessageAttachmentRepository attachmentRepository;
    private final MessageReactionRepository reactionRepository;
    private final MessageMentionRepository mentionRepository;
    private final StorageService storageService;
    private final Clock clock;
    /** Installed by Spring wiring; isolated unit tests without JDBC keep the repository path. */
    private volatile MessageSidecarRepository sidecarRepository;

    public MessageResponseAssembler(MessageRepository messageRepository,
                             MessageAttachmentRepository attachmentRepository,
                             MessageReactionRepository reactionRepository,
                             MessageMentionRepository mentionRepository,
                             StorageService storageService, Clock clock) {
        this.messageRepository = messageRepository;
        this.attachmentRepository = attachmentRepository;
        this.reactionRepository = reactionRepository;
        this.mentionRepository = mentionRepository;
        this.storageService = storageService;
        this.clock = clock;
    }

    public void setSidecarRepository(MessageSidecarRepository sidecarRepository) {
        this.sidecarRepository = sidecarRepository;
    }

    public MessageResponse forBroadcast(MessageRow row) {
        return assemble(List.of(row), row.senderId(), Audience.BROADCAST).get(0);
    }

    public MessageResponse forViewer(MessageRow row, UUID viewerId) {
        return assemble(List.of(row), viewerId, Audience.VIEWER).get(0);
    }

    public List<MessageResponse> forPage(List<MessageRow> rows, UUID viewerId) {
        return assemble(rows, viewerId, Audience.SYNC);
    }

    private List<MessageResponse> assemble(List<MessageRow> rows, UUID viewerId, Audience audience) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> messageIds = rows.stream().map(MessageRow::id).toList();
        // Read-only page hydration uses one sidecar statement; single-message write
        // paths keep the entity repositories so pending attachment bindings flush first.
        if (audience == Audience.SYNC && sidecarRepository != null) {
            return assembleFromSnapshot(rows, viewerId, sidecarRepository.load(messageIds));
        }
        Map<UUID, List<AttachmentResponse>> attachmentsByMessage =
                attachmentRepository.findByMessage_IdIn(messageIds).stream()
                        .collect(Collectors.groupingBy(
                                attachment -> attachment.getMessage().getId(),
                                Collectors.mapping(this::toAttachmentResponse, Collectors.toList())));
        Map<UUID, List<ReactionView>> reactionsByMessage =
                reactionsByMessage(viewerId, reactionRepository.findRowsByMessageIdIn(messageIds));
        Map<UUID, List<MessageMentionResponse>> mentionsByMessage = mentionRepository == null
                ? Map.of() : mentionRepository.findByMessageIds(messageIds);
        return finish(rows, viewerId, audience, attachmentsByMessage, reactionsByMessage, mentionsByMessage, () -> {
            Map<UUID, MessageE2eeRow> e2eeById = new HashMap<>();
            for (MessageE2eeRow e2eeRow : messageRepository.findE2eeByIdIn(messageIds)) {
                e2eeById.put(e2eeRow.id(), e2eeRow);
            }
            return e2eeById;
        });
    }

    private List<MessageResponse> assembleFromSnapshot(List<MessageRow> rows, UUID viewerId,
                                                       MessageSidecarSnapshot sidecars) {
        Map<UUID, List<AttachmentResponse>> attachmentsByMessage = new HashMap<>();
        sidecars.attachmentsByMessage().forEach((messageId, attachments) -> attachmentsByMessage.put(
                messageId, attachments.stream().map(this::toAttachmentResponse).toList()));
        Map<UUID, List<ReactionView>> reactionsByMessage = reactionsByMessage(viewerId, sidecars.reactions());
        return finish(rows, viewerId, Audience.SYNC, attachmentsByMessage, reactionsByMessage,
                sidecars.mentionsByMessage(), sidecars::e2eeByMessage);
    }

    private List<MessageResponse> finish(List<MessageRow> rows, UUID viewerId, Audience audience,
                                         Map<UUID, List<AttachmentResponse>> attachmentsByMessage,
                                         Map<UUID, List<ReactionView>> reactionsByMessage,
                                         Map<UUID, List<MessageMentionResponse>> mentionsByMessage,
                                         Supplier<Map<UUID, MessageE2eeRow>> e2eeByMessage) {
        Map<UUID, ReplyRefResponse> replyRefsById = replyRefsById(rows.stream()
                .map(MessageRow::replyToId)
                .filter(Objects::nonNull)
                .toList(), viewerId, audience != Audience.BROADCAST);
        Map<UUID, MessageE2eeRow> e2eeById = e2eeByMessage.get();
        return rows.stream()
                .map(row -> toResponse(row,
                        attachmentsByMessage.getOrDefault(row.id(), List.of()),
                        reactionsByMessage.getOrDefault(row.id(), List.of()),
                        row.replyToId() == null ? null : replyRefsById.get(row.replyToId()),
                        mentionsByMessage.getOrDefault(row.id(), List.of()),
                        e2eeById.get(row.id()), audience == Audience.SYNC))
                .toList();
    }

    private static MessageResponse toResponse(MessageRow row,
                                              List<AttachmentResponse> attachments,
                                              List<ReactionView> reactions,
                                              ReplyRefResponse replyTo,
                                              List<MessageMentionResponse> mentions,
                                              MessageE2eeRow e2ee,
                                              boolean sync) {
        boolean deleted = row.deletedAt() != null;
        return new MessageResponse(
                row.id(), row.conversationId(), row.seq(), row.senderId(), row.senderDisplayName(),
                row.type().name(), deleted ? null : row.content(), row.clientMessageId(),
                sync && replyTo == null ? null : row.replyToId(),
                replyTo, deleted ? List.of() : attachments, deleted ? List.of() : reactions,
                row.createdAt(), row.editedAt(), row.deletedAt(), deleted ? List.of() : mentions,
                !deleted && row.mentionAll(), row.changeVersion(), row.generation(),
                e2ee == null ? null : e2ee.encryption(),
                e2ee == null || deleted ? null : E2eeEnvelopes.parse(e2ee.e2eeEnvelopes()),
                row.expiresAt());
    }

    /**
     * One IN query → per-message emoji summaries, ordered by emoji for a
     * stable wire array. {@code byMe} is computed against {@code viewerId}.
     */
    private Map<UUID, List<ReactionView>> reactionsByMessage(UUID viewerId, Collection<ReactionRow> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Map<String, List<UUID>>> grouped = new LinkedHashMap<>();
        for (ReactionRow row : rows) {
            grouped.computeIfAbsent(row.messageId(), k -> new TreeMap<>())
                    .computeIfAbsent(row.emoji(), k -> new ArrayList<>())
                    .add(row.userId());
        }
        Map<UUID, List<ReactionView>> result = new LinkedHashMap<>();
        grouped.forEach((messageId, byEmoji) -> result.put(messageId,
                byEmoji.entrySet().stream()
                        .map(e -> new ReactionView(
                                e.getKey(), e.getValue().size(), e.getValue().contains(viewerId)))
                        .toList()));
        return result;
    }

    /**
     * One IN query → reply-target previews. A soft-deleted target keeps its
     * id and sender but loses its content ({@code deleted=true} renders the
     * "Tin nhắn đã bị xóa" placeholder — plan §9.3.6).
     *
     * <p>Every read model is admission-scoped: a target the viewer was not a
     * member for is dropped, the same strip the realtime fan-out applies per
     * recipient. Shared broadcast frames cannot encode one admission answer
     * per recipient, so {@link #forBroadcast} passes
     * {@code scopeToViewer=false} and lets delivery filter instead.
     */
    private Map<UUID, ReplyRefResponse> replyRefsById(Collection<UUID> replyToIds, UUID viewerId,
                                                    boolean scopeToViewer) {
        if (replyToIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, ReplyRefResponse> result = new LinkedHashMap<>();
        List<ReplyRefRow> refs = scopeToViewer
                ? messageRepository.findAdmittedReplyRefsByIdIn(viewerId, replyToIds)
                : messageRepository.findReplyRefsByIdIn(replyToIds);
        for (ReplyRefRow row : refs) {
            // An expired target previews as deleted even before the purge lands.
            boolean deleted = row.deletedAt() != null
                    || (row.expiresAt() != null && !row.expiresAt().isAfter(clock.instant()));
            boolean encrypted = row.encryption() != null;
            result.put(row.id(), new ReplyRefResponse(
                    row.id(), row.senderId(), row.senderDisplayName(), row.type().name(),
                    deleted || encrypted ? null : row.content(), deleted, row.createdAt(), encrypted));
        }
        return result;
    }

    private AttachmentResponse toAttachmentResponse(MessageAttachment attachment) {
        return new AttachmentResponse(
                attachment.getId(),
                storageService.resolveUrl(attachment.getStorageKey()),
                attachment.getOriginalName(),
                attachment.getMimeType(),
                attachment.getSizeBytes(),
                attachment.getWidth(),
                attachment.getHeight(),
                attachment.getDurationMs(),
                attachment.getBlurHash());
    }

    private AttachmentResponse toAttachmentResponse(AttachmentRow attachment) {
        return new AttachmentResponse(
                attachment.id(),
                storageService.resolveUrl(attachment.storageKey()),
                attachment.originalName(),
                attachment.mimeType(),
                attachment.sizeBytes(),
                attachment.width(),
                attachment.height(),
                attachment.durationMs(),
                attachment.blurHash());
    }
}

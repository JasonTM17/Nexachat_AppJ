package com.nexachat.conversation;

import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.conversation.dto.InboxMemberView;
import com.nexachat.conversation.dto.UnreadCountRow;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.MessageRepository;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.presence.PresenceService;
import com.nexachat.streak.StreakService;
import com.nexachat.summary.ConversationAiOptOuts;
import com.nexachat.label.InboxLabelReader;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Inbox read model for {@code GET /conversations}: three batched queries —
 * member rows ordered by the caller's {@code pinned} flag and then
 * {@code lastMessageSeq DESC}, member views for all conversations, unread
 * counts grouped per conversation — plus one IN query for the last-message
 * rows. No N+1 (plan §9.3.7).
 *
 * <p>The optional {@code archived} filter selects the default (non-archived)
 * view or the archived view; omitting it means "not archived", which keeps
 * archived conversations out of the inbox clients already know how to page.
 * The keyset cursor carries the pinned rank so a page boundary inside the
 * pinned group stays stable.
 */
@Service
public class InboxService {

    /** Preview length for {@code contentSnippet}. */
    static final int SNIPPET_LENGTH = 80;
    static final int DEFAULT_INBOX_PAGE_LIMIT = 50;
    static final int MAX_INBOX_PAGE_LIMIT = 200;

    public record InboxPage(List<InboxEntry> items, String nextCursor) {
    }

    private record Cursor(boolean pinned, long lastMessageSeq, Instant createdAt,
                          UUID conversationId) {
    }

    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final PresenceService presenceService;
    private final ConversationAiOptOuts aiOptOuts;
    private final InboxLabelReader labelReader;
    private final Clock clock;
    private final UserBlockRepository blockRepository;
    /** Optional: absent in database-less test profiles and legacy unit-test wiring. */
    private StreakService streakService;
    /** Optional: resolved when wired by Spring or test helper for reciprocal {@code showSeen} gating. */
    private UserRepository userRepository;
    /** Optional: batched live group-call snapshots for GROUP rows in the inbox. */
    private GroupCallActiveReader groupCallActiveReader;

    @Autowired
    public InboxService(ConversationMemberRepository memberRepository,
                        MessageRepository messageRepository,
                        PresenceService presenceService,
                        ConversationAiOptOuts aiOptOuts,
                        InboxLabelReader labelReader,
                        UserBlockRepository blockRepository) {
        this(memberRepository, messageRepository, presenceService, aiOptOuts, labelReader,
                Clock.systemUTC(), blockRepository);
    }

    InboxService(ConversationMemberRepository memberRepository,
                 MessageRepository messageRepository,
                 PresenceService presenceService,
                 Clock clock) {
        this(memberRepository, messageRepository, presenceService, ConversationAiOptOuts.none(),
                (userId, conversationIds) -> Map.of(), clock, null);
    }

    InboxService(ConversationMemberRepository memberRepository,
                 MessageRepository messageRepository,
                 PresenceService presenceService,
                 ConversationAiOptOuts aiOptOuts,
                 InboxLabelReader labelReader,
                 Clock clock,
                 UserBlockRepository blockRepository) {
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.presenceService = presenceService;
        this.aiOptOuts = aiOptOuts;
        this.labelReader = labelReader;
        this.clock = clock;
        this.blockRepository = blockRepository;
    }

    @Autowired(required = false)
    void setStreakService(StreakService streakService) {
        this.streakService = streakService;
    }

    @Autowired(required = false)
    void setUserRepository(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Autowired(required = false)
    void setGroupCallActiveReader(GroupCallActiveReader groupCallActiveReader) {
        this.groupCallActiveReader = groupCallActiveReader;
    }

    @Transactional(readOnly = true)
    public List<InboxEntry> listInbox(UUID userId, Boolean archived) {
        List<InboxConversationRow> rows =
                memberRepository.findInboxConversations(userId, archivedFilter(archived));
        List<InboxConversationRow> bounded = rows.size() > DEFAULT_INBOX_PAGE_LIMIT
                ? rows.subList(0, DEFAULT_INBOX_PAGE_LIMIT) : rows;
        return toEntries(userId, bounded);
    }

    @Transactional(readOnly = true)
    public List<InboxEntry> listInbox(UUID userId, Boolean archived, UUID labelId) {
        if (labelId == null) {
            return listInbox(userId, archived);
        }
        List<InboxConversationRow> rows = memberRepository.findInboxConversationsByLabel(
                userId, archivedFilter(archived), labelId);
        List<InboxConversationRow> bounded = rows.size() > DEFAULT_INBOX_PAGE_LIMIT
                ? rows.subList(0, DEFAULT_INBOX_PAGE_LIMIT) : rows;
        return toEntries(userId, bounded);
    }

    /**
     * Keyset pagination with safe default cap ({@link #DEFAULT_INBOX_PAGE_LIMIT} = 50)
     * when {@code limit} is omitted so HTTP inbox queries remain bounded even for accounts
     * with thousands of threads while preserving the legacy JSON array body.
     */
    @Transactional(readOnly = true)
    public InboxPage listInbox(UUID userId, Integer limit, String cursorToken, Boolean archived) {
        return listInbox(userId, limit, cursorToken, archived, null);
    }

    @Transactional(readOnly = true)
    public InboxPage listInbox(UUID userId, Integer limit, String cursorToken,
                               Boolean archived, UUID labelId) {
        boolean includeArchived = archivedFilter(archived);
        Cursor cursor = cursorToken == null ? null : decodeCursor(cursorToken);
        int pageSize = limit != null
                ? normalizeLimit(limit)
                : (cursor != null ? MAX_INBOX_PAGE_LIMIT : DEFAULT_INBOX_PAGE_LIMIT);
        List<InboxConversationRow> rows = labelId == null
                ? memberRepository.findInboxConversationsPage(
                        userId, cursor == null ? null : cursor.pinned(),
                        cursor == null ? null : cursor.lastMessageSeq(),
                        cursor == null ? null : cursor.createdAt(),
                        cursor == null ? null : cursor.conversationId(),
                        includeArchived, PageRequest.of(0, pageSize + 1))
                : memberRepository.findInboxConversationsPageByLabel(
                        userId, cursor == null ? null : cursor.pinned(),
                        cursor == null ? null : cursor.lastMessageSeq(),
                        cursor == null ? null : cursor.createdAt(),
                        cursor == null ? null : cursor.conversationId(),
                        includeArchived, labelId, PageRequest.of(0, pageSize + 1));
        boolean hasMore = rows.size() > pageSize;
        List<InboxConversationRow> page = hasMore ? rows.subList(0, pageSize) : rows;
        String nextCursor = hasMore && !page.isEmpty()
                ? encodeCursor(page.get(page.size() - 1))
                : null;
        return new InboxPage(toEntries(userId, page), nextCursor);
    }

    /** An omitted filter means the default (non-archived) inbox view. */
    private static boolean archivedFilter(Boolean archived) {
        return Boolean.TRUE.equals(archived);
    }

    private List<InboxEntry> toEntries(UUID userId, List<InboxConversationRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<UUID> conversationIds = rows.stream().map(InboxConversationRow::id).toList();

        List<InboxMemberView> memberViews = memberRepository.findInboxMemberViews(conversationIds);
        // V38: members with a block edge to the viewer show no avatar — same
        // "profile hidden" treatment presence gets, applied where a 1:1 row
        // makes the pair visible (direct peers and group member lists).
        Set<UUID> hiddenAvatars = blockRepository == null ? Set.of()
                : new java.util.HashSet<>(blockRepository.findRelatedIdsEitherDirection(
                        userId, memberViews.stream().map(InboxMemberView::userId).toList()));
        Map<UUID, List<InboxMemberView>> memberViewsByConversation = memberViews.stream()
                .collect(Collectors.groupingBy(InboxMemberView::conversationId));
        boolean callerShowsSeen = memberViews.stream()
                .filter(view -> view.userId().equals(userId))
                .map(InboxMemberView::showSeen)
                .findFirst()
                .orElseGet(() -> userRepository == null
                        || userRepository.findShowSeenById(userId).orElse(true));

        List<UUID> lastMessageIds = rows.stream()
                .map(InboxConversationRow::lastMessageId)
                .filter(java.util.Objects::nonNull)
                .toList();
        Map<UUID, MessageRow> lastMessageById = lastMessageIds.isEmpty()
                ? Map.of()
                : messageRepository.findRowsByIdIn(lastMessageIds).stream()
                        .collect(Collectors.toMap(MessageRow::id, row -> row));
        Set<UUID> encryptedLastMessageIds = lastMessageIds.isEmpty()
                ? Set.of()
                : messageRepository.findEncryptedIdsByIdIn(lastMessageIds);

        Map<UUID, Long> unreadByConversation =
                memberRepository.countUnreadByConversation(userId, conversationIds).stream()
                        .collect(Collectors.toMap(
                                UnreadCountRow::conversationId, UnreadCountRow::unreadCount));
        // Presence and conversation streaks are DIRECT-only projections. Do not
        // query them for group-only pages, or send group ids to their readers.
        List<UUID> directConversationIds = rows.stream()
                .filter(row -> row.type() == Conversation.Type.DIRECT)
                .map(InboxConversationRow::id)
                .toList();
        List<UUID> groupConversationIds = rows.stream()
                .filter(row -> row.type() == Conversation.Type.GROUP)
                .map(InboxConversationRow::id)
                .toList();
        Map<UUID, InboxEntry.PeerPresence> peerPresenceByConversation =
                directConversationIds.isEmpty() ? Map.of()
                        : presenceService.peerPresence(userId, directConversationIds);
        Map<UUID, GroupCallActiveReader.Snapshot> activeCallsByConversation =
                groupCallActiveReader == null || groupConversationIds.isEmpty()
                        ? Map.of()
                        : groupCallActiveReader.findActiveCalls(userId, groupConversationIds);
        Map<UUID, List<UUID>> labelsByConversation =
                labelReader.findInboxLabelIds(userId, conversationIds);

        Set<UUID> optedOutConversations = aiOptOuts.optedOutConversationIds(userId);
        // One batched read for the page; only DIRECT chats ever have a row.
        Map<UUID, StreakService.InboxStreak> streaks = streakService == null || directConversationIds.isEmpty()
                ? Map.of() : streakService.inboxStreaks(directConversationIds);
        Instant now = clock.instant();
        return rows.stream()
                .map(row -> {
                    // A mute whose instant has passed is not muted any more; the
                    // expiry is lazy so no sweep job has to clear the flag.
                    boolean muted = row.muted()
                            && (row.mutedUntil() == null || row.mutedUntil().isAfter(now));
                    MessageRow last = row.lastMessageId() == null
                            ? null
                            : lastMessageById.get(row.lastMessageId());
                    // Admission invariant: the denormalized last-message pointer is
                    // conversation-wide, so a member admitted after it was sent gets
                    // an empty preview — the newest message then predates their
                    // joinedAt and no message can be admitted at all.
                    if (last != null && last.createdAt().isBefore(row.joinedAt())) {
                        last = null;
                    }
                    boolean lastEncrypted = last != null
                            && encryptedLastMessageIds.contains(last.id());
                    // An expired-but-unpurged last message previews exactly like
                    // a recall tombstone — never its body.
                    boolean lastExpired = last != null && last.deletedAt() == null
                            && last.expiresAt() != null && !last.expiresAt().isAfter(now);
                    List<InboxMemberView> convMemberViews =
                            memberViewsByConversation.getOrDefault(row.id(), List.of());
                    List<InboxEntry.Member> convMembers = convMemberViews.stream()
                            .map(view -> toMember(view, hiddenAvatars))
                            .toList();
                    long peerDeliveredSeq = 0L;
                    long peerReadSeq = 0L;
                    for (InboxMemberView mv : convMemberViews) {
                        if (mv.userId().equals(userId) || hiddenAvatars.contains(mv.userId())) {
                            continue;
                        }
                        if (mv.lastDeliveredSeq() > peerDeliveredSeq) {
                            peerDeliveredSeq = mv.lastDeliveredSeq();
                        }
                        if (callerShowsSeen && mv.showSeen() && mv.lastReadSeq() > peerReadSeq) {
                            peerReadSeq = mv.lastReadSeq();
                        }
                    }
                    GroupCallActiveReader.Snapshot activeCall =
                            activeCallsByConversation.get(row.id());
                    return new InboxEntry(
                            row.id(),
                            row.type().name(),
                            row.title(),
                            row.avatarUrl(),
                            convMembers,
                            toLastMessage(last, lastEncrypted && !lastExpired, lastExpired),
                            unreadByConversation.getOrDefault(row.id(), 0L),
                            row.lastReadSeq(),
                            row.type() == com.nexachat.conversation.Conversation.Type.DIRECT
                                    ? peerPresenceByConversation.get(row.id()) : null,
                            muted,
                            muted ? row.mutedUntil() : null,
                            row.archived(),
                            optedOutConversations.contains(row.id()),
                            row.pinned(),
                            row.pinned() ? row.pinnedAt() : null,
                            labelsByConversation.getOrDefault(row.id(), List.of()),
                            lastEncrypted, row.e2eeEnabled(),
                            row.disappearingSeconds() == null ? 0 : row.disappearingSeconds(),
                            streaks.containsKey(row.id()) ? streaks.get(row.id()).count() : 0,
                            streaks.containsKey(row.id()) && streaks.get(row.id()).atRisk(),
                            row.wallpaperKey(),
                            row.wallpaperDim(),
                            peerReadSeq,
                            peerDeliveredSeq,
                            activeCall != null ? activeCall.participants() : 0,
                            activeCall != null && activeCall.video());
                })
                .toList();
    }

    private static int normalizeLimit(int limit) {
        return limit < 1 ? 1 : Math.min(limit, MAX_INBOX_PAGE_LIMIT);
    }

    private static String encodeCursor(InboxConversationRow row) {
        long sortSeq = Objects.requireNonNullElse(row.lastMessageSeq(), 0L);
        String value = "v2|" + (row.pinned() ? "1" : "0") + "|" + sortSeq + "|"
                + row.createdAt() + "|" + row.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String token) {
        try {
            String value = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] fields = value.split("\\|", -1);
            if (fields.length == 4 && "v1".equals(fields[0])) {
                // Legacy cursor from before pins existed: it can only have
                // pointed into the unpinned part of the activity order.
                long seq = Long.parseLong(fields[1]);
                Instant createdAt = Instant.parse(fields[2]);
                UUID conversationId = UUID.fromString(fields[3]);
                if (seq < 0) {
                    throw new IllegalArgumentException("invalid cursor sequence");
                }
                return new Cursor(false, seq, createdAt, conversationId);
            }
            if (fields.length != 5 || !"v2".equals(fields[0])
                    || !("0".equals(fields[1]) || "1".equals(fields[1]))) {
                throw new IllegalArgumentException("invalid cursor version");
            }
            boolean pinned = "1".equals(fields[1]);
            long seq = Long.parseLong(fields[2]);
            Instant createdAt = Instant.parse(fields[3]);
            UUID conversationId = UUID.fromString(fields[4]);
            if (seq < 0) {
                throw new IllegalArgumentException("invalid cursor sequence");
            }
            return new Cursor(pinned, seq, createdAt, conversationId);
        } catch (RuntimeException ex) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid inbox cursor");
        }
    }

    private static InboxEntry.Member toMember(InboxMemberView view, Set<UUID> hiddenAvatars) {
        return new InboxEntry.Member(
                view.userId(), view.displayName(),
                hiddenAvatars.contains(view.userId()) ? null : view.avatarUrl(),
                view.role().name());
    }

    private static InboxEntry.LastMessage toLastMessage(MessageRow row, boolean encrypted,
                                                        boolean expired) {
        if (row == null) {
            return null;
        }
        Instant deletedAt = row.deletedAt() != null ? row.deletedAt()
                : expired ? row.expiresAt() : null;
        return new InboxEntry.LastMessage(
                row.seq(), row.type().name(), encrypted || expired ? null : snippet(row.content()),
                row.senderId(), row.createdAt(), deletedAt);
    }

    private static String snippet(String content) {
        if (content == null) {
            return null;
        }
        if (content.length() <= SNIPPET_LENGTH) {
            return content;
        }
        return com.nexachat.common.TextTruncation.truncateUtf16Safe(content, SNIPPET_LENGTH) + "…";
    }
}

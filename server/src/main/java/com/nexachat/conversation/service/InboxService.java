package com.nexachat.conversation.service;

import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.conversation.dto.InboxLastMessageRow;
import com.nexachat.conversation.dto.InboxMemberHydration;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.presence.dto.DirectPeerPresenceRow;
import com.nexachat.presence.service.PresenceService;
import com.nexachat.streak.service.StreakService;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.InboxHydrationRepository;
/**
 * Inbox read model for {@code GET /conversations}: one page query for the
 * conversation rows plus one hydration query for every member (with unread
 * counts, blocks, labels, AI opt-outs and direct-peer presence columns), one
 * batched IN query for last-message previews (including the encryption flag),
 * and at most the batched group-call snapshot and streak readers when the page
 * carries GROUP or DIRECT rows respectively — five statements worst-case,
 * down from twelve serial round trips. No N+1 (plan §9.3.7).
 *
 * <p>The optional {@code archived} filter selects the default (non-archived)
 * view or the archived view; omitting it means "not archived", which keeps
 * archived conversations out of inbox clients already know how to page.
 * The keyset cursor carries the pinned rank so a page boundary inside the
 * pinned group stays stable.
 */
@Service
public class InboxService {

    /** Preview length for {@code contentSnippet}. */
    public static final int SNIPPET_LENGTH = 80;
    public static final int DEFAULT_INBOX_PAGE_LIMIT = 50;
    public static final int MAX_INBOX_PAGE_LIMIT = 200;

    public record InboxPage(List<InboxEntry> items, String nextCursor) {
    }

    private record Cursor(boolean pinned, long lastMessageSeq, Instant createdAt,
                          UUID conversationId) {
    }

    private final ConversationMemberRepository memberRepository;
    private final InboxHydrationRepository hydrationRepository;
    private final PresenceService presenceService;
    private final Clock clock;
    /** Optional: absent in database-less test profiles and legacy unit-test wiring. */
    private StreakService streakService;
    /** Optional: resolved when wired by Spring or test helper for reciprocal {@code showSeen} gating. */
    private UserRepository userRepository;
    /** Optional: batched live group-call snapshots for GROUP rows in the inbox. */
    private GroupCallActiveReader groupCallActiveReader;

    @Autowired
    public InboxService(ConversationMemberRepository memberRepository,
                        InboxHydrationRepository hydrationRepository,
                        PresenceService presenceService) {
        this(memberRepository, hydrationRepository, presenceService, Clock.systemUTC());
    }

    public InboxService(ConversationMemberRepository memberRepository,
                 InboxHydrationRepository hydrationRepository,
                 PresenceService presenceService,
                 Clock clock) {
        this.memberRepository = memberRepository;
        this.hydrationRepository = hydrationRepository;
        this.presenceService = presenceService;
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setStreakService(StreakService streakService) {
        this.streakService = streakService;
    }

    @Autowired(required = false)
    public void setUserRepository(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Autowired(required = false)
    public void setGroupCallActiveReader(GroupCallActiveReader groupCallActiveReader) {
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

        // One query hydrates every member plus the per-conversation projections:
        // unread counts (admission/expiry/suppression rules), the caller's
        // private labels and AI opt-out flag, either-direction block edges and
        // the direct-peer presence columns. V38: members with a block edge to
        // the viewer show no avatar — same "profile hidden" treatment presence
        // gets, applied where a 1:1 row makes the pair visible (direct peers
        // and group member lists).
        List<InboxMemberHydration> hydration =
                hydrationRepository.findMemberHydration(userId, conversationIds);
        Map<UUID, List<InboxMemberHydration>> memberViewsByConversation = new HashMap<>();
        Set<UUID> hiddenAvatars = new HashSet<>();
        Map<UUID, Long> unreadByConversation = new HashMap<>();
        Map<UUID, List<UUID>> labelsByConversation = new HashMap<>();
        Set<UUID> optedOutConversations = new HashSet<>();
        List<DirectPeerPresenceRow> directPeerRows = new ArrayList<>();
        boolean callerShowsSeen = false;
        boolean callerSeenResolved = false;
        for (InboxMemberHydration view : hydration) {
            UUID conversationId = view.conversationId();
            memberViewsByConversation.computeIfAbsent(conversationId, ignored -> new ArrayList<>())
                    .add(view);
            if (view.blocked()) {
                hiddenAvatars.add(view.userId());
            }
            unreadByConversation.put(conversationId, view.unreadCount());
            labelsByConversation.put(conversationId, view.labelIds());
            if (view.aiOptOut()) {
                optedOutConversations.add(conversationId);
            }
            if (view.conversationType() == Conversation.Type.DIRECT
                    && !view.userId().equals(userId)) {
                directPeerRows.add(new DirectPeerPresenceRow(
                        conversationId, view.userId(), view.showPresence(), view.lastSeenAt()));
            }
            if (view.userId().equals(userId) && !callerSeenResolved) {
                callerShowsSeen = view.showSeen();
                callerSeenResolved = true;
            }
        }
        if (!callerSeenResolved) {
            callerShowsSeen = userRepository == null
                    || userRepository.findShowSeenById(userId).orElse(true);
        }

        List<UUID> lastMessageIds = rows.stream()
                .map(InboxConversationRow::lastMessageId)
                .filter(Objects::nonNull)
                .toList();
        Map<UUID, InboxLastMessageRow> lastMessageById = lastMessageIds.isEmpty()
                ? Map.of()
                : hydrationRepository.findLastMessages(lastMessageIds).stream()
                        .collect(Collectors.toMap(InboxLastMessageRow::id, row -> row));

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
                        : presenceService.peerPresenceFromRows(directPeerRows, hiddenAvatars);
        Map<UUID, GroupCallActiveReader.Snapshot> activeCallsByConversation =
                groupCallActiveReader == null || groupConversationIds.isEmpty()
                        ? Map.of()
                        : groupCallActiveReader.findActiveCalls(userId, groupConversationIds);

        // One batched read for the page; only DIRECT chats ever have a row.
        Map<UUID, StreakService.InboxStreak> streaks = streakService == null || directConversationIds.isEmpty()
                ? Map.of() : streakService.inboxStreaks(directConversationIds);
        Instant now = clock.instant();
        boolean showsSeen = callerShowsSeen;
        return rows.stream()
                .map(row -> {
                    // A mute whose instant has passed is not muted any more; the
                    // expiry is lazy so no sweep job has to clear the flag.
                    boolean muted = row.muted()
                            && (row.mutedUntil() == null || row.mutedUntil().isAfter(now));
                    InboxLastMessageRow last = row.lastMessageId() == null
                            ? null
                            : lastMessageById.get(row.lastMessageId());
                    // Admission invariant: the denormalized last-message pointer is
                    // conversation-wide, so a member admitted after it was sent gets
                    // an empty preview — the newest message then predates their
                    // joinedAt and no message can be admitted at all.
                    if (last != null && last.createdAt().isBefore(row.joinedAt())) {
                        last = null;
                    }
                    boolean lastEncrypted = last != null && last.encrypted();
                    // An expired-but-unpurged last message previews exactly like
                    // a recall tombstone — never its body.
                    boolean lastExpired = last != null && last.deletedAt() == null
                            && last.expiresAt() != null && !last.expiresAt().isAfter(now);
                    List<InboxMemberHydration> convMemberViews =
                            memberViewsByConversation.getOrDefault(row.id(), List.of());
                    List<InboxEntry.Member> convMembers = convMemberViews.stream()
                            .map(view -> toMember(view, userId, showsSeen, hiddenAvatars))
                            .toList();
                    long peerDeliveredSeq = 0L;
                    long peerReadSeq = 0L;
                    for (InboxMemberHydration mv : convMemberViews) {
                        if (mv.userId().equals(userId) || hiddenAvatars.contains(mv.userId())) {
                            continue;
                        }
                        if (mv.lastDeliveredSeq() > peerDeliveredSeq) {
                            peerDeliveredSeq = mv.lastDeliveredSeq();
                        }
                        if (showsSeen && mv.showSeen() && mv.lastReadSeq() > peerReadSeq) {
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
                            row.type() == com.nexachat.conversation.entity.Conversation.Type.DIRECT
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

    private static InboxEntry.Member toMember(InboxMemberHydration view, UUID callerId,
                                              boolean callerShowsSeen, Set<UUID> hiddenAvatars) {
        boolean self = view.userId().equals(callerId);
        boolean hidden = hiddenAvatars.contains(view.userId());
        // Mirror the peerReadSeq/peerDeliveredSeq privacy loop: delivery hides
        // only for self/blocks; read additionally requires reciprocal showSeen.
        Long lastDeliveredSeq = self || hidden ? null : view.lastDeliveredSeq();
        Long lastReadSeq = self || hidden || !callerShowsSeen || !view.showSeen()
                ? null : view.lastReadSeq();
        return new InboxEntry.Member(
                view.userId(), view.displayName(),
                hidden ? null : view.avatarUrl(),
                view.role().name(),
                lastReadSeq, lastDeliveredSeq);
    }

    private static InboxEntry.LastMessage toLastMessage(InboxLastMessageRow row, boolean encrypted,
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
        return com.nexachat.common.util.TextTruncation.truncateUtf16Safe(content, SNIPPET_LENGTH) + "…";
    }
}

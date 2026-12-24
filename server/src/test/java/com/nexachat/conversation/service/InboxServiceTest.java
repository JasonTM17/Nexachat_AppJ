package com.nexachat.conversation.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.conversation.dto.InboxLastMessageRow;
import com.nexachat.conversation.dto.InboxMemberHydration;
import com.nexachat.message.entity.Message;
import com.nexachat.presence.service.PresenceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.InboxHydrationRepository;
@ExtendWith(MockitoExtension.class)
public class InboxServiceTest {

    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private InboxHydrationRepository hydrationRepository;
    @Mock
    private PresenceService presenceService;

    private InboxService inboxService;

    private final UUID userId = UUID.randomUUID();
    private final UUID partnerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        inboxService = new InboxService(memberRepository, hydrationRepository, presenceService,
                Clock.fixed(Instant.parse("2026-11-09T10:00:00Z"), ZoneOffset.UTC));
        org.mockito.Mockito.lenient()
                .when(hydrationRepository.findMemberHydration(any(UUID.class), anyCollection()))
                .thenReturn(List.of());
        org.mockito.Mockito.lenient()
                .when(hydrationRepository.findLastMessages(anyCollection()))
                .thenReturn(List.of());
        org.mockito.Mockito.lenient()
                .when(presenceService.peerPresenceFromRows(anyCollection(), anyCollection()))
                .thenReturn(Map.of());
    }

    private static InboxConversationRow row(UUID id, Long lastSeq, boolean muted,
                                            Instant mutedUntil, boolean archived) {
        return new InboxConversationRow(
                id, Conversation.Type.DIRECT, null, null, null, lastSeq,
                Instant.parse("2026-01-02T03:04:05Z"), 0L, muted, mutedUntil, archived,
                false, null);
    }

    private static InboxConversationRow pinnedRow(UUID id, Long lastSeq, Instant pinnedAt) {
        return new InboxConversationRow(
                id, Conversation.Type.DIRECT, null, null, null, lastSeq,
                Instant.parse("2026-01-02T03:04:05Z"), 0L, false, null, false,
                true, pinnedAt);
    }

    private static InboxMemberHydration member(UUID conversationId, Conversation.Type type,
                                              UUID memberId, String name, String avatar,
                                              ConversationMember.Role role, long lastRead,
                                              long delivered, boolean showSeen, long unread) {
        return new InboxMemberHydration(conversationId, type, memberId, name, avatar, role,
                lastRead, delivered, showSeen, false, null, false, unread, List.of(), false);
    }

    private static InboxMemberHydration member(UUID conversationId, Conversation.Type type,
                                              UUID memberId, String name, String avatar,
                                              ConversationMember.Role role, long lastRead,
                                              long delivered, boolean showSeen, boolean blocked,
                                              long unread) {
        return new InboxMemberHydration(conversationId, type, memberId, name, avatar, role,
                lastRead, delivered, showSeen, false, null, blocked, unread, List.of(), false);
    }

    private static InboxConversationRow groupRow(UUID id) {
        return new InboxConversationRow(
                id, Conversation.Type.GROUP, "Project Room", null, null, 12L,
                Instant.parse("2026-01-02T03:04:05Z"), 0L, false, null, false,
                false, null);
    }

    @Test
    public void listInbox_empty_returnsEmptyList() {
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of());

        assertThat(inboxService.listInbox(userId, null)).isEmpty();
        verifyNoInteractions(hydrationRepository);
    }

    @Test
    public void listInbox_assemblesEntryWithMembersLastMessageAndUnread() {
        UUID lastMessageId = UUID.randomUUID();
        Instant now = Instant.now();
        InboxConversationRow row = new InboxConversationRow(
                conversationId, Conversation.Type.DIRECT, null, null,
                lastMessageId, 42L, now.minusSeconds(60), 40L, false, null, false,
                false, null);
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of(row));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.DIRECT, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 40L, 0L, true, 2L),
                        member(conversationId, Conversation.Type.DIRECT, partnerId, "Partner",
                                "/api/v1/files/avatars/x.png", ConversationMember.Role.MEMBER,
                                0L, 0L, true, 2L)));
        when(hydrationRepository.findLastMessages(List.of(lastMessageId)))
                .thenReturn(List.of(new InboxLastMessageRow(lastMessageId, conversationId, 42L,
                        partnerId, Message.Type.TEXT, "latest message", now, null, null, false)));

        List<InboxEntry> inbox = inboxService.listInbox(userId, null);

        assertThat(inbox).hasSize(1);
        InboxEntry entry = inbox.get(0);
        assertThat(entry.id()).isEqualTo(conversationId);
        assertThat(entry.type()).isEqualTo("DIRECT");
        assertThat(entry.title()).isNull();
        assertThat(entry.members()).hasSize(2);
        assertThat(entry.members().get(1).avatarUrl()).isEqualTo("/api/v1/files/avatars/x.png");
        assertThat(entry.lastMessage().seq()).isEqualTo(42);
        assertThat(entry.lastMessage().contentSnippet()).isEqualTo("latest message");
        assertThat(entry.lastMessage().senderId()).isEqualTo(partnerId);
        assertThat(entry.unreadCount()).isEqualTo(2);
        assertThat(entry.lastReadSeq()).isEqualTo(40);
        assertThat(entry.muted()).isFalse();
        assertThat(entry.mutedUntil()).isNull();
        assertThat(entry.archived()).isFalse();
    }

    @Test
    public void listInbox_mapsMuteExpiryAndArchiveFlagFromTheMemberRow() {
        Instant mutedUntil = Instant.parse("2026-12-01T00:00:00Z");
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(row(conversationId, 7L, true, mutedUntil, true)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.muted()).isTrue();
        assertThat(entry.mutedUntil()).isEqualTo(mutedUntil);
        assertThat(entry.archived()).isTrue();
    }

    @Test
    public void listInbox_mapsTheCallersPinnedFlagAndTimestamp() {
        Instant pinnedAt = Instant.parse("2026-12-01T00:00:00Z");
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(pinnedRow(conversationId, 7L, pinnedAt)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.pinned()).isTrue();
        assertThat(entry.pinnedAt()).isEqualTo(pinnedAt);
    }

    @Test
    public void listInbox_mutedForeverMapsNullExpiry() {
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(row(conversationId, 7L, true, null, false)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.muted()).isTrue();
        assertThat(entry.mutedUntil()).isNull();
    }

    @Test
    public void listInbox_expiredMuteIsReportedAsNotMuted() {
        Instant past = Instant.parse("2026-01-01T00:00:00Z");
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(row(conversationId, 7L, true, past, false)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.muted()).isFalse();
        assertThat(entry.mutedUntil()).isNull();
    }

    @Test
    public void listInbox_conversationWithoutMessages_hasNullLastMessageAndZeroUnread() {
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(row(conversationId, null, false, null, false)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.lastMessage()).isNull();
        assertThat(entry.unreadCount()).isZero();
    }

    @Test
    public void listInbox_archivedFlagOverridesTheDefaultOnlyWhenExplicitlyRequested() {
        when(memberRepository.findInboxConversations(userId, true))
                .thenReturn(List.of(row(conversationId, 1L, false, null, true)));

        assertThat(inboxService.listInbox(userId, true)).hasSize(1);

        verify(memberRepository).findInboxConversations(userId, true);
        verify(memberRepository, org.mockito.Mockito.never()).findInboxConversations(userId, false);
    }

    @Test
    public void listInbox_paginationDefaultsToNonArchivedRowsAndKeepsTheCursor() {
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        Instant firstCreatedAt = Instant.parse("2026-01-02T03:04:05Z");
        when(memberRepository.findInboxConversationsPage(
                userId, null, null, null, null, false, PageRequest.of(0, 2)))
                .thenReturn(List.of(
                        row(firstId, 42L, false, null, false),
                        row(secondId, 41L, false, null, false)));

        InboxService.InboxPage first = inboxService.listInbox(userId, 1, null, null);

        assertThat(first.items()).extracting(InboxEntry::id).containsExactly(firstId);
        assertThat(first.nextCursor()).isNotBlank();

        when(memberRepository.findInboxConversationsPage(
                userId, false, 42L, firstCreatedAt, firstId, false, PageRequest.of(0, 2)))
                .thenReturn(List.of(row(secondId, 41L, false, null, false)));

        InboxService.InboxPage second = inboxService.listInbox(userId, 1, first.nextCursor(), null);

        assertThat(second.items()).extracting(InboxEntry::id).containsExactly(secondId);
        assertThat(second.nextCursor()).isNull();
    }

    @Test
    public void listInbox_pinnedPageCursorCarriesThePinnedRank() {
        UUID pinnedId = UUID.randomUUID();
        UUID unpinnedId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-01-02T03:04:05Z");
        InboxConversationRow pinnedRow = new InboxConversationRow(
                pinnedId, Conversation.Type.DIRECT, null, null, null, 42L,
                createdAt, 0L, false, null, false, true, createdAt);
        when(memberRepository.findInboxConversationsPage(
                userId, null, null, null, null, false, PageRequest.of(0, 2)))
                .thenReturn(List.of(pinnedRow,
                        row(unpinnedId, 41L, false, null, false)));

        InboxService.InboxPage first = inboxService.listInbox(userId, 1, null, null);
        assertThat(first.items()).extracting(InboxEntry::id).containsExactly(pinnedId);
        assertThat(first.nextCursor()).isNotBlank();

        when(memberRepository.findInboxConversationsPage(
                userId, true, 42L, createdAt, pinnedId, false, PageRequest.of(0, 2)))
                .thenReturn(List.of(row(unpinnedId, 41L, false, null, false)));

        InboxService.InboxPage second = inboxService.listInbox(userId, 1, first.nextCursor(), null);

        assertThat(second.items()).extracting(InboxEntry::id).containsExactly(unpinnedId);
    }

    @Test
    public void listInbox_cursorWithoutLimitPagesAtMaxLimitInsteadOfUnbounded() {
        UUID nextId = UUID.randomUUID();
        Instant cursorCreatedAt = Instant.parse("2026-01-02T00:00:00Z");
        when(memberRepository.findInboxConversationsPage(
                userId, false, 42L, cursorCreatedAt, conversationId, false,
                PageRequest.of(0, InboxService.MAX_INBOX_PAGE_LIMIT + 1)))
                .thenReturn(List.of(row(nextId, 40L, false, null, false)));
        String cursor = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("v1|42|2026-01-02T00:00:00Z|" + conversationId)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        InboxService.InboxPage page = inboxService.listInbox(userId, null, cursor, null);

        assertThat(page.items()).extracting(InboxEntry::id).containsExactly(nextId);
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    public void listInbox_cursorWithoutLimitStillEmitsNextCursorWhenMoreRowsRemain() {
        Instant cursorCreatedAt = Instant.parse("2026-01-02T00:00:00Z");
        List<InboxConversationRow> rows = new java.util.ArrayList<>();
        for (int i = 0; i < InboxService.MAX_INBOX_PAGE_LIMIT + 1; i++) {
            rows.add(row(UUID.randomUUID(), 40L - i, false, null, false));
        }
        when(memberRepository.findInboxConversationsPage(
                userId, false, 42L, cursorCreatedAt, conversationId, false,
                PageRequest.of(0, InboxService.MAX_INBOX_PAGE_LIMIT + 1)))
                .thenReturn(rows);
        String cursor = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("v1|42|2026-01-02T00:00:00Z|" + conversationId)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        InboxService.InboxPage page = inboxService.listInbox(userId, null, cursor, null);

        assertThat(page.items()).hasSize(InboxService.MAX_INBOX_PAGE_LIMIT);
        assertThat(page.nextCursor()).isNotBlank();
    }

    @Test
    public void snippet_truncatesLongContent() {
        String longContent = "x".repeat(200);
        UUID lastMessageId = UUID.randomUUID();
        InboxConversationRow row = new InboxConversationRow(
                conversationId, Conversation.Type.DIRECT, null, null,
                lastMessageId, 5L, Instant.now(), 0L, false, null, false,
                false, null);
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of(row));
        when(hydrationRepository.findLastMessages(List.of(lastMessageId))).thenReturn(List.of(
                new InboxLastMessageRow(lastMessageId, conversationId, 5L, partnerId,
                        Message.Type.TEXT, longContent, Instant.now(), null, null, false)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.lastMessage().contentSnippet())
                .hasSize(InboxService.SNIPPET_LENGTH + 1)
                .endsWith("…");
    }

    @Test
    public void deletedLastMessageKeepsNeutralTombstonePreview() {
        UUID lastMessageId = UUID.randomUUID();
        Instant deletedAt = Instant.parse("2026-11-05T12:00:00Z");
        InboxConversationRow row = new InboxConversationRow(
                conversationId, Conversation.Type.DIRECT, null, null,
                lastMessageId, 5L, Instant.now(), 0L, false, null, false,
                false, null);
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of(row));
        when(hydrationRepository.findLastMessages(List.of(lastMessageId))).thenReturn(List.of(
                new InboxLastMessageRow(lastMessageId, conversationId, 5L, partnerId,
                        Message.Type.TEXT, null, Instant.now(), deletedAt, null, false)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.lastMessage().seq()).isEqualTo(5L);
        assertThat(entry.lastMessage().contentSnippet()).isNull();
        assertThat(entry.lastMessage().deletedAt()).isEqualTo(deletedAt);
    }

    // --------------------------------------------------------------- authZ

    @Test
    public void listInbox_scopesEveryQueryToCallerUserId() {
        // The inbox's authorization boundary IS the userId argument: the
        // conversation rows and the hydration projection must both be keyed by
        // the caller — there is no way to ask for someone else's inbox. (The
        // HTTP-level guarantee — a non-member's inbox omits the room — is
        // proven in MessageFlowIT/GroupFlowIT.)
        InboxConversationRow row = row(conversationId, null, false, null, false);
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of(row));

        inboxService.listInbox(userId, null);

        verify(memberRepository).findInboxConversations(userId, false);
        verify(hydrationRepository).findMemberHydration(userId, List.of(conversationId));
        verify(hydrationRepository, org.mockito.Mockito.never()).findLastMessages(anyCollection());
    }

    @Test
    public void labeledLegacyListProjectsOnlyOwnedArchivedBatchInReturnedOrder() {
        UUID label = UUID.randomUUID();
        UUID older = UUID.randomUUID();
        List<UUID> ordered = List.of(conversationId, older);
        when(memberRepository.findInboxConversationsByLabel(userId, true, label))
                .thenReturn(List.of(
                        row(conversationId, 40L, false, null, true),
                        row(older, 39L, false, null, true)));
        when(hydrationRepository.findMemberHydration(userId, ordered)).thenReturn(List.of(
                member(conversationId, Conversation.Type.DIRECT, userId, "Me", null,
                        ConversationMember.Role.MEMBER, 0L, 0L, true, 0L),
                member(older, Conversation.Type.DIRECT, userId, "Me", null,
                        ConversationMember.Role.MEMBER, 0L, 0L, true, 3L)));

        List<InboxEntry> entries = inboxService.listInbox(userId, true, label);

        assertThat(entries).extracting(InboxEntry::id).containsExactlyElementsOf(ordered);
        assertThat(entries).extracting(InboxEntry::archived).containsExactly(true, true);
        assertThat(entries).extracting(InboxEntry::unreadCount).containsExactly(0L, 3L);
        verify(hydrationRepository).findMemberHydration(userId, ordered);
        verify(presenceService).peerPresenceFromRows(anyCollection(), anyCollection());
        verify(hydrationRepository, org.mockito.Mockito.never()).findLastMessages(anyCollection());
    }

    @Test
    public void labeledPageKeepsFilterAndCursorAndProjectsOnlyPageRows() {
        UUID label = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        Instant created = Instant.parse("2026-01-02T03:04:05Z");
        PageRequest querySize = PageRequest.of(0, 2);
        when(memberRepository.findInboxConversationsPageByLabel(
                userId, null, null, null, null, true, label, querySize))
                .thenReturn(List.of(row(conversationId, 42L, false, null, true),
                        row(secondId, 42L, false, null, true)));
        when(memberRepository.findInboxConversationsPageByLabel(
                userId, false, 42L, created, conversationId, true, label, querySize))
                .thenReturn(List.of(row(secondId, 42L, false, null, true)));

        InboxService.InboxPage first = inboxService.listInbox(userId, 1, null, true, label);
        String encodedCursor = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("v2|0|42|" + created + "|" + conversationId)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(first.nextCursor()).isEqualTo(encodedCursor);
        assertThat(first.items()).extracting(InboxEntry::id).containsExactly(conversationId);

        InboxService.InboxPage second = inboxService.listInbox(
                userId, 1, first.nextCursor(), true, label);
        assertThat(second.items()).extracting(InboxEntry::id).containsExactly(secondId);
        assertThat(second.nextCursor()).isNull();
        verify(hydrationRepository).findMemberHydration(userId, List.of(conversationId));
        verify(hydrationRepository).findMemberHydration(userId, List.of(secondId));
    }

    @Test
    public void invalidCursorFailsBeforeLookingUpAConversation() {
        ApiException failure = catchThrowableOfType(() ->
                inboxService.listInbox(userId, 10, "invalid cursor", true, UUID.randomUUID()),
                ApiException.class);

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(memberRepository, hydrationRepository, presenceService);
    }

    @Test
    public void listInbox_projectsPeerReadAndDeliveredWatermarksRespectingShowSeen() {
        com.nexachat.user.repository.UserRepository userRepository =
                org.mockito.Mockito.mock(com.nexachat.user.repository.UserRepository.class);
        inboxService.setUserRepository(userRepository);
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(row(conversationId, 10L, false, null, false)));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.DIRECT, userId, "Me", null,
                                ConversationMember.Role.MEMBER, 5L, 5L, true, 0L),
                        member(conversationId, Conversation.Type.DIRECT, partnerId, "Partner", null,
                                ConversationMember.Role.MEMBER, 8L, 10L, true, 0L)));

        InboxEntry visible = inboxService.listInbox(userId, null).get(0);
        assertThat(visible.peerReadSeq()).isEqualTo(8L);
        assertThat(visible.peerDeliveredSeq()).isEqualTo(10L);

        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.DIRECT, userId, "Me", null,
                                ConversationMember.Role.MEMBER, 5L, 5L, false, 0L),
                        member(conversationId, Conversation.Type.DIRECT, partnerId, "Partner", null,
                                ConversationMember.Role.MEMBER, 8L, 10L, true, 0L)));
        InboxEntry hiddenByCaller = inboxService.listInbox(userId, null).get(0);
        assertThat(hiddenByCaller.peerReadSeq()).isZero();
        assertThat(hiddenByCaller.peerDeliveredSeq()).isEqualTo(10L);
        verifyNoInteractions(userRepository);
    }

    // ------------------------------------------------ per-member read receipts

    @Test
    void listInbox_projectsPerMemberReadAndDeliveryWatermarksRespectingShowSeenAndSelf() {
        UUID memberB = UUID.randomUUID();
        UUID memberC = UUID.randomUUID();
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(groupRow(conversationId)));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.GROUP, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 0L, 0L, true, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberB, "B", null,
                                ConversationMember.Role.MEMBER, 12L, 12L, true, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberC, "C", null,
                                ConversationMember.Role.MEMBER, 5L, 9L, false, 0L)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.members()).hasSize(3);
        InboxEntry.Member self = memberEntry(entry, userId);
        assertThat(self.lastReadSeq()).isNull();
        assertThat(self.lastDeliveredSeq()).isNull();
        InboxEntry.Member visible = memberEntry(entry, memberB);
        assertThat(visible.lastReadSeq()).isEqualTo(12L);
        assertThat(visible.lastDeliveredSeq()).isEqualTo(12L);
        InboxEntry.Member hiddenRead = memberEntry(entry, memberC);
        assertThat(hiddenRead.lastReadSeq()).isNull();
        assertThat(hiddenRead.lastDeliveredSeq()).isEqualTo(9L);
        assertThat(entry.peerReadSeq()).isEqualTo(12L);
        assertThat(entry.peerDeliveredSeq()).isEqualTo(12L);
    }

    @Test
    void listInbox_callerHidesSeen_omitsMemberReadButKeepsDeliveryForPeers() {
        UUID memberB = UUID.randomUUID();
        UUID memberC = UUID.randomUUID();
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(groupRow(conversationId)));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.GROUP, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 0L, 0L, false, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberB, "B", null,
                                ConversationMember.Role.MEMBER, 12L, 12L, true, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberC, "C", null,
                                ConversationMember.Role.MEMBER, 5L, 9L, true, 0L)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        assertThat(entry.members()).allSatisfy(m -> assertThat(m.lastReadSeq()).isNull());
        assertThat(memberEntry(entry, userId).lastDeliveredSeq()).isNull();
        assertThat(memberEntry(entry, memberB).lastDeliveredSeq()).isEqualTo(12L);
        assertThat(memberEntry(entry, memberC).lastDeliveredSeq()).isEqualTo(9L);
        assertThat(entry.peerReadSeq()).isZero();
        assertThat(entry.peerDeliveredSeq()).isEqualTo(12L);
    }

    @Test
    void listInbox_blockedMemberHidesBothWatermarksAndAvatar() {
        UUID memberB = UUID.randomUUID();
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(groupRow(conversationId)));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.GROUP, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 0L, 0L, true, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberB, "B",
                                "/api/v1/files/avatars/b.png", ConversationMember.Role.MEMBER,
                                12L, 12L, true, true, 0L)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        InboxEntry.Member blocked = memberEntry(entry, memberB);
        assertThat(blocked.lastReadSeq()).isNull();
        assertThat(blocked.lastDeliveredSeq()).isNull();
        assertThat(blocked.avatarUrl()).isNull();
        assertThat(entry.peerReadSeq()).isZero();
        assertThat(entry.peerDeliveredSeq()).isZero();
    }

    @Test
    void listInbox_visibleMemberWithZeroWatermarkEmitsZeroNotNull() {
        UUID memberB = UUID.randomUUID();
        when(memberRepository.findInboxConversations(userId, false))
                .thenReturn(List.of(groupRow(conversationId)));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.GROUP, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 0L, 0L, true, 0L),
                        member(conversationId, Conversation.Type.GROUP, memberB, "B", null,
                                ConversationMember.Role.MEMBER, 0L, 0L, true, 0L)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);

        InboxEntry.Member visible = memberEntry(entry, memberB);
        assertThat(visible.lastReadSeq()).isEqualTo(0L);
        assertThat(visible.lastDeliveredSeq()).isEqualTo(0L);
    }

    @Test
    void inboxEntry_memberWatermarksSerializeOmittedWhenHiddenAndZeroWhenVisible() throws Exception {
        UUID memberB = UUID.randomUUID();
        UUID memberC = UUID.randomUUID();
        InboxEntry.Member hidden = new InboxEntry.Member(memberC, "C", null, "MEMBER");
        InboxEntry.Member visible = new InboxEntry.Member(
                memberB, "B", null, "MEMBER", 0L, 0L);
        com.fasterxml.jackson.databind.ObjectMapper mapper =
                new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();

        com.fasterxml.jackson.databind.JsonNode hiddenNode = mapper.valueToTree(hidden);
        assertThat(hiddenNode.has("lastReadSeq")).isFalse();
        assertThat(hiddenNode.has("lastDeliveredSeq")).isFalse();
        assertThat(hiddenNode.get("role").asText()).isEqualTo("MEMBER");

        com.fasterxml.jackson.databind.JsonNode visibleNode = mapper.valueToTree(visible);
        assertThat(visibleNode.get("lastReadSeq").asLong()).isZero();
        assertThat(visibleNode.get("lastDeliveredSeq").asLong()).isZero();
        assertThat(visibleNode.get("lastReadSeq").isNumber()).isTrue();
    }

    private static InboxEntry.Member memberEntry(InboxEntry entry, UUID userId) {
        return entry.members().stream()
                .filter(m -> m.userId().equals(userId))
                .findFirst()
                .orElseThrow();
    }

    @Test
    public void listInbox_projectsActiveGroupCallStateFromBatchedReader() {
        GroupCallActiveReader reader = org.mockito.Mockito.mock(GroupCallActiveReader.class);
        inboxService.setGroupCallActiveReader(reader);
        InboxConversationRow groupRow = new InboxConversationRow(
                conversationId, Conversation.Type.GROUP, "Project Room", null, null, 3L,
                Instant.parse("2026-01-02T03:04:05Z"), 0L, false, null, false, false, null);
        when(memberRepository.findInboxConversations(userId, false)).thenReturn(List.of(groupRow));
        when(hydrationRepository.findMemberHydration(userId, List.of(conversationId)))
                .thenReturn(List.of(
                        member(conversationId, Conversation.Type.GROUP, userId, "Me", null,
                                ConversationMember.Role.ADMIN, 0L, 0L, true, 0L)));
        when(reader.findActiveCalls(userId, List.of(conversationId)))
                .thenReturn(java.util.Map.of(conversationId, new GroupCallActiveReader.Snapshot(3, true)));

        InboxEntry entry = inboxService.listInbox(userId, null).get(0);
        assertThat(entry.activeCallParticipants()).isEqualTo(3);
        assertThat(entry.activeCallVideo()).isTrue();
    }
}

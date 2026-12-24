package com.nexachat.firebase.projection.service;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.firebase.auth.support.FirebaseBridgeLock;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
public class FirebaseAuthorizationProjectionServiceTest {

    private static final UUID USER_ID = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID PEER_ID = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID CONVERSATION_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID CALL_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final List<UUID> SORTED_MEMBERS = List.of(USER_ID, PEER_ID);

    private final UserRepository users = mock(UserRepository.class);
    private final ConversationRepository conversations = mock(ConversationRepository.class);
    private final ConversationMemberRepository members = mock(ConversationMemberRepository.class);
    private final UserBlockRepository blocks = mock(UserBlockRepository.class);
    private final FakeRtdbClient rtdb = new FakeRtdbClient();
    private FirebaseAuthorizationProjectionService service;

    @BeforeEach
    public void setUp() {
        service = new FirebaseAuthorizationProjectionService(
                users, conversations, members, blocks, rtdb, new FirebaseBridgeLock(),
                new FirebaseProjectionMetrics(new SimpleMeterRegistry()), null);
    }

    private Conversation directConversation() {
        Conversation direct = mock(Conversation.class);
        when(direct.getType()).thenReturn(Conversation.Type.DIRECT);
        return direct;
    }

    @Test
    public void directReaderEdgesAreBuiltFromCurrentMembersAndRepeatedWritesAreIdempotent() {
        Conversation direct = directConversation();
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(direct));
        when(members.findMemberUserIds(CONVERSATION_ID)).thenReturn(List.of(PEER_ID, USER_ID));
        when(users.findActiveUsersByIdsForUpdate(SORTED_MEMBERS))
                .thenReturn(List.of(mock(User.class), mock(User.class)));

        service.reconcileConversation(CONVERSATION_ID);
        service.reconcileConversation(CONVERSATION_ID);

        Map<String, Object> expected = new LinkedHashMap<>();
        Map<String, String> directReader = Map.of("cid", CONVERSATION_ID.toString(), "type", "DIRECT");
        expected.put("presenceReaders/" + USER_ID + "/" + PEER_ID, directReader);
        expected.put("presenceReaders/" + PEER_ID + "/" + USER_ID, directReader);
        assertThat(rtdb.patches).containsExactly(expected, expected);
    }

    @Test
    public void reconcileLocksUserRowsBeforeTheConversationRow() {
        Conversation direct = directConversation();
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(direct));
        when(members.findMemberUserIds(CONVERSATION_ID)).thenReturn(List.of(PEER_ID, USER_ID));
        when(users.findActiveUsersByIdsForUpdate(SORTED_MEMBERS))
                .thenReturn(List.of(mock(User.class), mock(User.class)));

        service.reconcileConversation(CONVERSATION_ID);

        InOrder order = inOrder(users, conversations);
        order.verify(users).findActiveUsersByIdsForUpdate(SORTED_MEMBERS);
        order.verify(conversations).findByIdForUpdate(CONVERSATION_ID);
    }

    @Test
    public void reconcileRetriesOnceWhenTheRosterChangesUnderTheUserLocks() {
        UUID third = UUID.fromString("55555555-5555-4555-8555-555555555555");
        Conversation direct = directConversation();
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(direct));
        // unlocked read -> [USER, PEER]; locked re-read -> [USER, THIRD] (roster moved);
        // retry reads [USER, THIRD] unlocked and locked -> matches, writes.
        when(members.findMemberUserIds(CONVERSATION_ID)).thenReturn(
                List.of(USER_ID, PEER_ID),
                List.of(USER_ID, third),
                List.of(USER_ID, third),
                List.of(USER_ID, third));
        when(users.findActiveUsersByIdsForUpdate(anyList()))
                .thenReturn(List.of(mock(User.class), mock(User.class)));

        service.reconcileConversation(CONVERSATION_ID);

        assertThat(rtdb.patches).hasSize(1);
        Map<String, String> directReader = Map.of("cid", CONVERSATION_ID.toString(), "type", "DIRECT");
        assertThat(rtdb.patches.get(0)).containsEntry("presenceReaders/" + USER_ID + "/" + third, directReader);
        assertThat(rtdb.patches.get(0)).containsEntry("presenceReaders/" + third + "/" + USER_ID, directReader);
    }

    @Test
    public void groupConversationNeverCreatesDirectPresenceReaderEdges() {
        Conversation group = mock(Conversation.class);
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(group));
        when(group.getType()).thenReturn(Conversation.Type.GROUP);

        service.reconcileConversation(CONVERSATION_ID);

        assertThat(rtdb.patches).isEmpty();
    }

    @Test
    public void privacyMirrorUsesTheLatestDurableSetting() {
        User user = mock(User.class);
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(user));
        when(user.isShowPresence()).thenReturn(false);

        service.refreshAccount(USER_ID);

        assertThat(rtdb.patches).containsExactly(Map.of(
                "accounts/" + USER_ID, Map.of("active", true, "showPresence", false)));
    }

    @Test
    public void refreshingATombstoneRemovesAnyStaleAccountMirror() {
        User deleted = mock(User.class);
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(deleted));
        when(deleted.getDeletedAt()).thenReturn(Instant.parse("2026-11-10T12:00:00Z"));

        service.refreshAccount(USER_ID);

        assertThat(rtdb.patches).hasSize(1);
        assertThat(rtdb.patches.get(0)).containsKey("accounts/" + USER_ID);
        assertThat(rtdb.patches.get(0).get("accounts/" + USER_ID)).isNull();
    }

    @Test
    public void directReaderBackfillSkipsConversationsWithATombstonedMember() {
        Conversation direct = directConversation();
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(direct));
        when(members.findMemberUserIds(CONVERSATION_ID)).thenReturn(List.of(PEER_ID, USER_ID));
        // Only one of the two member rows is still active (the other is a tombstone).
        when(users.findActiveUsersByIdsForUpdate(SORTED_MEMBERS))
                .thenReturn(List.of(mock(User.class)));

        service.reconcileConversation(CONVERSATION_ID);

        assertThat(rtdb.patches).isEmpty();
    }

    @Test
    public void removedMemberInvalidatesMembershipLeaseAndTypingLeafTogether() {
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.empty());

        service.revokeMember(CONVERSATION_ID, USER_ID);

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("members/" + CONVERSATION_ID + "/" + USER_ID, null);
        expected.put("typing/" + CONVERSATION_ID + "/" + USER_ID, null);
        assertThat(rtdb.patches).containsExactly(expected);
    }

    @Test
    public void deletionHookPurgesAccountAndEveryCapturedAuthorizationEdgeAtomically() {
        UserAccountDeletedEvent event = new UserAccountDeletedEvent(
                USER_ID, List.of(CONVERSATION_ID), List.of(PEER_ID), List.of(PEER_ID), List.of(CALL_ID));

        service.deleteAccount(event);

        Map<String, Object> expected = new LinkedHashMap<>();
        expected.put("accounts/" + USER_ID, null);
        expected.put("sessions/" + USER_ID, null);
        expected.put("presence/" + USER_ID, null);
        expected.put("presenceReaders/" + USER_ID, null);
        expected.put("blocked/" + USER_ID, null);
        expected.put("members/" + CONVERSATION_ID + "/" + USER_ID, null);
        expected.put("typing/" + CONVERSATION_ID + "/" + USER_ID, null);
        expected.put("presenceReaders/" + PEER_ID + "/" + USER_ID, null);
        expected.put("blocked/" + PEER_ID + "/" + USER_ID, null);
        expected.put("calls/" + CALL_ID, null);
        assertThat(rtdb.patches).containsExactly(expected);
    }

    // ---------------------------------------------------------- block edges

    @Test
    public void syncBlockEdgeProjectsTrueWhileTheBlockExists() {
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(users.findByIdForUpdate(PEER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(blocks.existsByBlocker_IdAndBlocked_Id(USER_ID, PEER_ID)).thenReturn(true);

        service.syncBlockEdge(USER_ID, PEER_ID);

        assertThat(rtdb.patches).containsExactly(Map.of("blocked/" + USER_ID + "/" + PEER_ID, true));
    }

    @Test
    public void syncBlockEdgeRemovesTheMirrorAfterUnblock() {
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(users.findByIdForUpdate(PEER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(blocks.existsByBlocker_IdAndBlocked_Id(USER_ID, PEER_ID)).thenReturn(false);

        service.syncBlockEdge(USER_ID, PEER_ID);

        assertThat(rtdb.patches).hasSize(1);
        assertThat(rtdb.patches.get(0)).containsKey("blocked/" + USER_ID + "/" + PEER_ID);
        assertThat(rtdb.patches.get(0).get("blocked/" + USER_ID + "/" + PEER_ID)).isNull();
    }

    @Test
    public void syncBlockEdgeLocksBothUserRowsBeforeReadingTheEdge() {
        when(users.findByIdForUpdate(USER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(users.findByIdForUpdate(PEER_ID)).thenReturn(Optional.of(mock(User.class)));
        when(blocks.existsByBlocker_IdAndBlocked_Id(PEER_ID, USER_ID)).thenReturn(true);

        service.syncBlockEdge(PEER_ID, USER_ID);

        InOrder order = inOrder(users, blocks);
        order.verify(users).findByIdForUpdate(USER_ID);
        order.verify(users).findByIdForUpdate(PEER_ID);
        order.verify(blocks).existsByBlocker_IdAndBlocked_Id(PEER_ID, USER_ID);
        assertThat(rtdb.patches).containsExactly(Map.of("blocked/" + PEER_ID + "/" + USER_ID, true));
    }

    // ------------------------------------------- no HTTP I/O inside the tx

    @Test
    public void rtdbWriteHappensOnlyAfterTheDatabaseTransactionHasCommitted() throws Exception {
        List<String> events = new CopyOnWriteArrayList<>();
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        when(dataSource.getConnection()).thenReturn(connection);
        org.mockito.Mockito.doAnswer(invocation -> {
            events.add("db-commit");
            return null;
        }).when(connection).commit();
        TransactionTemplate template = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        RecordingRtdbClient recording = new RecordingRtdbClient(events);
        FirebaseAuthorizationProjectionService txService = new FirebaseAuthorizationProjectionService(
                users, conversations, members, blocks, recording, new FirebaseBridgeLock(),
                new FirebaseProjectionMetrics(new SimpleMeterRegistry()), template);

        Conversation direct = directConversation();
        when(conversations.findByIdForUpdate(CONVERSATION_ID)).thenReturn(Optional.of(direct));
        when(members.findMemberUserIds(CONVERSATION_ID)).thenReturn(List.of(PEER_ID, USER_ID));
        when(users.findActiveUsersByIdsForUpdate(SORTED_MEMBERS))
                .thenReturn(List.of(mock(User.class), mock(User.class)));

        txService.reconcileConversation(CONVERSATION_ID);

        assertThat(events).containsExactly("db-commit", "rtdb-write");
        assertThat(recording.patches).hasSize(1);
    }

    private static class FakeRtdbClient implements FirebaseRtdbClient {
        protected final List<Map<String, Object>> patches = new ArrayList<>();

        @Override
        public void applyAuthorizationProjection(Map<String, Object> updates) {
            patches.add(new LinkedHashMap<>(updates));
        }

        @Override
        public int deleteExpiredChildren(String parentPath, String orderBy, long cutoffMillis, int limit) {
            return 0;
        }

        @Override
        public boolean isAdministrativelyDisabled() {
            return false;
        }

        @Override
        public Long readSessionLease(UUID userId, UUID bridgeId) {
            return null;
        }

        @Override
        public void writeSessionLease(UUID userId, UUID bridgeId, long leaseUntilMillis,
                                      Map<UUID, Long> conversationLeaseUntilMillis) {
        }

        @Override
        public void deleteBridge(UUID userId, UUID bridgeId) {
        }

        @Override
        public void revokeUser(UUID userId, List<UUID> conversationIds) {
        }
    }

    private static final class RecordingRtdbClient extends FakeRtdbClient {
        private final List<String> events;

        private RecordingRtdbClient(List<String> events) {
            this.events = events;
        }

        @Override
        public void applyAuthorizationProjection(Map<String, Object> updates) {
            events.add("rtdb-write");
            super.applyAuthorizationProjection(updates);
        }
    }
}

package com.nexachat.e2ee;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.MessageService;
import com.nexachat.rag.support.VectorCache;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.service.E2eeConversationService;
import com.nexachat.e2ee.service.E2eeDeviceService;
public class E2eeDerivedPurgeTest {

    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final ConversationMemberRepository memberRepository = mock(ConversationMemberRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final UserBlockRepository blockRepository = mock(UserBlockRepository.class);
    private final E2eeDeviceService deviceService = mock(E2eeDeviceService.class);
    private final MessageService messageService = mock(MessageService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final E2eeProperties properties = new E2eeProperties();
    private final JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
    private final VectorCache vectorCache = new VectorCache(16);

    private UUID userId;
    private UUID peerId;
    private UUID conversationId;
    private E2eeConversationService service;

    @BeforeEach
    public void setUp() {
        properties.setV1ActivationEnabled(true);
        userId = UUID.randomUUID();
        peerId = UUID.randomUUID();
        conversationId = UUID.randomUUID();
        service = new E2eeConversationService(
                conversationRepository, memberRepository, userRepository, blockRepository,
                deviceService, messageService, eventPublisher, properties, jdbcTemplate, vectorCache);
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("Alice");
        when(userRepository.findById(userId)).thenReturn(Optional.of(actor));
        when(memberRepository.findMemberUserIds(conversationId)).thenReturn(List.of(userId, peerId));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(deviceService.allMembersHaveDevices(List.of(userId, peerId))).thenReturn(true);
    }

    @Test
    public void enablingE2eePurgesDerivedAiTablesAndEvictsConversationVectors() {
        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(conversationId);
        when(conversation.getType()).thenReturn(Conversation.Type.DIRECT);
        when(conversation.isE2eeEnabled()).thenReturn(false);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conversation));

        UUID msg1 = UUID.randomUUID();
        UUID msg2 = UUID.randomUUID();
        UUID unrelatedMsg = UUID.randomUUID();
        vectorCache.put("lexical-v1", msg1, new float[]{1f, 0f});
        vectorCache.put("lexical-v1", msg2, new float[]{0f, 1f});
        vectorCache.put("lexical-v1", unrelatedMsg, new float[]{1f, 1f});

        when(jdbcTemplate.queryForList(
                contains("SELECT id FROM messages WHERE conversation_id = ?"),
                eq(UUID.class), eq(conversationId)))
                .thenReturn(List.of(msg1, msg2));

        service.setEnabled(userId, conversationId, true);

        InOrder order = inOrder(jdbcTemplate);
        order.verify(jdbcTemplate).update(contains("DELETE FROM message_embeddings"), eq(conversationId));
        order.verify(jdbcTemplate).update(contains("DELETE FROM message_translations"), eq(conversationId));
        order.verify(jdbcTemplate).update(contains("DELETE FROM message_summaries"), eq(conversationId));
        order.verify(jdbcTemplate).update(contains("DELETE FROM rag_ask_cache"), eq(conversationId));

        assertThat(vectorCache.get("lexical-v1", msg1)).isNull();
        assertThat(vectorCache.get("lexical-v1", msg2)).isNull();
        assertThat(vectorCache.get("lexical-v1", unrelatedMsg)).isNotNull();
    }

    @Test
    public void disablingE2eeDoesNotTriggerPurge() {
        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(conversationId);
        when(conversation.getType()).thenReturn(Conversation.Type.DIRECT);
        when(conversation.isE2eeEnabled()).thenReturn(true);
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conversation));

        service.setEnabled(userId, conversationId, false);

        verify(jdbcTemplate, never()).update(contains("DELETE FROM rag_ask_cache"), eq(conversationId));
    }
}

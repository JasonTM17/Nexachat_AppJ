package com.nexachat.rag;

import com.nexachat.message.event.MessageDeletedEvent;
import com.nexachat.message.event.MessageUpdatedEvent;
import com.nexachat.message.dto.MessageDeletedPayload;
import com.nexachat.message.dto.MessageResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.listener.MessageEditRagInvalidationListener;
import com.nexachat.rag.listener.MessageRecallAskCacheListener;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.VectorCache;
public class VectorCacheEvictionTest {

    @Test
    public void editRecallAndExpiryEvictMessageVectorsFromCacheAndIndex() {
        RagQuestionCache askCache = mock(RagQuestionCache.class);
        RagMessageIndex index = mock(RagMessageIndex.class);
        VectorCache vectorCache = new VectorCache(16);

        UUID convId = UUID.randomUUID();
        UUID editedId = UUID.randomUUID();
        UUID recalledId = UUID.randomUUID();
        UUID expiredId = UUID.randomUUID();
        UUID keptId = UUID.randomUUID();

        vectorCache.put("model-a", editedId, new float[]{1f, 0f});
        vectorCache.put("model-a", recalledId, new float[]{0f, 1f});
        vectorCache.put("model-a", expiredId, new float[]{1f, 1f});
        vectorCache.put("model-a", keptId, new float[]{0.5f, 0.5f});

        MessageEditRagInvalidationListener editListener =
                new MessageEditRagInvalidationListener(askCache, index, vectorCache);
        MessageResponse editedMsg = new MessageResponse(
                editedId, convId, 1L, UUID.randomUUID(), "An", "TEXT", "Updated",
                null, null, null, List.of(), List.of(),
                Instant.EPOCH, Instant.now(), null, List.of(), false, 2L, 1L);
        editListener.onMessageEdited(new MessageUpdatedEvent(convId, editedMsg));

        verify(askCache).deleteAllForConversation(convId);
        verify(index).deleteEmbeddingsForMessage(editedId);
        assertThat(vectorCache.get("model-a", editedId)).isNull();

        MessageRecallAskCacheListener deleteListener =
                new MessageRecallAskCacheListener(askCache, index, vectorCache);
        deleteListener.onMessageRecalled(new MessageDeletedEvent(
                convId, new MessageDeletedPayload(recalledId, Instant.now())));
        deleteListener.onMessageRecalled(new MessageDeletedEvent(
                convId, new MessageDeletedPayload(expiredId, Instant.now(), 5L, 1L, Instant.EPOCH)));

        verify(index).deleteEmbeddingsForMessage(recalledId);
        verify(index).deleteEmbeddingsForMessage(expiredId);
        assertThat(vectorCache.get("model-a", recalledId)).isNull();
        assertThat(vectorCache.get("model-a", expiredId)).isNull();
        assertThat(vectorCache.get("model-a", keptId)).isNotNull();
    }

    @Test
    public void accountDeletionScrubEvictsDeletedUsersMessageVectors() {
        VectorCache vectorCache = new VectorCache(16);
        UUID deletedUserId = UUID.randomUUID();
        UUID userMsgId = UUID.randomUUID();
        UUID otherMsgId = UUID.randomUUID();
        vectorCache.put("model-a", userMsgId, new float[]{1f, 2f});
        vectorCache.put("model-a", otherMsgId, new float[]{3f, 4f});

        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(deletedUserId), eq(deletedUserId), eq(deletedUserId)))
                .thenReturn(List.of());
        when(jdbc.queryForList(anyString(), eq(UUID.class), eq(deletedUserId)))
                .thenReturn(List.of(userMsgId));

        ObjectProvider<JdbcTemplate> jdbcProvider = mock(ObjectProvider.class);
        when(jdbcProvider.getIfAvailable()).thenReturn(jdbc);
        ObjectProvider<VectorCache> cacheProvider = mock(ObjectProvider.class);
        when(cacheProvider.getIfAvailable()).thenReturn(vectorCache);

        com.nexachat.user.AccountDeletionJdbcSupportTestHelper.createAndScrub(
                jdbcProvider, cacheProvider, deletedUserId);

        assertThat(vectorCache.get("model-a", userMsgId)).isNull();
        assertThat(vectorCache.get("model-a", otherMsgId)).isNotNull();
    }
}

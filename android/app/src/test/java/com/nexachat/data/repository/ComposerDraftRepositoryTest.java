package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.database.dao.ComposerDraftDao;
import com.nexachat.core.database.entity.ComposerDraftEntity;
import com.nexachat.feature.chat.model.MentionDraft;
import io.reactivex.rxjava3.core.Completable;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public final class ComposerDraftRepositoryTest {

    @Test
    public void saveAndRestorePreserveWhitespaceAndMentionOffsets() {
        ComposerDraftDao dao = mock(ComposerDraftDao.class);
        when(dao.upsert(any(ComposerDraftEntity.class))).thenReturn(Completable.complete());
        ComposerDraftRepository repository = new ComposerDraftRepository(dao);

        String text = "    Hi @Lan, @all \n";
        MentionDraft draft = MentionDraft.empty(text)
                .withMention(text, "u-1", 7, 4)
                .withMentionAll(text, 13);
        repository.save("c1", draft).blockingAwait();

        ArgumentCaptor<ComposerDraftEntity> captor = ArgumentCaptor.forClass(ComposerDraftEntity.class);
        verify(dao).upsert(captor.capture());
        ComposerDraftEntity row = captor.getValue();
        assertEquals("c1", row.getConversationId());
        assertEquals(text, row.getContent());
        MentionDraft restored = ComposerDraftRepository.toDraft(row);
        assertEquals(text, restored.getContent());
        assertEquals(draft.getMentions(), restored.getMentions());
        assertEquals(7, restored.getMentions().get(0).getOffset());
        assertTrue(restored.isMentionAll());
        assertEquals(13, restored.getMentionAllOffset());
        assertEquals(draft.getMentionAllLength(), restored.getMentionAllLength());
    }

    @Test
    public void saveBlankDraftDeletesInsteadOfStoringWhitespaceOnly() {
        ComposerDraftDao dao = mock(ComposerDraftDao.class);
        when(dao.delete("c1")).thenReturn(Completable.complete());
        new ComposerDraftRepository(dao).save("c1", MentionDraft.empty(" \n ")).blockingAwait();
        verify(dao).delete("c1");
        verify(dao, never()).upsert(any(ComposerDraftEntity.class));
    }

    @Test
    public void previewBodiesSkipBlankContent() {
        List<ComposerDraftEntity> rows = List.of(
                new ComposerDraftEntity("c1", " hello ", "[]", -1, 0, 1L),
                new ComposerDraftEntity("c2", "  ", "[]", -1, 0, 1L));

        Map<String, String> bodies = ComposerDraftRepository.previewBodies(rows);

        assertEquals("hello", bodies.get("c1"));
        assertFalse(bodies.containsKey("c2"));
        assertEquals(1, bodies.size());
    }

    @Test
    public void emptyRowsYieldEmptyMap() {
        assertTrue(ComposerDraftRepository.previewBodies(List.of()).isEmpty());
    }

    @Test
    public void toDraftRestoresPlainContent() {
        ComposerDraftEntity row = new ComposerDraftEntity(
                "c1", "later tonight", "[]", -1, 0, 1L);

        MentionDraft draft = ComposerDraftRepository.toDraft(row);

        assertEquals("later tonight", draft.getContent());
        assertTrue(draft.getMentions().isEmpty());
        assertFalse(draft.isMentionAll());
    }
}

package com.nexachat.data.repository;

import androidx.annotation.NonNull;
import com.nexachat.core.database.dao.ComposerDraftDao;
import com.nexachat.core.database.entity.ComposerDraftEntity;
import com.nexachat.feature.chat.model.MentionDraft;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.support.SessionOperationTracker;
/** Local composer drafts keyed by conversation. */
@Singleton
public final class ComposerDraftRepository {

    private final ComposerDraftDao dao;
    private final SessionOperationTracker operationTracker;

    public ComposerDraftRepository(@NonNull ComposerDraftDao dao) {
        this(dao, new SessionOperationTracker());
    }

    @Inject
    public ComposerDraftRepository(
            @NonNull ComposerDraftDao dao,
            @NonNull SessionOperationTracker operationTracker) {
        this.dao = Objects.requireNonNull(dao, "dao");
        this.operationTracker = Objects.requireNonNull(operationTracker, "operationTracker");
    }

    @NonNull
    public Completable save(@NonNull String conversationId, @NonNull MentionDraft draft) {
        // Only the blank check trims. Preserve the exact text and UTF-16 mention
        // coordinates until send so reopening a chat cannot remove indentation
        // or trailing separators from an unsent message.
        if (draft.trimmed().getContent().isEmpty()) {
            return operationTracker.track(dao.delete(conversationId).subscribeOn(Schedulers.io()));
        }
        ComposerDraftEntity row = new ComposerDraftEntity(
                conversationId,
                draft.getContent(),
                MessageMentionCodec.encode(draft.getMentions()),
                draft.getMentionAllOffset(),
                draft.getMentionAllLength(),
                System.currentTimeMillis());
        return operationTracker.track(dao.upsert(row).subscribeOn(Schedulers.io()));
    }

    @NonNull
    public Completable clear(@NonNull String conversationId) {
        return operationTracker.track(dao.delete(conversationId).subscribeOn(Schedulers.io()));
    }

    @NonNull
    public Maybe<MentionDraft> load(@NonNull String conversationId) {
        return dao.byId(conversationId)
                .map(ComposerDraftRepository::toDraft)
                .subscribeOn(Schedulers.io());
    }

    /** Non-blank draft bodies for inbox {@code Draft:} previews. */
    @NonNull
    public Flowable<Map<String, String>> observePreviewBodies() {
        return dao.observeAll()
                .map(ComposerDraftRepository::previewBodies)
                .subscribeOn(Schedulers.io());
    }

    @NonNull
    public static Map<String, String> previewBodies(@NonNull List<ComposerDraftEntity> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<String, String> bodies = new LinkedHashMap<>();
        for (ComposerDraftEntity row : rows) {
            String content = row.getContent() == null ? "" : row.getContent().trim();
            if (!content.isEmpty()) {
                bodies.put(row.getConversationId(), content);
            }
        }
        return Collections.unmodifiableMap(bodies);
    }

    @NonNull
    public static MentionDraft toDraft(@NonNull ComposerDraftEntity row) {
        return MentionDraft.restore(
                row.getContent() == null ? "" : row.getContent(),
                MessageMentionCodec.decode(row.getMentionsJson()),
                row.getMentionAllOffset(),
                row.getMentionAllLength());
    }
}

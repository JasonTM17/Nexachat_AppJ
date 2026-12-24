package com.nexachat.rag.listener;

import com.nexachat.message.event.MessageUpdatedEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.util.List;
import java.util.UUID;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.VectorCache;
/**
 * Purges ask-cache rows, stored embeddings, and in-memory vectors when message
 * text changes so stale uncited context and vectors cannot replay or match old content.
 */
@Component
@Profile("!test")
public class MessageEditRagInvalidationListener {

    private final RagQuestionCache askCache;
    private final RagMessageIndex messageIndex;
    private final VectorCache vectorCache;

    public MessageEditRagInvalidationListener(RagQuestionCache askCache, RagMessageIndex messageIndex) {
        this(askCache, messageIndex, (VectorCache) null);
    }

    @Autowired
    public MessageEditRagInvalidationListener(
            RagQuestionCache askCache,
            RagMessageIndex messageIndex,
            ObjectProvider<VectorCache> vectorCacheProvider) {
        this(askCache, messageIndex,
                vectorCacheProvider != null ? vectorCacheProvider.getIfAvailable() : null);
    }

    public MessageEditRagInvalidationListener(
            RagQuestionCache askCache,
            RagMessageIndex messageIndex,
            VectorCache vectorCache) {
        this.askCache = askCache;
        this.messageIndex = messageIndex;
        this.vectorCache = vectorCache;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onMessageEdited(MessageUpdatedEvent event) {
        UUID conversationId = event.conversationId();
        UUID messageId = event.message().id();
        askCache.deleteAllForConversation(conversationId);
        messageIndex.deleteEmbeddingsForMessage(messageId);
        if (vectorCache != null) {
            vectorCache.removeMessageIds(List.of(messageId));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageEditedCommitted(MessageUpdatedEvent event) {
        if (vectorCache != null && event.message() != null) {
            vectorCache.removeMessageIds(List.of(event.message().id()));
        }
    }
}

package com.nexachat.rag.listener;

import com.nexachat.message.event.MessageDeletedEvent;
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
 * Purges ask-cache rows, stored embeddings, and in-memory vectors in the same
 * deletion/expiry flow so neither a stale answer nor derived vectors survive
 * recall or disappearing-message expiration.
 */
@Component
@Profile("!test")
public class MessageRecallAskCacheListener {

    private final RagQuestionCache askCache;
    private final RagMessageIndex messageIndex;
    private final VectorCache vectorCache;

    public MessageRecallAskCacheListener(RagQuestionCache askCache, RagMessageIndex messageIndex) {
        this(askCache, messageIndex, (VectorCache) null);
    }

    @Autowired
    public MessageRecallAskCacheListener(
            RagQuestionCache askCache,
            RagMessageIndex messageIndex,
            ObjectProvider<VectorCache> vectorCacheProvider) {
        this(askCache, messageIndex,
                vectorCacheProvider != null ? vectorCacheProvider.getIfAvailable() : null);
    }

    public MessageRecallAskCacheListener(
            RagQuestionCache askCache,
            RagMessageIndex messageIndex,
            VectorCache vectorCache) {
        this.askCache = askCache;
        this.messageIndex = messageIndex;
        this.vectorCache = vectorCache;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onMessageRecalled(MessageDeletedEvent event) {
        UUID messageId = event.payload().messageId();
        askCache.deleteAllForConversation(event.conversationId());
        messageIndex.deleteEmbeddingsForMessage(messageId);
        if (vectorCache != null && messageId != null) {
            vectorCache.removeMessageIds(List.of(messageId));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageRecalledCommitted(MessageDeletedEvent event) {
        UUID messageId = event.payload().messageId();
        if (vectorCache != null && messageId != null) {
            vectorCache.removeMessageIds(List.of(messageId));
        }
    }
}

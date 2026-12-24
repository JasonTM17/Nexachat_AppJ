package com.nexachat.rag.listener;

import com.nexachat.message.event.MessageCreatedEvent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.nexachat.rag.config.HardeningP5Properties;
import com.nexachat.rag.repository.RagQuestionCache;
/**
 * Clears cached answers when new text changes the conversation used for RAG.
 */
@Component
@Profile("!test")
public class MessageCreatedAskCacheListener {

    private final RagQuestionCache askCache;
    private final HardeningP5Properties p5Properties;

    public MessageCreatedAskCacheListener(RagQuestionCache askCache) {
        this(askCache, null);
    }

    @Autowired
    public MessageCreatedAskCacheListener(
            RagQuestionCache askCache,
            ObjectProvider<HardeningP5Properties> p5Properties) {
        this.askCache = askCache;
        this.p5Properties = p5Properties != null
                ? p5Properties.getIfAvailable(HardeningP5Properties::new)
                : new HardeningP5Properties();
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void onMessageCreated(MessageCreatedEvent event) {
        if ("TEXT".equals(event.message().type()) && !p5Properties.isReceiptWatermark()) {
            askCache.deleteAllForConversation(event.conversationId());
        }
    }
}

package com.nexachat.admin.listener;

import com.nexachat.feed.event.ContentSafetyEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * Turns committed public post/comment creates and edits into best-effort
 * content safety scan jobs. Blank or image-only bodies never enqueue.
 */
@Component
public class ContentSafetyScanListener {

    private final ContentSafetyScanQueue queue;

    public ContentSafetyScanListener(ContentSafetyScanQueue queue) {
        this.queue = queue;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onContentChanged(ContentSafetyEvent event) {
        if (event == null || event.sourceType() == null || event.sourceId() == null
                || event.authorId() == null || event.content() == null || event.content().isBlank()) {
            return;
        }
        queue.enqueue(event);
    }
}

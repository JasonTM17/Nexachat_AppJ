package com.nexachat.feed.event;

import java.util.UUID;
/**
 * A public post or comment body that became visible or changed. Published
 * inside the feed write transaction and consumed AFTER_COMMIT by the bounded
 * content-safety scan queue (never scanned inline on the request path).
 */
public record ContentSafetyEvent(SourceType sourceType, UUID sourceId, UUID authorId, String content) {

    public enum SourceType { POST, COMMENT }
}

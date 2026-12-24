package com.nexachat.feature.ask.dto;

import androidx.annotation.Nullable;
/** Message citation returned with an answer. */
public final class AskCitation {
    @Nullable private final String messageId;
    @Nullable private final Long seq;
    @Nullable private final String snippet;
    @Nullable private final String senderName;
    @Nullable private final String sentAt;
    @Nullable private final String role;

    public AskCitation() {
        this(null, null, null);
    }

    public AskCitation(@Nullable String messageId, @Nullable Long seq, @Nullable String snippet) {
        this(messageId, seq, snippet, null, null, null);
    }

    public AskCitation(@Nullable String messageId, @Nullable Long seq, @Nullable String snippet,
                       @Nullable String senderName, @Nullable String sentAt) {
        this(messageId, seq, snippet, senderName, sentAt, null);
    }

    public AskCitation(@Nullable String messageId, @Nullable Long seq, @Nullable String snippet,
                       @Nullable String senderName, @Nullable String sentAt,
                       @Nullable String role) {
        this.messageId = messageId;
        this.seq = seq;
        this.snippet = snippet;
        this.senderName = senderName;
        this.sentAt = sentAt;
        this.role = role;
    }

    @Nullable
    public String getMessageId() {
        return messageId;
    }

    @Nullable
    public Long getSeq() {
        return seq;
    }

    @Nullable
    public String getSnippet() {
        return snippet;
    }

    /** Display name of the cited message's sender; null on older backends. */
    @Nullable
    public String getSenderName() {
        return senderName;
    }

    /** ISO-8601 send time of the cited message; null on older backends. */
    @Nullable
    public String getSentAt() {
        return sentAt;
    }

    /** {@code PRIMARY} or {@code CONTEXT}; null on older backends or primary rows. */
    @Nullable
    public String getRole() {
        return role;
    }
}

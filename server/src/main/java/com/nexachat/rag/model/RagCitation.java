package com.nexachat.rag.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.UUID;
/**
 * A message a cached or generated answer cites. {@code role} is additive:
 * {@code PRIMARY} means the message itself was ranked as answer evidence, while
 * {@code CONTEXT} means it entered the prompt as a neighbour or reply parent.
 * Older cache rows may not carry a role. {@code senderName} and {@code sentAt}
 * are additive display hints resolved from the cited message; older cache rows
 * and legacy producers may omit them.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RagCitation(UUID messageId, long seq, String snippet, Role role,
                          String senderName, Instant sentAt) {

    public RagCitation(UUID messageId, long seq, String snippet) {
        this(messageId, seq, snippet, null, null, null);
    }

    public RagCitation(UUID messageId, long seq, String snippet, Role role) {
        this(messageId, seq, snippet, role, null, null);
    }

    public RagCitation {
        snippet = snippet == null || snippet.isBlank() ? "…" : snippet;
        senderName = senderName == null ? "" : senderName;
    }

    public enum Role {
        PRIMARY,
        CONTEXT
    }
}

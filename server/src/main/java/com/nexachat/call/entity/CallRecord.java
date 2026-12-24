package com.nexachat.call.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallState;
@Entity
@Table(name = "call_records")
public class CallRecord {

    @Id
    @Column(name = "call_id", nullable = false, updatable = false)
    private UUID callId;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "caller_id", nullable = false, updatable = false)
    private UUID callerId;

    @Column(name = "callee_id", nullable = false, updatable = false)
    private UUID calleeId;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 8)
    private CallState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "end_reason", length = 12)
    private CallEndReason endReason;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "answered_at")
    private Instant answeredAt;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "duration_seconds")
    private Long durationSeconds;

    @Enumerated(EnumType.STRING)
    @Column(name = "media_type", nullable = false, updatable = false, length = 5)
    private CallMediaType mediaType;

    protected CallRecord() {
    }

    public static CallRecord from(CallSession session) {
        CallRecord record = new CallRecord();
        record.callId = session.callId();
        record.conversationId = session.conversationId();
        record.callerId = session.callerId();
        record.calleeId = session.calleeId();
        record.mediaType = session.mediaType();
        record.update(session);
        return record;
    }

    public void update(CallSession session) {
        state = session.state();
        endReason = session.endReason();
        answeredAt = session.answeredAt();
        endedAt = session.endedAt();
        durationSeconds = session.durationSeconds();
        if (startedAt == null) {
            startedAt = session.startedAt();
        }
    }

    /**
     * Closes a row orphaned by a server restart (the in-memory registry loses
     * every live session, so nothing terminal will ever arrive for it). The
     * terminal-fields constraint demands a duration: answered rows keep the
     * best-effort talk time up to the sweep, unanswered rows get zero.
     */
    public void closeOrphaned(Instant sweepEndedAt) {
        state = CallState.ENDED;
        endReason = CallEndReason.FAILED;
        endedAt = sweepEndedAt;
        durationSeconds = answeredAt != null
                ? Math.max(0L, java.time.Duration.between(answeredAt, sweepEndedAt).getSeconds())
                : 0L;
    }

    public UUID getCallId() {
        return callId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getCallerId() {
        return callerId;
    }

    public UUID getCalleeId() {
        return calleeId;
    }

    public CallState getState() {
        return state;
    }

    public CallEndReason getEndReason() {
        return endReason;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getAnsweredAt() {
        return answeredAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public Long getDurationSeconds() {
        return durationSeconds;
    }

    public CallMediaType getMediaType() {
        return mediaType;
    }
}

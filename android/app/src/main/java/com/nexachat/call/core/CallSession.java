package com.nexachat.call.core;


import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
/** Immutable snapshot consumed by the call UI. */
public final class CallSession {
    public enum Direction {
        OUTGOING,
        INCOMING
    }

    /** Media E2EE state for the current call leg. */
    public enum E2eeStatus {
        /** No E2EE negotiated (transport-secure fallback or legacy peer). */
        NONE,
        /** Optional E2EE offered and still awaiting the ACCEPT answer. */
        NEGOTIATING,
        /** Frame cryptors are keyed; the call media is end-to-end encrypted. */
        ACTIVE
    }

    private final String callId;
    private final String conversationId;
    private final String peerUserId;
    private final String peerDisplayName;
    private final Direction direction;
    private final CallState state;
    private final CallEndReason endReason;
    private final long startedAtMs;
    private final Long answeredAtMs;
    private final boolean muted;
    private final boolean speakerOn;
    private final CallMediaType mediaType;
    private final boolean cameraOn;
    private final E2eeStatus e2eeStatus;
    private final String e2eeCode;

    public CallSession(
            String callId,
            String conversationId,
            String peerUserId,
            String peerDisplayName,
            Direction direction,
            CallState state,
            CallEndReason endReason,
            long startedAtMs,
            Long answeredAtMs,
            boolean muted,
            boolean speakerOn) {
        this(callId, conversationId, peerUserId, peerDisplayName, direction, state,
                endReason, startedAtMs, answeredAtMs, muted, speakerOn,
                CallMediaType.AUDIO, false, E2eeStatus.NONE, null);
    }

    public CallSession(
            String callId,
            String conversationId,
            String peerUserId,
            String peerDisplayName,
            Direction direction,
            CallState state,
            CallEndReason endReason,
            long startedAtMs,
            Long answeredAtMs,
            boolean muted,
            boolean speakerOn,
            CallMediaType mediaType,
            boolean cameraOn) {
        this(callId, conversationId, peerUserId, peerDisplayName, direction, state,
                endReason, startedAtMs, answeredAtMs, muted, speakerOn,
                mediaType, cameraOn, E2eeStatus.NONE, null);
    }

    public CallSession(
            String callId,
            String conversationId,
            String peerUserId,
            String peerDisplayName,
            Direction direction,
            CallState state,
            CallEndReason endReason,
            long startedAtMs,
            Long answeredAtMs,
            boolean muted,
            boolean speakerOn,
            CallMediaType mediaType,
            boolean cameraOn,
            E2eeStatus e2eeStatus,
            String e2eeCode) {
        this.callId = callId;
        this.conversationId = conversationId;
        this.peerUserId = peerUserId;
        this.peerDisplayName = peerDisplayName;
        this.direction = direction;
        this.state = state == null ? CallState.IDLE : state;
        this.endReason = endReason;
        this.startedAtMs = startedAtMs;
        this.answeredAtMs = answeredAtMs;
        this.muted = muted;
        this.speakerOn = speakerOn;
        this.mediaType = CallMediaType.orAudio(mediaType);
        this.cameraOn = cameraOn && this.mediaType == CallMediaType.VIDEO;
        this.e2eeStatus = e2eeStatus == null ? E2eeStatus.NONE : e2eeStatus;
        this.e2eeCode = this.e2eeStatus == E2eeStatus.ACTIVE ? e2eeCode : null;
    }

    public static CallSession idle() {
        return new CallSession(
                null, null, null, null, null, CallState.IDLE, null, 0L, null, false, false);
    }

    public String getCallId() { return callId; }
    public String getConversationId() { return conversationId; }
    public String getPeerUserId() { return peerUserId; }
    public String getPeerDisplayName() { return peerDisplayName; }
    public Direction getDirection() { return direction; }
    public CallState getState() { return state; }
    public CallEndReason getEndReason() { return endReason; }
    public long getStartedAtMs() { return startedAtMs; }
    public Long getAnsweredAtMs() { return answeredAtMs; }
    public boolean isMuted() { return muted; }
    public boolean isSpeakerOn() { return speakerOn; }
    public CallMediaType getMediaType() { return mediaType; }
    public boolean isCameraOn() { return cameraOn; }
    public E2eeStatus getE2eeStatus() { return e2eeStatus; }

    /** SAS formatted {@code XXXX-XXXX} while E2EE is ACTIVE; null otherwise. */
    public String getE2eeCode() { return e2eeCode; }

    public CallSession withState(CallState newState, CallEndReason reason, Long answerTimeMs) {
        return new CallSession(
                callId,
                conversationId,
                peerUserId,
                peerDisplayName,
                direction,
                newState,
                reason,
                startedAtMs,
                answerTimeMs,
                muted,
                speakerOn,
                mediaType,
                cameraOn,
                e2eeStatus,
                e2eeCode);
    }

    public CallSession withAudio(boolean newMuted, boolean newSpeakerOn) {
        return new CallSession(
                callId,
                conversationId,
                peerUserId,
                peerDisplayName,
                direction,
                state,
                endReason,
                startedAtMs,
                answeredAtMs,
                newMuted,
                newSpeakerOn,
                mediaType,
                cameraOn,
                e2eeStatus,
                e2eeCode);
    }

    public CallSession withPeerDisplayName(String displayName) {
        return new CallSession(
                callId,
                conversationId,
                peerUserId,
                displayName,
                direction,
                state,
                endReason,
                startedAtMs,
                answeredAtMs,
                muted,
                speakerOn,
                mediaType,
                cameraOn,
                e2eeStatus,
                e2eeCode);
    }

    public CallSession withMedia(CallMediaType newMediaType, boolean newCameraOn) {
        return new CallSession(
                callId,
                conversationId,
                peerUserId,
                peerDisplayName,
                direction,
                state,
                endReason,
                startedAtMs,
                answeredAtMs,
                muted,
                speakerOn,
                newMediaType,
                newCameraOn,
                e2eeStatus,
                e2eeCode);
    }

    public CallSession withE2ee(E2eeStatus newStatus, String newCode) {
        return new CallSession(
                callId,
                conversationId,
                peerUserId,
                peerDisplayName,
                direction,
                state,
                endReason,
                startedAtMs,
                answeredAtMs,
                muted,
                speakerOn,
                mediaType,
                cameraOn,
                newStatus,
                newCode);
    }
}

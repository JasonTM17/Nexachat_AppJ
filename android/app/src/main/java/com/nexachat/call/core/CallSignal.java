package com.nexachat.call.core;


import com.nexachat.call.model.CallMediaType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
/** Client-to-server call frame. The wire codec always emits all four core fields. */
public final class CallSignal {
    public enum Type {
        INVITE,
        ACCEPT,
        REJECT,
        CANCEL,
        END,
        SDP,
        ICE
    }

    public static final class Sdp {
        private final String type;
        private final String description;

        public Sdp(String type, String description) {
            this.type = type;
            this.description = description;
        }

        public String getType() { return type; }
        public String getDescription() { return description; }
    }

    public static final class IceCandidate {
        private final String sdpMid;
        private final Integer sdpMLineIndex;
        private final String candidate;

        public IceCandidate(String sdpMid, Integer sdpMLineIndex, String candidate) {
            this.sdpMid = sdpMid;
            this.sdpMLineIndex = sdpMLineIndex;
            this.candidate = candidate;
        }

        public String getSdpMid() { return sdpMid; }
        public Integer getSdpMLineIndex() { return sdpMLineIndex; }
        public String getCandidate() { return candidate; }
    }

    /**
     * Optional call media E2EE signaling, allowed only on INVITE and ACCEPT.
     * INVITE carries {@code {v, modes, pub, required}}; ACCEPT carries
     * {@code {v, mode, pub}}.
     */
    public static final class E2ee {
        private final Integer v;
        private final List<String> modes;
        private final String mode;
        private final String pub;
        private final Boolean required;

        public E2ee(Integer v, List<String> modes, String mode, String pub, Boolean required) {
            this.v = v;
            this.modes = modes == null
                    ? null
                    : Collections.unmodifiableList(new ArrayList<>(modes));
            this.mode = mode;
            this.pub = pub;
            this.required = required;
        }

        public static E2ee invite(int v, List<String> modes, String pub, boolean required) {
            return new E2ee(v, modes, null, pub, required);
        }

        public static E2ee accept(int v, String mode, String pub) {
            return new E2ee(v, null, mode, pub, null);
        }

        public Integer getV() { return v; }
        public List<String> getModes() { return modes; }
        public String getMode() { return mode; }
        public String getPub() { return pub; }
        public Boolean getRequired() { return required; }

        /** True only when the offer explicitly requires E2EE. */
        public boolean isRequired() { return Boolean.TRUE.equals(required); }
    }

    private final Type type;
    private final String callId;
    private final Sdp sdp;
    private final IceCandidate candidate;
    private final CallMediaType mediaType;
    private final E2ee e2ee;

    public CallSignal(Type type, String callId, Sdp sdp, IceCandidate candidate) {
        this(type, callId, sdp, candidate, null, null);
    }

    public CallSignal(Type type, String callId, Sdp sdp, IceCandidate candidate,
                      CallMediaType mediaType) {
        this(type, callId, sdp, candidate, mediaType, null);
    }

    public CallSignal(Type type, String callId, Sdp sdp, IceCandidate candidate,
                      CallMediaType mediaType, E2ee e2ee) {
        this.type = type;
        this.callId = callId;
        this.sdp = sdp;
        this.candidate = candidate;
        this.mediaType = mediaType;
        this.e2ee = e2ee;
    }

    public Type getType() { return type; }
    public String getCallId() { return callId; }
    public Sdp getSdp() { return sdp; }
    public IceCandidate getCandidate() { return candidate; }

    /** The media kind offered by an INVITE; null when the frame does not carry one. */
    public CallMediaType getMediaType() { return mediaType; }

    /** Optional E2EE offer/answer; null on legacy frames and non-E2EE calls. */
    public E2ee getE2ee() { return e2ee; }

    public static CallSignal control(Type type, String callId) {
        return new CallSignal(type, callId, null, null);
    }

    public static CallSignal control(Type type, String callId, CallMediaType mediaType) {
        return new CallSignal(type, callId, null, null, mediaType);
    }

    public static CallSignal control(Type type, String callId, E2ee e2ee) {
        return new CallSignal(type, callId, null, null, null, e2ee);
    }

    public static CallSignal control(Type type, String callId, CallMediaType mediaType, E2ee e2ee) {
        return new CallSignal(type, callId, null, null, mediaType, e2ee);
    }
}

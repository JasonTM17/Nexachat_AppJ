package com.nexachat.message;

/**
 * Rate-limit bucket keys shared by the REST interceptor and the STOMP channel
 * interceptor. Both transports charge the SAME key for a user/action so
 * alternating REST and WebSocket calls cannot double the budget.
 *
 * <p>{@code principalKey} is the identity suffix ({@code user:<id>} for an
 * authenticated caller, {@code anonymous} otherwise). Keys keep the
 * {@code rule|identity} shape the metrics aspect expects.
 */
public final class MessageRateLimitKeys {

    public static final String ANONYMOUS = "anonymous";

    private MessageRateLimitKeys() {
    }

    /** Prefix used by REST {@code POST /conversations/{id}/messages} and STOMP {@code .../messages}. */
    public static String sendPrefix() {
        return "message-send|";
    }

    /** Prefix used by REST read/delivered acks and STOMP conversation/chat acks. */
    public static String ackPrefix() {
        return "message-ack|";
    }

    public static String send(String principalKey) {
        return sendPrefix() + principalKey;
    }

    public static String ack(String principalKey) {
        return ackPrefix() + principalKey;
    }

    /** STOMP-only typing signal bucket; there is no REST typing endpoint. */
    public static String typing(String principalKey) {
        return "stomp:typing:" + principalKey;
    }
}

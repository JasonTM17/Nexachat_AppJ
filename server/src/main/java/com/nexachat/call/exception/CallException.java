package com.nexachat.call.exception;

import org.springframework.lang.Nullable;
public class CallException extends RuntimeException {

    public enum Code {
        CALL_NOT_FOUND,
        CALL_STATE_INVALID,
        NOT_MEMBER,
        VALIDATION_FAILED,
        RATE_LIMITED,
        BLOCKED
    }

    private final Code code;
    @Nullable
    private final Long retryAfterSeconds;

    public CallException(Code code, String message) {
        this(code, message, null);
    }

    public CallException(Code code, String message, Long retryAfterSeconds) {
        super(message);
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public Code getCode() {
        return code;
    }

    /** Backoff advertised on RATE_LIMITED responses, or {@code null} when unknown. */
    @Nullable
    public Long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static CallException notFound() {
        return new CallException(Code.CALL_NOT_FOUND, "Call not found");
    }

    public static CallException invalidState() {
        return new CallException(Code.CALL_STATE_INVALID, "Call action is invalid in the current state");
    }

    public static CallException invalidState(String message) {
        return new CallException(Code.CALL_STATE_INVALID, message);
    }

    public static CallException validation(String message) {
        return new CallException(Code.VALIDATION_FAILED, message);
    }

    public static CallException notMember() {
        return new CallException(Code.NOT_MEMBER, "Conversation member required");
    }

    public static CallException rateLimited() {
        return rateLimited(null);
    }

    public static CallException rateLimited(Long retryAfterSeconds) {
        return new CallException(Code.RATE_LIMITED, "Call rate limit exceeded", retryAfterSeconds);
    }

    /** The caller blocked the callee — a typed refusal (the caller created the block). */
    public static CallException blocked() {
        return new CallException(Code.BLOCKED, "You blocked this user");
    }
}

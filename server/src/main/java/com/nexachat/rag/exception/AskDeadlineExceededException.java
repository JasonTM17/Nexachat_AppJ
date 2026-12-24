package com.nexachat.rag.exception;

/** Internal control-flow exception; never serialized or exposed as a 500. */
public final class AskDeadlineExceededException extends RuntimeException {
    public AskDeadlineExceededException() {
        super("ask deadline exceeded", null, false, false);
    }
}

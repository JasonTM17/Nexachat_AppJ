package com.nexachat.message.dto;

/** Authorized snapshot of the global change cursor/generation and caller-visible maximum sequence. */
public record SyncFence(long changeUpperBound, long generation, long maxSeq) {
}

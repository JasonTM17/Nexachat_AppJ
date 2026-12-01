package com.nexachat.message.dto;

/** Authorized snapshot of the change cursor, generation and maximum message sequence. */
public record SyncFence(long changeUpperBound, long generation, long maxSeq) {
}

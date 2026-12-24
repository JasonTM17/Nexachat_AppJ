package com.nexachat.rag.model;

import java.time.Instant;
import java.util.UUID;
/**
 * Durable checkpoint of the background embedding backfill.
 *
 * <p>The backfill runs one resumable pass at a time. A {@link Pass#SWEEP}
 * walks every unindexed message from newest to oldest so older rows missed by
 * edits, opt-out changes, or a previous deployment are eventually picked up.
 * Once a sweep completes, its start time becomes the high-water mark for
 * cheap incremental scans of newly created messages. Edits are tracked by
 * their own watermark because an edit keeps the message's original
 * {@code created_at} while removing its embedding row. Finishing any pass
 * leaves {@code activePass} null and records the corresponding watermark;
 * failing mid-pass keeps the pass and its last persisted cursor so the next
 * tick resumes from the same place.</p>
 */
public record RagBackfillState(
        Pass activePass,
        Instant activeStartedAt,
        Instant activeFloorAt,
        Instant activeCursorAt,
        UUID activeCursorId,
        Instant highWaterAt,
        Instant editHighWaterAt,
        Instant lastSweepCompletedAt) {

    public enum Pass {
        SWEEP,
        INCREMENTAL,
        EDITS
    }

    public RagBackfillState {
        if (activePass == null) {
            activeStartedAt = null;
            activeFloorAt = null;
            activeCursorAt = null;
            activeCursorId = null;
        } else if (activeStartedAt == null
                || (activePass != Pass.SWEEP && activeFloorAt == null)) {
            // A half-written or corrupted active pass restarts from a clean state.
            activePass = null;
            activeStartedAt = null;
            activeFloorAt = null;
            activeCursorAt = null;
            activeCursorId = null;
        }
        if (activeCursorAt == null || activeCursorId == null) {
            activeCursorAt = null;
            activeCursorId = null;
        }
    }

    public static RagBackfillState empty() {
        return new RagBackfillState(null, null, null, null, null, null, null, null);
    }

    public RagBackfillState start(Pass pass, Instant startedAt, Instant floorAt) {
        return new RagBackfillState(pass, startedAt, floorAt, null, null,
                highWaterAt, editHighWaterAt, lastSweepCompletedAt);
    }

    public RagBackfillState withCursor(Instant cursorAt, UUID cursorId) {
        return new RagBackfillState(activePass, activeStartedAt, activeFloorAt, cursorAt, cursorId,
                highWaterAt, editHighWaterAt, lastSweepCompletedAt);
    }

    /**
     * Clears the active pass and advances the matching watermark to the pass
     * start (never the completion time) so rows created or edited while the
     * pass was running remain inside the next incremental window.
     */
    public RagBackfillState complete(Instant completedAt) {
        if (activePass == null) {
            return this;
        }
        return switch (activePass) {
            case SWEEP -> new RagBackfillState(null, null, null, null, null,
                    activeStartedAt,
                    editHighWaterAt != null ? editHighWaterAt : activeStartedAt,
                    completedAt);
            case INCREMENTAL -> new RagBackfillState(null, null, null, null, null,
                    activeStartedAt, editHighWaterAt, lastSweepCompletedAt);
            case EDITS -> new RagBackfillState(null, null, null, null, null,
                    highWaterAt, activeStartedAt, lastSweepCompletedAt);
        };
    }
}

package com.nexachat.feature.chat.sticker.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
/**
 * Pure insertion rules for the emoji picker. The emoji replaces the current
 * UTF-16 selection, is appended at the end when the selection is missing or
 * out of bounds, never splits a surrogate pair at either boundary, and is
 * skipped entirely (rather than truncated) when it would exceed the message
 * length budget. JVM-testable with no Android dependencies.
 */
public final class EmojiInsertion {

    /** Matches the composer/scheduled-message body ceiling. */
    public static final int DEFAULT_MAX_LENGTH = 10_000;

    private EmojiInsertion() {
    }

    /** Outcome of one insertion: the next text, the replaced range and the next selection. */
    public static final class Result {
        private final String text;
        private final int replacedStart;
        private final int replacedEnd;
        private final int selectionStart;
        private final int selectionEnd;
        private final boolean changed;

        public Result(@NonNull String text, int replacedStart, int replacedEnd,
                int selectionStart, int selectionEnd, boolean changed) {
            this.text = text;
            this.replacedStart = replacedStart;
            this.replacedEnd = replacedEnd;
            this.selectionStart = selectionStart;
            this.selectionEnd = selectionEnd;
            this.changed = changed;
        }

        @NonNull
        public String getText() {
            return text;
        }

        /** Start of the UTF-16 range in the original text that the emoji replaces. */
        public int getReplacedStart() {
            return replacedStart;
        }

        /** End (exclusive) of the UTF-16 range in the original text that the emoji replaces. */
        public int getReplacedEnd() {
            return replacedEnd;
        }

        public int getSelectionStart() {
            return selectionStart;
        }

        public int getSelectionEnd() {
            return selectionEnd;
        }

        public boolean isChanged() {
            return changed;
        }
    }

    /**
     * Inserts {@code emoji} into {@code text} at {@code start..end}. A negative
     * or out-of-range selection falls back to the end of the text; a reversed
     * in-range selection is normalized. {@code maxLength <= 0} means unlimited.
     */
    @NonNull
    public static Result insert(@Nullable CharSequence text, int start, int end,
            @Nullable String emoji, int maxLength) {
        String source = text == null ? "" : text.toString();
        String insert = emoji == null ? "" : emoji;
        int length = source.length();
        int replaceStart;
        int replaceEnd;
        if (start < 0 || end < 0 || start > length || end > length) {
            replaceStart = length;
            replaceEnd = length;
        } else {
            replaceStart = Math.min(start, end);
            replaceEnd = Math.max(start, end);
        }
        // Never split a surrogate pair sitting on either boundary.
        if (replaceStart > 0 && replaceStart < length
                && Character.isLowSurrogate(source.charAt(replaceStart))
                && Character.isHighSurrogate(source.charAt(replaceStart - 1))) {
            replaceStart--;
        }
        if (replaceEnd > 0 && replaceEnd < length
                && Character.isLowSurrogate(source.charAt(replaceEnd))
                && Character.isHighSurrogate(source.charAt(replaceEnd - 1))) {
            replaceEnd++;
        }
        if (insert.isEmpty()) {
            return new Result(source, replaceStart, replaceEnd, replaceStart, replaceEnd, false);
        }
        int remaining = length - (replaceEnd - replaceStart);
        if (maxLength > 0 && remaining + insert.length() > maxLength) {
            return new Result(source, replaceStart, replaceEnd, replaceStart, replaceEnd, false);
        }
        String next = source.substring(0, replaceStart) + insert + source.substring(replaceEnd);
        int cursor = replaceStart + insert.length();
        return new Result(next, replaceStart, replaceEnd, cursor, cursor, true);
    }
}

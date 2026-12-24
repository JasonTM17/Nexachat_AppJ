package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.feature.chat.sticker.model.EmojiInsertion;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.chat.service.EmojiShortcuts;
/**
 * Pure text transforms behind the chat composer's emoji shortcuts: the
 * ending-at-caret lookup used by the suggestion chip, the single edit applied
 * when a delimiter space is typed, and the full pass applied to outgoing text
 * at send time. No Android dependencies so the rules are JVM-testable.
 *
 * <p>All edits are bounded by {@code maxLength} (pass {@code <= 0} for no
 * limit) and never split a surrogate pair on either boundary.
 */
public final class EmojiShortcutExpander {

    /** Matches the composer/scheduled-message body ceiling. */
    public static final int DEFAULT_MAX_LENGTH = EmojiInsertion.DEFAULT_MAX_LENGTH;

    private EmojiShortcutExpander() {
    }

    /** One shortcut occurrence found inside a longer text. */
    public static final class Replacement {
        private final int start;
        private final int end;
        private final String shortcut;
        private final String emoji;

        public Replacement(int start, int end, @NonNull String shortcut, @NonNull String emoji) {
            this.start = start;
            this.end = end;
            this.shortcut = shortcut;
            this.emoji = emoji;
        }

        public int getStart() {
            return start;
        }

        public int getEnd() {
            return end;
        }

        @NonNull public String getShortcut() {
            return shortcut;
        }

        @NonNull public String getEmoji() {
            return emoji;
        }
    }

    /** Result of replacing one shortcut ending at the caret. */
    public static final class Edit {
        private final String text;
        private final int replacedStart;
        private final int replacedEnd;
        private final String shortcut;
        private final String emoji;
        private final int caret;

        public Edit(@NonNull String text, int replacedStart, int replacedEnd,
                @NonNull String shortcut, @NonNull String emoji, int caret) {
            this.text = text;
            this.replacedStart = replacedStart;
            this.replacedEnd = replacedEnd;
            this.shortcut = shortcut;
            this.emoji = emoji;
            this.caret = caret;
        }

        /** The full text after the replacement. */
        @NonNull public String getText() {
            return text;
        }

        /** Start of the UTF-16 range in the original text that the emoji replaces. */
        public int getReplacedStart() {
            return replacedStart;
        }

        /** Exclusive end of the UTF-16 range in the original text. */
        public int getReplacedEnd() {
            return replacedEnd;
        }

        @NonNull public String getShortcut() {
            return shortcut;
        }

        @NonNull public String getEmoji() {
            return emoji;
        }

        /** Caret position in the resulting text, preserving anything after the shortcut. */
        public int getCaret() {
            return caret;
        }
    }

    /** Longest shortcut ending exactly at {@code caret}, or null. */
    @Nullable
    public static EmojiShortcuts.Token findEndingAt(@Nullable CharSequence text, int caret) {
        if (text == null || text.length() == 0) {
            return null;
        }
        return EmojiShortcuts.matchEndingAt(text, caret);
    }

    /** Every boundary-safe shortcut occurrence in reading order. */
    @NonNull
    public static List<Replacement> findAll(@Nullable CharSequence text) {
        if (text == null || text.length() == 0) {
            return List.of();
        }
        List<Replacement> replacements = new ArrayList<>();
        int length = text.length();
        int index = 0;
        while (index < length) {
            EmojiShortcuts.Token token = EmojiShortcuts.matchAt(text, index);
            if (token != null) {
                replacements.add(new Replacement(token.getStart(), token.getEnd(),
                        token.getShortcut(), token.getEmoji()));
                index = token.getEnd();
            } else {
                index++;
            }
        }
        return replacements;
    }

    /** True when {@code text} contains at least one boundary-safe shortcut. */
    public static boolean hasShortcut(@Nullable CharSequence text) {
        return !findAll(text).isEmpty();
    }

    /** Expands every boundary-safe shortcut in {@code text}. */
    @NonNull
    public static String expandAll(@Nullable CharSequence text) {
        if (text == null) {
            return "";
        }
        List<Replacement> replacements = findAll(text);
        if (replacements.isEmpty()) {
            return text.toString();
        }
        StringBuilder out = new StringBuilder(text.length());
        int cursor = 0;
        for (Replacement replacement : replacements) {
            out.append(text, cursor, replacement.start).append(replacement.emoji);
            cursor = replacement.end;
        }
        out.append(text, cursor, text.length());
        return out.toString();
    }

    /**
     * Replaces the shortcut ending at {@code caret} (tapping the suggestion
     * chip). The caret lands right after the emoji; text after the caret is
     * preserved. Returns null when no shortcut ends there or the replacement
     * would exceed {@code maxLength}.
     */
    @Nullable
    public static Edit replaceEndingAt(@Nullable CharSequence text, int caret, int maxLength) {
        if (text == null) {
            return null;
        }
        EmojiShortcuts.Token token = EmojiShortcuts.matchEndingAt(text, caret);
        if (token == null) {
            return null;
        }
        return replace(text, token, caret, maxLength);
    }

    /**
     * Auto-replace hook for a text change that inserted exactly one space at
     * {@code start} with nothing removed. The shortcut must sit immediately
     * before the space; the returned caret stays after the space.
     */
    @Nullable
    public static Edit expandAfterSpaceTyped(
            @Nullable CharSequence text, int start, int before, int count, int maxLength) {
        if (text == null || before != 0 || count != 1) {
            return null;
        }
        if (start < 0 || start >= text.length()) {
            return null;
        }
        if (text.charAt(start) != ' ') {
            return null;
        }
        EmojiShortcuts.Token token = EmojiShortcuts.matchEndingAt(text, start);
        if (token == null) {
            return null;
        }
        return replace(text, token, start + 1, maxLength);
    }

    @Nullable
    private static Edit replace(
            @NonNull CharSequence text, @NonNull EmojiShortcuts.Token token,
            int caretBefore, int maxLength) {
        int length = text.length();
        int tokenLength = token.length();
        int emojiLength = token.getEmoji().length();
        int nextLength = length - tokenLength + emojiLength;
        if (maxLength > 0 && nextLength > maxLength) {
            return null;
        }
        if (!isCodePointBoundary(text, token.getStart())
                || !isCodePointBoundary(text, token.getEnd())) {
            return null;
        }
        String next = text.subSequence(0, token.getStart()).toString()
                + token.getEmoji()
                + text.subSequence(token.getEnd(), length);
        int caret = caretBefore + emojiLength - tokenLength;
        caret = Math.max(0, Math.min(next.length(), caret));
        return new Edit(next, token.getStart(), token.getEnd(),
                token.getShortcut(), token.getEmoji(), caret);
    }

    /** False when {@code index} would cut between a high and low surrogate. */
    public static boolean isCodePointBoundary(@Nullable CharSequence text, int index) {
        if (text == null || index <= 0 || index >= text.length()) {
            return true;
        }
        return !(Character.isLowSurrogate(text.charAt(index))
                && Character.isHighSurrogate(text.charAt(index - 1)));
    }
}

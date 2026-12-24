package com.nexachat.feature.chat.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Zalo-style ASCII emoticon shortcuts and the boundary rules that decide when
 * they are safe to show or convert into emoji. Pure JVM code: no Android
 * dependencies.
 *
 * <p>A shortcut only matches when it starts at the beginning of the text or
 * right after whitespace, and ends at the end of the text or before a
 * non-word character. That keeps URLs ({@code http://...}), clock times
 * ({@code 10:30}), e-mail addresses, identifiers and glued words
 * ({@code word:)}) untouched. Longer shortcuts win over their prefixes
 * ({@code :))} before {@code :)}); if the longest prefix match is glued to a
 * word character the position is rejected instead of falling back to a
 * shorter, sloppier match.
 */
public final class EmojiShortcuts {

    /** One shortcut mapping, in declaration order. */
    public static final class Entry {
        private final String shortcut;
        private final String emoji;

        public Entry(@NonNull String shortcut, @NonNull String emoji) {
            this.shortcut = shortcut;
            this.emoji = emoji;
        }

        @NonNull public String getShortcut() {
            return shortcut;
        }

        @NonNull public String getEmoji() {
            return emoji;
        }
    }

    /** One matched shortcut located inside a text buffer. */
    public static final class Token {
        private final int start;
        private final int end;
        private final String shortcut;
        private final String emoji;

        public Token(int start, int end, @NonNull String shortcut, @NonNull String emoji) {
            this.start = start;
            this.end = end;
            this.shortcut = shortcut;
            this.emoji = emoji;
        }

        /** Inclusive UTF-16 start index. */
        public int getStart() {
            return start;
        }

        /** Exclusive UTF-16 end index. */
        public int getEnd() {
            return end;
        }

        @NonNull public String getShortcut() {
            return shortcut;
        }

        @NonNull public String getEmoji() {
            return emoji;
        }

        public int length() {
            return end - start;
        }
    }

    private static final Map<String, String> BY_SHORTCUT;
    private static final List<Entry> LONGEST_FIRST;

    static {
        Map<String, String> map = new LinkedHashMap<>();
        map.put(":))", "😂");
        map.put(":((", "😭");
        map.put(":'(", "😭");
        map.put(":)", "😊");
        map.put("=)", "😊");
        // Letter shortcuts match case-insensitively (:D/:d, :P/:p, :o/:O), so
        // each one is declared once; the typed casing is kept in the token.
        map.put(":D", "😄");
        map.put("=D", "😄");
        map.put(":>", "😆");
        map.put(";)", "😉");
        map.put(":(", "😢");
        map.put("=(", "😢");
        map.put(":P", "😛");
        map.put(":o", "😮");
        map.put("<3", "❤️");
        map.put(":3", "😗");
        map.put(":/", "😕");
        map.put(":|", "😐");
        map.put(":*", "😘");
        BY_SHORTCUT = Collections.unmodifiableMap(map);

        List<Entry> ordered = new ArrayList<>(map.size());
        for (Map.Entry<String, String> entry : map.entrySet()) {
            ordered.add(new Entry(entry.getKey(), entry.getValue()));
        }
        // Stable sort: longer shortcut strings are tried first, so :)) wins over :)
        // and :(( wins over :(.
        ordered.sort(Comparator.comparingInt((Entry entry) -> entry.shortcut.length()).reversed());
        LONGEST_FIRST = List.copyOf(ordered);
    }

    private EmojiShortcuts() {
    }

    /** Every shortcut mapping in declaration order. */
    @NonNull
    public static List<Entry> all() {
        List<Entry> entries = new ArrayList<>(BY_SHORTCUT.size());
        for (Map.Entry<String, String> entry : BY_SHORTCUT.entrySet()) {
            entries.add(new Entry(entry.getKey(), entry.getValue()));
        }
        return Collections.unmodifiableList(entries);
    }

    /** Resolves one complete shortcut (case-insensitive for letter variants). */
    @Nullable
    public static String emojiFor(@Nullable String shortcut) {
        if (shortcut == null || shortcut.isEmpty()) {
            return null;
        }
        String exact = BY_SHORTCUT.get(shortcut);
        if (exact != null) {
            return exact;
        }
        for (Entry entry : LONGEST_FIRST) {
            if (entry.shortcut.equalsIgnoreCase(shortcut)) {
                return entry.emoji;
            }
        }
        return null;
    }

    /** True when a shortcut may begin at {@code index}: start of text or after whitespace. */
    public static boolean canStartAt(@NonNull CharSequence text, int index) {
        if (index <= 0) {
            return index == 0;
        }
        if (index > text.length()) {
            return false;
        }
        return isSpace(Character.codePointBefore(text, index));
    }

    /** True when a shortcut may end at {@code index}: end of text or before a non-word character. */
    public static boolean canEndAt(@NonNull CharSequence text, int index) {
        if (index >= text.length()) {
            return index == text.length();
        }
        if (index < 0) {
            return false;
        }
        return !isWordCodePoint(Character.codePointAt(text, index));
    }

    /**
     * Longest boundary-safe shortcut starting at {@code index}, or null.
     * The start boundary is checked first; among prefix matches the longest
     * one decides, and its end boundary must hold.
     */
    @Nullable
    public static Token matchAt(@Nullable CharSequence text, int index) {
        if (text == null || index < 0 || index >= text.length()) {
            return null;
        }
        if (!canStartAt(text, index)) {
            return null;
        }
        for (Entry entry : LONGEST_FIRST) {
            int end = index + entry.shortcut.length();
            if (end > text.length()) {
                continue;
            }
            if (!matchesAt(text, index, entry.shortcut)) {
                continue;
            }
            if (!canEndAt(text, end)) {
                return null;
            }
            return new Token(index, end, text.subSequence(index, end).toString(), entry.emoji);
        }
        return null;
    }

    /**
     * Longest shortcut whose end sits exactly at {@code caret} (the caret is
     * the end boundary). Returns null when the caret is out of range or the
     * candidate is glued to a word character on its left.
     */
    @Nullable
    public static Token matchEndingAt(@Nullable CharSequence text, int caret) {
        if (text == null || caret <= 0 || caret > text.length()) {
            return null;
        }
        for (Entry entry : LONGEST_FIRST) {
            int start = caret - entry.shortcut.length();
            if (start < 0) {
                continue;
            }
            if (!matchesAt(text, start, entry.shortcut)) {
                continue;
            }
            if (!canStartAt(text, start)) {
                return null;
            }
            return new Token(start, caret, text.subSequence(start, caret).toString(), entry.emoji);
        }
        return null;
    }

    private static boolean matchesAt(@NonNull CharSequence text, int index, @NonNull String shortcut) {
        for (int offset = 0; offset < shortcut.length(); offset++) {
            char actual = text.charAt(index + offset);
            char expected = shortcut.charAt(offset);
            if (actual == expected) {
                continue;
            }
            if (Character.toLowerCase(actual) != Character.toLowerCase(expected)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSpace(int codePoint) {
        return Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint);
    }

    private static boolean isWordCodePoint(int codePoint) {
        if (Character.isLetterOrDigit(codePoint)) {
            return true;
        }
        int type = Character.getType(codePoint);
        return type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK;
    }
}
